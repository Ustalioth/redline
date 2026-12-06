package dev.redline.obd.elm

import dev.redline.obd.transport.CommandGuard
import dev.redline.obd.transport.GuardedCommand
import dev.redline.obd.transport.ObdConnection
import dev.redline.obd.transport.TransportException
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/** Échange journalisé (console debug, logs). */
data class ElmExchange(
    val command: String,
    val raw: String,
    val response: ElmResponse,
    val durationMs: Long,
)

class ConnectionLostException(cause: Throwable? = null) : TransportException("Connexion au dongle perdue", cause)

/**
 * Dialogue requête/réponse avec un ELM327 sur une [ObdConnection].
 *
 * - une seule commande en vol (mutex) : l'ELM327 ne sait pas en traiter deux ;
 * - accumulation des octets jusqu'au prompt `>` ;
 * - timeout applicatif par commande ; après un timeout, la commande suivante attend
 *   d'abord la fin de la réponse tardive pour ne pas la confondre avec la sienne ;
 * - suit l'état `ATH0/ATH1` pour savoir comment analyser les réponses.
 */
class ElmSession(
    private val connection: ObdConnection,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    /** Observateur de tous les échanges (console debug). */
    @Volatile var listener: ((ElmExchange) -> Unit)? = null

    /** Taille des identifiants CAN (11 ou 29 bits), déterminée à l'initialisation. */
    @Volatile var canIdBits: Int = 11

    @Volatile var headersOn: Boolean = false
        private set

    private val mutex = Mutex()
    private var needsResync = false

    /** Passe la commande texte par la liste blanche puis l'exécute. Lève [dev.redline.obd.transport.ForbiddenCommandException]. */
    suspend fun execute(command: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ElmResponse =
        execute(CommandGuard.require(command), timeoutMs)

    suspend fun execute(command: GuardedCommand, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ElmResponse = mutex.withLock {
        if (needsResync) {
            readUntilPrompt(RESYNC_TIMEOUT_MS)
            needsResync = false
        }
        drain()
        val start = timeSource.markNow()
        try {
            connection.write(command)
        } catch (e: TransportException) {
            throw ConnectionLostException(e)
        }
        val raw = readUntilPrompt(timeoutMs)
        val response = if (raw == null) {
            needsResync = true
            ElmResponse.Timeout
        } else {
            ElmResponseParser.parse(command.text, raw, if (headersOn) canIdBits else null)
        }
        trackState(command.text, response)
        listener?.invoke(ElmExchange(command.text, raw.orEmpty(), response, start.elapsedNow().inWholeMilliseconds))
        response
    }

    private fun trackState(cmd: String, response: ElmResponse) {
        if (response !is ElmResponse.Text) return
        when (cmd) {
            "ATH1" -> headersOn = true
            "ATH0", "ATZ", "ATD" -> headersOn = false
        }
    }

    /** Vide les octets résiduels (réponse tardive, parasites). */
    private fun drain() {
        while (true) {
            val r = connection.incoming.tryReceive()
            if (r.isClosed) throw ConnectionLostException(r.exceptionOrNull())
            if (r.isFailure) return
        }
    }

    /** Lit jusqu'au prompt ; `null` en cas de timeout. */
    private suspend fun readUntilPrompt(timeoutMs: Long): String? {
        val sb = StringBuilder()
        return try {
            withTimeoutOrNull(timeoutMs) {
                while (true) {
                    val chunk = connection.incoming.receive()
                    for (b in chunk) {
                        val c = (b.toInt() and 0xFF).toChar()
                        if (c == '>') return@withTimeoutOrNull sb.toString()
                        if (c != '\u0000') sb.append(c) // certains clones envoient des NUL
                    }
                }
                @Suppress("UNREACHABLE_CODE") null
            }
        } catch (e: ClosedReceiveChannelException) {
            throw ConnectionLostException(e)
        } catch (e: TransportException) {
            throw ConnectionLostException(e)
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 500L
        const val RESYNC_TIMEOUT_MS = 1_000L
    }
}
