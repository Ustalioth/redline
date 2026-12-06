package dev.redline.obd.elm

import dev.redline.obd.decode.Hex
import dev.redline.obd.decode.StandardPids

data class DiscoveryResult(
    /** PID mode 01 supportés par au moins un calculateur. */
    val supported: Set<Int>,
    /** Journal lisible, une ligne par requête. */
    val log: List<String>,
) {
    fun supports(pid: Int) = pid in supported
}

/** Interroge `0100`, `0120`, `0140`… tant que le PID de support suivant est annoncé. */
object PidDiscovery {

    suspend fun discover(session: ElmSession): DiscoveryResult {
        val supported = sortedSetOf<Int>()
        val log = mutableListOf<String>()
        for (base in StandardPids.SUPPORT_PIDS) {
            if (base != 0 && base !in supported) break
            val request = "01%02X".format(base)
            when (val r = session.execute(request)) {
                is ElmResponse.Data -> {
                    val found = sortedSetOf<Int>()
                    for (m in r.messages) {
                        val split = runCatching { StandardPids.splitMode01(m.payload) }.getOrNull() ?: continue
                        split[base]?.let { found += StandardPids.decodeSupportBitmap(base, it) }
                    }
                    supported += found
                    val raw = r.messages.joinToString(" | ") { m -> (m.header?.let { "$it " } ?: "") + Hex.encode(m.payload) }
                    log += "$request → $raw : " + found.joinToString(",") { "%02X".format(it) }.ifEmpty { "aucun" }
                }
                is ElmResponse.Error -> { log += "$request → ${r.error.name}"; break }
                ElmResponse.Timeout -> { log += "$request → timeout"; break }
                is ElmResponse.Text -> { log += "$request → réponse inattendue ${r.text}"; break }
            }
        }
        return DiscoveryResult(supported, log)
    }
}
