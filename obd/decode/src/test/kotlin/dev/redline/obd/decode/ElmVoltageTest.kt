package dev.redline.obd.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ElmVoltageTest {
    @Test fun formats() {
        assertEquals(12.6, ElmVoltage.parse("12.6V"))
        assertEquals(14.35, ElmVoltage.parse(" 14.35 V "))
        assertEquals(9.0, ElmVoltage.parse("9V"))
        assertEquals(12.0, ElmVoltage.parse("12"))
    }

    @Test fun invalides() {
        assertNull(ElmVoltage.parse("?"))
        assertNull(ElmVoltage.parse("NO DATA"))
        assertNull(ElmVoltage.parse(""))
    }
}
