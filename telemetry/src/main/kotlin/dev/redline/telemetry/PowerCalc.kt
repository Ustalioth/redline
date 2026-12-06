package dev.redline.telemetry

import kotlin.math.PI

/** Puissance moteur calculée à partir du couple et du régime. */
object PowerCalc {
    /** 1 kW = 1,3596 ch (cheval-vapeur métrique). */
    const val HP_PER_KW = 1.3596

    /** P(kW) = C(Nm) × rpm × 2π / 60 / 1000. Couple négatif (frein moteur) ramené à 0. */
    fun kilowatts(torqueNm: Double, rpm: Double): Double {
        if (torqueNm <= 0.0 || rpm <= 0.0 || torqueNm.isNaN() || rpm.isNaN()) return 0.0
        return torqueNm * rpm * 2.0 * PI / 60.0 / 1000.0
    }

    fun horsepower(torqueNm: Double, rpm: Double): Double = kilowatts(torqueNm, rpm) * HP_PER_KW

    fun kwToHp(kw: Double): Double = kw * HP_PER_KW
}
