package dev.redline.obd.elm

import dev.redline.obd.decode.Hex

/** Message reconstitué d'un calculateur (trames ISO-TP réassemblées, sans octet PCI). */
class EcuMessage(
    /** En-tête CAN de l'émetteur (ex. "7E8") ; `null` si les en-têtes sont désactivés. */
    val header: String?,
    val payload: ByteArray,
) {
    override fun toString() = (header?.let { "$it: " } ?: "") + Hex.encode(payload, " ")
}

enum class ElmError(val token: String) {
    NO_DATA("NO DATA"),
    UNKNOWN_COMMAND("?"),
    CAN_ERROR("CAN ERROR"),
    STOPPED("STOPPED"),
    UNABLE_TO_CONNECT("UNABLE TO CONNECT"),
    BUS_INIT_ERROR("BUS INIT:"),
    BUS_BUSY("BUS BUSY"),
    BUS_ERROR("BUS ERROR"),
    BUFFER_FULL("BUFFER FULL"),
    DATA_ERROR("DATA ERROR"),
    FB_ERROR("FB ERROR"),
    RX_ERROR("<RX ERROR"),
    LOW_VOLTAGE_RESET("LV RESET"),
    ACTIVITY_ALERT("ACT ALERT"),
    INTERNAL_ERROR("ERR"),
    /** Réponse illisible (clone bavard, octets parasites…). */
    GARBAGE(""),
    ;

    /** Erreurs qui indiquent un véhicule absent ou endormi (contact coupé). */
    val meansNoVehicle: Boolean get() = this == NO_DATA || this == UNABLE_TO_CONNECT || this == CAN_ERROR || this == BUS_INIT_ERROR

    companion object {
        private val ERR_CODE = Regex("^ERR\\d\\d$")

        fun match(line: String): ElmError? = when {
            line == "?" -> UNKNOWN_COMMAND
            ERR_CODE.matches(line) -> INTERNAL_ERROR
            line.startsWith("BUS INIT:") -> if (line.endsWith("OK")) null else BUS_INIT_ERROR
            else -> entries.firstOrNull { it.token.length > 1 && it != INTERNAL_ERROR && line.startsWith(it.token) }
        }
    }
}

sealed interface ElmResponse {
    /** Réponse texte d'une commande AT (« OK », « ELM327 v1.5 », « 12.6V »…). */
    data class Text(val lines: List<String>) : ElmResponse {
        val isOk: Boolean get() = lines.lastOrNull() == "OK"
        val text: String get() = lines.joinToString("\n")
    }

    /** Réponse véhicule, un message par calculateur ayant répondu. */
    data class Data(val messages: List<EcuMessage>) : ElmResponse {
        val first: ByteArray get() = messages.first().payload
    }

    data class Error(val error: ElmError, val lines: List<String>) : ElmResponse

    /** Pas de prompt `>` reçu dans le délai imparti. */
    data object Timeout : ElmResponse
}

/**
 * Analyse de la sortie brute de l'ELM327 (texte jusqu'au prompt `>`).
 *
 * Gère : écho résiduel, `SEARCHING...`, `BUS INIT: ...OK`, réponses avec ou sans espaces,
 * plusieurs calculateurs, multi-trame ISO-TP avec en-têtes (FF/CF) ou sans (`0:`, `1:`…),
 * et filtre les réponses intermédiaires « response pending » (`7F xx 78`).
 */
object ElmResponseParser {

    private val LENGTH_LINE = Regex("^[0-9A-F]{3}$")
    private val INDEXED_LINE = Regex("^([0-9A-F]):\\s*(.*)$")
    private val NOISE = listOf("SEARCHING...", "SEARCHING")

    /**
     * @param command commande envoyée (normalisée), pour retirer l'écho.
     * @param headerBits `null` si en-têtes désactivés (`ATH0`), sinon 11 ou 29.
     */
    fun parse(command: String, raw: String, headerBits: Int? = null): ElmResponse {
        val lines = raw.substringBefore('>')
            .split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.replace(" ", "").equals(command, ignoreCase = true) }
            .filterNot { it in NOISE || (it.startsWith("BUS INIT:") && it.endsWith("OK")) }
            .map { it.uppercase() }

