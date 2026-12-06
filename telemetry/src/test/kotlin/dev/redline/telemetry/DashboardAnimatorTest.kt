package dev.redline.telemetry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DashboardAnimatorTest {
    private val polling = LinkStatus.Polling("ELM327 v1.5", "6")

    private fun data(t: Long, torque: Double, rpm: Double) = VehicleData()
        .with("torque", Sample(torque, t)).with("rpm", Sample(rpm, t))
        .with("coolant", Sample(92.0, t)).with("oil_temp", Sample(50.0, t)).with("battery", Sample(14.1, t))

    @Test fun `puissance calculee et animee`() {
        val a = DashboardAnimator()
        var f = a.frame(0)
        var t = 0L
        while (t < 1_500) {
            if (t % 100 == 0L) a.onData(data(t, 300.0, 3750.0), polling)
            f = a.frame(t); t += 16
        }
        assertTrue(f.live)
        assertEquals(160.2, f.powerHp, 2.0)
        assertEquals(117.8, f.powerKw, 1.5)
        assertEquals(300.0, f.torqueNm, 4.0)
        assertEquals(f.powerHp / 220.0, f.powerFraction, 1e-9)
        assertEquals(Zone.NORMAL, f.coolant.zone)
        assertEquals(Zone.COLD, f.oil.zone)
        assertEquals(Zone.GOOD, f.battery.zone)
    }

    @Test fun `donnees perimees ou deconnexion`() {
        val a = DashboardAnimator()
        a.onData(data(0, 300.0, 3000.0), polling)
        repeat(60) { a.frame(it * 16L) }
        a.onData(data(0, 300.0, 3000.0), LinkStatus.Reconnecting(1, 1000, "test"))
        var f = a.frame(1_000)
        for (t in 1_000L..4_000L step 16) f = a.frame(t)
        assertFalse(f.live)
        assertTrue(f.powerHp < 1.0)
        assertNull(f.coolant.value)
        assertEquals(Zone.UNKNOWN, f.coolant.zone)
    }

    @Test fun `frein moteur affiche zero`() {
        val a = DashboardAnimator()
        var f = a.frame(0)
        for (t in 0L..1_000L step 16) { a.onData(data(t / 100 * 100, -35.0, 2500.0), polling); f = a.frame(t) }
        assertEquals(0.0, f.torqueNm, 1e-9)
        assertEquals(0.0, f.powerHp, 1e-9)
    }

    @Test fun `batterie visible vehicule endormi`() {
        val a = DashboardAnimator()
        a.onData(VehicleData(), LinkStatus.VehicleAsleep(12.5))
        val f = a.frame(0)
        assertEquals(12.5, f.battery.value)
        assertEquals(Zone.NORMAL, f.battery.zone)
    }
}
