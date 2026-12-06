package dev.autobridge

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class TruckRefreshOrderTest {
    private val gear = 1
    private val power = 2

    @Test(timeout = 10000) fun delayedParkReadCannotReplaceDriveAfterWorkerWasBlocked() {
        val order = TruckRefreshOrder()
        val current = AtomicReference("Park")
        val batch = order.begin(listOf(gear))
        val read = CountDownLatch(1); val resume = CountDownLatch(1)
        val applied = AtomicReference<Boolean>()
        val worker = thread {
            val old = current.get()
            read.countDown()
            check(resume.await(5, TimeUnit.SECONDS))
            applied.set(order.apply(gear, batch[gear]) { current.set(old) })
        }
        try {
            assertTrue(read.await(5, TimeUnit.SECONDS))
            order.live(gear) { current.set("Drive") }
        } finally { resume.countDown(); worker.join(5000) }
        assertFalse(worker.isAlive)
        assertEquals(false, applied.get())
        assertEquals("Drive", current.get())
    }

    @Test fun delayedFailureCannotClearNewLiveReading() {
        val order = TruckRefreshOrder(); var kw: Int? = 30
        val batch = order.begin(listOf(power))
        order.live(power) { kw = 15 }
        assertFalse(order.apply(power, batch[power]) { kw = null })
        assertEquals(15, kw)
    }

    @Test fun aLiveErrorAlsoInvalidatesAnOlderSuccessfulQuery() {
        val order = TruckRefreshOrder(); var state: String? = "Park"
        val batch = order.begin(listOf(gear))
        order.live(gear) { state = null }
        assertFalse(order.apply(gear, batch[gear]) { state = "Park" })
        assertNull(state)
    }

    @Test fun liveUpdatesInvalidateOnlyTheirOwnProperty() {
        val order = TruckRefreshOrder(); var state = "Park"; var kw = 30
        val batch = order.begin(listOf(gear, power))
        order.live(gear) { state = "Drive" }
        assertFalse(order.apply(gear, batch[gear]) { state = "Park" })
        assertTrue(order.apply(power, batch[power]) { kw = 0 })
        assertEquals("Drive", state); assertEquals(0, kw)
    }

    @Test fun theNewestBatchSupersedesOlderResultsAndFailures() {
        val order = TruckRefreshOrder(); var state: String? = "Park"
        val old = order.begin(listOf(gear)); val newer = order.begin(listOf(gear))
        assertFalse(order.apply(gear, old[gear]) { state = "Drive" })
        assertFalse(order.apply(gear, old[gear]) { state = null })
        assertTrue(order.apply(gear, newer[gear]) { state = "Reverse" })
        assertEquals("Reverse", state)
        assertFalse(order.apply(gear, newer[gear]) { state = "Park" })
    }

    @Test fun wakeTriggeredInsideLiveCallbackCannotUndoThatCallback() {
        val order = TruckRefreshOrder(); var state = "Park"; var batch = emptyMap<Int, Long>()
        order.live(gear) {
            batch = order.begin(listOf(gear, power)) // the first live event after sleep initiates a refresh
            state = "Drive"
        }
        assertFalse(order.apply(gear, batch[gear]) { state = "Park" })
        assertTrue(order.apply(power, batch[power]) {})
        assertEquals("Drive", state)
    }

    @Test fun shutdownRejectsEveryPendingAndFutureUpdateAndNewServiceStartsClean() {
        val order = TruckRefreshOrder(); var updates = 0
        val batch = order.begin(listOf(gear))
        order.close()
        assertFalse(order.apply(gear, batch[gear]) { updates++ })
        order.live(gear) { updates++ }
        assertTrue(order.begin(listOf(gear)).isEmpty())
        assertEquals(0, updates)
        val replacement = TruckRefreshOrder()
        val next = replacement.begin(listOf(gear))
        assertTrue(replacement.apply(gear, next[gear]) { updates++ })
        assertEquals(1, updates)
    }

    @Test fun throwingLiveUpdateStillInvalidatesItsPendingRead() {
        val order = TruckRefreshOrder(); val batch = order.begin(listOf(gear)); var calls = 0
        try { order.live(gear) { throw IllegalStateException("synthetic callback failure") }; fail() }
        catch (_: IllegalStateException) {}
        assertFalse(order.apply(gear, batch[gear]) { calls++ })
        assertEquals(0, calls)
    }

    @Test fun acceptedFailureClearsAnUnknownReadingOnlyOnce() {
        val order = TruckRefreshOrder(); var kw: Int? = 30
        val batch = order.begin(listOf(power))
        assertTrue(order.apply(power, batch[power]) { kw = null })
        assertNull(kw)
        assertFalse(order.apply(power, batch[power]) { kw = 30 })
        assertFalse(order.apply(gear, batch[gear]) { kw = 30 })
        assertNull(kw)
    }
}