        if (command.startsWith("AT")) {
            val err = lines.firstNotNullOfOrNull(ElmError::match)
            return if (err == ElmError.UNKNOWN_COMMAND) ElmResponse.Error(err, lines) else ElmResponse.Text(lines)
        }

        val errors = lines.mapNotNull(ElmError::match)
        val dataLines = lines.filter { ElmError.match(it) == null }
        if (dataLines.isEmpty()) {
            return ElmResponse.Error(errors.firstOrNull() ?: ElmError.NO_DATA, lines)
        }
        val messages = try {
            if (headerBits == null) parseWithoutHeaders(dataLines) else parseWithHeaders(dataLines, headerBits)
        } catch (e: IllegalArgumentException) {
            return ElmResponse.Error(ElmError.GARBAGE, lines)
        }
        if (messages.isEmpty()) return ElmResponse.Error(errors.firstOrNull() ?: ElmError.GARBAGE, lines)
        return ElmResponse.Data(dropResponsePending(messages))
    }

    private fun parseWithoutHeaders(lines: List<String>): List<EcuMessage> {
        val out = mutableListOf<EcuMessage>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (LENGTH_LINE.matches(line) && i + 1 < lines.size && INDEXED_LINE.matches(lines[i + 1])) {
                // Multi-trame sans en-têtes : "014", "0: ...", "1: ..."
                val length = line.toInt(16)
                val sb = StringBuilder()
                i++
                while (i < lines.size) {
                    val m = INDEXED_LINE.matchEntire(lines[i]) ?: break
                    sb.append(m.groupValues[2].replace(" ", ""))
                    i++
                }
                val bytes = Hex.decode(sb.toString())
                require(bytes.size >= length) { "multi-trame incomplète" }
                out += EcuMessage(null, bytes.copyOf(length))
            } else {
                out += EcuMessage(null, Hex.decode(line.replace(" ", "")))
                i++
            }
        }
        return out
    }

    private fun parseWithHeaders(lines: List<String>, headerBits: Int): List<EcuMessage> {
        val headerLen = if (headerBits == 29) 8 else 3
        val pending = LinkedHashMap<String, Pair<Int, MutableList<Byte>>>()
        val out = mutableListOf<EcuMessage>()
        for (line in lines) {
            val compact = line.replace(" ", "")
            require(compact.length > headerLen + 2) { "trame trop courte" }
            val header = compact.substring(0, headerLen)
            val frame = Hex.decode(compact.substring(headerLen))
            val pci = frame[0].toInt() and 0xFF
            when (pci shr 4) {
                0x0 -> {
                    val len = pci and 0x0F
                    require(len in 1..frame.size - 1) { "longueur de trame simple invalide" }
                    out += EcuMessage(header, frame.copyOfRange(1, 1 + len))
                }
                0x1 -> {
                    val len = ((pci and 0x0F) shl 8) or (frame[1].toInt() and 0xFF)
                    pending[header] = len to frame.drop(2).toMutableList()
                }
                0x2 -> {
                    val (len, acc) = pending[header] ?: throw IllegalArgumentException("trame consécutive orpheline")
                    acc += frame.drop(1)
                    if (acc.size >= len) {
                        out += EcuMessage(header, acc.take(len).toByteArray())
                        pending.remove(header)
                    }
                }
                0x3 -> Unit // trame de contrôle de flux : ignorée
                else -> throw IllegalArgumentException("PCI inconnu")
            }
        }
        require(pending.isEmpty()) { "multi-trame incomplète" }
        return out
    }

    /** Retire les « 7F xx 78 » (réponse en attente) si une vraie réponse suit. */
    private fun dropResponsePending(messages: List<EcuMessage>): List<EcuMessage> {
        fun pendingMsg(m: EcuMessage) = m.payload.size == 3 && (m.payload[0].toInt() and 0xFF) == 0x7F && (m.payload[2].toInt() and 0xFF) == 0x78
        val real = messages.filterNot(::pendingMsg)
        return real.ifEmpty { messages }
    }
}
