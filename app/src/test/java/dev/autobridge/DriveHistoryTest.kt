package dev.autobridge

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 35], qualifiers = "w2012dp-h1680dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class DriveHistoryTest {
    private lateinit var activity: ActivityController<Activity>
    private lateinit var report: EnergyReport
    private lateinit var previousTruck: Truck
    private lateinit var saved: Map<String, *>
    private var records = emptyList<EnergySession>()
    private fun drive(id: Long, meters: Double = 1000.0, active: Boolean = false) = EnergySession(
        id, EnergyKind.DRIVE, id * 100_000, id * 100_000 + 60_000, active,
        listOf(EnergyPoint(0, 10f, 10f, 80f), EnergyPoint(60_000, 5f, 5f, 79f)),
        meters = meters, speedMs = 60_000, speedMeters = meters, powerMs = 60_000)

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup()
        previousTruck = BridgeService.latestTruck
        BridgeService.latestTruck = Truck(gear = 4, miles = true)
        val prefs = activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("pairCode", "K7QM-3XRP-9TWD").putBoolean("pairedByCode", true)
            .putString("ssid", "MyTruck").putString("password", "old-password").commit()
        saved = prefs.all.toMap()
        records = (1L..8L).map { drive(it) }
        report = EnergyReport(activity.get()) { records }
        activity.get().setContentView(report)
        report.open(EnergyKind.DRIVE)
    }
    @After fun tearDown() {
        assertEquals(saved, activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE).all)
        BridgeService.latestTruck = previousTruck
        activity.pause().stop().destroy()
    }
    private fun part(name: String): View = ReflectionHelpers.getField(report, name)
    private fun selected(): Long? = ReflectionHelpers.getField(report, "selectedId")
    private fun listed(): List<EnergySession> = ReflectionHelpers.getField(report, "data")
    private fun page(): Int = ReflectionHelpers.getField(report, "drivePage")
    private fun rowCount() = (part("comparison") as ViewGroup).childCount

    @Test fun olderAndNewerReachEveryDriveIncludingTheLastPartialPage() {
        val before = records.toList()
        assertEquals(8L, selected()); assertEquals(7, rowCount())
        part("older").performClick()
        assertEquals(1, page()); assertEquals(5L, selected()); assertEquals(7, rowCount())
        part("older").performClick()
        assertEquals(2, page()); assertEquals(2L, selected()); assertEquals(5, rowCount())
        part("older").performClick()
        assertEquals(2, page()); assertEquals(2L, selected())
        part("newer").performClick(); part("newer").performClick(); part("newer").performClick()
        assertEquals(0, page()); assertEquals(8L, selected())
        assertEquals(before, records)
    }

    @Test fun onlyCompletedKnownShortDrivesAreHiddenAndNothingIsDeleted() {
        val short = drive(9, 160.9343)
        val boundary = drive(10, 160.9344)
        val active = drive(11, 0.0, true)
        val unknown = drive(12, 0.0).copy(startOdo = null, speedMs = 0)
        records = listOf(short, boundary, active, unknown)
        val before = records.toList()
        report.refresh()
        assertEquals(listOf(12L, 11L, 10L), listed().map { it.id })
        assertEquals(View.GONE, part("older").visibility)
        assertEquals(before, records)
        records = listOf(active.copy(active = false), short)
        report.refresh()
        assertTrue(listed().isEmpty()); assertNull(selected())
        assertEquals(View.GONE, part("older").visibility)
    }

    @Test fun switchingToChargingAndReopeningResetPagingAndZoom() {
        records = records + drive(20).copy(kind = EnergyKind.CHARGE, meters = 0.0)
        part("older").performClick()
        ReflectionHelpers.setField(report, "winA", .3f); ReflectionHelpers.setField(report, "winB", .5f)
        part("chargeTab").performClick()
        assertEquals(0, page()); assertEquals(20L, selected())
        assertEquals(View.GONE, part("older").visibility)
        assertEquals(0f, ReflectionHelpers.getField<Float>(report, "winA"), 0f)
        assertEquals(1f, ReflectionHelpers.getField<Float>(report, "winB"), 0f)
        part("driveTab").performClick()
        assertEquals(8L, selected()); assertEquals(View.VISIBLE, part("older").visibility)
        part("older").performClick(); report.close(); report.open(EnergyKind.DRIVE)
        assertEquals(0, page()); assertEquals(8L, selected())
    }

    @Test fun removedRecordsClampThePageAndDrivingStillClosesTheReport() {
        part("older").performClick(); part("older").performClick()
        records = listOf(drive(30))
        report.truck(Truck(gear = 4))
        assertEquals(0, page()); assertEquals(30L, selected()); assertEquals(3, rowCount())
        report.truck(Truck(gear = 8))
        assertEquals(View.GONE, report.visibility)
        BridgeService.latestTruck = Truck(gear = 8)
        report.open(EnergyKind.DRIVE)
        assertEquals(View.GONE, report.visibility)
    }
}
