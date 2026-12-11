package dev.autobridge

import org.junit.Assert.*
import org.junit.Test

class EnergyHistoryTest {
    private val start = 1_800_000_000_000L
    private val drive = Truck(gear = 8, speedMs = 20f, rateMw = 60_000_000f, batteryWh = 100_000f, capacityWh = 200_000f)
    private val parked = drive.copy(gear = 4, speedMs = 0f, rateMw = 0f, chargeState = 3, portConnected = false)
    private val charge = parked.copy(chargeState = 1, portConnected = true, rateMw = -120_000_000f)

    @Test fun driveSeparatesConsumptionRegenAndTimeWeightedSpeed() {
        val h = EnergyHistory()
        h.record(drive, start)
        h.record(drive.copy(rateMw = -30_000_000f), start + 60_000)
        h.record(parked.copy(rateMw = -30_000_000f), start + 120_000)
        val s = h.sessions.single()
        assertEquals(1.0, s.used, 1e-6); assertEquals(0.5, s.recovered, 1e-6); assertEquals(0.5, s.net, 1e-6)
        assertEquals(2400.0, s.meters, 1e-6); assertEquals(20f, s.avgSpeed!!, 1e-6f)
        assertFalse(s.active); assertEquals(120_000L, s.points.last().ms)
    }

    @Test fun aTrafficLightDoesNotEndDriveButParkDoes() {
        val h = EnergyHistory(); h.record(drive, start)
        h.record(drive.copy(speedMs = 0f), start + 10_000)
        assertTrue(h.sessions.single().active)
        h.record(parked, start + 20_000)
        assertFalse(h.sessions.single().active)
        h.record(drive, start + 30_000)
        assertEquals(1, h.sessions.size) // short Park stop resumes, like the existing current trip
        h.record(parked, start + 40_000)
        h.record(drive, start + 40_000 + 4 * 60_000)
        assertEquals(1, h.sessions.size) // 4 minutes in Park: same drive
        h.record(parked, start + 300_000)
        h.record(drive, start + 300_000 + EnergyHistory.NEW_DRIVE_MS + 1)
        assertEquals(2, h.sessions.size) // over 5 minutes in Park: a new drive
    }

    @Test fun chargerPowerNeverBecomesDrivingRegen() {
        val h = EnergyHistory(); h.record(drive, start)
        h.record(charge, start + 60_000)
        h.record(charge.copy(batteryWh = 102_000f), start + 120_000)
        h.record(parked.copy(batteryWh = 102_000f), start + 120_000)
        val d = h.sessions.first(); val c = h.sessions.last()
        assertEquals(EnergyKind.DRIVE, d.kind); assertEquals(0.0, d.recovered, 1e-6)
        assertEquals(EnergyKind.CHARGE, c.kind); assertEquals(2.0, c.recovered, 1e-6)
        assertEquals(2.0, c.added, 1e-6); assertTrue(c.measuredAdded)
        assertEquals(120f, c.peakKw!!, 1e-6f); assertEquals(120f, c.avgKw!!, 1e-6f)
    }

    @Test fun chargeEnergyFallsBackToPowerIfBatteryLevelIsNotShared() {
        val h = EnergyHistory(); val t = charge.copy(batteryWh = null, capacityWh = null)
        h.record(t, start); h.record(t, start + 60_000); h.record(parked.copy(batteryWh = null), start + 60_000)
        val s = h.sessions.single()
        assertEquals(2.0, s.added, 1e-6); assertFalse(s.measuredAdded)
        assertTrue(s.points.all { it.percent == null })
    }

    @Test fun sleepGapIsVisibleAndNeverIntegrated() {
        val h = EnergyHistory(); h.record(drive, start)
        h.record(drive, start + 60_000)
        h.record(drive, start + 300_000)
        val s = h.sessions.single()
        assertEquals(1.0, s.used, 1e-6); assertTrue(s.incomplete)
        assertTrue(s.points.any { it.gap })
    }

    @Test fun persistedActiveDriveResumesWithoutInventingOfflineEnergy() {
        val h = EnergyHistory(); h.record(drive, start); h.record(drive, start + 60_000)
        val saved = EnergyHistory.decode(EnergyHistory.encode(h.sessions))
        assertEquals(h.sessions, saved)
        val restarted = EnergyHistory(saved); restarted.record(drive, start + 90_000)
        assertEquals(1.0, restarted.sessions.single().used, 1e-6)
        assertTrue(restarted.sessions.single().incomplete)
        restarted.record(drive, start + 150_000)
        assertEquals(2.0, restarted.sessions.single().used, 1e-6)
    }

