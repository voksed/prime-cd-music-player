package dev.primecd.library

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * Writes iTunes-style tags (moov/udta/meta/ilst) into an MP4/M4A file: title, artist,
 * album, cover and lyrics, so downloads look right in any player and media library.
 * Chunk offsets that point past a grown `moov` are shifted to match.
 */
object Mp4Tags {
    class Tags(val title: String, val artist: String, val album: String? = null, val cover: ByteArray? = null, val lyrics: String? = null)

    private class Box(val type: String, val offset: Long, val size: Long, val header: Int)

    /** Writes the tagged copy of [src] to [dst]. False if [src] is not an MP4 this can tag safely. */
    fun write(src: File, dst: File, tags: Tags): Boolean {
        RandomAccessFile(src, "r").use { raf ->
            val top = boxes(raf, 0, raf.length()) ?: return false
            val moov = top.firstOrNull { it.type == "moov" } ?: return false
            if (moov.size > 32L * 1024 * 1024) return false
            // Fragments with absolute data offsets would point into the wrong place after the shift.
            for (moof in top.filter { it.type == "moof" && it.offset > moov.offset }) {
                if (moof.size > 4L * 1024 * 1024) return false
                if (hasAbsoluteBase(read(raf, moof.offset, moof.size.toInt()))) return false
            }
            val old = read(raf, moov.offset, moov.size.toInt())
            val children = childBoxes(old, moov.header, old.size) ?: return false
            val body = ByteArrayOutputStream()
            for ((type, start, end) in children) if (type != "udta") body.write(old, start, end - start)
            body.write(udta(tags))
            val fresh = box("moov", body.toByteArray())
            val delta = fresh.size.toLong() - moov.size
            val dataAfter = top.any { (it.type == "mdat" || it.type == "moof") && it.offset > moov.offset }
            if (delta != 0L && dataAfter) shiftChunkOffsets(fresh, 8, fresh.size, delta)

            dst.outputStream().buffered().use { out ->
                copy(raf, 0, moov.offset, out)
                out.write(fresh)
                for (b in top) if (b.offset > moov.offset && b.type != "mfra") copy(raf, b.offset, b.size, out)
            }
            return true
        }
    }

    private fun udta(t: Tags): ByteArray {
        val items = ByteArrayOutputStream()
        fun text(type: String, value: String?) {
            if (!value.isNullOrBlank()) items.write(box(type, box("data", int(1) + int(0) + value.toByteArray(Charsets.UTF_8))))
        }
        text("©nam", t.title)
        text("©ART", t.artist)
        text("aART", t.artist)
        text("©alb", t.album)
        text("©lyr", t.lyrics)
        text("©too", "Prime CD")
        t.cover?.let { items.write(box("covr", box("data", int(13) + int(0) + it))) }
        val hdlr = box("hdlr", int(0) + int(0) + "mdir".latin() + "appl".latin() + int(0) + int(0) + byteArrayOf(0))
        val meta = box("meta", int(0) + hdlr + box("ilst", items.toByteArray()))
        return box("udta", meta)
    }

    private val CONTAINERS = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "mvex")

    /** Adds [delta] to every `stco` / `co64` entry inside [buf] between [from] and [to]. */
    private fun shiftChunkOffsets(buf: ByteArray, from: Int, to: Int, delta: Long) {
        for ((type, start, end) in childBoxes(buf, from, to) ?: return) {
            val header = if (u32(buf, start) == 1L) 16 else 8
            when (type) {
                in CONTAINERS -> shiftChunkOffsets(buf, start + header, end, delta)
                "stco" -> {
                    val n = u32(buf, start + header + 4).toInt()
                    for (i in 0 until n) {
                        val at = start + header + 8 + i * 4
                        putU32(buf, at, u32(buf, at) + delta)
                    }
                }
                "co64" -> {
                    val n = u32(buf, start + header + 4).toInt()
                    for (i in 0 until n) {
                        val at = start + header + 8 + i * 8
                        val v = (u32(buf, at) shl 32) + u32(buf, at + 4) + delta
                        putU32(buf, at, v ushr 32); putU32(buf, at + 4, v and 0xFFFFFFFFL)
                    }
                }
            }
        }
    }

    private fun hasAbsoluteBase(moof: ByteArray): Boolean {
        fun scan(from: Int, to: Int): Boolean {
            for ((type, start, end) in childBoxes(moof, from, to) ?: return false) {
                when (type) {
                    "traf" -> if (scan(start + 8, end)) return true
                    "tfhd" -> if (moof[start + 11].toInt() and 1 != 0) return true
                }
            }
            return false
        }
        return scan(8, moof.size)
    }

    /** Boxes in [buf] from [from] to [to] as (type, start, end). */
    private fun childBoxes(buf: ByteArray, from: Int, to: Int): List<Triple<String, Int, Int>>? {
        val out = mutableListOf<Triple<String, Int, Int>>()
        var p = from
        while (p + 8 <= to) {
            var size = u32(buf, p)
            if (size == 1L) size = (u32(buf, p + 8) shl 32) + u32(buf, p + 12)
            if (size == 0L) size = (to - p).toLong()
            if (size < 8 || p + size > to) return null
            out += Triple(String(buf, p + 4, 4, Charsets.ISO_8859_1), p, (p + size).toInt())
            p += size.toInt()
        }
        return out
    }

    private fun boxes(raf: RandomAccessFile, from: Long, to: Long): List<Box>? {
        val out = mutableListOf<Box>()
        var p = from
        val h = ByteArray(16)
        while (p + 8 <= to) {
            raf.seek(p); raf.readFully(h, 0, 8)
            var size = u32(h, 0)
            var header = 8
            if (size == 1L) { raf.readFully(h, 8, 8); size = (u32(h, 8) shl 32) + u32(h, 12); header = 16 }
            if (size == 0L) size = to - p
            if (size < header || p + size > to) return null
            out += Box(String(h, 4, 4, Charsets.ISO_8859_1), p, size, header)
            p += size
        }
        return out.takeIf { it.isNotEmpty() && it.first().type == "ftyp" }
    }

    private fun read(raf: RandomAccessFile, at: Long, n: Int) = ByteArray(n).also { raf.seek(at); raf.readFully(it) }

    private fun copy(raf: RandomAccessFile, at: Long, n: Long, out: java.io.OutputStream) {
        raf.seek(at)
        val buf = ByteArray(256 * 1024)
        var left = n
        while (left > 0) {
            val r = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (r < 0) break
            out.write(buf, 0, r)
            left -= r
        }
    }

    private fun box(type: String, body: ByteArray) = int(8 + body.size) + type.latin() + body
    private fun String.latin() = toByteArray(Charsets.ISO_8859_1)
    private fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun u32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or
            ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)
    private fun putU32(b: ByteArray, at: Int, v: Long) {
        b[at] = (v ushr 24).toByte(); b[at + 1] = (v ushr 16).toByte(); b[at + 2] = (v ushr 8).toByte(); b[at + 3] = v.toByte()
    }
}
