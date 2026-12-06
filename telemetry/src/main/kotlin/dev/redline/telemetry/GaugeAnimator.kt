package dev.redline.telemetry

import kotlin.math.exp

/**
 * Animation d'une aiguille à partir d'échantillons espacés (5–15 Hz), évaluée à chaque image (60 fps).
 *
 * 1. Filtre passe-bas du 1er ordre sur la consigne (lisse les marches de quantification) ;
 * 2. ressort amorti critique : l'aiguille rejoint la consigne vite, sans dépassement ;
 * 3. repère de pic : maintenu [DashboardSettings.peakHoldMs], puis retombe doucement.
 */
class GaugeAnimator(
    private val scaleMax: Double,
    private val smoothingMs: Double = 80.0,
    private val omega: Double = 22.0,
    private val peakHoldMs: Long = 3_000,
    private val peakDecayPerSec: Double = 0.25,
) {
    private var target = 0.0
    private var filtered = 0.0
    private var position = 0.0
    private var velocity = 0.0
    private var lastMs: Long? = null

    var peak = 0.0; private set
    private var peakTimeMs = 0L

    /** Valeur affichée (aiguille). */
    val value: Double get() = position

    fun setTarget(value: Double) {
        target = value.coerceIn(0.0, scaleMax * 1.1)
    }

    /** Avance l'animation jusqu'à [nowMs]. */
    fun update(nowMs: Long): Double {
        val last = lastMs ?: nowMs
        lastMs = nowMs
        // Image très en retard (appli en arrière-plan) : on ne rejoue pas plus de 0,5 s.
        val frameDt = (nowMs - last).coerceIn(0, 500) / 1000.0
        var dt = frameDt
        while (dt > 0) {
            val h = minOf(dt, MAX_STEP_S)
            integrate(h)
            dt -= h
        }
        updatePeak(nowMs, frameDt)
        return position
    }

    private fun integrate(h: Double) {
        filtered += (target - filtered) * (1 - exp(-h * 1000.0 / smoothingMs))
        // Ressort amorti critique : x'' = ω²(cible − x) − 2ω x' (Euler semi-implicite).
        val accel = omega * omega * (filtered - position) - 2 * omega * velocity
        velocity += accel * h
        position += velocity * h
        if (position < 0) { position = 0.0; if (velocity < 0) velocity = 0.0 }
    }

    private fun updatePeak(nowMs: Long, dt: Double) {
        if (position >= peak) {
            peak = position
            peakTimeMs = nowMs
        } else if (nowMs - peakTimeMs > peakHoldMs) {
            peak = maxOf(peak - scaleMax * peakDecayPerSec * dt, position)
        }
    }

    fun resetPeak() { peak = position; peakTimeMs = lastMs ?: 0 }

    companion object {
        private const val MAX_STEP_S = 0.004
    }
}
