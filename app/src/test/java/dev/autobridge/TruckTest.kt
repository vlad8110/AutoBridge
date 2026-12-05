package dev.autobridge

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TruckTest {
    @Test fun nothingSharedMeansNothingShownOrSent() {
        assertArrayEquals(IntArray(5) { Truck.UNKNOWN }, Truck().toArray())
    }

    @Test fun valuesForAndroidAutoAndTheScreen() {
        val t = Truck(speedMs = 10f, gear = 0x4, parkingBrake = true, batteryWh = 100_000f, capacityWh = 200_000f, rangeM = 321_869f)
        assertArrayEquals(intArrayOf(10_000, 101, 1, 50, 321_869), t.toArray())
    }

    @Test fun aStaleRangeFallsWithTheBattery() {
        // 12/4: the truck said 592 km at 158 kWh and never again; at 113 kWh that is about 423 km, not 592.
        assertEquals(423_312f, Truck.scaledRange(592_000f, 158_030f, 113_000f)!!, 1f)
        assertEquals(592_000f, Truck.scaledRange(592_000f, 158_030f, 158_030f)!!, 0f)
        assertEquals(592_000f, Truck.scaledRange(592_000f, null, 113_000f)!!, 0f)
        assertNull(Truck.scaledRange(null, 158_030f, 113_000f))
        // Bad readings never scale: a NaN or near-empty battery keeps the truck's own range.
        assertEquals(592_000f, Truck.scaledRange(592_000f, 158_030f, Float.NaN)!!, 0f)
        assertEquals(592_000f, Truck.scaledRange(592_000f, 500f, 113_000f)!!, 0f)
    }

    @Test fun gears() {
        assertEquals(listOf(0, 102, 101, 100, 1, 9), listOf(0x1, 0x2, 0x4, 0x8, 0x10, 0x1000).map(Truck::aaGear))
        assertNull(Truck.aaGear(0))
        assertNull(Truck(batteryWh = 5f).batteryPercent)  // no capacity, no percentage
    }
}
