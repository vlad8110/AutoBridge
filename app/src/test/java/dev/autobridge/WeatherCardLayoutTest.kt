package dev.autobridge

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Sierra: the hours take only the height they need, the cards above get the rest (owner, 12/10). Silverado keeps its sizes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w2012dp-h1730dp-mdpi")
class WeatherCardLayoutTest {
    private var scale = 0f

    /** The card's rows, top to bottom: alert, details and map, hourly, days. */
    private fun rows(make: String, alert: Boolean): List<View> {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        a.getSharedPreferences("autobridge", Context.MODE_PRIVATE).edit().clear().putString("make", make).commit()
        val h = 1730 - if (make == "GMC") TruckBar.height(a) else 0
        scale = minOf(h / 986f, 2012 / 1006f)
        val card = WeatherCard(a).apply { visibility = View.VISIBLE }
        val page = card.getChildAt(0) as ViewGroup
        page.getChildAt(0).visibility = if (alert) View.VISIBLE else View.GONE
        card.measure(View.MeasureSpec.makeMeasureSpec(2012, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, 2012, h)
        return (0 until page.childCount).map(page::getChildAt).also { assertTrue("days stay on screen", it.last().bottom <= h) }
    }

    @Test fun sierraHoursWrapTheirTextAndTheCardsAboveTakeTheRest() {
        for (alert in listOf(false, true)) {
            val (_, top, hourly, days) = rows("GMC", alert)
            val tile = ((hourly as ViewGroup).getChildAt(2) as ViewGroup).getChildAt(0) as ViewGroup
            assertEquals("no empty space past the 5 px edges", tile.height - 2 * (5 * scale), (tile.getChildAt(3).bottom - tile.getChildAt(0).top).toFloat(), 2f)
            assertTrue(top.height >= 455 * scale)  // never smaller than it was, even with an alert
            assertEquals(12 * scale, (days.top - hourly.bottom).toFloat(), 1f)
        }
    }

    @Test fun silveradoKeepsItsCardSizes() {
        val (_, top, _, _) = rows("Chevrolet", false)
        assertEquals(456 * scale, top.height.toFloat(), 1f)
        val left = (top as ViewGroup).getChildAt(0) as ViewGroup
        assertEquals(220 * scale, left.getChildAt(0).height.toFloat(), 2f)
        assertEquals(97 * scale, left.getChildAt(1).height.toFloat(), 2f)
    }
}
