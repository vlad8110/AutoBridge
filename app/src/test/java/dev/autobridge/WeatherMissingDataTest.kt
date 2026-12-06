package dev.autobridge

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.util.Locale

class WeatherMissingDataTest {
    private val today = LocalDate.now()
    private val at = today.atTime(12, 30)
    private fun sample(time: LocalDateTime = at, temp: Double = 10.0) =
        Weather.Sample(time, temp, 8.0, 60, 3.0, 1012.0, 16000.0, 12.0, 90, 20, 0.1, 3)
    private fun day(offset: Long, high: Double = 15.0, low: Double = 5.0) =
        Weather.Daily(today.plusDays(offset), 3, high, low, 20, 2.0)
    private fun forecast(days: List<Weather.Daily> = emptyList(), now: Weather.Sample = sample(), hours: List<Weather.Sample> = emptyList()) =
        Weather.Forecast(now, days, hours, emptyList())
    private fun name(offset: Long) = today.plusDays(offset).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
    private fun days(f: Weather.Forecast?, fahrenheit: Boolean = false): List<Weather.Day> {
        val field = Weather::class.java.getDeclaredField("forecast").apply { isAccessible = true }
        val old = field.get(null)
        try { field.set(null, f); return Weather.days(fahrenheit) }
        finally { field.set(null, old) }
    }

    @Test fun missingTodayDoesNotRenameTomorrowToday() {
        assertEquals(listOf(name(1), name(2)), days(forecast(listOf(day(0, high = Double.NaN), day(1), day(2)))).map { it.name })
    }

    @Test fun forecastStartingTomorrowUsesItsActualWeekday() {
        assertEquals(listOf(name(1)), days(forecast(listOf(day(1)))).map { it.name })
    }

    @Test fun validTodayKeepsItsLabelAndBothUnitConversions() {
        val f = forecast(listOf(day(-1), day(0), day(1)))
        assertEquals(listOf("Today", name(1)), days(f).map { it.name })
        assertEquals(listOf(15, 5), days(f).first().let { listOf(it.high, it.low) })
        assertEquals(listOf(59, 41), days(f, true).first().let { listOf(it.high, it.low) })
    }

    @Test fun daysSkipMissingHighLowAndInfiniteTemperatures() {
        val f = forecast(listOf(day(0, high = Double.NaN), day(1, low = Double.NaN),
            day(2, high = Double.POSITIVE_INFINITY), day(3, low = Double.NEGATIVE_INFINITY), day(4)))
        assertEquals(listOf(name(4)), days(f).map { it.name })
    }

    @Test fun fiveDayLimitCountsValidDaysAfterFiltering() {
        val f = forecast((0L..9L).map { day(it, high = if (it % 2 == 0L) Double.NaN else 15.0) })
        assertEquals(listOf(1L, 3L, 5L, 7L, 9L).map(::name), days(f).map { it.name })
    }

    @Test fun emptyAndEntirelyMissingDailyForecastsStayEmpty() {
        assertTrue(days(null).isEmpty())
        assertTrue(days(forecast()).isEmpty())
        assertTrue(days(forecast(listOf(day(0, low = Double.NaN)))).isEmpty())
    }

    @Test fun hourlyGapsAreSkippedWithoutRelabelingOrReducingTheValidHourLimit() {
        val f = forecast(hours = (1L..6L).map { sample(at.plusHours(it), if (it <= 2) Double.NaN else 10.0 + it) })
        val hours = Weather.hours(false, true, at, f)
        assertEquals(listOf("Now", "15:30", "16:30", "17:30", "18:30"), hours.map { it.name })
        assertEquals(listOf(10, 13, 14, 15, 16), hours.map { it.temp })
    }

    @Test fun invalidCurrentHourFallsBackToSavedCurrentReading() {
        val f = forecast(now = sample(at.minusHours(2), 7.0), hours = listOf(sample(at.minusMinutes(30), Double.NaN)))
        val hours = Weather.hours(true, false, at, f)
        assertEquals(listOf("Now"), hours.map { it.name })
        assertEquals(45, hours.single().temp)
    }

    @Test fun noValidCurrentReadingOmitsNowButKeepsLaterHours() {
        val f = forecast(now = sample(temp = Double.NaN), hours = listOf(sample(at.plusHours(1), 12.0)))
        val hours = Weather.hours(true, false, at, f)
        assertEquals(listOf("1 PM"), hours.map { it.name })
        assertEquals(54, hours.single().temp)
    }

    @Test fun hourlyInfinityIsAlsoSkipped() {
        val f = forecast(now = sample(temp = Double.POSITIVE_INFINITY),
            hours = listOf(sample(at.plusHours(1), Double.NEGATIVE_INFINITY), sample(at.plusHours(2), 0.0)))
        assertEquals(listOf("14:30"), Weather.hours(false, true, at, f).map { it.name })
    }

    @Test fun noValidHourlyDataReturnsEmptyInsteadOfConvertingMissingValues() {
        assertTrue(Weather.hours(false, true, at, null).isEmpty())
        val f = forecast(now = sample(temp = Double.NaN), hours = listOf(sample(at.plusHours(1), Double.NaN)))
        assertTrue(Weather.hours(false, true, at, f).isEmpty())
    }
}
