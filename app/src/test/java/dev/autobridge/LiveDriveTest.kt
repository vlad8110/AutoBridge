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
    private lateinit var report: EnergyReport

    @Before fun setUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.getSharedPreferences("autobridge", Context.MODE_PRIVATE).edit().clear().putString("make", "GMC").putString("model", "Sierra EV").commit()
        report = EnergyReport(activity) { listOf(drive) }
    }
    @After fun tearDown() { BridgeService.latestTruck = Truck() }

    @Test fun meterTapWhileDrivingOpensLiveDriveAndParkClosesIt() {
        BridgeService.latestTruck = driving
        report.openLive()
        assertEquals(View.VISIBLE, report.visibility)
        report.truck(driving)  // each second while driving: still open
        assertEquals(View.VISIBLE, report.visibility)
        report.truck(parked)
        assertEquals(View.GONE, report.visibility)
    }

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
        assertEquals(0f, liveStart(10 * 60_000L), 0f)       // 10 min drive: all of it
        assertEquals(0f, liveStart(30 * 60_000L), 0f)       // exactly 30: still all of it
        assertEquals(0.5f, liveStart(60 * 60_000L), 1e-6f)  // an hour: the last half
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
}
