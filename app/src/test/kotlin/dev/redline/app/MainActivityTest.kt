package dev.redline.app

import dev.redline.telemetry.LinkStatus
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MainActivityTest {
    @Test fun `l ecran demarre et lance la simulation`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val engine = assertNotNull(activity.hub.engine)
        // Le moteur tourne sur Dispatchers.Default (temps réel) : on attend la première connexion.
        val deadline = System.currentTimeMillis() + 10_000
        while (engine.status.value !is LinkStatus.Polling && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue(engine.status.value is LinkStatus.Polling, "statut : ${engine.status.value}")
        assertTrue(activity.hub.config["torque"] != null)
        controller.pause().stop().destroy()
    }
}
