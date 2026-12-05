package dev.autobridge

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Example telemetry rendered by the actual report views, with real selectors and graph touch events. */
internal object EnergyReportChecks {
    fun fixtures(): List<EnergySession> {
        val day = LocalDate.of(2026, 12, 3).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        // Smooth example telemetry: a 45-minute drive sampled every 10 s, with town stretches, a highway run and gentle noise.
        fun bump(t: Double, at: Double, width: Double) = kotlin.math.exp(-((t - at) / width).let { it * it })
        val drives = (0 until 30).map { i ->
            val begin = day - i * 86_400_000L + (9 * 60 + 12) * 60_000
            val n = 270
            val mph = (0..n).map { j ->
                val t = j / 6.0 // minutes
                val ends = (t / 2.5).coerceAtMost(1.0) * ((45 - t) / 3.0).coerceIn(0.0, 1.0)
                val v = 26 + 7 * kotlin.math.sin(t / 2.2 + i) + 5 * kotlin.math.sin(t / 0.45 + 2 * i) + 24 * bump(t, 28.0, 5.0) + 6 * bump(t, 13.0, 2.5)
                (v * ends).coerceAtLeast(0.0)
            }
            val raw = mph.indices.map { j ->
                val dv = if (j == 0) 0.0 else mph[j] - mph[j - 1]
                val kw = (if (mph[j] < 1) 0.0 else 3 + 0.38 * mph[j] + 14 * dv + 2.0 * kotlin.math.sin(j * 1.7) + 1.5 * kotlin.math.sin(j * 0.61)).coerceAtLeast(-45.0)
                EnergyPoint(j * 10_000L, kw.toFloat(), (mph[j] / 2.23694).toFloat(), 66f - j / 45f)
            }
            val used = raw.dropLast(1).sumOf { maxOf(0f, it.kw!!).toDouble() / 360 }
            val regen = raw.dropLast(1).sumOf { maxOf(0f, -it.kw!!).toDouble() / 360 }
            val meters = raw.dropLast(1).sumOf { it.speed!!.toDouble() * 10 }
            val points = raw.map { p -> p.copy(kw = (p.kw!! * if (p.kw > 0) (14.2 + i * 0.1) / used else 2.4 / regen).toFloat(), speed = (p.speed!! * 41_842.9 / meters).toFloat()) }
            EnergySession(begin, EnergyKind.DRIVE, begin, begin + 2_700_000, false, points, 14.2 + i * 0.1, 2.4,
                41_842.9, 41_842.9, 2_700_000, 2_700_000, points.maxOf { it.kw!! }, points.maxOf { it.speed!! }, 136_620f, 124_820f)
        }
        // Charging: a fast ramp, a 347 kW plateau and smooth tapers, every 0.5% of battery.
        val knots = listOf(10.0 to 190.0, 11.0 to 340.0, 12.0 to 347.0, 28.0 to 347.0, 33.0 to 302.0, 47.0 to 298.0, 64.0 to 148.0, 72.0 to 178.0, 80.0 to 125.0)
        fun curve(pct: Double): Double {
            val k = knots.zipWithNext().first { pct <= it.second.first || it == knots.zipWithNext().last() }
            val f = ((pct - k.first.first) / (k.second.first - k.first.first)).coerceIn(0.0, 1.0)
            return k.first.second + (k.second.second - k.first.second) * (1 - kotlin.math.cos(f * Math.PI)) / 2
        }
        val charges = (0 until 3).map { i ->
            val begin = day - i * 86_400_000L + 14 * 3_600_000
            var elapsed = 0L
            var previousKw = 190f
            val points = (0..140).map { j ->
                val pct = 10f + j * 0.5f
                val kw = (curve(pct.toDouble()) * (1 - i * 0.1) + 1.2 * kotlin.math.sin(j * 0.9) + 0.8 * kotlin.math.sin(j * 2.3 + i)).toFloat()
                if (j > 0) elapsed += (145.0 / 140 / previousKw * 3_600_000).toLong()
                previousKw = kw
                EnergyPoint(elapsed, -kw, 0f, pct)
            }
            EnergySession(begin, EnergyKind.CHARGE, begin, begin + elapsed, false, points, recovered = 145.0, powerMs = elapsed,
                peakKw = points.maxOf { -it.kw!! }, firstWh = 20_700f, lastWh = 165_700f)
        }
        return (drives + charges).sortedBy { it.end }
    }

