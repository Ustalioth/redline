package dev.redline.telemetry

/** Zone de couleur d'une valeur secondaire. Le rendu choisit la couleur selon le type de jauge. */
enum class Zone { UNKNOWN, COLD, NORMAL, GOOD, WARNING, CRITICAL }

data class TemperatureThresholds(
    /** En dessous : moteur froid (bleu). */
    val coldBelow: Double = 60.0,
    /** Au-dessus : chaud (orange). */
    val warningAbove: Double = 105.0,
    /** Au-dessus : alerte (rouge). */
    val criticalAbove: Double = 115.0,
) {
    fun zone(c: Double?): Zone = when {
        c == null -> Zone.UNKNOWN
        c > criticalAbove -> Zone.CRITICAL
        c > warningAbove -> Zone.WARNING
        c < coldBelow -> Zone.COLD
        else -> Zone.NORMAL
    }
}

data class BatteryThresholds(
    /** En dessous : batterie faible (rouge). */
    val criticalBelow: Double = 12.0,
    /** Entre [criticalBelow] et cette valeur : batterie un peu basse (orange). */
    val lowBelow: Double = 12.4,
    /** Plage de charge alternateur (vert). */
    val chargingFrom: Double = 13.5,
    val chargingTo: Double = 14.8,
    /** Au-dessus : surtension (rouge). */
    val criticalAbove: Double = 15.0,
) {
    fun zone(v: Double?): Zone = when {
        v == null -> Zone.UNKNOWN
        v < criticalBelow -> Zone.CRITICAL
        v < lowBelow -> Zone.WARNING
        v > criticalAbove -> Zone.CRITICAL
        v > chargingTo -> Zone.WARNING
        v >= chargingFrom -> Zone.GOOD
        else -> Zone.NORMAL // 12,4–13,5 V : moteur coupé ou charge faible
    }
}

data class DashboardSettings(
    val maxPowerHp: Double = 220.0,
    val maxTorqueNm: Double = 450.0,
    /** Durée de maintien du repère de pic. */
    val peakHoldMs: Long = 3_000,
    /** Vitesse de retombée du pic, en fraction de l'échelle par seconde. */
    val peakDecayPerSec: Double = 0.25,
    /** Constante de temps du filtre d'entrée (lissage des à-coups). */
    val smoothingMs: Double = 80.0,
    /** Pulsation du ressort de l'aiguille (rad/s) : plus haut = plus nerveux. */
    val needleOmega: Double = 22.0,
    val coolant: TemperatureThresholds = TemperatureThresholds(),
    val oil: TemperatureThresholds = TemperatureThresholds(),
    val battery: BatteryThresholds = BatteryThresholds(),
)
