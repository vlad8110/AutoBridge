package dev.autobridge

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Dog mode (owner, 12/11): hold Park for setup, the sign, red when late or the truck is off, closed by its tile or leaving Park. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w2012dp-h1730dp-mdpi")
class DogModeTest {
    private val parked = Truck(gear = 4, batteryWh = 152_000f, capacityWh = 200_000f, outsideC = 27.8f, fahrenheit = true, ignition = 4)
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val settings = Settings(activity)
    private val card by lazy { DogMode(activity) }
    @After fun tearDown() { BridgeService.latestTruck = Truck() }

    private fun truck(t: Truck) { BridgeService.latestTruck = t; card.truck(t) }
    private fun openParked() { BridgeService.latestTruck = parked; card.open() }
    /** Every text on screen. */
    private fun shown(v: View = card): List<String> = if (v !== card && v.visibility != View.VISIBLE) emptyList()
        else if (v is ViewGroup) (0 until v.childCount).flatMap { shown(v.getChildAt(it)) } else listOfNotNull((v as? TextView)?.text?.toString())
    private fun tap(v: View, say: String): Boolean = v.contentDescription == say && v.performClick() ||
        v is ViewGroup && (0 until v.childCount).any { tap(v.getChildAt(it), say) }

    @Test fun opensOnlyInParkAndOnTheSetupPageFirst() {
        BridgeService.latestTruck = parked.copy(gear = 8); card.open()
        assertEquals(View.GONE, card.visibility)
        openParked()
        assertFalse(card.on); assertTrue("Dog mode" in shown()); assertTrue("70°" in shown()); assertTrue("30 min" in shown())
    }

    @Test fun timeAndTemperatureStopAtTheirLimits() {
        openParked()
        repeat(20) { tap(card, "Raise the time away"); tap(card, "Raise the temperature shown") }
        assertTrue("60 min" in shown()); assertTrue("80°" in shown())
        repeat(30) { tap(card, "Lower the time away"); tap(card, "Lower the temperature shown") }
        assertTrue("5 min" in shown()); assertTrue("60°" in shown())
    }

    @Test fun theSignTurnsRedWhenLate() {
        openParked(); card.start(1_000_000)
        card.show(1_000_000 + 30 * 60_000 - 1)
        assertTrue(card.on); assertTrue("My owner will be back soon" in shown()); assertTrue("76%" in shown()); assertTrue("82°" in shown())
        card.show(1_000_000 + 30 * 60_000)
        assertTrue("Please check on me" in shown()); assertTrue("My owner should be back by now." in shown())
    }

    @Test fun theSignTurnsRedWhenTheTruckSwitchesOff() {
        openParked(); card.start()
        truck(parked.copy(ignition = 2))
        assertTrue("Please check on me" in shown()); assertTrue("Off" in shown())
    }

    @Test fun theNumberShowsOnlyWhenEntered() {
        openParked(); card.start()
        assertFalse(shown().any { it.startsWith("Call") }); assertFalse("Worried about me?" in shown())
        settings.dogPhone = "555-0100"; card.show()
        assertTrue("Call 555-0100" in shown())
    }

    @Test fun aSleepingTruckKeepsTheSignAndLeavingParkClosesIt() {
        openParked(); card.start()
        truck(parked.afterSleep())  // gear and ignition not known
        assertTrue(card.on)
        truck(parked.copy(gear = 8))
        assertEquals(View.GONE, card.visibility); assertEquals(0L, settings.dogBack)
    }

    @Test fun theSignComesBackAfterARestartUnlessForgottenOrClosed() {
        openParked(); card.start()
        assertTrue(DogMode(activity).on)
        assertTrue(card.close()); assertFalse(DogMode(activity).on)
        settings.setDog(1, System.currentTimeMillis() - 13 * 3_600_000L)
        assertFalse(DogMode(activity).on)
    }

    @Test fun everythingFitsAboveTheTruckBar() {
        settings.dogPhone = "+1 (555) 555-0100 99"
        openParked()
        val h = 1730 - TruckBar.height(activity)
        for (page in 0..2) {
            if (page == 1) card.start(); if (page == 2) card.show(settings.dogBack)
            card.measure(View.MeasureSpec.makeMeasureSpec(2012, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            card.layout(0, 0, 2012, h)
            val column = card.getChildAt(if (page == 0) 0 else 1) as ViewGroup
            val last = column.getChildAt(column.childCount - 1)
            assertTrue("page $page ends at ${last.bottom} of $h", last.height > 0 && last.bottom <= h - column.paddingBottom)
        }
    }
}
