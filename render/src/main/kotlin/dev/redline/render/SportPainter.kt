package dev.redline.render

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import dev.redline.telemetry.LinkStatus
import dev.redline.telemetry.SecondaryValue
import dev.redline.telemetry.Zone
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Style « Sport » : cadrans façon compteur de sportive premium. Lunette métallique, graduations
 * blanches et zone rouge en fin d'échelle, chiffres italiques, aiguille rouge, traînée
 * lumineuse dont la couleur suit la charge, fond carbone discret.
 */
internal class SportPainter(fonts: DashFonts) : StylePainter(fonts) {

    private object C {
        const val RED = 0xFFE10600.toInt()
        const val RED_BRIGHT = 0xFFFF2A1A.toInt()
        const val WHITE = 0xFFF4F5F7.toInt()
        const val SILVER = 0xFFDCE2E9.toInt()
        const val AMBER = 0xFFFF9A1F.toInt()
        const val GREY = 0xFF8A9099.toInt()
        const val GREY_DARK = 0xFF4A5058.toInt()
        const val GREEN = 0xFF3DDC84.toInt()
        const val BLUE = 0xFF4C8DFF.toInt()
        const val NEUTRAL = 0xFFC9D1D9.toInt()
    }

    /** Début de la zone rouge (fraction d'échelle). */
    private val redZone = 0.85

    private val night get() = theme.night
    private val faceCenter get() = if (night) 0xFF15181C.toInt() else 0xFF282D34.toInt()
    private val faceEdge get() = if (night) 0xFF050607.toInt() else 0xFF101215.toInt()
    private val tickMajor get() = if (night) 0xFFE6E8EB.toInt() else C.WHITE
    private val tickMinor get() = if (night) 0xFF6E747C.toInt() else 0xFF9AA0A8.toInt()
    private val textMain get() = if (night) 0xFFE9EBEE.toInt() else C.WHITE
    private val textDim get() = if (night) 0xFF7D838B.toInt() else 0xFFA3A9B1.toInt()
    private val segmentOff get() = if (night) 0xFF1A1D21.toInt() else 0xFF262A30.toInt()

    /** Traînée : argent au repos, ambre en charge, rouge en haut d'échelle. */
    private fun trailColor(f: Double): Int = when {
        f < 0.45 -> C.SILVER
        f < 0.75 -> Palette.lerp(C.SILVER, C.AMBER, ((f - 0.45) / 0.30).toFloat())
        f < redZone -> Palette.lerp(C.AMBER, C.RED_BRIGHT, ((f - 0.75) / (redZone - 0.75)).toFloat())
        else -> C.RED_BRIGHT
    }

    private fun zoneColor(zone: Zone, kind: Palette.SecondaryKind): Int = when (zone) {
        Zone.UNKNOWN -> C.GREY_DARK
        Zone.COLD -> C.BLUE
        Zone.NORMAL -> if (kind == Palette.SecondaryKind.TEMPERATURE) C.GREEN else C.NEUTRAL
        Zone.GOOD -> C.GREEN
        Zone.WARNING -> C.AMBER
        Zone.CRITICAL -> C.RED_BRIGHT
    }

    // ---- Fond ---------------------------------------------------------------------------

