package dev.redline.telemetry

import dev.redline.obd.decode.CompiledConfig
import dev.redline.obd.decode.CompiledSignal
import dev.redline.obd.decode.CompiledSource
import dev.redline.obd.decode.ElmVoltage
import dev.redline.obd.decode.FormulaException
import dev.redline.obd.decode.StandardPids
import dev.redline.obd.decode.UdsDecoder
import dev.redline.obd.decode.UdsResult
import dev.redline.obd.elm.ConnectionLostException
import dev.redline.obd.elm.ElmResponse
import dev.redline.obd.elm.ElmSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Boucle de polling d'une session initialisée.
 *
 * Priorités :
 * - signaux `pollMs = 0` (régime, couple) : interrogés à chaque tour, regroupés en une seule
 *   requête multi-PID (`010C62`) si possible ;
 * - signaux périodiques (températures, batterie) : ajoutés à la requête multi-PID quand ils
 *   sont dus (gratuit), sinon une seule requête lente (AT/UDS) par tour, la plus en retard ;
 * - signaux `once` : lus une fois (réessayés toutes les [ONCE_RETRY_MS] en cas d'échec).
 *
 * Repli : une source qui échoue [MAX_FAILURES] fois de suite est abandonnée au profit de la
 * suivante dans le fichier de config. Si les requêtes multi-PID échouent, elles sont désactivées.
 *
 * [run] retourne quand le véhicule ne répond plus (contact coupé) et lève
 * [ConnectionLostException] si le dongle lui-même ne répond plus.
 */
internal class Poller(
    private val session: ElmSession,
    private val config: CompiledConfig,
    supportedPids: Set<Int>,
    private val wanted: Set<String>,
    private val clock: Clock,
    private val sink: (String, Sample) -> Unit,
    private val log: (String) -> Unit,
    private val onRate: (Double) -> Unit,
    /** Polling suspendu (console debug) : on n'envoie rien, sans conclure à un contact coupé. */
    private val paused: () -> Boolean = { false },
    /** Une commande AT manuelle a pu changer l'en-tête : le renvoyer avant la prochaine requête. */
    private val consumeHeaderDirty: () -> Boolean = { false },
    /** Verrou partagé avec la console : un tour de polling ne s'intercale jamais dans une séquence manuelle. */
    private val busLock: Mutex = Mutex(),
) {
    private inner class Runtime(val signal: CompiledSignal, val candidates: List<CompiledSource>) {
        var index = 0
        var failures = 0
        var nextDueMs = 0L
        var gotOnce = false
        val source: CompiledSource? get() = candidates.getOrNull(index)
        val id get() = signal.id

        /** Horodatage du dernier succès (pour détecter les réponses multi-PID incomplètes). */
        var lastSuccessMs = Long.MIN_VALUE

        fun success(now: Long) {
            lastSuccessMs = now
            failures = 0
            gotOnce = true
            nextDueMs = now + when {
                signal.once -> Long.MAX_VALUE
                else -> signal.pollMs
            }
        }

        private var lastFailureMs = Long.MIN_VALUE

        fun failure(now: Long, why: String) {
            // Un échec ne compte que si le véhicule a répondu à autre chose depuis l'échec
            // précédent : sinon c'est tout le véhicule qui se tait (contact coupé), pas la source.
            val counts = lastVehicleReplyMs > lastFailureMs
            lastFailureMs = now
            if (!counts) { nextDueMs = now + if (signal.once) ONCE_RETRY_MS else signal.pollMs; return }
            failures++
            nextDueMs = now + if (signal.once) ONCE_RETRY_MS else signal.pollMs
            if (failures >= MAX_FAILURES) {
                val old = source
                index++
                failures = 0
                nextDueMs = 0
                log("${signal.id} : source ${describe(old)} abandonnée ($why) → " + (source?.let(::describe) ?: "aucune autre source"))
                rebuildNeeded()
            }
        }
    }

    private val runtimes: Map<String, Runtime> = config.signals.associate { s ->
        s.id to Runtime(s, s.sources.filter { src ->
            src !is CompiledSource.Pid || supportedPids.isEmpty() || src.pid in supportedPids
        })
    }

    private var multiPid = config.elm.multiPid
    private var multiFailures = 0
    private var needed: List<Runtime> = emptyList()
    private var currentHeader: String? = null
    private val defaultHeader = if (session.canIdBits == 29) "18DB33F1" else "7DF"

    private var lastVehicleReplyMs = clock.nowMs()
    private var consecutiveTimeouts = 0
    private var fastCycles = 0
    private var rateWindowStart = clock.nowMs()

    init {
        rebuildNeeded()
        runtimes.values.filter { it.candidates.isEmpty() && it.id in closure(wanted) }.forEach {
            log("${it.id} : aucune source disponible (PID non supporté ou source désactivée)")
        }
        needed.forEach { log("${it.id} : source ${describe(it.source)}") }
    }

    /** Signaux réellement à interroger : signaux voulus + dépendances des dérivés actifs. */
    private fun rebuildNeeded() {
        // Un dérivé dont une dépendance n'a plus de source est inutilisable : on passe à la suite.
        var changed = true
        while (changed) {
            changed = false
            for (rt in runtimes.values) {
                val src = rt.source as? CompiledSource.Derived ?: continue
                if (src.dependencies.any { runtimes[it]?.source == null }) {
                    rt.index++
                    changed = true
                    log("${rt.id} : calcul dérivé impossible → " + (rt.source?.let(::describe) ?: "aucune autre source"))
                }
            }
        }
        needed = closure(wanted).mapNotNull { runtimes[it] }
            .filter { it.source != null && it.source !is CompiledSource.Derived }
    }

    private fun closure(ids: Set<String>): Set<String> {
        val out = mutableSetOf<String>()
        fun visit(id: String) {
            if (!out.add(id)) return
            (runtimes[id]?.source as? CompiledSource.Derived)?.dependencies?.forEach(::visit)
        }
        ids.forEach(::visit)
        return out
    }

    suspend fun run() {
        while (true) {
            if (paused()) {
                lastVehicleReplyMs = clock.nowMs()
                delay(PAUSE_POLL_MS)
                continue
            }
            val requests = busLock.withLock { pollOnce() }
            if (requests == 0) delay(IDLE_DELAY_MS)

            val silentFor = clock.nowMs() - lastVehicleReplyMs
            if (silentFor > VEHICLE_SILENCE_MS) {
                log("aucune réponse du véhicule depuis ${silentFor / 1000} s : contact coupé ?")
                return
            }
        }
    }

    /** Un tour de polling ; renvoie le nombre de requêtes envoyées. */
    private suspend fun pollOnce(): Int {
        if (consumeHeaderDirty()) currentHeader = HEADER_UNKNOWN
        val now = clock.nowMs()
        val due = needed.filter { rt ->
            when {
                rt.signal.once -> !rt.gotOnce && now >= rt.nextDueMs
                rt.signal.pollMs == 0L -> true
                else -> now >= rt.nextDueMs
            }
        }
        val fastPids = due.filter { it.source is CompiledSource.Pid && it.signal.pollMs == 0L && !it.signal.once }
        val slowPids = due.filter { it.source is CompiledSource.Pid } - fastPids.toSet()
        val fastOthers = due.filter { it.source !is CompiledSource.Pid && it.signal.pollMs == 0L && !it.signal.once }
        val slowOther = (due - fastPids.toSet() - slowPids.toSet() - fastOthers.toSet()).minByOrNull { it.nextDueMs }

        var requests = 0
        if (multiPid) {
            val pids = fastPids + slowPids
            pids.chunked(MAX_PIDS_PER_REQUEST).forEachIndexed { i, group ->
                // Les groupes supplémentaires (rares) ne passent qu'un tour sur deux pour ne pas freiner les jauges.
                if (i == 0 || fastPids.isEmpty() || fastCycles % 2 == 0) { pollPids(group); requests++ }
            }
        } else {
            fastPids.forEach { pollPids(listOf(it)); requests++ }
            slowPids.minByOrNull { it.nextDueMs }?.let { pollPids(listOf(it)); requests++ }
        }
        fastOthers.forEach { pollOther(it); requests++ }
        slowOther?.let { pollOther(it); requests++ }

        if (fastPids.isNotEmpty() || fastOthers.isNotEmpty()) countFastCycle()
        return requests
    }

    private suspend fun exec(cmd: String): ElmResponse {
        val r = session.execute(cmd, config.elm.timeoutMs)
        if (r == ElmResponse.Timeout) {
            if (++consecutiveTimeouts >= MAX_CONSECUTIVE_TIMEOUTS) throw ConnectionLostException()
        } else consecutiveTimeouts = 0
        return r
    }

    /** `null` = état laissé par l'initialisation (7DF, pas de filtre). */
    private suspend fun useHeader(header: String?, rxHeader: String?) {
        val key = header?.let { "$it/${rxHeader.orEmpty()}" }
        if (currentHeader == key) return
        exec("ATSH${header ?: defaultHeader}")
        exec(if (header != null && rxHeader != null) "ATCRA$rxHeader" else "ATCRA")
        currentHeader = key
    }

    /** Calculateur moteur adressé directement (11 bits seulement) ; abandonné s'il ne répond pas. */
    private var ecuHeader: String? = config.elm.ecuHeader?.uppercase()?.takeIf { session.canIdBits == 11 && it.length == 3 }
    private var ecuConfirmed = false
    private var ecuStrikes = 0

    private suspend fun useObdHeader() = useHeader(ecuHeader, config.elm.ecuRxHeader?.uppercase())

    private fun ecuReply(ok: Boolean) {
        val h = ecuHeader ?: return
        if (ecuConfirmed) return
        if (ok) { ecuConfirmed = true; log("mode 01 adressé au calculateur $h"); return }
        if (++ecuStrikes >= ECU_STRIKES) {
            ecuHeader = null
            log("le calculateur $h ne répond pas en mode 01 : retour à la requête générale 7DF")
        }
    }

    private suspend fun pollPids(group: List<Runtime>) {
        useObdHeader()
        val pids = group.map { (it.source as CompiledSource.Pid).pid }
        val cmd = "01" + pids.joinToString("") { "%02X".format(it) }
        val r = exec(cmd)
        val now = clock.nowMs()
        if (r is ElmResponse.Data) ecuReply(true) else if (r is ElmResponse.Error) ecuReply(false)
        if (r !is ElmResponse.Data) {
            if (group.size > 1) {
                // Le regroupement est-il en cause ? On interroge chaque PID seul.
                val before = lastVehicleReplyMs
                group.forEach { pollPids(listOf(it)) }
                if (lastVehicleReplyMs > before && ++multiFailures >= MULTI_PID_STRIKES) {
                    multiPid = false
                    log("requêtes multi-PID non supportées ($cmd → ${describe(r)}) : passage en requêtes simples")
                }
            } else group.forEach { it.failure(now, describe(r)) }
            return
        }
        lastVehicleReplyMs = now
        val values = HashMap<Int, ByteArray>()
        for (m in r.messages) {
            runCatching { StandardPids.splitMode01(m.payload) }.getOrNull()?.forEach { (pid, data) -> values.putIfAbsent(pid, data) }
        }
        val missing = mutableListOf<Runtime>()
        for (rt in group) {
            val src = rt.source as CompiledSource.Pid
            val data = values[src.pid]
            if (data == null) { missing += rt; continue }
            emit(rt, now) { src.formula.evaluate(data) }
        }
        if (missing.isEmpty()) return
        if (group.size == 1) { missing.forEach { it.failure(now, "PID absent de la réponse") }; return }
        // Réponse multi-PID partielle (calculateur qui limite le nombre de PID par réponse) :
        // on redemande les manquants seuls plutôt que d'abandonner leur source.
        val successBefore = missing.map { it.lastSuccessMs }
        missing.forEach { pollPids(listOf(it)) }
        val recovered = missing.zip(successBefore).any { (rt, t) -> rt.lastSuccessMs != t }
        if (recovered && ++multiFailures >= MULTI_PID_STRIKES) {
            multiPid = false
            log("réponses multi-PID incomplètes ($cmd) : passage en requêtes simples")
        }
    }

    private suspend fun pollOther(rt: Runtime) {
        when (val src = rt.source) {
            is CompiledSource.At -> {
                val r = exec(src.cmd)
                val now = clock.nowMs()
                val v = (r as? ElmResponse.Text)?.lines?.firstNotNullOfOrNull(ElmVoltage::parse)
                if (v == null) rt.failure(now, describe(r)) else emit(rt, now) { v }
            }
            is CompiledSource.Uds -> {
                useHeader(src.header, src.rxHeader)
                val r = exec(src.request)
                val now = clock.nowMs()
                if (r !is ElmResponse.Data) { rt.failure(now, describe(r)); return }
                lastVehicleReplyMs = now
                val msg = r.messages.firstOrNull { it.payload.isNotEmpty() && (it.payload[0].toInt() and 0xFF) in setOf(0x62, 0x7F) }
                when (val u = msg?.let { UdsDecoder.readDataByIdentifier(it.payload, src.did) }) {
                    is UdsResult.Positive -> emit(rt, now) { src.formula.evaluate(u.data) }
                    is UdsResult.Negative -> rt.failure(now, "NRC %02X %s".format(u.nrc, u.description))
                    is UdsResult.Invalid -> rt.failure(now, u.reason)
                    null -> rt.failure(now, "pas de réponse UDS")
                }
            }
            else -> Unit
        }
    }

    private inline fun emit(rt: Runtime, now: Long, compute: () -> Double) {
        val value = try {
            compute()
        } catch (e: FormulaException) {
            rt.failure(now, e.message ?: "formule"); return
        }
        rt.success(now)
        publish(rt.id, Sample(value, now))
    }

    private val latest = HashMap<String, Sample>()

    /** Publie une valeur puis recalcule les signaux dérivés qui en dépendent. */
    private fun publish(id: String, sample: Sample, depth: Int = 0) {
        latest[id] = sample
        sink(id, sample)
        checkFrozen(id, sample.value)
        if (depth > 8) return
        for (rt in runtimes.values) {
            val src = rt.source as? CompiledSource.Derived ?: continue
            if (id !in src.dependencies) continue
            val deps = src.dependencies.map { latest[it] ?: return@map null }
            if (deps.any { it == null }) continue
            val vars = src.dependencies.zip(deps).associate { (k, v) -> k to v!!.value }
            val value = try { src.formula.evaluate(variables = vars) } catch (e: FormulaException) { continue }
            publish(rt.id, Sample(value, deps.maxOf { it!!.timeMs }), depth + 1)
        }
    }

    /** Plages observées depuis l'activation de la source courante (valeur, signal de référence). */
    private class Spread(var lo: Double, var hi: Double, var refLo: Double, var refHi: Double)
    private val spreads = HashMap<String, Spread>()

    /**
     * Source figée : la valeur ne bouge pas alors que le signal de référence (régime) parcourt
     * plus de [FROZEN_REF_SPREAD]. Typique d'un PID annoncé mais non renseigné (0163 à 0,
     * 0162 bloqué) : on passe à la source suivante.
     */
    private fun checkFrozen(id: String, value: Double) {
        val rt = runtimes[id] ?: return
        val refId = rt.signal.mustVaryWith ?: return
        val ref = latest[refId]?.value ?: return
        val sp = spreads.getOrPut(id) { Spread(value, value, ref, ref) }
        sp.lo = minOf(sp.lo, value); sp.hi = maxOf(sp.hi, value)
        sp.refLo = minOf(sp.refLo, ref); sp.refHi = maxOf(sp.refHi, ref)
        if (sp.refHi - sp.refLo < FROZEN_REF_SPREAD || sp.hi - sp.lo >= FROZEN_VALUE_SPREAD) return
        val old = rt.source
        spreads.remove(id)
        rt.index++
        rt.failures = 0
        rt.nextDueMs = 0
        log("$id : source ${describe(old)} figée à ${"%.1f".format(value)} alors que $refId varie de " +
            "${sp.refLo.toInt()} à ${sp.refHi.toInt()} → " + (rt.source?.let(::describe) ?: "aucune autre source"))
        rebuildNeeded()
    }

    private fun countFastCycle() {
        fastCycles++
        val now = clock.nowMs()
        val elapsed = now - rateWindowStart
        if (elapsed >= RATE_WINDOW_MS) {
            onRate(fastCycles * 1000.0 / elapsed)
            fastCycles = 0
            rateWindowStart = now
        }
    }

    private fun describe(src: CompiledSource?): String = when (src) {
        is CompiledSource.Pid -> "PID ${src.request}"
        is CompiledSource.At -> src.cmd
        is CompiledSource.Uds -> "UDS ${src.header} ${src.request}"
        is CompiledSource.Derived -> "calcul « ${src.formula} »"
        null -> "aucune"
    }

    private fun describe(r: ElmResponse): String = when (r) {
        is ElmResponse.Error -> r.error.name
        ElmResponse.Timeout -> "timeout"
        is ElmResponse.Text -> "réponse texte « ${r.text} »"
        is ElmResponse.Data -> "données"
    }

    companion object {
        const val MAX_PIDS_PER_REQUEST = 6
        const val MAX_FAILURES = 3
        const val ONCE_RETRY_MS = 5_000L
        const val IDLE_DELAY_MS = 20L
        const val VEHICLE_SILENCE_MS = 4_000L
        const val MULTI_PID_STRIKES = 2
        const val MAX_CONSECUTIVE_TIMEOUTS = 5
        const val RATE_WINDOW_MS = 1_000L
        const val PAUSE_POLL_MS = 100L
        const val ECU_STRIKES = 3
        const val FROZEN_REF_SPREAD = 1_000.0
        const val FROZEN_VALUE_SPREAD = 0.5
        /** Valeur sentinelle : en-tête inconnu, à renvoyer quoi qu'il arrive. */
        private const val HEADER_UNKNOWN = "?"
    }
}
