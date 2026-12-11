package dev.redline.obd.decode

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * Modèle du fichier `datasources.json`. Voir le README pour la documentation complète.
 *
 * Chaque signal possède une liste ordonnée de sources ; à l'exécution la première source
 * activée, supportée par le véhicule et qui répond correctement est retenue.
 */

@Serializable
data class ConfigFile(
    val version: Int,
    val elm: ElmSettings = ElmSettings(),
    val signals: List<SignalConfig>,
)

@Serializable
data class ElmSettings(
    /** Protocole forcé (`ATSPx`) : "6" = ISO 15765-4 CAN 11 bits 500 kbit/s. */
    val protocol: String = "6",
    /** Protocole de repli si le premier échoue ("0" = automatique). */
    val fallbackProtocol: String = "0",
    /** Timeout par commande côté application. */
    val timeoutMs: Long = 500,
    /** Regrouper plusieurs PID mode 01 dans une requête (CAN uniquement). */
    val multiPid: Boolean = true,
    /**
     * Calculateur moteur interrogé directement pour le mode 01 (`ATSH`), au lieu de la requête
     * générale 7DF à laquelle tous les calculateurs répondent (moteur, boîte…). `null` = 7DF.
     * Repli automatique sur 7DF si ce calculateur ne répond pas.
     */
    val ecuHeader: String? = null,
    /** Réponses acceptées (`ATCRA`) avec [ecuHeader], ex. "7E8". */
    val ecuRxHeader: String? = null,
)