    override fun drawBackground(c: Canvas, w: Int, h: Int, l: DashLayout) {
        val top = if (night) 0xFF090A0C.toInt() else 0xFF181B1F.toInt()
        val bottom = if (night) 0xFF020203.toInt() else 0xFF0C0D0F.toInt()
        paint.reset(); paint.isAntiAlias = true
        paint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        // Fibre de carbone très discrète : damier tourné à 45°.
        val cell = (l.unit * 0.9f).roundToInt().coerceAtLeast(3)
        val tile = Bitmap.createBitmap(cell * 2, cell * 2, Bitmap.Config.ARGB_8888)
        Canvas(tile).apply {
            val p = Paint()
            p.color = 0xFF16181B.toInt(); drawRect(0f, 0f, cell.toFloat(), cell.toFloat(), p); drawRect(cell.toFloat(), cell.toFloat(), 2f * cell, 2f * cell, p)
            p.color = 0xFF0C0D0F.toInt(); drawRect(cell.toFloat(), 0f, 2f * cell, cell.toFloat(), p); drawRect(0f, cell.toFloat(), cell.toFloat(), 2f * cell, p)
        }
        paint.shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply { setLocalMatrix(Matrix().apply { setRotate(45f) }) }
        paint.alpha = if (night) 70 else 90
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.alpha = 255

        // Vignettage
        val r = maxOf(w, h) * 0.75f
        val vignette = if (night) 0xC0000000.toInt() else 0x70000000
        paint.shader = RadialGradient(w / 2f, h / 2f, r, intArrayOf(0, 0, vignette), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        // Halo rouge très doux sous chaque cadran
        for (g in l.gauges) {
            paint.shader = RadialGradient(g.centerX, g.centerY + g.height * 0.1f, g.width * 0.7f,
                Palette.withAlpha(C.RED, 0.07f * (0.4f + theme.glow)), 0, Shader.TileMode.CLAMP)
            c.drawCircle(g.centerX, g.centerY + g.height * 0.1f, g.width * 0.7f, paint)
        }
        paint.shader = null
    }

    // ---- Cadran : partie statique ------------------------------------------------------

    override fun drawGaugeStatic(c: Canvas, g: Box, u: Float, max: Double, label: String) {
        val R = g.width / 2
        val cx = g.centerX; val cy = g.centerY
        paint.reset(); paint.isAntiAlias = true

        // Ombre portée du cadran
        paint.maskFilter = BlurMaskFilter(R * 0.06f, BlurMaskFilter.Blur.NORMAL)
        paint.color = 0xCC000000.toInt()
        c.drawCircle(cx, cy + R * 0.02f, R * 0.97f, paint)
        paint.maskFilter = null

        // Lunette métallique (reflets en dégradé circulaire)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = R * 0.035f
        val metal = if (night) intArrayOf(0xFF2C3035.toInt(), 0xFF8E949B.toInt(), 0xFF1E2125.toInt(), 0xFF5F656C.toInt(), 0xFF1A1C1F.toInt(), 0xFF7C828A.toInt(), 0xFF2C3035.toInt())
        else intArrayOf(0xFF3A3E44.toInt(), 0xFFC4CAD1.toInt(), 0xFF2A2D31.toInt(), 0xFF8A9098.toInt(), 0xFF24272B.toInt(), 0xFFB0B6BE.toInt(), 0xFF3A3E44.toInt())
        paint.shader = SweepGradient(cx, cy, metal, null).apply { setLocalMatrix(Matrix().apply { setRotate(-60f, cx, cy) }) }
        c.drawCircle(cx, cy, R * 0.955f, paint)
        paint.shader = null
        paint.strokeWidth = R * 0.006f
        paint.color = 0xFF000000.toInt()
        c.drawCircle(cx, cy, R * 0.935f, paint)

        // Fond du cadran
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(cx, cy - R * 0.15f, R * 1.05f, faceCenter, faceEdge, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, R * 0.932f, paint)
        paint.shader = null

        // Bande rouge de fin d'échelle
        val r0 = R * 0.875f
        oval.set(cx - r0, cy - r0, cx + r0, cy + r0)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeWidth = R * 0.028f
        paint.color = Palette.withAlpha(C.RED, 0.9f)
        val zStart = angleFor(redZone)
        c.drawArc(oval, zStart, START_ANGLE + SWEEP - zStart, false, paint)

        // Graduations
        val ticks = ScaleTicks.forMax(max)
        var v = 0.0
        var i = 0
        while (v <= max + 1e-9) {
            val f = v / max
            val major = i % 5 == 0
            val a = angleFor(f)
            val inRed = f >= redZone - 1e-9
            val len = if (major) R * 0.11f else R * 0.05f
            paint.strokeWidth = if (major) R * 0.017f else R * 0.0075f
            paint.color = when {
                inRed -> if (major) C.RED_BRIGHT else C.RED
                major -> tickMajor
                else -> tickMinor
            }
            c.drawLine(px(cx, r0 + R * 0.014f, a), py(cy, r0 + R * 0.014f, a), px(cx, r0 - len, a), py(cy, r0 - len, a), paint)
            if (major && (i / 5) % ticks.labelEvery == 0) {
                textPaint.typeface = fonts.sport
                textPaint.textSize = R * 0.13f
                textPaint.textSkewX = -0.12f
                textPaint.color = if (inRed) C.RED_BRIGHT else tickMajor
                val rl = R * 0.655f
                c.drawText(v.roundToInt().toString(), px(cx, rl, a), py(cy, rl, a) + textPaint.textSize * 0.36f, textPaint)
                textPaint.textSkewX = 0f
            }
            v += ticks.minor
            i++
        }

        // Libellé dans l'ouverture basse
        textPaint.typeface = fonts.label
        textPaint.textSize = R * 0.072f
        textPaint.color = textDim
        textPaint.letterSpacing = 0.32f
        c.drawText(label, cx, cy + R * 0.80f, textPaint)
        textPaint.letterSpacing = 0f

        // Moyeu central (porte la valeur numérique)
        val rc = R * CAP
        paint.style = Paint.Style.FILL
        paint.maskFilter = BlurMaskFilter(R * 0.05f, BlurMaskFilter.Blur.NORMAL)
        paint.color = 0xB0000000.toInt()
        c.drawCircle(cx, cy + R * 0.015f, rc * 1.03f, paint)
        paint.maskFilter = null
        paint.shader = RadialGradient(cx, cy - rc * 0.5f, rc * 1.6f, if (night) 0xFF22262B.toInt() else 0xFF2A2F35.toInt(), 0xFF08090A.toInt(), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, rc, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = R * 0.01f
        paint.shader = LinearGradient(cx, cy - rc, cx, cy + rc, 0xFF5A6068.toInt(), 0xFF1A1C1F.toInt(), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, rc, paint)
        paint.shader = null
    }

    override fun drawSecondaryStatic(c: Canvas, b: Box, u: Float) {
        paint.reset(); paint.isAntiAlias = true
        val rad = b.height * 0.12f
        paint.shader = LinearGradient(0f, b.top, 0f, b.bottom, Palette.withAlpha(0xFFFFFFFF.toInt(), 0.045f), Palette.withAlpha(0xFFFFFFFF.toInt(), 0.015f), Shader.TileMode.CLAMP)
        c.drawRoundRect(b.left, b.top, b.right, b.bottom, rad, rad, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = u * 0.15f
        paint.color = Palette.withAlpha(0xFFFFFFFF.toInt(), 0.06f)
        c.drawRoundRect(b.left, b.top, b.right, b.bottom, rad, rad, paint)
        // Filet rouge discret à gauche
        paint.style = Paint.Style.FILL
        paint.color = Palette.withAlpha(C.RED, 0.85f)
        val accentH = minOf(b.height * 0.36f, u * 6f)
        c.drawRoundRect(b.left, b.centerY - accentH / 2, b.left + u * 0.45f, b.centerY + accentH / 2, u * 0.2f, u * 0.2f, paint)
    }

    // ---- Cadran : partie dynamique -----------------------------------------------------

    override fun drawGaugeDynamic(
        c: Canvas, g: Box, u: Float, value: Double, peak: Double, max: Double, live: Boolean,
        main: Double, unit: String, sub: String?,
    ) {
        val R = g.width / 2
        val cx = g.centerX; val cy = g.centerY
        val f = if (live) (value / max).coerceIn(0.0, 1.0) else 0.0
        val a = angleFor(f)
        val r0 = R * 0.875f
        val color = trailColor(f)
        paint.reset(); paint.isAntiAlias = true

        // Traînée lumineuse derrière les graduations
        if (live && f > 0.004) {
            val rIn = R * 0.74f
            val mid = (r0 + rIn) / 2
            oval.set(cx - mid, cy - mid, cx + mid, cy + mid)
            val pos = (f * SWEEP / 360).toFloat()
            val sg = SweepGradient(cx, cy,
                intArrayOf(0, Palette.withAlpha(color, 0.07f), Palette.withAlpha(color, 0.42f), 0, 0),
                floatArrayOf(0f, pos * 0.55f, pos, (pos + 0.002f).coerceAtMost(0.999f), 1f))
            sg.setLocalMatrix(Matrix().apply { setRotate(START_ANGLE, cx, cy) })
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.BUTT
            paint.strokeWidth = r0 - rIn
            paint.shader = sg
            c.drawArc(oval, START_ANGLE, (SWEEP * f).toFloat(), false, paint)
            paint.shader = null

            // Liseré lumineux sur le bord extérieur
            val re = r0 + R * 0.03f
            oval.set(cx - re, cy - re, cx + re, cy + re)
            paint.strokeWidth = R * 0.012f
            if (theme.glow > 0f) {
                paint.maskFilter = BlurMaskFilter(R * 0.025f, BlurMaskFilter.Blur.NORMAL)
                paint.color = Palette.withAlpha(color, 0.7f * theme.glow)
                c.drawArc(oval, START_ANGLE, (SWEEP * f).toFloat(), false, paint)
                paint.maskFilter = null
            }
            paint.color = Palette.withAlpha(color, 0.95f)
            c.drawArc(oval, START_ANGLE, (SWEEP * f).toFloat(), false, paint)
        }

        // Repère de pic : petit triangle rouge sur la lunette
        val pf = (peak / max).coerceIn(0.0, 1.0)
        if (live && pf - f > 0.01) {
            val pa = angleFor(pf)
            val n = Math.toRadians(pa.toDouble())
            val tx = -sin(n).toFloat(); val ty = cos(n).toFloat()
            val rTip = r0 + R * 0.02f
            val rBase = r0 + R * 0.075f
            val hw = R * 0.026f
            path.reset()
            path.moveTo(px(cx, rTip, pa), py(cy, rTip, pa))
            path.lineTo(px(cx, rBase, pa) + tx * hw, py(cy, rBase, pa) + ty * hw)
            path.lineTo(px(cx, rBase, pa) - tx * hw, py(cy, rBase, pa) - ty * hw)
            path.close()
            paint.style = Paint.Style.FILL
            paint.color = C.RED_BRIGHT
            c.drawPath(path, paint)
        }

        // Aiguille effilée
        val rStart = R * (CAP + 0.035f)
        val rTip = R * 0.90f
        val n = Math.toRadians(a.toDouble())
        val dx = cos(n).toFloat(); val dy = sin(n).toFloat()
        val nx = -dy; val ny = dx
        val wBase = R * 0.024f; val wTip = R * 0.006f
        path.reset()
        path.moveTo(cx + dx * rStart + nx * wBase, cy + dy * rStart + ny * wBase)
        path.lineTo(cx + dx * rTip + nx * wTip, cy + dy * rTip + ny * wTip)
        path.lineTo(cx + dx * rTip - nx * wTip, cy + dy * rTip - ny * wTip)
        path.lineTo(cx + dx * rStart - nx * wBase, cy + dy * rStart - ny * wBase)
        path.close()
        paint.style = Paint.Style.FILL
        val needle = if (live) C.RED_BRIGHT else C.GREY_DARK
        if (live && theme.glow > 0f) {
            paint.maskFilter = BlurMaskFilter(R * 0.045f, BlurMaskFilter.Blur.NORMAL)
            paint.color = Palette.withAlpha(C.RED, 0.75f * theme.glow)
            c.drawPath(path, paint)
            paint.maskFilter = null
        }
        paint.color = needle
        c.drawPath(path, paint)
        // Filet clair au centre de l'aiguille
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = R * 0.006f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = Palette.withAlpha(0xFFFFFFFF.toInt(), if (live) 0.55f else 0.2f)
        c.drawLine(cx + dx * rStart, cy + dy * rStart, cx + dx * (rTip - R * 0.06f), cy + dy * (rTip - R * 0.06f), paint)

        // Valeur numérique dans le moyeu
        val inRed = live && f >= redZone
        textPaint.typeface = fonts.sport
        textPaint.textSkewX = -0.1f
        textPaint.textSize = R * 0.27f
        textPaint.color = when { !live -> textDim; inRed -> C.RED_BRIGHT; else -> textMain }
        c.drawText(if (live) main.roundToInt().toString() else "—", cx, cy + R * 0.065f, textPaint)
        textPaint.textSkewX = 0f
        textPaint.typeface = fonts.label
        textPaint.textSize = R * 0.075f
        textPaint.letterSpacing = 0.15f
        textPaint.color = textDim
        c.drawText(unit, cx, cy + R * 0.19f, textPaint)
        if (sub != null) {
            textPaint.typeface = fonts.sport
            textPaint.textSize = R * 0.08f
            textPaint.letterSpacing = 0.05f
            textPaint.textSkewX = -0.1f
            textPaint.color = textDim
            c.drawText(sub, cx, cy + R * 0.52f, textPaint)
            textPaint.textSkewX = 0f
        }
        textPaint.letterSpacing = 0f
    }

    // ---- Valeurs secondaires ------------------------------------------------------------

    override fun drawSecondary(
        c: Canvas, b: Box, u: Float, label: String, v: SecondaryValue, unit: String, decimals: Int,
        kind: Palette.SecondaryKind, range: ClosedFloatingPointRange<Double>,
    ) {
        val color = zoneColor(v.zone, kind)
        val padL = b.width * 0.085f
        val padR = b.width * 0.06f
        val stacked = b.width / b.height < 2.6f
        val labelSize = if (stacked) minOf(b.height * 0.14f, b.width * 0.11f) else minOf(b.height * 0.19f, b.width * 0.072f)
        val valueSize = if (stacked) minOf(b.height * 0.34f, b.width * 0.22f) else minOf(b.height * 0.4f, b.width * 0.15f)
        val barH = b.height * if (stacked) 0.1f else 0.11f
        val barTop = b.bottom - b.height * if (stacked) 0.17f else 0.24f
        val textBase = barTop - b.height * if (stacked) 0.1f else 0.13f

        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = fonts.label
        textPaint.textSize = labelSize
        textPaint.color = textDim
        textPaint.letterSpacing = 0.22f
        c.drawText(label, b.left + padL, if (stacked) b.top + b.height * 0.12f + labelSize else textBase, textPaint)
        textPaint.letterSpacing = 0f

        val txt = v.value?.let { if (decimals == 0) it.roundToInt().toString() else "%.${decimals}f".format(it) } ?: "—"
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.textSize = labelSize
        textPaint.color = textDim
        val unitW = textPaint.measureText(unit)
        c.drawText(unit, b.right - padR, textBase, textPaint)
        textPaint.typeface = fonts.sport
        textPaint.textSkewX = -0.1f
        textPaint.textSize = valueSize
        textPaint.color = if (v.value != null) (if (v.zone == Zone.NORMAL && kind == Palette.SecondaryKind.TEMPERATURE) textMain else color) else textDim
        c.drawText(txt, b.right - padR - unitW - b.width * 0.02f, textBase, textPaint)
        textPaint.textSkewX = 0f
        textPaint.textAlign = Paint.Align.CENTER

        // Barre segmentée, segments inclinés
        val left = b.left + padL
        val right = b.right - padR
        // Nombre de segments selon la largeur : jamais plus fins qu'environ 1,6 fois leur hauteur.
        val n = ((right - left) / (barH * 1.6f)).toInt().coerceIn(10, SEGMENTS)
        val gap = (right - left) * 0.012f
        val segW = ((right - left) - gap * (n - 1)) / n
        val slant = minOf(barH * 0.45f, segW * 0.3f)
        val w = segW - slant
        val fraction = v.value?.let { ((it - range.start) / (range.endInclusive - range.start)).coerceIn(0.0, 1.0) } ?: 0.0
        val lit = (fraction * n).roundToInt()
        paint.reset(); paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        for (i in 0 until n) {
            val x0 = left + i * (segW + gap)
            path.reset()
            path.moveTo(x0 + slant, barTop)
            path.lineTo(x0 + slant + w, barTop)
            path.lineTo(x0 + w, barTop + barH)
            path.lineTo(x0, barTop + barH)
            path.close()
            val on = i < lit && v.value != null
            paint.color = if (on) color else segmentOff
            if (on && i == lit - 1 && theme.glow > 0f) {
                paint.maskFilter = BlurMaskFilter(barH * 0.8f, BlurMaskFilter.Blur.NORMAL)
                paint.color = Palette.withAlpha(color, 0.7f * theme.glow)
                c.drawPath(path, paint)
                paint.maskFilter = null
                paint.color = color
            }
            c.drawPath(path, paint)
        }
    }

    // ---- Ligne d'état ------------------------------------------------------------------

    override fun drawStatus(c: Canvas, b: Box, u: Float, link: LinkStatus) {
        val (color, text) = when (link) {
            is LinkStatus.Polling -> C.GREEN to "$sourceLabel · ${if (link.fastRateHz > 0) "${link.fastRateHz.roundToInt()} Hz" else "connecté"}"
            is LinkStatus.VehicleAsleep -> C.AMBER to "$sourceLabel · véhicule en veille"
            is LinkStatus.Reconnecting -> C.RED_BRIGHT to "$sourceLabel · reconnexion (${(link.delayMs / 1000.0).roundToInt()} s)"
            is LinkStatus.Connecting -> C.AMBER to "$sourceLabel · connexion…"
            LinkStatus.Initializing, LinkStatus.Discovering -> C.AMBER to "$sourceLabel · initialisation…"
            LinkStatus.Idle -> C.GREY_DARK to "$sourceLabel · arrêté"
        }
        val r = b.height * 0.15f
        val cy = b.centerY
        paint.reset(); paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.color = color
        c.drawCircle(b.left + r, cy, r, paint)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = fonts.label
        textPaint.textSize = b.height * 0.46f
        textPaint.color = textDim
        textPaint.letterSpacing = 0.1f
        c.drawText(text.uppercase(), b.left + r * 3.4f, cy + textPaint.textSize * 0.35f, textPaint)

        // Signature discrète : RED en rouge, LINE en gris, italique.
        textPaint.typeface = fonts.sport
        textPaint.textSkewX = -0.18f
        textPaint.letterSpacing = 0.28f
        textPaint.textSize = b.height * 0.5f
        val lineW = textPaint.measureText("LINE")
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.color = Palette.withAlpha(textDim, 0.8f)
        c.drawText("LINE", b.right, cy + textPaint.textSize * 0.35f, textPaint)
        textPaint.color = Palette.withAlpha(C.RED_BRIGHT, 0.9f)
        c.drawText("RED", b.right - lineW, cy + textPaint.textSize * 0.35f, textPaint)
        textPaint.textSkewX = 0f
        textPaint.letterSpacing = 0f
        textPaint.textAlign = Paint.Align.CENTER
    }

    private companion object {
        /** Rayon du moyeu central, en fraction du rayon du cadran. */
        const val CAP = 0.30f
        const val SEGMENTS = 24
    }
}
