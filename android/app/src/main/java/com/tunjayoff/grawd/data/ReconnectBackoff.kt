package com.tunjayoff.grawd.data

/** Waits longer after every failed attempt, so that a switched-off workstation does not cost battery all night. */
internal class ReconnectBackoff {
    private var attempt = 0

    @Synchronized
    fun nextDelayMs(isForeground: Boolean): Long {
        val first = if (isForeground) FOREGROUND_FIRST_MS else BACKGROUND_FIRST_MS
        val longest = if (isForeground) FOREGROUND_LONGEST_MS else BACKGROUND_LONGEST_MS
        val delay = (first shl attempt).coerceAtMost(longest)
        if (attempt < MAX_DOUBLINGS) attempt++
        return delay
    }

    @Synchronized
    fun reset() {
        attempt = 0
    }

    companion object {
        const val FOREGROUND_FIRST_MS = 1_500L
        const val FOREGROUND_LONGEST_MS = 30_000L
        const val BACKGROUND_FIRST_MS = 15_000L
        const val BACKGROUND_LONGEST_MS = 5 * 60_000L
        private const val MAX_DOUBLINGS = 10
    }
}
