package dev.redline.obd.transport.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import dev.redline.obd.transport.GuardedCommand
import dev.redline.obd.transport.ObdConnection
import dev.redline.obd.transport.ObdTransport
import dev.redline.obd.transport.TransportException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Bluetooth Low Energy (GATT). Pas besoin d'appairage : on se connecte par adresse.
 * Le service et les caractéristiques sont détectés automatiquement ([BleProfileSelector]),
 * ou imposés via [profileOverride].
 */
class BleTransport(
    private val context: Context,
    private val address: String,
    override val name: String,
    private val profileOverride: BleProfile? = null,
    private val log: (String) -> Unit = {},
) : ObdTransport {

    @SuppressLint("MissingPermission") // vérifiée par BluetoothAccess.requireConnect
    override suspend fun connect(): ObdConnection {
        val adapter = BluetoothAccess.requireConnect(context)
        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            throw TransportException("adresse Bluetooth invalide : $address")
        }
        val conn = GattConnection(name)
        val gatt = device.connectGatt(context, false, conn.callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw TransportException("$name : connexion GATT refusée")
        conn.gatt = gatt
        try {
            conn.awaitOrFail(conn.connected, CONNECT_TIMEOUT_MS, "connexion BLE")
            // Paquets plus grands = réponses multi-trames plus rapides. Échec sans gravité.
            conn.op { conn.pendingMtu = CompletableDeferred(); gatt.requestMtu(DESIRED_MTU) }
            withTimeoutOrNull(OP_TIMEOUT_MS) { conn.pendingMtu?.await() }?.let { conn.mtu = it }

            if (!gatt.discoverServices()) throw TransportException("$name : découverte des services impossible")
            conn.awaitOrFail(conn.servicesDiscovered, OP_TIMEOUT_MS * 3, "découverte des services")

            val infos = gatt.services.map { s ->
                GattServiceInfo(s.uuid, s.characteristics.map { c ->
                    val p = c.properties
                    GattCharInfo(
                        c.uuid,
                        canNotify = p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0,
                        canIndicate = p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0,
                        canWrite = p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0,
                        canWriteNoResponse = p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0,
                    )
                })
            }
            val profile = BleProfileSelector.select(infos, profileOverride)
                ?: throw TransportException("$name : aucun service série BLE reconnu (${infos.joinToString { it.uuid.toString() }})")
            log("BLE $name : service ${profile.service}, notification ${profile.notify}, écriture ${profile.write}, MTU ${conn.mtu}")

            val service = gatt.getService(profile.service)
            conn.notifyChar = service.getCharacteristic(profile.notify)
            conn.writeChar = service.getCharacteristic(profile.write)
            conn.enableNotifications()
            return conn
        } catch (e: Throwable) {
            runCatching { gatt.disconnect(); gatt.close() }
            if (e is TransportException) throw e
            if (e is SecurityException) throw TransportException("permission Bluetooth refusée", e)
            throw TransportException("$name : ${e.message}", e)
        }
    }

    @SuppressLint("MissingPermission")
    private class GattConnection(private val name: String) : ObdConnection {
        lateinit var gatt: BluetoothGatt
        lateinit var notifyChar: BluetoothGattCharacteristic
        lateinit var writeChar: BluetoothGattCharacteristic
        var mtu = 23

        val connected = CompletableDeferred<Unit>()
        val servicesDiscovered = CompletableDeferred<Unit>()
        @Volatile var pendingMtu: CompletableDeferred<Int>? = null
        @Volatile private var pendingWrite: CompletableDeferred<Int>? = null
        @Volatile private var pendingDescriptor: CompletableDeferred<Int>? = null

        private val channel = Channel<ByteArray>(Channel.UNLIMITED)
        private val gattLock = Mutex()
        @Volatile private var open = true

        override val incoming: ReceiveChannel<ByteArray> get() = channel
        override val isOpen: Boolean get() = open

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                when {
                    newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS -> connected.complete(Unit)
                    newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS ->
                        lost("$name : déconnecté (statut GATT $status)")
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) servicesDiscovered.complete(Unit)
                else servicesDiscovered.completeExceptionally(TransportException("$name : découverte des services en échec ($status)"))
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                pendingMtu?.complete(if (status == BluetoothGatt.GATT_SUCCESS) mtu else 23)
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
                pendingWrite?.complete(status)
            }

            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
                pendingDescriptor?.complete(status)
            }

            // Android 13+ : la valeur est passée en paramètre.
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
                channel.trySend(value.copyOf())
            }

            // Android 10–12.
            @Deprecated("API < 33")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                c.value?.let { channel.trySend(it.copyOf()) }
            }
        }

        /** Exécute une opération GATT en exclusion mutuelle (la pile Android n'en traite qu'une à la fois). */
        suspend fun <T> op(block: () -> T): T = gattLock.withLock { block() }

        suspend fun <T> awaitOrFail(d: CompletableDeferred<T>, timeoutMs: Long, what: String): T {
            val r = withTimeoutOrNull(timeoutMs) {
                try { d.await() } catch (e: TransportException) { throw e }
            }
            return r ?: throw TransportException("$name : $what trop longue")
        }

        suspend fun enableNotifications() = gattLock.withLock {
            if (!gatt.setCharacteristicNotification(notifyChar, true)) throw TransportException("$name : notifications refusées")
            val cccd = notifyChar.getDescriptor(CCCD) ?: return@withLock // certains dongles notifient sans CCCD
            val value = if (notifyChar.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            val done = CompletableDeferred<Int>().also { pendingDescriptor = it }
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                cccd.value = value
                @Suppress("DEPRECATION")
                gatt.writeDescriptor(cccd)
            }
            if (!started) throw TransportException("$name : activation des notifications impossible")
            val status = withTimeoutOrNull(OP_TIMEOUT_MS) { done.await() }
            if (status != BluetoothGatt.GATT_SUCCESS) throw TransportException("$name : activation des notifications en échec ($status)")
        }

        override suspend fun write(command: GuardedCommand) {
            if (!open) throw TransportException("$name : connexion fermée")
            val noResponse = writeChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE == 0
            val type = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            for (chunk in BleProfileSelector.chunks(command.toBytes(), mtu)) {
                gattLock.withLock {
                    val done = CompletableDeferred<Int>().also { pendingWrite = it }
                    val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeCharacteristic(writeChar, chunk, type) == BluetoothStatusCodes.SUCCESS
                    } else {
                        @Suppress("DEPRECATION")
                        writeChar.writeType = type
                        @Suppress("DEPRECATION")
                        writeChar.value = chunk
                        @Suppress("DEPRECATION")
                        gatt.writeCharacteristic(writeChar)
                    }
                    if (!started) throw TransportException("$name : écriture BLE refusée")
                    val status = withTimeoutOrNull(OP_TIMEOUT_MS) { done.await() }
                    if (status == null && !noResponse) throw TransportException("$name : écriture BLE sans accusé")
                    if (status != null && status != BluetoothGatt.GATT_SUCCESS) throw TransportException("$name : écriture BLE en échec ($status)")
                }
            }
        }

        fun lost(reason: String) {
            val e = TransportException(reason)
            connected.completeExceptionally(e)
            servicesDiscovered.completeExceptionally(e)
            pendingWrite?.complete(-1)
            pendingDescriptor?.complete(-1)
            pendingMtu?.complete(23)
            if (!open) return
            open = false
            channel.close(e)
            runCatching { gatt.close() }
        }

        override suspend fun close() {
            if (!open) return
            open = false
            channel.close()
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 15_000L
        const val OP_TIMEOUT_MS = 2_000L
        const val DESIRED_MTU = 185
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
