package dev.redline.telemetry

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GaugeAnimatorTest {

    /** Simule [durationMs] à 60 fps et renvoie les positions successives. */
    private fun GaugeAnimator.run(fromMs: Long, durationMs: Long): List<Double> {
        val out = mutableListOf<Double>()
        var t = fromMs
        while (t <= fromMs + durationMs) { out += update(t); t += 16 }
        return out
    }

    @Test fun `rejoint la consigne sans depassement`() {
        val g = GaugeAnimator(scaleMax = 450.0)
        g.update(0)
        g.setTarget(400.0)
        val positions = g.run(0, 1_000)
        assertTrue(positions.max() <= 400.0 + 1e-6, "dépassement : ${positions.max()}")
        assertEquals(400.0, positions.last(), 2.0)
        // Réactif : plus de 85 % en 300 ms (filtre 80 ms + ressort).
        assertTrue(positions[300 / 16] > 340, "trop lent : ${positions[300 / 16]}")
    }

    @Test fun `mouvement monotone et fluide entre echantillons a 10 Hz`() {
        val g = GaugeAnimator(scaleMax = 450.0)
        g.update(0)
        val positions = mutableListOf<Double>()
        var t = 0L
        for (i in 1..10) {
            g.setTarget(i * 40.0) // rampe échantillonnée à 10 Hz
            repeat(6) { t += 16; positions += g.update(t) }
        }
        val steps = positions.zipWithNext { a, b -> b - a }
        assertTrue(steps.all { it >= -1e-9 }, "recul de l'aiguille")
        // Pas de marche brutale : aucun saut > 15 % de la consigne finale en une image.
        assertTrue(steps.max() < 0.15 * 400, "à-coup de ${steps.max()}")
    }

    @Test fun `ne descend jamais sous zero`() {
        val g = GaugeAnimator(scaleMax = 220.0)
        g.update(0)
        g.setTarget(200.0); g.run(0, 500)
        g.setTarget(0.0)
        assertTrue(g.run(516, 2_000).all { it >= 0.0 })
    }

    @Test fun `peak hold puis retombee douce`() {
        val g = GaugeAnimator(scaleMax = 220.0, peakHoldMs = 3_000, peakDecayPerSec = 0.25)
        g.update(0)
        g.setTarget(180.0); g.run(0, 1_000)
        val peak = g.peak
        assertEquals(180.0, peak, 2.0)
        g.setTarget(40.0)
        g.run(1_016, 2_500) // jusqu'à ~3,5 s : encore dans les 3 s de maintien après le pic
        assertEquals(peak, g.peak, 1e-6, "le pic doit être maintenu")
        g.run(3_532, 1_000) // retombée à 0,25 × 220 = 55 /s
        assertTrue(g.peak < peak - 20 && g.peak > 40.0, "pic = ${g.peak}")
        g.run(4_548, 5_000)
        assertEquals(g.value, g.peak, 1.0) // le pic rejoint l'aiguille sans passer dessous
    }

    @Test fun `image tres en retard sans explosion numerique`() {
        val g = GaugeAnimator(scaleMax = 450.0)
        g.update(0)
        g.setTarget(300.0)
        val v = g.update(10_000) // 10 s sans image
        assertTrue(abs(v - 300.0) < 50 && v <= 300.0 + 1e-6, "v = $v")
    }

    @Test fun `consigne bornee a l echelle`() {
        val g = GaugeAnimator(scaleMax = 100.0)
        g.update(0); g.setTarget(1_000.0)
        assertTrue(g.run(0, 3_000).last() <= 110.0 + 1e-6)
    }
}
