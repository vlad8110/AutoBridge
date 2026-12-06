package dev.autobridge.phone

import android.content.Context
import android.net.DhcpInfo
import android.net.wifi.WifiManager
import dev.autobridge.Pairing
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWifiInfo
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 35])
class BackgroundWifiTest {
    private lateinit var service: RelayService
    private lateinit var codes: List<String>
    private val a = WifiDetails("Truck-A", "02:1a:2b:3c:4d:5a", 5805, 0x0101A8C0)
    private val b = a.copy(ssid = "Truck-B", bssid = "02:1a:2b:3c:4d:5b")
    private val hidden = a.copy(ssid = "<unknown ssid>", bssid = "02:00:00:00:00:00")

    @Before fun setUp() {
        // Attach a real service context without opening its production listening ports.
        service = Robolectric.buildService(RelayService::class.java).get()
        for (name in listOf("pairing", "hotspots", "lastHotspot", "truckHotspots"))
            service.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        codes = listOf("K7QM-3XRP-9TWD") + List(13) { Pairing.newCode() }
        codes.forEach { WifiDetails.addPairCode(service, it) }
        WifiDetails.setPassword(service, a.ssid, "password-a")
        WifiDetails.setPassword(service, b.ssid, "password-b")
        WifiDetails.rememberFor(service, codes.first(), a)
        WifiDetails.rememberFor(service, codes.last(), b)
        WifiDetails.remember(service, a)
        network(hidden)
    }

    private fun network(d: WifiDetails) {
        val info = ShadowWifiInfo.newInstance()
        shadowOf(info).apply { setSSID(d.ssid); setBSSID(d.bssid); setFrequency(d.frequencyMhz); setNetworkId(1) }
        shadowOf(service.getSystemService(WifiManager::class.java)).apply {
            setConnectionInfo(info)
            setDhcpInfo(DhcpInfo().apply { gateway = d.gateway })
        }
    }

    private fun reply(code: String?): Pair<ByteArray, String> {
        val address = InetAddress.getByName("127.0.0.1")
        val key = code?.let {
            RelayService::class.java.declaredClasses.single { it.simpleName == "SetupKey" }
                .getDeclaredConstructor(InetAddress::class.java, InetAddress::class.java, String::class.java)
                .apply { isAccessible = true }.newInstance(address, address, it)
        }
        RelayService::class.java.getDeclaredField("setupKey").apply { isAccessible = true }.set(service, key)
        val method = RelayService::class.java.getDeclaredMethod("sendSetup", Socket::class.java).apply { isAccessible = true }
        val worker = Executors.newSingleThreadExecutor()
        val nonce = Pairing.nonce()
        try {
            ServerSocket(0, 1, address).use { server ->
                val request = worker.submit { server.accept().use { method.invoke(service, it) } }
                val text = Socket(address, server.localPort).use { socket ->
                    socket.soTimeout = 3000
                    socket.getOutputStream().apply { write(nonce); flush() }
                    socket.getInputStream().readBytes().toString(Charsets.UTF_8)
                }
                request.get(3, TimeUnit.SECONDS)
                assertTrue(text.toByteArray(Charsets.UTF_8).size <= 1024)
                return nonce to text
            }
        } finally { worker.shutdownNow() }
    }

    @Test fun eachProvedTruckGetsItsOwnHotspotWhileNamesAreHidden() {
        val saved = WifiDetails.pairCodes(service)
        val passwords = service.getSharedPreferences("hotspots", Context.MODE_PRIVATE).all.toMap()
        // Separate sequential sessions on separate truck-owned hotspots, even when router/channel match.
        for ((code, details, password) in listOf(Triple(codes.last(), b, "password-b"), Triple(codes.first(), a, "password-a"))) {
            val (nonce, signed) = reply(code)
            val checked = Pairing.checkSetup(code, nonce, signed)
            assertTrue(checked.second)
            assertTrue(checked.first.startsWith(details.setupMessage(password)))
            assertEquals(details, WifiDetails.rememberedFor(service, code))
        }
        assertEquals(saved, WifiDetails.pairCodes(service))
        assertEquals(passwords, service.getSharedPreferences("hotspots", Context.MODE_PRIVATE).all)
    }

    @Test fun missingIdentityOrAnotherNetworkCannotUsePerTruckCache() {
        assertTrue(reply(null).second.startsWith("AUTOBRIDGE-WIFI-ERROR\n"))
        network(hidden.copy(gateway = 0x0100A8C0))
        assertTrue(reply(codes.first()).second.startsWith("AUTOBRIDGE-WIFI-ERROR\n"))
        network(hidden.copy(frequencyMhz = 2437))
        assertTrue(reply(codes.first()).second.startsWith("AUTOBRIDGE-WIFI-ERROR\n"))
        assertEquals(a, WifiDetails.rememberedFor(service, codes.first()))
        assertEquals(b, WifiDetails.rememberedFor(service, codes.last()))
    }

    @Test fun hiddenReadCannotReplaceCacheAndOnlyForgetClearsIt() {
        WifiDetails.rememberFor(service, codes.first(), hidden)
        assertEquals(a, WifiDetails.rememberedFor(service, codes.first()))
        assertEquals(codes, WifiDetails.pairCodes(service))
        WifiDetails.forgetPairCodes(service)
        assertNull(WifiDetails.rememberedFor(service, codes.first()))
        assertNull(WifiDetails.rememberedFor(service, codes.last()))
        assertTrue(WifiDetails.pairCodes(service).isEmpty())
        assertEquals("password-a", WifiDetails.password(service, a.ssid))
        assertEquals("password-b", WifiDetails.password(service, b.ssid))
    }

    @Test fun endingTheRelayClearsIdentityWithoutRemovingSavedTrucks() {
        reply(codes.first()) // Install the same identity a successful handshake supplies.
        RelayService::class.java.getDeclaredField("sessions").apply { isAccessible = true }.setInt(service, 1)
        val codeField = RelayService::class.java.getDeclaredField("truckCode").apply { isAccessible = true }
        codeField.set(null, codes.first())
        RelayService.aaRunning = true
        fun sockets(): Pair<Socket, Socket> = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use {
            val client = Socket(it.inetAddress, it.localPort).apply { soTimeout = 3000 }
            client to it.accept()
        }
        val aa = sockets(); val truck = sockets()
        try {
            RelayService::class.java.getDeclaredMethod("pipe", Socket::class.java, Socket::class.java, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(service, aa.second, truck.second, 1)
            DataOutputStream(aa.first.getOutputStream()).apply { writeUTF("still connected"); flush() }
            assertEquals("still connected", DataInputStream(truck.first.getInputStream()).readUTF())
            aa.first.close()
            val keyField = RelayService::class.java.getDeclaredField("setupKey").apply { isAccessible = true }
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while ((keyField.get(service) != null || RelayService.truckCode != null || RelayService.aaRunning) &&
                System.nanoTime() < end) Thread.sleep(10)
            assertNull(keyField.get(service))
            assertNull(RelayService.truckCode)
            assertFalse(RelayService.aaRunning)
            assertEquals(codes, WifiDetails.pairCodes(service))
            assertEquals(a, WifiDetails.rememberedFor(service, codes.first()))
            assertEquals(b, WifiDetails.rememberedFor(service, codes.last()))
        } finally {
            listOf(aa.first, aa.second, truck.first, truck.second).forEach { runCatching { it.close() } }
            codeField.set(null, null)
            RelayService.aaRunning = false
        }
    }
}
