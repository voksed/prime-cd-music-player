package dev.primecd.ytm

import android.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Audio over SABR, the protocol youtube.com's own player streams with: protobuf requests
 * (VideoPlaybackAbrRequest) answered by UMP-framed parts, media arriving as segments that
 * are byte ranges of the original file. Field numbers follow LuanRT/googlevideo's protos.
 */
class SabrStream(baseClient: OkHttpClient, private val web: YouTubeWeb) {
    private val client = baseClient.newBuilder().readTimeout(30, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).build()

    class SabrException(message: String) : IOException(message)

    data class Format(val itag: Int, val lastModified: Long, val xtags: String?, val mime: String, val contentLength: Long, val durationMs: Long)

    data class Info(
        val videoId: String,
        val url: String,
        val ustreamerConfig: ByteArray,
        val format: Format,
        val title: String?,
        val author: String?,
        /** PO token minted for this video; googlevideo accepts it for SABR (protection status 1). */
        val poToken: ByteArray,
    )

    /** Player request as the WEB client, with the PO token and a deciphered streaming URL. */
    fun open(videoId: String, preferM4a: Boolean = false): Info = runBlocking {
        val pot = web.poToken(videoId)
        val visitor = web.visitorData ?: throw SabrException("нет visitorData")
        val js = web.player()
        val body = JSONObject()
            .put("videoId", videoId)
            .put("context", JSONObject().put("client", JSONObject()
                .put("clientName", "WEB").put("clientVersion", YouTubeWeb.CLIENT_VERSION)
                .put("hl", "en").put("visitorData", visitor)))
            .put("playbackContext", JSONObject().put("contentPlaybackContext", JSONObject()
                .put("signatureTimestamp", js.signatureTimestamp).put("vis", 0).put("splay", false)))
            .put("serviceIntegrityDimensions", JSONObject().put("poToken", pot))
            .put("contentCheckOk", true).put("racyCheckOk", true)
        val root = client.newCall(Request.Builder().url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", YouTubeWeb.USER_AGENT)
            .header("X-Goog-Visitor-Id", visitor)
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", YouTubeWeb.CLIENT_VERSION)
            .header("Origin", "https://www.youtube.com")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build())
            .execute().use { JSONObject(it.body?.string().orEmpty()) }
        val status = root.ptr("/playabilityStatus/status") as? String
        if (status != "OK") throw SabrException("YouTube: ${(root.ptr("/playabilityStatus/reason") as? String) ?: status}")
        dev.primecd.playback.Sound.noteLoudness(videoId, root)
        val url = root.ptr("/streamingData/serverAbrStreamingUrl") as? String ?: throw SabrException("нет SABR-адреса")
        val config = root.ptr("/playerConfig/mediaCommonConfig/mediaUstreamerRequestConfig/videoPlaybackUstreamerConfig") as? String
            ?: throw SabrException("нет ustreamer-конфига")
        val formats = root.ptr("/streamingData/adaptiveFormats") as? JSONArray ?: throw SabrException("нет форматов")
        val audio = (0 until formats.length()).map { formats.getJSONObject(it) }
            .filter { it.optString("mimeType").startsWith("audio/") && it.has("lastModified") }
            // The default track only: dubbed and descriptive tracks carry an audioTrack id.
            .filter { !it.has("audioTrack") || it.optJSONObject("audioTrack")?.optBoolean("audioIsDefault") == true }
        val pick = audio.filter { !preferM4a || it.optString("mimeType").startsWith("audio/mp4") }.ifEmpty { audio }
            .maxWithOrNull(compareBy<JSONObject> { it.optLong("bitrate") }.thenBy { it.optString("mimeType").startsWith("audio/webm") })
            ?: throw SabrException("нет аудиоформата")
        Info(
            videoId = videoId,
            url = web.decipherUrl(url),
            ustreamerConfig = Base64.decode(config, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP),
            format = Format(
                itag = pick.getInt("itag"),
                lastModified = pick.getString("lastModified").toLong(),
                xtags = pick.optString("xtags").takeIf { it.isNotEmpty() },
                mime = pick.getString("mimeType").substringBefore(';'),
                contentLength = pick.optString("contentLength").toLongOrNull() ?: 0,
                durationMs = pick.optString("approxDurationMs").toLongOrNull() ?: 0,
            ),
            title = root.ptr("/videoDetails/title") as? String,
            author = (root.ptr("/videoDetails/author") as? String)?.removeSuffix(" - Topic"),
            poToken = Base64.decode(pot, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP),
        )
    }

