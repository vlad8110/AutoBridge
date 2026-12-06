package dev.autobridge.phone

import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.autobridge.Pairing
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowDialog
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class PairingConfirmationTest {
    private lateinit var activity: ActivityController<MainActivity>
    private lateinit var codes: List<String>
    private lateinit var saved: Map<String, *>
    private lateinit var dialog: Dialog

    @Before fun setUp() {
        activity = Robolectric.buildActivity(MainActivity::class.java)
        val context = activity.get()
        codes = List(14) { Pairing.newCode() }
        val prefs = context.getSharedPreferences("pairing", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("codes", codes.joinToString("\n")).commit()
        saved = prefs.all.toMap()
        context.getSharedPreferences("hotspots", Context.MODE_PRIVATE).edit()
            .clear().putString("ExampleTruck", "example-pass").commit()
        RelayService.aaRunning = true
        activity.setup()
        MainActivity::class.java.getDeclaredMethod("editCode").apply { isAccessible = true }.invoke(activity.get())
        dialog = ShadowDialog.getLatestDialog()
    }

    @After fun tearDown() {
        if (::dialog.isInitialized) dialog.dismiss()
        RelayService.aaRunning = false
        activity.pause().stop().destroy()
    }

    private fun button(view: View, label: String): TextView? {
        if (view is TextView && view.text.toString() == label) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            button(view.getChildAt(i), label)?.let { return it }
        }
        return null
    }

    private fun askToForget() {
        button(dialog.window!!.decorView, "Forget all")!!.performClick()
        assertEquals(saved, activity.get().getSharedPreferences("pairing", Context.MODE_PRIVATE).all)
        assertTrue(RelayService.aaRunning)
    }

    private fun reopenWith(stored: Map<String, String>) {
        dialog.dismiss()
        val prefs = activity.get().getSharedPreferences("pairing", Context.MODE_PRIVATE)
        val edit = prefs.edit().clear()
        stored.forEach { (key, value) -> edit.putString(key, value) }
        edit.commit()
        saved = prefs.all.toMap()
        MainActivity::class.java.getDeclaredMethod("editCode").apply { isAccessible = true }.invoke(activity.get())
        dialog = ShadowDialog.getLatestDialog()
    }

    private fun confirmForget() {
        askToForget()
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun cancelKeepsAllFourteenSavedPairingsAndTheExistingConnectionState() {
        askToForget()
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(codes, WifiDetails.pairCodes(activity.get()))
        assertEquals(saved, activity.get().getSharedPreferences("pairing", Context.MODE_PRIVATE).all)
        assertTrue(dialog.isShowing)
        assertTrue(RelayService.aaRunning)
    }

    @Test fun dismissingTheConfirmationKeepsEverySavedPairing() {
        askToForget()
        ShadowAlertDialog.getLatestAlertDialog().cancel()
        assertEquals(saved, activity.get().getSharedPreferences("pairing", Context.MODE_PRIVATE).all)
        assertTrue(RelayService.aaRunning)
    }

    @Test fun onlyExplicitConfirmationClearsPairingAndLeavesHotspotAndSessionAlone() {
        confirmForget()
        assertEquals(emptyList<String>(), WifiDetails.pairCodes(activity.get()))
        assertEquals("example-pass", WifiDetails.password(activity.get(), "ExampleTruck"))
        assertTrue(RelayService.aaRunning)
    }

    @Test fun cancelAlsoPreservesTheOldSingleTwelveCharacterCode() {
        val old = "K7QM-3XRP-9TWD"
        reopenWith(mapOf("code" to old))
        askToForget()
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(old), WifiDetails.pairCodes(activity.get()))
        assertEquals(saved, activity.get().getSharedPreferences("pairing", Context.MODE_PRIVATE).all)
        assertTrue(RelayService.aaRunning)
    }

    @Test fun dismissingTheEditorItselfDoesNotChangeSavedCodes() {
        button(dialog.window!!.decorView, "Cancel")!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(saved, activity.get().getSharedPreferences("pairing", Context.MODE_PRIVATE).all)
        assertEquals(codes, WifiDetails.pairCodes(activity.get()))
        assertTrue(RelayService.aaRunning)
    }

    @Test fun explicitForgetRemovesAllOldSeparateEntriesWithoutTouchingHotspotDetails() {
        reopenWith(codes.associateWith { it })
        val hotspot = WifiDetails("ExampleTruck", "02:1a:2b:3c:4d:5e", 5805, 0x0101A8C0)
        WifiDetails.remember(activity.get(), hotspot)
        confirmForget()
        assertTrue(activity.get().getSharedPreferences("pairing", Context.MODE_PRIVATE).all.isEmpty())
        assertEquals(hotspot, WifiDetails.remembered(activity.get()))
        assertEquals("example-pass", WifiDetails.password(activity.get(), "ExampleTruck"))
        assertTrue(RelayService.aaRunning)
    }

    @Test(timeout = 15000) fun cancellingPreservesRealAuthenticationForEveryLegacySavedTruck() {
        reopenWith(codes.associateWith { it })
        askToForget()
        ShadowAlertDialog.getLatestAlertDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val worker = Executors.newSingleThreadExecutor()
        try {
            // Separate, sequential protocol sessions represent separate truck-owned hotspots.
            // Loopback tests the actual pairing protocol, not Android Wi-Fi or a physical truck.
            for ((index, code) in codes.withIndex()) {
                val loaded = WifiDetails.pairCodes(activity.get())
                ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                    val result = worker.submit<String?> {
                        server.accept().use { socket ->
                            socket.soTimeout = 2000
                            Pairing.phone(socket, loaded, emptyList())
                        }
                    }
                    Socket(server.inetAddress, server.localPort).use { socket ->
                        socket.soTimeout = 2000
                        assertEquals(Pairing.Result.CODE, Pairing.truck(socket, code, "", false))
                    }
                    assertEquals(code, result.get(3, TimeUnit.SECONDS))
                    val nonce = Pairing.nonce()
                    val setup = WifiDetails("Truck-$index", "02:1a:2b:3c:4d:5e", 5805).setupMessage("truck-$index-pass")
                    val signed = Pairing.signSetup(WifiDetails.setupCodes(loaded, code), nonce, setup)
                    assertTrue(signed.toByteArray(Charsets.UTF_8).size <= 1024)
                    assertEquals(setup to true, Pairing.checkSetup(code, nonce, signed))
                }
            }
        } finally { worker.shutdownNow() }
        assertEquals(saved, activity.get().getSharedPreferences("pairing", Context.MODE_PRIVATE).all)
        assertTrue(RelayService.aaRunning)
    }
}
