package com.pambayun.nbawidget.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Serializes overlapping refreshes of the same resource so rapid Segarkan taps,
 * pull-to-refresh, and tab switches cannot run duplicate network/cache writes together.
 */
object RefreshCoordinator {
    private val mutexes = ConcurrentHashMap<String, Mutex>()

    suspend fun <T> withLock(key: String, block: suspend () -> T): T {
        val mutex = mutexes.getOrPut(key) { Mutex() }
        return mutex.withLock { block() }
    }
}
