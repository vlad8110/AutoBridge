package dev.autobridge

import org.junit.Assert.*
import org.junit.Test

class EqAccessTest {
    private val access = EqAccess()
    private fun mph(speed: Float) = access.update(speed * 0.44704f)

    @Test fun sensorNoiseAtAStandstillCountsAsStopped() {
        access.update(0.02f); assertTrue(access.unlocked)
        access.update(-0.05f); assertTrue(access.unlocked)
    }

    @Test fun startupRequiresACompleteStop() {
        assertFalse(access.unlocked)
        for (speed in listOf(10f, 25f, 35f, 1f)) { mph(speed); assertFalse(access.unlocked) }
        mph(0f)
        assertTrue(access.unlocked)
    }

    @Test fun fullControlsStayAvailableThrough35AfterStopping() {
        mph(0f)
        for (speed in listOf(0.1f, 10f, 25f, 35f)) { mph(speed); assertTrue(access.unlocked) }
        mph(35.01f)
        assertFalse(access.unlocked)
    }

    @Test fun slowingDownNeverUnlocksUntilZero() {
        mph(0f); mph(40f)
        for (speed in listOf(35f, 25f, 10f, 1f)) { mph(speed); assertFalse(access.unlocked) }
        mph(0f)
        assertTrue(access.unlocked)
        mph(30f)
        assertTrue(access.unlocked)
    }

    @Test fun repeatedStopsAndThresholdCrossingsUseTheSameRule() {
        repeat(3) {
            mph(0f); assertTrue(access.unlocked)
            mph(36f); assertFalse(access.unlocked)
            mph(5f); assertFalse(access.unlocked)
        }
    }

    @Test fun missingOrInvalidSpeedLocksUntilANewStop() {
        for (speed in listOf(null, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            mph(0f); assertTrue(access.unlocked)
            access.update(speed); assertFalse(access.unlocked)
            mph(10f); assertFalse(access.unlocked)
        }
        mph(0f)
        assertTrue(access.unlocked)
    }

    @Test fun usesActualSpeedRegardlessOfReverseDirectionOrDisplayUnits() {
        access.update(-0f); assertTrue(access.unlocked)
        access.update(-EqAccess.LOCK_SPEED_MS); assertTrue(access.unlocked)
        access.update(-EqAccess.LOCK_SPEED_MS - 0.01f); assertFalse(access.unlocked)
        access.update(0.2f); assertFalse(access.unlocked)
        access.update(0f); assertTrue(access.unlocked)
    }
}
