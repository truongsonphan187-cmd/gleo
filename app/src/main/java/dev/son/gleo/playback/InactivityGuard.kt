// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.playback

/**
 * Ultra-lightweight monotonic inactivity tracker ("Still listening?" auto-pause).
 *
 * Accumulates active continuous playback time using a monotonic clock ([elapsedMs])
 * while [isPlaying] and [enabled] are true. Any real user interaction (touching the app,
 * pressing Play/Next/Prev/Seek, or headphone/lockscreen controls) resets the counter to zero.
 * Automatic track transitions do NOT reset it.
 */
class InactivityGuard(
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    private var accumulatedMs: Long = 0L
    private var lastTickMs: Long? = null

    val elapsedContinuousMs: Long get() = accumulatedMs

    fun noteUserActivity(nowElapsedMs: Long) {
        accumulatedMs = 0L
        lastTickMs = nowElapsedMs
    }

    fun onPlaybackStopped() {
        lastTickMs = null
    }

    /**
     * Advances the inactivity clock while playing. Returns true once [timeoutMs] of
     * uninterrupted playback without user interaction has elapsed (and resets cleanly).
     */
    fun onPlayingTick(nowElapsedMs: Long, enabled: Boolean, sleepTimerActive: Boolean): Boolean {
        if (!enabled || sleepTimerActive) {
            accumulatedMs = 0L
            lastTickMs = nowElapsedMs
            return false
        }
        val prev = lastTickMs
        lastTickMs = nowElapsedMs
        if (prev == null) return false
        val delta = (nowElapsedMs - prev).coerceIn(0L, MAX_SINGLE_TICK_MS)
        accumulatedMs += delta
        if (accumulatedMs >= timeoutMs) {
            accumulatedMs = 0L
            lastTickMs = null
            return true
        }
        return false
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 60L * 60L * 1000L // 1 hour continuous playback
        private const val MAX_SINGLE_TICK_MS: Long = 60_000L
    }
}