    @Test fun aDriveLeftOpenByACrashIsNotContinuedTheNextDay() {
        val h = EnergyHistory(); h.record(drive, start); h.record(drive, start + 60_000)
        val restarted = EnergyHistory(EnergyHistory.decode(EnergyHistory.encode(h.sessions)))
        restarted.record(drive, start + 24 * 3_600_000L); restarted.record(drive, start + 24 * 3_600_000L + 60_000)
        assertEquals(2, restarted.sessions.size)
        assertFalse(restarted.sessions.first().active); assertEquals(1.0, restarted.sessions.first().used, 1e-6)
        assertEquals(1.0, restarted.sessions.last().used, 1e-6)
    }

    @Test fun missingSpeedOrPowerStayUnknownAndDoNotInventValues() {
        val h = EnergyHistory(); val unknown = drive.copy(speedMs = null, rateMw = null)
        h.record(unknown, start); h.record(unknown, start + 60_000)
        val s = h.sessions.single()
        assertNull(s.avgSpeed); assertNull(s.peakKw); assertNull(s.peakSpeed)
        assertTrue(s.incomplete); assertEquals(0L, s.powerMs)
        assertTrue(s.points.all { it.kw == null && it.speed == null })
    }

    @Test fun odometerDistanceDoesNotDoubleCountSpeedIntegration() {
        val h = EnergyHistory(); h.record(drive.copy(odometerKm = 100f), start)
        h.record(drive.copy(odometerKm = 101f), start + 60_000)
        h.record(parked.copy(odometerKm = 102f), start + 120_000)
        assertEquals(2000.0, h.sessions.single().meters, 0.1)
    }

    @Test fun historyRetainsExactly30DrivesAnd3ChargesIndependently() {
        val h = EnergyHistory(); var now = start
        repeat(35) {
            h.record(drive, now); h.record(parked, now + 10_000)
            now += EnergyHistory.NEW_DRIVE_MS + 20_000
        }
        repeat(5) {
            h.record(charge, now); h.record(parked, now + 10_000)
            now += EnergyHistory.MAX_GAP_MS + 20_000
        }
        assertEquals(30, h.sessions.count { it.kind == EnergyKind.DRIVE })
        assertEquals(3, h.sessions.count { it.kind == EnergyKind.CHARGE })
        assertEquals(h.sessions, EnergyHistory.decode(EnergyHistory.encode(h.sessions)))
    }

    @Test fun drivePeaksKeepEveryReadingThatThePlotPointsDrop() {
        val h = EnergyHistory()
        h.record(drive, start)
        h.record(drive.copy(rateMw = 200_000_000f), start + 1_200)   // +200 kW, then +20 kW in the same second:
        h.record(drive.copy(rateMw = 20_000_000f), start + 1_700)    // the plot keeps only the +20
        h.record(drive.copy(rateMw = -100_000_000f), start + 2_200)
        h.record(drive.copy(rateMw = -10_000_000f), start + 2_700)
        val s = h.sessions.single()
        assertFalse(s.points.any { it.kw == 200f || it.kw == -100f })
        assertEquals(200f, s.peakKw!!, 0f); assertEquals(-100f, s.peakRegenKw!!, 0f)
        assertEquals(-100f to 200f, livePeaks(s, -10f))                     // the live meter's ticks stay at the real peaks
        assertEquals(h.sessions, EnergyHistory.decode(EnergyHistory.encode(h.sessions)))  // kept across a restart
        val old = EnergyHistory.decode(EnergyHistory.encode(h.sessions).replace(Regex(",?\"peakRegenKw\":[-0-9.E]+"), ""))
        assertEquals(null, old.single().peakRegenKw)                         // drives saved before 0.8.77 still load
        assertEquals(-10f to 200f, livePeaks(old.single(), null))            // and fall back to their points
    }

    @Test fun longDriveBoundsPlotStorageWithoutLosingTotalsOrGaps() {
        val h = EnergyHistory(); h.record(drive, start)
        repeat(4000) { i -> h.record(drive, start + (i + 1) * 1000L + if (i >= 500) 180_000 else 0) }
        val s = h.sessions.single()
        assertTrue(s.points.size <= EnergyHistory.MAX_POINTS); assertTrue(s.points.any { it.gap })
        assertEquals(3999 * 60.0 / 3600, s.used, 0.001)
        assertEquals(h.sessions, EnergyHistory.decode(EnergyHistory.encode(h.sessions)))
    }

    @Test fun corruptOrFutureSavedHistoryIsRejectedInsteadOfSilentlyDiscarded() {
        for (bad in listOf("not json", "{\"version\":2,\"sessions\":[]}", "{\"version\":1,\"sessions\":[{}]}")) {
            assertTrue(runCatching { EnergyHistory.decode(bad) }.isFailure)
        }
        assertEquals(emptyList<EnergySession>(), EnergyHistory.decode(EnergyHistory.encode(emptyList())))
    }

