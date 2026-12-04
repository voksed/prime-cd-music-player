package dev.primecd

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.primecd.ytm.InnerTube
import dev.primecd.ytm.YtTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * Saves a YouTube track to Music/Prime CD. Takes the
 * AAC/M4A stream, which the media library indexes as music, in 1 MiB ranges like playback.
 */
class Downloader(private val context: Context, http: OkHttpClient, private val tube: InnerTube, private val sabr: dev.primecd.ytm.SabrStream) {
    private val client = http.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** videoId → progress 0..1, while downloading. */
    private val _active = MutableStateFlow<Map<String, Float>>(emptyMap())
    val active: StateFlow<Map<String, Float>> = _active
    private val _messages = MutableStateFlow<String?>(null)
    val messages: StateFlow<String?> = _messages

    fun consumeMessage() { _messages.value = null }

    /** videoId → where the downloaded file is (content URI or path): those play without the network. */
    private val registryFile = File(context.filesDir, "downloads.json")
    private val _saved = MutableStateFlow(loadRegistry())
    val saved: StateFlow<Map<String, String>> = _saved
    private val gate = Semaphore(2)

    fun download(track: YtTrack) {
        if (track.videoId in _active.value) return
        _active.value = _active.value + (track.videoId to 0f)
        _messages.value = "Скачиваю «${track.title}»…"
        scope.launch {
            val result = runCatching { gate.withPermit { save(track) } }
            result.exceptionOrNull()?.let { android.util.Log.w("Downloader", "download ${track.videoId} failed", it) }
            _active.value = _active.value - track.videoId
            _messages.value = result.fold(
                { "Скачано: Music/$FOLDER/$it" },
                { "Не удалось скачать «${track.title}»: ${it.message}" },
            )
        }
    }

    /** A whole playlist, two at a time, skipping what is already on the phone. One message at the end. */
    /** [note] goes after the first message, e.g. where the playlist was kept. */
    fun downloadAll(tracks: List<YtTrack>, name: String, note: String? = null) {
        val todo = tracks.distinctBy { it.videoId }.filter { localUri(it.videoId) == null && it.videoId !in _active.value }
        if (todo.isEmpty()) { _messages.value = "«$name» уже скачан" + (note?.let { " · $it" } ?: ""); return }
        _messages.value = "Скачиваю «$name»: ${todo.size} треков" + (note?.let { " · $it" } ?: ". Прогресс — в меню ⋮ у треков")
        _active.value = _active.value + todo.associate { it.videoId to 0f }
        scope.launch {
            val results = todo.map { t ->
                async {
                    val r = runCatching { gate.withPermit { save(t) } }
                    r.exceptionOrNull()?.let { android.util.Log.w("Downloader", "download ${t.videoId} failed", it) }
                    _active.value = _active.value - t.videoId
                    r.exceptionOrNull()
                }
            }.awaitAll()
            val ok = results.count { it == null }
            val reason = results.firstNotNullOfOrNull { it?.message }
            _messages.value = "«$name»: скачано $ok из ${todo.size}" +
                if (ok < todo.size) " · не удалось" + (reason?.let { ": $it" } ?: ", попробуй ещё раз") else ""
        }
    }

