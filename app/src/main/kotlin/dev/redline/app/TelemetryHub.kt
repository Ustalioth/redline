package dev.redline.app

import android.content.Context
import dev.redline.obd.decode.CompiledConfig
import dev.redline.obd.decode.DataSourceConfig
import dev.redline.obd.transport.FakeElm
import dev.redline.obd.transport.ObdConnection
import dev.redline.obd.transport.ObdTransport
import dev.redline.obd.transport.TransportException
import dev.redline.obd.transport.android.BleTransport
import dev.redline.obd.transport.android.SppTransport
import dev.redline.telemetry.Clock
import dev.redline.telemetry.DashboardAnimator
import dev.redline.telemetry.DashboardFrame
import dev.redline.telemetry.DashboardSettings
import dev.redline.telemetry.LinkStatus
import dev.redline.telemetry.SimulatedVehicle
import dev.redline.telemetry.TelemetryEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Point central partagé par l'écran téléphone, Android Auto et le service : possède le
 * moteur de télémétrie (une seule connexion au dongle pour tous les écrans) et la
 * configuration de connexion (simulation ou dongle).
 */
class TelemetryHub(private val context: Context) {

    enum class Mode(val label: String) { SIMULATION("SIM"), OBD("OBD") }

    /** Liaison Bluetooth du dongle. */
    enum class Link(val label: String) { CLASSIC("Bluetooth Classic"), BLE("BLE") }

    data class Dongle(val address: String, val name: String, val link: Link) {
        val label get() = "$name (${link.label})"
    }

