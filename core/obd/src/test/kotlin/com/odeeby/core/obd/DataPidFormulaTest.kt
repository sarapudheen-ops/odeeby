package com.odeeby.core.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