@Serializable
data class SignalConfig(
    val id: String,
    val unit: String = "",
    /** Période de rafraîchissement souhaitée ; 0 = aussi souvent que possible. */
    val pollMs: Long = 0,
    /** Lu une seule fois après la connexion (ex. couple de référence). */
    val once: Boolean = false,
    /**
     * Signal qui doit bouger quand celui-ci bouge (ex. "rpm" pour le couple) : si la source
     * courante reste figée alors que ce signal varie fortement, elle est abandonnée.
     */
    val mustVaryWith: String? = null,
    val sources: List<SourceConfig>,
    val comment: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
sealed interface SourceConfig {
    val enabled: Boolean

    /** PID OBD-II standard, mode 01. */
    @Serializable
    @SerialName("pid")
    data class Pid(
        val pid: String,
        val formula: String,
        override val enabled: Boolean = true,
        val comment: String? = null,
    ) : SourceConfig

    /** Commande AT de l'ELM327 qui renvoie une valeur (seul `ATRV` est prévu). */
    @Serializable
    @SerialName("at")
    data class At(
        val cmd: String,
        override val enabled: Boolean = true,
        val comment: String? = null,
    ) : SourceConfig

    /** UDS ReadDataByIdentifier `22 DID` envoyé à un calculateur précis. */
    @Serializable
    @SerialName("uds")
    data class Uds(
        /** En-tête CAN d'émission (`ATSH`), ex. "7E0". */
        val header: String,
        /** En-tête CAN de réception attendu (`ATCRA`), ex. "7E8". */
        val rxHeader: String? = null,
        /** DID sur 4 caractères hexadécimaux, ou "TODO". */
        val did: String,
        val formula: String,
        override val enabled: Boolean = true,
        val comment: String? = null,
    ) : SourceConfig

    /** Valeur calculée à partir d'autres signaux. */
    @Serializable
    @SerialName("derived")
    data class Derived(
        val formula: String,
        override val enabled: Boolean = true,
        val comment: String? = null,
    ) : SourceConfig
}

/** Source compilée, prête à l'emploi. */
sealed interface CompiledSource {
    data class Pid(val pid: Int, val formula: Formula) : CompiledSource {
        /** Requête OBD sous forme de texte, ex. "010C". */
        val request: String get() = "01%02X".format(pid)
    }
    data class At(val cmd: String) : CompiledSource
    data class Uds(val header: String, val rxHeader: String?, val did: Int, val formula: Formula) : CompiledSource {
        val request: String get() = "22%04X".format(did)
    }
    data class Derived(val formula: Formula) : CompiledSource {
        val dependencies: Set<String> get() = formula.dependencies
    }
}

data class CompiledSignal(
    val id: String,
    val unit: String,
    val pollMs: Long,
    val once: Boolean,
    val mustVaryWith: String? = null,
    /** Sources activées uniquement, dans l'ordre de préférence. */
    val sources: List<CompiledSource>,
)

data class CompiledConfig(val elm: ElmSettings, val signals: List<CompiledSignal>) {
    private val byId = signals.associateBy { it.id }
    operator fun get(id: String): CompiledSignal? = byId[id]
}

class ConfigException(val problems: List<String>) :
    IllegalArgumentException("Configuration invalide :\n- " + problems.joinToString("\n- "))

object DataSourceConfig {

    /** Signaux attendus par le tableau de bord. */
    val DASHBOARD_SIGNALS = setOf("rpm", "torque", "coolant", "oil_temp", "battery")

    private val json = Json {
        ignoreUnknownKeys = false
        classDiscriminator = "type"
    }

    private val HEADER = Regex("^[0-9A-F]{3}$|^[0-9A-F]{6}$|^[0-9A-F]{8}$")
    private val ALLOWED_VALUE_AT = setOf("ATRV")

    fun parse(text: String): ConfigFile = json.decodeFromString(ConfigFile.serializer(), text)

    /**
     * Valide et compile. Les sources désactivées sont seulement vérifiées superficiellement :
     * elles peuvent contenir des "TODO". Lève [ConfigException] si un problème bloquant existe.
     */
    fun compile(file: ConfigFile): CompiledConfig {
        val problems = mutableListOf<String>()
        if (file.version != 1) problems += "version ${file.version} non supportée (attendu : 1)"

        val ids = file.signals.map { it.id }
        ids.groupBy { it }.filterValues { it.size > 1 }.keys.forEach { problems += "signal '$it' défini plusieurs fois" }

        val compiled = file.signals.map { s ->
            val sources = s.sources.filter { it.enabled }.mapIndexedNotNull { i, src ->
                try {
                    compileSource(src, ids.toSet())
                } catch (e: IllegalArgumentException) {
                    problems += "${s.id}, source ${i + 1} : ${e.message}"
                    null
                }
            }
            if (s.pollMs < 0) problems += "${s.id} : pollMs négatif"
            if (s.mustVaryWith != null && s.mustVaryWith !in ids) problems += "${s.id} : mustVaryWith '${s.mustVaryWith}' inconnu"
            CompiledSignal(s.id, s.unit, s.pollMs, s.once, s.mustVaryWith, sources)
        }

        file.elm.ecuHeader?.let { if (!HEADER.matches(it.uppercase())) problems += "elm.ecuHeader '$it' invalide" }
        file.elm.ecuRxHeader?.let { if (!HEADER.matches(it.uppercase())) problems += "elm.ecuRxHeader '$it' invalide" }
        if (file.elm.ecuRxHeader != null && file.elm.ecuHeader == null) problems += "elm.ecuRxHeader sans ecuHeader"
        detectCycles(compiled)?.let { problems += "dépendance circulaire : $it" }
        if (problems.isNotEmpty()) throw ConfigException(problems)
        return CompiledConfig(file.elm, compiled)
    }

    fun load(text: String): CompiledConfig = compile(parse(text))

    /** Avertissements non bloquants (signal sans source active, DID à compléter…). */
    fun warnings(file: ConfigFile): List<String> = buildList {
        val ids = file.signals.map { it.id }.toSet()
        (DASHBOARD_SIGNALS - ids).forEach { add("signal du tableau de bord absent : $it") }
        file.signals.forEach { s ->
            if (s.sources.none { it.enabled }) add("${s.id} : aucune source activée")
            s.sources.filterIsInstance<SourceConfig.Uds>().filter { it.did.equals("TODO", true) }
                .forEach { _ -> add("${s.id} : DID UDS à compléter (source désactivée)") }
        }
    }

    private fun compileSource(src: SourceConfig, ids: Set<String>): CompiledSource = when (src) {
        is SourceConfig.Pid -> {
            val pid = src.pid.uppercase()
            require(pid.length == 2 && Hex.isHex(pid)) { "PID '${src.pid}' invalide (2 caractères hex attendus)" }
            val pidValue = pid.toInt(16)
            require(pidValue !in StandardPids.SUPPORT_PIDS) { "PID $pid réservé à la découverte" }
            val f = Formula.parse(src.formula)
            require(f.dependencies.isEmpty()) { "une formule PID ne peut utiliser que A–Z, pas ${f.dependencies}" }
            StandardPids.dataLength(pidValue)?.let { len ->
                require(f.maxByteIndex < len) { "la formule lit ${'A' + f.maxByteIndex} mais le PID $pid ne renvoie que $len octet(s)" }
            }
            CompiledSource.Pid(pidValue, f)
        }
        is SourceConfig.At -> {
            val cmd = src.cmd.uppercase().filterNot { it.isWhitespace() }
            require(cmd in ALLOWED_VALUE_AT) { "commande AT '${src.cmd}' non prévue comme source (autorisées : $ALLOWED_VALUE_AT)" }
            CompiledSource.At(cmd)
        }
        is SourceConfig.Uds -> {
            val header = src.header.uppercase()
            require(HEADER.matches(header)) { "en-tête '${src.header}' invalide" }
            val rx = src.rxHeader?.uppercase()
            require(rx == null || HEADER.matches(rx)) { "rxHeader '${src.rxHeader}' invalide" }
            val did = src.did.uppercase()
            require(did.length == 4 && Hex.isHex(did)) { "DID '${src.did}' invalide (4 caractères hex attendus)" }
            val f = Formula.parse(src.formula)
            require(f.dependencies.isEmpty()) { "une formule UDS ne peut utiliser que A–Z, pas ${f.dependencies}" }
            CompiledSource.Uds(header, rx, did.toInt(16), f)
        }
        is SourceConfig.Derived -> {
            val f = Formula.parse(src.formula)
            require(f.maxByteIndex < 0) { "une formule dérivée ne lit pas d'octets bruts" }
            val unknown = f.dependencies - ids
            require(unknown.isEmpty()) { "signaux inconnus : $unknown" }
            CompiledSource.Derived(f)
        }
    }

    private fun detectCycles(signals: List<CompiledSignal>): String? {
        val deps = signals.groupBy { it.id }.mapValues { (_, same) ->
            same.flatMap { s -> s.sources.filterIsInstance<CompiledSource.Derived>().flatMap { it.dependencies } }.toSet()
        }
        val state = mutableMapOf<String, Int>() // 1 = en cours, 2 = terminé
        fun visit(id: String, path: List<String>): String? {
            when (state[id]) {
                1 -> return (path + id).joinToString(" → ")
                2 -> return null
            }
            state[id] = 1
            for (d in deps[id].orEmpty()) visit(d, path + id)?.let { return it }
            state[id] = 2
            return null
        }
        return deps.keys.firstNotNullOfOrNull { visit(it, emptyList()) }
    }
}
