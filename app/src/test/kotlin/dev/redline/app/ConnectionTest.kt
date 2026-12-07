package dev.redline.app

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.widget.RadioGroup
import androidx.test.core.app.ApplicationProvider
import dev.redline.app.TelemetryHub.Dongle
import dev.redline.app.TelemetryHub.Link
import dev.redline.app.TelemetryHub.Mode
import dev.redline.telemetry.LinkStatus
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConnectionTest {

    private val app = ApplicationProvider.getApplicationContext<RedlineApp>()

    /** Attend (temps réel, le moteur tourne sur Dispatchers.Default) un statut satisfaisant [ok]. */
    private fun awaitStatus(timeoutMs: Long = 10_000, ok: (LinkStatus) -> Boolean): LinkStatus {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val s = app.hub.engine?.status?.value
            if (s != null && ok(s)) return s
            Thread.sleep(50)
        }
        return app.hub.engine?.status?.value ?: LinkStatus.Idle
    }

    @Test fun `simulation par defaut`() {
        assertEquals(Mode.SIMULATION, app.hub.mode)
        assertNull(app.hub.dongle)
    }

    @Test fun `mode dongle sans dongle choisi`() {
        app.hub.acquire()
        app.hub.configure(Mode.OBD, null)
        val s = awaitStatus { it is LinkStatus.Reconnecting }
        assertIs<LinkStatus.Reconnecting>(s)
        assertTrue("aucun dongle" in s.reason, s.reason)
        app.hub.release()
    }

    @Test fun `dongle choisi mais permission Bluetooth absente`() {
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        app.hub.acquire()
        app.hub.configure(Mode.OBD, Dongle("00:11:22:33:44:55", "iCar Pro", Link.CLASSIC))
        val s = awaitStatus { it is LinkStatus.Reconnecting }
        assertIs<LinkStatus.Reconnecting>(s)
        assertTrue("permission" in s.reason, s.reason)
        app.hub.release()
    }

    @Test fun `retour en simulation et choix memorise`() {
        app.hub.acquire()
        val d = Dongle("00:11:22:33:44:55", "iCar Pro", Link.BLE)
        app.hub.configure(Mode.OBD, d)
        app.hub.configure(Mode.SIMULATION)
        assertIs<LinkStatus.Polling>(awaitStatus { it is LinkStatus.Polling })
        // Relu depuis les préférences : survit au redémarrage de l'app.
        val prefs = app.getSharedPreferences("redline", Context.MODE_PRIVATE)
        assertEquals("BLE", prefs.getString("dongle_link", null))
        assertEquals(d, app.hub.dongle)
        app.hub.release()
    }

    @Test fun `ecran Connexion`() {
        app.hub.configure(Mode.OBD, Dongle("00:11:22:33:44:55", "iCar Pro", Link.CLASSIC))
        val controller = Robolectric.buildActivity(ConnectionActivity::class.java).setup()
        val activity = controller.get()
        val group: RadioGroup = activity.modeGroup
        assertEquals(activity.obdId, group.checkedRadioButtonId)
        group.check(activity.simId)
        assertEquals(Mode.SIMULATION, app.hub.mode)
        controller.pause().stop().destroy()
    }

    @Test fun `service au premier plan avec notification`() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        app.hub.configure(Mode.OBD, null)
        val controller = Robolectric.buildService(TelemetryService::class.java).create().startCommand(0, 1)
        val nm = app.getSystemService(NotificationManager::class.java)
        assertEquals(1, shadowOf(nm).allNotifications.size)
        assertEquals(1, app.hub.uiClients.value + 1) // le service n'est pas un écran
        controller.destroy()
    }
}
