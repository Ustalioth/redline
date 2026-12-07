package dev.redline.app

import android.content.res.Configuration
import android.graphics.Rect
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.redline.render.DashFonts
import dev.redline.render.DashTheme
import dev.redline.render.DashboardRenderer
import dev.redline.render.DashboardSurfaceDriver

/** Tableau de bord sur le téléphone : même moteur de rendu que dans Android Auto. */
class MainActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var driver: DashboardSurfaceDriver
    private lateinit var renderer: DashboardRenderer
    private lateinit var surfaceView: SurfaceView
    private var insets = Rect()
    private lateinit var frames: TelemetryHub.FrameSource

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        renderer = DashboardRenderer(DashFonts.load(this))
        frames = hub.newFrameSource()
        // Les réglages (échelles) sont relus à chaque image : un changement s'applique tout de suite.
        driver = DashboardSurfaceDriver(renderer) { now -> renderer.settings = hub.settings; renderer.style = hub.dashStyle; frames.frame(now) }
        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(this)
        surfaceView.setOnClickListener { showMenu() }
        setContentView(surfaceView)

        // Zone stable = écran moins encoche et barres système.
        ViewCompat.setOnApplyWindowInsetsListener(surfaceView) { _, wi ->
            val i = wi.getInsets(WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.systemBars())
            insets = Rect(i.left, i.top, i.right, i.bottom)
            updateStableArea()
            wi
        }
    }

    private fun showMenu() {
        val items = arrayOf("Connexion au dongle…", "Console debug…", "Réglages…", "Remettre les pics à zéro")
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> startActivity(android.content.Intent(this, ConnectionActivity::class.java))
                    1 -> startActivity(android.content.Intent(this, ConsoleActivity::class.java))
                    2 -> startActivity(android.content.Intent(this, SettingsActivity::class.java))
                    3 -> frames.resetPeaks()
                }
            }
            .show()
    }

    override fun onStart() {
        super.onStart()
        hub.acquire()
        TelemetryService.startIfNeeded(this)
    }

    override fun onStop() {
        hub.release()
        super.onStop()
    }

    private fun updateStableArea() {
        val w = surfaceView.width
        val h = surfaceView.height
        if (w > 0 && h > 0) driver.setStableArea(Rect(insets.left, insets.top, w - insets.right, h - insets.bottom))
    }

    override fun onResume() {
        super.onResume()
        applyTheme(resources.configuration)
        renderer.sourceLabel = hub.mode.label
        driver.start()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyTheme(newConfig)
    }

    private fun applyTheme(config: Configuration) {
        val night = when (hub.settingsStore.phoneTheme) {
            SettingsStore.PhoneTheme.DAY -> false
            SettingsStore.PhoneTheme.NIGHT -> true
            SettingsStore.PhoneTheme.AUTO -> (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_NO
        }
        renderer.theme = if (night) DashTheme.NIGHT else DashTheme.DAY
    }

    override fun onPause() {
        driver.stop()
        super.onPause()
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        driver.setSurface(holder.surface, width, height)
        updateStableArea()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        driver.setSurface(null, 0, 0)
    }
}
