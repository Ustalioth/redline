package dev.redline.obd.transport.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothSocket
import android.content.Context
import dev.redline.obd.transport.ObdConnection
import dev.redline.obd.transport.ObdTransport
import dev.redline.obd.transport.TransportException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/**
 * Bluetooth Classic, profil port série (SPP / RFCOMM). Le dongle doit être appairé dans les
 * réglages Bluetooth du téléphone (code habituel : 1234 ou 0000).
 */
class SppTransport(
    private val context: Context,
    private val address: String,
    override val name: String,
    private val connectTimeoutMs: Long = 12_000,
) : ObdTransport {

    @SuppressLint("MissingPermission") // vérifiée par BluetoothAccess.requireConnect
    override suspend fun connect(): ObdConnection = withContext(Dispatchers.IO) {
        val adapter = BluetoothAccess.requireConnect(context)
        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            throw TransportException("adresse Bluetooth invalide : $address")
        }
        runCatching { adapter.cancelDiscovery() } // la découverte ralentit fortement les connexions

        // Certains clones n'acceptent que la variante « insecure » : on essaie les deux.
        val attempts = listOf<() -> BluetoothSocket>(
            { device.createRfcommSocketToServiceRecord(SPP_UUID) },
            { device.createInsecureRfcommSocketToServiceRecord(SPP_UUID) },
        )
        var lastError: Throwable? = null
        for (create in attempts) {
            val socket = try { create() } catch (e: IOException) { lastError = e; continue }
            val error = connectWithTimeout(socket)
            if (error == null) {
                return@withContext StreamConnection(socket.inputStream, socket.outputStream, socket, name)
            }
            runCatching { socket.close() }
            lastError = error
        }
        throw TransportException("$name : connexion SPP impossible (${lastError?.message ?: "inconnue"})", lastError)
    }

    /** `BluetoothSocket.connect()` bloque et ne réagit pas à l'annulation : on ferme le socket au bout du délai. */
    @SuppressLint("MissingPermission")
    private suspend fun connectWithTimeout(socket: BluetoothSocket): Throwable? = coroutineScope {
        val attempt = async(Dispatchers.IO) { runCatching { socket.connect() }.exceptionOrNull() }
        withTimeoutOrNull(connectTimeoutMs) { attempt.await() }
            ?: if (attempt.isCompleted) null else {
                runCatching { socket.close() }
                attempt.await() ?: IOException("délai de connexion dépassé")
            }
    }

    companion object {
        /** UUID standard du profil port série. */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
