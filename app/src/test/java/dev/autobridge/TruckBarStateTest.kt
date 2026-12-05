package dev.autobridge

import org.junit.Assert.*
import org.junit.Test

class TruckBarStateTest {
    private val driving = Truck(gear = 0x8, speedMs = 20f, batteryWh = 66_000f, capacityWh = 100_000f,
        rateMw = -60_000_000f, portOpen = false, portConnected = false, chargeLimit = 80f)

    @Test fun portAlertNeverChangesTheDrivingMeterAndChargingSuppressesIt() {
        val open = driving.copy(portOpen = true)
        assertTrue(BarText.portAlert(open))
        assertEquals(BarText.of(driving, true).meterFrom, BarText.of(open, true).meterFrom)
        assertTrue(BarText.of(open, true).drivingMeter)
        val charging = open.copy(gear = 0x4, chargeState = 1, portConnected = true, rateMw = -8_000_000f)
        assertFalse(BarText.portAlert(charging))
        assertEquals(0.8f, BarText.of(charging, true).meterMark)
    }

    @Test fun parkedHasOnlyBatteryProgressAndLimitExistsOnlyWhileCharging() {
        val parked = driving.copy(gear = 0x4)
        val b = BarText.of(parked, true)
        assertFalse(b.drivingMeter)
        assertEquals(0.66f, b.meterTo)
        assertEquals(-1f, b.meterMark)
        assertEquals("", b.meterRight)
        assertEquals("", b.timeLeft)
        assertEquals("", b.caption)
    }

    @Test fun regenIsImmediatelyLeftOfZeroAndPowerIsToItsRight() {
        val regen = BarText.of(driving, true)
        assertEquals(190f / 820f, regen.meterFrom, 0.0001f)
        assertEquals(250f / 820f, regen.meterTo, 0.0001f)
        val power = BarText.of(driving.copy(rateMw = 120_000_000f), true)
        assertEquals(250f / 820f, power.meterFrom, 0.0001f)
        assertEquals(370f / 820f, power.meterTo, 0.0001f)
    }

    @Test fun equalPowerChangesUseEqualSpaceAndBothLimitsClamp() {
        assertEquals(250f / 820f, BarText.METER_ZERO, 0.0001f)
        assertEquals(0f, BarText.meterAt(-250f), 0.0001f)
        assertEquals(0f, BarText.meterAt(-300f), 0.0001f)
        assertEquals(1f, BarText.meterAt(570f), 0.0001f)
        assertEquals(1f, BarText.meterAt(700f), 0.0001f)
        assertEquals(BarText.meterAt(0f) - BarText.meterAt(-100f), BarText.meterAt(100f) - BarText.meterAt(0f), 0.0001f)
    }

    @Test fun missingBatteryAndSpeedStayUnknownAndTemperatureUsesCelsiusBands() {
        val b = BarText.of(Truck(), false)
        assertEquals("—", b.range); assertEquals("—", b.percent); assertEquals("—", b.mid)
        assertTrue(b.drivingMeter && b.showSpeed)
        assertEquals(BarText.Temperature.COLD, BarText.temperature(-2.0))
        assertEquals(BarText.Temperature.NORMAL, BarText.temperature(11.0))
        assertEquals(BarText.Temperature.HOT, BarText.temperature(33.0))
        assertEquals(BarText.Temperature.NORMAL, BarText.temperature(Double.NaN))
    }

    @Test fun temperatureColorFollowsTheRoundedDisplayInEitherUnit() {
        for (c in listOf(5.0, 5.3)) assertEquals(BarText.Temperature.COLD, BarText.temperature(c))
        for (c in listOf(29.8, 30.0)) assertEquals(BarText.Temperature.HOT, BarText.temperature(c))
        assertEquals(BarText.Temperature.COLD, BarText.temperature(5.2, true)) // 41 F
        assertEquals(BarText.Temperature.HOT, BarText.temperature(29.8, true)) // 86 F
        assertEquals(BarText.Temperature.NORMAL, BarText.temperature(5.6))
        assertEquals(BarText.Temperature.NORMAL, BarText.temperature(29.4))
    }
}
