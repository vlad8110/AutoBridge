package dev.autobridge

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 35], qualifiers = "w2012dp-h1680dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class PairingControlsTest {
    private lateinit var activity: ActivityController<Activity>
    private lateinit var service: BridgeService
    private lateinit var panel: SettingsPanel
    private lateinit var pairing: TextView
    private lateinit var saved: Map<String, *>
    private val oldCode = "K7QM-3XRP-9TWD"

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup()
        val context = activity.get()
        val prefs = context.getSharedPreferences("autobridge", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("pairCode", oldCode).putBoolean("pairedByCode", true)
            .putString("ssid", "ExampleTruck").putString("password", "example-pass")
            .putString("bssid", "02:1a:2b:3c:4d:5e").commit()
        saved = prefs.all.toMap()
        // Construct without onCreate: no car service, Bluetooth, relay or native session is started.
        service = Robolectric.buildService(BridgeService::class.java).get()
        ReflectionHelpers.setField(service, "moving", false)
        BridgeService.instance = service
        panel = SettingsPanel(context, {}, {}, {}, {})
        context.setContentView(panel)
        panel.open()
        pairing = ReflectionHelpers.getField(panel, "pairing")
    }

    @After fun tearDown() {
        BridgeService.instance = null
        activity.pause().stop().destroy()
    }

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun assertSavedPairingUnchanged() {
        assertEquals(saved, activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE).all)
        assertEquals(oldCode, Settings(activity.get()).pairCode)
    }

    @Test fun hiddenCodeMatchesDevForLegacyAndCurrentCodesWithoutReplacingEither() {
        val prefs = activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE)
        for (code in listOf(oldCode, "K7QM-3XRP-9TWD-6HVN")) {
            prefs.edit().putString("pairCode", code).commit()
            val before = prefs.all.toMap()
            panel.close(); panel.open()
            val expected = if (code == oldCode) "••••-••••-9TWD" else "••••-••••-••••-6HVN"
            assertEquals(expected, pairing.text.toString())
            assertTrue(pairing.contentDescription.toString().contains("hidden"))
            assertTrue(pairing.performClick())
            assertEquals(code, pairing.text.toString())
            advance(180_000)
            assertEquals(expected, pairing.text.toString())
            panel.close(); panel.open()
            assertEquals(expected, pairing.text.toString())
            assertEquals(before, prefs.all)
            assertEquals(code, Settings(activity.get()).pairCode)
        }
    }

    @Test fun parkedTapShowsTheExistingLegacyCodeAndTalkBackUntilThreeMinutes() {
        assertTrue(pairing.performClick())
        assertEquals(oldCode, pairing.text.toString())
        assertTrue(pairing.contentDescription.toString().contains(oldCode.toCharArray().joinToString(" ")))
        advance(179_999)
        assertEquals(oldCode, pairing.text.toString())
        advance(1)
        assertFalse(pairing.text.toString().contains("K7QM"))
        assertTrue(pairing.contentDescription.toString().contains("hidden"))
        assertSavedPairingUnchanged()
    }

    @Test fun anotherTapRestartsTheWholeThreeMinuteWindow() {
        pairing.performClick()
        advance(120_000)
        pairing.performClick()
        advance(60_000)  // the first tap's timeout must no longer hide the code
        assertEquals(oldCode, pairing.text.toString())
        advance(119_999)
        assertEquals(oldCode, pairing.text.toString())
        advance(1)
        assertFalse(pairing.text.toString().contains("K7QM"))
        assertSavedPairingUnchanged()
    }

    @Test fun drivingOrAnUnknownDrivingStateCannotRevealTheCode() {
        pairing.performClick()
        ReflectionHelpers.setField(service, "moving", true)
        panel.movingChanged()
        assertFalse(pairing.text.toString().contains("K7QM"))
        pairing.performClick()
        assertFalse(pairing.text.toString().contains("K7QM"))
        BridgeService.instance = null
        pairing.performClick()
        assertFalse(pairing.text.toString().contains("K7QM"))
        assertSavedPairingUnchanged()
    }

    @Test fun leavingTheScreenHidesTheCodeWithoutChangingPairingOrHotspot() {
        pairing.performClick()
        panel.shown(false)
        assertFalse(pairing.text.toString().contains("K7QM"))
        advance(180_000)
        assertSavedPairingUnchanged()
    }

    @Test fun detachingAndReopeningDoesNotRestoreARevealedCodeOrItsTimer() {
        pairing.performClick()
        activity.get().setContentView(android.widget.FrameLayout(activity.get()))
        assertFalse(pairing.text.toString().contains("K7QM"))
        activity.get().setContentView(panel)
        panel.open()
        advance(180_001)
        assertFalse(pairing.text.toString().contains("K7QM"))
        pairing.performClick()
        assertEquals(oldCode, pairing.text.toString())
        assertSavedPairingUnchanged()
    }

    @Test fun returningToTheAppRequiresAnotherParkedTap() {
        pairing.performClick()
        panel.shown(false)
        advance(20_000)
        panel.shown(true)
        assertTrue(pairing.contentDescription.toString().contains("hidden"))
        pairing.performClick()
        assertEquals(oldCode, pairing.text.toString())
        advance(179_999)
        assertEquals(oldCode, pairing.text.toString())
        advance(2)
        assertTrue(pairing.contentDescription.toString().contains("hidden"))
        assertSavedPairingUnchanged()
    }

    @Test fun aRecreatedPanelUsesTheSameSavedCodeAndStartsHidden() {
        pairing.performClick()
        val replacement = SettingsPanel(activity.get(), {}, {}, {}, {})
        activity.get().setContentView(replacement)
        val replacementCode: TextView = ReflectionHelpers.getField(replacement, "pairing")
        assertTrue(replacementCode.contentDescription.toString().contains("hidden"))
        replacementCode.performClick()
        assertEquals(oldCode, replacementCode.text.toString())
        advance(180_000)
        assertTrue(replacementCode.contentDescription.toString().contains("hidden"))
        assertSavedPairingUnchanged()
    }

    @Test fun accessibilityClickRevealsTheCurrentSixteenCharacterCodeWithoutReplacingIt() {
        val currentCode = "K7QM-3XRP-9TWD-6HVN"
        val prefs = activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE)
        prefs.edit().putString("pairCode", currentCode).commit()
        saved = prefs.all.toMap()
        val node = pairing.createAccessibilityNodeInfo()
        assertTrue(node.isClickable)
        assertTrue(node.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK))
        assertTrue(pairing.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(currentCode, pairing.text.toString())
        assertTrue(pairing.contentDescription.toString().contains(currentCode.toCharArray().joinToString(" ")))
        advance(180_000)
        assertFalse(pairing.contentDescription.toString().contains("K 7 Q M"))
        assertEquals(saved, prefs.all)
        assertEquals(currentCode, Settings(activity.get()).pairCode)
    }

    @Test fun anUnknownServiceAfterResumeHidesAnAlreadyShownCode() {
        pairing.performClick()
        BridgeService.instance = null
        panel.shown(true)
        assertTrue(pairing.contentDescription.toString().contains("hidden"))
        pairing.performClick()
        assertTrue(pairing.contentDescription.toString().contains("hidden"))
        assertSavedPairingUnchanged()
    }

    private fun allText(view: View): List<String> =
        (if (view is TextView) listOf(view.text.toString()) else emptyList()) +
            (if (view is ViewGroup) (0 until view.childCount).flatMap { allText(view.getChildAt(it)) } else emptyList())

    private fun tapThroughPanel() {
        val metrics = activity.get().resources.displayMetrics
        panel.measure(View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
        pairing.requestRectangleOnScreen(Rect(0, 0, pairing.width, pairing.height), true)
        val visible = Rect()
        assertTrue("Pairing control must be reachable in this layout", pairing.getGlobalVisibleRect(visible))
        assertTrue("Pairing target must have nonzero visible area", visible.width() > 0 && visible.height() > 0)
        println("PAIRING_TARGET make=${Settings(activity.get()).make} viewport=${metrics.widthPixels}x${metrics.heightPixels} visible=$visible heightDp=${visible.height() / metrics.density}")
        val rootPosition = IntArray(2).also { panel.getLocationOnScreen(it) }
        val x = visible.exactCenterX() - rootPosition[0]
        val y = visible.exactCenterY() - rootPosition[1]
        val now = SystemClock.uptimeMillis()
        for ((action, offset) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 50L)) {
            val event = MotionEvent.obtain(now, now + offset, action, x, y, 0)
            try { assertTrue(panel.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(oldCode, pairing.text.toString())
        assertFalse(allText(panel).any { it.equals("New code", ignoreCase = true) })
        assertSavedPairingUnchanged()
    }

    @Test fun sierraLayoutRevealsWithOneShortTouchAndHasNoNewCodeButton() = tapThroughPanel()

    @Test @Config(qualifiers = "w2400dp-h900dp-land-mdpi")
    fun chevroletAndCadillacLayoutsRevealWithOneShortTouchAndHaveNoNewCodeButton() {
        for (make in listOf("Chevrolet", "Cadillac")) {
            Settings(activity.get()).make = make
            saved = activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE).all.toMap()
            panel = SettingsPanel(activity.get(), {}, {}, {}, {})
            activity.get().setContentView(panel)
            panel.open()
            pairing = ReflectionHelpers.getField(panel, "pairing")
            tapThroughPanel()
        }
    }
}
