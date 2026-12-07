package dev.redline.render

import dev.redline.telemetry.Zone

/** Couleurs ARGB (Int) et interpolations, sans dépendance Android : testable sur la JVM. */
object Palette {
    const val CYAN = 0xFF00E5FF.toInt()
    const val TEAL = 0xFF1DE9B6.toInt()
    const val ORANGE = 0xFFFF9100.toInt()
    const val RED = 0xFFFF1744.toInt()
    const val BLUE = 0xFF2979FF.toInt()
    const val GREEN = 0xFF00E676.toInt()
    const val NEUTRAL = 0xFFB0BEC5.toInt()
    const val GREY = 0xFF546E7A.toInt()

    /** Points de passage de la couleur de charge : cyan → (cyan) → orange → rouge. */
    private val LOAD_STOPS = listOf(0.0 to CYAN, 0.55 to CYAN, 0.8 to ORANGE, 1.0 to RED)

    /** Couleur de l'arc pour une fraction d'échelle 0..1. */
    fun loadColor(fraction: Double): Int {
        val f = fraction.coerceIn(0.0, 1.0)
        val i = LOAD_STOPS.indexOfFirst { it.first >= f }.coerceAtLeast(1)
        val (f0, c0) = LOAD_STOPS[i - 1]
        val (f1, c1) = LOAD_STOPS[i]
        return lerp(c0, c1, ((f - f0) / (f1 - f0)).toFloat())
    }

    enum class SecondaryKind { TEMPERATURE, BATTERY }

    fun zoneColor(zone: Zone, kind: SecondaryKind): Int = when (zone) {
        Zone.UNKNOWN -> GREY
        Zone.COLD -> BLUE
        Zone.NORMAL -> if (kind == SecondaryKind.TEMPERATURE) GREEN else NEUTRAL
        Zone.GOOD -> GREEN
        Zone.WARNING -> ORANGE
        Zone.CRITICAL -> RED
    }

    fun lerp(a: Int, b: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        fun ch(shift: Int) = (((a ushr shift) and 0xFF) + (((b ushr shift) and 0xFF) - ((a ushr shift) and 0xFF)) * u).toInt()
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    fun withAlpha(color: Int, alpha: Float): Int =
        (((alpha.coerceIn(0f, 1f) * 255).toInt()) shl 24) or (color and 0x00FFFFFF)
}

/** Thème jour/nuit. Les deux restent sombres (tableau de bord) ; le jour gagne en contraste. */
data class DashTheme(
    val name: String,
    val backgroundTop: Int,
    val backgroundBottom: Int,
    val track: Int,
    val tickMinor: Int,
    val tickMajor: Int,
    val scaleLabel: Int,
    val text: Int,
    val textDim: Int,
    val peak: Int,
    /** Intensité des lueurs (0 = aucune). */
    val glow: Float,
    /** Thème de nuit (le style Sport en déduit sa propre palette). */
    val night: Boolean,
) {
    companion object {
        val NIGHT = DashTheme(
            name = "nuit",
            backgroundTop = 0xFF0B0F15.toInt(),
            backgroundBottom = 0xFF020304.toInt(),
            track = 0xFF161B23.toInt(),
            tickMinor = 0xFF323A46.toInt(),
            tickMajor = 0xFF6B7787.toInt(),
            scaleLabel = 0xFF5C6878.toInt(),
            text = 0xFFE6EDF5.toInt(),
            textDim = 0xFF6F7B8A.toInt(),
            peak = 0xFFFFFFFF.toInt(),
            glow = 1f,
            night = true,
        )
        val DAY = DashTheme(
            name = "jour",
            backgroundTop = 0xFF151A21.toInt(),
            backgroundBottom = 0xFF0A0D11.toInt(),
            track = 0xFF262D37.toInt(),
            tickMinor = 0xFF56606E.toInt(),
            tickMajor = 0xFFA4AFBD.toInt(),
            scaleLabel = 0xFF98A4B3.toInt(),
            text = 0xFFFFFFFF.toInt(),
            textDim = 0xFF9AA6B5.toInt(),
            peak = 0xFFFFFFFF.toInt(),
            glow = 0.45f,
            night = false,
        )
    }
}
