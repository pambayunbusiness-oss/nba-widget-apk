package com.pambayun.nbawidget.ui

import android.os.SystemClock

/**
 * Drops a second open of the same match detail while the first instance is still alive,
 * and ignores a repeated tap that lands before that instance is created.
 */
object MatchDetailLaunchGuard {
    private const val TAP_WINDOW_MS = 700L

    private val alive = HashSet<String>()
    private var lastKey: String = ""
    private var lastTapAt: Long = 0L

    @Synchronized
    fun acceptLaunch(key: String): Boolean {
        if (key.isBlank()) return true
        val now = SystemClock.elapsedRealtime()
        if (key == lastKey && now - lastTapAt < TAP_WINDOW_MS) return false
        if (key in alive) return false
        lastKey = key
        lastTapAt = now
        alive.add(key)
        return true
    }

    @Synchronized
    fun release(key: String) {
        if (key.isBlank()) return
        alive.remove(key)
        if (lastKey == key) {
            lastKey = ""
            lastTapAt = 0L
        }
    }
}
