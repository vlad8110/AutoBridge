package dev.autobridge

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Each truck bar tile taps or holds only as meant, in every state (owner, 12/8). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w2012dp-h1680dp-mdpi")
class TruckBarTilesTest {
    private val parked = Truck(gear = 4, speedMs = 0f)
    private val driving = Truck(gear = 8, speedMs = 20f, rateMw = 30_000_000f)
    private val calls = mutableListOf<String>()
    private lateinit var bar: TruckBar
    private lateinit var meter: View
    private lateinit var outside: View
    private lateinit var eq: View
    private lateinit var gear: View

    private fun setUp(make: String, truck: Truck) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.getSharedPreferences("autobridge", Context.MODE_PRIVATE).edit().clear().putString("make", make).commit()
        bar = TruckBar(activity).apply {
            onReport = { calls += "report" }; onWeather = { calls += "weather" }
            onEq = { calls += "eq" }; onEqHold = { calls += "eqHold" }; onDog = { calls += "dog" }
        }
        // Tiles in bar order: gear/trip, EQ, meter, temperature, range.
        val row = bar.getChildAt(0) as ViewGroup
        gear = row.getChildAt(0); eq = row.getChildAt(1); meter = row.getChildAt(2); outside = row.getChildAt(3)
        bar.show(truck, null, false, emptyList())
    }
    @After fun tearDown() { BridgeService.latestTruck = Truck() }

    private fun holdOffered(v: View) = v.createAccessibilityNodeInfo().actionList.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK }
    private fun tapThenHold(v: View): List<String> { calls.clear(); v.performClick(); v.performLongClick(); return calls.toList() }

    @Test fun nothingUpEveryTileOpensItsCardAndNoneHolds() {
        setUp("GMC", parked)
        assertEquals(listOf("report"), tapThenHold(meter))
        assertEquals(listOf("weather"), tapThenHold(outside))
        assertEquals(listOf("eq"), tapThenHold(eq))
        for (t in listOf(meter, outside, eq)) { assertFalse(t.isLongClickable); assertFalse(holdOffered(t)) }
    }

    @Test fun theTileThatOpenedACardClosesItAndTellsTalkBack() {
        setUp("GMC", parked)
        bar.cardsOpen(report = true, weather = false, settings = false)
        assertEquals(listOf("report"), tapThenHold(meter))  // MainActivity closes the open report on this
        assertEquals("Close the energy report", meter.contentDescription)
        bar.cardsOpen(report = false, weather = true, settings = false)
        assertEquals(listOf("weather"), tapThenHold(outside))
        assertEquals("Close the weather", outside.contentDescription)
        assertFalse(meter.contentDescription.startsWith("Close"))
    }

    @Test fun withAnyCardUpTheEqTileIsAndroidAutoAndHoldOpensTheEq() {
        setUp("GMC", parked)
        for ((report, weather, settings) in listOf(Triple(true, false, false), Triple(false, true, false), Triple(false, false, true))) {
            bar.cardsOpen(report, weather, settings)
            assertTrue(eq.isLongClickable); assertTrue(holdOffered(eq))
            assertTrue(eq.contentDescription.startsWith("Android Auto"))
            assertEquals(listOf("eq", "eqHold"), tapThenHold(eq))
        }
        bar.cardsOpen(report = false, weather = false, settings = false)  // all closed: plain EQ again, no hold
        assertFalse(eq.isLongClickable); assertFalse(holdOffered(eq))
        assertEquals(listOf("eq"), tapThenHold(eq))
    }

    @Test fun withTheEqOpenTheAndroidAutoTileDropsItsHold() {
        setUp("GMC", parked)
        bar.cardsOpen(report = false, weather = false, settings = true, eqShown = true)
        assertFalse(eq.isLongClickable); assertFalse(holdOffered(eq))
        assertEquals("Android Auto: closes this and goes back to Android Auto", eq.contentDescription)
        assertEquals(listOf("eq"), tapThenHold(eq))  // tap still goes back to Android Auto; hold does nothing
        bar.cardsOpen(report = false, weather = false, settings = true, eqShown = false)  // back on the settings page: hold returns
        assertTrue(eq.isLongClickable); assertTrue(holdOffered(eq))
    }

    @Test fun portOpenTakesOverTheMeterAfter15sInParkAtOnceWhileDrivingAndOverClose() {
        val open = parked.copy(portOpen = true, portConnected = false)
        setUp("GMC", open)
        assertFalse(meter.contentDescription.startsWith("Charge port open"))  // just opened: maybe plugging in
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(15))
        bar.show(open, null, false, emptyList())
        assertTrue(meter.contentDescription.startsWith("Charge port open"))
        bar.show(open.copy(portConnected = true), null, false, emptyList())  // cable in: no alert
        assertFalse(meter.contentDescription.startsWith("Charge port open"))
        bar.show(driving.copy(portOpen = true), null, false, emptyList())  // driving: at once
        assertTrue(meter.contentDescription.startsWith("Charge port open"))
        bar.cardsOpen(report = true, weather = false, settings = false)  // live drive up: the alert still shows, tap still closes
        assertTrue(meter.contentDescription.startsWith("Charge port open"))
        assertEquals(listOf("report"), tapThenHold(meter))
        assertFalse(outside.contentDescription.contains("port"))  // never on the temperature tile
    }

    @Test fun portOpenWithTheGearNotKnownYetWaitsLikePark() {
        val open = Truck(portOpen = true, portConnected = false)  // just started: no gear reading yet
        setUp("GMC", open)
        assertFalse(meter.contentDescription.startsWith("Charge port open"))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(15))
        bar.show(open, null, false, emptyList())
        assertTrue(meter.contentDescription.startsWith("Charge port open"))
    }

    @Test fun drivingTheSierraMeterOpensLiveDrive() {
        setUp("GMC", driving)
        assertTrue(meter.isClickable)
        assertEquals(listOf("report"), tapThenHold(meter))
        assertTrue(meter.contentDescription.endsWith("Tap for live drive"))
    }

    @Test fun drivingTheSilveradoMeterIsDisplayOnly() {
        setUp("Chevrolet", driving)
        assertFalse(meter.isClickable)
        assertEquals(emptyList<String>(), tapThenHold(meter))
        assertTrue(meter.contentDescription.endsWith("Display only"))
    }

    @Test fun holdingParkOpensDogModeAndItsTileThenCloses() {
        setUp("GMC", parked)
        assertEquals(listOf("dog"), tapThenHold(gear)); assertFalse(gear.isClickable)  // the hold only; a tap does nothing
        assertTrue(gear.contentDescription.endsWith("Hold for dog mode"))
        bar.cardsOpen(report = false, weather = false, settings = false, dog = true)  // setup page: the other tiles still work
        assertEquals("Close dog mode", gear.contentDescription); assertTrue(gear.isClickable); assertFalse(gear.isLongClickable)
        assertEquals(listOf("dog"), tapThenHold(gear)); assertTrue(outside.isEnabled)
        bar.cardsOpen(report = false, weather = false, settings = false, dog = true, dogSign = true)  // the sign: only Close works
        assertTrue(gear.isEnabled); for (t in listOf(eq, meter, outside)) assertFalse(t.isEnabled)
        bar.cardsOpen(report = false, weather = false, settings = false)
        for (t in listOf(gear, eq, meter, outside)) { assertTrue(t.isEnabled); assertEquals(1f, t.alpha, 0f) }
    }

    @Test fun noDogModeWhileDrivingOrOnTheSilverado() {
        for ((make, truck) in listOf("GMC" to driving, "GMC" to Truck(), "Chevrolet" to parked)) {
            setUp(make, truck)
            assertFalse(gear.isLongClickable); assertEquals(emptyList<String>(), tapThenHold(gear))
            assertTrue(gear.contentDescription.endsWith("Display only"))
        }
    }
}
