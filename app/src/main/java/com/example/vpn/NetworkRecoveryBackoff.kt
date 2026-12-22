package com.example.vpn

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Bounded exponential backoff for Android ConnectivityManager network-change recovery.
 * Prevents duplicate overlapping restart operations and endless restart loops.
 */
class NetworkRecoveryBackoff(
    private val initialDelayMs: Long = 1_000L,
    private val maxDelayMs: Long = 30_000L,
    val maxAttempts: Int = 5,
) {
    private var attemptCount = 0
    private val recoveryInProgress = AtomicBoolean(false)

    val attempts: Int
        get() = attemptCount

    fun tryBeginRecovery(): Boolean = recoveryInProgress.compareAndSet(false, true)

    fun endRecovery() {
        recoveryInProgress.set(false)
    }

    fun nextDelayMs(): Long? {
        if (attemptCount >= maxAttempts) return null
        val shift = attemptCount.coerceAtMost(10)
        val raw = initialDelayMs * (1L shl shift)
        attemptCount++
        return min(raw, maxDelayMs)
    }

    fun reset() {
        attemptCount = 0
        recoveryInProgress.set(false)
    }
}