    @Test fun unknownGearNeverCreatesAnImaginaryDrive() {
        val h = EnergyHistory(); h.record(drive.copy(gear = null), start)
        assertTrue(h.sessions.isEmpty())
    }

    @Test fun clockRollbackAcrossRestartKeepsPersistedHistoryReadable() {
        val h = EnergyHistory(); h.record(drive, start); h.record(drive, start + 60_000)
        val restarted = EnergyHistory(EnergyHistory.decode(EnergyHistory.encode(h.sessions)))
        restarted.record(drive, start + 30_000)
        restarted.record(drive, start + 31_000)
        assertEquals(restarted.sessions, EnergyHistory.decode(EnergyHistory.encode(restarted.sessions)))
        assertEquals(1.0 + 1.0 / 60, restarted.sessions.single().used, 1e-6)
    }

    @Test fun rollbackRestartDoesNotResumeFinishedSessions() {
        for (mode in listOf(drive, charge)) {
            val h = EnergyHistory(); h.record(mode, start); h.record(mode, start + 60_000); h.record(parked, start + 120_000)
            val r = EnergyHistory(h.sessions); val boot = start + 120_000 - 3_600_000
            r.record(Truck(), boot); r.record(parked, boot + 1000); r.record(mode, boot + 60_000); r.record(parked, boot + 120_000)
            assertEquals(2, r.sessions.size)
            assertEquals(r.sessions, EnergyHistory.decode(EnergyHistory.encode(r.sessions)))
        }
    }

    @Test fun anObservedShortParkPauseIsNotMissingData() {
        val h = EnergyHistory(); h.record(drive, start); h.record(parked, start + 60_000)
        repeat(60) { h.record(parked, start + 61_000 + it * 1000) }
        h.record(drive, start + 125_000)
        assertEquals(1, h.sessions.size)
        assertFalse(h.sessions.single().incomplete)
        assertTrue(h.sessions.single().points.any { it.gap }) // Park remains a break in the driving curve
    }

    @Test fun connectedChargeWithNoStatePropertyRecordsItsZeroPowerPause() {
        val h = EnergyHistory(); val incoming = charge.copy(chargeState = null)
        h.record(incoming, start); h.record(incoming, start + 1000)
        val idle = incoming.copy(rateMw = 0f)
        repeat(600) { h.record(idle, start + 2000 + it * 1000) }
        val s = h.sessions.single()
        assertTrue(s.active); assertFalse(s.incomplete); assertTrue(s.points.none { it.gap })
        h.record(parked, start + 602_000)
        assertFalse(h.sessions.single().active)
    }

    @Test fun aFullTruckLeftPluggedInEndsTheChargeAfterTenIdleMinutes() {
        val h = EnergyHistory(); val incoming = charge.copy(chargeState = null)
        h.record(incoming, start); h.record(incoming, start + 1000)
        val full = incoming.copy(rateMw = 0f)
        for (i in 0 until 8 * 3600) h.record(full, start + 2000 + i * 1000L) // all night
        val s = h.sessions.single()
        assertFalse(s.active)
        assertTrue("charge ran ${(s.end - s.start) / 60_000} min", s.end - s.start <= EnergyHistory.IDLE_MS + 3000)
    }

    @Test fun aChargeThatFinishedWhileAsleepEndsAtItsLastReading() {
        val h = EnergyHistory()
        h.record(charge, start); h.record(charge, start + 60_000)
        h.record(parked.copy(chargeState = 2, portConnected = true), start + 3 * 86_400_000L)  // woke up days later: full
        val c = h.sessions.single()
        assertFalse(c.active); assertEquals(start + 60_000, c.end)
    }

    @Test fun aNotChargingPauseWithTheCableInStaysOneCharge() {
        val h = EnergyHistory()
        h.record(charge, start); h.record(charge, start + 60_000)
        val paused = charge.copy(chargeState = EnergyHistory.NOT_CHARGING, rateMw = 0f)
        h.record(paused, start + 120_000); h.record(paused, start + 240_000)
        h.record(charge, start + 300_000)
        assertEquals(1, h.sessions.count { it.kind == EnergyKind.CHARGE })
        assertTrue(h.sessions.single().active)
    }

    @Test fun theClockCorrectionStopsOnceTheClockIsRightAgain() {
        val h = EnergyHistory()
        h.record(drive, start); h.record(parked, start + 60_000)
        h.record(parked, start - 3_600_000)  // booted with the clock an hour behind
        h.record(parked, start + 7_200_000)  // synced
        h.record(drive, start + 7_200_000 + EnergyHistory.NEW_DRIVE_MS + 1)
        val newest = h.sessions.last()
        assertEquals(start + 7_200_000 + EnergyHistory.NEW_DRIVE_MS + 1, newest.start)
        assertFalse(newest.incomplete)
    }
}
