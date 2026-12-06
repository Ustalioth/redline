package dev.redline.render

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import dev.redline.telemetry.DashboardFrame
import dev.redline.telemetry.DashboardSettings
import dev.redline.telemetry.LinkStatus
import dev.redline.telemetry.SecondaryValue
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Dessine le tableau de bord sur un [Canvas]. Même code pour le téléphone et Android Auto.
 *
 * Les éléments statiques (fond, pistes, graduations, libellés) sont dessinés une fois dans
 * une image mise en cache, recalculée seulement si la taille, la zone stable, le thème ou les
 * échelles changent. Chaque image ne dessine que les arcs, textes et repères dynamiques.
 */
class DashboardRenderer(private val fonts: DashFonts) {

    var theme: DashTheme = DashTheme.NIGHT
        set(value) { if (field != value) { field = value; invalidateStatic() } }

    var settings: DashboardSettings = DashboardSettings()
        set(value) { if (field != value) { field = value; invalidateStatic() } }

    /** Libellé de la source de données affiché dans l'indicateur (« SIM », « OBD »). */
    var sourceLabel: String = "OBD"

    private var staticLayer: Bitmap? = null
    private var staticKey: Any? = null
    private var layout: DashLayout? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val oval = RectF()
    private val path = Path()

    fun invalidateStatic() { staticKey = null }

    /**
     * @param width,height taille de la surface.
     * @param stable zone où le contenu important doit tenir (Android Auto : `onStableAreaChanged`).
     */
    fun draw(canvas: Canvas, width: Int, height: Int, stable: Box, frame: DashboardFrame) {
        val l = ensureStatic(width, height, stable)
        staticLayer?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        val s = settings
        drawGaugeDynamic(canvas, l.gauges[0], l.unit, frame.powerHp, frame.powerPeakHp, s.maxPowerHp, frame.live,
            main = frame.powerHp, unit = "ch", sub = if (frame.live) "${frame.powerKw.roundToInt()} kW" else "kW")
        drawGaugeDynamic(canvas, l.gauges[1], l.unit, frame.torqueNm, frame.torquePeakNm, s.maxTorqueNm, frame.live,
            main = frame.torqueNm, unit = "Nm", sub = null)
        drawSecondary(canvas, l.secondaries[0], l.unit, "EAU", frame.coolant, "°C", 0, Palette.SecondaryKind.TEMPERATURE, TEMP_RANGE)
        drawSecondary(canvas, l.secondaries[1], l.unit, "HUILE", frame.oil, "°C", 0, Palette.SecondaryKind.TEMPERATURE, TEMP_RANGE)
        drawSecondary(canvas, l.secondaries[2], l.unit, "BATTERIE", frame.battery, "V", 1, Palette.SecondaryKind.BATTERY, BATTERY_RANGE)
        drawStatus(canvas, l.status, l.unit, frame.link)
    }

    // ---- Couche statique -------------------------------------------------------------

    private fun ensureStatic(width: Int, height: Int, stable: Box): DashLayout {
        val key = listOf(width, height, stable, theme, settings.maxPowerHp, settings.maxTorqueNm)
        if (key == staticKey && layout != null && staticLayer != null) return layout!!
        val l = DashboardLayoutEngine.compute(stable)
        layout = l
        val bmp = staticLayer?.takeIf { it.width == width && it.height == height }
            ?: Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { staticLayer?.recycle() }
        bmp.eraseColor(0)
        val c = Canvas(bmp)
        drawBackground(c, width, height, l)
        drawGaugeStatic(c, l.gauges[0], l.unit, settings.maxPowerHp, "PUISSANCE")
        drawGaugeStatic(c, l.gauges[1], l.unit, settings.maxTorqueNm, "COUPLE")
        l.secondaries.forEach { drawSecondaryStatic(c, it, l.unit) }
        staticLayer = bmp
        staticKey = key
        return l
    }

