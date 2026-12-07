package dev.redline.render

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import dev.redline.telemetry.DashboardAnimator
import dev.redline.telemetry.DashboardFrame
import dev.redline.telemetry.LinkStatus
import dev.redline.telemetry.Sample
import dev.redline.telemetry.VehicleData
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertTrue

/**
 * Génère des captures du tableau de bord dans `render/build/screenshots/` (rendu natif
 * Robolectric, identique à Skia sur l'appareil). Sert de contrôle visuel sans téléphone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ScreenshotTest {

    private val outDir = File(System.getProperty("screenshots.dir") ?: "build/screenshots").apply { mkdirs() }
    private val fonts by lazy { DashFonts.load(ApplicationProvider.getApplicationContext()) }

    private val polling = LinkStatus.Polling("ELM327 v1.5", "6", fastRateHz = 14.0)

    private fun data(t: Long, torque: Double, rpm: Double, coolant: Double, oil: Double, battery: Double) = VehicleData()
        .with("torque", Sample(torque, t)).with("rpm", Sample(rpm, t))
        .with("coolant", Sample(coolant, t)).with("oil_temp", Sample(oil, t)).with("battery", Sample(battery, t))

    /** Pleine charge : pic à ~205 ch / 395 Nm il y a peu, maintenant ~180 ch. */
    private fun fullLoadFrame(): DashboardFrame {
        val a = DashboardAnimator()
        var t = 0L
        var f = a.frame(0)
        while (t < 1_200) { a.onData(data(t / 80 * 80, 395.0, 3700.0, 91.0, 104.0, 14.2), polling); f = a.frame(t); t += 16 }
        while (t < 2_000) { a.onData(data(t / 80 * 80, 330.0, 3900.0, 92.0, 106.0, 14.2), polling); f = a.frame(t); t += 16 }
        return f
    }

    /** Moteur froid, faible charge. */
    private fun coldFrame(): DashboardFrame {
        val a = DashboardAnimator()
        var f = a.frame(0)
        for (t in 0L..1_500L step 16) { a.onData(data(t / 100 * 100, 95.0, 1600.0, 38.0, 27.0, 14.6), polling); f = a.frame(t) }
        return f
    }

    private fun asleepFrame(): DashboardFrame {
        val a = DashboardAnimator()
        a.onData(VehicleData(), LinkStatus.VehicleAsleep(12.3))
        return a.frame(0)
    }

    private fun shoot(name: String, w: Int, h: Int, frame: DashboardFrame, theme: DashTheme = DashTheme.NIGHT, stable: Box = Box(0f, 0f, w.toFloat(), h.toFloat()), source: String = "SIM") {
        for (style in DashStyle.entries) shoot("${style.name.lowercase()}_$name", style, w, h, frame, theme, stable, source)
    }

    private fun shoot(name: String, style: DashStyle, w: Int, h: Int, frame: DashboardFrame, theme: DashTheme, stable: Box, source: String) {
        val renderer = DashboardRenderer(fonts).apply { this.style = style; this.theme = theme; sourceLabel = source }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        renderer.draw(Canvas(bmp), w, h, stable, frame)
        val file = File(outDir, "$name.png")
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(file.length() > 5_000, "capture vide : $file")
    }

    @Test fun `voiture 800x480`() = shoot("car_800x480_night", 800, 480, fullLoadFrame())

    @Test fun `voiture large 1920x720 avec zone stable`() =
        // Simule une barre d'actions de la NavigationTemplate à droite.
        shoot("car_1920x720_night", 1920, 720, fullLoadFrame(), stable = Box(0f, 0f, 1800f, 720f))

    @Test fun `voiture DHU default_wide 1280x500`() = shoot("car_1280x500_wide", 1280, 500, fullLoadFrame())

    @Test fun `voiture jour`() = shoot("car_800x480_day", 800, 480, fullLoadFrame(), DashTheme.DAY)

    @Test fun `voiture moteur froid`() = shoot("car_1280x720_cold", 1280, 720, coldFrame(), source = "OBD")

    @Test fun `voiture vehicule en veille`() = shoot("car_800x480_asleep", 800, 480, asleepFrame(), source = "OBD")

    @Test fun `telephone portrait`() = shoot("phone_1080x2400_portrait", 1080, 2400, fullLoadFrame(), stable = Box(0f, 120f, 1080f, 2300f))

    @Test fun `telephone paysage`() = shoot("phone_2400x1080_landscape", 2400, 1080, fullLoadFrame(), stable = Box(120f, 0f, 2280f, 1080f))
}
