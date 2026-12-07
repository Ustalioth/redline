package dev.redline.obd.transport.android

import android.annotation.SuppressLint
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import dev.redline.obd.transport.TransportException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

data class ScannedDevice(val address: String, val name: String?, val rssi: Int)

/** Recherche des appareils BLE à proximité (les dongles BLE ne sont généralement pas appairés). */
object BleScanner {

    @SuppressLint("MissingPermission") // vérifiée ci-dessous
    fun scan(context: Context): Flow<ScannedDevice> = callbackFlow {
        val adapter = BluetoothAccess.adapter(context) ?: throw TransportException("pas de Bluetooth")
        if (!BluetoothAccess.hasPermissions(context, scan = true)) throw TransportException("permission de recherche Bluetooth non accordée")
        if (!adapter.isEnabled) throw TransportException("Bluetooth désactivé")
        val scanner = adapter.bluetoothLeScanner ?: throw TransportException("recherche BLE indisponible")
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                trySend(ScannedDevice(result.device.address, result.scanRecord?.deviceName ?: result.device.name, result.rssi))
            }

            override fun onScanFailed(errorCode: Int) {
                close(TransportException("recherche BLE en échec (code $errorCode)"))
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, callback)
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }
}
