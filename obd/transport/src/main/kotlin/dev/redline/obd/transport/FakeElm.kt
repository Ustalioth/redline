package dev.redline.obd.transport

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/**
 * Émulateur ELM327 en mémoire : sert aux tests et au mode simulation.
 *
 * Il gère l'écho, les espaces, les en-têtes et le formatage ISO-TP comme un vrai ELM327
 * v1.5 en CAN 11 bits. Les requêtes véhicule sont confiées à [vehicle].
 */
class FakeElm(
    private val vehicle: Vehicle,
    override val name: String = "Simulateur ELM327",
    /** Taille des morceaux renvoyés (pour tester la reconstitution des trames). */
    private val chunkSize: Int = Int.MAX_VALUE,
    var voltage: Double = 12.6,
    /** Temps de traitement simulé de chaque commande (un vrai ELM327 en CAN : 30–60 ms). */
    private val latencyMs: Long = 0,
) : ObdTransport {

    /** Comportement du véhicule simulé. */
    fun interface Vehicle {
        /**
         * @param request requête hex normalisée (ex. "010C", "22ABCD"), sans chiffre de nombre de réponses.
         * @param header en-tête d'émission courant (`ATSH`), par défaut "7DF".
         * @return réponses des calculateurs, ou une erreur ELM.
         */
        fun answer(request: String, header: String): Reply

        /** Tension mesurée par `ATRV` ; `null` = valeur fixe [FakeElm.voltage]. */
        fun voltage(): Double? = null
    }

    sealed interface Reply {
        /** Réponses ; chaque élément = (en-tête calculateur, charge utile hex sans PCI). */
        data class Ecus(val responses: List<Pair<String, String>>) : Reply
        /** Texte brut (ex. "NO DATA", "CAN ERROR"). */
        data class Raw(val text: String) : Reply
        /** Aucune réponse (pas même de prompt) : provoque un timeout. */
        data object Silent : Reply

        companion object {
            fun ecu(payloadHex: String, header: String = "7E8") = Ecus(listOf(header to payloadHex))
            val NO_DATA = Raw("NO DATA")
        }
    }

    /** Commandes reçues, pour les assertions des tests. */
    val received = mutableListOf<String>()

    /** Fait échouer le prochain [connect] (dongle éteint). */
    var failNextConnect = false

    var current: Connection? = null
        private set

    var echo = true; private set
    var linefeeds = true; private set
    var spaces = true; private set
    var headers = false; private set
    var protocol = "0"; private set
    private var txHeader = "7DF"
    private var protocolLocked = false

    override suspend fun connect(): ObdConnection {
        if (failNextConnect) {
            failNextConnect = false
            throw TransportException("Dongle injoignable (simulé)")
        }
        current?.close()
        return Connection().also { current = it }
    }

    /** Coupe la connexion de l'extérieur (dongle débranché). */
    fun dropConnection() {
        current?.drop()
    }

    inner class Connection : ObdConnection {
        private val channel = Channel<ByteArray>(Channel.UNLIMITED)
        override val incoming: ReceiveChannel<ByteArray> get() = channel
        override val isOpen: Boolean get() = !channel.isClosedForSend

        override suspend fun write(command: GuardedCommand) {
            if (!isOpen) throw TransportException("Connexion fermée")
            received += command.text
            if (latencyMs > 0) kotlinx.coroutines.delay(latencyMs)
            if (!isOpen) return
            val out = process(command.text) ?: return
            val bytes = out.toByteArray(Charsets.US_ASCII)
            bytes.asList().chunked(chunkSize).forEach { channel.trySend(it.toByteArray()) }
        }

        override suspend fun close() {
            channel.close()
        }

        internal fun drop() {
            channel.close(TransportException("Connexion perdue (simulée)"))
        }
    }

    private fun process(cmd: String): String? {
        val eol = if (linefeeds) "\r\n" else "\r"
        val prefix = if (echo) cmd + eol else ""
        val body: String = if (cmd.startsWith("AT")) at(cmd.substring(2)) else obd(cmd) ?: return null
        val lines = body.split("\n").joinToString(eol)
        return prefix + lines + eol + eol + ">"
    }

    private fun at(c: String): String {
        when {
            c == "Z" -> { echo = true; linefeeds = true; spaces = true; headers = false; protocol = "0"; protocolLocked = false; txHeader = "7DF"; return "\nELM327 v1.5" }
            c == "D" -> { echo = true; spaces = true; headers = false; return "OK" }
            c == "I" -> return "ELM327 v1.5"
            c == "RV" -> return "%.1fV".format(java.util.Locale.ROOT, vehicle.voltage() ?: voltage)
            c == "DPN" -> return if (protocolLocked) protocol else "A$protocol"
            c == "DP" -> return "ISO 15765-4 (CAN 11/500)"
            c.length == 2 && c[0] in "ELSH" && c[1] in "01" -> {
                val on = c[1] == '1'
                when (c[0]) { 'E' -> echo = on; 'L' -> linefeeds = on; 'S' -> spaces = on; 'H' -> headers = on }
                return "OK"
            }
            c.startsWith("SH") -> { txHeader = c.substring(2); return "OK" }
            c.startsWith("SP") -> {
                val p = c.removePrefix("SP").removePrefix("A")
                protocol = if (p == "0") "6" else p
                protocolLocked = !c.startsWith("SPA") && p != "0"
                return "OK"
            }
        }
        return "OK"
    }

    private fun obd(cmd: String): String? {
        val request = if (cmd.length % 2 == 1) cmd.dropLast(1) else cmd
        return when (val r = vehicle.answer(request, txHeader)) {
            Reply.Silent -> null
            is Reply.Raw -> r.text
            is Reply.Ecus -> r.responses.joinToString("\n") { (h, p) -> format(h, p) }
        }
    }

    private fun sp(bytes: List<String>) = bytes.joinToString(if (spaces) " " else "")

    /** Formate une réponse d'un calculateur comme le ferait l'ELM327 (CAN, CAF1). */
    private fun format(header: String, payloadHex: String): String {
        val data = payloadHex.filterNot { it == ' ' }.uppercase().chunked(2)
        if (data.size <= 7) {
            return if (headers) sp(listOf(header, "%02X".format(data.size)) + data) else sp(data)
        }
        // Multi-trame ISO-TP : First Frame (1L LL + 6 octets) puis Consecutive Frames (2N + 7 octets).
        val ff = listOf("%02X".format(0x10 or (data.size shr 8)), "%02X".format(data.size and 0xFF)) + data.take(6)
        val cfs = data.drop(6).chunked(7).mapIndexed { i, c -> listOf("%02X".format(0x20 or ((i + 1) and 0x0F))) + c }
        if (headers) return (listOf(ff) + cfs).joinToString("\n") { sp(listOf(header) + it) }
        // Sans en-têtes, l'ELM affiche la longueur puis des lignes numérotées "n:".
        val sep = if (spaces) " " else ""
        val lines = mutableListOf("%03X".format(data.size), "0:" + sep + sp(data.take(6)))
        data.drop(6).chunked(7).forEachIndexed { i, c -> lines += "%X:".format((i + 1) and 0xF) + sep + sp(c) }
        return lines.joinToString("\n")
    }
}
