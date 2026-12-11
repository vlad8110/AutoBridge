package dev.autobridge

import org.junit.Assert.*
import org.junit.Test

class EfficiencyTest {
    private fun drive(id: Long, km: Double, kwh: Double, outsideC: Float?, active: Boolean = false, incomplete: Boolean = false) =
        EnergySession(id, EnergyKind.DRIVE, id, id + 600_000, active, used = kwh, meters = km * 1000, incomplete = incomplete, outsideC = outsideC)

    @Test fun onlyFinishedCompleteDrivesCountOldestFirst() {
        val all = listOf(drive(3, 20.0, 5.0, 5f), drive(1, 10.0, 4.0, null), drive(2, 30.0, 6.0, 20f, active = true),
            drive(4, 10.0, 2.0, 1f, incomplete = true), EnergySession(5, EnergyKind.CHARGE, 5, 6))
        val d = Efficiency.drives(all, miles = false)
        assertEquals(listOf(1L, 3L), d.map { it.session.id })
        assertEquals(2.5f, d[0].perKwh, 1e-4f); assertEquals(4f, d[1].perKwh, 1e-4f)
    }

    @Test fun nearZeroEnergyDrivesAreLeftOut() {
        // 1 km on 1 Wh is out; 25 km/kWh (15.5 mi/kWh) stays; 50 km/kWh (31 mi/kWh) is out in both units.
        val all = listOf(drive(1, 10.0, 4.0, null), drive(2, 1.0, 0.001, null), drive(3, 10.0, .4, null), drive(4, 10.0, .2, null))
        assertEquals(listOf(1L, 3L), Efficiency.drives(all, miles = false).map { it.session.id })
        assertEquals(listOf(1L, 3L), Efficiency.drives(all, miles = true).map { it.session.id })
    }

    @Test fun averageWeighsByDistanceAndTrendRollsOverFive() {
        val d = Efficiency.drives(listOf(drive(1, 10.0, 10.0, 0f), drive(2, 30.0, 10.0, 0f)), miles = false)
        assertEquals(2f, Efficiency.average(d, false)!!, 1e-4f)  // 40 km / 20 kWh, not the mean of 1 and 3
        assertEquals(listOf(1f, 2f), Efficiency.trend(d, false))
        val seven = Efficiency.drives((1L..7L).map { drive(it, it.toDouble(), 1.0, null) }, miles = false)
        assertEquals((3 + 4 + 5 + 6 + 7) / 5f, Efficiency.trend(seven, false).last(), 1e-4f)
    }

    @Test fun trendWeighsByDistanceSoAShortDriveDoesNotSwingIt() {
        // 1 km at 4 km/kWh, then 30 km at 2 km/kWh: 31 km / 15.25 kWh, not the plain mean 3.
        val d = Efficiency.drives(listOf(drive(1, 1.0, .25, null), drive(2, 30.0, 15.0, null)), miles = false)
        assertEquals(31f / 15.25f, Efficiency.trend(d, false).last(), 1e-4f)
    }

    @Test fun seventyFahrenheitEdgeIsExact() {
        val d = Efficiency.drives(listOf(drive(1, 10.0, 2.0, 21.105f), drive(2, 10.0, 2.0, 21.112f)), miles = false)
        assertEquals(listOf(0, 0, 1, 1), Efficiency.bands(d, miles = false, fahrenheit = true).map { it.count })  // 69.99 °F, 70.00 °F
    }

    @Test fun bandsSplitByOutsideTemperatureAndSkipUnknown() {
        val d = Efficiency.drives(listOf(drive(1, 10.0, 5.0, -5f), drive(2, 10.0, 4.0, 0f), drive(3, 10.0, 2.0, 25f), drive(4, 10.0, 2.0, null)), miles = false)
        val b = Efficiency.bands(d, miles = false, fahrenheit = true)
        assertEquals(listOf("Below 32°F", "32–50°F", "50–70°F", "Above 70°F"), b.map { it.label })
        assertEquals(listOf(1, 1, 0, 1), b.map { it.count })
        assertNull(b[2].perKwh); assertEquals(5f, b[3].perKwh!!, 1e-4f)
    }

    @Test fun outsideTemperatureIsSavedAndOldFilesStillLoad() {
        val h = EnergyHistory()
        val t = Truck(gear = 8, speedMs = 20f, rateMw = 60_000_000f, batteryWh = 100_000f, capacityWh = 200_000f, outsideC = 3.5f)
        h.record(t, 1_800_000_000_000L); h.record(t.copy(outsideC = 9f), 1_800_000_060_000L)
        assertEquals(3.5f, h.sessions.single().outsideC!!, 1e-4f)  // the temperature when the drive started
        val back = EnergyHistory.decode(EnergyHistory.encode(h.sessions)).single()
        assertEquals(3.5f, back.outsideC!!, 1e-4f)
        val old = EnergyHistory.encode(listOf(h.sessions.single().copy(outsideC = null)))
        assertFalse(old.contains("outsideC")); assertNull(EnergyHistory.decode(old).single().outsideC)
    }
}