    /** The downloaded copy of [videoId], if it is still there. */
    fun localUri(videoId: String): android.net.Uri? {
        val where = _saved.value[videoId] ?: return null
        val uri = if (where.startsWith("content://")) android.net.Uri.parse(where) else android.net.Uri.fromFile(File(where))
        val exists = runCatching {
            if (uri.scheme == "file") File(uri.path!!).exists()
            else context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count > 0 } == true
        }.getOrDefault(false)
        if (!exists) forget(videoId)
        return uri.takeIf { exists }
    }

    @Synchronized
    private fun remember(videoId: String, where: String) {
        _saved.value = _saved.value + (videoId to where)
        runCatching { dev.primecd.library.writeAtomically(registryFile, JSONObject(_saved.value as Map<*, *>).toString()) }
    }

    @Synchronized
    private fun forget(videoId: String) {
        _saved.value = _saved.value - videoId
        runCatching { dev.primecd.library.writeAtomically(registryFile, JSONObject(_saved.value as Map<*, *>).toString()) }
    }

    private fun loadRegistry(): Map<String, String> = runCatching {
        val o = JSONObject(registryFile.readText())
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    /** The whole file over SABR into [temp]; returns its MIME type. */
    private fun fetchSabr(videoId: String, temp: File, progressKey: String = videoId): String {
        val info = sabr.open(videoId, preferM4a = true)
        java.io.RandomAccessFile(temp, "rw").use { raf ->
            raf.setLength(0)
            var done = 0L
            sabr.fetch(info, { false }) { offset, bytes, count ->
                raf.seek(offset)
                raf.write(bytes, 0, count)
                done += count
                if (info.format.contentLength > 0) _active.value = _active.value + (progressKey to (done.toFloat() / info.format.contentLength))
            }
        }
        return info.format.mime
    }

    /** Song and artist for the file: YouTube titles carry the artist, other services keep them apart. */
    private fun names(track: YtTrack): Pair<String, String> =
        if (dev.primecd.ytm.isForeign(track.videoId)) track.title to track.artist
        else dev.primecd.playback.cleanVideoTitle(track.title, track.artist)

    /** A track of Яндекс (MP3) or VK (HLS, put together into one MP3), tagged with ID3. */
    private fun saveForeign(track: YtTrack, source: dev.primecd.sources.MusicSource): String {
        val stream = source.stream(track.videoId.substringAfter('.'))
        if (stream.preview) {
            // Without Плюс Яндекс gives 30 seconds: the whole song comes from YouTube, named as in Яндекс.
            val yt = dev.primecd.App.instance.twins.find(track) ?: throw IOException("без Яндекс Плюса трек целиком не найден на YouTube")
            return saveYouTube(track, yt)
        }
        val temp = File(context.cacheDir, "download-${track.videoId}.part")
        val tagged = File(context.cacheDir, "download-${track.videoId}.tagged")
        try {
            val format = if (stream.hls) temp.outputStream().buffered().use { out ->
                val headers = if (source.key == "vk") mapOf("User-Agent" to dev.primecd.sources.VkMusic.UA) else emptyMap()
                dev.primecd.library.HlsAudio.download(client, stream.url, headers, out) { _active.value = _active.value + (track.videoId to it) }
            } else {
                temp.outputStream().use { fetch(stream.url, it, track.videoId) }
                dev.primecd.library.HlsAudio.Format.MP3
            }
            val file = runCatching { dev.primecd.library.Id3Tags.write(temp, tagged, tagsOf(track)); tagged }
                .getOrElse { android.util.Log.w("Downloader", "id3", it); temp }
            return store(track, file, format.mime)
        } finally {
            temp.delete()
            tagged.delete()
        }
    }

    private fun save(track: YtTrack): String {
        dev.primecd.App.instance.source(dev.primecd.ytm.sourceOf(track.videoId))?.let { return saveForeign(track, it) }
        return saveYouTube(track, track.videoId)
    }

    /** [track] as given, its sound from the YouTube video [videoId]. */
    private fun saveYouTube(track: YtTrack, videoId: String): String {
        val temp = File(context.cacheDir, "download-${track.videoId}.part")
        // SABR gets the whole file; the direct URL is the fallback (YouTube may cut it at 1 MiB).
        val mime = runCatching { fetchSabr(videoId, temp, track.videoId) }.getOrElse { sabrError ->
            android.util.Log.w("Downloader", "SABR failed, trying direct URL", sabrError)
            val audio = tube.resolve(videoId, preferM4a = true)
            temp.outputStream().use { fetch(audio.url, it, track.videoId) }
            audio.mime
        }
        val tagged = File(context.cacheDir, "download-${track.videoId}.tagged")
        try {
            val file = if (mime == "audio/mp4" && tag(track, temp, tagged)) tagged else temp
            return store(track, file, mime)
        } finally {
            temp.delete()
            tagged.delete()
        }
    }

    /** Title, artist, cover and lyrics inside the M4A, for any player that reads the file. */
    private fun tag(track: YtTrack, src: File, dst: File): Boolean = runCatching {
        dev.primecd.library.Mp4Tags.write(src, dst, tagsOf(track))
    }.getOrElse { android.util.Log.w("Downloader", "tags", it); false }

    private fun tagsOf(track: YtTrack): dev.primecd.library.Mp4Tags.Tags {
        val (song, artist) = names(track)
        val lyrics = runCatching {
            when (val l = dev.primecd.App.instance.lyrics.load(dev.primecd.lyrics.LyricsRequest(
                "ytm:${track.videoId}", song, artist, "", track.durationMs, null))) {
                is dev.primecd.lyrics.LyricsState.Synced -> l.lines.joinToString("\n") { it.text }
                is dev.primecd.lyrics.LyricsState.Plain -> l.lines.joinToString("\n")
                else -> null
            }
        }.getOrNull()
        return dev.primecd.library.Mp4Tags.Tags(song, artist, null, cover(track), lyrics)
    }

    /** A square JPEG cover: the custom one if set, else the YouTube artwork, letterbox cropped. */
    private fun cover(track: YtTrack): ByteArray? = runCatching {
        val custom = dev.primecd.App.instance.covers.find("ytm:${track.videoId}")
        val bytes = if (custom != null) context.contentResolver.openInputStream(custom)!!.use { it.readBytes() } else {
            val url = dev.primecd.ytm.largeThumbnail(track.thumbnail, 800)
                ?: if (dev.primecd.ytm.isForeign(track.videoId)) return null else "https://i.ytimg.com/vi/${track.videoId}/hqdefault.jpg"
            client.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.bytes() }
        }
        val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        // YouTube video thumbnails are 4:3 / 16:9 with bars; the song cover is the square middle.
        val side = minOf(bmp.width, bmp.height)
        val square = android.graphics.Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
        val scaled = if (side > 800) android.graphics.Bitmap.createScaledBitmap(square, 800, 800, true) else square
        java.io.ByteArrayOutputStream().also { scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }.getOrNull()


    private fun store(track: YtTrack, temp: File, mime: String): String {
        val audio = object { val mime = mime }
        // "Artist - Song (Official Video)" from a channel named "Artist" becomes "Artist - Song".
        val (song, artist) = names(track)
        val name = sanitize(listOf(artist, song).filter { it.isNotBlank() && it != "YouTube Music" }.joinToString(" - ")) +
            when (audio.mime) { "audio/mp4" -> ".m4a"; "audio/mpeg" -> ".mp3"; "audio/aac" -> ".aac"; else -> ".webm" }
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.MIME_TYPE, audio.mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/" + FOLDER)
                put(MediaStore.Audio.Media.TITLE, song)
                put(MediaStore.Audio.Media.ARTIST, artist)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw IOException("Нет доступа к папке Music")
            try {
                resolver.openOutputStream(uri)!!.use { out -> temp.inputStream().use { it.copyTo(out) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
                remember(track.videoId, uri.toString())
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), FOLDER).apply { mkdirs() }
            val file = File(dir, name)
            try {
                temp.inputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
            } catch (e: Exception) {
                file.delete()
                throw e
            }
            MediaScannerConnection.scanFile(context, arrayOf(file.path), null, null)
            remember(track.videoId, file.path)
        }
        return name
    }

    private fun fetch(url: String, out: OutputStream, videoId: String) {
        var position = 0L
        var total = Long.MAX_VALUE
        val buffer = ByteArray(64 * 1024)
        while (position < total) {
            val end = minOf(position + CHUNK, total) - 1
            val request = Request.Builder().url(url)
                .header("User-Agent", InnerTube.PLAYER_USER_AGENT)
                .header("Range", "bytes=$position-$end")
                .build()
            client.newCall(request).execute().use { response ->
                if (response.code == 403 && position >= dev.primecd.playback.PoTokenLimit.BYTES) throw dev.primecd.playback.PoTokenLimit()
                if (response.code != 206 && response.code != 200) throw IOException("сервер ответил ${response.code}")
                response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()?.let { total = it }
                val body = response.body ?: throw IOException("пустой ответ")
                val input = body.byteStream()
                var read = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    read += n
                }
                if (read == 0L) throw IOException("поток оборвался")
                position += read
                if (response.code == 200) total = position
            }
            if (total != Long.MAX_VALUE) _active.value = _active.value + (videoId to (position.toFloat() / total))
        }
    }

    private fun sanitize(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(120).ifEmpty { "track" }

    companion object {
        /** Folder under Music/ where downloads go. */
        const val FOLDER = "Prime CD"
        private const val CHUNK = 1L shl 20
    }
}
