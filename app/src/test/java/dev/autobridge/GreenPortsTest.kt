package dev.autobridge

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.robolectric.Shadows.shadowOf
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class GreenPortsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun prefs() = context.getSharedPreferences("autobridge", Context.MODE_PRIVATE)

    @Test fun hotspotSaveUsesOneCompleteWriteAndPreservesExistingIdentity() {
        val p = prefs()
        p.edit().clear().putString("pairCode", "K7QM-3XRP-9TWD").putBoolean("pairedByCode", true)
            .putString("ssid", "OldTruck").putString("password", "old-pass").putString("bssid", "old-bssid")
            .putString("eqPreset", "Custom").commit()
        val settings = Settings(context)
        assertEquals("OldTruck", settings.wifi()!!.ssid)
        val snapshots = mutableListOf<Triple<String, String, String>>()
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in listOf("ssid", "password", "bssid")) snapshots += Triple(settings.ssid, settings.password, settings.bssid)
        }
        p.registerOnSharedPreferenceChangeListener(listener)
        try {
            assertTrue(settings.setWifi("Sierra ", "new-pass ", " 02:1a:2b:3c:4d:5e "))
            shadowOf(Looper.getMainLooper()).idle()
            val expected = Triple("Sierra ", "new-pass ", "02:1a:2b:3c:4d:5e")
            assertTrue(snapshots.isNotEmpty()); assertTrue(snapshots.all { it == expected })
            assertEquals(expected.first, Settings(context).wifi()!!.ssid)
            assertEquals("K7QM-3XRP-9TWD", settings.pairCode)
            assertTrue(settings.pairedByCode); assertEquals("Custom", settings.eqPreset)
        } finally { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    @Test fun concurrentFirstInstallReadersGetOneCodeAndExistingCodeNeverChanges() {
        prefs().edit().clear().commit()
        val executor = Executors.newFixedThreadPool(12)
        try {
            val codes = executor.invokeAll(List(48) { Callable { Settings(context).pairCode } }).map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, codes.toSet().size)
            assertEquals(codes.first(), Settings(context).pairCode)
            prefs().edit().putString("pairCode", "K7QM-3XRP-9TWD").commit()
            assertTrue(executor.invokeAll(List(48) { Callable { Settings(context).pairCode } })
                .all { it.get(5, TimeUnit.SECONDS) == "K7QM-3XRP-9TWD" })
        } finally { executor.shutdownNow() }
    }

    @Test fun weatherRetryUsesElapsedTimeIncludingSleep() {
        val oldAsked: Long = ReflectionHelpers.getStaticField(Weather::class.java, "askedAt")
        val oldBusy: Boolean = ReflectionHelpers.getStaticField(Weather::class.java, "busy")
        val oldForecast = Weather.forecast; val oldProblem = Weather.problem; val oldUpdate = Weather.onUpdate
        try {
            ReflectionHelpers.setStaticField(Weather::class.java, "forecast", null)
            ReflectionHelpers.setStaticField(Weather::class.java, "busy", false)
            ReflectionHelpers.setStaticField(Weather::class.java, "askedAt", Long.MIN_VALUE / 2)
            Weather.onUpdate = null
            Weather.refresh(context) // no location: no HTTP request
            val first: Long = ReflectionHelpers.getStaticField(Weather::class.java, "askedAt")
            assertEquals(SystemClock.elapsedRealtime(), first)
            assertTrue(kotlin.math.abs(System.currentTimeMillis() - first) > 86_400_000)
            Weather.refresh(context)
            assertEquals(first, ReflectionHelpers.getStaticField<Long>(Weather::class.java, "askedAt"))
            org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(5))
            Weather.refresh(context)
            assertEquals(first + 300_000, ReflectionHelpers.getStaticField<Long>(Weather::class.java, "askedAt"))
        } finally {
            ReflectionHelpers.setStaticField(Weather::class.java, "askedAt", oldAsked)
            ReflectionHelpers.setStaticField(Weather::class.java, "busy", oldBusy)
            ReflectionHelpers.setStaticField(Weather::class.java, "forecast", oldForecast)
            ReflectionHelpers.setStaticField(Weather::class.java, "problem", oldProblem)
            Weather.onUpdate = oldUpdate
        }
    }

    @Test fun settingsButtonRequiresHoldAndCancelledMoveKeepsSavedPosition() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val previous = BridgeService.instance
        val service = Robolectric.buildService(BridgeService::class.java).get()
        BridgeService.instance = service
        ReflectionHelpers.setField(service, "moving", false)
        val p = prefs()
        p.edit().clear().putFloat("gearX", .2f).putFloat("gearY", .3f)
            .putString("pairCode", "K7QM-3XRP-9TWD").putString("ssid", "Truck").commit()
        val saved = p.all.toMap()
        var opens = 0
        val parent = FrameLayout(activity.get())
        val dot = SettingsDot(activity.get(), 1f) { opens++ }
        parent.addView(dot); activity.get().setContentView(parent)
        fun layout() { parent.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)); parent.layout(0, 0, 1000, 800) }
        fun touch(action: Int, x: Float = 100f) {
            val e = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), action, x, 100f, 0)
            try { dot.onTouchEvent(e) } finally { e.recycle() }
        }
        try {
            layout(); shadowOf(Looper.getMainLooper()).idle(); layout(); val original = dot.x
            touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_MOVE, 150f); touch(MotionEvent.ACTION_UP, 150f)
            assertEquals(original, dot.x); assertEquals(0, opens); assertEquals(saved, p.all)
            touch(MotionEvent.ACTION_DOWN)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
            touch(MotionEvent.ACTION_MOVE, 160f); assertEquals(original + 60f, dot.x)
            touch(MotionEvent.ACTION_CANCEL, 160f); assertEquals(original, dot.x); assertEquals(saved, p.all)
            touch(MotionEvent.ACTION_DOWN)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
            touch(MotionEvent.ACTION_MOVE, 160f); touch(MotionEvent.ACTION_UP, 160f)
            assertEquals((original + 60f) / 888f, p.getFloat("gearX", 0f), .0001f)
            assertEquals("K7QM-3XRP-9TWD", p.getString("pairCode", null)); assertEquals("Truck", p.getString("ssid", null))
            touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP); assertEquals(1, opens)
        } finally { BridgeService.instance = previous; activity.pause().stop().destroy() }
    }

    @Test fun hiddenDriverWindowSkipsUpdatesAndVisibleWindowResumes() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val previous = BridgeService.latestTruck
        val busy: Boolean = ReflectionHelpers.getStaticField(Weather::class.java, "busy")
        ReflectionHelpers.setStaticField(Weather::class.java, "busy", true)
        try {
            val card = DriverCard(activity.get()); activity.get().setContentView(card)
            val tick: Runnable = ReflectionHelpers.getField(card, "tick")
            val battery: TextView = ReflectionHelpers.getField(card, "battery")
            BridgeService.latestTruck = Truck(batteryWh = 50f, capacityWh = 100f)
            ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(card, "mAttachInfo"), "mWindowVisibility", View.VISIBLE)
            tick.run(); assertEquals("50%", battery.text.toString())
            ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(card, "mAttachInfo"), "mWindowVisibility", View.GONE)
            BridgeService.latestTruck = Truck(batteryWh = 60f, capacityWh = 100f)
            tick.run(); assertEquals("50%", battery.text.toString())
            ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(card, "mAttachInfo"), "mWindowVisibility", View.VISIBLE)
            tick.run(); assertEquals("60%", battery.text.toString())
        } finally {
            BridgeService.latestTruck = previous
            ReflectionHelpers.setStaticField(Weather::class.java, "busy", busy)
            activity.pause().stop().destroy()
        }
    }
}
