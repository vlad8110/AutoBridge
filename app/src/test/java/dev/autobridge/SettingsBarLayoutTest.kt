package dev.autobridge

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 35], qualifiers = "w2012dp-h1680dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SettingsBarLayoutTest {
    private lateinit var activity: ActivityController<MainActivity>
    private lateinit var service: BridgeService
    private lateinit var screen: FrameLayout
    private lateinit var settings: SettingsPanel
    private lateinit var bar: TruckBar
    private lateinit var projection: View
    private lateinit var saved: Map<String, *>
    private var weatherBusy = false

    @Before fun setUp() {
        val c = RuntimeEnvironment.getApplication()
        val p = c.getSharedPreferences("autobridge", Context.MODE_PRIVATE)
        p.edit().clear().putString("make", if (Settings.wide(c)) "Chevrolet" else "GMC").putString("pairCode", "K7QM-3XRP-9TWD")
            .putBoolean("pairedByCode", true).putString("ssid", "ExampleTruck").putString("password", "example-pass")
            .putString("bssid", "02:1a:2b:3c:4d:5e").putBoolean("bar", true).commit()
        saved = p.all.toMap()
        weatherBusy = ReflectionHelpers.getStaticField(Weather::class.java, "busy")
        ReflectionHelpers.setStaticField(Weather::class.java, "busy", true) // no weather downloads from the live bar in these layout tests
        // Exercise the real view wiring without resuming or creating a native projection service.
        activity = Robolectric.buildActivity(MainActivity::class.java).create().start().visible()
        screen = ReflectionHelpers.getField(activity.get(), "screen")
        settings = ReflectionHelpers.getField(activity.get(), "settingsPanel")
        bar = ReflectionHelpers.getField(activity.get(), "truckBar")
        projection = ReflectionHelpers.getField(activity.get(), "root")
        service = Robolectric.buildService(BridgeService::class.java).get()
        ReflectionHelpers.setField(service, "moving", false)
        ReflectionHelpers.setField(service, "handle", 42L)
        ReflectionHelpers.setField(service, "phoneIp", "192.0.2.1")
        BridgeService.instance = service
        ReflectionHelpers.callInstanceMethod<Void>(activity.get(), "applyBar")
        settings.open(); layout()
    }
    @After fun tearDown() {
        val p = activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE)
        assertEquals(saved.filterKeys { it != "make" }, p.all.filterKeys { it != "make" })
        assertEquals(42L, ReflectionHelpers.getField<Long>(service, "handle"))
        assertEquals("192.0.2.1", ReflectionHelpers.getField<String>(service, "phoneIp"))
        BridgeService.instance = null
        activity.stop().destroy()
        ReflectionHelpers.setStaticField(Weather::class.java, "busy", weatherBusy)
    }
    private fun layout() {
        val m = activity.get().resources.displayMetrics
        repeat(2) {
            screen.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY))
            screen.layout(0, 0, m.widthPixels, m.heightPixels)
        }
    }
    private fun margin() = (settings.layoutParams as FrameLayout.LayoutParams).bottomMargin
    private fun aboveBar() {
        assertTrue(bar.height > 0)
        assertEquals(bar.height, margin())
        assertEquals(bar.top, settings.bottom)
        assertEquals(View.VISIBLE, bar.visibility)
    }

    @Test fun settingsAndEqLeaveTheBarVisibleWithoutResizingProjection() {
        aboveBar()
        val before = Rect(projection.left, projection.top, projection.right, projection.bottom)
        settings.openEq(); layout(); aboveBar()
        assertTrue(settings.close()) // closes EQ and restores Settings
        layout(); aboveBar()
        assertEquals(View.VISIBLE, settings.visibility)
        assertEquals(before, Rect(projection.left, projection.top, projection.right, projection.bottom))
    }

    @Test fun barControlsStillReceiveRealTouchesWhileSettingsIsOpen() {
        aboveBar()
        var taps = 0
        bar.onEq = { taps++ }
        val button: View = ReflectionHelpers.getField(bar, "eq")
        val b = IntArray(2).also { button.getLocationOnScreen(it) }
        val root = IntArray(2).also { screen.getLocationOnScreen(it) }
        val x = b[0] - root[0] + button.width / 2f
        val y = b[1] - root[1] + button.height / 2f
        val now = SystemClock.uptimeMillis()
        for ((action, offset) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 50L)) {
            val e = MotionEvent.obtain(now, now + offset, action, x, y, 0)
            try { assertTrue(screen.dispatchTouchEvent(e)) } finally { e.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, taps)
        val changed = Truck(gear = 8, speedMs = 10f, rateMw = 30_000_000f)
        bar.show(changed)
        assertEquals(changed, ReflectionHelpers.getField<Truck>(bar, "truck"))
        aboveBar()
    }

    @Test fun hidingShowingAndResizingTheBarRecomputesTheSettingsSpace() {
        Settings(activity.get()).barEnabled = false
        ReflectionHelpers.callInstanceMethod<Void>(activity.get(), "applyBar"); layout()
        assertEquals(View.GONE, bar.visibility); assertEquals(0, margin())
        assertEquals(screen.height, settings.height)
        Settings(activity.get()).barEnabled = true
        ReflectionHelpers.callInstanceMethod<Void>(activity.get(), "applyBar"); layout(); aboveBar()
        val old = bar.height
        bar.layoutParams.height = old + 60; bar.requestLayout(); layout()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(bar.height != old); aboveBar()
    }

    @Test @Config(qualifiers = "w2400dp-h900dp-land-mdpi")
    fun chevroletAndCadillacKeepTheirFullSettingsArea() {
        for (make in listOf("Chevrolet", "Cadillac")) {
            Settings(activity.get()).make = make
            ReflectionHelpers.callInstanceMethod<Void>(activity.get(), "applyBar"); layout()
            assertEquals(View.GONE, bar.visibility)
            assertEquals(0, margin())
            assertEquals(screen.height, settings.height)
        }
    }
}
