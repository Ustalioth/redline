package dev.redline.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Aperçu de l'icône adaptative (masque rond et carré arrondi) dans app/build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class IconPreviewTest {
    @Test fun apercu() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val size = 432
        val out = Bitmap.createBitmap(size * 3 + 80, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(0xFF2B2F36.toInt())
        val shapes = listOf<(Path) -> Unit>(
            { it.addCircle(size / 2f, size / 2f, size / 2f, Path.Direction.CW) },
            { it.addRoundRect(0f, 0f, size.toFloat(), size.toFloat(), size * 0.22f, size * 0.22f, Path.Direction.CW) },
        )
        val icons = listOf(R.drawable.ic_launcher_foreground, R.drawable.ic_launcher_foreground, R.drawable.ic_launcher_monochrome)
        icons.forEachIndexed { i, res ->
            c.save()
            c.translate(i * (size + 40f), 0f)
            val p = Path().also { shapes[if (i == 1) 1 else 0](it) }
            c.clipPath(p)
            c.drawColor(if (i == 2) 0xFF3A4A5C.toInt() else ContextCompat.getColor(ctx, R.color.ic_launcher_background))
            // L'icône adaptative fait 108 dp dont 72 visibles : on agrandit d'un facteur 1,5 centré.
            val d = ContextCompat.getDrawable(ctx, res)!!
            val full = (size * 1.5f).toInt()
            d.setBounds(-(full - size) / 2, -(full - size) / 2, size + (full - size) / 2, size + (full - size) / 2)
            if (i == 2) d.setTint(0xFFD6E4FF.toInt())
            d.draw(c)
            c.restore()
        }
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "icon.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Paint() // garde l'import
    }
}
