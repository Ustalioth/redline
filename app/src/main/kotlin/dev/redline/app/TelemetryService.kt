package dev.redline.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.redline.telemetry.LinkStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Service au premier plan (type « appareil connecté ») qui garde la connexion au dongle
 * quand l'écran du téléphone est éteint ou l'app en arrière-plan. Il s'arrête de lui-même
 * une minute après la fermeture du dernier écran (téléphone ou Android Auto).
 */
class TelemetryService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var acquired = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification("Connexion…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: Exception) {
            // Android 14+ : refusé sans permission Bluetooth accordée. L'app fonctionne sans service.
            Log.w(TAG, "service au premier plan impossible", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!acquired) {
            acquired = true
            hub.acquire(ui = false)
            scope.launch { hub.status.collect { updateNotification(it) } }
            scope.launch {
                hub.uiClients.collectLatest { n ->
                    if (n == 0) {
                        delay(IDLE_STOP_MS)
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (acquired) hub.release(ui = false)
        scope.cancel()
        super.onDestroy()
    }

    private fun updateNotification(status: LinkStatus) {
        val text = when (status) {
            is LinkStatus.Polling -> "Connecté · ${status.fastRateHz.roundToInt()} Hz"
            is LinkStatus.VehicleAsleep -> "Véhicule en veille" + (status.voltage?.let { " · %.1f V".format(it) } ?: "")
            is LinkStatus.Reconnecting -> "Reconnexion : ${status.reason}"
            is LinkStatus.Connecting -> "Connexion à ${status.transport}…"
            LinkStatus.Initializing, LinkStatus.Discovering -> "Initialisation…"
            LinkStatus.Idle -> "Arrêté"
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Connexion OBD", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, TelemetryService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Redline · ${hub.dongle?.name ?: "OBD"}")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Arrêter", stop)
            .build()
    }

    companion object {
        private const val TAG = "TelemetryService"
        private const val CHANNEL = "obd"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "dev.redline.app.STOP"
        const val IDLE_STOP_MS = 60_000L

        /** Démarre le service si le mode dongle est actif. Sans effet (et sans plantage) sinon. */
        fun startIfNeeded(context: Context) {
            if (context.hub.mode != TelemetryHub.Mode.OBD) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, TelemetryService::class.java))
            } catch (e: Exception) {
                // Démarrage en arrière-plan interdit par le système : le moteur tourne quand même tant qu'un écran est ouvert.
                Log.w(TAG, "démarrage du service refusé", e)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TelemetryService::class.java))
        }
    }
}
