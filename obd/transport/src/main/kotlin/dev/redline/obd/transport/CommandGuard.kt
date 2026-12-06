package dev.redline.obd.transport

/**
 * Commande autorisée à partir vers le dongle.
 *
 * Le constructeur est `internal` : en dehors de ce module, la seule façon d'obtenir une
 * instance est [CommandGuard.check]. Comme [ObdConnection.write] n'accepte que ce type,
 * aucun code de l'application (console debug comprise) ne peut envoyer une commande qui
 * n'a pas passé la liste blanche. Ce n'est volontairement pas une `data class` (pas de
 * `copy()` qui contournerait le contrôle).
 */
class GuardedCommand internal constructor(
    /** Commande normalisée (majuscules, sans espaces), sans le `\r` final. */
    val text: String,
) {
    /** Octets envoyés sur le lien : ASCII + retour chariot. */
    fun toBytes(): ByteArray = (text + "\r").toByteArray(Charsets.US_ASCII)

    val isAt: Boolean get() = text.startsWith("AT")

    override fun toString() = text
    override fun equals(other: Any?) = other is GuardedCommand && other.text == text
    override fun hashCode() = text.hashCode()
}

sealed interface GuardResult {
    data class Allowed(val command: GuardedCommand) : GuardResult
    data class Rejected(val input: String, val reason: String) : GuardResult
}

class ForbiddenCommandException(val input: String, val reason: String) :
    SecurityException("Commande refusée '$input' : $reason")

/**
 * Liste blanche des commandes envoyables au dongle ELM327. **Lecture seule.**
 *
 * Tout ce qui n'est pas explicitement autorisé ici est refusé.
 *
 * Requêtes véhicule (hexadécimal) :
 * - `01 pid [pid…]` (1 à 6 PID) : données courantes ;
 * - `09 pid` : informations véhicule (VIN…) ;
 * - `22 did [did…]` (1 à 3 DID de 16 bits) : UDS ReadDataByIdentifier ;
 * - `10 01` exactement : retour en session par défaut (n'ouvre aucun droit).
 * Un chiffre final optionnel (1–F) est accepté : c'est le « nombre de réponses attendues »
 * de l'ELM327, qui n'est pas transmis au véhicule.
 *
 * Sont notamment refusés : 02, 03, 04 (effacement défauts), 07, 08, 0A, 10 xx ≠ 01, 11 (reset),
 * 14 (effacement), 19, 27 (accès sécurité), 28, 2E (écriture), 2F, 31 (routines), 34–37
 * (téléchargement), 3B, 3D, 3E, 85…
 *
 * Commandes AT : liste fermée de réglages de l'interface ELM. Refusées entre autres :
 * `ATCAF0` (permettrait de forger l'octet PCI et de déguiser une requête 11 en 01),
 * `ATFCSD` hors trame de contrôle de flux `30 xx xx`, `ATWM`/`ATSW` (messages de réveil
 * périodiques émis sur le bus), `ATPP` (paramètres persistants), `ATBRD`/`ATBRT`,
 * `ATMA`/`ATMR`/`ATMT` (moniteur), `ATBI`, `ATCF`/`ATCM`/`ATV1`, commandes `ST…`.
 *
 * Une ligne vide est refusée : pour un ELM327, un simple retour chariot **répète la
 * dernière commande**.
 */
object CommandGuard {

    private const val MAX_MODE01_PIDS = 6
    private const val MAX_DIDS = 3

    private val HEADER = Regex("[0-9A-F]{3}|[0-9A-F]{6}|[0-9A-F]{8}")
    private val HEX1 = Regex("[0-9A-F]")
    private val HEX2 = Regex("[0-9A-F]{2}")

    /** Commandes AT sans argument autorisées. */
    private val AT_EXACT = setOf(
        "Z", "D", "I", "@1", "RV", "DP", "DPN", "PC", "M0", "AL", "NL",
        "E0", "E1", "L0", "L1", "S0", "S1", "H0", "H1",
        "AT0", "AT1", "AT2", "CAF1", "AR", "CRA", "R1",
    )

