package dev.primecd.library

import java.io.ByteArrayOutputStream
import java.io.File

/** An ID3v2.3 tag in front of an MP3 or AAC file: title, artist, cover and lyrics. */
object Id3Tags {
    fun write(src: File, dst: File, tags: Mp4Tags.Tags) {
        val frames = ByteArrayOutputStream()
        fun frame(id: String, body: ByteArray) {
            frames.write(id.toByteArray(Charsets.ISO_8859_1))
            frames.write(int32(body.size))
            frames.write(byteArrayOf(0, 0))
            frames.write(body)
        }
        fun text(s: String) = byteArrayOf(1) + utf16(s)
        tags.title.takeIf { it.isNotBlank() }?.let { frame("TIT2", text(it)) }
        tags.artist.takeIf { it.isNotBlank() }?.let { frame("TPE1", text(it)) }
        tags.album?.takeIf { it.isNotBlank() }?.let { frame("TALB", text(it)) }
        tags.lyrics?.takeIf { it.isNotBlank() }?.let {
            // Encoding, language, an empty description, then the text.
            frame("USLT", byteArrayOf(1) + "rus".toByteArray() + utf16("") + utf16(it))
        }
        tags.cover?.let { jpeg ->
            frame("APIC", byteArrayOf(0) + "image/jpeg".toByteArray() + byteArrayOf(0, 3, 0) + jpeg)
        }
        val body = frames.toByteArray()
        dst.outputStream().buffered().use { out ->
            out.write("ID3".toByteArray())
            out.write(byteArrayOf(3, 0, 0))
            out.write(syncsafe(body.size))
            out.write(body)
            src.inputStream().use { it.copyTo(out) }
        }
    }

    /** UTF-16 with a byte order mark, ended by a double zero. */
    private fun utf16(s: String): ByteArray = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + s.toByteArray(Charsets.UTF_16LE) + byteArrayOf(0, 0)

    private fun int32(n: Int) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())

    private fun syncsafe(n: Int) = byteArrayOf(((n shr 21) and 0x7F).toByte(), ((n shr 14) and 0x7F).toByte(), ((n shr 7) and 0x7F).toByte(), (n and 0x7F).toByte())
}
