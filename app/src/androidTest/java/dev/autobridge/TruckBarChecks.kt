package dev.autobridge

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.LinearLayout
import java.io.File
import java.time.LocalDateTime

/** Framework-only emulator checks: real Android layout, Canvas, hit targets and bitmap output. */
class TruckBarChecks : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        try {
            runOnMainSync {
                checkBars()
                EnergyReportChecks.run(ContextThemeWrapper(targetContext, R.style.AutoBridge))
            }
            EnergyReportChecks.hold(this)
            finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "OK: bar, report selectors, cursor, Park guards and timed hold\n") })
        } catch (e: Throwable) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", "FAIL: ${e.stackTraceToString()}\n") })
        }
    }

    private fun checkBars() {
        check(Activity::class.java.isAssignableFrom(targetContext.classLoader.loadClass("androidx.car.app.activity.CarAppActivity"))) {
            "Registered AndroidX car activity is not loadable as an Activity"
        }
        val c = ContextThemeWrapper(targetContext, R.style.AutoBridge)
        val bar = TruckBar(c)
        var weatherClicks = 0; var eqClicks = 0
        bar.onWeather = { weatherClicks++ }; bar.onEq = { eqClicks++ }
        Trip.update { Trip.State(startKm = 100f, wh = 11_818.2f) }
        val base = Truck(gear = 0x8, speedMs = 31.74f, batteryWh = 136_620f, capacityWh = 207_000f,
            rangeM = 555_224f, rateMw = -60_000_000f, chargeState = 3, portOpen = false,
            portConnected = false, chargeLimit = 80f, regen = 3, miles = true, fahrenheit = true, odometerKm = 141.8429f)
        fun sample(temp: Double, code: Int) = Weather.Sample(time = LocalDateTime.now(), temp = temp, feels = temp,
            humidity = 50, dew = 0.0, pressure = 1010.0, visibility = 10_000.0, wind = 10.0, windDir = 0,
            pop = 0, rain = 0.0, code = code)
        val cases = listOf(
            Triple("driving", base.copy(outsideC = -2.22f), sample(-2.22, 73)),
            Triple("parked", base.copy(gear = 0x4, speedMs = 0f, parkingBrake = true, outsideC = 11.11f), sample(11.11, 63)),
            Triple("port-open", base.copy(speedMs = 10.28f, portOpen = true, rateMw = 18_000_000f, outsideC = 33.33f), sample(33.33, 95)),
            Triple("charging", base.copy(gear = 0x4, speedMs = 0f, chargeState = 1, portOpen = true,
                portConnected = true, rateMw = -8_000_000f, chargeSec = 900, currentA = 80f, outsideC = 21.67f), sample(21.67, 0)),
        )
        val out = File(targetContext.filesDir, "truck-bar-checks").apply { mkdirs() }
        val proof = Bitmap.createBitmap(1920, 4 * 230, Bitmap.Config.ARGB_8888)
        val proofCanvas = Canvas(proof)
        proofCanvas.drawColor(android.graphics.Color.BLACK)
        val label = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = WHITE; textSize = 26f }
        for ((index, case) in cases.withIndex()) {
            val (name, truck, sky) = case
            bar.show(truck, sky, name == "driving" || name == "port-open")
            for (width in listOf(1920, 1010, 640)) {
                val height = if (width == 1920) 180 else 136
                bar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                bar.layout(0, 0, width, bar.measuredHeight)
                val row = bar.getChildAt(0) as LinearLayout
                val parts = (0 until row.childCount).map { row.getChildAt(it) }
                check(parts.all { bar.measuredHeight - it.bottom in 1..6 }) { "Gap below the tiles at $name/$width" }
                check(parts[1].width == parts[3].width && parts[0].width == parts[4].width) { "EQ and outside, or the two end tiles, differ in size at $name/$width" }
                check(kotlin.math.abs((parts[2].left + parts[2].right) / 2 - width / 2) <= 2) { "Middle tile off center at $name/$width" }
                check(parts.all { it.width > 0 && it.height > 0 }) { "Empty panel at $name/$width" }
                check(parts.zipWithNext().all { (a, b) -> a.right <= b.left }) { "Overlapping panels at $name/$width" }
                check(parts.last().right <= row.width - row.paddingRight) { "Clipped last panel at $name/$width" }
                // Order: gear and trip, EQ, meter, outside, range. The meter opens reports in Park only.
                check(!parts[0].isClickable && parts[2].isClickable == (truck.gear == 4)) { "Readouts must not have actions" }
                check(parts[4].isClickable && parts[1].isClickable && parts[3].isClickable)
                check(!parts[0].performClick())
                check(parts[4].performClick()); check(parts[1].performClick()); check(parts[3].performClick())
                val bitmap = Bitmap.createBitmap(width, bar.measuredHeight, Bitmap.Config.ARGB_8888)
                bar.draw(Canvas(bitmap))
                File(out, "$name-$width.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (width == 1920) {
                    proofCanvas.drawText(name, 15f, index * 230f + 28f, label)
                    proofCanvas.drawBitmap(bitmap, 0f, index * 230f + 40f, null)
                }
                bitmap.recycle()
            }
        }
        File(out, "four-states.png").outputStream().use { proof.compress(Bitmap.CompressFormat.PNG, 100, it) }
        proof.recycle()
        check(weatherClicks == 12 && eqClicks == 12) { "Actions missing in a state" }
        for ((name, truck) in listOf(
            "speed-112" to base.copy(speedMs = 31.1f, miles = false),
            "neutral-brake" to base.copy(gear = 0x1, speedMs = 0f, parkingBrake = true),
        )) {
            bar.show(truck, sample(20.0, 0), false)
            for (width in listOf(1920, 640)) {
                bar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY))
                bar.layout(0, 0, width, 180)
                val bitmap = Bitmap.createBitmap(width, 180, Bitmap.Config.ARGB_8888)
                bar.draw(Canvas(bitmap))
                File(out, "$name-$width.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
        bar.show(base.copy(portOpen = true, outsideC = 20f), sample(20.0, 0), false)
        val alert = (bar.getChildAt(0) as LinearLayout).getChildAt(3)
        fun flash(on: Boolean): Int {
            val deadline = android.os.SystemClock.uptimeMillis() + 1500
            while (true) {
                val now = android.os.SystemClock.uptimeMillis()
                if ((now / 500 % 2 == 0L) == on && now % 500 < 300) break
                check(now < deadline) { "Port animation clock did not advance" }
                Thread.sleep(20) // test-only: capture opposite phases of the production clock
            }
            val bitmap = Bitmap.createBitmap(alert.width, alert.height, Bitmap.Config.ARGB_8888)
            alert.draw(Canvas(bitmap))
            File(out, "port-alert-${if (on) "on" else "off"}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            bitmap.recycle()
            return pixels.count { android.graphics.Color.red(it) > 140 && android.graphics.Color.green(it) < 100 && android.graphics.Color.blue(it) < 100 }
        }
        check(flash(true) > flash(false) + 5) { "Open port glyph does not flash red" }
        bar.show(base.copy(miles = false, fahrenheit = true), sample(0.0, 0), false)
        val parts = (bar.getChildAt(0) as LinearLayout)
        check(parts.getChildAt(3).contentDescription.contains("32 degrees Fahrenheit")) { "Temperature units coupled to distance" }
        check(parts.getChildAt(1).contentDescription.contains("off"))
        bar.show(Truck(), null, true)
        check(parts.getChildAt(0).contentDescription.contains("—")) { "Unknown battery invented a value" }
        check(parts.getChildAt(3).contentDescription.contains("unavailable"))
    }
}
