package dev.autobridge

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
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
class EqEditingTest {
    private lateinit var activity: ActivityController<Activity>
    private lateinit var service: BridgeService
    private lateinit var access: EqAccess
    private lateinit var page: EqPanel
    private lateinit var previousTruck: Truck
    private lateinit var originalPrefs: Map<String, *>
    private val eq get() = Equalizer.music
    private lateinit var gains: FloatArray
    private var enabled = false
    private var cut = 0
    private var mono = false
    private var level = false
    private var metering = false
    private val editNames = listOf("power", "adjust", "colors", "crossover", "mono", "even")

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup()
        val c = activity.get()
        val prefs = c.getSharedPreferences("autobridge", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("pairCode", "K7QM-3XRP-9TWD").putBoolean("pairedByCode", true)
            .putString("ssid", "MyTruck").putString("password", "old-password").putBoolean("eqAdjust", true).commit()
        originalPrefs = prefs.all.toMap()
        previousTruck = BridgeService.latestTruck
        gains = eq.gains.copyOf(); enabled = eq.enabled; cut = eq.cutHz; mono = eq.monoBass; level = eq.level; metering = eq.metering
        eq.gains = FloatArray(Equalizer.BANDS.size)
        service = Robolectric.buildService(BridgeService::class.java).get()
        BridgeService.instance = service
        access = ReflectionHelpers.getField(service, "eqAccess")
        page = EqPanel(c, 1f, false) {}
        c.setContentView(page); page.open()
    }
    @After fun tearDown() {
        page.close()
        val now = activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE).all.filterKeys { !it.startsWith("eq") }
        assertEquals(originalPrefs.filterKeys { !it.startsWith("eq") }, now)
        eq.gains = gains; eq.enabled = enabled; eq.cutHz = cut; eq.monoBass = mono; eq.level = level; eq.metering = metering
        BridgeService.instance = null
        BridgeService.latestTruck = previousTruck
        activity.pause().stop().destroy()
    }
    private fun part(name: String): View = ReflectionHelpers.getField(page, name)
    private fun speed(mph: Float) { access.update(mph * .44704f); page.accessChanged() }
    private fun editsEnabled(value: Boolean) = editNames.forEach { assertEquals(it, value, part(it).isEnabled) }
    private fun sound() = listOf(Equalizer.encode(eq.gains), eq.enabled, eq.cutHz, eq.monoBass, eq.level)

    @Test fun stoppedInDriveUnlocksThrough35ThenNeedsAnotherCompleteStop() {
        editsEnabled(false)
        speed(20f); editsEnabled(false)
        speed(0f); editsEnabled(true)
        assertFalse("Other Settings must still require Park", part("back").isEnabled)
        for (v in listOf(1f, 25f, 35f)) { speed(v); editsEnabled(true) }
        val before = sound()
        speed(35.01f); editsEnabled(false)
        for (v in listOf(35f, 25f, 1f)) { speed(v); editsEnabled(false) }
        assertEquals(before, sound())
        speed(0f); editsEnabled(true)
        assertEquals(before, sound())
    }

    @Test fun queuedBandDragAndButtonsCannotEditAfterSpeedLocksBeforeRefresh() {
        speed(0f)
        val bands = part("bands"); bands.layout(0, 0, 800, 500)
        val event = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_DOWN, 200f, 100f, 0)
        try {
            val old = eq.gains.copyOf()
            assertTrue(bands.onTouchEvent(event)); assertFalse(old.contentEquals(eq.gains))
            val before = sound()
            access.update(36f * .44704f) // views are still enabled; callbacks must independently check the current speed lock
            assertFalse(bands.onTouchEvent(event))
            editNames.forEach { part(it).performClick() }
            assertEquals(before, sound())
            page.accessChanged(); editsEnabled(false)
        } finally { event.recycle() }
    }

    @Test fun unknownSpeedAndSleepLockWithoutResettingSoundOrPairing() {
        speed(0f)
        val before = sound()
        ReflectionHelpers.callInstanceMethod<Void>(service, "checkTruckWake", ReflectionHelpers.ClassParameter.from(Long::class.javaPrimitiveType, 1000L))
        ReflectionHelpers.callInstanceMethod<Void>(service, "checkTruckWake", ReflectionHelpers.ClassParameter.from(Long::class.javaPrimitiveType, 1001L + EnergyHistory.MAX_GAP_MS))
        page.accessChanged(); editsEnabled(false)
        speed(10f); editsEnabled(false)
        speed(0f); editsEnabled(true)
        for (v in listOf(null, Float.NaN, Float.POSITIVE_INFINITY)) {
            access.update(v); page.accessChanged(); editsEnabled(false)
            speed(0f); editsEnabled(true)
        }
        assertEquals(before, sound())
    }

    @Test fun settingsScreenRefreshesAccessEvenWhenDrivingRestrictionsStayTheSame() {
        val panel = SettingsPanel(activity.get(), {}, {}, {}, {})
        activity.get().setContentView(panel); panel.openEq()
        val embedded: EqPanel = ReflectionHelpers.getField(panel, "eqPanel")
        val edit: View = ReflectionHelpers.getField(embedded, "adjust")
        assertFalse(edit.isEnabled)
        access.update(0f); panel.showTruck(Truck(speedMs = 0f, gear = 8))
        assertTrue(edit.isEnabled)
        access.update(36f * .44704f); panel.showTruck(Truck(speedMs = 36f * .44704f, gear = 8))
        assertFalse(edit.isEnabled)
        panel.close()
    }

    @Test @Config(qualifiers = "w2400dp-h900dp-land-mdpi")
    fun gmControlsKeepPresetLoadsAvailableButRejectCustomSavingWhileLocked() {
        page.close()
        page = EqPanel(activity.get(), 0.5f, true) {}
        activity.get().setContentView(page); page.open()
        @Suppress("UNCHECKED_CAST")
        val slots: List<View> = ReflectionHelpers.getField(page, "slots")
        Settings(activity.get()).setEqSlot(1, Equalizer.encode(FloatArray(Equalizer.BANDS.size) { 2f }))
        speed(0f); editsEnabled(true)
        assertTrue(slots[0].performLongClick())
        val savedSlot = Settings(activity.get()).eqSlot(1)
        speed(36f); editsEnabled(false)
        for (slot in slots) { assertTrue(slot.isEnabled); assertFalse(slot.performLongClick()) }
        eq.gains = FloatArray(Equalizer.BANDS.size) { 3f }
        assertTrue(slots[0].performClick())
        assertEquals(savedSlot, Equalizer.encode(eq.gains))
        assertEquals(savedSlot, Settings(activity.get()).eqSlot(1))
        val before = sound()
        page.close(); page.open()
        editsEnabled(false); assertEquals(before, sound())
    }
}
