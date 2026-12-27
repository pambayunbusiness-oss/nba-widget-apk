package com.pambayun.nbawidget.data

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * Serializes overlapping refreshes of the same resource so rapid Segarkan taps,
 * pull-to-refresh, and tab switches cannot run duplicate network/cache writes together.
 *
 * Waits are bounded so a stuck widget worker cannot pin the in-app Segarkan path
 * on "Menunggu sinkronisasi..." or freeze the UI thread.
 */
object RefreshCoordinator {
    const val DEFAULT_TIMEOUT_MS = 32_000L

    private val mutexes = ConcurrentHashMap<String, Mutex>()

    suspend fun <T> withLock(
        key: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        block: suspend () -> T
    ): T {
        val mutex = mutexes.getOrPut(key) { Mutex() }
        return withTimeout(timeoutMs) {
            mutex.withLock { block() }
        }
    }

    suspend fun <T> withLockOrFallback(
        key: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        fallback: suspend () -> T,
        block: suspend () -> T
    ): T {
        return try {
            withLock(key, timeoutMs, block)
        } catch (_: TimeoutCancellationException) {
            fallback()
        }
    }
}
