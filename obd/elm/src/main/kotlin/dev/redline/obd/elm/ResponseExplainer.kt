package dev.redline.obd.elm

import dev.redline.obd.decode.Hex
import dev.redline.obd.decode.StandardPids
import dev.redline.obd.decode.UdsDecoder
import dev.redline.obd.decode.UdsResult

/**
 * Explication lisible d'une réponse (console debug) et extraction des octets de données
 * pour tester une formule : `A` = premier octet après le service et le PID/DID.
 */
object ResponseExplainer {

    data class Explanation(
        val lines: List<String>,
        /** Octets de données (A, B, C…) du premier message exploitable, ou `null`. */
        val data: ByteArray?,
    )

    fun explain(command: String, response: ElmResponse): Explanation = when (response) {
        ElmResponse.Timeout -> Explanation(listOf("pas de réponse (timeout)"), null)
        is ElmResponse.Text -> Explanation(response.lines, null)
        is ElmResponse.Error -> Explanation(listOf("erreur ELM : ${response.error.name}" + hint(response.error)), null)
        is ElmResponse.Data -> explainData(command, response)
    }

    private fun hint(e: ElmError) = when (e) {
        ElmError.NO_DATA -> " (aucun calculateur n'a répondu : requête non supportée, mauvais en-tête ou contact coupé)"
        ElmError.CAN_ERROR -> " (bus CAN muet : contact coupé ou mauvais protocole)"
        ElmError.UNABLE_TO_CONNECT -> " (aucun protocole trouvé : contact coupé ?)"
        ElmError.UNKNOWN_COMMAND -> " (commande inconnue de l'ELM)"
        else -> ""
    }

    private fun explainData(command: String, r: ElmResponse.Data): Explanation {
        val lines = mutableListOf<String>()
        var data: ByteArray? = null
        val did = if (command.startsWith("22") && command.length >= 6) command.substring(2, 6).toInt(16) else null
        for (m in r.messages) {
            val from = m.header?.let { "[$it] " } ?: ""
            val p = m.payload
            lines += from + Hex.encode(p, " ")
            when {
                p.isEmpty() -> Unit
                (p[0].toInt() and 0xFF) == 0x41 -> {
                    val split = runCatching { StandardPids.splitMode01(p) }.getOrNull()
                    split?.forEach { (pid, bytes) ->
                        lines += "   PID %02X : %s".format(pid, named(bytes))
                        if (data == null) data = bytes
                    }
                }
                (p[0].toInt() and 0xFF) == 0x62 && did != null -> when (val u = UdsDecoder.readDataByIdentifier(p, did)) {
                    is UdsResult.Positive -> {
                        lines += "   DID %04X : %d octet(s) %s".format(u.did, u.data.size, named(u.data))
                        if (data == null) data = u.data
                    }
                    is UdsResult.Invalid -> lines += "   ${u.reason}"
                    is UdsResult.Negative -> Unit
                }
                (p[0].toInt() and 0xFF) == 0x7F && p.size >= 3 -> {
                    val neg = UdsResult.Negative(p[1].toInt() and 0xFF, p[2].toInt() and 0xFF)
                    lines += "   réponse négative au service %02X : NRC %02X %s".format(neg.service, neg.nrc, neg.description)
                }
                (p[0].toInt() and 0xFF) == 0x49 && p.size > 3 -> {
                    val text = String(p.copyOfRange(3, p.size), Charsets.US_ASCII).filter { it.code in 32..126 }
                    lines += "   texte : $text"
                    if (data == null) data = p.copyOfRange(2, p.size)
                }
            }
        }
        return Explanation(lines, data)
    }

    /** « A=0x7D (125) B=0x10 (16) … » */
    fun named(bytes: ByteArray): String = bytes.take(26).mapIndexed { i, b ->
        val v = b.toInt() and 0xFF
        "%c=%02X(%d)".format('A' + i, v, v)
    }.joinToString(" ") + if (bytes.size > 26) " …" else ""
}
