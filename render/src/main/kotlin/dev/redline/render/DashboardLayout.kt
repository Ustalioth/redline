package dev.redline.render

import kotlin.math.min

/** Rectangle en pixels (indépendant d'android.graphics pour les tests JVM). */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    fun contains(o: Box, eps: Float = 0.5f) = o.left >= left - eps && o.top >= top - eps && o.right <= right + eps && o.bottom <= bottom + eps
    fun intersects(o: Box) = left < o.right && o.left < right && top < o.bottom && o.top < bottom
    fun inset(d: Float) = Box(left + d, top + d, right - d, bottom - d)

    companion object {
        fun square(cx: Float, cy: Float, size: Float) = Box(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2)
    }
}

enum class LayoutMode { WIDE, LANDSCAPE, PORTRAIT }

data class DashLayout(
    val mode: LayoutMode,
    /** Puissance puis couple, carrés. */
    val gauges: List<Box>,
    /** Eau, huile, batterie. */
    val secondaries: List<Box>,
    /** Ligne d'état de la connexion. */
    val status: Box,
    /** Unité de base pour les tailles de texte et traits (≈ 1 % de la petite dimension). */
    val unit: Float,
)

/**
 * Mise en page proportionnelle dans la zone **stable** (contenu important).
 * Aucune taille en pixels codée en dur : 800×480, 1920×720 et téléphones sont gérés.
 */
object DashboardLayoutEngine {

    fun compute(stable: Box): DashLayout {
        val w = stable.width
        val h = stable.height
        val unit = min(w, h) / 100f
        val pad = 3 * unit
        val statusH = 6 * unit
        val status = Box(stable.left + pad, stable.top + pad * 0.5f, stable.right - pad, stable.top + pad * 0.5f + statusH)
        val content = Box(stable.left + pad, status.bottom + unit, stable.right - pad, stable.bottom - pad)
        val aspect = w / h
        return when {
            aspect >= 2.0f -> wide(content, unit, status)
            aspect >= 1.15f -> landscape(content, unit, status)
            else -> portrait(content, unit, status)
        }
    }

    private fun wide(c: Box, unit: Float, status: Box): DashLayout {
        val gap = 2 * unit
        val sideW = c.width * 0.24f
        val gaugeArea = Box(c.left, c.top, c.right - sideW - gap, c.bottom)
        val size = min(gaugeArea.height, (gaugeArea.width - gap) / 2)
        val cy = gaugeArea.centerY
        val step = gaugeArea.width / 4
        val gauges = listOf(
            Box.square(gaugeArea.left + step, cy, size),
            Box.square(gaugeArea.left + 3 * step, cy, size),
        )
        val col = Box(c.right - sideW, c.top, c.right, c.bottom)
        return DashLayout(LayoutMode.WIDE, gauges, column(col, gap, maxItemH = 16 * unit * 1.6f), status, unit)
    }

    private fun landscape(c: Box, unit: Float, status: Box): DashLayout {
        val gap = 2 * unit
        val rowH = c.height * 0.2f
        val gaugeArea = Box(c.left, c.top, c.right, c.bottom - rowH - gap)
        val size = min(gaugeArea.height, (gaugeArea.width - gap) / 2)
        val cy = gaugeArea.centerY
        val half = gaugeArea.width / 2
        val gauges = listOf(
            Box.square(gaugeArea.left + half - gap / 2 - size / 2, cy, size),
            Box.square(gaugeArea.left + half + gap / 2 + size / 2, cy, size),
        )
        // La rangée secondaire s'aligne sur la largeur occupée par les jauges.
        val row = Box(gauges[0].left, c.bottom - rowH, gauges[1].right, c.bottom)
        return DashLayout(LayoutMode.LANDSCAPE, gauges, row(row, gap), status, unit)
    }

    private fun portrait(c: Box, unit: Float, status: Box): DashLayout {
        val gap = 3 * unit
        val rowH = min(c.height * 0.12f, c.width * 0.22f)
        val gaugeArea = Box(c.left, c.top, c.right, c.bottom - rowH - gap)
        val size = min(gaugeArea.width, (gaugeArea.height - gap) / 2)
        val cx = gaugeArea.centerX
        val totalH = size * 2 + gap
        val top = gaugeArea.centerY - totalH / 2
        val gauges = listOf(
            Box.square(cx, top + size / 2, size),
            Box.square(cx, top + size + gap + size / 2, size),
        )
        val row = Box(c.left, c.bottom - rowH, c.right, c.bottom)
        return DashLayout(LayoutMode.PORTRAIT, gauges, row(row, gap), status, unit)
    }

    private fun row(r: Box, gap: Float): List<Box> {
        val w = (r.width - 2 * gap) / 3
        return (0..2).map { i -> Box(r.left + i * (w + gap), r.top, r.left + i * (w + gap) + w, r.bottom) }
    }

    private fun column(c: Box, gap: Float, maxItemH: Float): List<Box> {
        val h = min((c.height - 2 * gap) / 3, maxItemH)
        val top = c.centerY - (3 * h + 2 * gap) / 2
        return (0..2).map { i -> Box(c.left, top + i * (h + gap), c.right, top + i * (h + gap) + h) }
    }
}

/** Graduations « rondes » pour une échelle 0..max. */
object ScaleTicks {
    data class Ticks(val major: Double, val minor: Double, val labelEvery: Int)

    fun forMax(max: Double): Ticks {
        val candidates = listOf(5.0, 10.0, 20.0, 25.0, 50.0, 100.0, 200.0, 250.0, 500.0, 1000.0)
        val major = candidates.firstOrNull { max / it <= 12 } ?: candidates.last()
        val count = (max / major).toInt()
        return Ticks(major, major / 5, if (count > 8) 2 else 1)
    }
}
