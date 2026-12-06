package dev.redline.obd.elm

import dev.redline.obd.decode.ElmSettings
import dev.redline.obd.decode.ElmVoltage

data class ElmInfo(
    val version: String,
    /** Protocole retenu (`ATDPN`, ex. "6" ou "A6"). */
    val protocol: String,
    val voltage: Double?,
)

sealed interface InitResult {
    data class Ready(val info: ElmInfo) : InitResult
    /** Dongle OK mais le véhicule ne répond pas : contact probablement coupé. */
    data class NoVehicle(val version: String, val voltage: Double?, val reason: String) : InitResult
    /** Le dongle lui-même ne répond pas correctement. */
    data class Failed(val reason: String) : InitResult
}

/**
 * Séquence d'initialisation : `ATZ`, `ATE0`, `ATL0`, `ATS0`, `ATH0`, `ATAT1`, `ATSPx`,
 * puis `0100` pour vérifier que le véhicule répond (repli sur le protocole secondaire).
 */
class ElmInitializer(private val settings: ElmSettings = ElmSettings()) {

    suspend fun initialize(session: ElmSession): InitResult {
        val version = reset(session) ?: return InitResult.Failed("le dongle ne répond pas à ATZ")

        for (cmd in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1")) {
            val r = session.execute(cmd)
            if (r !is ElmResponse.Text || !r.isOk) return InitResult.Failed("$cmd a échoué : $r")
        }
        val voltage = (session.execute("ATRV") as? ElmResponse.Text)?.lines?.firstOrNull()?.let(ElmVoltage::parse)

        var lastError = "aucune réponse"
        for (protocol in listOf(settings.protocol, settings.fallbackProtocol).distinct()) {
            val sp = session.execute("ATSP$protocol")
            if (sp !is ElmResponse.Text || !sp.isOk) { lastError = "ATSP$protocol refusé"; continue }
            // La première requête peut déclencher une recherche de protocole (SEARCHING...) : délai long.
            when (val r = session.execute("0100", SEARCH_TIMEOUT_MS)) {
                is ElmResponse.Data -> {
                    val dpn = (session.execute("ATDPN") as? ElmResponse.Text)?.lines?.firstOrNull().orEmpty()
                    session.canIdBits = canIdBits(dpn)
                    return InitResult.Ready(ElmInfo(version, dpn, voltage))
                }
                is ElmResponse.Error -> lastError = "0100 : ${r.error.token.ifEmpty { r.error.name }}"
                ElmResponse.Timeout -> lastError = "0100 : pas de réponse"
                is ElmResponse.Text -> lastError = "0100 : réponse inattendue"
            }
        }
        return InitResult.NoVehicle(version, voltage, lastError)
    }

    private suspend fun reset(session: ElmSession): String? {
        repeat(2) {
            val r = session.execute("ATZ", RESET_TIMEOUT_MS)
            if (r is ElmResponse.Text) {
                r.lines.firstOrNull { it.contains("ELM") }?.let { return it }
                if (r.lines.isNotEmpty()) return r.lines.last()
            }
        }
        return null
    }

    companion object {
        const val RESET_TIMEOUT_MS = 3_000L
        const val SEARCH_TIMEOUT_MS = 10_000L

        /** Protocoles ELM 7 et 9 (et B/C configurables) = CAN 29 bits ; 6 et 8 = 11 bits. */
        fun canIdBits(dpn: String): Int = when (dpn.removePrefix("A")) {
            "7", "9" -> 29
            else -> 11
        }
    }
}
