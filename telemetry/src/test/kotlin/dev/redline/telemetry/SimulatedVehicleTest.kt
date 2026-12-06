package dev.redline.telemetry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SimulatedVehicleTest {
    @Test fun `courbe de couple plausible`() {
        assertEquals(400.0, SimulatedVehicle.fullLoadTorque(2000.0))
        val peakHp = (1000..4600 step 50).maxOf { PowerCalc.horsepower(SimulatedVehicle.fullLoadTorque(it.toDouble()), it.toDouble()) }
        assertTrue(peakHp in 195.0..205.0, "puissance max $peakHp ch")
    }

    @Test fun `cycle de conduite dans les bornes`() {
        var now = 0L
        val v = SimulatedVehicle({ now })
        var maxRpm = 0.0; var minRpm = 9e9; var maxTorque = -1e9; var minTorque = 1e9; var maxHp = 0.0
        while (now < 300_000) {
            now += 50
            v.answer("010C", "7DF")
            maxRpm = maxOf(maxRpm, v.rpm); minRpm = minOf(minRpm, v.rpm)
            maxTorque = maxOf(maxTorque, v.torqueNm); minTorque = minOf(minTorque, v.torqueNm)
            maxHp = maxOf(maxHp, PowerCalc.horsepower(v.torqueNm, v.rpm))
        }
        assertTrue(minRpm in 700.0..900.0, "ralenti $minRpm")
        assertTrue(maxRpm in 4000.0..4500.0, "régime max $maxRpm")
        assertTrue(maxTorque in 380.0..410.0, "couple max $maxTorque")
        assertTrue(minTorque < -20, "frein moteur $minTorque")
        assertTrue(maxHp in 150.0..215.0, "puissance max $maxHp")
        assertTrue(v.coolantC in 85.0..97.0 && v.oilC in 85.0..115.0, "températures ${v.coolantC} / ${v.oilC}")
    }
}
