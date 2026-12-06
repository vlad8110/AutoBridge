package dev.autobridge

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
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
import java.time.LocalDate
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34, 35], qualifiers = "w2012dp-h1680dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class WeatherCardTest {
    private lateinit var activity: ActivityController<Activity>
    private lateinit var card: WeatherCard
    private var previousForecast: Weather.Forecast? = null
    private var previousUpdate: (() -> Unit)? = null
    private lateinit var saved: Map<String, *>

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup()
        val prefs = activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("pairCode", "K7QM-3XRP-9TWD").putBoolean("pairedByCode", true)
            .putString("ssid", "MyTruck").putString("password", "old-password").putString("bssid", "02:1a:2b:3c:4d:5e").commit()
        saved = prefs.all.toMap()
        previousForecast = Weather.forecast; previousUpdate = Weather.onUpdate
        ReflectionHelpers.setStaticField(Weather::class.java, "forecast", forecast())
        card = WeatherCard(activity.get())
        activity.get().setContentView(card)
        // Render a supplied forecast without starting live weather/radar downloads.
        card.visibility = View.VISIBLE
        refresh()
    }

    @After fun tearDown() {
        assertEquals(saved, activity.get().getSharedPreferences("autobridge", Context.MODE_PRIVATE).all)
        card.close()
        ReflectionHelpers.setStaticField(Weather::class.java, "forecast", previousForecast)
        Weather.onUpdate = previousUpdate
        activity.pause().stop().destroy()
    }

    private fun forecast(alerts: Boolean = false): Weather.Forecast {
        val today = LocalDate.now()
        fun sample(t: LocalDateTime) = Weather.Sample(t, 10.0, 8.0, 60, 3.0, 1012.0, 16000.0, 12.0, 90, 20, 0.1, 3)
        return Weather.Forecast(sample(LocalDateTime.now()), List(7) { Weather.Daily(today.plusDays(it.toLong()), 3, 10.0 + it, 2.0, 20, 2.0) },
            List(7 * 24) { sample(today.atStartOfDay().plusHours(it.toLong())) }, emptyList(),
            alerts = if (alerts) listOf(Weather.Alert("Wind advisory", "Strong wind", null)) else emptyList())
    }
    private fun refresh() {
        ReflectionHelpers.callInstanceMethod<Void>(card, "show")
        val m = activity.get().resources.displayMetrics
        card.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, m.widthPixels, m.heightPixels)
    }
    private fun nodes(v: View = card): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { nodes(v.getChildAt(it)) } else emptyList()
    private fun text(value: String) = nodes().filterIsInstance<TextView>().single { it.text.toString() == value }
    private fun fieldText(name: String): TextView = ReflectionHelpers.getField(card, name)
    private fun bounds(v: View) = Rect().also { assertTrue(v.getGlobalVisibleRect(it)) }

    @Test fun daysAndAccessibleCloseRemainReachableAtTheBottomWithAndWithoutAlerts() {
        for (alerts in listOf(false, true)) {
            ReflectionHelpers.setStaticField(Weather::class.java, "forecast", forecast(alerts)); refresh()
            val close = text("✕")
            assertEquals("Close", close.contentDescription)
            assertTrue(close.createAccessibilityNodeInfo().isClickable)
            val row = close.parent as ViewGroup
            assertEquals(8, row.childCount)
            val closeBounds = bounds(close)
            assertTrue(closeBounds.top > card.height * .8)
            for (i in 1 until row.childCount) {
                val b = bounds(row.getChildAt(i))
                assertTrue(b.left >= closeBounds.right)
                assertEquals(closeBounds.bottom, b.bottom)
                assertTrue(b.right <= card.width)
            }
            assertFalse(nodes().filterIsInstance<TextView>().any { it.text.toString() == "Weather forecast" })
        }
    }

    @Test fun daySelectionAndUnitsUpdateTheDisplayedForecast() {
        text("°C").performClick()
        val close = text("✕")
        val days = close.parent as ViewGroup
        assertTrue(days.getChildAt(2).performClick())
        assertEquals("11°", fieldText("heroBig").text.toString())
        assertTrue(text("°F").performClick())
        assertEquals("52°", fieldText("heroBig").text.toString())
        assertTrue(text("°C").performClick())
        assertEquals("11°", fieldText("heroBig").text.toString())
        val date = bounds(fieldText("heroWhen"))
        val unit = bounds(text("°C"))
        assertTrue(unit.top >= date.bottom)
    }

    @Test fun closeHidesOnlyTheWeatherOverlayAndReleasesItsUpdateCallback() {
        var called = false
        Weather.onUpdate = { called = true }
        assertTrue(text("✕").performClick())
        assertEquals(View.GONE, card.visibility)
        assertNull(Weather.onUpdate)
        assertFalse(called)
        assertFalse(card.close())
    }

    @Test fun graphDrawsNormalFlatMissingAndSingleTemperatureSeries() {
        val chart: View = ReflectionHelpers.getField(card, "chart")
        val set = chart.javaClass.getDeclaredMethod("set", List::class.java, List::class.java, List::class.java).apply { isAccessible = true }
        for (temps in listOf(emptyList(), listOf(10.0), listOf(Double.NaN, Double.NaN), List(12) { 10.0 }, listOf(-15.0, Double.NaN, 30.0))) {
            set.invoke(chart, temps, List(temps.size) { 0.2 }, List(temps.size) { "rain" })
            val image = Bitmap.createBitmap(chart.width, chart.height, Bitmap.Config.ARGB_8888)
            chart.draw(Canvas(image)); image.recycle()
        }
    }

    @Test fun noForecastStillAllowsClosingWithoutChangingPairingOrHotspot() {
        ReflectionHelpers.setStaticField(Weather::class.java, "forecast", null); refresh()
        assertEquals("Getting the weather…", fieldText("heroCond").text.toString())
        assertTrue(text("✕").performClick())
        assertEquals(View.GONE, card.visibility)
    }
}
