package dev.redline.telemetry

/** Horloge monotone en millisecondes (injectable pour les tests en temps virtuel). */
fun interface Clock {
    fun nowMs(): Long

    companion object {
        val SYSTEM = Clock { System.nanoTime() / 1_000_000 }
    }
}
