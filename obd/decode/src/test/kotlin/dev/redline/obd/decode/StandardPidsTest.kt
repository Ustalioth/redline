package dev.redline.obd.decode

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StandardPidsTest {
    @Test fun `masque 0100 typique`() {
        // BE 3E B8 11 : exemple classique de la documentation
        val pids = StandardPids.decodeSupportBitmap(0x00, Hex.decode("BE3EB811"))
        assertEquals(
            setOf(0x01, 0x03, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x11, 0x13, 0x14, 0x15, 0x1C, 0x20),
            pids,
        )
    }

    @Test fun `masque 0160 avec couple`() {
        // bits 0x62 et 0x63 -> octet A = 0b0110_0000
        val pids = StandardPids.decodeSupportBitmap(0x60, Hex.decode("60000000"))
        assertEquals(setOf(0x62, 0x63), pids)
    }

    @Test fun `masque vide`() = assertTrue(StandardPids.decodeSupportBitmap(0x40, Hex.decode("00000000")).isEmpty())

    @Test fun `reponse simple`() {
        val m = StandardPids.splitMode01(Hex.decode("410C1AF8"))
        assertEquals(setOf(0x0C), m.keys)
        assertContentEquals(Hex.decode("1AF8"), m[0x0C])
    }

    @Test fun `reponse multi PID`() {
        val m = StandardPids.splitMode01(Hex.decode("41 0C 1AF8 62 8C 63 01F4"))
        assertEquals(listOf(0x0C, 0x62, 0x63), m.keys.toList())
        assertContentEquals(Hex.decode("8C"), m[0x62])
        assertContentEquals(Hex.decode("01F4"), m[0x63])
    }

    @Test fun `reponse tronquee ou invalide`() {
        assertFailsWith<IllegalArgumentException> { StandardPids.splitMode01(Hex.decode("410C1A")) }
        assertFailsWith<IllegalArgumentException> { StandardPids.splitMode01(Hex.decode("620C1AF8")) }
        assertFailsWith<IllegalArgumentException> { StandardPids.splitMode01(Hex.decode("41")) }
    }

    @Test fun `PID de longueur inconnue seul accepte`() {
        val m = StandardPids.splitMode01(Hex.decode("41A6000102030405"))
        assertEquals(6, m[0xA6]!!.size)
    }
}
