package dev.autobridge

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 35], qualifiers = "w2012dp-h1680dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class ForceCloseTest {
    private lateinit var activity: ActivityController<Activity>
    private val code = "K7QM-3XRP-9TWD"

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup()
        activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE).edit().clear()
            .putString("pairCode", code).putBoolean("pairedByCode", true)
            .putString("ssid", "ExampleTruck").putString("password", "example-pass")
            .putString("bssid", "02:1a:2b:3c:4d:5e").commit()
        val service = Robolectric.buildService(BridgeService::class.java).get()
        ReflectionHelpers.setField(service, "moving", false)
        BridgeService.instance = service
    }
    @After fun tearDown() {
        BridgeService.instance = null
        activity.pause().stop().destroy()
    }
    private fun nodes(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { nodes(view.getChildAt(it)) } else emptyList()

    private fun checkButton(make: String) {
        val c = activity.get()
        Settings(c).make = make
        val prefs = c.getSharedPreferences("autobridge", Context.MODE_PRIVATE)
        val saved = prefs.all.toMap()
        var exits = 0
        val panel = SettingsPanel(c, {}, {}, {}, { exits++ })
        c.setContentView(panel); panel.open()
        val button = nodes(panel).single { it.contentDescription?.toString() == "Force close AutoBridge and Android Auto until you open it again" }
        val dialogBefore = ShadowDialog.getLatestDialog()
        assertTrue(button.performClick())
        assertEquals("One tap must immediately call the existing exit action", 1, exits)
        assertSame("Force Close must not create a confirmation dialog", dialogBefore, ShadowDialog.getLatestDialog())
        assertEquals(saved, prefs.all)
        panel.close(); panel.open()
        assertEquals(code, Settings(c).pairCode)
        assertEquals("ExampleTruck", Settings(c).ssid)
        assertEquals("example-pass", Settings(c).password)
        assertEquals("02:1a:2b:3c:4d:5e", Settings(c).bssid)
        assertEquals(saved, prefs.all)
    }

    @Test fun sierraForceCloseIsImmediateAndKeepsSavedPairingAndHotspot() = checkButton("GMC")

    @Test @Config(qualifiers = "w2400dp-h900dp-land-mdpi")
    fun chevroletAndCadillacForceCloseAreImmediateAndKeepSavedPairingAndHotspot() {
        checkButton("Chevrolet")
        checkButton("Cadillac")
    }

    @Test fun existingExitActionRequestsServiceStopWithoutClearingPreferences() {
        // Attach the activity without onCreate: avoid starting native projection, Bluetooth or the car service.
        val owner = Robolectric.buildActivity(MainActivity::class.java).get()
        val prefs = owner.getSharedPreferences("autobridge", Context.MODE_PRIVATE)
        val saved = prefs.all.toMap()
        val previousDialog = ShadowDialog.getLatestDialog()
        ReflectionHelpers.callInstanceMethod<Void>(owner, "exitApp")
        // onCreate was skipped, so attach-time View actions must be transferred to the main queue explicitly.
        val actions: Any = ReflectionHelpers.callInstanceMethod(owner.window.decorView, "getRunQueue")
        ReflectionHelpers.callInstanceMethod<Void>(actions, "executeActions",
            ReflectionHelpers.ClassParameter.from(android.os.Handler::class.java, android.os.Handler(Looper.getMainLooper())))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertEquals(BridgeService::class.java.name, shadowOf(owner).nextStoppedService?.component?.className)
        assertSame(previousDialog, ShadowDialog.getLatestDialog())
        assertEquals(saved, prefs.all)
    }
}
