package dev.redline.telemetry

import dev.redline.obd.decode.CompiledConfig
import dev.redline.obd.decode.DataSourceConfig
import dev.redline.obd.elm.ConnectionLostException
import dev.redline.obd.elm.ElmExchange
import dev.redline.obd.elm.ElmInitializer
import dev.redline.obd.elm.ElmResponse
import dev.redline.obd.elm.ElmSession
import dev.redline.obd.elm.InitResult
import dev.redline.obd.elm.PidDiscovery
import dev.redline.obd.transport.ObdConnection
import dev.redline.obd.transport.ObdTransport
import dev.redline.obd.transport.TransportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import dev.redline.obd.transport.CommandGuard

/**
 * Orchestration complète : connexion → initialisation → découverte → polling, avec
 * reconnexion automatique. Ne lève jamais d'exception vers l'appelant (sauf annulation) :
 * dongle endormi, contact coupé ou Bluetooth perdu se traduisent par un [LinkStatus].
 *
 * Lancer [run] dans une coroutine (service Android, test…) ; l'annuler pour arrêter.
 */
class TelemetryEngine(
    private val transport: ObdTransport,
    private val config: CompiledConfig,
    private val clock: Clock = Clock.SYSTEM,
    private val backoff: Backoff = Backoff(),
    /** Signaux à afficher ; leurs dépendances sont ajoutées automatiquement. */
    private val wanted: Set<String> = DataSourceConfig.DASHBOARD_SIGNALS,
) {
    private val _status = MutableStateFlow<LinkStatus>(LinkStatus.Idle)
    val status: StateFlow<LinkStatus> = _status.asStateFlow()

    private val _data = MutableStateFlow(VehicleData())
    val data: StateFlow<VehicleData> = _data.asStateFlow()

    private val _exchanges = MutableSharedFlow<ElmExchange>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Tous les échanges avec le dongle (console debug). */
    val exchanges: SharedFlow<ElmExchange> = _exchanges.asSharedFlow()

    private val _events = MutableSharedFlow<String>(replay = 100, extraBufferCapacity = 100, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Journal lisible : découverte des PID, choix des sources, reconnexions. */
    val events: SharedFlow<String> = _events.asSharedFlow()

    @Volatile private var session: ElmSession? = null

    /** Suspend le polling (console debug) sans couper la connexion. */
    @Volatile var pollingPaused: Boolean = false

    @Volatile private var headerDirty = false

    /** Partagé avec le poller : la console prend le bus le temps d'une séquence. */
    private val busLock = Mutex()

    /** PID supportés lors de la dernière découverte. */
    @Volatile var supportedPids: Set<Int> = emptySet()
        private set

    suspend fun run() {
        var attempt = 0
        while (true) {
            _status.value = LinkStatus.Connecting(transport.name)
            var reason: String
            var connection: ObdConnection? = null
            try {
                connection = transport.connect()
                val s = ElmSession(connection).also { it.listener = { ex -> _exchanges.tryEmit(ex) } }
                session = s
                runSession(s) { attempt = 0 }
                reason = "session terminée"
            } catch (e: CancellationException) {
                throw e
            } catch (e: TransportException) {
                reason = e.message ?: "erreur de transport"
            } catch (e: Exception) {
                // Filet de sécurité : rien ne doit faire planter l'app.
                reason = "erreur inattendue : ${e::class.simpleName} ${e.message.orEmpty()}"
            } finally {
                session = null
                connection?.let { c -> withContext(NonCancellable) { runCatching { c.close() } } }
            }
            val wait = backoff.delayFor(attempt)
            log("déconnecté ($reason), nouvelle tentative dans ${wait / 1000.0} s")
            _status.value = LinkStatus.Reconnecting(++attempt, wait, reason)
            delay(wait)
        }
    }

    private suspend fun runSession(s: ElmSession, onReady: () -> Unit) {
        while (true) {
            // En veille, on garde l'état « véhicule en veille » pendant les tentatives de réveil.
            if (_status.value !is LinkStatus.VehicleAsleep) _status.value = LinkStatus.Initializing
            when (val init = ElmInitializer(config.elm).initialize(s)) {
                is InitResult.Failed -> throw TransportException("initialisation : ${init.reason}")
                is InitResult.NoVehicle -> {
                    onReady() // le dongle répond : inutile d'allonger le délai de reconnexion
                    if (_status.value !is LinkStatus.VehicleAsleep) log("${init.version} connecté, véhicule muet (${init.reason})")
                    _status.value = LinkStatus.VehicleAsleep(init.voltage)
                    delay(ASLEEP_RETRY_MS)
                }
                is InitResult.Ready -> {
                    onReady()
                    log("${init.info.version}, protocole ${init.info.protocol}, ${init.info.voltage ?: "?"} V")
                    _status.value = LinkStatus.Discovering
                    val discovery = PidDiscovery.discover(s)
                    discovery.log.forEach(::log)
                    supportedPids = discovery.supported
                    val polling = LinkStatus.Polling(init.info.version, init.info.protocol)
                    _status.value = polling
                    Poller(
                        session = s,
                        config = config,
                        supportedPids = discovery.supported,
                        wanted = wanted,
                        clock = clock,
                        sink = { id, sample -> _data.update { it.with(id, sample) } },
                        log = ::log,
                        onRate = { hz -> if (_status.value is LinkStatus.Polling) _status.value = polling.copy(fastRateHz = hz) },
                        paused = { pollingPaused },
                        consumeHeaderDirty = { headerDirty.also { headerDirty = false } },
                        busLock = busLock,
                    ).run()
                    // Retour du poller = véhicule muet : on réinitialise pour confirmer.
                }
            }
        }
    }

    /**
     * Requête brute (console debug), exécutée entre deux tours de polling.
     * La commande passe par la liste blanche : une commande interdite lève
     * [dev.redline.obd.transport.ForbiddenCommandException] sans rien envoyer.
     */
    suspend fun sendRaw(command: String, timeoutMs: Long = 2_000): ElmResponse =
        sendSequence(listOf(command), timeoutMs).single().second

    /**
     * Séquence atomique (ex. `ATSH7E0`, `ATCRA7E8`, `22ABCD`) : le polling ne s'intercale pas.
     * **Toutes** les commandes sont contrôlées avant d'en envoyer une seule. Après une commande
     * AT, le poller renvoie ses propres en-têtes avant sa prochaine requête.
     */
    suspend fun sendSequence(commands: List<String>, timeoutMs: Long = 2_000): List<Pair<String, ElmResponse>> {
        val guarded = commands.map(CommandGuard::require)
        val s = session ?: throw TransportException("dongle non connecté")
        // Jamais sur le thread de l'appelant (l'UI) : les échanges ont leurs propres délais.
        return withContext(Dispatchers.Default) { busLock.withLock {
            try {
                guarded.map { cmd -> cmd.text to s.execute(cmd, timeoutMs) }
            } catch (e: ConnectionLostException) {
                throw TransportException("connexion perdue", e)
            } finally {
                if (guarded.any { it.isAt }) headerDirty = true
            }
        } }
    }

    private fun log(message: String) {
        _events.tryEmit(message)
    }

    companion object {
        const val ASLEEP_RETRY_MS = 5_000L
    }
}
