package dev.redline.render

import dev.redline.telemetry.Zone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LayoutTest {

    private fun check(stable: Box, expected: LayoutMode) {
        val l = DashboardLayoutEngine.compute(stable)
        assertEquals(expected, l.mode, "$stable")
        val all = l.gauges + l.secondaries + l.status
        all.forEach { assertTrue(stable.contains(it), "$it hors de la zone stable $stable") }
        l.gauges.forEach { assertEquals(it.width, it.height, 0.01f) }
        for (i in all.indices) for (j in i + 1 until all.size) assertTrue(!all[i].intersects(all[j]), "${all[i]} chevauche ${all[j]}")
        // Les jauges principales occupent une part importante de l'écran.
        val gaugeArea = l.gauges.sumOf { (it.width * it.height).toDouble() }
        assertTrue(gaugeArea / (stable.width * stable.height) > 0.25, "jauges trop petites dans $stable")
    }

    @Test fun `ecrans de voiture`() {
        check(Box(0f, 0f, 800f, 480f), LayoutMode.LANDSCAPE)
        check(Box(0f, 0f, 1280f, 720f), LayoutMode.LANDSCAPE)
        check(Box(0f, 0f, 1920f, 720f), LayoutMode.WIDE)
        check(Box(0f, 0f, 1800f, 720f), LayoutMode.WIDE)
        check(Box(0f, 0f, 1280f, 640f), LayoutMode.WIDE)
        check(Box(0f, 0f, 1024f, 600f), LayoutMode.LANDSCAPE)
        check(Box(0f, 0f, 2560f, 720f), LayoutMode.WIDE)
        check(Box(0f, 60f, 800f, 480f), LayoutMode.LANDSCAPE) // zone stable décalée
    }

    @Test fun telephones() {
        check(Box(0f, 120f, 1080f, 2300f), LayoutMode.PORTRAIT)
        check(Box(120f, 0f, 2280f, 1080f), LayoutMode.WIDE)
        check(Box(0f, 0f, 1000f, 1000f), LayoutMode.PORTRAIT)
    }

    @Test fun graduations() {
        assertEquals(ScaleTicks.Ticks(20.0, 4.0, 2), ScaleTicks.forMax(220.0))
        assertEquals(ScaleTicks.Ticks(50.0, 10.0, 2), ScaleTicks.forMax(450.0))
        assertEquals(ScaleTicks.Ticks(50.0, 10.0, 1), ScaleTicks.forMax(400.0))
        assertEquals(ScaleTicks.Ticks(50.0, 10.0, 2), ScaleTicks.forMax(600.0))
    }

    @Test fun `couleur de charge`() {
        assertEquals(Palette.CYAN, Palette.loadColor(0.0))
        assertEquals(Palette.CYAN, Palette.loadColor(0.5))
        assertEquals(Palette.ORANGE, Palette.loadColor(0.8))
        assertEquals(Palette.RED, Palette.loadColor(1.0))
        assertEquals(Palette.RED, Palette.loadColor(2.0))
        val mid = Palette.loadColor(0.9)
        assertTrue(mid != Palette.ORANGE && mid != Palette.RED)
    }

    @Test fun `couleurs de zone`() {
        assertEquals(Palette.GREEN, Palette.zoneColor(Zone.NORMAL, Palette.SecondaryKind.TEMPERATURE))
        assertEquals(Palette.NEUTRAL, Palette.zoneColor(Zone.NORMAL, Palette.SecondaryKind.BATTERY))
        assertEquals(Palette.BLUE, Palette.zoneColor(Zone.COLD, Palette.SecondaryKind.TEMPERATURE))
        assertEquals(Palette.RED, Palette.zoneColor(Zone.CRITICAL, Palette.SecondaryKind.BATTERY))
    }
}