    private fun drawBackground(c: Canvas, w: Int, h: Int, l: DashLayout) {
        paint.reset(); paint.isAntiAlias = true
        paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), theme.backgroundTop, theme.backgroundBottom, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        // Halo discret derrière chaque jauge.
        for (g in l.gauges) {
            paint.shader = RadialGradient(g.centerX, g.centerY, g.width * 0.62f,
                Palette.withAlpha(Palette.CYAN, 0.05f * (0.5f + theme.glow)), 0, Shader.TileMode.CLAMP)
            c.drawCircle(g.centerX, g.centerY, g.width * 0.62f, paint)
        }
        paint.shader = null
    }

    private fun geometry(g: Box, u: Float): Triple<Float, Float, Float> {
        val stroke = g.width * 0.055f
        val radius = g.width / 2 - stroke / 2 - g.width * 0.07f
        return Triple(radius, stroke, u)
    }

    private fun drawGaugeStatic(c: Canvas, g: Box, u: Float, max: Double, label: String) {
        val (r, stroke, _) = geometry(g, u)
        val cx = g.centerX; val cy = g.centerY
        oval.set(cx - r, cy - r, cx + r, cy + r)

        // Piste
        paint.reset(); paint.isAntiAlias = true
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeWidth = stroke
        paint.color = theme.track
        c.drawArc(oval, START_ANGLE, SWEEP, false, paint)

        // Graduations (à l'intérieur de l'arc)
        val ticks = ScaleTicks.forMax(max)
        val rOuter = r - stroke * 0.75f
        var v = 0.0
        var i = 0
        while (v <= max + 1e-9) {
            val isMajor = (i % 5 == 0)
            val a = angleFor(v / max)
            val len = if (isMajor) stroke * 0.9f else stroke * 0.45f
            paint.strokeWidth = if (isMajor) stroke * 0.12f else stroke * 0.07f
            paint.color = if (isMajor) theme.tickMajor else theme.tickMinor
            paint.strokeCap = Paint.Cap.ROUND
            c.drawLine(px(cx, rOuter, a), py(cy, rOuter, a), px(cx, rOuter - len, a), py(cy, rOuter - len, a), paint)
            if (isMajor && (i / 5) % ticks.labelEvery == 0) {
                textPaint.typeface = fonts.label
                textPaint.textSize = g.width * 0.058f
                textPaint.color = theme.scaleLabel
                val rl = rOuter - stroke * 1.75f
                c.drawText(v.roundToInt().toString(), px(cx, rl, a), py(cy, rl, a) + textPaint.textSize * 0.35f, textPaint)
            }
            v += ticks.minor
            i++
        }
        // Libellé dans l'ouverture basse
        textPaint.typeface = fonts.label
        textPaint.textSize = g.width * 0.062f
        textPaint.color = theme.textDim
        textPaint.letterSpacing = 0.25f
        c.drawText(label, cx, cy + r * 0.86f, textPaint)
        textPaint.letterSpacing = 0f
    }

    private fun drawSecondaryStatic(c: Canvas, b: Box, u: Float) {
        paint.reset(); paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.color = Palette.withAlpha(0xFFFFFFFF.toInt(), 0.025f)
        val rad = b.height * 0.14f
        c.drawRoundRect(b.left, b.top, b.right, b.bottom, rad, rad, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = u * 0.15f
        paint.color = Palette.withAlpha(0xFFFFFFFF.toInt(), 0.06f)
        c.drawRoundRect(b.left, b.top, b.right, b.bottom, rad, rad, paint)
    }

    // ---- Couche dynamique ------------------------------------------------------------

    private fun drawGaugeDynamic(
        c: Canvas, g: Box, u: Float, value: Double, peak: Double, max: Double, live: Boolean,
        main: Double, unit: String, sub: String?,
    ) {
        val (r, stroke, _) = geometry(g, u)
        val cx = g.centerX; val cy = g.centerY
        oval.set(cx - r, cy - r, cx + r, cy + r)
        val f = (value / max).coerceIn(0.0, 1.0)
        val sweep = (SWEEP * f).toFloat()
        val tipColor = if (live) Palette.loadColor(f) else Palette.GREY

        if (sweep > 0.3f) {
            paint.reset(); paint.isAntiAlias = true
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.BUTT
            paint.shader = if (live) loadGradient(cx, cy) else null
            paint.color = if (live) 0xFFFFFFFF.toInt() else Palette.withAlpha(Palette.GREY, 0.6f)
            // Lueur
            if (live && theme.glow > 0f) {
                paint.strokeWidth = stroke * 1.5f
                paint.maskFilter = BlurMaskFilter(stroke * 0.9f, BlurMaskFilter.Blur.NORMAL)
                paint.alpha = (150 * theme.glow).toInt()
                c.drawArc(oval, START_ANGLE, sweep, false, paint)
                paint.maskFilter = null
                paint.alpha = 255
            }
            paint.strokeWidth = stroke
            c.drawArc(oval, START_ANGLE, sweep, false, paint)
            paint.shader = null

            // Pointe lumineuse
            val a = angleFor(f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = stroke * 0.28f
            paint.color = 0xFFFFFFFF.toInt()
            if (live && theme.glow > 0f) {
                paint.maskFilter = BlurMaskFilter(stroke * 0.6f, BlurMaskFilter.Blur.NORMAL)
                paint.color = tipColor
                c.drawLine(px(cx, r - stroke * 0.8f, a), py(cy, r - stroke * 0.8f, a), px(cx, r + stroke * 0.8f, a), py(cy, r + stroke * 0.8f, a), paint)
                paint.maskFilter = null
                paint.color = 0xFFFFFFFF.toInt()
            }
            c.drawLine(px(cx, r - stroke * 0.6f, a), py(cy, r - stroke * 0.6f, a), px(cx, r + stroke * 0.6f, a), py(cy, r + stroke * 0.6f, a), paint)
        }

        // Repère de pic (petit triangle à l'extérieur de l'arc)
        val pf = (peak / max).coerceIn(0.0, 1.0)
        if (live && pf - f > 0.01) {
            val a = angleFor(pf)
            val r0 = r + stroke * 0.62f
            val s = stroke * 0.42f
            val n = Math.toRadians(a.toDouble())
            val tx = -sin(n).toFloat(); val ty = cos(n).toFloat()
            path.reset()
            path.moveTo(px(cx, r0, a), py(cy, r0, a))
            path.lineTo(px(cx, r0 + s * 1.4f, a) + tx * s * 0.7f, py(cy, r0 + s * 1.4f, a) + ty * s * 0.7f)
            path.lineTo(px(cx, r0 + s * 1.4f, a) - tx * s * 0.7f, py(cy, r0 + s * 1.4f, a) - ty * s * 0.7f)
            path.close()
            paint.reset(); paint.isAntiAlias = true
            paint.style = Paint.Style.FILL
            paint.color = Palette.loadColor(pf)
            c.drawPath(path, paint)
        }

        // Valeur centrale
        val text = if (live) main.roundToInt().toString() else "—"
        textPaint.typeface = fonts.digits
        textPaint.textSize = g.width * 0.165f
        textPaint.color = if (live) theme.text else theme.textDim
        if (live && theme.glow > 0f) textPaint.setShadowLayer(g.width * 0.03f, 0f, 0f, Palette.withAlpha(tipColor, 0.55f * theme.glow))
        c.drawText(text, cx, cy + textPaint.textSize * 0.32f, textPaint)
        textPaint.clearShadowLayer()

        textPaint.typeface = fonts.label
        textPaint.textSize = g.width * 0.075f
        textPaint.color = if (live) tipColor else theme.textDim
        textPaint.letterSpacing = 0.1f
        c.drawText(unit, cx, cy + g.width * 0.15f, textPaint)
        if (sub != null) {
            textPaint.typeface = fonts.digitsMedium
            textPaint.textSize = g.width * 0.045f
            textPaint.color = theme.textDim
            c.drawText(sub, cx, cy + g.width * 0.235f, textPaint)
        }
        textPaint.letterSpacing = 0f
    }

    private var gradientKey: Pair<Float, Float>? = null
    private var gradient: Shader? = null

    /** Dégradé cyan → orange → rouge le long de l'arc (aligné sur l'angle de départ). */
    private fun loadGradient(cx: Float, cy: Float): Shader {
        if (gradientKey == cx to cy) gradient?.let { return it }
        val n = 24
        val colors = IntArray(n + 1)
        val positions = FloatArray(n + 1)
        for (i in 0..n) {
            val f = i / n.toFloat()
            positions[i] = f * SWEEP / 360f
            colors[i] = Palette.loadColor(f.toDouble())
        }
        // Hors de l'arc (ouverture basse), retour au cyan : la lueur floutée qui déborde
        // avant le point de départ reste cyan au lieu de prendre la couleur de fin d'échelle.
        val tailPos = floatArrayOf(SWEEP / 360f + 0.06f, 0.96f, 1f)
        val tailCol = intArrayOf(Palette.RED, Palette.CYAN, Palette.CYAN)
        val sg = SweepGradient(cx, cy, colors + tailCol, positions + tailPos)
        sg.setLocalMatrix(Matrix().apply { setRotate(START_ANGLE, cx, cy) })
        gradient = sg
        gradientKey = cx to cy
        return sg
    }

    private fun drawSecondary(
        c: Canvas, b: Box, u: Float, label: String, v: SecondaryValue, unit: String, decimals: Int,
        kind: Palette.SecondaryKind, range: ClosedFloatingPointRange<Double>,
    ) {
        val color = Palette.zoneColor(v.zone, kind)
        val padX = b.width * 0.07f
        // Bloc étroit (téléphone en portrait, colonne) : libellé au-dessus de la valeur.
        val stacked = b.width / b.height < 2.6f
        val labelSize = if (stacked) minOf(b.height * 0.14f, b.width * 0.11f) else minOf(b.height * 0.2f, b.width * 0.075f)
        val valueSize = if (stacked) minOf(b.height * 0.3f, b.width * 0.2f) else minOf(b.height * 0.34f, b.width * 0.13f)
        val barH = b.height * if (stacked) 0.07f else 0.1f
        val barTop = b.bottom - b.height * if (stacked) 0.17f else 0.24f
        val textBase = barTop - b.height * if (stacked) 0.1f else 0.14f

        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = fonts.label
        textPaint.textSize = labelSize
        textPaint.color = theme.textDim
        textPaint.letterSpacing = 0.18f
        c.drawText(label, b.left + padX, if (stacked) b.top + b.height * 0.12f + labelSize else textBase, textPaint)
        textPaint.letterSpacing = 0f

        val txt = v.value?.let { if (decimals == 0) it.roundToInt().toString() else "%.${decimals}f".format(it) } ?: "—"
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.typeface = fonts.label
        textPaint.textSize = labelSize
        textPaint.color = theme.textDim
        val unitW = textPaint.measureText(unit)
        c.drawText(unit, b.right - padX, textBase, textPaint)
        textPaint.typeface = fonts.digits
        textPaint.textSize = valueSize
        textPaint.color = if (v.value != null) color else theme.textDim
        if (v.value != null && theme.glow > 0f) textPaint.setShadowLayer(b.height * 0.08f, 0f, 0f, Palette.withAlpha(color, 0.5f * theme.glow))
        c.drawText(txt, b.right - padX - unitW - b.width * 0.025f, textBase, textPaint)
        textPaint.clearShadowLayer()
        textPaint.textAlign = Paint.Align.CENTER

        // Barre
        val left = b.left + padX
        val right = b.right - padX
        paint.reset(); paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.color = theme.track
        c.drawRoundRect(left, barTop, right, barTop + barH, barH / 2, barH / 2, paint)
        val value = v.value ?: return
        val f = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0.0, 1.0).toFloat()
        val fillR = left + (right - left) * f
        if (fillR - left < barH) return
        if (theme.glow > 0f) {
            paint.maskFilter = BlurMaskFilter(barH * 0.9f, BlurMaskFilter.Blur.NORMAL)
            paint.color = Palette.withAlpha(color, 0.6f * theme.glow)
            c.drawRoundRect(left, barTop, fillR, barTop + barH, barH / 2, barH / 2, paint)
            paint.maskFilter = null
        }
        paint.color = color
        c.drawRoundRect(left, barTop, fillR, barTop + barH, barH / 2, barH / 2, paint)
    }

    private fun drawStatus(c: Canvas, b: Box, u: Float, link: LinkStatus) {
        val (color, text) = when (link) {
            is LinkStatus.Polling -> Palette.GREEN to "$sourceLabel · ${if (link.fastRateHz > 0) "${link.fastRateHz.roundToInt()} Hz" else "connecté"}"
            is LinkStatus.VehicleAsleep -> Palette.ORANGE to "$sourceLabel · véhicule en veille"
            is LinkStatus.Reconnecting -> Palette.RED to "$sourceLabel · reconnexion (${(link.delayMs / 1000.0).roundToInt()} s)"
            is LinkStatus.Connecting -> Palette.ORANGE to "$sourceLabel · connexion…"
            LinkStatus.Initializing, LinkStatus.Discovering -> Palette.ORANGE to "$sourceLabel · initialisation…"
            LinkStatus.Idle -> Palette.GREY to "$sourceLabel · arrêté"
        }
        val r = b.height * 0.17f
        val cy = b.centerY
        paint.reset(); paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        if (theme.glow > 0f) {
            paint.maskFilter = BlurMaskFilter(r * 1.5f, BlurMaskFilter.Blur.NORMAL)
            paint.color = Palette.withAlpha(color, 0.7f * theme.glow)
            c.drawCircle(b.left + r, cy, r * 1.4f, paint)
            paint.maskFilter = null
        }
        paint.color = color
        c.drawCircle(b.left + r, cy, r, paint)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = fonts.label
        textPaint.textSize = b.height * 0.5f
        textPaint.color = theme.textDim
        textPaint.letterSpacing = 0.08f
        c.drawText(text.uppercase(), b.left + r * 3.2f, cy + textPaint.textSize * 0.35f, textPaint)
        textPaint.letterSpacing = 0f
        textPaint.textAlign = Paint.Align.CENTER
    }

    private fun angleFor(fraction: Double): Float = START_ANGLE + (SWEEP * fraction.coerceIn(0.0, 1.0)).toFloat()
    private fun px(cx: Float, r: Float, deg: Float) = cx + r * cos(Math.toRadians(deg.toDouble())).toFloat()
    private fun py(cy: Float, r: Float, deg: Float) = cy + r * sin(Math.toRadians(deg.toDouble())).toFloat()

    companion object {
        /** Arc de 270° de bas-gauche à bas-droite (angles Android : 0° = 3 h, sens horaire). */
        const val START_ANGLE = 135f
        const val SWEEP = 270f
        val TEMP_RANGE = 0.0..130.0
        val BATTERY_RANGE = 10.0..16.0
    }
}
