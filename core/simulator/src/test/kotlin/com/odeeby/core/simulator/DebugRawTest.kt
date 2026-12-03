package com.odeeby.core.simulator

import com.odeeby.core.obd.AdapterSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DebugRawTest {
    @Test
    fun dump() = runTest {
        val fake = FakeAdapter(
            ecuFactory = { selection ->
                listOf(ObdEcu(protocolId = "elm-${selection.atSp.lowercase()}"))
            },
        )
        fake.connect()
        val s = AdapterSession(fake, CoroutineScope(Dispatchers.Unconfined))
        s.initialize()
        val out = mutableListOf<String>()
        for (cmd in listOf("0100", "010C", "0101", "0902", "03", "0601", "0200")) {
            val r = s.sendRaw(cmd)
            out.add("$cmd=>${r.lines}")
        }
        s.close()
        assertEquals(out.joinToString(" || "), "DUMP")
    }
}
