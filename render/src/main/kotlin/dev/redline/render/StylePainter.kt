package dev.redline.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.redline.telemetry.LinkStatus
import dev.redline.telemetry.SecondaryValue
import kotlin.math.cos
import kotlin.math.sin

/** Style visuel du tableau de bord. */
enum class DashStyle(val label: String) { SPORT("Sport"), NEON("Néon") }

/** Dessin propre à un style. La mise en page, le cache et la boucle de rendu sont communs. */
internal abstract class StylePainter(protected val fonts: DashFonts) {

    var theme: DashTheme = DashTheme.NIGHT
    var sourceLabel: String = "OBD"

    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    protected val oval = RectF()
    protected val path = Path()

    abstract fun drawBackground(c: Canvas, w: Int, h: Int, l: DashLayout)
    abstract fun drawGaugeStatic(c: Canvas, g: Box, u: Float, max: Double, label: String)
    abstract fun drawSecondaryStatic(c: Canvas, b: Box, u: Float)
    abstract fun drawGaugeDynamic(
        c: Canvas, g: Box, u: Float, value: Double, peak: Double, max: Double, live: Boolean,
        main: Double, unit: String, sub: String?,
    )
    abstract fun drawSecondary(
        c: Canvas, b: Box, u: Float, label: String, v: SecondaryValue, unit: String, decimals: Int,
        kind: Palette.SecondaryKind, range: ClosedFloatingPointRange<Double>,
    )
    abstract fun drawStatus(c: Canvas, b: Box, u: Float, link: LinkStatus)

    protected fun angleFor(fraction: Double): Float = START_ANGLE + (SWEEP * fraction.coerceIn(0.0, 1.0)).toFloat()
    protected fun px(cx: Float, r: Float, deg: Float) = cx + r * cos(Math.toRadians(deg.toDouble())).toFloat()
    protected fun py(cy: Float, r: Float, deg: Float) = cy + r * sin(Math.toRadians(deg.toDouble())).toFloat()

    companion object {
        /** Arc de 270° de bas-gauche à bas-droite (angles Android : 0° = 3 h, sens horaire). */
        const val START_ANGLE = 135f
        const val SWEEP = 270f
    }
}
