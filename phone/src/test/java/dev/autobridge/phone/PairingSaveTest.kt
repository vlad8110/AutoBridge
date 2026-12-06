package dev.autobridge.phone

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 35])
class PairingSaveTest {
    @Test fun concurrentSavesRetainEveryOldTruckAndHotspot() {
        val c = RuntimeEnvironment.getApplication()
        val old = listOf("K7QM-3XRP-9TWD") + List(15) { "old-truck-$it" }
        c.getSharedPreferences("pairing", Context.MODE_PRIVATE).edit().clear().putString("codes", old.joinToString("\n")).commit()
        WifiDetails.setPassword(c, "OldTruck", "old-password")
        WifiDetails.rememberFor(c, old.first(), WifiDetails("OldTruck", "02:1a:2b:3c:4d:5e", 5805))
        val saved = listOf("hotspots", "truckHotspots").associateWith { c.getSharedPreferences(it, Context.MODE_PRIVATE).all.toMap() }
        val added = List(30) { "new-truck-$it" }
        val executor = Executors.newFixedThreadPool(12)
        try {
            executor.invokeAll(added.map { code -> Callable { WifiDetails.addPairCode(c, code) } }).forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals((old + added).toSet(), WifiDetails.pairCodes(c).toSet())
            assertEquals(old.size + added.size, WifiDetails.pairCodes(c).size)
            saved.forEach { (name, values) -> assertEquals(values, c.getSharedPreferences(name, Context.MODE_PRIVATE).all) }
        } finally { executor.shutdownNow() }
    }
}
