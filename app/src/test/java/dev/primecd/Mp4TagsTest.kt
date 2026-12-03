package dev.primecd

import dev.primecd.library.Mp4Tags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class Mp4TagsTest {
    private fun box(type: String, vararg body: ByteArray): ByteArray {
        val content = ByteArrayOutputStream().apply { body.forEach { write(it) } }.toByteArray()
        return int(8 + content.size) + type.toByteArray(Charsets.ISO_8859_1) + content
    }
    private fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun u32(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
        ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

    @Test
    fun tagsMoovBeforeMdatAndShiftsChunkOffsets() {
        val ftyp = box("ftyp", "M4A ".toByteArray(), int(0))
        val payload = "AUDIO-DATA".toByteArray()
        // stco with one chunk pointing at the payload inside mdat; fixed up below once sizes are known.
        fun build(offset: Int): ByteArray {
            val stco = box("stco", int(0), int(1), int(offset))
            val moov = box("moov", box("mvhd", ByteArray(100)), box("trak", box("mdia", box("minf", box("stbl", stco)))),
                box("udta", box("old!", ByteArray(4))))
            return ftyp + moov + box("mdat", payload)
        }
        val probe = build(0)
        val dataAt = probe.size - payload.size
        val src = File.createTempFile("src-tag", ".m4a").apply { writeBytes(build(dataAt)) }
        val dst = File.createTempFile("dst-tag", ".m4a")
        val cover = ByteArray(300) { it.toByte() }
        assertTrue(Mp4Tags.write(src, dst, Mp4Tags.Tags("Песня", "Артист", null, cover, "строка")))

        val out = dst.readBytes()
        val newDataAt = out.size - payload.size
        assertEquals("AUDIO-DATA", String(out, newDataAt, payload.size))
        // The chunk offset follows the data.
        val stcoAt = String(out, Charsets.ISO_8859_1).indexOf("stco")
        assertEquals(newDataAt, u32(out, stcoAt + 4 + 8))
        val text = String(out, Charsets.UTF_8)
        assertTrue(text.contains("Песня") && text.contains("Артист") && text.contains("ilst") && text.contains("covr"))
        assertTrue(!String(out, Charsets.ISO_8859_1).contains("old!"))
        src.delete(); dst.delete()
    }

    @Test
    fun refusesNonMp4() {
        val src = File.createTempFile("src-tag", ".webm").apply { writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0, 0, 0, 0)) }
        val dst = File.createTempFile("dst-tag", ".webm")
        assertTrue(!Mp4Tags.write(src, dst, Mp4Tags.Tags("a", "b")))
    }
}
