package com.odeeby.core.obd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolBoundaryTest {
    @Test
    fun `both J1939 page bits survive broadcast and addressed identifiers`() {
        assertEquals(0x1F004, J1939Id.parse(0x19F00401).pgn)
        assertEquals(0x2F004, J1939Id.parse(0x1AF00401).pgn)
        assertEquals(J1939Id(6, 0x3EA00, 0x11, 0x44), J1939Id.parse(0x1BEA1144))
        for (id in listOf(0x19F00401, 0x1AF00401, 0x18EA1100, 0x1BEA1144, 0x1FFFFFFF)) {
            assertEquals(id, J1939Id.parse(id).raw)
        }
        assertThrows(IllegalArgumentException::class.java) { J1939Id.parse(0x20000000) }
        assertThrows(IllegalArgumentException::class.java) { J1939Id(6, 0xEA11, 0x11, 0) }
    }

    @Test
    fun `TP cannot grow a short transfer into an apparently complete one`() {
        val short = J1939Reassembler(expectedPackets = 2, totalBytes = 10)
        assertFalse(short.accept(1, byteArrayOf(1)))
        assertFalse(short.accept(2, byteArrayOf(2)))
        assertNull(short.assemble())
        val truncated = J1939Reassembler(2, 10)
        truncated.accept(1, ByteArray(7))
        assertFalse(truncated.accept(2, ByteArray(2)))
        assertNull(truncated.assemble())
        assertThrows(IllegalArgumentException::class.java) { J1939Reassembler(2, 15) }
        assertThrows(IllegalArgumentException::class.java) { J1939Reassembler(256, 1792) }
    }

    @Test
    fun `TP accepts final padding but invalidates conflicting packets`() {
        val tp = J1939Reassembler(2, 10)
        tp.accept(1, Hex.decode("01020304050607"))
        assertTrue(tp.accept(2, Hex.decode("08090AFFFFFFFF")))
        assertArrayEquals(Hex.decode("0102030405060708090A"), tp.assemble())
        assertFalse(tp.accept(2, Hex.decode("08090B")))
        assertNull(tp.assemble())
    }

    @Test
    fun `reject inconsistent TP declarations and never send J1939 through ISO-TP`() {
        // 20 bytes need three 7-byte data packets, not five.
        assertNull(J1939TpCodec.parse(Hex.decode("20140005FFCAFE00")))
        assertNull(J1939TpCodec.parse(Hex.decode("20140003FFCAFE0000")))
        assertThrows(IllegalArgumentException::class.java) { J1939Dm1.parse(Hex.decode("4000341205")) }
        val result = ResponseAssembler.assemble(listOf("18FECA01 02 43 00"), BusFamily.J1939)
        assertTrue(result.answers.isEmpty())
        assertEquals(1, result.rejected.size)
    }

    @Test
    fun `an explicitly delimited extended CAN ID need not begin with 18`() {
        fun assemble(line: String) = ResponseAssembler.assemble(listOf(line), BusFamily.CAN_29BIT)
        for (line in listOf("0CDAF110 04 41 0C 1A F8", "0CDAF110:04410C1AF8", "0CDAF11004410C1AF8")) {
            assertEquals("0CDAF110", assemble(line).answers.single().ecuId)
        }
        for (line in listOf("20DAF110 03 41 05 82", "03410582 40", "7E8 02 43 00")) {
            val parsed = assemble(line)
            assertTrue(line, parsed.answers.isEmpty())
            assertEquals(line, 1, parsed.rejected.size)
        }
    }

    @Test
    fun `short KWP lengths cannot wrap or consume a checksum as data`() {
        val format = KlineFraming.Format.KWP_3_BYTE_HEADER
        val mismatch = KlineFraming.withChecksum(Hex.decode("87F110410C5F40"))
        assertNull(KlineFraming.parseResponse(mismatch, format))
        for (length in listOf(0, 64, 255)) {
            assertThrows(IllegalArgumentException::class.java) { KlineFraming.kwpRequest(0x10, 0xF1, ByteArray(length)) }
        }
        val body = ByteArray(63) { it.toByte() }
        assertArrayEquals(body, KlineFraming.parseResponse(KlineFraming.kwpRequest(0x10, 0xF1, body), format))
        assertTrue(KwpCodec.parse(Hex.decode("1A9B")) is KwpResponse.Raw)
    }

    @Test
    fun `UDS request echoes unknown services truncated values and wrong DIDs are not positive`() {
        val request = Hex.decode("22F187")
        for (reply in listOf("22F187", "62F187", "62F18801", "5902FF", "7F1931", "7F223100", "FF")) {
            assertTrue(reply, UdsCodec.parse(Hex.decode(reply), request) is UdsResponse.Raw)
        }
        assertTrue(UdsCodec.parse(request) is UdsResponse.Raw)
        assertTrue(UdsCodec.parse(Hex.decode("7F2278"), request) is UdsResponse.Negative)
        assertTrue(UdsCodec.parse(Hex.decode("62F18701"), request) is UdsResponse.Positive)
    }

    @Test
    fun `incomplete DTC lists are different from verified zero`() {
        for (malformed in listOf("", "59", "5902", "5902FF010203", "5902FF0102030405", "5906FF")) {
            val bytes = Hex.decode(malformed)
            assertThrows(IllegalArgumentException::class.java) { UdsDtcParser.parseDtcList(bytes) }
            assertFalse(UdsCodec.parse(bytes) is UdsResponse.Positive)
        }
        assertTrue(UdsDtcParser.parseDtcList(Hex.decode("0AFF")).isEmpty())
        assertTrue(UdsCodec.parse(Hex.decode("5902FF"), Hex.decode("1902FF")) is UdsResponse.Positive)
    }
}
