package com.cinta.app.vault

data class LockoutResult(val failures: Int, val blockedUntil: Long)

object VaultLockout {
    const val THRESHOLD = 3
    const val BASE_DELAY_MS = 30_000L
    const val MAX_DELAY_MS = 15 * 60_000L

    /** Espera creciente: 30 s desde el tercer fallo, duplicándose hasta 15 minutos. */
    fun delayFor(failures: Int): Long {
        if (failures < THRESHOLD) return 0
        val steps = (failures - THRESHOLD).coerceIn(0, 20)
        return minOf(MAX_DELAY_MS, BASE_DELAY_MS shl steps)
    }

    fun recordFailure(previousFailures: Int, now: Long): LockoutResult {
        val failures = previousFailures.coerceAtLeast(0) + 1
        val delay = delayFor(failures)
        return LockoutResult(failures, if (delay > 0) now + delay else 0L)
    }

    fun remaining(blockedUntil: Long, now: Long): Long =
        (blockedUntil - now).coerceAtLeast(0L)
}
