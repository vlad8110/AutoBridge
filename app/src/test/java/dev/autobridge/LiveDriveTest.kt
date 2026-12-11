package dev.autobridge

import android.app.Activity
import android.content.Context
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w2012dp-h1680dp-mdpi")
class LiveDriveTest {
    private val driving = Truck(gear = 8, speedMs = 20f, rateMw = -48_000_000f)
    private val parked = driving.copy(gear = 4, speedMs = 0f, rateMw = 0f)
    private val drive = EnergySession(id = 1, kind = EnergyKind.DRIVE, start = 0, end = 120_000, meters = 3000.0,
        points = (0..120).map { EnergyPoint(it * 1000L, if (it % 20 < 10) 40f else -30f, 25f, 60f) })
    private var drives = listOf(drive)
    private lateinit var report: EnergyReport

    @Before fun setUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.getSharedPreferences("autobridge", Context.MODE_PRIVATE).edit().clear().putString("make", "GMC").putString("model", "Sierra EV").commit()
        report = EnergyReport(activity) { drives }.also(activity::setContentView)
    }
    @After fun tearDown() { BridgeService.latestTruck = Truck() }

    @Test fun meterTapWhileDrivingOpensLiveDriveAndParkTurnsItIntoTheDriveReport() {
        BridgeService.latestTruck = driving
        report.openLive()
        assertEquals(View.VISIBLE, report.visibility)
        report.truck(driving)  // each second while driving: still open
        assertEquals(true, shows("This drive"))
        assertEquals(View.VISIBLE, report.visibility)
        park()
        assertEquals(View.VISIBLE, report.visibility)
        assertEquals(false, shows("This drive"))  // live drive's row
        assertEquals(true, shows("Efficiency"))   // the reports' tabs are back
        BridgeService.latestTruck = driving
        report.truck(driving)                     // a report, not live drive: driving off closes it
        assertEquals(View.GONE, report.visibility)
    }

    @Test fun parkOpensNoReportAfterAShortDriveOrOnceLiveDriveWasClosed() {
        val older = drive.copy(id = 0, start = -900_000, end = -600_000, active = false)
        drives = listOf(older, drive.copy(meters = 50.0, speedMs = 120_000))  // under 0.1 mi: not listed, and the older drive must not show instead
        BridgeService.latestTruck = driving
        report.openLive(); park()
        assertEquals(View.GONE, report.visibility)
        drives = listOf(older)                             // live drive opened before this drive was recording
        BridgeService.latestTruck = driving
        report.openLive(); park()
        assertEquals(View.GONE, report.visibility)
        drives = listOf(drive)
        BridgeService.latestTruck = driving
        report.openLive(); report.close(); park()
        assertEquals(View.GONE, report.visibility)
    }

    /** As BridgeService does it: the drive ends first, then the screen hears about Park. */
    private fun park() {
        drives = drives.map { it.copy(active = false) }
        BridgeService.latestTruck = parked
        report.truck(parked)
    }
    private fun shows(text: String) = arrayListOf<View>().also { report.findViewsWithText(it, text, View.FIND_VIEWS_WITH_TEXT) }.any { it.isShown }

    @Test fun liveDriveNeverOpensInParkAndTheReportsNeverOpenWhileDriving() {
        BridgeService.latestTruck = parked
        report.openLive()
        assertEquals(View.GONE, report.visibility)
        BridgeService.latestTruck = driving
        report.open(EnergyKind.DRIVE)
        assertEquals(View.GONE, report.visibility)
    }

    @Test fun theParkReportStillClosesWhenDrivingOff() {
        BridgeService.latestTruck = parked
        report.open(EnergyKind.DRIVE)
        assertEquals(View.VISIBLE, report.visibility)
        report.truck(driving)
        assertEquals(View.GONE, report.visibility)
    }

    @Test fun liveGraphFillsUpTo30MinutesThenKeepsTheLast30() {
        assertEquals(0f, liveStart(5 * 60_000L), 0f)        // 5 min drive: all of it
        assertEquals(0f, liveStart(30 * 60_000L), 0f)       // exactly 30: still all of it
        assertEquals(0.5f, liveStart(60 * 60_000L), 1e-6f)  // 60 min: the last half
        assertEquals(0f, liveStart(0L), 0f)                 // just started
    }

    @Test fun liveMeterRunsFromFullRegenToFullPowerWithZeroWhereTheTruckBarHasIt() {
        assertEquals(250f / 820f, liveMeterAt(0f), 1e-4f)
        assertEquals(0f, liveMeterAt(-250f), 1e-4f)
        assertEquals(1f, liveMeterAt(570f), 1e-4f)
        assertEquals(125f / 820f, liveMeterAt(-125f), 1e-4f)  // half regen: halfway from zero to the left end
        assertEquals(0f, liveMeterAt(-400f), 1e-4f)  // past the ends it stays on the meter
        assertEquals(1f, liveMeterAt(900f), 1e-4f)
    }

    @Test fun peakTicksKeepTheMostPowerAndRegenSoFarAndWaitForAReading() {
        assertEquals(null to null, livePeaks(emptyList()))                      // no reading yet: no ticks
        assertEquals(null to 40f, livePeaks(listOf(0f, 12f, 40f, 25f)))         // no regen yet: only the red tick
        assertEquals(-148f to 312f, livePeaks(listOf(30f, -148f, 312f, -20f, 5f)))  // stays at the peak after dropping back
        assertEquals(-300f to 900f, livePeaks(listOf(-300f, 900f, Float.NaN)))   // past the meter's ends keeps the real number
    }

    @Test fun peakNumbersSitOverTheirTickButStayOnTheirSideAndInsideTheMeter() {
        val (l, r, zero, gap, half) = listOf(0f, 820f, 250f, 8f, 40f)
        assertEquals(300f, peakLabelX(300f, half, l, r, zero, gap, regen = false), 0f)  // room: right over the tick
        assertEquals(298f, peakLabelX(251f, half, l, r, zero, gap, regen = false), 0f)  // +1 kW: pushed right of zero
        assertEquals(202f, peakLabelX(249f, half, l, r, zero, gap, regen = true), 0f)   // −1 kW: pushed left of zero
        assertEquals(780f, peakLabelX(820f, half, l, r, zero, gap, regen = false), 0f)  // +570: kept inside the right end
        assertEquals(40f, peakLabelX(0f, half, l, r, zero, gap, regen = true), 0f)      // −250: kept inside the left end
    }

    @Test fun theLiveGraphFillsTheCardAndStaysPutWhenMeasuredAgain() {
        BridgeService.latestTruck = driving
        report.openLive()
        val page = (report.getChildAt(0) as android.view.ViewGroup).getChildAt(0)
        val w = View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.EXACTLY)
        repeat(3) {  // every layout pass: no blank under the graph, and no growth past the card
            report.measure(w, h)
            assertEquals(1400, page.measuredHeight)
        }
    }
}
