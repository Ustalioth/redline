package dev.redline.app.car

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import androidx.car.app.AppManager
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.redline.app.hub
import dev.redline.render.DashFonts
import dev.redline.render.DashTheme
import dev.redline.render.DashboardRenderer
import dev.redline.render.DashboardSurfaceDriver

/**
 * Session Android Auto : reçoit la surface de la voiture et y dessine le tableau de bord
 * avec le même moteur de rendu que le téléphone.
 */
class DashSession : Session(), DefaultLifecycleObserver {

    internal lateinit var renderer: DashboardRenderer
        private set
    internal lateinit var driver: DashboardSurfaceDriver
        private set
    private lateinit var frames: dev.redline.app.TelemetryHub.FrameSource

    internal val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(container: SurfaceContainer) {
            driver.setSurface(container.surface, container.width, container.height)
        }

        override fun onVisibleAreaChanged(visibleArea: Rect) {
            driver.setVisibleArea(visibleArea)
        }

        override fun onStableAreaChanged(stableArea: Rect) {
            driver.setStableArea(stableArea)
        }

        override fun onSurfaceDestroyed(container: SurfaceContainer) {
            driver.setSurface(null, 0, 0)
        }
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val ctx = carContext
        renderer = DashboardRenderer(DashFonts.load(ctx)).apply {
            theme = themeFor(ctx.isDarkMode)
            sourceLabel = ctx.hub.mode.label
        }
        frames = ctx.hub.newFrameSource()
        driver = DashboardSurfaceDriver(renderer) { now -> renderer.settings = ctx.hub.settings; renderer.style = ctx.hub.dashStyle; frames.frame(now) }
        ctx.hub.acquire()
        dev.redline.app.TelemetryService.startIfNeeded(ctx)
        lifecycle.addObserver(this)
        ctx.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
        return DashScreen(ctx, onResetPeaks = { frames.resetPeaks() })
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        renderer.theme = themeFor(carContext.isDarkMode)
    }

    override fun onStart(owner: LifecycleOwner) = driver.start()

    override fun onStop(owner: LifecycleOwner) = driver.stop()

    override fun onDestroy(owner: LifecycleOwner) {
        driver.setSurface(null, 0, 0)
        carContext.hub.release()
    }

    private fun themeFor(dark: Boolean) = if (dark) DashTheme.NIGHT else DashTheme.DAY
}
