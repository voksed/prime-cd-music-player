package dev.primecd.library

import android.net.Uri
import dev.primecd.App
import dev.primecd.ytm.BrowseTarget
import dev.primecd.ytm.YtTrack
import dev.primecd.ytm.YtmItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** A track as another service lists it, to be found on YouTube. */
data class Wanted(val artist: String, val title: String, val durationMs: Long? = null) {
    val label get() = if (artist.isBlank()) title else "$artist — $title"
}

/** What a link or a pasted list holds: tracks to find, or YouTube tracks ready as they are. */
data class ImportSource(val service: String, val title: String?, val wanted: List<Wanted>, val ready: List<YtTrack> = emptyList())

class ImportException(message: String) : Exception(message)

/**
 * Moves playlists in from other services. Spotify, Яндекс Музыка, Apple Music and Deezer
 * links are read without signing in; anything else comes as a CSV export or a pasted list.
 * Every track is then looked up on YouTube and the result saved as a playlist on the phone.
 */
class Importer(private val app: App, private val http: OkHttpClient) {

    data class Progress(val title: String, val done: Int, val total: Int, val found: Int)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress
    private var job: Job? = null

    /** [input] is a link or a list of tracks, one per line (or CSV). */
    fun start(input: String, name: String?) = run(name) { read(input) }

    fun startFile(uri: Uri, name: String?) = run(name) {
        val text = app.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw ImportException("Не удалось открыть файл")
        val fileName = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')
        parseText(text.removePrefix("﻿"), "файла").let { it.copy(title = it.title ?: fileName) }
    }

    fun cancel() {
        job?.cancel()
        _progress.value = null
        app.player.say("Импорт остановлен")
    }

