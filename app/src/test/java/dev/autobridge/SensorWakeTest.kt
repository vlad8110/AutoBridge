package dev.autobridge

import android.app.Activity
import android.car.VehiclePropertyIds
import android.content.Context
import android.os.Looper
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class SensorWakeTest {
    private lateinit var activity: ActivityController<Activity>
    private lateinit var service: BridgeService
    private lateinit var saved: Map<String, *>
    private lateinit var previousTruck: Truck
    private var previousObserver: ((Truck) -> Unit)? = null
    private var previousSpeed = 0L
    private var previousPower = 0L
    private var reportsReady = false
    private val cached = Truck(speedMs = 20f, gear = 8, parkingBrake = false, batteryWh = 100_000f,
        capacityWh = 200_000f, rangeM = 300_000f, rateMw = 30_000_000f, chargeState = 3,
        chargeSec = 600, chargeLimit = 80f, currentA = 100f, portOpen = true, portConnected = true,
        regen = 2, miles = true, odometerKm = 1000f, outsideC = 15f, fahrenheit = true)

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup()
        val p = activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE)
        p.edit().clear().putString("pairCode", "K7QM-3XRP-9TWD").putBoolean("pairedByCode", true)
            .putString("ssid", "ExampleTruck").putString("password", "example-pass").putString("bssid", "02:1a:2b:3c:4d:5e").commit()
        saved = p.all.toMap()
        service = Robolectric.buildService(BridgeService::class.java).get()
        previousTruck = BridgeService.latestTruck; previousObserver = BridgeService.onTruck
        previousSpeed = ReflectionHelpers.getStaticField(BridgeService::class.java, "lastSpeedNs")
        previousPower = ReflectionHelpers.getStaticField(BridgeService::class.java, "lastPowerNs")
        reportsReady = ReflectionHelpers.getStaticField(EnergyReports::class.java, "ready")
        // Service-cache tests isolate recording; the energy test below exercises integration directly.
        ReflectionHelpers.setStaticField(EnergyReports::class.java, "ready", false)
        ReflectionHelpers.setField(service, "truck", cached); BridgeService.latestTruck = cached
    }
    @After fun tearDown() {
        assertEquals(saved, activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE).all)
        BridgeService.latestTruck = previousTruck; BridgeService.onTruck = previousObserver
        ReflectionHelpers.setStaticField(BridgeService::class.java, "lastSpeedNs", previousSpeed)
        ReflectionHelpers.setStaticField(BridgeService::class.java, "lastPowerNs", previousPower)
        ReflectionHelpers.setStaticField(EnergyReports::class.java, "ready", reportsReady)
        activity.pause().stop().destroy()
    }
    private fun wake(now: Long) = ReflectionHelpers.callInstanceMethod<Void>(service, "checkTruckWake", ReflectionHelpers.ClassParameter.from(Long::class.javaPrimitiveType, now))
    private fun truck(): Truck = ReflectionHelpers.getField(service, "truck")
    private fun access(): EqAccess = ReflectionHelpers.getField(service, "eqAccess")

    @Test fun wakeClearsEveryDynamicReadingBeforeQueryAndKeepsConnectionsAndPreferences() {
        access().update(0f)
        ReflectionHelpers.setField(service, "handle", 42L)
        ReflectionHelpers.setField(service, "phoneIp", "192.0.2.1")
        ReflectionHelpers.setStaticField(BridgeService::class.java, "lastSpeedNs", 123L)
        ReflectionHelpers.setStaticField(BridgeService::class.java, "lastPowerNs", 456L)
        var queries = 0
        val at = 1001L + EnergyHistory.MAX_GAP_MS
        ReflectionHelpers.setField(service, "refreshTruck", {
            queries++
            assertEquals(1, queries)
            assertEquals(cached.afterSleep(), truck())
            assertEquals(truck(), BridgeService.latestTruck)
            assertFalse(access().unlocked)
            wake(at) // a callback must not recursively trigger another query
            Unit
        } as () -> Unit)
        wake(1000L); wake(at); wake(at + 1000)
        assertEquals(1, queries)
        assertEquals(Truck(capacityWh = 200_000f, miles = true, fahrenheit = true), truck())
        assertEquals(0L, ReflectionHelpers.getStaticField<Long>(BridgeService::class.java, "lastSpeedNs"))
        assertEquals(0L, ReflectionHelpers.getStaticField<Long>(BridgeService::class.java, "lastPowerNs"))
        assertEquals(42L, ReflectionHelpers.getField<Long>(service, "handle"))
        assertEquals("192.0.2.1", ReflectionHelpers.getField<String>(service, "phoneIp"))
    }

    @Test fun ordinaryTicksKeepCurrentReadingsAndOnlyAGapBeyondTheLimitRefreshes() {
        var queries = 0
        ReflectionHelpers.setField(service, "refreshTruck", { queries++; Unit } as () -> Unit)
        wake(1000L); wake(1000L + EnergyHistory.MAX_GAP_MS)
        assertEquals(0, queries); assertEquals(cached, truck())
        wake(1001L + 2 * EnergyHistory.MAX_GAP_MS)
        assertEquals(1, queries)
    }

    @Test fun unavailableReadingsAreClearedAndPublishedWithoutTouchingOtherValues() {
        access().update(0f)
        var observed: Truck? = null
        BridgeService.onTruck = { observed = it }
        fun missing(id: Int) = ReflectionHelpers.callInstanceMethod<Void>(service, "missingTruckProperty", ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, id))
        missing(VehiclePropertyIds.EV_BATTERY_INSTANTANEOUS_CHARGE_RATE)
        assertEquals(cached.copy(rateMw = null), truck())
        for (id in listOf(VehiclePropertyIds.PERF_VEHICLE_SPEED, VehiclePropertyIds.GEAR_SELECTION,
            VehiclePropertyIds.EV_BATTERY_LEVEL, VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY,
            VehiclePropertyIds.EV_CHARGE_STATE, VehiclePropertyIds.EV_CHARGE_PORT_CONNECTED, VehiclePropertyIds.PERF_ODOMETER)) missing(id)
        assertFalse(access().unlocked)
        assertNull(truck().speedMs); assertNull(truck().gear); assertNull(truck().batteryWh)
        assertNull(truck().capacityWh); assertNull(truck().chargeState); assertNull(truck().portConnected); assertNull(truck().odometerKm)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(truck(), observed)
        assertEquals(cached.rangeM, truck().rangeM)
    }

    @Test fun theRefreshHookCanReplaceUnknownValuesWithFreshReadings() {
        val fresh = cached.copy(speedMs = 0f, gear = 4, batteryWh = 90_000f, rateMw = 0f)
        ReflectionHelpers.setField(service, "refreshTruck", {
            assertNull(truck().batteryWh)
            ReflectionHelpers.setField(service, "truck", fresh)
            BridgeService.latestTruck = fresh
            access().update(fresh.speedMs)
        } as () -> Unit)
        wake(1000L); wake(1001L + EnergyHistory.MAX_GAP_MS)
        assertEquals(fresh, truck()); assertEquals(fresh, BridgeService.latestTruck)
        assertTrue(access().unlocked)
    }

    @Test fun clearingPowerStopsTheRecorderFromIntegratingAnOldDrivingValue() {
        val h = EnergyHistory()
        val start = 1_800_000_000_000L
        h.record(cached, start); h.record(cached, start + 1000)
        val used = h.sessions.single().used
        val at = start + 3 * 3_600_000
        val unknown = cached.afterSleep()
        h.record(unknown, at); h.record(unknown, at + 1000)
        h.record(cached.copy(rateMw = 0f), at + 2000)
        assertEquals(2, h.sessions.size) // the existing recorder starts a new drive after a three-hour gap
        assertEquals(used, h.sessions.sumOf { it.used }, 1e-6)
        assertTrue(h.sessions.flatMap { s -> s.points.filter { s.start + it.ms >= at } }.all { it.kw != 30f })
    }
}
