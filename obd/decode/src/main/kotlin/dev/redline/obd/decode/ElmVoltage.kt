package dev.redline.obd.decode

/** Décode la réponse de `ATRV` (« 12.6V », « 14.3 V »…). */
object ElmVoltage {
    private val PATTERN = Regex("""^\s*(\d{1,2}(?:\.\d{1,2})?)\s*V?\s*$""", RegexOption.IGNORE_CASE)

    fun parse(text: String): Double? = PATTERN.matchEntire(text)?.groupValues?.get(1)?.toDoubleOrNull()
}
