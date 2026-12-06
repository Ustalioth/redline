package dev.redline.obd.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FormulaTest {
    private fun eval(f: String, hex: String = "", vars: Map<String, Double> = emptyMap()) =
        Formula.parse(f).evaluate(Hex.decode(hex), vars)

    @Test fun `regime 010C`() = assertEquals(1726.0, eval("(A*256+B)/4", "1AF8"))
    @Test fun `temperature eau 0105`() = assertEquals(85.0, eval("A-40", "7D"))
    @Test fun `temperature negative`() = assertEquals(-40.0, eval("A-40", "00"))
    @Test fun `couple reel pct 0162`() = assertEquals(15.0, eval("A-125", "8C"))
    @Test fun `couple reference 0163`() = assertEquals(500.0, eval("A*256+B", "01F4"))
    @Test fun `tension module 0142`() = assertEquals(14.2, eval("(A*256+B)/1000", "3778"), 1e-9)

    @Test fun `priorites operateurs et parentheses`() {
        assertEquals(7.0, eval("1+2*3"))
        assertEquals(9.0, eval("(1+2)*3"))
        assertEquals(-5.0, eval("-(2+3)"))
        assertEquals(2.5, eval("10/4"))
        assertEquals(1.0, eval("8-4-3"))
        assertEquals(1.0, eval("8/4/2"))
    }

    @Test fun `fonctions signees`() {
        assertEquals(-1.0, eval("s8(A)", "FF"))
        assertEquals(127.0, eval("s8(A)", "7F"))
        assertEquals(-2.0, eval("s16(A,B)", "FFFE"))
        assertEquals(65534.0, eval("u16(A,B)", "FFFE"))
        assertEquals(1.0, eval("bit(A,7)", "80"))
        assertEquals(0.0, eval("bit(A,0)", "80"))
        assertEquals(3.0, eval("max(min(A,3),0)", "10"))
        assertEquals(4.0, eval("abs(0-4)"))
    }

    @Test fun `variables nommees`() {
        val f = Formula.parse("torque_actual_pct/100*torque_ref")
        assertEquals(setOf("torque_actual_pct", "torque_ref"), f.dependencies)
        assertEquals(75.0, f.evaluate(variables = mapOf("torque_actual_pct" to 15.0, "torque_ref" to 500.0)))
    }

    @Test fun `index octet max`() {
        assertEquals(1, Formula.parse("(A*256+B)/4").maxByteIndex)
        assertEquals(-1, Formula.parse("x*2").maxByteIndex)
    }

    @Test fun `erreurs de syntaxe`() {
        listOf("", "A+", "(A", "A)", "TODO(", "1..2", "A $ B", "foo(1)", "s16(A)").forEach {
            assertFailsWith<FormulaException>(it) { Formula.parse(it) }
        }
    }

    @Test fun `erreurs evaluation`() {
        assertFailsWith<FormulaException> { eval("A*256+B", "01") }
        assertFailsWith<FormulaException> { eval("A/B", "0100") }
        assertFailsWith<FormulaException> { eval("x+1") }
    }
}
