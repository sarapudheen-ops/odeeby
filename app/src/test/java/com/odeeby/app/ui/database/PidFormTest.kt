package com.odeeby.app.ui.database

import com.odeeby.core.data.vehicle.PidDetails
import com.odeeby.core.data.vehicle.ProfileSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The PID editor's text-to-record step.
 *
 * The rule under test is the difference between "left blank" and "typed wrong":
 * a blank box means the stored value stands, and a box with text in it must
 * either parse or be rejected. Nothing here may quietly turn a typo into a null
 * that erases a bundled conversion.
 */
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
        assertEquals(0.0, record.details.minimum!!, 0.0)
        assertEquals(16000.0, record.details.maximum!!, 0.0)
    }

    @Test
    fun `blank numeric fields keep the values already stored`() {
        val existing = PidDetails(
            pidId = 77,
            type = 3,
            unit = 14,
            multiplier = 0.023437,
            divisor = 3.0,
            offset = -273.0,
            minimum = -40.0,
            maximum = 215.0,
        )

        val record = PidForm(command = "0105", name = "Coolant temperature").toRecord(profile, seq = 4, existing = existing)

        assertEquals(77L, record.details.pidId)
        assertEquals(3, record.details.type)
        assertEquals(14, record.details.unit)
        assertEquals(0.023437, record.details.multiplier!!, 0.0)
        assertEquals(3.0, record.details.divisor!!, 0.0)
        assertEquals(-273.0, record.details.offset!!, 0.0)
        assertEquals(-40.0, record.details.minimum!!, 0.0)
        assertEquals(215.0, record.details.maximum!!, 0.0)
    }

    @Test
    fun `clear actions remove stored numeric metadata explicitly`() {
        val existing = PidDetails(
            unit = 14,
            multiplier = 0.25,
            divisor = 2.0,
            offset = -1.0,
            minimum = 0.0,
            maximum = 100.0,
        )
        val record = PidForm(
            command = "010C",
            name = "Engine speed",
            clearFields = PidNumericField.entries.toSet(),
        ).toRecord(profile, seq = 0, existing = existing)

        assertNull(record.details.unit)
        assertNull(record.details.multiplier)
        assertNull(record.details.divisor)
        assertNull(record.details.offset)
        assertNull(record.details.minimum)
        assertNull(record.details.maximum)
    }

    @Test
    fun `a new pid with every numeric box blank has no metadata`() {
        val record = PidForm(command = "010C", name = "Engine speed").toRecord(profile, seq = -1)

        assertNull(record.details.unit)
        assertNull(record.details.multiplier)
        assertNull(record.details.divisor)
        assertNull(record.details.offset)
        assertNull(record.details.minimum)
        assertNull(record.details.maximum)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a malformed multiplier is rejected instead of becoming null`() {
        PidForm(command = "010C", name = "Engine speed", multiplier = "0,25").toRecord(profile, seq = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a malformed multiplier does not erase the stored one`() {
        val existing = PidDetails(multiplier = 0.25)
        PidForm(command = "010C", name = "Engine speed", multiplier = "four").toRecord(profile, seq = 0, existing = existing)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a non-finite value is rejected`() {
        PidForm(command = "010C", name = "Engine speed", maximum = "Infinity").toRecord(profile, seq = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a malformed unit code is rejected`() {
        PidForm(command = "010C", name = "Engine speed", unitCode = "rpm").toRecord(profile, seq = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `zero divisor is rejected`() {
        PidForm(command = "010C", name = "Engine speed", divisor = "0").toRecord(profile, seq = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `minimum above maximum is rejected`() {
        PidForm(command = "010C", name = "Engine speed", minimum = "10", maximum = "1").toRecord(profile, seq = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `an empty range box still checks against the stored other bound`() {
        val existing = PidDetails(maximum = 1.0)
        PidForm(command = "010C", name = "Engine speed", minimum = "10").toRecord(profile, seq = 0, existing = existing)
    }

    @Test
    fun `a reversed range that was already stored does not block other edits`() {
        // 852 bundled PIDs look like this.
        val existing = PidDetails(minimum = 100.0, maximum = 0.0)
        val untouched = PidForm(command = "010C", name = "New name", minimum = "100.0", maximum = "0.0")
        val record = untouched.toRecord(profile, seq = 0, existing = existing)
        assertEquals("New name", record.name)
        assertEquals(100.0, record.details.minimum!!, 0.0)

        val corrected = untouched.copy(minimum = "0", maximum = "100").toRecord(profile, seq = 0, existing = existing)
        assertEquals(100.0, corrected.details.maximum!!, 0.0)
        val stillWrong = runCatching { untouched.copy(maximum = "50").toRecord(profile, seq = 0, existing = existing) }
        assertEquals("Minimum must not be greater than maximum.", stillWrong.exceptionOrNull()?.message)
    }
}
