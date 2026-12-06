package dev.redline.telemetry

/** Valeur horodatée d'un signal. */
data class Sample(val value: Double, val timeMs: Long)

/** Dernières valeurs connues, par identifiant de signal (`rpm`, `torque`…). */
data class VehicleData(val samples: Map<String, Sample> = emptyMap()) {
    operator fun get(id: String): Sample? = samples[id]
    fun value(id: String): Double? = samples[id]?.value

    fun with(id: String, sample: Sample) = VehicleData(samples + (id to sample))
}

/** État de la liaison avec le dongle et le véhicule. */
sealed interface LinkStatus {
    data object Idle : LinkStatus
    data class Connecting(val transport: String) : LinkStatus
    data object Initializing : LinkStatus
    data object Discovering : LinkStatus
    data class Polling(val elmVersion: String, val protocol: String, val fastRateHz: Double = 0.0) : LinkStatus
    /** Dongle connecté mais véhicule muet : contact coupé. */
    data class VehicleAsleep(val voltage: Double?) : LinkStatus
    data class Reconnecting(val attempt: Int, val delayMs: Long, val reason: String) : LinkStatus
}
