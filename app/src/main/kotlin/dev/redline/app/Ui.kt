package dev.redline.app

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Petites briques d'interface (écrans utilitaires construits en code, thème sombre). */
object Ui {
    const val BG = 0xFF0B0F15.toInt()
    const val ACCENT = 0xFF00E5FF.toInt()
    const val DIM = 0xFF8A96A6.toInt()
    const val ERROR = 0xFFFF5252.toInt()

    fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Page défilante respectant les barres système ; renvoie le conteneur vertical. */
    fun Activity.page(): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(24)) }
        val scroll = ScrollView(this).apply { addView(root); setBackgroundColor(BG) }
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, wi ->
            val i = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(i.left, i.top, i.right, i.bottom); wi
        }
        return root
    }

    fun Context.text(s: String, sp: Float = 15f, bold: Boolean = false, dim: Boolean = false, mono: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(if (dim) DIM else Color.WHITE)
        if (mono) typeface = Typeface.MONOSPACE
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
        setTextIsSelectable(mono)
    }

    fun Context.section(s: String) = text(s.uppercase(), 13f, bold = true).apply {
        setTextColor(ACCENT); letterSpacing = 0.1f; setPadding(0, dp(22), 0, dp(4))
    }

    fun Context.button(s: String, onClick: () -> Unit) = Button(this).apply { text = s; isAllCaps = false; setOnClickListener { onClick() } }

    fun Context.field(hint: String, value: String = "", numeric: Boolean = false, mono: Boolean = false) = EditText(this).apply {
        this.hint = hint
        setText(value)
        setTextColor(Color.WHITE)
        setHintTextColor(DIM)
        isSingleLine = true
        inputType = if (numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        if (mono) typeface = Typeface.MONOSPACE
    }

    fun Context.row(vararg views: View, weights: List<Float>? = null) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weights?.get(i) ?: 1f))
        }
    }

    /** Champ numérique avec libellé à gauche. */
    fun Context.numberRow(label: String, value: Double): Pair<View, EditText> {
        val f = field("", fmt(value), numeric = true)
        return row(text(label, 15f), f, weights = listOf(1.4f, 1f)) to f
    }

    fun fmt(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else v.toString()
}
