package dev.redline.render

import android.graphics.Rect
import android.view.Choreographer
import android.view.Surface
import dev.redline.telemetry.DashboardFrame

/**
 * Boucle de rendu synchronisée sur l'affichage (Choreographer, ~60 fps) vers une [Surface] :
 * `SurfaceView` côté téléphone, surface fournie par Android Auto côté voiture.
 * À utiliser depuis le thread principal.
 */
class DashboardSurfaceDriver(
    private val renderer: DashboardRenderer,
    private val frames: (nowMs: Long) -> DashboardFrame,
) : Choreographer.FrameCallback {

    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var stable: Rect? = null
    private var running = false

    fun setSurface(surface: Surface?, width: Int, height: Int) {
        this.surface = surface
        this.width = width
        this.height = height
        schedule()
    }

    /** Zone stable (Android Auto) ; `null` = toute la surface. */
    fun setStableArea(rect: Rect?) {
        stable = rect?.takeIf { !it.isEmpty }?.let(::Rect)
    }

    fun start() { running = true; schedule() }

    fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    private fun schedule() {
        if (!running || surface == null) return
        Choreographer.getInstance().removeFrameCallback(this)
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        val s = surface
        if (!running || s == null || !s.isValid || width <= 0 || height <= 0) return
        val area = stable?.let { Box(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) }
            ?: Box(0f, 0f, width.toFloat(), height.toFloat())
        val frame = frames(frameTimeNanos / 1_000_000)
        try {
            val canvas = s.lockHardwareCanvas()
            try {
                renderer.draw(canvas, width, height, area, frame)
            } finally {
                s.unlockCanvasAndPost(canvas)
            }
        } catch (e: IllegalStateException) {
            // Surface détruite entre-temps : la prochaine setSurface relancera la boucle.
        } catch (e: IllegalArgumentException) {
        }
        Choreographer.getInstance().postFrameCallback(this)
    }
}
