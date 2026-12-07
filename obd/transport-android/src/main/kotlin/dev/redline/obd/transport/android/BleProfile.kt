package dev.redline.obd.transport.android

import java.util.UUID

/** Service et caractéristiques GATT utilisés pour dialoguer avec l'ELM327 en BLE. */
data class BleProfile(val service: UUID, val notify: UUID, val write: UUID)

/** Description indépendante d'Android d'une caractéristique (pour la sélection et les tests). */
data class GattCharInfo(
    val uuid: UUID,
    val canNotify: Boolean = false,
    val canIndicate: Boolean = false,
    val canWrite: Boolean = false,
    val canWriteNoResponse: Boolean = false,
) {
    val readable get() = canNotify || canIndicate
    val writable get() = canWrite || canWriteNoResponse
}

data class GattServiceInfo(val uuid: UUID, val characteristics: List<GattCharInfo>)

/**
 * Choix du profil GATT : d'abord une surcharge explicite, puis les profils connus des
 * dongles ELM327 BLE, enfin le premier service non standard qui expose une caractéristique
 * de notification et une d'écriture.
 */
object BleProfileSelector {

    fun uuid16(short: Int): UUID = UUID.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(short))

    val KNOWN = listOf(
        BleProfile(uuid16(0xFFF0), uuid16(0xFFF1), uuid16(0xFFF2)), // nombreux ELM327 BLE
        BleProfile(uuid16(0x18F0), uuid16(0x2AF0), uuid16(0x2AF1)), // Vgate vLinker / iCar (selon versions)
        BleProfile(uuid16(0xFFE0), uuid16(0xFFE1), uuid16(0xFFE1)), // modules type HM-10
        BleProfile(
            UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2"),
            UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"),
            UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"),
        ),
    )

    /** Services standard Bluetooth SIG à ignorer (Generic Access, Device Information…). */
    private val STANDARD = setOf(0x1800, 0x1801, 0x180A, 0x180F, 0x1805, 0x1804).map(::uuid16).toSet()

    fun select(services: List<GattServiceInfo>, override: BleProfile? = null): BleProfile? {
        fun find(p: BleProfile): BleProfile? {
            val s = services.firstOrNull { it.uuid == p.service } ?: return null
            val n = s.characteristics.firstOrNull { it.uuid == p.notify && it.readable } ?: return null
            val w = s.characteristics.firstOrNull { it.uuid == p.write && it.writable } ?: return null
            return BleProfile(s.uuid, n.uuid, w.uuid)
        }
        override?.let { return find(it) }
        KNOWN.firstNotNullOfOrNull(::find)?.let { return it }
        return services.filter { it.uuid !in STANDARD }.firstNotNullOfOrNull { s ->
            val n = s.characteristics.firstOrNull { it.canNotify } ?: s.characteristics.firstOrNull { it.canIndicate }
            // Préférer une caractéristique d'écriture distincte, sinon la même (notify + write).
            val w = s.characteristics.firstOrNull { it.writable && it.uuid != n?.uuid } ?: s.characteristics.firstOrNull { it.writable }
            if (n != null && w != null) BleProfile(s.uuid, n.uuid, w.uuid) else null
        }
    }

    /** Découpe une commande selon la taille utile d'un paquet ATT (MTU − 3). */
    fun chunks(bytes: ByteArray, mtu: Int): List<ByteArray> {
        val size = (mtu - 3).coerceAtLeast(20)
        return (bytes.indices step size).map { bytes.copyOfRange(it, minOf(it + size, bytes.size)) }
    }
}
