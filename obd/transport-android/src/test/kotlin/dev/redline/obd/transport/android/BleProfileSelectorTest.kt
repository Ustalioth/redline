package dev.redline.obd.transport.android

import dev.redline.obd.transport.android.BleProfileSelector.uuid16
import org.junit.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BleProfileSelectorTest {

    private val gap = GattServiceInfo(uuid16(0x1800), listOf(GattCharInfo(uuid16(0x2A00))))
    private val deviceInfo = GattServiceInfo(uuid16(0x180A), listOf(GattCharInfo(uuid16(0x2A29), canNotify = true, canWrite = true)))

    @Test fun `profil connu FFF0`() {
        val s = GattServiceInfo(uuid16(0xFFF0), listOf(
            GattCharInfo(uuid16(0xFFF1), canNotify = true),
            GattCharInfo(uuid16(0xFFF2), canWrite = true, canWriteNoResponse = true),
        ))
        assertEquals(BleProfile(uuid16(0xFFF0), uuid16(0xFFF1), uuid16(0xFFF2)), BleProfileSelector.select(listOf(gap, deviceInfo, s)))
    }

    @Test fun `profil connu prioritaire sur un service generique`() {
        val generic = GattServiceInfo(UUID.randomUUID(), listOf(GattCharInfo(UUID.randomUUID(), canNotify = true, canWrite = true)))
        val vgate = GattServiceInfo(uuid16(0x18F0), listOf(
            GattCharInfo(uuid16(0x2AF0), canNotify = true),
            GattCharInfo(uuid16(0x2AF1), canWriteNoResponse = true),
        ))
        assertEquals(uuid16(0x18F0), BleProfileSelector.select(listOf(generic, vgate))!!.service)
    }

    @Test fun `service generique avec caracteristique unique notify et write`() {
        val svc = UUID.fromString("12345678-0000-1000-8000-00805f9b34fb")
        val ch = UUID.randomUUID()
        val p = BleProfileSelector.select(listOf(gap, GattServiceInfo(svc, listOf(GattCharInfo(ch, canNotify = true, canWrite = true)))))
        assertEquals(BleProfile(svc, ch, ch), p)
    }

    @Test fun `indication acceptee a defaut de notification`() {
        val svc = UUID.randomUUID(); val i = UUID.randomUUID(); val w = UUID.randomUUID()
        val p = BleProfileSelector.select(listOf(GattServiceInfo(svc, listOf(GattCharInfo(i, canIndicate = true), GattCharInfo(w, canWrite = true)))))
        assertEquals(BleProfile(svc, i, w), p)
    }

    @Test fun `services standard ignores`() {
        assertNull(BleProfileSelector.select(listOf(gap, deviceInfo)))
    }

    @Test fun `surcharge explicite`() {
        val svc = UUID.randomUUID(); val n = UUID.randomUUID(); val w = UUID.randomUUID()
        val services = listOf(
            GattServiceInfo(uuid16(0xFFF0), listOf(GattCharInfo(uuid16(0xFFF1), canNotify = true), GattCharInfo(uuid16(0xFFF2), canWrite = true))),
            GattServiceInfo(svc, listOf(GattCharInfo(n, canNotify = true), GattCharInfo(w, canWrite = true))),
        )
        assertEquals(BleProfile(svc, n, w), BleProfileSelector.select(services, BleProfile(svc, n, w)))
        // Surcharge introuvable : pas de repli silencieux.
        assertNull(BleProfileSelector.select(services, BleProfile(UUID.randomUUID(), n, w)))
    }

    @Test fun decoupage() {
        val bytes = ByteArray(45) { it.toByte() }
        assertEquals(listOf(20, 20, 5), BleProfileSelector.chunks(bytes, 23).map { it.size })
        assertEquals(listOf(45), BleProfileSelector.chunks(bytes, 185).map { it.size })
        assertEquals(listOf(5), BleProfileSelector.chunks("010C\r".toByteArray(), 23).map { it.size })
    }
}
