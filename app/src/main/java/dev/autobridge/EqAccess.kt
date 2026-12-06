package dev.autobridge

import kotlin.math.abs

/** Full EQ editing unlocks at a complete stop and stays unlocked until speed exceeds 35 mph. */
internal class EqAccess {
    @Volatile var unlocked = false
        private set

    fun update(speedMs: Float?) {
        unlocked = when {
            speedMs == null || !speedMs.isFinite() -> false
            abs(speedMs) < STOPPED_MS -> true // sensor noise at a standstill still counts as stopped
            abs(speedMs) > LOCK_SPEED_MS -> false
            else -> unlocked
        }
    }

    companion object {
        const val LOCK_SPEED_MS = 35f * 0.44704f
        const val STOPPED_MS = 0.1f
    }
}
