package dev.redline.obd.transport.android

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.redline.obd.transport.TransportException

/** Accès à l'adaptateur Bluetooth avec des erreurs explicites (affichées sur le tableau de bord). */
object BluetoothAccess {

    /** Permissions d'exécution nécessaires pour se connecter (et scanner en BLE). */
    fun runtimePermissions(scan: Boolean): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (scan) arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            else arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
        // Android 10–11 : le scan BLE exige la localisation.
        scan -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        else -> emptyArray()
    }

    fun hasPermissions(context: Context, scan: Boolean = false) = runtimePermissions(scan).all {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    fun adapter(context: Context): BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter

    /** Adaptateur prêt à se connecter, sinon [TransportException] avec la raison. */
    fun requireConnect(context: Context): BluetoothAdapter {
        val adapter = adapter(context) ?: throw TransportException("pas de Bluetooth sur cet appareil")
        if (!hasPermissions(context)) throw TransportException("permission Bluetooth non accordée (ouvrir l'écran Connexion)")
        if (!adapter.isEnabled) throw TransportException("Bluetooth désactivé")
        return adapter
    }
}