    private fun run(name: String?, read: suspend () -> ImportSource) {
        if (job?.isActive == true) { app.player.say("Импорт уже идёт"); return }
        job = scope.launch {
            _progress.value = Progress("Читаю список…", 0, 0, 0)
            val result = runCatching {
                val source = withContext(Dispatchers.IO) { read() }
                if (source.wanted.isEmpty() && source.ready.isEmpty()) throw ImportException("В списке нет треков")
                val title = name?.takeIf { it.isNotBlank() } ?: source.title ?: "Импорт из ${source.service}"
                val (found, missing) = withContext(Dispatchers.IO) { match(source, title) }
                val pl = app.playlists.create(title, source.ready + found, source.service, missing)
                val total = source.ready.size + source.wanted.size
                "«${pl.name}»: ${pl.tracks.size} из $total треков" + if (missing.isNotEmpty()) " · не найдено ${missing.size}" else ""
            }
            _progress.value = null
            result.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) return@launch }
            app.player.say(result.getOrElse { e ->
                when (e) {
                    is ImportException -> e.message!!
                    is IOException -> "Нет связи: ${e.message ?: "сервис не ответил"}"
                    else -> "Импорт не удался: ${e.message ?: e.javaClass.simpleName}"
                }
            })
        }
    }

    /** Finds every wanted track on YouTube, a few at a time, keeping the source order. */
    private suspend fun match(source: ImportSource, title: String): Pair<List<YtTrack>, List<String>> {
        val total = source.wanted.size
        val done = AtomicInteger()
        val found = AtomicInteger()
        _progress.value = Progress(title, 0, total, 0)
        val gate = Semaphore(PARALLEL)
        // Tracks are looked up in the service chosen in «Онлайн» (VK only once signed in), else on YouTube.
        val chosen = app.source(app.settings.source.value)?.takeIf { it.key == "ym" || it.account.value != null }
        val find: (Wanted) -> YtTrack? = { w ->
            if (chosen != null) app.innerTube.match(w.artist, w.title, w.durationMs, chosen::searchTracks)
            else app.innerTube.match(w.artist, w.title, w.durationMs)
        }
        val results = kotlinx.coroutines.coroutineScope {
            source.wanted.map { w ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        // One more try after a pause: a busy network drops a search now and then.
                        val hit = runCatching { find(w) }
                            .recoverCatching { kotlinx.coroutines.delay(1500); find(w) }
                            .getOrNull()
                        if (hit != null) found.incrementAndGet()
                        _progress.value = Progress(title, done.incrementAndGet(), total, found.get())
                        w to hit
                    }
                }
            }.awaitAll()
        }
        return results.mapNotNull { it.second } to results.filter { it.second == null }.map { it.first.label }
    }

    // --- Reading sources ----------------------------------------------------------------------

    internal fun read(input: String): ImportSource {
        val text = input.trim()
        if (text.isEmpty()) throw ImportException("Вставь ссылку на плейлист или список треков")
        val firstLine = text.lineSequence().first().trim()
        val isLink = (firstLine.startsWith("http://") || firstLine.startsWith("https://")) && text.lines().count { it.isNotBlank() } == 1
        if (!isLink) return parseText(text, "списка")
        var url = Uri.parse(firstLine)
        if (url.host.orEmpty() in SHORT_HOSTS) url = expand(firstLine)
        val host = url.host.orEmpty().removePrefix("www.")
        return when {
            host == "open.spotify.com" || host == "play.spotify.com" -> spotify(url)
            host.startsWith("music.yandex.") -> yandex(url)
            host == "music.apple.com" || host == "itunes.apple.com" -> apple(firstLine)
            host == "deezer.com" || host.endsWith(".deezer.com") -> deezer(url)
            host in YOUTUBE_HOSTS -> youtube(firstLine)
            host.contains("soundcloud") || host.contains("vk.com") || host.contains("vk.ru") || host.contains("boom.ru") ->
                throw ImportException("Эта площадка не отдаёт плейлисты без входа. Выгрузи плейлист в CSV (TuneMyMusic, Soundiiz) или вставь список треков текстом")
            else -> throw ImportException("Ссылка не распознана. Подходят Spotify, Яндекс Музыка, Apple Music, Deezer и YouTube")
        }
    }

    /** Follows a share link (spotify.link, link.deezer.com…) to the page it stands for. */
    private fun expand(link: String): Uri {
        val request = Request.Builder().url(link).header("User-Agent", UA).build()
        http.newCall(request).execute().use { r ->
            val final = r.request.url.toString()
            if (KNOWN.any { it in final }) return Uri.parse(final)
            val body = r.body?.string().orEmpty()
            val inside = Regex("https://(?:open\\.spotify\\.com|www\\.deezer\\.com|music\\.yandex\\.[a-z]+|music\\.apple\\.com)/[^\"'<>\\s]+")
                .find(body)?.value ?: throw ImportException("Короткая ссылка не открылась. Вставь полную ссылку на плейлист")
            return Uri.parse(inside.replace("\\/", "/"))
        }
    }

    private fun get(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", UA).header("Accept-Language", "ru,en;q=0.8").build()
        http.newCall(request).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (r.code == 404) throw ImportException("Плейлист не найден. Он открыт для всех?")
            if (!r.isSuccessful) throw IOException("ответ ${r.code}")
            return body
        }
    }

    /** `open.spotify.com/{playlist|album|track}/{id}`: the embed page carries the track list. */
    private fun spotify(url: Uri): ImportSource {
        val segs = url.pathSegments.filterNot { it.startsWith("intl-") || it == "embed" }
        val type = segs.getOrNull(0)?.takeIf { it in setOf("playlist", "album", "track") }
            ?: throw ImportException("Нужна ссылка Spotify на плейлист, альбом или трек. «Любимые треки» Spotify не открывает: выгрузи их в CSV через exportify.app")
        val id = segs.getOrNull(1) ?: throw ImportException("Ссылка Spotify без идентификатора")
        val html = get("https://open.spotify.com/embed/$type/$id")
        val json = Regex("<script id=\"__NEXT_DATA__\" type=\"application/json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1) ?: throw ImportException("Spotify не отдал плейлист. Он открыт для всех?")
        val entity = JSONObject(json).optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("state")
            ?.optJSONObject("data")?.optJSONObject("entity") ?: throw ImportException("Spotify не отдал плейлист. Он открыт для всех?")
        val title = entity.optString("name").ifEmpty { entity.optString("title") }.takeIf { it.isNotEmpty() }
        val list = entity.optJSONArray("trackList")
        val wanted = if (list != null) (0 until list.length()).mapNotNull { i ->
            val t = list.optJSONObject(i) ?: return@mapNotNull null
            // Spotify joins artists with ", ".
            Wanted(t.optString("subtitle").split(',').first().trim { it.isWhitespace() || it == ' ' },
                t.optString("title"), t.optLong("duration").takeIf { it > 0 })
        } else listOf(Wanted(names(entity.optJSONArray("artists")), title ?: "", entity.optLong("duration").takeIf { it > 0 }))
        return ImportSource("Spotify", if (type == "track") null else title, wanted.filter { it.title.isNotBlank() })
    }

    /** Яндекс Музыка: the public API answers for open playlists and albums. */
    private fun yandex(url: Uri): ImportSource {
        val s = url.pathSegments
        fun api(path: String) = JSONObject(get("https://api.music.yandex.net$path")).let { root ->
            root.optJSONObject("error")?.let { throw ImportException("Яндекс Музыка: ${it.optString("message").ifEmpty { "плейлист закрыт" }}") }
            root.opt("result") ?: throw ImportException("Яндекс Музыка не отдала плейлист")
        }
        return when {
            s.size >= 4 && s[0] == "users" && s[2] == "playlists" ->
                yandexPlaylist(api("/users/${Uri.encode(s[1])}/playlists/${Uri.encode(s[3])}") as JSONObject)
            s.size >= 2 && s[0] == "playlists" -> yandexPlaylist(api("/playlist/${Uri.encode(s[1])}") as JSONObject)
            s.size >= 4 && s[0] == "album" && s[2] == "track" ->
                ImportSource("Яндекс Музыка", null, yandexTracks(api("/tracks/${Uri.encode(s[3])}") as JSONArray))
            s.size >= 2 && s[0] == "album" -> {
                val album = api("/albums/${Uri.encode(s[1])}/with-tracks") as JSONObject
                val volumes = album.optJSONArray("volumes") ?: JSONArray()
                val tracks = (0 until volumes.length()).flatMap { yandexTracks(volumes.optJSONArray(it) ?: JSONArray()) }
                ImportSource("Яндекс Музыка", album.optString("title").takeIf { it.isNotEmpty() }, tracks)
            }
            else -> throw ImportException("Нужна ссылка Яндекс Музыки на плейлист или альбом")
        }
    }

    private fun yandexPlaylist(pl: JSONObject): ImportSource {
        val items = pl.optJSONArray("tracks") ?: JSONArray()
        val full = JSONArray()
        val bare = mutableListOf<String>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val track = item.optJSONObject("track")
            if (track != null) full.put(track) else item.opt("id")?.toString()?.let(bare::add)
        }
        // Long playlists list only ids past a point; fetch those in batches.
        bare.chunked(200).forEach { ids ->
            val request = Request.Builder().url("https://api.music.yandex.net/tracks").header("User-Agent", UA)
                .post(FormBody.Builder().add("track-ids", ids.joinToString(",")).build()).build()
            runCatching {
                http.newCall(request).execute().use { r -> JSONObject(r.body?.string().orEmpty()).optJSONArray("result") }
            }.getOrNull()?.let { arr -> for (j in 0 until arr.length()) full.put(arr.opt(j)) }
        }
        return ImportSource("Яндекс Музыка", pl.optString("title").takeIf { it.isNotEmpty() }, yandexTracks(full))
    }

    private fun yandexTracks(arr: JSONArray) = (0 until arr.length()).mapNotNull { i ->
        val t = arr.optJSONObject(i) ?: return@mapNotNull null
        val version = t.optString("version").takeIf { it.isNotEmpty() }
        Wanted(names(t.optJSONArray("artists")), t.optString("title") + (version?.let { " ($it)" } ?: ""),
            t.optLong("durationMs").takeIf { it > 0 })
    }.filter { it.title.isNotBlank() }

    /** Apple Music pages embed their data as JSON. */
    private fun apple(link: String): ImportSource {
        val html = get(link)
        val json = Regex("<script type=\"application/json\" id=\"serialized-server-data\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1) ?: throw ImportException("Apple Music не отдал плейлист. Он открыт для всех?")
        var title: String? = null
        var headerArtist = ""
        val wanted = mutableListOf<Wanted>()
        fun scan(n: Any?) {
            when (n) {
                is JSONArray -> for (i in 0 until n.length()) scan(n.opt(i))
                is JSONObject -> {
                    val kind = n.optString("itemKind")
                    val items = n.optJSONArray("items")
                    if (items != null && kind.isNotEmpty()) {
                        for (i in 0 until items.length()) {
                            val it = items.optJSONObject(i) ?: continue
                            when {
                                kind.contains("DetailHeader", ignoreCase = true) && title == null -> {
                                    title = it.optString("title").takeIf { t -> t.isNotEmpty() }
                                    headerArtist = it.optJSONArray("subtitleLinks")?.optJSONObject(0)?.optString("title").orEmpty()
                                }
                                kind.contains("track", ignoreCase = true) && it.has("title") -> wanted += Wanted(
                                    it.optString("artistName").ifEmpty {
                                        it.optJSONArray("subtitleLinks")?.optJSONObject(0)?.optString("title").orEmpty().ifEmpty { headerArtist }
                                    },
                                    it.optString("title"), it.optLong("duration").takeIf { d -> d > 0 })
                            }
                        }
                        return
                    }
                    for (key in n.keys()) scan(n.opt(key))
                }
            }
        }
        scan(JSONObject(json))
        return ImportSource("Apple Music", title, wanted.filter { it.title.isNotBlank() })
    }

    /** Deezer has an open API for playlists, albums and tracks. */
    private fun deezer(url: Uri): ImportSource {
        val s = url.pathSegments.dropWhile { it.length == 2 } // "/ru/playlist/…"
        val type = s.getOrNull(0)?.takeIf { it in setOf("playlist", "album", "track") }
            ?: throw ImportException("Нужна ссылка Deezer на плейлист или альбом")
        val id = s.getOrNull(1)?.takeIf { it.all(Char::isDigit) } ?: throw ImportException("Ссылка Deezer без номера")
        fun api(path: String): JSONObject = JSONObject(get("https://api.deezer.com$path")).also { root ->
            root.optJSONObject("error")?.let { throw ImportException("Deezer: ${it.optString("message").ifEmpty { "плейлист закрыт" }}") }
        }
        fun track(t: JSONObject) = Wanted(t.optJSONObject("artist")?.optString("name").orEmpty(), t.optString("title"),
            t.optLong("duration").takeIf { it > 0 }?.times(1000))
        if (type == "track") return ImportSource("Deezer", null, listOf(track(api("/track/$id"))))
        val head = api("/$type/$id")
        val wanted = mutableListOf<Wanted>()
        var next: String? = "/$type/$id/tracks?limit=100"
        while (next != null && wanted.size < MAX_TRACKS) {
            val page = api(next)
            val data = page.optJSONArray("data") ?: break
            for (i in 0 until data.length()) data.optJSONObject(i)?.let { wanted += track(it) }
            next = page.optString("next").takeIf { it.startsWith("https://api.deezer.com") }?.removePrefix("https://api.deezer.com")
        }
        return ImportSource("Deezer", head.optString("title").takeIf { it.isNotEmpty() }, wanted)
    }

    /** A YouTube or YouTube Music playlist: already playable, so it is copied as it is. */
    private fun youtube(link: String): ImportSource {
        val target = BrowseTarget.fromInput(link).getOrElse { throw ImportException(it.message ?: "Ссылка YouTube не распознана") }
        val tracks = mutableListOf<YtTrack>()
        var page = app.catalog.page(target)
        val title = page.title.takeIf { it.isNotBlank() && it != "Прямая ссылка" }
        for (round in 0 until 30) {
            page.shelves.flatMap { it.items }.filterIsInstance<YtmItem.Track>().forEach { tracks += it.track }
            val token = page.shelves.firstNotNullOfOrNull { it.continuation } ?: break
            page = runCatching { app.catalog.page(target, token) }.getOrNull() ?: break
        }
        return ImportSource("YouTube", title, emptyList(), tracks.distinctBy { it.videoId })
    }

    private fun names(arr: JSONArray?): String =
        (0 until (arr?.length() ?: 0)).mapNotNull { arr!!.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotEmpty() } }.firstOrNull() ?: ""

    companion object {
        private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
        private const val PARALLEL = 4
        const val MAX_TRACKS = 1000
        private val SHORT_HOSTS = setOf("spotify.link", "link.deezer.com", "deezer.page.link", "dzr.page.link", "apple.co")
        private val YOUTUBE_HOSTS = setOf("youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be")
        private val KNOWN = listOf("open.spotify.com", "deezer.com/", "music.yandex.", "music.apple.com")

        /**
         * A pasted list or a file: CSV exports (Exportify, TuneMyMusic, Soundiiz) by their
         * header, otherwise one track per line as "Artist - Title".
         */
        fun parseText(text: String, from: String): ImportSource {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) throw ImportException("В списке нет треков")
            val csv = csvTracks(lines)
            val wanted = csv ?: lines.mapNotNull(::lineTrack)
            return ImportSource(if (csv != null) "CSV" else "списка", null, wanted.take(MAX_TRACKS))
        }

        private fun csvTracks(lines: List<String>): List<Wanted>? {
            val header = lines.first()
            val sep = listOf(',', ';', '\t').maxByOrNull { c -> header.count { it == c } } ?: return null
            if (header.count { it == sep } == 0) return null
            val cols = splitCsv(header, sep).map { it.lowercase().trim() }
            val titleCol = cols.indexOfFirst { it in TITLE_HEADERS }.takeIf { it >= 0 }
                ?: cols.indexOfFirst { c -> TITLE_HEADERS.any { c.contains(it) } && !c.contains("album") && !c.contains("playlist") && !c.contains("artist") }
                    .takeIf { it >= 0 } ?: return null
            val artistCol = cols.indexOfFirst { it.contains("artist") || it.contains("исполнител") }
            val durCol = cols.indexOfFirst { it.contains("duration") || it.contains("длительн") }
            return lines.drop(1).mapNotNull { line ->
                val cells = splitCsv(line, sep)
                val title = cells.getOrNull(titleCol)?.trim().orEmpty()
                if (title.isEmpty()) return@mapNotNull null
                val artist = cells.getOrNull(artistCol)?.trim().orEmpty().split(Regex("[,;&]| feat\\. ")).first().trim()
                val ms = cells.getOrNull(durCol)?.trim()?.let { d ->
                    d.toLongOrNull()?.let { if (it < 10_000) it * 1000 else it }
                        ?: d.split(':').takeIf { it.size in 2..3 }?.mapNotNull(String::toLongOrNull)?.takeIf { it.size >= 2 }
                            ?.fold(0L) { acc, v -> acc * 60 + v }?.times(1000)
                }
                Wanted(artist, title, ms)
            }
        }

        private val TITLE_HEADERS = setOf("track name", "track", "title", "song", "song name", "name", "название", "трек")

        private fun splitCsv(line: String, sep: Char): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var quoted = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    c == '"' && quoted && line.getOrNull(i + 1) == '"' -> { cur.append('"'); i++ }
                    c == '"' -> quoted = !quoted
                    c == sep && !quoted -> { out += cur.toString(); cur.clear() }
                    else -> cur.append(c)
                }
                i++
            }
            out += cur.toString()
            return out
        }

        /** "1. Artist - Title", "Artist — Title (3:45)" or just a title. */
        private fun lineTrack(raw: String): Wanted? {
            var line = raw.replace(Regex("^\\s*\\d{1,4}\\s*[.)\\]]\\s*"), "").trim()
            var ms: Long? = null
            Regex("[\\[(]?(\\d{1,2}):(\\d{2})[\\])]?\\s*$").find(line)?.let { m ->
                ms = (m.groupValues[1].toLong() * 60 + m.groupValues[2].toLong()) * 1000
                line = line.removeRange(m.range).trim()
            }
            if (line.isEmpty() || line.startsWith("http")) return null
            val dash = Regex("\\s[-–—]\\s").find(line)
            return if (dash != null) Wanted(line.substring(0, dash.range.first).trim(), line.substring(dash.range.last + 1).trim(), ms)
            else Wanted("", line, ms)
        }
    }
}
