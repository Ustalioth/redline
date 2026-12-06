package dev.redline.obd.transport

import kotlinx.coroutines.channels.ReceiveChannel

/**
 * Fabrique de connexions vers un dongle (Bluetooth Classic, BLE, simulateur…).
 * Chaque appel à [connect] ouvre une nouvelle connexion : c'est ce qui permet la
 * reconnexion automatique (on jette l'ancienne connexion et on en rouvre une).
 */
interface ObdTransport {
    /** Nom lisible (« iCar Pro 2S (BLE) », « Simulateur »…). */
    val name: String

    /** Ouvre la connexion. Lève [TransportException] en cas d'échec. */
    suspend fun connect(): ObdConnection
}

/** Connexion ouverte, flux d'octets bidirectionnel avec l'ELM327. */
interface ObdConnection {
    /** Envoie une commande ayant passé la liste blanche. Lève [TransportException]. */
    suspend fun write(command: GuardedCommand)

    /**
     * Octets reçus, dans l'ordre, découpés arbitrairement. Le canal est fermé (avec
     * [TransportException] comme cause) lorsque la connexion est perdue.
     */
    val incoming: ReceiveChannel<ByteArray>

    val isOpen: Boolean

    /** Ferme la connexion ; sans effet si déjà fermée. */
    suspend fun close()
}

open class TransportException(message: String, cause: Throwable? = null) : Exception(message, cause)
