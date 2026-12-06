package dev.redline.obd.decode

/** Utilitaires hexadécimaux tolérants aux espaces (réponses ELM avec ou sans `ATS0`). */
object Hex {
    fun decode(text: String): ByteArray {
        val clean = text.filterNot { it.isWhitespace() }
        require(clean.length % 2 == 0) { "Longueur hex impaire : '$text'" }
        require(clean.all { it.isHexDigit() }) { "Caractère non hexadécimal : '$text'" }
        return ByteArray(clean.length / 2) { i -> clean.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }

    fun encode(bytes: ByteArray, separator: String = ""): String =
        bytes.joinToString(separator) { "%02X".format(it.toInt() and 0xFF) }

    fun isHex(text: String): Boolean = text.isNotEmpty() && text.all { it.isHexDigit() }

    private fun Char.isHexDigit() = this in '0'..'9' || this in 'A'..'F' || this in 'a'..'f'
}

/** Octet non signé. */
internal fun ByteArray.u(i: Int): Int = this[i].toInt() and 0xFF
