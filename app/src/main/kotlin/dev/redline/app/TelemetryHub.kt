package dev.redline.app

import android.content.Context
import dev.redline.obd.decode.CompiledConfig
import dev.redline.obd.decode.DataSourceConfig
import dev.redline.obd.transport.FakeElm
import dev.redline.obd.transport.ObdTransport
import dev.redline.telemetry.Clock
import dev.redline.telemetry.DashboardAnimator
import dev.redline.telemetry.DashboardFrame
import dev.redline.telemetry.DashboardSettings
import dev.redline.telemetry.SimulatedVehicle
import dev.redline.telemetry.TelemetryEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Point central partagé par l'écran téléphone et Android Auto : possède le moteur de
 * télémétrie (une seule connexion au dongle pour tous les écrans).
 *
 * Étape 4 : simulation uniquement. Le Bluetooth et le service premier plan arrivent à l'étape 6.
 */
class TelemetryHub(private val context: Context) {

    enum class Mode(val label: String) { SIMULATION("SIM"), OBD("OBD") }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    val config: CompiledConfig by lazy {
        DataSourceConfig.load(context.assets.open("datasources.json").bufferedReader().use { it.readText() })
    }

    @Volatile var settings = DashboardSettings()
        private set

    @Volatile var mode = Mode.SIMULATION
        private set

    @Volatile var engine: TelemetryEngine? = null
        private set

    private var clients = 0

    /**
     * Un écran (téléphone, voiture) commence à utiliser les données. Le moteur démarre au
     * premier client et s'arrête quand le dernier s'en va.
     */
    @Synchronized
    fun acquire() {
        clients++
        if (job?.isActive == true) return
        val transport: ObdTransport = FakeElm(SimulatedVehicle(Clock.SYSTEM), name = "Simulateur", latencyMs = 45)
        val e = TelemetryEngine(transport, config, Clock.SYSTEM)
        engine = e
        job = scope.launch { e.run() }
    }

    @Synchronized
    fun release() {
        clients = (clients - 1).coerceAtLeast(0)
        if (clients == 0) {
            job?.cancel()
            job = null
        }
    }

    /**
     * Source d'images pour un écran. Chaque écran a son propre animateur (état d'animation
     * indépendant), alimenté par le même moteur. À utiliser depuis le thread de rendu.
     */
    fun newFrameSource() = FrameSource()

    inner class FrameSource {
        private val animator = DashboardAnimator(settings)

        fun frame(nowMs: Long): DashboardFrame {
            animator.updateSettings(settings)
            engine?.let { animator.onData(it.data.value, it.status.value) }
            return animator.frame(nowMs)
        }

        fun resetPeaks() = animator.resetPeaks()
    }
}
