package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterSelfTest
import com.odeeby.core.obd.AdapterSession
import com.odeeby.core.obd.ObdService
import com.odeeby.core.obd.ObdService.CodeKind
import com.odeeby.core.obd.Protocols
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An answer that is missing something must never read as a clean car. */
class PartialAnswerTest {

    /** A service on a car whose bus is [dpn], answering with [replies]. */
    private suspend fun TestScope.car(dpn: String, vararg replies: Pair<String, List<String>>): Pair<ObdService, ScriptedAdapter> {
        val script = mapOf("ATDPN" to listOf(dpn), "0100" to listOf("7E8 06 41 00 98 18 00 00")) + replies
        val adapter = ScriptedAdapter { script[it] }
        val session = AdapterSession(adapter, backgroundScope)
        assertTrue(session.initialize())
        return ObdService(session) to adapter
    }

    @Test
    fun `a module that refuses the request is a problem beside the codes of the others`() = runTest {
        val (obd, _) = car("A6", "03" to listOf("7E8 04 43 01 03 01", "7E9 03 7F 03 22"))
        val read = obd.readCodes(CodeKind.STORED)
        assertEquals(listOf("P0301"), read.codes.map { it.code })
        assertEquals("03", read.problem?.request)
        assertTrue(read.problem!!.reason, read.problem!!.reason.contains("ECU 7E9 refused"))
    }

    @Test
    fun `a pending reply followed by the answer is not a refusal`() = runTest {
        val (obd, _) = car("A6", "03" to listOf("7E8 03 7F 03 78", "7E8 04 43 01 03 01"))
        val read = obd.readCodes(CodeKind.STORED)
        assertEquals(listOf("P0301"), read.codes.map { it.code })
        assertNull(read.problem)
    }

    @Test
    fun `a cut-off answer from one module is a problem beside the clean one`() = runTest {
        val (obd, _) = car("A6", "03" to listOf("7E8 02 43 00", "7E9 10 08 43 03 03 01 07 00"))
        val read = obd.readCodes(CodeKind.STORED)
        assertTrue(read.codes.isEmpty())
        assertTrue(read.problem!!.reason, read.problem!!.reason.contains("damaged"))
    }

    @Test
    fun `an adapter fault behind the answers is a problem`() = runTest {
        val (obd, _) = car("A6", "03" to listOf("7E8 04 43 01 03 01", "BUFFER FULL"))
        val read = obd.readCodes(CodeKind.STORED)
        assertEquals(1, read.codes.size)
        assertTrue(read.problem!!.reason, read.problem!!.reason.contains("BUFFER FULL"))
    }

    @Test
    fun `an adapter that does not finish in time is a problem`() = runTest {
        val (obd, _) = car("A6", "03" to ScriptedAdapter.HANGS)
        assertTrue(obd.readCodes(CodeKind.STORED).problem!!.reason.contains("in time"))
        // And the next request works again.
        assertNotNull(obd.supportedPids().takeIf { it.isNotEmpty() })
    }

    @Test
    fun `an older car without permanent codes has no failed read`() = runTest {
        val (obd, _) = car("A6", "03" to listOf("7E8 02 43 00"), "07" to listOf("7E8 02 47 00"))
        val permanent = obd.readCodes(CodeKind.PERMANENT)
        assertFalse(permanent.offered)
        assertNull(permanent.problem)
        // The other two lists exist on every car, so silence is a failure there.
        val (silent, _) = car("A6")
        val pending = silent.readCodes(CodeKind.PENDING)
        assertTrue(pending.offered)
        assertTrue(pending.problem!!.reason.contains("no ECU answered"))
    }

    @Test
    fun `any module can switch the light on`() = runTest {
        val (obd, _) = car(
            "A6",
            "0101" to listOf("7E8 06 41 01 00 07 E5 00", "7E9 06 41 01 82 00 00 00"),
        )
        val status = obd.status()!!
        assertTrue(status.milOn)
        assertEquals(2, status.dtcCount)
        assertEquals("readiness still comes from the engine", "7E8", status.ecuId)
        assertEquals(listOf("7E9"), status.modules.filter { it.milOn }.map { it.ecuId })
    }

