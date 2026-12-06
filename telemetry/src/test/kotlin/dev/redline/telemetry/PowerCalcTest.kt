package dev.redline.telemetry

import kotlin.test.Test
import kotlin.test.assertEquals

class PowerCalcTest {
    @Test fun `formule de base`() {
        // 300 Nm à 3750 tr/min = 117,81 kW = 160,2 ch (ordre de grandeur du 2.0 dCi 160)
        assertEquals(117.8097, PowerCalc.kilowatts(300.0, 3750.0), 1e-3)
        assertEquals(160.174, PowerCalc.horsepower(300.0, 3750.0), 1e-2)
    }

    @Test fun `couple max bas regime`() {
        // 380 Nm à 1750 tr/min = 69,64 kW
        assertEquals(69.639, PowerCalc.kilowatts(380.0, 1750.0), 1e-3)
    }

    @Test fun `zero et valeurs invalides`() {
        assertEquals(0.0, PowerCalc.kilowatts(0.0, 3000.0))
        assertEquals(0.0, PowerCalc.kilowatts(200.0, 0.0))
        assertEquals(0.0, PowerCalc.kilowatts(-50.0, 2000.0)) // frein moteur
        assertEquals(0.0, PowerCalc.kilowatts(Double.NaN, 2000.0))
    }

    @Test fun conversion() = assertEquals(135.96, PowerCalc.kwToHp(100.0), 1e-9)
}
