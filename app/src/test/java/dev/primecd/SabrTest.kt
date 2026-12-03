package dev.primecd.ytm

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class SabrTest {
    @Test
    fun umpVarintLengthsFollowTheLeadingBits() {
        fun read(vararg b: Int) = SabrStream.readUmpVarint(ByteArrayInputStream(ByteArray(b.size) { b[it].toByte() }))
        assertEquals(20L, read(20))                                   // MEDIA_HEADER part id
        assertEquals((0x3F and 0x85) or (0x02 shl 6), read(0x85, 0x02)!!.toInt())
        assertEquals((0x1F and 0xC3) or (0x10 shl 5) or (0x01 shl 13), read(0xC3, 0x10, 0x01)!!.toInt())
        assertEquals(0x04030201L, read(0xF0, 0x01, 0x02, 0x03, 0x04))
        assertNull(read())
    }

    @Test
    fun protoRoundTrip() {
        val formatId = Proto().int(1, 251).int(2, 1794658920521164).str(3, "x").bytes()
        val msg = Proto().int(28, 60_000).raw(16, formatId).msg(19, Proto().int(16, 1)).bytes()
        val f = ProtoReader(msg).fields()
        assertEquals(60_000L, f.long(28))
        assertArrayEquals(formatId, f.bytes(16))
        val inner = ProtoReader(formatId).fields()
        assertEquals(251L, inner.long(1))
        assertEquals(1794658920521164L, inner.long(2))
        assertEquals("x", String(inner.bytes(3)!!))
        assertEquals(1L, ProtoReader(f.bytes(19)!!).fields().long(16))
    }
}
