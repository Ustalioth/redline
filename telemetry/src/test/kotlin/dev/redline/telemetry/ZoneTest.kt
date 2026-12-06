package dev.redline.telemetry

import kotlin.test.Test
import kotlin.test.assertEquals

class ZoneTest {
    private val t = TemperatureThresholds()
    private val b = BatteryThresholds()

    @Test fun temperatures() {
        assertEquals(Zone.UNKNOWN, t.zone(null))
        assertEquals(Zone.COLD, t.zone(20.0))
        assertEquals(Zone.COLD, t.zone(59.9))
        assertEquals(Zone.NORMAL, t.zone(60.0))
        assertEquals(Zone.NORMAL, t.zone(90.0))
        assertEquals(Zone.NORMAL, t.zone(105.0))
        assertEquals(Zone.WARNING, t.zone(106.0))
        assertEquals(Zone.CRITICAL, t.zone(116.0))
    }

    @Test fun `seuils configurables`() {
        val oil = TemperatureThresholds(coldBelow = 70.0, warningAbove = 125.0, criticalAbove = 135.0)
        assertEquals(Zone.COLD, oil.zone(65.0))
        assertEquals(Zone.NORMAL, oil.zone(120.0))
    }

    @Test fun batterie() {
        assertEquals(Zone.CRITICAL, b.zone(11.8))
        assertEquals(Zone.WARNING, b.zone(12.2))
        assertEquals(Zone.NORMAL, b.zone(12.6))  // moteur coupé
        assertEquals(Zone.NORMAL, b.zone(13.2))
        assertEquals(Zone.GOOD, b.zone(13.5))    // en charge
        assertEquals(Zone.GOOD, b.zone(14.4))
        assertEquals(Zone.GOOD, b.zone(14.8))
        assertEquals(Zone.WARNING, b.zone(14.9))
        assertEquals(Zone.CRITICAL, b.zone(15.2))
        assertEquals(Zone.UNKNOWN, b.zone(null))
    }
}
