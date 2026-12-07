package dev.redline.render

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat

/** Polices du tableau de bord (Orbitron pour les chiffres, Rajdhani pour les libellés, OFL). */
data class DashFonts(
    val digits: Typeface,
    val digitsMedium: Typeface,
    val label: Typeface,
    /** Rajdhani Bold : chiffres et graduations du style Sport. */
    val sport: Typeface = label,
) {
    companion object {
        fun load(context: Context): DashFonts {
            fun font(id: Int, fallback: Typeface) = runCatching { ResourcesCompat.getFont(context, id) }.getOrNull() ?: fallback
            return DashFonts(
                digits = font(R.font.orbitron_bold, Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)),
                digitsMedium = font(R.font.orbitron_medium, Typeface.MONOSPACE),
                label = font(R.font.rajdhani_semibold, Typeface.create("sans-serif-condensed", Typeface.BOLD)),
                sport = font(R.font.rajdhani_bold, Typeface.create("sans-serif-condensed", Typeface.BOLD)),
            )
        }

        val SYSTEM = DashFonts(
            Typeface.create(Typeface.MONOSPACE, Typeface.BOLD),
            Typeface.MONOSPACE,
            Typeface.create("sans-serif-condensed", Typeface.BOLD),
        )
    }
}
