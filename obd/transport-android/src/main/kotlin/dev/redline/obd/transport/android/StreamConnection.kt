package dev.redline.obd.transport.android

import dev.redline.obd.transport.GuardedCommand
import dev.redline.obd.transport.ObdConnection
import dev.redline.obd.transport.TransportException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Connexion sur une paire de flux (socket RFCOMM). Un thread de lecture pousse les octets
 * reçus dans [incoming] ; toute erreur d'E/S ferme le canal avec une [TransportException].
 */
class StreamConnection(
    private val input: InputStream,
    private val output: OutputStream,
    private val resource: Closeable,
    private val description: String,
) : ObdConnection {

    private val channel = Channel<ByteArray>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var open = true

    override val incoming: ReceiveChannel<ByteArray> get() = channel
    override val isOpen: Boolean get() = open

    init {
        scope.launch {
            val buffer = ByteArray(512)
            try {
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) throw IOException("flux fermé par le dongle")
                    if (n > 0) channel.trySend(buffer.copyOf(n))
                }
            } catch (e: IOException) {
                lost("$description : connexion perdue (${e.message})", e)
            }
        }
    }

    override suspend fun write(command: GuardedCommand) {
        if (!open) throw TransportException("$description : connexion fermée")
        try {
            withContext(Dispatchers.IO) {
                output.write(command.toBytes())
                output.flush()
            }
        } catch (e: IOException) {
            lost("$description : écriture impossible (${e.message})", e)
            throw TransportException("$description : écriture impossible", e)
        }
    }

    private fun lost(reason: String, cause: Throwable?) {
        if (!open) return
        open = false
        channel.close(TransportException(reason, cause))
        runCatching { resource.close() }
        scope.cancel()
    }

    override suspend fun close() {
        if (!open) return
        open = false
        runCatching { resource.close() }
        channel.close()
        scope.cancel()
    }
}
