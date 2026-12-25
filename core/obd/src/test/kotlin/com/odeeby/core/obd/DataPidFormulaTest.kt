package com.odeeby.core.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DataPidFormulaTest {
    @Test
    fun `evaluates the standard RPM formula`() {
        assertEquals(1726.0, DataPidFormula.evaluate("((A*256)+B)/4", Hex.decode("1AF8"))!!, 0.001)
    }

    @Test
    fun `supports unary signs and nested parentheses`() {
        assertEquals(-39.5, DataPidFormula.evaluate("-(A+1)/2", Hex.decode("4E"))!!, 0.001)
    }

    @Test
    fun `rejects division by zero and missing bytes`() {
        assertNull(DataPidFormula.evaluate("A/0", Hex.decode("01")))
        assertNull(DataPidFormula.evaluate("B+1", Hex.decode("01")))
    }

    @Test
    fun `rejects executable or malformed formulas`() {
        assertNull(DataPidFormula.evaluate("A;DELETE", Hex.decode("01")))
        assertNull(DataPidFormula.evaluate("Runtime.exec(A)", Hex.decode("01")))
        assertNull(DataPidFormula.evaluate("((A+B)", Hex.decode("01")))
    }

    @Test
    fun `spaces are allowed anywhere the validator allows them`() {
        assertEquals(1726.0, DataPidFormula.evaluate("(A * 256 + B) / 4", Hex.decode("1AF8"))!!, 0.001)
        assertEquals(1726.0, DataPidFormula.evaluate("  ( ( A*256 ) +B ) /4 \n", Hex.decode("1AF8"))!!, 0.001)
        assertEquals(-40.0, DataPidFormula.evaluate("A - 40", Hex.decode("00"))!!, 0.001)
        assertEquals(0.5, DataPidFormula.evaluate("A * 0.5", Hex.decode("01"))!!, 0.001)
    }

    @Test
    fun `a space does not join two numbers or two bytes`() {
        assertNull(DataPidFormula.evaluate("A + 1 2", Hex.decode("01")))
        assertNull(DataPidFormula.evaluate("A + 1. 5", Hex.decode("01")))
        assertNull(DataPidFormula.evaluate("A B", Hex.decode("0102")))
        assertNull(DataPidFormula.evaluate("   ", Hex.decode("01")))
    }

    @Test
    fun `well formed means the parser can read it, whatever the data`() {
        assertTrue(DataPidFormula.isWellFormed("(A * 256 + B) / 4"))
        assertTrue(DataPidFormula.isWellFormed("100 / (A - B)"))
        assertFalse(DataPidFormula.isWellFormed("A B"))
        assertFalse(DataPidFormula.isWellFormed("A +"))
        assertFalse(DataPidFormula.isWellFormed("A + 1 2"))
    }
}
