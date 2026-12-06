package dev.autobridge.phone

import android.app.Dialog
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.autobridge.Pairing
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
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class SavedTruckAdditionTest {
    private lateinit var activity: ActivityController<MainActivity>
    private lateinit var oldCodes: List<String>
    private lateinit var hotspotsBefore: Map<String, Map<String, *>>
    private val preferenceNames = listOf("hotspots", "lastHotspot")

    @Before fun setUp() {
        activity = Robolectric.buildActivity(MainActivity::class.java)
        oldCodes = listOf("K7QM-3XRP-9TWD") + List(13) { Pairing.newCode() }
        RelayService.aaRunning = true
        activity.setup()
        saveCodes(mapOf("codes" to oldCodes.joinToString("\n")))
        activity.get().getSharedPreferences("hotspots", Context.MODE_PRIVATE).edit().clear().apply {
            oldCodes.indices.forEach { putString("Truck-$it", "test-password-$it") }
        }.commit()
        WifiDetails.remember(activity.get(), WifiDetails("Truck-0", "02:1a:2b:3c:4d:5e", 5805, 0x0101A8C0))
        hotspotsBefore = hotspotPreferences()
    }

    @After fun tearDown() {
        ShadowDialog.getLatestDialog()?.dismiss()
        RelayService.aaRunning = false
        activity.pause().stop().destroy()
    }

    private fun saveCodes(values: Map<String, String>) {
        activity.get().getSharedPreferences("pairing", Context.MODE_PRIVATE).edit().clear().apply {
            values.forEach { (key, value) -> putString(key, value) }
        }.commit()
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    private fun addThroughPhoneScreen(code: String) {
        MainActivity::class.java.getDeclaredMethod("editCode").apply { isAccessible = true }.invoke(activity.get())
        val editor: Dialog = ShadowDialog.getLatestDialog()
        val views = descendants(editor.window!!.decorView).toList()
        views.filterIsInstance<EditText>().single().setText(code)
        views.filterIsInstance<TextView>().single { it.text.toString() == "Add" }.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(editor.isShowing)
    }

    private fun hotspotPreferences() = preferenceNames.associateWith {
        activity.get().getSharedPreferences(it, Context.MODE_PRIVATE).all.toMap()
    }

    private fun assertHotspotsAndSessionPreserved() {
        assertEquals(hotspotsBefore, hotspotPreferences())
        assertTrue(RelayService.aaRunning)
    }

    /** Real, sequential socket handshakes represent each truck on its own hotspot; no Android Wi-Fi is simulated. */
    private fun assertEveryTruckCanReconnect(expected: List<String>) {
        val loaded = WifiDetails.pairCodes(activity.get())
        val worker = Executors.newSingleThreadExecutor()
        try {
            for ((index, code) in expected.withIndex()) {
                ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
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
                    val proved = result.get(3, TimeUnit.SECONDS)
                    assertEquals(code, proved)
                    val message = WifiDetails("Truck-$index", "02:1a:2b:3c:4d:5e", 5805)
                        .setupMessage("test-password-$index")
                    val nonce = Pairing.nonce()
                    val reply = Pairing.signSetup(WifiDetails.setupCodes(loaded, proved), nonce, message)
                    assertTrue(reply.toByteArray(Charsets.UTF_8).size <= 1024)
                    assertEquals(message to true, Pairing.checkSetup(code, nonce, reply))
                }
            }
        } finally { worker.shutdownNow() }
        assertEquals(loaded, WifiDetails.pairCodes(activity.get()))
    }

    @Test fun addingFifthTruckKeepsEveryExistingCodeAndHotspot() {
        val existing = oldCodes.take(4)
        saveCodes(mapOf("codes" to existing.joinToString("\n")))
        val added = Pairing.newCode()
        addThroughPhoneScreen(added)

        assertEquals(existing + added, WifiDetails.pairCodes(activity.get()))
        assertHotspotsAndSessionPreserved()
        assertEveryTruckCanReconnect(existing + added)
    }

    @Test fun addingToOldSeparateEntriesKeepsAllFourteenTrucks() {
        saveCodes(oldCodes.associateWith { it })
        val existing = WifiDetails.pairCodes(activity.get())
        val added = Pairing.newCode()
        addThroughPhoneScreen(added)

        assertEquals(existing + added, WifiDetails.pairCodes(activity.get()))
        val stored = activity.get().getSharedPreferences("pairing", Context.MODE_PRIVATE).all
        assertEquals(existing + added, WifiDetails.savedCodes(stored))
        assertEquals(oldCodes.toSet() + added, WifiDetails.pairCodes(activity.get()).toSet())
        val beforeSetup = WifiDetails.pairCodes(activity.get())
        assertEquals(beforeSetup.asReversed().take(WifiDetails.MAX_CODES), WifiDetails.setupCodes(beforeSetup, null))
        assertEquals(15, WifiDetails.pairCodes(activity.get()).size)
        assertHotspotsAndSessionPreserved()
        assertEveryTruckCanReconnect(existing + added)
    }

    @Test fun reenteringAnOlderCodeKeepsEveryOtherTruckWithoutDuplicates() {
        val older = oldCodes.first()
        addThroughPhoneScreen(older)

        assertEquals(oldCodes.drop(1) + older, WifiDetails.pairCodes(activity.get()))
        assertEquals(14, WifiDetails.pairCodes(activity.get()).distinct().size)
        assertHotspotsAndSessionPreserved()
        assertEveryTruckCanReconnect(oldCodes)
    }

    @Test fun addingTruckKeepsAnAuthenticatedConnectionOpen() {
        val worker = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val existingConnection = worker.submit<String?> {
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val proved = Pairing.phone(socket, oldCodes, emptyList())
                        val input = DataInputStream(socket.getInputStream())
                        val output = DataOutputStream(socket.getOutputStream())
                        repeat(2) { output.writeUTF(input.readUTF()); output.flush() }
                        proved
                    }
                }
                Socket(server.inetAddress, server.localPort).use { socket ->
                    socket.soTimeout = 5000
                    assertEquals(Pairing.Result.CODE, Pairing.truck(socket, oldCodes.first(), "", false))
                    val input = DataInputStream(socket.getInputStream())
                    val output = DataOutputStream(socket.getOutputStream())
                    output.writeUTF("before adding"); output.flush()
                    assertEquals("before adding", input.readUTF())

                    val added = Pairing.newCode()
                    addThroughPhoneScreen(added)
                    output.writeUTF("after adding"); output.flush()
                    assertEquals("after adding", input.readUTF())
                    assertEquals(oldCodes + added, WifiDetails.pairCodes(activity.get()))
                    assertHotspotsAndSessionPreserved()
                }
                assertEquals(oldCodes.first(), existingConnection.get(3, TimeUnit.SECONDS))
            }
        } finally { worker.shutdownNow() }
    }
}
