package dev.autobridge

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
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
class NewPairCodeTest {
    private lateinit var activity: ActivityController<Activity>
    private lateinit var panel: SettingsPanel
    private lateinit var service: BridgeService
    private lateinit var saved: Map<String, *>
    private lateinit var phoneSaved: Map<String, *>
    private val oldCode = "K7QM-3XRP-9TWD"
    private val prefs get() = activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE)
    private val phonePrefs get() = activity.get().getSharedPreferences("pairing", Context.MODE_PRIVATE)
    private fun nodes(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { nodes(v.getChildAt(it)) } else emptyList()
    private fun button(root: View, label: String): View {
        val word = nodes(root).filterIsInstance<TextView>().single { it.text.toString() == label }
        return generateSequence(word as View) { it.parent as? View }.first { it.isClickable }
    }
    private fun dialog(): Dialog? = ReflectionHelpers.getField(panel, "newCodeDialog")
    private fun openDialog(): Dialog {
        button(panel, "New code").performClick()
        return requireNotNull(dialog()).also { assertTrue(it.isShowing) }
    }
    private fun unchanged() {
        assertEquals(saved, prefs.all); assertEquals(phoneSaved, phonePrefs.all)
        assertEquals(oldCode, Settings(activity.get()).pairCode)
    }
    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().visible()
        prefs.edit().clear().putString("pairCode", oldCode).putBoolean("pairedByCode", true)
            .putString("ssid", "Truck A ").putString("password", "old-password").putString("bssid", "02:1a:2b:3c:4d:5e")
            .putString("eqPreset", "Custom").commit()
        phonePrefs.edit().clear().putString("codes", (listOf(oldCode) + List(15) { "other-truck-$it" }).joinToString("\n")).commit()
        saved = prefs.all.toMap(); phoneSaved = phonePrefs.all.toMap()
        service = Robolectric.buildService(BridgeService::class.java).get()
        ReflectionHelpers.setField(service, "moving", false)
        ReflectionHelpers.setField(service, "phoneIp", "192.0.2.1")
        BridgeService.instance = service
        panel = SettingsPanel(activity.get(), {}, {}, {}, {})
        activity.get().setContentView(panel); panel.open()
    }
    @After fun tearDown() { BridgeService.instance = null; activity.pause().stop().destroy() }

    @Test fun openingAndCancelingKeepCodeHotspotAndExistingConnection() {
        ReflectionHelpers.setField(service, "handle", 42L)
        val d = openDialog(); unchanged()
        assertEquals(42L, ReflectionHelpers.getField<Long>(service, "handle"))
        button(d.window!!.decorView, "Cancel").performClick()
        assertFalse(d.isShowing); unchanged()
        assertEquals("192.0.2.1", ReflectionHelpers.getField<String>(service, "phoneIp"))
        assertEquals(42L, ReflectionHelpers.getField<Long>(service, "handle"))
        ReflectionHelpers.setField(service, "handle", 0L)
    }

    @Test fun confirmationAloneReplacesCodeKeepsHotspotAndRejectsOldProofs() {
        val pairing: TextView = ReflectionHelpers.getField(panel, "pairing")
        pairing.performClick(); assertEquals(oldCode, pairing.text.toString())
        val d = openDialog()
        button(d.window!!.decorView, "New code").performClick()
        val code = Settings(activity.get()).pairCode
        assertNotEquals(oldCode, code)
        assertEquals(code, Pairing.normalize(code))
        assertEquals(saved - "pairCode", prefs.all - "pairCode")
        assertEquals(phoneSaved, phonePrefs.all)
        assertTrue(Settings(activity.get()).pairedByCode)
        assertTrue(pairing.contentDescription.toString().contains("hidden"))
        assertFalse(pairing.contentDescription.toString().contains("K 7 Q M"))
        assertNull(ReflectionHelpers.getField<String?>(service, "phoneIp"))
        val nonce = Pairing.nonce(); val message = "AUTOBRIDGE-WIFI\nTruck A\n02:1a:2b:3c:4d:5e\nold-password\n"
        assertFalse(Pairing.checkSetup(code, nonce, Pairing.signSetup(listOf(oldCode), nonce, message)).second)
        assertTrue(Pairing.checkSetup(code, nonce, Pairing.signSetup(listOf(code), nonce, message)).second)
        assertFalse(d.isShowing)
    }

    @Test fun drivingOrUnknownStateCannotOpenOrConfirmEvenWithoutMovingCallback() {
        ReflectionHelpers.setField(service, "moving", true)
        button(panel, "New code").performClick(); assertNull(dialog()); unchanged()
        BridgeService.instance = null
        button(panel, "New code").performClick(); assertNull(dialog()); unchanged()
        BridgeService.instance = service; ReflectionHelpers.setField(service, "moving", false)
        val d = openDialog()
        ReflectionHelpers.setField(service, "moving", true)
        button(d.window!!.decorView, "New code").performClick(); unchanged(); assertFalse(d.isShowing)
    }

    @Test fun leavingParkDismissesConfirmationAndOldButtonCannotRotate() {
        val d = openDialog(); val confirm = button(d.window!!.decorView, "New code")
        ReflectionHelpers.setField(service, "moving", true); panel.movingChanged()
        assertFalse(d.isShowing)
        confirm.performClick(); unchanged()
    }

    @Test fun leavingAppOrClosingSettingsDismissesWithoutChangingAnything() {
        val d = openDialog(); val confirm = button(d.window!!.decorView, "New code")
        panel.shown(false); assertFalse(d.isShowing)
        confirm.performClick(); unchanged()
        panel.shown(true)
        val next = openDialog(); panel.close(); assertFalse(next.isShowing); unchanged()
    }

    @Test fun confirmationForLegacyPasswordPairingDisablesPasswordFallbackOnlyWhenChosen() {
        prefs.edit().putBoolean("pairedByCode", false).commit(); saved = prefs.all.toMap()
        val d = openDialog(); unchanged()
        button(d.window!!.decorView, "New code").performClick()
        assertNotEquals(oldCode, Settings(activity.get()).pairCode)
        assertTrue(Settings(activity.get()).pairedByCode)
        assertEquals(saved - setOf("pairCode", "pairedByCode"), prefs.all - setOf("pairCode", "pairedByCode"))
        assertEquals(phoneSaved, phonePrefs.all)
    }

    @Test fun pendingConnectionProvedWithOldCodeCannotStartAfterRotation() {
        val pipe = ParcelFileDescriptor.createPipe()
        try {
            val fd = pipe[0].fd
            val d = openDialog(); button(d.window!!.decorView, "New code").performClick()
            ReflectionHelpers.setField(service, "running", true)
            ReflectionHelpers.callInstanceMethod<Void>(service, "startSession",
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, fd),
                ReflectionHelpers.ClassParameter.from(String::class.java, oldCode))
            assertEquals(0L, ReflectionHelpers.getField<Long>(service, "handle"))
            assertEquals(saved - "pairCode", prefs.all - "pairCode")
        } finally { pipe.forEach { runCatching { it.close() } } }
    }
}