    /**
     * Streams the whole file: [write] gets (byte offset in the file, bytes, count) as segments
     * arrive. Returns when the last segment is in; throws on errors or when [cancelled].
     */
    fun fetch(start: Info, cancelled: () -> Boolean, write: (Long, ByteArray, Int) -> Unit) {
        var info = start
        var url = info.url
        val f = info.format
        val formatId = Proto().int(1, f.itag.toLong()).int(2, f.lastModified).apply { f.xtags?.let { str(3, it) } }.bytes()
        var cookie: ByteArray? = null
        var initDone = false
        val segments = sortedMapOf<Int, LongArray>() // segment number → (startMs, durationMs)
        var endSegment: Long? = null
        var written = 0L
        var rn = 0
        var idle = 0
        var reloads = 0
        var rejects = 0
        var reattests = 0
        var pot = info.poToken
        val started = System.currentTimeMillis()

        while (true) {
            if (cancelled()) throw SabrException("отменено")
            val elapsed = System.currentTimeMillis() - started
            val playerMs = segments.values.lastOrNull()?.let { it[0] + it[1] } ?: 0L
            val abr = Proto().int(22, 0).int(28, playerMs).int(29, elapsed).int(34, 2).int(36, elapsed)
                .int(39, elapsed).int(40, 1).int(46, 0).int(71, 1).int(85, 0)
            val req = Proto().msg(1, abr)
            if (initDone) req.raw(2, formatId)
            if (segments.isNotEmpty()) {
                val first = segments.firstKey()
                val last = segments.lastKey()
                val startMs = segments.getValue(first)[0]
                val durMs = segments.getValue(last).let { it[0] + it[1] } - startMs
                req.msg(3, Proto().raw(1, formatId).int(2, startMs).int(3, durMs).int(4, first.toLong()).int(5, last.toLong())
                    .msg(6, Proto().int(1, startMs).int(2, durMs).int(3, 1000)))
            }
            req.raw(5, info.ustreamerConfig)
            req.raw(16, formatId)
            val ctx = Proto().msg(1, Proto().str(1, "en").int(16, 1).str(17, YouTubeWeb.CLIENT_VERSION))
            ctx.raw(2, pot)
            cookie?.let { ctx.raw(3, it) }
            req.msg(19, ctx)

            val request = Request.Builder().url(url + (if ('?' in url) "&" else "?") + "rn=$rn")
                .header("User-Agent", YouTubeWeb.USER_AGENT)
                .header("Accept", "application/vnd.yt-ump")
                .header("Accept-Encoding", "identity")
                .post(req.bytes().toRequestBody("application/x-protobuf".toMediaType()))
                .build()
            rn++
            var media = 0
            var backoff = 0L
            var reload = false
            var protection = 0
            var maxRetries = 5
            val headers = HashMap<Long, LongArray>() // header id → (file offset, bytes so far)
            client.newCall(request).execute().use { resp ->
                if (resp.code != 200) throw SabrException("googlevideo ответил ${resp.code}")
                val input = resp.body?.byteStream() ?: throw SabrException("пустой ответ")
                while (true) {
                    val type = readUmpVarint(input) ?: break
                    val size = readUmpVarint(input) ?: throw SabrException("оборванный UMP")
                    val part = readFully(input, size.toInt())
                    when (type.toInt()) {
                        20 -> { // MEDIA_HEADER
                            val h = ProtoReader(part).fields()
                            val id = h.long(1) ?: 0
                            val offset = h.long(6) ?: 0
                            headers[id] = longArrayOf(offset, 0)
                            if ((h.long(8) ?: 0) != 0L) initDone = true
                            else h.long(9)?.let { num ->
                                var startMs = h.long(11)
                                var durMs = h.long(12)
                                if ((startMs == null || durMs == null) && h.bytes(15) != null) {
                                    val tr = ProtoReader(h.bytes(15)!!).fields()
                                    val scale = (tr.long(3) ?: 1000).coerceAtLeast(1)
                                    startMs = (tr.long(1) ?: 0) * 1000 / scale
                                    durMs = (tr.long(2) ?: 0) * 1000 / scale
                                }
                                segments[num.toInt()] = longArrayOf(startMs ?: 0, durMs ?: 0)
                            }
                        }
                        21 -> { // MEDIA: header id, then bytes
                            val r = ProtoReader(part)
                            val id = r.varint()
                            val h = headers[id] ?: continue
                            val n = part.size - r.pos
                            write(h[0] + h[1], part.copyOfRange(r.pos, part.size), n)
                            h[1] += n
                            written += n
                            media += n
                        }
                        35 -> { // NEXT_REQUEST_POLICY
                            val p = ProtoReader(part).fields()
                            p.bytes(7)?.let { cookie = it }
                            backoff = p.long(4) ?: 0
                        }
                        42 -> ProtoReader(part).fields().long(4)?.let { endSegment = it } // FORMAT_INITIALIZATION_METADATA
                        43 -> ProtoReader(part).fields().bytes(1)?.let { url = String(it) } // SABR_REDIRECT
                        44 -> { // SABR_ERROR
                            val e = ProtoReader(part).fields()
                            throw SabrException("SABR: ${e.bytes(1)?.let { String(it) } ?: "ошибка"} ${e.long(2) ?: ""}")
                        }
                        46 -> reload = true // RELOAD_PLAYER_RESPONSE
                        58 -> { // STREAM_PROTECTION_STATUS: 1 ok, 2 attestation pending, 3 rejected
                            val p = ProtoReader(part).fields()
                            protection = (p.long(1) ?: 0).toInt()
                            maxRetries = (p.long(2) ?: 5).toInt().coerceAtLeast(1)
                        }
                    }
                }
            }
            val last = segments.lastKeyOrNull()
            if (endSegment != null && last != null && last >= endSegment!!) return
            // Bytes received can exceed the file size when a segment is sent twice; only the
            // last segment number says the file is complete.
            // Like youtube.com's player: on "pending" or "rejected" mint a fresh token and go on.
            if (protection == 2 || protection == 3) {
                if (protection == 3 && ++rejects >= maxRetries) throw SabrException("YouTube отклонил PO-токен $rejects раз")
                pot = Base64.decode(runBlocking { web.poToken(info.videoId) }, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
            }
            if (reload) {
                if (++reloads > 3) throw SabrException("YouTube всё время просит перезагрузить плеер")
                info = open(info.videoId).let { fresh ->
                    if (fresh.format.itag != f.itag || fresh.format.lastModified != f.lastModified) throw SabrException("формат сменился")
                    fresh
                }
                url = info.url
                continue
            }
            idle = if (media == 0) idle + 1 else 0
            // Fresh tokens from the same attestation did not help: attest once more and go on.
            if (idle >= 4 && protection == 2 && reattests < 2) {
                reattests++
                idle = 0
                runBlocking { web.reattest() }
                pot = Base64.decode(runBlocking { web.poToken(info.videoId) }, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
                continue
            }
            if (idle > 8) throw SabrException(if (protection == 2) "YouTube не принял PO-токен" else "SABR перестал отдавать данные")
            if (backoff > 0) Thread.sleep(backoff.coerceAtMost(10_000))
        }
    }

    private fun java.util.SortedMap<Int, LongArray>.lastKeyOrNull() = if (isEmpty()) null else lastKey()

    companion object {
        /** UMP's own varint: the first byte's leading ones give the length (googlevideo UmpReader). */
        internal fun readUmpVarint(input: InputStream): Long? {
            val b0 = input.read()
            if (b0 < 0) return null
            val size = when {
                b0 < 0x80 -> 1
                b0 < 0xC0 -> 2
                b0 < 0xE0 -> 3
                b0 < 0xF0 -> 4
                else -> 5
            }
            val rest = IntArray(size - 1) { input.read().also { if (it < 0) throw EOFException() } }
            return when (size) {
                1 -> b0.toLong()
                2 -> ((b0 and 0x3F) or (rest[0] shl 6)).toLong()
                3 -> ((b0 and 0x1F) or (rest[0] shl 5) or (rest[1] shl 13)).toLong()
                4 -> ((b0 and 0x0F) or (rest[0] shl 4) or (rest[1] shl 12) or (rest[2] shl 20)).toLong()
                else -> (rest[0].toLong() or (rest[1].toLong() shl 8) or (rest[2].toLong() shl 16) or (rest[3].toLong() shl 24))
            }
        }

        private fun readFully(input: InputStream, size: Int): ByteArray {
            val out = ByteArray(size)
            var off = 0
            while (off < size) {
                val n = input.read(out, off, size - off)
                if (n < 0) throw EOFException("UMP оборвался")
                off += n
            }
            return out
        }
    }
}

/** Minimal protobuf writer: varints and length-delimited fields. */
internal class Proto {
    private val out = ByteArrayOutputStream()

    private fun varint(value: Long) {
        var v = value
        while (true) {
            if (v and 0x7FL.inv() == 0L) { out.write(v.toInt()); return }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }

    fun int(field: Int, value: Long) = apply { varint((field shl 3).toLong()); varint(value) }
    fun raw(field: Int, data: ByteArray) = apply { varint(((field shl 3) or 2).toLong()); varint(data.size.toLong()); out.write(data) }
    fun str(field: Int, value: String) = raw(field, value.toByteArray())
    fun msg(field: Int, message: Proto) = raw(field, message.bytes())
    fun bytes(): ByteArray = out.toByteArray()
}

/** Minimal protobuf reader. */
internal class ProtoReader(private val buf: ByteArray) {
    var pos = 0

    fun varint(): Long {
        var shift = 0
        var result = 0L
        while (true) {
            val b = buf[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
    }

    class Fields(private val map: Map<Int, List<Any>>) {
        fun long(field: Int) = map[field]?.firstOrNull() as? Long
        fun bytes(field: Int) = map[field]?.firstOrNull() as? ByteArray
    }

    fun fields(): Fields {
        val map = HashMap<Int, MutableList<Any>>()
        while (pos < buf.size) {
            val key = varint()
            val field = (key ushr 3).toInt()
            val value: Any = when ((key and 7).toInt()) {
                0 -> varint()
                2 -> { val n = varint().toInt(); buf.copyOfRange(pos, pos + n).also { pos += n } }
                1 -> { pos += 8; continue }
                5 -> { pos += 4; continue }
                else -> throw IOException("protobuf: wire type ${key and 7}")
            }
            map.getOrPut(field) { mutableListOf() } += value
        }
        return Fields(map)
    }
}