    fun run(context: Context) {
        val previous = BridgeService.latestTruck
        val parked = Truck(gear = 4, speedMs = 0f, batteryWh = 136_620f, capacityWh = 207_000f, rangeM = 555_224f, miles = true, fahrenheit = true, outsideC = 21.67f)
        BridgeService.latestTruck = parked
        val source = fixtures()
        var records = source
        val report = EnergyReport(context) { records }
        fun part(name: String) = EnergyReport::class.java.getDeclaredField(name).apply { isAccessible = true }.get(report) as View
        val out = File(context.filesDir, "report-checks").apply { mkdirs() }
        fun draw(name: String, width: Int = 1920, height: Int = 1400) {
            report.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            report.layout(0, 0, width, height)
            save(report, File(out, name), width, height)
        }
        try {
            report.open(EnergyKind.DRIVE)
            check(report.visibility == View.VISIBLE)
            val table = part("comparison") as android.widget.LinearLayout
            check(table.childCount == 1 + 3 * 2) { "Drive table should list the last 3 drives" }
            val row = table.getChildAt(1)
            report.truck(parked)
            check(table.getChildAt(1) === row) { "Unchanged 1-second tick recreated the focused drive row" }
            draw("drive-report.png")
            check(part("note").bottom <= report.height - 8) { "Drive footnote is clipped before scrolling" }
            val power = part("power"); val strip = part("strip")
            val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, power.width * 0.65f, power.height * 0.5f, 0)
            check(power.onTouchEvent(down)); down.recycle()
            val cursor = EnergyReport::class.java.getDeclaredField("cursor").apply { isAccessible = true }.get(report) as Long
            check(cursor > 0 && (part("inspection") as TextView).text.contains("Speed"))
            val before = (part("inspection") as TextView).text.toString()
            check(power.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            check(before != (part("inspection") as TextView).text.toString())
            draw("drive-cursor.png")
            // Zoomed in (as a pinch leaves it), the strip moves the window and Reset zoom brings back the whole drive.
            fun window() = listOf("winA", "winB").map { EnergyReport::class.java.getDeclaredField(it).apply { isAccessible = true }.getFloat(report) }
            fun setWindow(a: Float, b: Float) = listOf("winA" to a, "winB" to b).forEach { (k, v) -> EnergyReport::class.java.getDeclaredField(k).apply { isAccessible = true }.setFloat(report, v) }
            setWindow(.3f, .5f); report.refresh()
            check(window() == listOf(.3f, .5f)) { "Refreshing the same drive lost the zoom" }
            check(part("resetZoom").visibility == View.VISIBLE) { "Reset zoom hidden while zoomed" }
            draw("drive-zoom.png")
            val drag = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, strip.width * 0.85f, strip.height * 0.6f, 0)
            check(strip.onTouchEvent(drag)); drag.recycle()
            check(window()[0] > .5f && kotlin.math.abs(window()[1] - window()[0] - .2f) < .001f) { "Strip did not move the zoom window: ${window()}" }
            part("resetZoom").performClick()
            check(window() == listOf(0f, 1f) && part("resetZoom").visibility == View.GONE) { "Reset zoom did not show the whole drive" }
            table.getChildAt(5).performClick()
            check(EnergyReport::class.java.getDeclaredField("selectedId").apply { isAccessible = true }.get(report) == source.filter { it.kind == EnergyKind.DRIVE }.sortedByDescending { it.start }[2].id) { "Tapping a drive row did not select it" }
            draw("drive-day.png")
            part("chargeTab").performClick()
            check(window() == listOf(0f, 1f)) { "Charging opened zoomed" }
            draw("charge-soc.png")
            @Suppress("UNCHECKED_CAST")
            val metricViews = EnergyReport::class.java.getDeclaredField("metricValues").apply { isAccessible = true }.get(report) as List<TextView>
            val energyView = metricViews[1]
            val currentId = records.filter { it.kind == EnergyKind.CHARGE }.maxBy { it.start }.id
            records = source.map { if (it.id == currentId) it.copy(lastWh = it.lastWh!! + 1000) else it }
            report.truck(parked)
            check(metricViews[1] === energyView && energyView.text.contains("146")) { "Live charge update recreated accessible metric views" }
            records = source; report.truck(parked)
            val chargeTouch = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, power.width * 0.6f, 100f, 0)
            check(power.onTouchEvent(chargeTouch)); chargeTouch.recycle()
            check(!(part("inspection") as TextView).text.startsWith("0:00")) { "Charging cursor did not move" }
            draw("charge-cursor.png")
            fun grayPixels(): Int {
                val bitmap = Bitmap.createBitmap(power.width, power.height, Bitmap.Config.ARGB_8888)
                power.draw(Canvas(bitmap))
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val count = pixels.indices.count { index ->
                    val xx = index % bitmap.width; val yy = index / bitmap.width; val color = pixels[index]
                    val r = android.graphics.Color.red(color); val g = android.graphics.Color.green(color); val b = android.graphics.Color.blue(color)
                    xx > bitmap.width / 10 && xx < bitmap.width * .95 && yy > bitmap.height * .2 && yy < bitmap.height * .85 && r in 115..195 && kotlin.math.abs(r - g) < 12 && kotlin.math.abs(g - b) < 12
                }
                bitmap.recycle(); return count
            }
            check(EnergyReport::class.java.getDeclaredField("compare").apply { isAccessible = true }.getBoolean(report)) { "Previous charge is not shown" }
            check(grayPixels() > 50) { "Previous-charge dashed curve is not visible" }
            draw("charge-compare.png")
            part("timeTab").performClick()
            check((part("inspection") as TextView).text.contains("kW"))
            draw("charge-time.png")
            for (width in listOf(1010, 640)) draw("charge-$width.png", width, 900)
            report.truck(parked.copy(gear = 8)); check(report.visibility == View.GONE) { "Report stayed open out of Park" }
            BridgeService.latestTruck = parked.copy(gear = 8)
            report.open(EnergyKind.CHARGE); check(report.visibility == View.GONE) { "Report opened while driving" }
            BridgeService.latestTruck = parked
            val empty = EnergyReport(context) { emptyList() }
            empty.open(EnergyKind.DRIVE)
            empty.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1100, View.MeasureSpec.EXACTLY)); empty.layout(0, 0, 1920, 1100)
            save(empty, File(out, "report-empty.png"), 1920, 1100)
            val partial = EnergyReport(context) { listOf(source.first().copy(incomplete = true, points = source.first().points.mapIndexed { i, p -> if (i == 40) p.copy(kw = null, speed = null, percent = null, gap = true) else p })) }
            partial.open(EnergyKind.DRIVE)
            partial.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1100, View.MeasureSpec.EXACTLY)); partial.layout(0, 0, 1920, 1100)
            save(partial, File(out, "report-partial.png"), 1920, 1100)
            val partialCharge = EnergyReport(context) { listOf(source.last { it.kind == EnergyKind.CHARGE }.copy(incomplete = true)) }
            partialCharge.open(EnergyKind.CHARGE)
            @Suppress("UNCHECKED_CAST")
            val labels = EnergyReport::class.java.getDeclaredField("metricLabels").apply { isAccessible = true }.get(partialCharge) as List<TextView>
            check(labels.any { it.text == "Recording window" }) { "Partial charge duration presented as actual charging time" }
            checkStorage(context, out)
            for (kind in EnergyKind.entries) {
                val bar = TruckBar(context) { source.filter { it.kind == kind } }
                bar.show(parked)
                bar.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY)); bar.layout(0, 0, 1920, 180)
                var opened: EnergyKind? = null; bar.onReport = { opened = it }
                val meter = (bar.getChildAt(0) as android.widget.LinearLayout).getChildAt(2)
                check(meter.performClick() && opened == kind)
                save(bar, File(out, "park-${kind.name.lowercase()}.png"), 1920, 180)
                opened = null; bar.show(parked.copy(gear = 8)); meter.performClick(); check(opened == null) { "Report opened while driving" }
            }
        } finally { BridgeService.latestTruck = previous }
    }

    private fun checkStorage(context: Context, out: File) {
        val file = File(context.filesDir, "energy-history.json")
        val backup = File(file.path + ".bak")
        val old = file.takeIf { it.exists() }?.readBytes()
        val oldBackup = backup.takeIf { it.exists() }?.readBytes()
        try {
            file.delete(); backup.delete(); EnergyReports.load(context).get()
            val t = Truck(gear = 8, speedMs = 10f, rateMw = 60_000_000f)
            EnergyReports.record(t, 1_800_000_000_000L)
            EnergyReports.record(t.copy(gear = 4), 1_800_000_060_000L)
            EnergyReports.save()!!.get()
            val good = file.readBytes()
            EnergyReports.load(context).get()
            check(EnergyReports.sessions().single().used == 1.0) { "Saved history did not survive reload" }
            backup.writeBytes(good); file.writeText("interrupted write")
            EnergyReports.load(context).get()
            check(EnergyReports.sessions().single().used == 1.0) { "Atomic backup was not recovered" }
            file.writeText("corrupt data"); backup.delete()
            EnergyReports.load(context).get()
            val bad = File(context.filesDir, EnergyReports.BAD)
            check(EnergyReports.problem.isNotEmpty() && bad.readText() == "corrupt data") { "Bad history was not kept aside" }
            EnergyReports.record(t, 1_900_000_000_000L); EnergyReports.record(t.copy(gear = 4), 1_900_000_060_000L)
            check(EnergyReports.save()!!.get() == null && file.exists()) { "Recording did not restart after a bad file" }
            bad.delete()
            val error = EnergyReport(context) { emptyList() }; error.open(EnergyKind.DRIVE)
            error.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1100, View.MeasureSpec.EXACTLY)); error.layout(0, 0, 1920, 1100)
            save(error, File(out, "report-storage-error.png"), 1920, 1100)
        } finally {
            file.delete(); backup.delete()
            old?.let(file::writeBytes); oldBackup?.let(backup::writeBytes)
            EnergyReports.load(context).get()
        }
    }

    fun hold(instrumentation: Instrumentation) {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        lateinit var bar: TruckBar
        lateinit var meter: View
        var opened = 0
        fun touch(action: Int, x: Float = 50f) {
            val e = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), action, x, 50f, 0)
            meter.dispatchTouchEvent(e); e.recycle()
        }
        instrumentation.runOnMainSync {
            bar = TruckBar(activity) { fixtures().filter { it.kind == EnergyKind.DRIVE } }
            bar.onReport = { opened++ }
            activity.addContentView(FrameLayout(activity).apply { addView(bar) }, android.view.ViewGroup.LayoutParams(-1, 200))
            bar.show(Truck(gear = 4, speedMs = 0f))
            meter = (bar.getChildAt(0) as android.widget.LinearLayout).getChildAt(2)
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync { touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP) }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync { check(opened == 1) { "A tap in Park did not open the report" } }
        instrumentation.runOnMainSync { bar.show(Truck(gear = 8, speedMs = 1f)); touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP) }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync { check(opened == 1) { "A tap while driving opened the report" } }
        instrumentation.runOnMainSync { activity.finish() }
    }

    private fun save(view: View, file: File, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply { drawColor(BLACK); view.draw(this) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
}
