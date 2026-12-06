package dev.redline.telemetry

/** Délai de reconnexion exponentiel plafonné : 1 s, 2 s, 4 s… jusqu'à [maxMs]. */
class Backoff(private val initialMs: Long = 1_000, private val maxMs: Long = 30_000) {
    fun delayFor(attempt: Int): Long {
        if (attempt <= 0) return initialMs
        val shift = attempt.coerceAtMost(20)
        return (initialMs shl shift).coerceAtMost(maxMs)
    }
}
