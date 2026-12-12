package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.ProfileSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class PidFormTest {
    private val profile = ProfileSummary(shard = 90, docKey = "1", profileId = null, pidCount = 0, aliases = emptyList())

    @Test
    fun `valid numeric fields become conversion metadata`() {
        val record = PidForm(
            command = "010C",
            name = "Engine speed",
            unitCode = "12",
            multiplier = "0.25",
            divisor = "2",
            offset = "-1",
            minimum = "0",
            maximum = "16000",
        ).toRecord(profile, seq = -1)

        assertEquals(12, record.details.unit)
        assertEquals(0.25, record.details.multiplier!!, 0.0)
        assertEquals(2.0, record.details.divisor!!, 0.0)
        assertEquals(-1.0, record.details.offset!!, 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `malformed multiplier is rejected instead of becoming null`() {
        PidForm(command = "010C", name = "Engine speed", multiplier = "0,25").toRecord(profile, seq = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `zero divisor is rejected`() {
        PidForm(command = "010C", name = "Engine speed", divisor = "0").toRecord(profile, seq = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `minimum above maximum is rejected`() {
        PidForm(command = "010C", name = "Engine speed", minimum = "10", maximum = "1").toRecord(profile, seq = -1)
    }
}
