package dev.primecd

import dev.primecd.library.HlsAudio
import dev.primecd.library.Id3Tags
import dev.primecd.library.Mp4Tags
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class HlsAudioTest {
    @Test
    fun parsesKeysAndSequence() {
        val playlist = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:5
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example/key.pub"
            #EXTINF:10.0,
            seg-1-a1.ts
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:10.0,
            seg-2-a1.ts?x=1
        """.trimIndent()
        val segs = HlsAudio.parse(playlist, "https://cs1.example/s/v1/ac/abc/index.m3u8?siren=1")
        assertEquals(2, segs.size)
        assertEquals("https://cs1.example/s/v1/ac/abc/seg-1-a1.ts", segs[0].url)
        assertEquals("https://cdn.example/key.pub", segs[0].keyUrl)
        assertEquals(5L, segs[0].sequence)
        assertNull(segs[1].keyUrl)
        assertEquals("https://cs1.example/s/v1/ac/abc/seg-2-a1.ts?x=1", segs[1].url)
        assertEquals(6L, segs[1].sequence)
    }

    /** One PES packet of audio split over TS packets, with a PAT packet in between to skip. */
    @Test
    fun demuxesAudioFromTransportStream() {
        val audio = ByteArray(400) { i -> if (i == 0) 0xFF.toByte() else if (i == 1) 0xFB.toByte() else (i % 251).toByte() }
        val pes = byteArrayOf(0, 0, 1, 0xC0.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5, 1, 2, 3, 4, 5) + audio
        val ts = ByteArrayOutputStream()
        ts.write(packet(0, true, ByteArray(184) { 0xFF.toByte() }))
        var off = 0
        var first = true
        while (off < pes.size) {
            val n = minOf(184, pes.size - off)
            val chunk = pes.copyOfRange(off, off + n)
            ts.write(if (n == 184) packet(0x100, first, chunk) else stuffed(0x100, first, chunk))
            first = false
            off += n
        }
        val out = ByteArrayOutputStream()
        val demux = HlsAudio.TsDemuxer(out)
        demux.feed(ts.toByteArray())
        assertEquals(HlsAudio.Format.MP3, demux.format)
        assertArrayEquals(audio, out.toByteArray())
    }

    @Test
    fun writesId3InFrontOfAudio() {
        val src = File.createTempFile("src", ".mp3").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 1, 2)) }
        val dst = File.createTempFile("dst", ".mp3")
        Id3Tags.write(src, dst, Mp4Tags.Tags("Кукушка", "КИНО", lyrics = "Песен ещё ненаписанных"))
        val bytes = dst.readBytes()
        assertEquals("ID3", String(bytes, 0, 3))
        val size = (bytes[6].toInt() shl 21) or (bytes[7].toInt() shl 14) or (bytes[8].toInt() shl 7) or bytes[9].toInt()
        assertArrayEquals(src.readBytes(), bytes.copyOfRange(10 + size, bytes.size))
        src.delete(); dst.delete()
    }

    private fun packet(pid: Int, start: Boolean, payload: ByteArray): ByteArray =
        byteArrayOf(0x47, ((if (start) 0x40 else 0) or (pid shr 8)).toByte(), pid.toByte(), 0x10) + payload

    /** A short payload padded with an adaptation field, as the last packet of a PES is. */
    private fun stuffed(pid: Int, start: Boolean, payload: ByteArray): ByteArray {
        val afLen = 184 - payload.size - 1
        val af = ByteArray(afLen + 1).also { it[0] = afLen.toByte(); if (afLen > 0) it[1] = 0; for (i in 2..afLen) it[i] = 0xFF.toByte() }
        return byteArrayOf(0x47, ((if (start) 0x40 else 0) or (pid shr 8)).toByte(), pid.toByte(), 0x30) + af + payload
    }
}
