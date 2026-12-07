package dev.redline.telemetry

/** Contrôle de cohérence des réglages saisis par l'utilisateur. Liste vide = valide. */
fun DashboardSettings.problems(): List<String> = buildList {
    if (maxPowerHp !in 20.0..2000.0) add("échelle de puissance : entre 20 et 2000 ch")
    if (maxTorqueNm !in 20.0..3000.0) add("échelle de couple : entre 20 et 3000 Nm")
    if (peakHoldMs !in 0..60_000) add("maintien du pic : entre 0 et 60 s")
    fun temps(name: String, t: TemperatureThresholds) {
        if (!(t.coldBelow < t.warningAbove && t.warningAbove < t.criticalAbove)) add("$name : froid < chaud < alerte")
        if (t.coldBelow < -40 || t.criticalAbove > 200) add("$name : seuils entre −40 et 200 °C")
    }
    temps("eau", coolant)
    temps("huile", oil)
    val b = battery
    if (!(b.criticalBelow < b.lowBelow && b.lowBelow < b.chargingFrom && b.chargingFrom < b.chargingTo && b.chargingTo < b.criticalAbove)) {
        add("batterie : faible < basse < charge min < charge max < surtension")
    }
    if (b.criticalBelow < 6 || b.criticalAbove > 20) add("batterie : seuils entre 6 et 20 V")
}
