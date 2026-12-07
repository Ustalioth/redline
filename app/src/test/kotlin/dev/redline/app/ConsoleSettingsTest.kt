package dev.redline.app

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.redline.telemetry.LinkStatus
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConsoleSettingsTest {

    private val app = ApplicationProvider.getApplicationContext<RedlineApp>()

    /** Fait tourner le thread principal jusqu'à ce que [ok] soit vrai (le moteur tourne en temps réel). */
    private fun waitFor(timeoutMs: Long = 10_000, ok: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ok()) return true
            Thread.sleep(30)
        }
        return false
    }

    @Test fun `console - refus, requete, DID et formule`() {
        val c = Robolectric.buildActivity(ConsoleActivity::class.java).setup()
        val a = c.get()
        assertTrue(waitFor { app.hub.engine?.status?.value is LinkStatus.Polling })

        a.send(listOf("04"))
        assertTrue(waitFor { "REFUSÉ « 04 »" in a.transcript.text }, a.transcript.text.toString())

        a.send(listOf("ATRV"))
        assertTrue(waitFor { Regex("< 1\\d\\.\\dV").containsMatchIn(a.transcript.text) }, a.transcript.text.toString())

        a.send(listOf("ATSH7E0", "ATCRA7E8", "22ABCD"))
        assertTrue(waitFor { "NRC 31 requestOutOfRange" in a.transcript.text }, a.transcript.text.toString())

        a.send(listOf("0105"))
        assertTrue(waitFor { "PID 05" in a.transcript.text })
        a.evaluate("A-40")
        assertTrue(a.formulaResult.text.startsWith("= "), a.formulaResult.text.toString())
        a.evaluate("A+")
        assertTrue(a.formulaResult.text.startsWith("Erreur"))
        c.pause().stop().destroy()
    }

    @Test fun `reglages - validation et persistance`() {
        val c = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val a = c.get()
        a.fields.getValue("coolantWarn").setText("50") // < seuil froid : incohérent
        a.save()
        assertTrue("eau" in a.errors.text)
        assertEquals(105.0, app.hub.settings.coolant.warningAbove)

        a.fields.getValue("coolantWarn").setText("100")
        a.fields.getValue("maxPowerHp").setText("250")
        a.save()
        assertEquals("", a.errors.text.toString())
        assertEquals(250.0, app.hub.settings.maxPowerHp)
        assertEquals(100.0, SettingsStore(app).load().coolant.warningAbove)
        c.pause().stop().destroy()
    }

    @Test fun `style Sport par defaut et choix memorise`() {
        assertEquals(dev.redline.render.DashStyle.SPORT, app.hub.dashStyle)
        app.hub.updateDashStyle(dev.redline.render.DashStyle.NEON)
        assertEquals(dev.redline.render.DashStyle.NEON, SettingsStore(app).dashStyle)
    }

    @Test fun `config personnalisee invalide ignoree puis valide appliquee`() {
        val hub = app.hub
        hub.overrideFile.parentFile?.mkdirs()
        hub.overrideFile.writeText("""{"version":1,"signals":[{"id":"x","sources":[{"type":"pid","pid":"ZZ","formula":"A"}]}]}""")
        hub.reloadConfig()
        assertNotNull(hub.configError)
        assertFalse(hub.configFromOverride)
        assertNotNull(hub.config["rpm"]) // config intégrée

        val custom = hub.builtInConfigText()
            .replace("\"did\": \"TODO\",\n          \"formula\": \"TODO\"", "\"did\": \"1234\",\n          \"formula\": \"A-40\"")
            .replace("\"enabled\": false,", "\"enabled\": true,")
        assertEquals(null, hub.checkConfig(custom))
        hub.overrideFile.writeText(custom)
        hub.reloadConfig()
        assertTrue(hub.configFromOverride)
        assertTrue(hub.config["oil_temp"]!!.sources.size == 2)
        hub.overrideFile.delete()
    }
}
