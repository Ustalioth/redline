package dev.redline.obd.decode

/** Connaissances SAE J1979 (mode 01) nécessaires au décodage. */
object StandardPids {

    /** PID de découverte : chacun renvoie un masque de 32 bits pour les 32 PID suivants. */
    val SUPPORT_PIDS = listOf(0x00, 0x20, 0x40, 0x60, 0x80, 0xA0, 0xC0)

    /**
     * Nombre d'octets de données par PID (mode 01), pour découper une réponse multi-PID.
     * Seuls les PID dont la longueur est certaine sont listés.
     */
    private val DATA_LENGTH: Map<Int, Int> = buildMap {
        SUPPORT_PIDS.forEach { put(it, 4) }
        put(0x01, 4); put(0x02, 2); put(0x03, 2)
        for (p in 0x04..0x0B) put(p, 1)
        put(0x0C, 2); put(0x0D, 1); put(0x0E, 1); put(0x0F, 1); put(0x10, 2); put(0x11, 1)
        put(0x12, 1); put(0x13, 1)
        for (p in 0x14..0x1B) put(p, 2)
        put(0x1C, 1); put(0x1D, 1); put(0x1E, 1); put(0x1F, 2)
        put(0x21, 2); put(0x22, 2); put(0x23, 2)
        for (p in 0x24..0x2B) put(p, 4)
        for (p in 0x2C..0x30) put(p, 1)
        put(0x31, 2); put(0x32, 2); put(0x33, 1)
        for (p in 0x34..0x3B) put(p, 4)
        for (p in 0x3C..0x3F) put(p, 2)
        put(0x41, 4); put(0x42, 2); put(0x43, 2); put(0x44, 2)
        for (p in 0x45..0x4C) put(p, 1)
        put(0x4D, 2); put(0x4E, 2); put(0x4F, 4); put(0x50, 4)
        put(0x51, 1); put(0x52, 1); put(0x53, 2); put(0x54, 2)
        for (p in 0x55..0x58) put(p, 2)
        put(0x59, 2); put(0x5A, 1); put(0x5B, 1); put(0x5C, 1); put(0x5D, 2); put(0x5E, 2)
        put(0x5F, 1); put(0x61, 1); put(0x62, 1); put(0x63, 2); put(0x64, 5)
    }

    fun dataLength(pid: Int): Int? = DATA_LENGTH[pid]

    /**
     * Décode le masque renvoyé par un PID de support (`0100`, `0120`…).
     * Le bit de poids fort de A correspond à `base + 1`.
     */
    fun decodeSupportBitmap(base: Int, data: ByteArray): Set<Int> {
        require(data.size >= 4) { "Masque de support incomplet (${data.size} octets)" }
        val mask = (data.u(0).toLong() shl 24) or (data.u(1).toLong() shl 16) or
            (data.u(2).toLong() shl 8) or data.u(3).toLong()
        return (0 until 32).filter { bit -> mask and (1L shl (31 - bit)) != 0L }.map { base + it + 1 }.toSet()
    }

    /**
     * Découpe une réponse mode 01 (`41 pid data [pid data]…`) en données par PID.
     * Accepte une réponse simple ou multi-PID. Lève une exception si la réponse est
     * incohérente ou contient un PID de longueur inconnue (sauf s'il est le seul).
     */
    fun splitMode01(payload: ByteArray): Map<Int, ByteArray> {
        require(payload.isNotEmpty() && payload.u(0) == 0x41) { "Réponse mode 01 attendue (0x41)" }
        require(payload.size >= 2) { "Réponse mode 01 sans PID" }
        val out = LinkedHashMap<Int, ByteArray>()
        var i = 1
        while (i < payload.size) {
            val pid = payload.u(i)
            val remaining = payload.size - i - 1
            val len = dataLength(pid) ?: if (i == 1) remaining
            else throw IllegalArgumentException("Longueur inconnue pour le PID %02X".format(pid))
            require(len <= remaining) { "Réponse tronquée pour le PID %02X".format(pid) }
            out[pid] = payload.copyOfRange(i + 1, i + 1 + len)
            i += 1 + len
        }
        return out
    }
}
