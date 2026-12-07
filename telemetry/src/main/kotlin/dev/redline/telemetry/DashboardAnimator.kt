package dev.redline.telemetry

/** Valeur secondaire prête à afficher. */
data class SecondaryValue(val value: Double?, val zone: Zone)

/** Tout ce que le rendu doit dessiner pour une image. */
data class DashboardFrame(
    val powerHp: Double,
    val powerKw: Double,
    val powerPeakHp: Double,
    val torqueNm: Double,
    val torquePeakNm: Double,
    /** Fractions d'échelle 0..1 (pour l'arc et sa couleur). */
    val powerFraction: Double,
    val torqueFraction: Double,
    val coolant: SecondaryValue,
    val oil: SecondaryValue,
    val battery: SecondaryValue,
    val link: LinkStatus,
    /** Données récentes et véhicule interrogé : sinon les jauges sont grisées. */
    val live: Boolean,
)

/**
 * Transforme les échantillons bruts en images animées.
 * [onData] à chaque nouvel échantillon, [frame] à chaque vsync.
 */
class DashboardAnimator(settings: DashboardSettings = DashboardSettings()) {

    var settings: DashboardSettings = settings
        private set

    private var power = newPowerGauge()
    private var torque = newTorqueGauge()
    private var data = VehicleData()
    private var link: LinkStatus = LinkStatus.Idle
    private var lastMainSampleMs = Long.MIN_VALUE
    private var lastPushedKey: Pair<Long?, Long?>? = null

    private fun newPowerGauge() = GaugeAnimator(settings.maxPowerHp, settings.smoothingMs, settings.needleOmega, settings.peakHoldMs, settings.peakDecayPerSec)
    private fun newTorqueGauge() = GaugeAnimator(settings.maxTorqueNm, settings.smoothingMs, settings.needleOmega, settings.peakHoldMs, settings.peakDecayPerSec)

    fun updateSettings(s: DashboardSettings) {
        if (s == settings) return
        settings = s
        power = newPowerGauge()
        torque = newTorqueGauge()
        lastPushedKey = null
    }

    /** Remet les repères de pic sur la position actuelle des aiguilles. */
    fun resetPeaks() {
        power.resetPeak()
        torque.resetPeak()
    }

    fun onData(data: VehicleData, link: LinkStatus) {
        this.data = data
        this.link = link
        val t = data["torque"]
        val r = data["rpm"]
        val key = t?.timeMs to r?.timeMs
        if (key == lastPushedKey) return
        lastPushedKey = key
        if (t != null && r != null) {
            torque.setTarget(t.value.coerceAtLeast(0.0))
            power.setTarget(PowerCalc.horsepower(t.value, r.value))
            lastMainSampleMs = maxOf(t.timeMs, r.timeMs)
        }
    }

    fun frame(nowMs: Long): DashboardFrame {
        val live = link is LinkStatus.Polling && nowMs - lastMainSampleMs < STALE_MS
        if (!live) {
            power.setTarget(0.0)
            torque.setTarget(0.0)
        }
        val hp = power.update(nowMs)
        val nm = torque.update(nowMs)
        val polling = link is LinkStatus.Polling
        fun secondary(id: String) = if (polling) data.value(id) else null
        val coolant = secondary("coolant")
        val oil = secondary("oil_temp")
        val battery = if (polling || link is LinkStatus.VehicleAsleep) data.value("battery") ?: (link as? LinkStatus.VehicleAsleep)?.voltage else null
        return DashboardFrame(
            powerHp = hp,
            powerKw = hp / PowerCalc.HP_PER_KW,
            powerPeakHp = power.peak,
            torqueNm = nm,
            torquePeakNm = torque.peak,
            powerFraction = (hp / settings.maxPowerHp).coerceIn(0.0, 1.0),
            torqueFraction = (nm / settings.maxTorqueNm).coerceIn(0.0, 1.0),
            coolant = SecondaryValue(coolant, settings.coolant.zone(coolant)),
            oil = SecondaryValue(oil, settings.oil.zone(oil)),
            battery = SecondaryValue(battery, settings.battery.zone(battery)),
            link = link,
            live = live,
        )
    }

    companion object {
        /** Au-delà, les jauges principales retombent à zéro (plus de données fraîches). */
        const val STALE_MS = 1_500L
    }
}
