package dev.primecd.library

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Turns an HLS audio stream (VK) into one plain audio file: fetches the segments,
 * decrypts the AES-128 ones and pulls the audio out of the MPEG-TS packets.
 */
object HlsAudio {
    enum class Format(val mime: String, val ext: String) { MP3("audio/mpeg", "mp3"), AAC("audio/aac", "aac") }

    data class Segment(val url: String, val keyUrl: String?, val iv: ByteArray?, val sequence: Long)

    /** Segments of a media playlist, with the key each one needs. */
    fun parse(playlist: String, base: String): List<Segment> {
        val out = mutableListOf<Segment>()
        var keyUrl: String? = null
        var iv: ByteArray? = null
        var sequence = 0L
        for (raw in playlist.lines()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = attributes(line.substringAfter(':'))
                    if (attrs["METHOD"] == "AES-128") {
                        keyUrl = attrs["URI"]?.let { resolve(base, it) }
                        iv = attrs["IV"]?.removePrefix("0x")?.removePrefix("0X")?.let(::hex)
                    } else { keyUrl = null; iv = null }
                }
                line.isNotEmpty() && !line.startsWith("#") -> {
                    out += Segment(resolve(base, line), keyUrl, iv, sequence)
                    sequence++
                }
            }
        }
        return out
    }

    /** Downloads [playlistUrl] into [out]; [progress] gets 0..1. Returns what the audio is. */
    fun download(http: OkHttpClient, playlistUrl: String, headers: Map<String, String>, out: OutputStream, progress: (Float) -> Unit): Format {
        fun get(url: String): ByteArray = http.newCall(Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build())
            .execute().use { r ->
                if (!r.isSuccessful) throw IOException("сервер ответил ${r.code}")
                r.body?.bytes() ?: throw IOException("пустой ответ")
            }
        var url = playlistUrl
        var text = String(get(url))
        // A master playlist: take its first variant.
        if (text.contains("#EXT-X-STREAM-INF")) {
            val variant = text.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: throw IOException("пустой плейлист")
            url = resolve(url, variant)
            text = String(get(url))
        }
        val segments = parse(text, url)
        if (segments.isEmpty()) throw IOException("в плейлисте нет сегментов")
        val keys = HashMap<String, ByteArray>()
        val demux = TsDemuxer(out)
        segments.forEachIndexed { i, s ->
            var data = get(s.url)
            if (s.keyUrl != null) {
                val key = keys.getOrPut(s.keyUrl) { get(s.keyUrl) }
                val iv = s.iv ?: ByteArray(16).also { b -> for (k in 0 until 8) b[15 - k] = (s.sequence ushr (8 * k)).toByte() }
                data = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                    init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                    doFinal(data)
                }
            }
            if (data.isNotEmpty() && data[0] == 0x47.toByte()) demux.feed(data) else demux.raw(data)
            progress((i + 1).toFloat() / segments.size)
        }
        return demux.format ?: throw IOException("в потоке не нашлось звука")
    }

    private fun attributes(s: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)").findAll(s).forEach { m -> out[m.groupValues[1]] = m.groupValues[2].trim('"') }
        return out
    }

    internal fun resolve(base: String, ref: String): String = java.net.URI(base).resolve(ref).toString()

    private fun hex(s: String): ByteArray {
        val clean = s.padStart(32, '0')
        return ByteArray(16) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /**
     * The audio elementary stream of MPEG-TS: payloads of the first audio PES stream,
     * with the PES headers cut off.
     */
    class TsDemuxer(private val out: OutputStream) {
        private var audioPid = -1
        var format: Format? = null
            private set
        private var pending = ByteArrayOutputStream()
        private var inPes = false

        fun raw(data: ByteArray) {
            if (format == null) format = detect(data, 0)
            out.write(data)
        }

        fun feed(data: ByteArray) {
            var p = 0
            while (p + 188 <= data.size) {
                if (data[p] != 0x47.toByte()) { p++; continue }
                packet(data, p)
                p += 188
            }
            flush()
        }

        private fun packet(d: ByteArray, p: Int) {
            val start = d[p + 1].toInt() and 0x40 != 0
            val pid = ((d[p + 1].toInt() and 0x1F) shl 8) or (d[p + 2].toInt() and 0xFF)
            val afc = (d[p + 3].toInt() shr 4) and 3
            var off = p + 4
            if (afc == 2 || afc == 0) return
            if (afc == 3) off += 1 + (d[p + 4].toInt() and 0xFF)
            if (off >= p + 188) return
            if (start && isAudioPes(d, off) && (audioPid == -1 || audioPid == pid)) {
                audioPid = pid
                flush()
                inPes = true
                val headerLen = d[off + 8].toInt() and 0xFF
                off += 9 + headerLen
                if (off < p + 188) pending.write(d, off, p + 188 - off)
                return
            }
            if (pid == audioPid && inPes) pending.write(d, off, p + 188 - off)
        }

        private fun isAudioPes(d: ByteArray, off: Int): Boolean =
            off + 9 <= d.size && d[off] == 0.toByte() && d[off + 1] == 0.toByte() && d[off + 2] == 1.toByte() &&
                (d[off + 3].toInt() and 0xE0) == 0xC0

        private fun flush() {
            if (pending.size() == 0) return
            val bytes = pending.toByteArray()
            if (format == null) format = detect(bytes, 0)
            out.write(bytes)
            pending = ByteArrayOutputStream()
        }

        private fun detect(b: ByteArray, at: Int): Format? {
            for (i in at until minOf(b.size - 1, at + 4096)) {
                if (b[i] == 0xFF.toByte() && (b[i + 1].toInt() and 0xE0) == 0xE0) {
                    // ADTS has layer bits 00; MPEG audio layer III has 01.
                    return if (b[i + 1].toInt() and 0x06 == 0) Format.AAC else Format.MP3
                }
            }
            return null
        }
    }
}