    private val prefs = context.getSharedPreferences("redline", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    val settingsStore = SettingsStore(context)

    @Volatile var settings: DashboardSettings = settingsStore.load()
        private set

    /** Style du tableau de bord (lu à chaque image : gardé en mémoire). */
    @Volatile var dashStyle: dev.redline.render.DashStyle = settingsStore.dashStyle
        private set

    fun updateDashStyle(style: dev.redline.render.DashStyle) {
        settingsStore.dashStyle = style
        dashStyle = style
    }

    fun updateSettings(s: DashboardSettings) {
        settingsStore.save(s)
        settings = s
    }

    // ---- Fichier de sources de données ------------------------------------------------

    /**
     * Fichier de config modifiable : `Android/data/dev.redline.app/files/datasources.json`
     * (accessible par `adb push`). S'il existe et qu'il est valide, il remplace celui de l'APK.
     */
    val overrideFile: java.io.File get() = java.io.File(context.getExternalFilesDir(null) ?: context.filesDir, CONFIG_FILE)

    /** Problèmes du fichier personnalisé (s'il est invalide, la config intégrée est utilisée). */
    @Volatile var configError: String? = null
        private set

    @Volatile var configFromOverride = false
        private set

    @Volatile private var _config: CompiledConfig? = null

    val config: CompiledConfig
        get() = _config ?: synchronized(this) { _config ?: loadConfig().also { _config = it } }

    fun builtInConfigText(): String = context.assets.open(CONFIG_FILE).bufferedReader().use { it.readText() }

    private fun loadConfig(): CompiledConfig {
        configError = null
        configFromOverride = false
        val file = overrideFile
        if (file.exists()) {
            try {
                val text = file.readText()
                val parsed = DataSourceConfig.parse(text)
                val compiled = DataSourceConfig.compile(parsed)
                DataSourceConfig.warnings(parsed).forEach { log("config : $it") }
                configFromOverride = true
                log("config : fichier personnalisé ${file.path}")
                return compiled
            } catch (e: Exception) {
                configError = e.message ?: e.toString()
                log("config personnalisée invalide, config intégrée utilisée : $configError")
            }
        }
        return DataSourceConfig.load(builtInConfigText())
    }

    /** Vérifie un texte de config sans l'appliquer. Renvoie `null` s'il est valide, sinon le problème. */
    fun checkConfig(text: String): String? = try {
        DataSourceConfig.compile(DataSourceConfig.parse(text)); null
    } catch (e: Exception) {
        e.message ?: e.toString()
    }

    /** Relit la config (fichier personnalisé ou intégrée) et redémarre le moteur s'il tournait. */
    @Synchronized
    fun reloadConfig() {
        _config = loadConfig()
        if (job?.isActive == true) {
            stopEngine()
            startEngine()
        }
    }

    val mode: Mode get() = runCatching { Mode.valueOf(prefs.getString(KEY_MODE, null)!!) }.getOrDefault(Mode.SIMULATION)

    val dongle: Dongle?
        get() {
            val address = prefs.getString(KEY_ADDRESS, null) ?: return null
            val link = runCatching { Link.valueOf(prefs.getString(KEY_LINK, null)!!) }.getOrDefault(Link.CLASSIC)
            return Dongle(address, prefs.getString(KEY_NAME, null) ?: address, link)
        }

    private val _engine = MutableStateFlow<TelemetryEngine?>(null)
    val engineFlow: StateFlow<TelemetryEngine?> = _engine.asStateFlow()
    val engine: TelemetryEngine? get() = _engine.value

    @OptIn(ExperimentalCoroutinesApi::class)
    val status: Flow<LinkStatus> = _engine.flatMapLatest { it?.status ?: flowOf(LinkStatus.Idle) }

    private val _events = MutableSharedFlow<String>(replay = 200, extraBufferCapacity = 200, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Journal de connexion (tous moteurs confondus). */
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var clients = 0
    private val _uiClients = MutableStateFlow(0)
    /** Écrans affichés (téléphone, voiture). Le service s'arrête quand il n'y en a plus. */
    val uiClients: StateFlow<Int> = _uiClients.asStateFlow()

    /**
     * Un client commence à utiliser les données. Le moteur démarre au premier client et
     * s'arrête au départ du dernier.
     */
    @Synchronized
    fun acquire(ui: Boolean = true) {
        clients++
        if (ui) _uiClients.value++
        if (job?.isActive != true) startEngine()
    }

    @Synchronized
    fun release(ui: Boolean = true) {
        clients = (clients - 1).coerceAtLeast(0)
        if (ui) _uiClients.value = (_uiClients.value - 1).coerceAtLeast(0)
        if (clients == 0) stopEngine()
    }

    /** Change de source de données ; le moteur redémarre immédiatement s'il tournait. */
    @Synchronized
    fun configure(mode: Mode, dongle: Dongle? = this.dongle) {
        prefs.edit()
            .putString(KEY_MODE, mode.name)
            .apply {
                if (dongle == null) remove(KEY_ADDRESS).remove(KEY_NAME).remove(KEY_LINK)
                else putString(KEY_ADDRESS, dongle.address).putString(KEY_NAME, dongle.name).putString(KEY_LINK, dongle.link.name)
            }
            .apply()
        log("source : " + if (mode == Mode.SIMULATION) "simulation" else (dongle?.label ?: "dongle non choisi"))
        if (job?.isActive == true) {
            stopEngine()
            startEngine()
        }
    }

    private fun startEngine() {
        val e = TelemetryEngine(createTransport(), config, Clock.SYSTEM)
        _engine.value = e
        job = scope.launch {
            launch { e.events.collect { _events.emit(it) } }
            e.run()
        }
    }

    private fun stopEngine() {
        job?.cancel()
        job = null
    }

    private fun createTransport(): ObdTransport = when (mode) {
        Mode.SIMULATION -> FakeElm(SimulatedVehicle(Clock.SYSTEM), name = "Simulateur", latencyMs = 45)
        Mode.OBD -> when (val d = dongle) {
            null -> NoDongle
            else -> when (d.link) {
                Link.CLASSIC -> SppTransport(context, d.address, d.name)
                Link.BLE -> BleTransport(context, d.address, d.name, log = ::log)
            }
        }
    }

    private fun log(message: String) {
        _events.tryEmit(message)
    }

    private object NoDongle : ObdTransport {
        override val name = "aucun dongle"
        override suspend fun connect(): ObdConnection = throw TransportException("aucun dongle choisi (écran Connexion)")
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

    private companion object {
        const val CONFIG_FILE = "datasources.json"
        const val KEY_MODE = "mode"
        const val KEY_ADDRESS = "dongle_address"
        const val KEY_NAME = "dongle_name"
        const val KEY_LINK = "dongle_link"
    }
}
