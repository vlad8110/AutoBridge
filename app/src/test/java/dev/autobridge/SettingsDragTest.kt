package dev.autobridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsDragTest {
    private val drag = SettingsDrag(10f)

    @Test fun stationaryHoldUnlocksAt800MillisecondsAndOnlyOnce() {
        drag.down(1000, parked = true)
        assertFalse(drag.arm(1799, parked = true))
        assertEquals(SettingsDrag.Phase.HOLDING, drag.phase)
        assertEquals(0.5f, drag.progress(1400), 0.001f)
        assertTrue(drag.arm(1800, parked = true))
        assertEquals(SettingsDrag.Phase.READY, drag.phase)
        assertFalse(drag.arm(2000, parked = true))
    }

    @Test fun swipingBeforeTheHoldFinishesNeverMovesOrClicks() {
        drag.down(1000, parked = true)
        drag.move(11f, 0f, parked = true)
        assertEquals(SettingsDrag.Phase.CANCELLED, drag.phase)
        assertFalse(drag.arm(1800, parked = true))
        assertEquals(SettingsDrag.End.NONE, drag.finish(cancelled = false))
    }

    @Test fun fingerJitterDoesNotCancelTheHold() {
        drag.down(1000, parked = true)
        drag.move(4f, -7f, parked = true)
        assertEquals(SettingsDrag.Phase.HOLDING, drag.phase)
        assertTrue(drag.arm(1800, parked = true))
    }

    @Test fun movementAfterReadyDropsWithoutOpeningSettings() {
        drag.down(1000, parked = true)
        assertTrue(drag.arm(1800, parked = true))
        drag.move(11f, 0f, parked = true)
        assertEquals(SettingsDrag.Phase.DRAGGING, drag.phase)
        assertEquals(SettingsDrag.End.DROP, drag.finish(cancelled = false))
        assertEquals(SettingsDrag.Phase.IDLE, drag.phase)
    }

    @Test fun liftingAfterReadyWithoutDraggingDoesNotClick() {
        drag.down(1000, parked = true)
        drag.arm(1800, parked = true)
        assertEquals(SettingsDrag.End.NONE, drag.finish(cancelled = false))
    }

    @Test fun shortTapStillOpensSettings() {
        drag.down(1000, parked = true)
        assertEquals(SettingsDrag.End.TAP, drag.finish(cancelled = false))
    }

    @Test fun cancelDoesNotSaveOrClickAndTheNextTouchStartsLocked() {
        drag.down(1000, parked = true)
        drag.arm(1800, parked = true)
        drag.move(20f, 0f, parked = true)
        assertEquals(SettingsDrag.End.NONE, drag.finish(cancelled = true))
        drag.down(2000, parked = true)
        assertEquals(SettingsDrag.Phase.HOLDING, drag.phase)
        assertFalse(drag.arm(2799, parked = true))
    }

    @Test fun drivingCannotUnlockEvenAfterALongHold() {
        drag.down(1000, parked = false)
        assertFalse(drag.arm(5000, parked = false))
        drag.move(30f, 10f, parked = false)
        assertEquals(SettingsDrag.Phase.TAP, drag.phase)
        assertEquals(SettingsDrag.End.TAP, drag.finish(cancelled = false))
    }

    @Test fun drivingOffCancelsHoldingAndDragging() {
        drag.down(1000, parked = true)
        assertFalse(drag.arm(1800, parked = false))
        assertEquals(SettingsDrag.End.NONE, drag.finish(cancelled = false))
        drag.down(2000, parked = true)
        drag.arm(2800, parked = true)
        drag.move(20f, 0f, parked = true)
        drag.move(30f, 0f, parked = false)
        assertEquals(SettingsDrag.Phase.CANCELLED, drag.phase)
        assertEquals(SettingsDrag.End.NONE, drag.finish(cancelled = false))
    }

    @Test fun releasingWithoutAPressDoesNothing() {
        assertEquals(SettingsDrag.End.NONE, drag.finish(cancelled = false))
    }
}