    /** Commandes AT avec argument : préfixe → validateur de l'argument. */
    private val AT_WITH_ARG: List<Pair<String, (String) -> Boolean>> = listOf(
        // Ordre important : préfixes les plus longs d'abord.
        "FCSM" to { a -> a in setOf("0", "1") },
        "FCSH" to { a -> HEADER.matches(a) },
        // Uniquement une trame de contrôle de flux ISO-TP : 30 (Clear To Send) + BS + STmin.
        "FCSD" to { a -> a.length == 6 && a.startsWith("30") && a.all(::isHex) },
        "CRA" to { a -> HEADER.matches(a) },
        "SPA" to { a -> HEX1.matches(a) && a != "0" },
        "SP" to { a -> HEX1.matches(a) },
        "SH" to { a -> HEADER.matches(a) },
        "TPA" to { a -> HEX1.matches(a) && a != "0" },
        "TP" to { a -> HEX1.matches(a) && a != "0" },
        "ST" to { a -> HEX2.matches(a) && a != "00" },
    )

    fun check(input: String): GuardResult {
        if (input.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            return GuardResult.Rejected(input, "caractère de contrôle interdit (commandes chaînées)")
        }
        val text = input.filterNot { it == ' ' || it == '\t' }.uppercase()
        if (text.isEmpty()) return GuardResult.Rejected(input, "commande vide (l'ELM327 répèterait la dernière commande)")
        if (!text.all { it in '0'..'9' || it in 'A'..'Z' || it == '@' }) {
            return GuardResult.Rejected(input, "caractère non autorisé")
        }
        val reason = if (text.startsWith("AT")) checkAt(text.substring(2)) else checkObd(text)
        return if (reason == null) GuardResult.Allowed(GuardedCommand(text)) else GuardResult.Rejected(input, reason)
    }

    /** Variante qui lève [ForbiddenCommandException]. */
    fun require(input: String): GuardedCommand = when (val r = check(input)) {
        is GuardResult.Allowed -> r.command
        is GuardResult.Rejected -> throw ForbiddenCommandException(r.input, r.reason)
    }

    private fun checkAt(cmd: String): String? {
        if (cmd in AT_EXACT) return null
        for ((prefix, valid) in AT_WITH_ARG) {
            if (cmd.startsWith(prefix) && cmd.length > prefix.length) {
                return if (valid(cmd.substring(prefix.length))) null else "argument invalide pour AT$prefix"
            }
        }
        return "commande AT non autorisée (AT$cmd)"
    }

    private fun checkObd(cmd: String): String? {
        if (!cmd.all(::isHex)) return "requête non hexadécimale"
        // Chiffre final optionnel = nombre de réponses attendues (propre à l'ELM, non transmis).
        val hex = if (cmd.length % 2 == 1) {
            if (cmd.last() == '0') return "nombre de réponses 0 invalide"
            cmd.dropLast(1)
        } else cmd
        if (hex.length < 4) return "requête trop courte"
        val bytes = hex.chunked(2).map { it.toInt(16) }
        val service = bytes[0]
        val args = bytes.size - 1
        return when (service) {
            0x01 -> if (args in 1..MAX_MODE01_PIDS) null else "service 01 : 1 à $MAX_MODE01_PIDS PID"
            0x09 -> if (args == 1) null else "service 09 : un seul PID"
            0x22 -> if (args % 2 == 0 && args / 2 in 1..MAX_DIDS) null else "service 22 : 1 à $MAX_DIDS DID de 2 octets"
            0x10 -> if (args == 1 && bytes[1] == 0x01) null else "service 10 : seule la session par défaut (10 01) est autorisée"
            else -> "service %02X interdit (lecture seule)".format(service)
        }
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'A'..'F'
}
