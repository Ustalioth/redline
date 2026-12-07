package dev.redline.render

import android.graphics.Bitmap
import android.graphics.Canvas
import dev.redline.telemetry.DashboardFrame
import dev.redline.telemetry.DashboardSettings
import kotlin.math.roundToInt

/**
 * Dessine le tableau de bord sur un [Canvas]. Même code pour le téléphone et Android Auto.
 *
 * Les éléments statiques (fond, cadrans, graduations, libellés) sont dessinés une fois dans
 * une image mise en cache, recalculée seulement si la taille, la zone stable, le style, le
 * thème ou les échelles changent. Chaque image ne dessine que les éléments dynamiques.
 */
class DashboardRenderer(fonts: DashFonts) {

    private val painters = mapOf(
        DashStyle.SPORT to SportPainter(fonts),
        DashStyle.NEON to NeonPainter(fonts),
    )

    var style: DashStyle = DashStyle.SPORT
        set(value) { if (field != value) { field = value; invalidateStatic() } }

    var theme: DashTheme = DashTheme.NIGHT
        set(value) { if (field != value) { field = value; invalidateStatic() } }

    var settings: DashboardSettings = DashboardSettings()
        set(value) { if (field != value) { field = value; invalidateStatic() } }

    /** Libellé de la source de données affiché dans l'indicateur (« SIM », « OBD »). */
    var sourceLabel: String = "OBD"

    private var staticLayer: Bitmap? = null
    private var staticKey: Any? = null
    private var layout: DashLayout? = null

    fun invalidateStatic() { staticKey = null }

    private fun painter(): StylePainter = painters.getValue(style).also {
        it.theme = theme
        it.sourceLabel = sourceLabel
    }

    /**
     * @param width,height taille de la surface.
     * @param stable zone où le contenu important doit tenir (Android Auto : `onStableAreaChanged`).
     */
    fun draw(canvas: Canvas, width: Int, height: Int, stable: Box, frame: DashboardFrame) {
        val p = painter()
        val l = ensureStatic(p, width, height, stable)
        staticLayer?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        val s = settings
        p.drawGaugeDynamic(canvas, l.gauges[0], l.unit, frame.powerHp, frame.powerPeakHp, s.maxPowerHp, frame.live,
            main = frame.powerHp, unit = "ch", sub = if (frame.live) "${frame.powerKw.roundToInt()} kW" else "kW")
        p.drawGaugeDynamic(canvas, l.gauges[1], l.unit, frame.torqueNm, frame.torquePeakNm, s.maxTorqueNm, frame.live,
            main = frame.torqueNm, unit = "Nm", sub = null)
        p.drawSecondary(canvas, l.secondaries[0], l.unit, "EAU", frame.coolant, "°C", 0, Palette.SecondaryKind.TEMPERATURE, TEMP_RANGE)
        p.drawSecondary(canvas, l.secondaries[1], l.unit, "HUILE", frame.oil, "°C", 0, Palette.SecondaryKind.TEMPERATURE, TEMP_RANGE)
        p.drawSecondary(canvas, l.secondaries[2], l.unit, "BATTERIE", frame.battery, "V", 1, Palette.SecondaryKind.BATTERY, BATTERY_RANGE)
        p.drawStatus(canvas, l.status, l.unit, frame.link)
    }

    private fun ensureStatic(p: StylePainter, width: Int, height: Int, stable: Box): DashLayout {
        val key = listOf(width, height, stable, style, theme, settings.maxPowerHp, settings.maxTorqueNm)
        if (key == staticKey && layout != null && staticLayer != null) return layout!!
        val l = DashboardLayoutEngine.compute(stable)
        layout = l
        val bmp = staticLayer?.takeIf { it.width == width && it.height == height }
            ?: Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { staticLayer?.recycle() }
        bmp.eraseColor(0)
        val c = Canvas(bmp)
        p.drawBackground(c, width, height, l)
        p.drawGaugeStatic(c, l.gauges[0], l.unit, settings.maxPowerHp, "PUISSANCE")
        p.drawGaugeStatic(c, l.gauges[1], l.unit, settings.maxTorqueNm, "COUPLE")
        l.secondaries.forEach { p.drawSecondaryStatic(c, it, l.unit) }
        staticLayer = bmp
        staticKey = key
        return l
    }

    companion object {
        const val START_ANGLE = StylePainter.START_ANGLE
        const val SWEEP = StylePainter.SWEEP
        val TEMP_RANGE = 0.0..130.0
        val BATTERY_RANGE = 10.0..16.0
    }
}