    @Test
    fun `codes decode by the shape of the answer while the bus is unnamed`() = runTest {
        // Some adapters keep reporting A0. Without the count byte rule for CAN
        // the 01 below would be read as the first half of a code.
        val (obd, _) = car("A0", "03" to listOf("7E8 04 43 01 03 01"))
        val read = obd.readCodes(CodeKind.STORED)
        assertEquals(listOf("P0301"), read.codes.map { it.code })
        assertNull(read.problem)
    }

    /** `<header> <data> <sum>`, the way an adapter prints a K-line message. */
    private fun kline(data: String): String {
        val bytes = "48 6B 10 $data".split(" ").map { it.toInt(16) }
        return (bytes + (bytes.sum() and 0xFF)).joinToString(" ") { "%02X".format(it) }
    }

    @Test
    fun `a calibration ID spread over four K-line messages is one ID`() = runTest {
        val id = "37805-RAA-A610\u0000\u0000".toByteArray().toList().chunked(4)
        val messages = id.mapIndexed { index, part ->
            kline("49 04 %02X ".format(index + 1) + part.joinToString(" ") { "%02X".format(it) })
        }
        fun replies(lines: List<String>) = arrayOf(
            "0100" to listOf(kline("41 00 98 18 00 00")),
            // Seven bytes: this module numbers its message before the bitmap.
            "0900" to listOf(kline("49 00 01 14 00 00 00")),
            "0903" to listOf(kline("49 03 04")),
            "0904" to lines,
            "0906" to listOf(kline("49 06 01 12 34 56 78")),
        )
        val (whole, _) = car("A3", *replies(messages))
        val info = whole.vehicleInfo()
        assertEquals(setOf(4, 6), info.supportedInfoTypes)
        assertEquals(listOf("37805-RAA-A610"), info.calibrationIds)
        assertEquals(listOf("12345678"), info.calibrationVerificationNumbers)

        val (cut, _) = car("A3", *replies(messages - messages[1]))
        assertTrue("a gap would misalign the rest", cut.vehicleInfo().calibrationIds.isEmpty())
    }

    @Test
    fun `losing the adapter keeps the self-test results so far`() = runTest {
        var dead = false
        val adapter = ScriptedAdapter { command ->
            when {
                dead -> ScriptedAdapter.HANGS
                command == "ATSP4" -> {
                    dead = true
                    ScriptedAdapter.HANGS
                }
                command == "0100" -> listOf("7E8 06 41 00 98 18 00 00")
                else -> null
            }
        }
        adapter.interruptible = false
        val session = AdapterSession(adapter, backgroundScope)
        assertTrue(session.initialize())

        val report = AdapterSelfTest(session).run()

        assertEquals("every preset keeps its line", Protocols.all.size, report.entries.size)
        assertTrue(report.entries.first { it.protocolId == "elm-3" }.selected)
        assertEquals(
            "the adapter did not confirm this preset in time",
            report.entries.first { it.protocolId == "elm-4" }.note,
        )
        assertTrue(report.entries.first { it.protocolId == "stn-33" }.note!!.contains("stopped answering"))
        assertTrue(report.problem!!.contains("stopped answering"))
        assertTrue(report.toJson().contains("\"problem\""))
        assertTrue(report.captures.isEmpty())
    }

    @Test
    fun `user CAN presets are probed with a raw frame`() = runTest {
        val adapter = ScriptedAdapter()
        val session = AdapterSession(adapter, backgroundScope)
        assertTrue(session.initialize())
        val report = AdapterSelfTest(session).run()
        assertNull(report.problem)
        for (id in listOf("elm-b", "elm-c")) {
            assertEquals("0322F190", report.entries.first { it.protocolId == id }.probe.request)
        }
        assertEquals("22F190", report.entries.first { it.protocolId == "elm-6" }.probe.request)
        assertEquals(
            "preset not supported by this adapter/firmware",
            report.entries.first { it.protocolId == "stn-33" }.note,
        )
        session.close()
    }
}
