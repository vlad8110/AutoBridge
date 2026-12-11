package dev.autobridge

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.HorizontalScrollView
import android.text.TextUtils
import android.util.TypedValue
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A parked-only report. The source is a snapshot: charts never mutate saved telemetry. */
class EnergyReport(context: Context, private val source: () -> List<EnergySession> = EnergyReports::sessions) : FrameLayout(context) {
    private val scale = resources.displayMetrics.let { minOf(it.widthPixels / 1920f, it.heightPixels / 1200f).coerceIn(0.5f, 1.5f) }
    private fun px(n: Number) = (n.toFloat() * scale).roundToInt()
    private val sierra = !Settings.silverado(context)
    private val page = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(px(32), px(22), px(32), px(8)) }
    private val title = label(46f).apply { typeface = Fonts.of(context, Fonts.MEDIUM) }
    private val summary = label(32f)
    private val inspection = label(18f)
    private val lead = label(21f)
    private val note = label(21f).apply { gravity = Gravity.END }
    private val metrics = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val metricsScroll = HorizontalScrollView(context).apply { isFillViewport = true; contentDescription = "Charging summary; scroll horizontally for more values"; addView(metrics) }
    private val metricValues = mutableListOf<TextView>()
    private val metricLabels = mutableListOf<TextView>()
    private val sessionHeading = label(28f)
    private val sessionTime = label(21f)
    private val comparison = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val tableScroll = HorizontalScrollView(context).apply { isFillViewport = true; isHorizontalScrollBarEnabled = false; addView(comparison) }
    private val chartControls = LinearLayout(context).apply { background = TruckBar.chamfer(BLACK, OUTLINE_DULL, px(10).toFloat()) }
    private val driveTab = button("Drives") { selectKind(EnergyKind.DRIVE) }
    private val chargeTab = button("Charging") { selectKind(EnergyKind.CHARGE) }
    /** Sierra only: mi/kWh across the saved drives, with the outside temperature. */
    private val effTab = button("Efficiency") { kind = EnergyKind.DRIVE; efficiency = true; refresh() }
    private var efficiency = false
    private var effDrives = emptyList<Efficiency.Drive>()
    private var effPick: Long? = null
    private val timeTab = button("Time") { soc = false; resetZoom(); updateCharts() }
    private val socTab = button("Battery %") { soc = true; resetZoom(); updateCharts() }
    private val power = Graph()
    private val strip = Strip()
    private val liveMeter = LiveMeter().apply { visibility = GONE }
    private val effGraph = EfficiencyGraph()
    /** Which three drives the table shows: 0 is the latest three, 1 the three before them, and so on. */
    private var drivePage = 0
    private val newer = button("◀  Newer") { turn(-1) }
    private val older = button("Older  ▶") { turn(1) }
    private val resetZoom = button("Reset zoom") { resetZoom(); zoomChanged() }.apply { visibility = GONE }
    /** The zoom window, shared by the graph and the strip: fractions of the whole time (or of 0–100 % battery). */
    private var winA = 0f
    private var winB = 1f
    private val zoomed get() = winB - winA < .999f
    private fun resetZoom() { winA = 0f; winB = 1f }
    private var kind = EnergyKind.DRIVE
    private var soc = false
    private var compare = false
    private var selectedId: Long? = null
    private var data = emptyList<EnergySession>()
    private var chosen: EnergySession? = null
    private var cursor: Long? = null
    private var header: View? = null  // Sierra's ✕ and tabs row, hidden in live drive
    /** Live drive (Sierra, while driving): this drive's row and its graph (up to the last 30 minutes), every second (owner, 12/8). */
    private var live = false

    init {
        visibility = GONE; background = TruckBar.chamfer(BLACK, OUTLINE_DULL, px(20).toFloat()); isClickable = true
        addView(ScrollView(context).apply { isFillViewport = true; addView(page) }, LayoutParams(-1, -1))
        if (sierra) {
            // One row: the red Drives / Charging tabs; no title, no ✕ (the truck bar's meter tile closes it, owner 12/8).
            page.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(driveTab.apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f * scale) }, LinearLayout.LayoutParams(px(190), px(60)))
                addView(chargeTab.apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f * scale) }, LinearLayout.LayoutParams(px(190), px(60)).apply { marginStart = px(14) })
                addView(effTab.apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f * scale) }, LinearLayout.LayoutParams(px(190), px(60)).apply { marginStart = px(14) })
                addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                addView(newer.apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, 26f * scale) }, LinearLayout.LayoutParams(px(190), px(50)))
                addView(older.apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, 26f * scale) }, LinearLayout.LayoutParams(px(190), px(50)).apply { marginStart = px(12) })
            }.also { header = it })
        } else {
            page.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                // Close on the left, the driver's side of the screen.
                addView(button("Close") { close() }.apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f * scale) }, LinearLayout.LayoutParams(px(145), px(62)))
                addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(24) })
            })
            page.addView(LinearLayout(context).apply {
                addView(driveTab.apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f * scale) }, LinearLayout.LayoutParams(px(170), px(50)))
                addView(chargeTab.apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f * scale) }, LinearLayout.LayoutParams(px(170), px(50)).apply { marginStart = px(12) })
                addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                addView(newer.apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, 26f * scale) }, LinearLayout.LayoutParams(px(190), px(50)))
                addView(older.apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, 26f * scale) }, LinearLayout.LayoutParams(px(190), px(50)).apply { marginStart = px(12) })
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4) })
        }
        page.addView(tableScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
        page.addView(summary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(22); bottomMargin = px(8) })
        page.addView(metricsScroll, LinearLayout.LayoutParams(-1, px(94)).apply { topMargin = px(18); bottomMargin = px(18) })
        // Battery % | Time sits in the graph's title row, like a segmented switch.
        chartControls.addView(socTab, LinearLayout.LayoutParams(px(170), px(44)))
        chartControls.addView(timeTab, LinearLayout.LayoutParams(px(140), px(44)))
        page.addView(FrameLayout(context).apply {
            addView(power, LayoutParams(-1, -1))
            addView(chartControls, LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { marginEnd = px(24) })
        }, LinearLayout.LayoutParams(-1, px(240)))
        page.addView(strip, LinearLayout.LayoutParams(-1, px(STRIP_H)).apply { topMargin = px(12) })
        page.addView(liveMeter, LinearLayout.LayoutParams(-1, px(LIVE_METER_H)).apply { topMargin = px(12) })
        page.addView(effGraph.apply { visibility = GONE }, LinearLayout.LayoutParams(-1, px(900)).apply { topMargin = px(12) })
        inspection.visibility = GONE // read by TalkBack through the graphs' descriptions
        page.addView(inspection)
        page.addView(View(context).apply { setBackgroundColor(OUTLINE_DULL) }, LinearLayout.LayoutParams(-1, px(1).coerceAtLeast(1)).apply { topMargin = px(14) })
        page.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(lead, LinearLayout.LayoutParams(0, -2, 1f))
            addView(note, LinearLayout.LayoutParams(0, -2, 1.3f).apply { marginStart = px(20) })
            addView(resetZoom.apply { setTextSize(TypedValue.COMPLEX_UNIT_PX, 26f * scale) }, LinearLayout.LayoutParams(px(190), px(56)).apply { marginStart = px(20) })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        comparison.minimumWidth = if (width < px(1200)) px(1350) else 0
        metrics.minimumWidth = if (width < px(1200)) px(1500) else 0
        val available = max(px(360), MeasureSpec.getSize(heightMeasureSpec) - px(if (kind == EnergyKind.CHARGE) 400 else 500))
        // Tall enough for the number box; on a short screen the page scrolls instead.
        ((power.parent as View).layoutParams as LinearLayout.LayoutParams).height = max(px(520), available - px(STRIP_H + 12) - if (live) px(LIVE_METER_H - STRIP_H) else 0)
        (effGraph.layoutParams as LinearLayout.LayoutParams).height = max(px(760), MeasureSpec.getSize(heightMeasureSpec) - px(190))
        // Whatever is still empty at the bottom goes to the graph (the power and speed graphs, or the efficiency graph), so
        // only the page's 8 px edge is left (owner, 12/8).
        val graph = (if (effGraph.visibility == VISIBLE) effGraph else power.parent as View).layoutParams as LinearLayout.LayoutParams
        page.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val slack = MeasureSpec.getSize(heightMeasureSpec) - page.measuredHeight
        if (slack > 0) graph.height += slack
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun label(size: Float, color: Int = WHITE) = TextView(context).apply {
        typeface = Fonts.of(context); setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale)
        includeFontPadding = false; fontFeatureSettings = "tnum"
    }
    private fun button(title: String, click: () -> Unit) = label(24f).apply {
        text = title; gravity = Gravity.CENTER; setPadding(px(12), px(8), px(12), px(8))
        background = TruckBar.chamfer(BLACK, OUTLINE_DULL, px(12).toFloat())
        isFocusable = true; setOnClickListener { click() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info); info.className = android.widget.Button::class.java.name
            }
        }
        setOnFocusChangeListener { view, focus -> view.foreground = if (focus) TruckBar.chamfer(0, WHITE, px(8).toFloat()) else null }
    }

    fun open(initial: EnergyKind) {
        if (BridgeService.latestTruck.gear != 4) return
        live = false; kind = initial; efficiency = false; soc = false; selectedId = null; cursor = null; drivePage = 0; resetZoom()
        visibility = VISIBLE; refresh()
    }
    fun close(): Boolean = (visibility == VISIBLE).also { if (it) visibility = GONE }
    /** The meter tapped while driving: live drive, until the meter is tapped again. Park turns it into this drive's report. */
    fun openLive() {
        if (!sierra || BridgeService.latestTruck.gear == 4) return
        live = true; kind = EnergyKind.DRIVE; efficiency = false; soc = false; cursor = null; drivePage = 0
        visibility = VISIBLE; refresh()
    }
    fun truck(t: Truck) {
        if (live) {
            if (visibility != VISIBLE) return
            if (t.gear != 4) { liveTick(); return }
            // Park: this drive's report takes live drive's place (owner, 12/11). One too short to be listed just closes, or an older drive would show.
            val drive = source().firstOrNull { it.id == chosen?.id }
            if (drive != null && !short(drive.copy(active = false))) open(EnergyKind.DRIVE) else close()
            return
        }
        if (t.gear != 4) close()
        else if (visibility == VISIBLE && listed() != data) refresh()
    }
    private fun selectKind(value: EnergyKind) { kind = value; efficiency = false; soc = false; selectedId = null; cursor = null; drivePage = 0; resetZoom(); refresh() }
    /** Shows the next three newer (-1) or older (+1) drives and picks the first of them. */
    private fun turn(by: Int) {
        val p = (drivePage + by).coerceIn(0, maxOf(0, (data.size - 1) / 3))
        if (p == drivePage) return
        drivePage = p; selectedId = data.getOrNull(drivePage * 3)?.id; cursor = null; resetZoom(); refresh()
    }
    /** Newest first. A drive under 0.1 mi (moving the truck in the driveway) isn't listed once it has ended. */
    private fun listed() = source().filter { it.kind == kind && !(kind == EnergyKind.DRIVE && short(it)) }.sortedByDescending { it.start }

    private fun at(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    private fun clock(ms: Long, pattern: String = "H:mm") = DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(at(ms))
    /** "Today 9:12", "Yesterday", "Dec 1"; the time is added when two listed drives share a day. */
    private fun dayName(s: EnergySession, withTime: Boolean = false): String {
        val today = LocalDate.now(ZoneId.systemDefault())
        val name = when (at(s.start).toLocalDate()) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> clock(s.start, "MMM d") }
        return name + (if (name == "Today" || withTime) " ${clock(s.start)}" else "") + if (s.active) " · recording" else ""
    }
    // Under 0.1 kWh used (pulling out downhill) the share would read silly, like 500%.
    private fun recovery(s: EnergySession) = if (s.hasEnergy && s.used >= .1) "${(s.recovered / s.used * 100).roundToInt()}% recovered" else "Recovery —"
    private fun distance(s: EnergySession) = if (s.startOdo == null && s.speedMs == 0L) "Distance —" else "${one(s.meters / if (miles()) 1609.344 else 1000.0)} ${if (miles()) "mi" else "km"}"
    private fun energy(s: EnergySession, n: Double) = if (s.hasEnergy) one(n) else "—"
    private fun previousCharge() = if (kind == EnergyKind.CHARGE) data.getOrNull(data.indexOfFirst { it.id == selectedId } + 1) else null
    private fun battery(s: EnergySession) = s.points.mapNotNull { it.percent }.let { "${it.firstOrNull()?.roundToInt() ?: "—"}% → ${it.lastOrNull()?.roundToInt() ?: "—"}%" }
    private fun miles() = BridgeService.latestTruck.miles ?: Truck.localeMiles()
    private fun short(s: EnergySession) = !s.active && !(s.startOdo == null && s.speedMs == 0L) && s.meters < SHORT_METERS
    /** m/s to mph or km/h. */
    private fun speedFactor() = if (miles()) 2.23694f else 3.6f
    private fun mph(s: Float?) = s?.let { "${(it * speedFactor()).roundToInt()} ${if (miles()) "mph" else "km/h"}" } ?: "—"
    private fun duration(s: EnergySession) = BarText.duration(((s.end - s.start) / 1000).toInt())
    private fun one(v: Double) = String.format(Locale.US, "%.1f", v)

    fun refresh() {
        data = listed()
        if (efficiency) { showEfficiency(); return }
        effGraph.visibility = GONE; (power.parent as View).visibility = VISIBLE
        drivePage = drivePage.coerceIn(0, maxOf(0, (data.size - 1) / 3))
        val next = if (live) data.firstOrNull { it.active } else data.firstOrNull { it.id == selectedId } ?: data.getOrNull(drivePage * 3)
        if (next?.id != selectedId) { cursor = null; resetZoom() }
        selectedId = next?.id; chosen = next
        title.text = if (kind == EnergyKind.DRIVE) "Drive analysis" else "Energy report"
        comparison.removeAllViews()
        tableScroll.visibility = if (kind == EnergyKind.DRIVE && next != null) VISIBLE else GONE
        if (kind == EnergyKind.DRIVE && next != null) {
            tableRow(listOf("Drive", "Distance", "Time", "Energy used", "Regen", "Recovered", "Avg speed", "Peak speed", "Efficiency"))
            val recent = if (live) listOf(next) else data.drop(drivePage * 3).take(3)
            recent.forEach { s ->
                // Missing power data still counts the miles, so an incomplete drive's mi/kWh would read too high.
                val efficiency = if (s.incomplete) "—" else Trip.efficiency((s.net * 1000).toFloat(), s.meters.toFloat(), miles()) ?: "—"
                val shared = recent.count { at(it.start).toLocalDate() == at(s.start).toLocalDate() } > 1
                val values = listOf(if (live) "This drive" else dayName(s, shared), distance(s), duration(s), "${energy(s, s.used)} kWh", "${energy(s, s.recovered)} kWh",
                    recovery(s).removeSuffix(" recovered"), mph(s.avgSpeed), mph(s.peakSpeed), efficiency)
                tableRow(values, s.id == selectedId) { selectedId = s.id; cursor = null; resetZoom(); refresh() }
            }
        }
        val paging = !live && kind == EnergyKind.DRIVE && data.size > 3
        newer.visibility = if (paging) VISIBLE else GONE; older.visibility = newer.visibility
        newer.alpha = if (drivePage > 0) 1f else .35f; older.alpha = if ((drivePage + 1) * 3 < data.size) 1f else .35f
        summary.text = next?.let { s ->
            // A charge shows its numbers in the metric cards instead (the summary is hidden for it).
            if (kind == EnergyKind.DRIVE) "${dayName(s)}   |   ${recovery(s)}   |   Peak ${mph(s.peakSpeed)} · Avg ${mph(s.avgSpeed)}" else ""
        } ?: if (kind == EnergyKind.DRIVE) "No drives recorded yet. Drive, then park to see your report." else "No charges recorded yet. Reports begin when the truck supplies charging data."
        if (live) summary.text = next?.let(::liveSummary) ?: "Live drive starts as soon as this drive is recording."
        summary.visibility = if (kind == EnergyKind.DRIVE || next == null) VISIBLE else GONE
        summary.maxLines = if (next == null) 3 else 1; summary.ellipsize = TextUtils.TruncateAt.END
        metricsScroll.visibility = if (kind == EnergyKind.CHARGE && next != null) VISIBLE else GONE
        if (kind == EnergyKind.CHARGE && next != null) {
            val values = listOf(
                "Battery" to battery(next),
                "Energy added" to "${if (next.measuredAdded || next.hasEnergy) BarText.number(next.added.toFloat()) else "—"} kWh", (if (next.incomplete) "Recording window" else "Duration") to duration(next),
                (if (next.incomplete) "Recorded peak" else "Peak power") to "${next.peakKw?.let(BarText::number) ?: "—"} kW",
                (if (next.incomplete) "Recorded average" else "Average power") to "${next.avgKw?.let(BarText::number) ?: "—"} kW")
            if (metricValues.isEmpty()) {
                metrics.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(sessionHeading)
                    addView(sessionTime, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) })
                }, LinearLayout.LayoutParams(0, -2, 1.3f))
                values.forEachIndexed { i, (heading, _) ->
                    metrics.addView(View(context).apply { setBackgroundColor(OUTLINE_DULL) }, LinearLayout.LayoutParams(px(1).coerceAtLeast(1), px(60)))
                    metrics.addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(px(22), 0, px(12), 0)
                        // Battery's label sits above its value; the others' below.
                        val value = label(if (i == 0) 50f else 34f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; metricValues += this }
                        val name = label(if (i == 0) 20f else 21f, if (i == 0) WHITE else MUTED).apply { text = heading; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; metricLabels += this }
                        if (i == 0) { addView(name); addView(value, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) }) }
                        else { addView(value); addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8) }) }
                    }, LinearLayout.LayoutParams(0, -2, if (i == 0) 1.6f else 1f))
                }
            }
            sessionHeading.text = if (next.id == data.firstOrNull()?.id) "Latest charge" else "Charge session"
            sessionTime.text = "${dayName(next).substringBefore(' ').let { if (it == "Today" || it == "Yesterday") it else clock(next.start, "MMM d") }} • ${clock(next.start)}–${clock(next.end)}"
            sessionTime.maxLines = 1; sessionTime.ellipsize = TextUtils.TruncateAt.END
            values.forEachIndexed { i, (heading, value) ->
                metricValues[i].apply { text = value; contentDescription = "$heading $value" }
                metricLabels[i].text = heading
            }
        }

        lead.setTextSize(TypedValue.COMPLEX_UNIT_PX, (if (kind == EnergyKind.CHARGE && next != null) 30f else 21f) * scale)
        lead.text = if (kind == EnergyKind.DRIVE) "Recovery = regen energy / energy used"
            else next?.let { "${battery(it)} in ${duration(it)}" } ?: ""
        note.text = EnergyReports.problem.ifEmpty {
            (if (next?.incomplete == true) "Partial recording: gaps are not filled in. " else "") +
                (if (kind == EnergyKind.CHARGE && next?.measuredAdded == false) "Energy added is estimated from power. " else "") +
                    if (live) "Live: this drive, its last 30 minutes once it's longer. Tap Close in the bar below to close." else "Pinch to zoom, two fingers to pan, drag along the graph to inspect."
        }
        // Live: the drive from its start, then its last 30 minutes; no tabs, whole-drive strip or Reset zoom.
        if (live && next != null) { winA = liveStart(next.end - next.start); winB = 1f }
        header?.visibility = if (live) GONE else VISIBLE
        updateCharts()
        if (live) { strip.visibility = GONE; resetZoom.visibility = GONE }
        liveMeter.visibility = if (live && next != null) VISIBLE else GONE; liveMeter.invalidate()
    }

    /** Live drive gets every truck reading (several a second): the number, dot, graph and meter redraw each time; the
     *  drive row and the rest are rebuilt once a second. */
    private var liveBuiltAt = 0L
    private fun liveTick() {
        val now = android.os.SystemClock.uptimeMillis()
        val s = data.firstOrNull { it.active }?.let { a -> source().firstOrNull { it.id == a.id } }
        if (now - liveBuiltAt >= 1000) { liveBuiltAt = now; refresh(); return }
        if (s == null) return  // not recording yet: the once-a-second rebuild picks it up
        chosen = s; winA = liveStart(s.end - s.start); winB = 1f
        summary.text = liveSummary(s); power.invalidate(); liveMeter.invalidate()
    }

    /** "17% recovered | Peak 71 mph · Avg 41 mph": the live kW is the big number above the graph, so it isn't repeated here (owner, 12/9). */
    private fun liveSummary(s: EnergySession): CharSequence = "${recovery(s)}   |   Peak ${mph(s.peakSpeed)} · Avg ${mph(s.avgSpeed)}"

    private fun tableRow(values: List<String>, selected: Boolean? = null, click: (() -> Unit)? = null) {
        val weights = floatArrayOf(1.3f, .85f, .7f, 1f, .85f, .9f, .85f, .85f, 1f)
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(px(12), 0, px(12), 0)
            if (selected == true) background = TruckBar.chamfer(0xFF24272A.toInt(), 0xFF686E73.toInt(), px(8).toFloat())
            if (click != null) { setOnClickListener { click() }; isFocusable = true; contentDescription = values.joinToString(", ") }
            setOnFocusChangeListener { view, focus -> view.foreground = if (focus) TruckBar.chamfer(0, WHITE, px(8).toFloat()) else null }
        }
        values.forEachIndexed { i, value ->
            row.addView(label(if (selected == null) 21f else 25f, if (selected != null && i == 5) GREEN else WHITE).apply {
                text = value; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                if (i > 0) gravity = Gravity.CENTER_HORIZONTAL
                importantForAccessibility = if (click != null) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_YES
            }, LinearLayout.LayoutParams(0, -2, weights[i]))
        }
        comparison.addView(row, LinearLayout.LayoutParams(-1, px(if (selected == null) 40 else 46)))
        if (selected != null) comparison.addView(View(context).apply { setBackgroundColor(0xFF34383B.toInt()) }, LinearLayout.LayoutParams(-1, px(1).coerceAtLeast(1)))
    }

    private fun underline(v: TextView, selected: Boolean) {
        v.setTextColor(if (selected) WHITE else MUTED)
        v.background = object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun draw(c: Canvas) {
                if (selected || v.hasFocus()) {
                    paint.color = WHITE; paint.strokeWidth = px(if (selected) 3 else 1).toFloat()
                    c.drawLine(bounds.left + px(10).toFloat(), bounds.bottom - px(2).toFloat(), bounds.right - px(10).toFloat(), bounds.bottom - px(2).toFloat(), paint)
                }
            }
            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(colorFilter: ColorFilter?) {}
            @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
        }
    }

    private fun styleTabs() {
        driveTab.isSelected = kind == EnergyKind.DRIVE && !efficiency; chargeTab.isSelected = kind == EnergyKind.CHARGE; effTab.isSelected = efficiency
        if (sierra) listOf(driveTab, chargeTab, effTab).forEach { v ->
            // GM red: filled when picked, a red edge when not, so each reads as a button.
            v.background = TruckBar.chamfer(if (v.isSelected) GM_RED else 0x26C62828, GM_RED, px(12).toFloat()); v.setTextColor(WHITE)
        } else { underline(driveTab, driveTab.isSelected); underline(chargeTab, chargeTab.isSelected) }
        effTab.visibility = if (sierra) VISIBLE else GONE
    }

    private fun showEfficiency() {
        effDrives = Efficiency.drives(source(), miles())
        effPick = effPick?.takeIf { id -> effDrives.any { it.session.id == id } } ?: effDrives.lastOrNull()?.session?.id
        listOf(tableScroll, metricsScroll, power.parent as View, strip, resetZoom, newer, older).forEach { it.visibility = GONE }
        summary.text = "No complete drives yet. Drive, then park to see how efficient each drive was."
        summary.maxLines = 3; summary.visibility = if (effDrives.isEmpty()) VISIBLE else GONE
        effGraph.visibility = if (effDrives.isEmpty()) GONE else VISIBLE
        val unit = if (miles()) "mi/kWh" else "km/kWh"
        val bands = Efficiency.bands(effDrives, miles(), fahrenheit())
        val cold = bands.take(2).firstOrNull { it.perKwh != null }; val mild = bands[2].takeIf { it.perKwh != null } ?: bands[3].takeIf { it.perKwh != null }
        lead.setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f * scale)
        lead.text = if (cold != null && mild != null && mild.perKwh!! > cold.perKwh!!)
            "${cold.label}: ${one(cold.perKwh.toDouble())} vs ${one(mild.perKwh.toDouble())} $unit at ${mild.label}, ${((mild.perKwh / cold.perKwh - 1) * 100).roundToInt()}% more energy per mile"
            else Efficiency.average(effDrives, miles())?.let { "Average ${one(it.toDouble())} $unit over ${effDrives.size} drives." } ?: ""
        note.text = EnergyReports.problem.ifEmpty { "Tap a bar for its numbers, tap again to open the drive. Efficiency = distance / energy used." }
        styleTabs(); effGraph.invalidate()
    }

    /** From the Efficiency tab to that drive's own report. */
    private fun openDrive(id: Long) {
        efficiency = false; kind = EnergyKind.DRIVE
        drivePage = maxOf(0, listed().indexOfFirst { it.id == id }) / 3
        selectedId = id; cursor = null; resetZoom(); refresh()
    }
    private fun fahrenheit() = BridgeService.latestTruck.fahrenheit ?: miles()

    private fun updateCharts() {
        compare = kind == EnergyKind.CHARGE && previousCharge() != null
        driveTab.isSelected = kind == EnergyKind.DRIVE; chargeTab.isSelected = kind == EnergyKind.CHARGE
        styleTabs()
        val charging = kind == EnergyKind.CHARGE
        listOf(socTab, timeTab).forEach { v ->
            val selected = (v == socTab) == soc
            v.background = if (selected) TruckBar.chamfer(BLACK, WHITE, px(10).toFloat()) else null
            v.setTextColor(if (selected) WHITE else MUTED); v.isSelected = selected
        }
        chartControls.visibility = if (charging && chosen != null) VISIBLE else GONE
        power.visibility = if (chosen == null) GONE else VISIBLE
        strip.visibility = if (chosen == null) GONE else VISIBLE
        zoomChanged()
        if (chosen == null) { inspection.text = ""; return }
        val s = chosen!!
        if (cursor == null) {
            val points = s.points.filter { it.kw != null || it.speed != null }
            cursor = if (charging && soc) points.filter { it.percent != null }.minByOrNull { abs(it.percent!! - 50f) }?.ms
                else points.minByOrNull { abs(it.ms - (s.end - s.start) / 2) }?.ms
        }
        val p = cursor?.let { at -> s.points.filter { it.kw != null || it.speed != null || it.percent != null }.minByOrNull { abs(it.ms - at) } } ?: s.points.firstOrNull()
        inspection.text = p?.let { point ->
            "${mmss(point.ms)}   " +
                if (charging) "${point.percent?.let { "${one(it.toDouble())}%" } ?: "—"}   ${point.kw?.let { "${BarText.number(max(0f, -it))} kW" } ?: "—"}"
                else "Power ${point.kw?.let { "${if (it < 0) "−" else ""}${BarText.number(abs(it))} kW" } ?: "—"}   Speed ${mph(point.speed)}"
        } ?: "No samples available"
        power.contentDescription = "${if (charging) "Charging power" else "Power, regen and speed"} graph${if (zoomed) ", zoomed to ${windowText()}" else ""}. ${inspection.text}. Swipe forward or back to inspect samples."
        power.invalidate(); strip.invalidate()
    }

    /** Runs of samples (split at gaps) as one curve path and one filled-area path down to a base line. Monotone slopes: no overshoot. */
    private class Tracer {
        private val xs = FloatArray(EnergyHistory.MAX_POINTS + 2)
        private val ys = FloatArray(EnergyHistory.MAX_POINTS + 2)
        val curve = Path(); val area = Path()
        private fun slope(i: Int, n: Int): Float {
            fun secant(a: Int, b: Int) = if (xs[b] - xs[a] > .001f) (ys[b] - ys[a]) / (xs[b] - xs[a]) else 0f
            if (i == 0) return if (n > 1) secant(0, 1) else 0f
            if (i == n - 1) return secant(i - 1, i)
            val before = secant(i - 1, i); val after = secant(i, i + 1)
            return if (before * after <= 0f) 0f else 2 * before * after / (before + after)
        }
        fun trace(points: List<EnergyPoint>, x: (EnergyPoint) -> Float?, y: (EnergyPoint) -> Float?, base: Float): Tracer {
            curve.reset(); area.reset(); var n = 0
            fun flush() {
                if (n == 0) return
                curve.moveTo(xs[0], ys[0]); area.moveTo(xs[0], base); area.lineTo(xs[0], ys[0])
                for (i in 1 until n) {
                    val dx = xs[i] - xs[i - 1]
                    if (dx <= .001f) { curve.lineTo(xs[i], ys[i]); area.lineTo(xs[i], ys[i]); continue }
                    val first = slope(i - 1, n) * dx / 3; val last = slope(i, n) * dx / 3
                    curve.cubicTo(xs[i - 1] + dx / 3, ys[i - 1] + first, xs[i] - dx / 3, ys[i] - last, xs[i], ys[i])
                    area.cubicTo(xs[i - 1] + dx / 3, ys[i - 1] + first, xs[i] - dx / 3, ys[i] - last, xs[i], ys[i])
                }
                area.lineTo(xs[n - 1], base); area.close(); n = 0
            }
            points.forEach { p ->
                val xx = x(p); val yy = y(p)
                if (p.gap || xx == null || yy == null) flush()
                if (xx != null && yy != null) { if (n == xs.size) flush(); xs[n] = xx; ys[n] = yy; n++ }
            }
            flush(); return this
        }
    }

    /** Whole time of the graph: this drive or charge fills the width (a longer previous charge is cut off at the edge). */
    private fun timeSpan(): Long = chosen?.let { it.end - it.start }?.coerceAtLeast(1) ?: 1
    /** Where a sample sits across the whole graph, 0..1 (battery % on the % scale, else time). */
    private fun frac(p: EnergyPoint): Float? = if (kind == EnergyKind.CHARGE && soc) p.percent?.div(100f) else p.ms / timeSpan().toFloat()
    private fun kw(p: EnergyPoint): Float? = p.kw?.let { if (kind == EnergyKind.CHARGE) max(0f, -it) else it }?.takeIf { it.isFinite() }
    private fun speedOf(p: EnergyPoint): Float? = p.speed?.times(speedFactor())?.takeIf { it.isFinite() }
    private fun shown(p: EnergyPoint) = kw(p) != null || (kind == EnergyKind.DRIVE && speedOf(p) != null)
    /** The sample nearest the cursor (graph and strip). */
    private fun cursorPoint(): EnergyPoint? = chosen?.points?.filter { shown(it) && frac(it) != null }?.minByOrNull { abs(it.ms - (cursor ?: 0)) }
    private var scaleOf: Pair<EnergySession, EnergySession?>? = null
    private var kwScaleCache = Triple(0f, 0f, 0f)
    /** kW scale for the whole session (zooming never rescales it): low, high, step. Kept per session, not redone every frame. */
    private fun kwScale(s: EnergySession, other: EnergySession?): Triple<Float, Float, Float> {
        scaleOf?.let { if (it.first === s && it.second === other) return kwScaleCache }
        scaleOf = s to other; kwScaleCache = kwScaleOf(s, other); return kwScaleCache
    }
    private fun kwScaleOf(s: EnergySession, other: EnergySession?): Triple<Float, Float, Float> {
        val values = (s.points + other?.points.orEmpty()).mapNotNull(::kw)
        val charge = kind == EnergyKind.CHARGE
        // A drive is drawn the same size up and down, so zero sits in the middle (owner's "option one").
        val reach = max(20f, maxOf(values.maxOrNull() ?: 0f, -(values.minOrNull() ?: 0f)))
        val min = if (charge) 0f else -reach
        val top = if (charge) max(20f, values.maxOrNull() ?: 0f) else reach
        val rough = (top - min) / 4
        val step = when { rough <= 10 -> 10f; rough <= 25 -> 25f; rough <= 50 -> 50f; rough <= 100 -> 100f; else -> ceil(rough / 100) * 100 }
        return Triple(floor(min / step) * step, ceil(top / step) * step, step)
    }
    private fun mmss(ms: Long) = String.format(Locale.US, "%d:%02d", ms / 60_000, ms / 1000 % 60)
    /** "7–13 min of 25 min", or the battery range on the % scale. */
    private fun windowText(): String {
        if (kind == EnergyKind.CHARGE && soc) return "${(winA * 100).roundToInt()}–${(winB * 100).roundToInt()}% of battery"
        val min = timeSpan() / 60_000f
        fun m(f: Float) = (f * min).let { if (min < 10) one(it.toDouble()) else "${it.roundToInt()}" }
        return "${m(winA)}–${m(winB)} min of ${m(1f)} min"
    }
    private fun zoomChanged() {
        resetZoom.visibility = if (zoomed) VISIBLE else GONE
        strip.contentDescription = "Whole ${if (kind == EnergyKind.CHARGE) "charge" else "drive"}${if (zoomed) ", showing ${windowText()}" else ""}. Drag to move the window, or drag an end to zoom."
        power.invalidate(); strip.invalidate()
    }

    /** Shared drawing: raised cards, chips, dots. */
    private inner class Ink {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.of(context) }
        val box = RectF()
        val dash by lazy { android.graphics.DashPathEffect(floatArrayOf(px(9).toFloat(), px(7).toFloat()), 0f) }
        fun reset(color: Int, style: Paint.Style = Paint.Style.FILL, stroke: Float = 0f) {
            paint.shader = null; paint.pathEffect = null; paint.clearShadowLayer(); paint.color = color; paint.style = style
            paint.strokeWidth = stroke; paint.strokeJoin = Paint.Join.ROUND; paint.strokeCap = Paint.Cap.ROUND
        }
        fun text(c: Canvas, text: String, x: Float, y: Float, size: Float, color: Int = WHITE, align: Paint.Align = Paint.Align.LEFT, maxWidth: Float = Float.MAX_VALUE, weight: Int = Fonts.REGULAR) {
            reset(color); paint.typeface = Fonts.of(context, weight); paint.textSize = px(size).toFloat(); paint.textAlign = align
            val measured = paint.measureText(text)
            if (measured > maxWidth && measured > 0) paint.textSize *= maxWidth / measured
            c.drawText(text, x, y, paint); paint.typeface = Fonts.of(context)
        }
        fun width(text: String, size: Float, weight: Int = Fonts.REGULAR) = paint.run { typeface = Fonts.of(context, weight); textSize = px(size).toFloat(); measureText(text).also { typeface = Fonts.of(context) } }
        /** A raised card: soft drop shadow, lit top edge. */
        fun card(c: Canvas, l: Float, t: Float, r: Float, b: Float, radius: Float = px(18).toFloat(), fill: Int = 0xFF15181B.toInt()) {
            box.set(l, t, r, b)
            reset(fill); paint.setShadowLayer(px(16).toFloat(), 0f, px(6).toFloat(), 0xD0000000.toInt()); c.drawRoundRect(box, radius, radius, paint)
            reset(0xFF2A2F33.toInt(), Paint.Style.STROKE, px(1).coerceAtLeast(1).toFloat()); c.drawRoundRect(box, radius, radius, paint)
            reset(0x30FFFFFF, Paint.Style.STROKE, px(1).coerceAtLeast(1).toFloat()); c.drawLine(l + radius, t + 1, r - radius, t + 1, paint)
        }
        /** A sunken plot panel inside a card. */
        fun well(c: Canvas, l: Float, t: Float, r: Float, b: Float) {
            box.set(l, t, r, b)
            reset(0xFF0A0C0E.toInt()); paint.shader = LinearGradient(0f, t, 0f, b, 0xFF07080A.toInt(), 0xFF101316.toInt(), Shader.TileMode.CLAMP)
            c.drawRoundRect(box, px(8).toFloat(), px(8).toFloat(), paint)
            reset(0xFF23272A.toInt(), Paint.Style.STROKE, px(1).coerceAtLeast(1).toFloat()); c.drawRoundRect(box, px(8).toFloat(), px(8).toFloat(), paint)
        }
        /** A floating label with its own shadow, centered on x, its bottom at y. */
        fun chip(c: Canvas, label: String, x: Float, y: Float, l: Float, r: Float) {
            val w = width(label, 22f) + px(32); val h = px(42).toFloat()
            val cx = x.coerceIn(l + w / 2, r - w / 2)
            box.set(cx - w / 2, y - h, cx + w / 2, y)
            reset(0xF01E2226.toInt()); paint.setShadowLayer(px(10).toFloat(), 0f, px(4).toFloat(), 0xC0000000.toInt()); c.drawRoundRect(box, px(9).toFloat(), px(9).toFloat(), paint)
            reset(0xFF4A5055.toInt(), Paint.Style.STROKE, px(1.5f).toFloat()); c.drawRoundRect(box, px(9).toFloat(), px(9).toFloat(), paint)
            text(c, label, cx, y - px(13), 22f, align = Paint.Align.CENTER)
        }
        fun dot(c: Canvas, x: Float, y: Float, color: Int = WHITE) {
            reset(color); paint.setShadowLayer(px(8).toFloat(), 0f, 0f, color); c.drawCircle(x, y, px(8).toFloat(), paint)
            reset(BLACK, Paint.Style.STROKE, px(2).toFloat()); c.drawCircle(x, y, px(8).toFloat(), paint)
        }
        /** A glowing line along [path]. */
        fun glow(c: Canvas, path: Path, color: Int, stroke: Float, glowColor: Int = color) {
            reset(color, Paint.Style.STROKE, px(stroke).toFloat()); paint.setShadowLayer(px(10).toFloat(), 0f, 0f, glowColor); c.drawPath(path, paint)
            paint.clearShadowLayer()
        }
    }

    /** Power and regen as filled areas, zoomable by pinching. While driving, speed has its own graph below (Sierra) or its own scale on the right (Silverado). */
    private inner class Graph : View(context) {
        private var split = false  // set each draw: a Sierra drive splits speed into its own graph
        /** Bottom of the power graph; when split, the speed graph starts SPEED_GAP below it. */
        private val powerBottom get() = when {
            !split -> bottom
            // Live: the taller meter's room comes 75% from the speed graph, 25% from power (owner, 12/8).
            live -> top + (bottom - top - px(SPEED_GAP) + px(LIVE_METER_H - STRIP_H)) * .55f - px((LIVE_METER_H - STRIP_H) / 4)
            else -> top + (bottom - top - px(SPEED_GAP)) * .55f
        }
        private val speedTop get() = if (split) powerBottom + px(SPEED_GAP) else top
        private val ink = Ink()
        private val paint get() = ink.paint
        private val trace = Tracer()
        private val left get() = px(118).toFloat()
        private val right get() = width - px(if (kind == EnergyKind.CHARGE || split) 40 else 104).toFloat()
        private val top get() = px(if (kind == EnergyKind.CHARGE && !soc) 128 else 98).toFloat()
        private val bottom get() = height - px(if (kind == EnergyKind.CHARGE) 96 else 64).toFloat()
        private fun xf(f: Float) = left + (f - winA) / (winB - winA) * (right - left)
        private fun xOf(p: EnergyPoint) = frac(p)?.let(::xf)
        private var multi = false
        private var lastFocus = 0f
        private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean { lastFocus = d.focusX; return true }
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val span = (right - left).coerceAtLeast(1f); val w = winB - winA
                val nw = (w / d.scaleFactor).coerceIn(MIN_WINDOW, 1f)
                val at = ((d.focusX - left) / span).coerceIn(0f, 1f)
                // Keep the spot under the fingers still, and move with them (two-finger pan).
                val a = (winA + at * w - at * nw - (d.focusX - lastFocus) / span * nw).coerceIn(0f, 1f - nw)
                lastFocus = d.focusX; winA = a; winB = a + nw; zoomChanged(); return true
            }
        })
        init { isFocusable = true; isClickable = true; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            val charging = kind == EnergyKind.CHARGE
            ink.card(c, px(2).toFloat(), px(2).toFloat(), width - px(2).toFloat(), height - px(4).toFloat())
            split = !charging && !Settings.silverado(context)
            val title = if (charging) "Charging curve" else if (split) "Power & regen" else "Power, regen & speed"
            ink.text(c, title, px(26).toFloat(), px(46).toFloat(), 30f, maxWidth = width * .3f, weight = Fonts.MEDIUM)
            val s = chosen ?: return
            val prev = if (compare && charging) previousCharge() else null
            legend(c, charging, prev != null, px(26) + ink.width(title, 30f) + px(56))
            ink.well(c, left, top, right, powerBottom)
            if (split) ink.well(c, left, speedTop, right, bottom)
            val (low, high, step) = kwScale(s, prev)
            fun y(v: Float) = powerBottom - (v - low) / (high - low) * (powerBottom - top)
            val zero = y(0f)
            for (i in 0..((high - low) / step).roundToInt()) {
                val v = low + i * step
                ink.reset(0xFF262B2F.toInt(), Paint.Style.STROKE, px(1).coerceAtLeast(1).toFloat()); c.drawLine(left, y(v), right, y(v), paint)
                ink.text(c, (if (!charging && v > 0) "+" else "") + v.roundToInt(), left - px(14), y(v) + px(8), 22f, if (!charging && v < 0) GREEN else 0xFFB8BEC2.toInt(), Paint.Align.RIGHT)
            }
            if (charging) ink.text(c, "kW", left - px(14), top - px(if (!soc) 50 else 18), 22f, MUTED, Paint.Align.RIGHT)  // above the % marks
            else axisTitle(c, "Power (kW)", px(34).toFloat(), (top + powerBottom) / 2)
            val mphTop = if (charging) 0f else max(10f, s.points.mapNotNull(::speedOf).maxOrNull() ?: 0f).let { ceil(it / 10) * 10 }
            fun sy(v: Float) = bottom - v / mphTop * (bottom - speedTop)
            val unit = if (miles()) "mph" else "km/h"
            if (split) {
                ink.text(c, "Speed", px(26).toFloat(), speedTop - px(24), 30f, weight = Fonts.MEDIUM)
                legend(c, false, false, px(26) + ink.width("Speed", 30f) + px(56), speedTop - px(24), speedRow = true)
                val every = listOf(10, 20, 40, 80).firstOrNull { sy(0f) - sy(it.toFloat()) >= px(34) } ?: 100
                for (v in 0..mphTop.toInt() step every) {
                    ink.reset(0xFF262B2F.toInt(), Paint.Style.STROKE, px(1).coerceAtLeast(1).toFloat()); c.drawLine(left, sy(v.toFloat()), right, sy(v.toFloat()), paint)
                    ink.text(c, "$v", left - px(14), sy(v.toFloat()) + px(8), 22f, 0xFFB8BEC2.toInt(), Paint.Align.RIGHT)
                }
                axisTitle(c, "Speed ($unit)", px(34).toFloat(), (speedTop + bottom) / 2)
            } else if (!charging) {
                val every = if (mphTop <= 80) 10 else 20
                for (v in 0..mphTop.toInt() step every) ink.text(c, "$v", right + px(16), sy(v.toFloat()) + px(8), 22f, 0xFFB8BEC2.toInt())
                axisTitle(c, "Speed ($unit)", right + px(82))
            }
            xTicks(c, charging)
            if (charging && !soc) percentTicks(c, s)
            c.save(); c.clipRect(left, top, right, bottom)
            if (charging) {
                prev?.let { p ->
                    trace.trace(p.points, ::xOf, { kw(it)?.let(::y) }, bottom)
                    ink.reset(0xFFA9AEB2.toInt(), Paint.Style.STROKE, px(2.5f).toFloat()); paint.pathEffect = ink.dash; c.drawPath(trace.curve, paint)
                }
                trace.trace(s.points, ::xOf, { kw(it)?.let(::y) }, bottom)
                depth(c, trace.area)
                ink.reset(WHITE); paint.shader = LinearGradient(0f, top, 0f, bottom, 0x66E8EAED, 0x06E8EAED, Shader.TileMode.CLAMP); c.drawPath(trace.area, paint)
                ink.glow(c, trace.curve, WHITE, 3f, 0xAAFFFFFF.toInt())
            } else {
                c.save(); c.clipRect(left, top, right, powerBottom)
                trace.trace(s.points, ::xOf, { kw(it)?.let(::y) }, zero)
                depth(c, trace.area)
                c.save(); c.clipRect(left, top, right, zero)
                ink.reset(RED); paint.shader = LinearGradient(0f, top, 0f, zero, 0xE0EE2044.toInt(), 0x30EE2044, Shader.TileMode.CLAMP); c.drawPath(trace.area, paint)
                ink.glow(c, trace.curve, RED, 2.5f); c.restore()
                c.save(); c.clipRect(left, zero, right, powerBottom)
                ink.reset(GREEN); paint.shader = LinearGradient(0f, zero, 0f, bottom, 0x3072D65C, 0xE072D65C.toInt(), Shader.TileMode.CLAMP); c.drawPath(trace.area, paint)
                ink.glow(c, trace.curve, GREEN, 2.5f); c.restore()
                ink.reset(WHITE, Paint.Style.STROKE, px(2).toFloat()); c.drawLine(left, zero, right, zero, paint)
                c.restore()
                s.avgSpeed?.let { avg ->
                    val v = sy(avg * speedFactor())
                    ink.reset(0xFFC9CED2.toInt(), Paint.Style.STROKE, px(1.5f).toFloat()); paint.pathEffect = ink.dash; c.drawLine(left, v, right, v, paint)
                }
                trace.trace(s.points, ::xOf, { speedOf(it)?.let(::sy) }, bottom)
                ink.glow(c, trace.curve, WHITE, 3.5f, 0xCCFFFFFF.toInt())
            }
            c.restore()
            callouts(c, s, prev, ::y, ::sy)
            cursor(c, s, prev, ::y, ::sy)
            if (live) liveNow(c, s, ::y)
            if (hasFocus()) {
                ink.reset(0xFF80878C.toInt(), Paint.Style.STROKE, px(1).toFloat())
                ink.box.set(left - px(6), top - px(6), right + px(6), bottom + px(6)); c.drawRoundRect(ink.box, px(8).toFloat(), px(8).toFloat(), paint)
            }
        }

        /** A side title turned on its end, centred on its graph's height. */
        private fun axisTitle(c: Canvas, text: String, x: Float, y: Float = (top + bottom) / 2) {
            c.save(); c.rotate(-90f, x, y); ink.text(c, text, x, y, 22f, MUTED, Paint.Align.CENTER); c.restore()
        }

        /** A dark copy of the filled area, a little lower: the layer floats above the panel. */
        private fun depth(c: Canvas, area: Path) {
            c.save(); c.translate(0f, px(6).toFloat()); ink.reset(0x70000000); c.drawPath(area, paint); c.restore()
        }

        private fun legend(c: Canvas, charging: Boolean, previous: Boolean, start: Float, base: Float = px(46).toFloat(), speedRow: Boolean = false) {
            var x = start
            // The Battery % | Time switch sits at the right while charging; live drive's kW number sits there while driving.
            val limit = if (live && !speedRow) right - ink.width("+888 kW", LIVE_NOW, Fonts.MEDIUM) - px(40) else (width - px(if (charging) 360 else 30)).toFloat()
            fun item(name: String, mark: (Float) -> Unit) {
                val end = x + px(52) + ink.width(name, 22f)
                if (end > limit) { x = Float.MAX_VALUE / 2; return }
                mark(x); ink.text(c, name, x + px(52), base, 22f); x = end + px(40)
            }
            fun lineMark(color: Int, dashed: Boolean) = { at: Float ->
                ink.reset(color, Paint.Style.STROKE, px(4).toFloat()); if (dashed) paint.pathEffect = ink.dash; c.drawLine(at, base - px(8), at + px(40), base - px(8), paint)
            }
            fun boxMark(color: Int) = { at: Float -> ink.reset(color); ink.box.set(at + px(8), base - px(20), at + px(32), base + px(2)); c.drawRoundRect(ink.box, px(4).toFloat(), px(4).toFloat(), paint) }
            if (charging) {
                item("Latest charge", lineMark(WHITE, false))
                if (previous) item("Previous charge", lineMark(0xFFA9AEB2.toInt(), true))
            } else {
                if (!speedRow) { item("Power (kW, +)", boxMark(RED)); item("Regen (kW, −)", boxMark(GREEN)) }
                if (speedRow || !split) { item("Speed (${if (miles()) "mph" else "km/h"})", lineMark(WHITE, false)); item("Avg", lineMark(0xFFC9CED2.toInt(), true)) }
            }
        }

        /** Round minutes (or seconds, or battery %) inside the zoom window. */
        private fun xTicks(c: Canvas, charging: Boolean) {
            val ticks = mutableListOf<Pair<Float, String>>()
            if (charging && soc) {
                val from = winA * 100; val to = winB * 100
                val every = listOf(1, 2, 5, 10, 20).first { (to - from) / it <= 6 }
                var v = ceil(from / every) * every
                while (v <= to + .001f) { ticks += v / 100 to "${v.roundToInt()}%"; v += every }
            } else {
                val span = timeSpan() / 1000f; val from = winA * span; val to = winB * span
                val every = listOf(10, 15, 30, 60, 120, 300, 600, 900, 1200, 1800, 3600, 7200).firstOrNull { (to - from) / it <= 6 } ?: 14_400
                var v = ceil(from / every) * every
                while (v <= to + .001f) { ticks += v / span to if (every < 60) "${v.roundToInt() / 60}:${String.format(Locale.US, "%02d", v.roundToInt() % 60)}" else "${(v / 60).roundToInt()} min"; v += every }
            }
            for ((f, label) in ticks) {
                val xx = xf(f)
                ink.reset(0xFF262B2F.toInt(), Paint.Style.STROKE, px(1).coerceAtLeast(1).toFloat()); c.drawLine(xx, top, xx, powerBottom, paint)
                if (split) c.drawLine(xx, speedTop, xx, bottom, paint)
                paint.color = 0xFF969DA2.toInt(); c.drawLine(xx, bottom, xx, bottom + px(8), paint)
                ink.text(c, label, xx, bottom + px(36), 22f, 0xFFB8BEC2.toInt(), when { xx > right - px(50) -> Paint.Align.RIGHT; xx < left + px(50) -> Paint.Align.LEFT; else -> Paint.Align.CENTER })
            }
            if (kind == EnergyKind.CHARGE) ink.text(c, if (soc) "Battery charge" else "Time", (left + right) / 2, bottom + px(78), 23f, MUTED, Paint.Align.CENTER)
        }

        /** On the time scale, where the battery passed each round %, along the top. */
        private fun percentTicks(c: Canvas, s: EnergySession) {
            val pts = s.points.filter { it.percent != null }
            val first = pts.firstOrNull()?.percent ?: return; val last = pts.last().percent!!
            val every = if (last - first > 40) 10 else 5
            var v = ceil(first / every) * every
            var lastX = -Float.MAX_VALUE
            while (v <= last) {
                // The battery climbs fast at first: skip a mark that would crowd the one before it.
                pts.firstOrNull { it.percent!! >= v }?.let(::xOf)?.takeIf { it in left..right && it - lastX >= px(70) }?.let { xx ->
                    lastX = xx
                    ink.reset(0xFF969DA2.toInt(), Paint.Style.STROKE, px(1.5f).toFloat()); c.drawLine(xx, top - px(10), xx, top, paint)
                    ink.text(c, "${v.roundToInt()}%", xx, top - px(18), 21f, 0xFFB8BEC2.toInt(), Paint.Align.CENTER)
                }
                v += every
            }
        }

        // The dot sits on the highest plotted point; the chip's number is the session's own peak, which saw every reading (like the summary).
        private fun callouts(c: Canvas, s: EnergySession, prev: EnergySession?, y: (Float) -> Float, sy: (Float) -> Float) {
            fun inside(x: Float) = x in left..right
            if (kind == EnergyKind.DRIVE) {
                s.avgSpeed?.let { avg -> ink.chip(c, "Avg ${mph(avg)}", right - px(110), sy(avg * speedFactor()) - px(10), left, right) }
                s.points.filter { speedOf(it) != null }.maxByOrNull { speedOf(it)!! }?.let { p ->
                    val xx = xOf(p) ?: return@let
                    if (inside(xx)) { val yy = sy(speedOf(p)!!); ink.dot(c, xx, yy); ink.chip(c, "Peak ${mph(s.peakSpeed ?: p.speed)}", xx, yy - px(16), left, right) }
                }
                return
            }
            val peak = s.points.filter { kw(it) != null }.maxByOrNull { kw(it)!! }
            peak?.let { p -> xOf(p)?.takeIf(::inside)?.let { xx -> val yy = y(kw(p)!!); ink.dot(c, xx, yy); ink.chip(c, "Peak ${BarText.number(s.peakKw ?: kw(p)!!)} kW", xx + px(90), yy - px(18), left, right) } }
            prev?.points?.filter { kw(it) != null }?.maxByOrNull { kw(it)!! }?.let { p ->
                xOf(p)?.takeIf(::inside)?.let { xx -> ink.chip(c, "Previous ${BarText.number(kw(p)!!)} kW", xx + px(40), y(kw(p)!!) + px(58), left, right) }
            }
            val last = s.points.lastOrNull { kw(it) != null }
            if (!s.active && last != null && last != peak) xOf(last)?.takeIf(::inside)?.let { xx ->
                ink.chip(c, "Finished ${duration(s)}${last.percent?.let { " · ${it.roundToInt()}%" } ?: ""}", xx - px(60), y(kw(last)!!) - px(18), left, right)
            }
        }

        /** Live drive: the newest sample's dot, and its kW big at the top right above the graph, green for regen and red
         *  for power, so it never covers the line (owner, 12/8). */
        private fun liveNow(c: Canvas, s: EnergySession, y: (Float) -> Float) {
            val p = s.points.lastOrNull { kw(it) != null } ?: return
            val v = kw(p)!!; val x = xOf(p) ?: return
            val n = BarText.number(abs(v))
            val color = if (n == "0") MUTED else if (v < 0) GREEN else RED  // rounds to 0: plain grey "0 kW", no sign
            ink.dot(c, x, y(v), color)
            ink.text(c, "${if (n == "0") "" else if (v < 0) "−" else "+"}$n kW", right, top - px(14), LIVE_NOW, color, Paint.Align.RIGHT, weight = Fonts.MEDIUM)
        }

        /** The finger's line, dots on each curve, and a box with the numbers that follows it. */
        private fun cursor(c: Canvas, s: EnergySession, prev: EnergySession?, y: (Float) -> Float, sy: (Float) -> Float) {
            if (live) return  // nothing covers the live graph (owner, 12/8)
            val p = cursorPoint() ?: return
            val cx = xOf(p)?.takeIf { it in left..right } ?: return
            ink.reset(WHITE, Paint.Style.STROKE, px(2).toFloat()); c.drawLine(cx, top, cx, bottom, paint)
            ink.reset(0x40FFFFFF); c.drawCircle(cx, bottom - px(40), px(26).toFloat(), paint)
            val rows = mutableListOf<Triple<String, String, Int>>()
            if (kind == EnergyKind.DRIVE) {
                rows += Triple("Speed", mph(p.speed), WHITE)
                kw(p)?.let { v -> rows += if (v < 0) Triple("Regen", "${BarText.number(-v)} kW", GREEN) else Triple("Power", "${BarText.number(v)} kW", RED) }
                    ?: run { rows += Triple("Power", "—", WHITE) }
                rows += Triple("Battery", p.percent?.let { "${one(it.toDouble())}%" } ?: "—", WHITE)
                kw(p)?.let { ink.dot(c, cx, y(it), if (it < 0) GREEN else RED) }
                speedOf(p)?.let { ink.dot(c, cx, sy(it)) }
            } else {
                rows += Triple("Power", kw(p)?.let { "${BarText.number(it)} kW" } ?: "—", WHITE)
                rows += Triple("Battery", p.percent?.let { "${it.roundToInt()}%" } ?: "—", WHITE)
                rows += Triple("Added", "${one(addedTo(s, p.ms))} kWh", WHITE)
                prev?.let { other ->
                    val q = other.points.filter { kw(it) != null && frac(it) != null }.minByOrNull { abs(frac(it)!! - frac(p)!!) }
                    rows += Triple("Previous", q?.let { "${BarText.number(kw(it)!!)} kW" } ?: "—", 0xFFB8BEC2.toInt())
                    q?.let { ink.dot(c, cx, y(kw(it)!!), 0xFFA9AEB2.toInt()) }
                }
                kw(p)?.let { ink.dot(c, cx, y(it)) }
            }
            val w = px(330).toFloat(); val h = px(78 + 52 * rows.size).toFloat()
            val l = if (cx + px(30) + w <= right) cx + px(30) else (cx - px(30) - w).coerceAtLeast(left)
            val t = top + px(14)
            ink.box.set(l, t, l + w, t + h)
            ink.reset(0xF21C2024.toInt()); paint.setShadowLayer(px(18).toFloat(), 0f, px(8).toFloat(), 0xE0000000.toInt()); c.drawRoundRect(ink.box, px(14).toFloat(), px(14).toFloat(), paint)
            ink.reset(0xFF4A5055.toInt(), Paint.Style.STROKE, px(1.5f).toFloat()); c.drawRoundRect(ink.box, px(14).toFloat(), px(14).toFloat(), paint)
            ink.text(c, mmss(p.ms), l + px(22), t + px(46), 34f, weight = Fonts.MEDIUM)
            ink.text(c, clock(s.start + p.ms), l + w - px(22), t + px(44), 22f, MUTED, Paint.Align.RIGHT)
            ink.reset(0xFF3A4044.toInt(), Paint.Style.STROKE, px(1).coerceAtLeast(1).toFloat()); c.drawLine(l + px(22), t + px(64), l + w - px(22), t + px(64), paint)
            rows.forEachIndexed { i, (name, value, color) ->
                val yy = t + px(104 + 52 * i)
                ink.text(c, name, l + px(22), yy, 24f, MUTED)
                ink.text(c, value, l + w - px(22), yy, 28f, color, Paint.Align.RIGHT, w * .55f, Fonts.MEDIUM)
            }
        }


        private fun inspect(x: Float) {
            val s = chosen ?: return
            val point = s.points.filter { shown(it) }.minByOrNull { abs((xOf(it) ?: Float.MAX_VALUE) - x) } ?: return
            cursor = point.ms; updateCharts()
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (chosen == null || live) return false  // live drive has no cursor or zoom, so a touch must not bring up Reset zoom
            pinch.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { multi = false; parent?.requestDisallowInterceptTouchEvent(true); inspect(event.x) }
                MotionEvent.ACTION_POINTER_DOWN -> multi = true
                MotionEvent.ACTION_MOVE -> if (!multi && !pinch.isInProgress) inspect(event.x)
                MotionEvent.ACTION_UP -> { if (!multi) { inspect(event.x); performClick() }; parent?.requestDisallowInterceptTouchEvent(false) }
                MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick(); return true }
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (live) return
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            if (action != AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && action != AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return super.performAccessibilityAction(action, arguments)
            if (live) return false
            val points = chosen?.points?.filter(::shown).orEmpty()
            if (points.isEmpty()) return false
            val index = points.indices.minByOrNull { abs(points[it].ms - (cursor ?: 0)) } ?: 0
            cursor = points[(index + if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1).coerceIn(points.indices)].ms
            updateCharts(); announceForAccessibility(contentDescription); return true
        }
        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null)
            KeyEvent.KEYCODE_DPAD_RIGHT -> performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null)
            else -> super.onKeyDown(keyCode, event)
        }
    }

    /** kWh put in from the start of the charge to [ms], from power over time (gaps add nothing). */
    private fun addedTo(s: EnergySession, ms: Long): Double {
        var kwh = 0.0; var before: EnergyPoint? = null
        for (p in s.points) {
            if (p.ms > ms) break
            val a = before?.let(::kw); val b = kw(p)
            if (before != null && !p.gap && a != null && b != null) kwh += (a + b) / 2.0 * (p.ms - before.ms) / 3_600_000.0
            before = if (p.gap) null else p
        }
        return kwh
    }

    /** The whole drive or charge, small, with the zoom window on it: drag to move the window. */
    /** The Efficiency tab: totals on top, mi/kWh per drive over outside temperature on one drive axis, then by temperature range. */
    private inner class EfficiencyGraph : View(context) {
        private val ink = Ink()
        private val paint get() = ink.paint
        private val path = Path()
        private val left get() = px(118).toFloat()
        private val right get() = width - px(40).toFloat()
        private val bandH get() = px(296).toFloat()
        private val cardTop get() = px(112).toFloat()
        private val cardBottom get() = height - bandH - px(16)
        private val effTop get() = cardTop + px(96)
        private val tempBottom get() = cardBottom - px(64)
        private val effBottom get() = effTop + (tempBottom - effTop - px(SPEED_GAP)) * .68f
        private val tempTop get() = effBottom + px(SPEED_GAP)
        private var downPick: Long? = null
        init { isFocusable = true; isClickable = true; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

        private fun slot() = (right - left) / effDrives.size.coerceAtLeast(1)
        private fun xAt(i: Int) = left + slot() * (i + .5f)
        private fun shownTemp(c: Float) = if (fahrenheit()) c * 9 / 5 + 32 else c
        private fun unit() = if (miles()) "mi/kWh" else "km/kWh"

        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            val list = effDrives.takeIf { it.isNotEmpty() } ?: return
            val avg = Efficiency.average(list, miles())
            totals(c, list, avg)
            ink.card(c, px(2).toFloat(), cardTop, width - px(2).toFloat(), cardBottom)
            ink.text(c, "Efficiency", px(26).toFloat(), cardTop + px(46), 30f, weight = Fonts.MEDIUM)
            legend(c, px(26) + ink.width("Efficiency", 30f) + px(56), cardTop + px(46),
                listOf("${unit()} per drive" to 0, "Trend (up to 5 drives)" to 1, "Avg" to 2))
            ink.well(c, left, effTop, right, effBottom); ink.well(c, left, tempTop, right, tempBottom)
            // mi/kWh scale: steps of 0.5 (1 for km/kWh), headroom above the best drive
            val step = if (miles()) .5f else 1f
            val high = ceil(max(list.maxOf { it.perKwh }, avg ?: 0f) * 1.12f / step) * step
            fun y(v: Float) = effBottom - v / high * (effBottom - effTop)
            for (i in 0..(high / step).roundToInt()) {
                val v = i * step
                ink.reset(0xFF262B2F.toInt(), Paint.Style.STROKE, px(1).coerceAtLeast(1).toFloat()); c.drawLine(left, y(v), right, y(v), paint)
                if (i % 2 == 0 || !miles()) ink.text(c, if (v % 1f == 0f) "${v.roundToInt()}" else one(v.toDouble()), left - px(14), y(v) + px(8), 22f, 0xFFB8BEC2.toInt(), Paint.Align.RIGHT)
            }
            axisTitle(c, unit(), (effTop + effBottom) / 2)
            val pick = list.indexOfFirst { it.session.id == effPick }
            val w = minOf(slot() * .6f, px(56).toFloat())
            list.forEachIndexed { i, d ->
                val x = xAt(i); val top = y(d.perKwh); val on = i == pick
                ink.reset(WHITE); paint.shader = if (on) LinearGradient(0f, top, 0f, effBottom, 0xE0EE2044.toInt(), 0x30EE2044, Shader.TileMode.CLAMP)
                    else LinearGradient(0f, top, 0f, effBottom, 0x66E8EAED, 0x06E8EAED, Shader.TileMode.CLAMP)
                c.drawRect(x - w / 2, top, x + w / 2, effBottom, paint)
                ink.reset(if (on) RED else 0xC0D2D5D8.toInt(), Paint.Style.STROKE, px(2).toFloat()); c.drawLine(x - w / 2, top, x + w / 2, top, paint)
            }
            curve(Efficiency.trend(list, miles()).mapIndexed { i, v -> xAt(i) to y(v) })
            ink.glow(c, path, WHITE, 3.5f, 0xCCFFFFFF.toInt())
            avg?.let { a ->
                ink.reset(0xFFC9CED2.toInt(), Paint.Style.STROKE, px(1.5f).toFloat()); paint.pathEffect = ink.dash; c.drawLine(left, y(a), right, y(a), paint)
                ink.chip(c, "Avg ${one(a.toDouble())} ${unit()}", left, y(a) + px(52), left, right)
            }
            list.indices.maxByOrNull { list[it].perKwh }?.takeIf { it != pick }?.let { i ->
                ink.dot(c, xAt(i), y(list[i].perKwh)); ink.chip(c, "Best ${one(list[i].perKwh.toDouble())}", xAt(i), y(list[i].perKwh) - px(16), left, right)
            }
            temperature(c, list)
            dates(c, list)
            if (pick >= 0) cursor(c, list, pick, ::y)
            bands(c, list)
            if (hasFocus()) {
                ink.reset(0xFF80878C.toInt(), Paint.Style.STROKE, px(1).toFloat())
                ink.box.set(left - px(6), effTop - px(6), right + px(6), tempBottom + px(6)); c.drawRoundRect(ink.box, px(8).toFloat(), px(8).toFloat(), paint)
            }
        }

        /** The same row of totals as the Charging tab, drawn in place. */
        private fun totals(c: Canvas, list: List<Efficiency.Drive>, avg: Float?) {
            val best = list.maxOf { it.perKwh }; val worst = list.minOf { it.perKwh }
            val dist = list.sumOf { it.session.meters } / if (miles()) 1609.344 else 1000.0
            val first = list.first().session.start
            val cells = listOf("Last ${list.size} drive${if (list.size == 1) "" else "s"}" to "${clock(first, "MMM d")} – ${list.last().session.start.let { if (at(it).toLocalDate() == LocalDate.now(ZoneId.systemDefault())) "Today" else clock(it, "MMM d") }}",
                "Average" to "${avg?.let { one(it.toDouble()) } ?: "—"} ${unit()}", "Best" to "${one(best.toDouble())} ${unit()}",
                "Worst" to "${one(worst.toDouble())} ${unit()}", "Distance" to "${dist.roundToInt()} ${if (miles()) "mi" else "km"}",
                "Net energy" to "${list.sumOf { it.session.net }.roundToInt()} kWh")  // used minus regen, what mi/kWh is from
            val cw = (width - px(4)) / cells.size.toFloat()
            cells.forEachIndexed { i, (name, value) ->
                val x = px(4) + i * cw + if (i == 0) 0 else px(22)
                if (i > 0) { ink.reset(OUTLINE_DULL, Paint.Style.STROKE, px(1).coerceAtLeast(1).toFloat()); c.drawLine(px(4) + i * cw, px(18).toFloat(), px(4) + i * cw, px(84).toFloat(), paint) }
                ink.text(c, name, x, px(36).toFloat(), 21f, MUTED, maxWidth = cw - px(30))
                ink.text(c, value, x, px(80).toFloat(), if (i == 0) 26f else 34f, maxWidth = cw - px(30))
            }
        }

        private fun legend(c: Canvas, start: Float, base: Float, items: List<Pair<String, Int>>) {
            var x = start
            for ((name, mark) in items) {
                when (mark) {
                    0 -> { ink.reset(WHITE); paint.shader = LinearGradient(0f, base - px(20), 0f, base + px(2), 0x99E8EAED.toInt(), 0x22E8EAED, Shader.TileMode.CLAMP)
                        ink.box.set(x + px(8), base - px(20), x + px(32), base + px(2)); c.drawRect(ink.box, paint) }
                    else -> { ink.reset(if (mark == 1) WHITE else 0xFFC9CED2.toInt(), Paint.Style.STROKE, px(4).toFloat()); if (mark == 2) paint.pathEffect = ink.dash
                        c.drawLine(x, base - px(8), x + px(40), base - px(8), paint) }
                }
                ink.text(c, name, x + px(52), base, 22f); x += px(52) + ink.width(name, 22f) + px(40)
            }
        }

        private fun axisTitle(c: Canvas, text: String, y: Float) {
            c.save(); c.rotate(-90f, px(34).toFloat(), y); ink.text(c, text, px(34).toFloat(), y, 22f, MUTED, Paint.Align.CENTER); c.restore()
        }

        /** A smooth line through [pts] into [path]. */
        private fun curve(pts: List<Pair<Float, Float>>) {
            path.reset()
            pts.forEachIndexed { i, (x, y) ->
                if (i == 0) path.moveTo(x, y)
                else { val (px0, py0) = pts[i - 1]; val mx = (px0 + x) / 2; path.cubicTo(mx, py0, mx, y, x, y) }
            }
        }

        /** 10–95 °F (−12–35 °C), widened in steps of 5° to fit the coldest and hottest drive, so none is drawn on the edge. */
        private fun tempRange(list: List<Efficiency.Drive>): Pair<Float, Float> {
            val f = fahrenheit(); val shown = list.mapNotNull { it.session.outsideC?.let(::shownTemp) }
            return min(if (f) 10f else -12f, floor((shown.minOrNull() ?: 99f) / 5) * 5) to max(if (f) 95f else 35f, ceil((shown.maxOrNull() ?: -99f) / 5) * 5)
        }

        /** Outside temperature at the start of each drive, like the drive report's speed graph. Drives saved before it was kept leave a gap. */
        private fun temperature(c: Canvas, list: List<Efficiency.Drive>) {
            val f = fahrenheit()
            ink.text(c, "Outside temperature", px(26).toFloat(), tempTop - px(24), 30f, weight = Fonts.MEDIUM)
            legend(c, px(26) + ink.width("Outside temperature", 30f) + px(56), tempTop - px(24), listOf("${if (f) "°F" else "°C"} when each drive started" to 1))
            val (lo, hi) = tempRange(list)
            fun ty(v: Float) = tempBottom - (v - lo) / (hi - lo) * (tempBottom - tempTop)
            for (v in if (f) listOf(32, 60, 90) else listOf(0, 15, 30)) {
                ink.reset(0xFF262B2F.toInt(), Paint.Style.STROKE, px(1).coerceAtLeast(1).toFloat()); c.drawLine(left, ty(v.toFloat()), right, ty(v.toFloat()), paint)
                ink.text(c, "$v°", left - px(14), ty(v.toFloat()) + px(8), 22f, 0xFFB8BEC2.toInt(), Paint.Align.RIGHT)
            }
            ink.text(c, "Freezing", right - px(10), ty(if (f) 32f else 0f) - px(8), 20f, MUTED, Paint.Align.RIGHT)
            axisTitle(c, if (f) "°F" else "°C", (tempTop + tempBottom) / 2)
            // each run of drives that have a temperature: soft fill below, glowing line on top
            var run = mutableListOf<Pair<Float, Float>>()
            fun draw() {
                if (run.size > 1) {
                    curve(run); val area = Path(path).apply { lineTo(run.last().first, tempBottom); lineTo(run.first().first, tempBottom); close() }
                    ink.reset(WHITE); paint.shader = LinearGradient(0f, tempTop, 0f, tempBottom, 0x38E8EAED, 0x00E8EAED, Shader.TileMode.CLAMP); c.drawPath(area, paint)
                    ink.glow(c, path, WHITE, 3f, 0xAAFFFFFF.toInt())
                } else run.singleOrNull()?.let { (x, y) -> ink.reset(WHITE); c.drawCircle(x, y, px(4).toFloat(), paint) }
                run = mutableListOf()
            }
            list.forEachIndexed { i, d -> d.session.outsideC?.let { run += xAt(i) to ty(shownTemp(it)) } ?: draw() }
            draw()
        }

        /** Dates under both graphs, spaced so they never touch; the newest reads "Today" when it was. */
        private fun dates(c: Canvas, list: List<Efficiency.Drive>) {
            val every = (px(130) / slot()).let { ceil(it).toInt() }.coerceAtLeast(1)
            val today = LocalDate.now(ZoneId.systemDefault())
            list.indices.filter { it % every == 0 || it == list.lastIndex }.filter { it == list.lastIndex || list.lastIndex - it >= every }.forEach { i ->
                val s = list[i].session
                val label = if (at(s.start).toLocalDate() == today && i == list.lastIndex) "Today" else clock(s.start, "MMM d")
                ink.text(c, label, xAt(i), tempBottom + px(36), 22f, 0xFFB8BEC2.toInt(), Paint.Align.CENTER)
            }
        }

        /** The picked drive: a line through both graphs, dots, and the same number box as the other graphs. */
        private fun cursor(c: Canvas, list: List<Efficiency.Drive>, i: Int, y: (Float) -> Float) {
            val d = list[i]; val s = d.session; val cx = xAt(i)
            ink.reset(WHITE, Paint.Style.STROKE, px(2).toFloat()); c.drawLine(cx, effTop, cx, tempBottom, paint)
            ink.dot(c, cx, y(d.perKwh), RED)
            val f = fahrenheit()
            s.outsideC?.let { t -> val (lo, hi) = tempRange(list)
                ink.dot(c, cx, tempBottom - (shownTemp(t) - lo) / (hi - lo) * (tempBottom - tempTop)) }
            val rows = listOf(Triple("Efficiency", "${one(d.perKwh.toDouble())} ${unit()}", RED),
                Triple("Outside", s.outsideC?.let { "${shownTemp(it).roundToInt()}°${if (f) "F" else "C"}" } ?: "—", WHITE),
                Triple("Distance", distance(s), WHITE), Triple("Avg speed", mph(s.avgSpeed), WHITE))
            val w = px(360).toFloat(); val h = px(78 + 52 * rows.size).toFloat()
            val l = if (cx + px(30) + w <= right) cx + px(30) else (cx - px(30) - w).coerceAtLeast(left)
            val t = effTop + px(14)
            ink.box.set(l, t, l + w, t + h)
            ink.reset(0xF21C2024.toInt()); paint.setShadowLayer(px(18).toFloat(), 0f, px(8).toFloat(), 0xE0000000.toInt()); c.drawRoundRect(ink.box, px(14).toFloat(), px(14).toFloat(), paint)
            ink.reset(0xFF4A5055.toInt(), Paint.Style.STROKE, px(1.5f).toFloat()); c.drawRoundRect(ink.box, px(14).toFloat(), px(14).toFloat(), paint)
            ink.text(c, clock(s.start, "EEE MMM d"), l + px(22), t + px(46), 34f, weight = Fonts.MEDIUM, maxWidth = w * .65f)
            ink.text(c, clock(s.start), l + w - px(22), t + px(44), 22f, MUTED, Paint.Align.RIGHT)
            ink.reset(0xFF3A4044.toInt(), Paint.Style.STROKE, px(1).coerceAtLeast(1).toFloat()); c.drawLine(l + px(22), t + px(64), l + w - px(22), t + px(64), paint)
            rows.forEachIndexed { k, (name, value, color) ->
                val yy = t + px(104 + 52 * k)
                ink.text(c, name, l + px(22), yy, 24f, MUTED)
                ink.text(c, value, l + w - px(22), yy, 28f, color, Paint.Align.RIGHT, w * .55f, Fonts.MEDIUM)
            }
        }

        /** Average mi/kWh in each outside-temperature range, with the same white fill and a bright end. */
        private fun bands(c: Canvas, list: List<Efficiency.Drive>) {
            val top = height - bandH
            ink.card(c, px(2).toFloat(), top, width - px(2).toFloat(), height - px(4).toFloat())
            ink.text(c, "By outside temperature", px(26).toFloat(), top + px(46), 30f, weight = Fonts.MEDIUM)
            val bands = Efficiency.bands(list, miles(), fahrenheit())
            val l = px(250).toFloat(); val r = width - px(240).toFloat()
            val high = max(bands.maxOf { it.perKwh ?: 0f } * 1.15f, 1f)
            bands.forEachIndexed { i, b ->
                val yy = top + px(80 + 50 * i)
                ink.text(c, b.label, px(26).toFloat(), yy + px(22), 24f)
                ink.box.set(l, yy, r, yy + px(28)); ink.reset(0xFF0A0C0E.toInt()); c.drawRoundRect(ink.box, px(6).toFloat(), px(6).toFloat(), paint)
                b.perKwh?.let { v ->
                    val end = l + v / high * (r - l)
                    ink.reset(WHITE); paint.shader = LinearGradient(l, 0f, end, 0f, 0x08E8EAED, 0x70E8EAED, Shader.TileMode.CLAMP)
                    ink.box.set(l, yy, end, yy + px(28)); c.drawRoundRect(ink.box, px(6).toFloat(), px(6).toFloat(), paint)
                    path.reset(); path.moveTo(end, yy + px(3)); path.lineTo(end, yy + px(25)); ink.glow(c, path, WHITE, 3f, 0xCCFFFFFF.toInt())
                    ink.text(c, "${one(v.toDouble())} ${unit()}", end + px(16), yy + px(22), 24f)
                }
                ink.text(c, if (b.count == 0) "No drives" else "${b.count} drive${if (b.count == 1) "" else "s"}", width - px(26).toFloat(), yy + px(22), 22f, MUTED, Paint.Align.RIGHT)
            }
        }

        private fun pickAt(x: Float) {
            val i = ((x - left) / slot()).toInt().coerceIn(0, effDrives.lastIndex)
            effDrives.getOrNull(i)?.session?.id?.let { if (it != effPick) { effPick = it; describe(); invalidate() } }
        }
        private fun describe() {
            val d = effDrives.firstOrNull { it.session.id == effPick } ?: return
            contentDescription = "Efficiency by drive. ${clock(d.session.start, "EEE MMM d")}: ${one(d.perKwh.toDouble())} ${unit()}" +
                (d.session.outsideC?.let { ", ${shownTemp(it).roundToInt()} degrees outside" } ?: "") + ". Use left and right to pick a drive, select to open it."
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (effDrives.isEmpty()) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downPick = effPick; parent?.requestDisallowInterceptTouchEvent(true); pickAt(event.x) }
                MotionEvent.ACTION_MOVE -> pickAt(event.x)
                MotionEvent.ACTION_UP -> {
                    pickAt(event.x); parent?.requestDisallowInterceptTouchEvent(false)
                    // A second tap on the same bar opens that drive.
                    if (effPick == downPick && event.y in effTop..tempBottom) effPick?.let(::openDrive) else performClick()
                }
                MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick(); return true }
        /** Picks the drive [by] bars over; with none picked yet, the first or last. */
        private fun step(by: Int): Boolean {
            val i = effDrives.indexOfFirst { it.session.id == effPick }.let { if (it < 0 && by < 0) effDrives.size else it }
            effDrives.getOrNull(i + by)?.let { effPick = it.session.id; describe(); invalidate() }; return true
        }
        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> step(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> step(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { effPick?.let(::openDrive); true }
            else -> super.onKeyDown(keyCode, event)
        }
        // TalkBack: swipe-scroll picks a drive, double tap opens it, like left, right and select.
        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (contentDescription == null) contentDescription = "Efficiency by drive. Scroll to pick a drive."
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> step(1).also { announceForAccessibility(contentDescription) }
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> step(-1).also { announceForAccessibility(contentDescription) }
            AccessibilityNodeInfo.ACTION_CLICK -> effPick?.let { openDrive(it); true } ?: super.performAccessibilityAction(action, arguments)
            else -> super.performAccessibilityAction(action, arguments)
        }
    }

    /** Live drive: −250 kW regen to +570 kW power in the truck bar meter's little bars, lit green or red out from zero (owner, 12/8). */
    private inner class LiveMeter : View(context) {
        private val ink = Ink()
        private val paint get() = ink.paint
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            ink.card(c, px(2).toFloat(), px(2).toFloat(), width - px(2).toFloat(), height - px(4).toFloat(), px(14).toFloat())
            val kw = BridgeService.latestTruck.rateMw?.takeIf { it.isFinite() }?.div(1_000_000f)
            ink.text(c, "Live meter   ·   ${when { kw == null -> "no reading"; BarText.number(abs(kw)) == "0" -> "no power flow"; kw < 0 -> "charging the battery"; else -> "using power" }}",
                px(26).toFloat(), px(38).toFloat(), 22f, MUTED)
            val l = px(96).toFloat(); val r = width - px(96).toFloat(); val t = px(100).toFloat(); val b = height - px(34).toFloat()
            ink.well(c, l, t, r, b)
            val zero = l + (r - l) * liveMeterAt(0f)
            val at = kw?.let { l + (r - l) * liveMeterAt(it) } ?: zero
            val color = if ((kw ?: 0f) < 0) GREEN else RED
            val bar = px(3).toFloat(); val step = px(8).toFloat()
            var x = l + px(6)
            while (x < r - px(6)) {
                val lit = kw != null && x + bar / 2 in min(at, zero)..max(at, zero)
                ink.reset(if (lit) color else 0xFF23272B.toInt())
                if (lit) paint.setShadowLayer(px(6).toFloat(), 0f, 0f, color)
                c.drawRect(x, t + px(6), x + bar, b - px(6), paint)
                x += step
            }
            ink.reset(WHITE); c.drawRect(zero - px(3) / 2f, t - px(4), zero + px(3) / 2f, b + px(4), paint)
            // This drive's peaks so far: a red tick at the most power, a green one at the most regen (owner, 12/8). The plot
            // points keep only some readings, so the drive's own peaks (from every reading) come along with them.
            val (peakRegen, peakPower) = livePeaks(chosen, kw)
            peakRegen?.let { tick(c, it, GREEN, l, r, t, b, zero) }
            peakPower?.let { tick(c, it, RED, l, r, t, b, zero) }
            ink.text(c, "−250", l - px(14), b - px(8), 21f, MUTED, Paint.Align.RIGHT)
            ink.text(c, "+570", r + px(14), b - px(8), 21f, MUTED)
            contentDescription = (kw?.let { "Live meter, ${if (it < 0) "regen" else "power"} ${BarText.number(abs(it))} kilowatts" } ?: "Live meter, no reading") +
                (peakPower?.let { ". Most power this drive ${BarText.number(it)} kilowatts" } ?: "") +
                (peakRegen?.let { ". Most regen ${BarText.number(-it)} kilowatts" } ?: "")
        }

        /** A peak at [v] kW: a tick just above and just below the bars (never across them), its number on top, centered
         *  on the tick but kept on its own side of zero and inside the meter (owner, 12/8). */
        private fun tick(c: Canvas, v: Float, color: Int, l: Float, r: Float, t: Float, b: Float, zero: Float) {
            val x = l + (r - l) * liveMeterAt(v)
            ink.reset(color); paint.setShadowLayer(px(6).toFloat(), 0f, 0f, color)
            c.drawRect(x - px(5) / 2f, t - px(14), x + px(5) / 2f, t - px(2), paint)
            c.drawRect(x - px(5) / 2f, b + px(2), x + px(5) / 2f, b + px(14), paint)
            val label = "${if (v < 0) "−" else "+"}${BarText.number(abs(v))} kW"
            val cx = peakLabelX(x, ink.width(label, 26f, Fonts.MEDIUM) / 2, l, r, zero, px(8).toFloat(), v < 0)
            ink.text(c, label, cx, t - px(22), 26f, color, Paint.Align.CENTER, weight = Fonts.MEDIUM)
        }
    }

    private inner class Strip : View(context) {
        private val ink = Ink()
        private val paint get() = ink.paint
        private val trace = Tracer()
        private val l get() = px(96).toFloat()
        private val r get() = width - px(96).toFloat()
        private val t get() = px(54).toFloat()
        private val b get() = height - px(18).toFloat()
        private var grab = 0f
        /** -1 dragging the left end, 1 the right end, 0 moving the whole window. */
        private var edge = 0
        init { isFocusable = true; isClickable = true; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
        private fun at(f: Float) = if (kind == EnergyKind.CHARGE && soc) "${(f * 100).roundToInt()}%" else mmss((f * timeSpan()).toLong())

        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            val charging = kind == EnergyKind.CHARGE
            ink.card(c, px(2).toFloat(), px(2).toFloat(), width - px(2).toFloat(), height - px(4).toFloat(), px(14).toFloat())
            val s = chosen ?: return
            ink.text(c, "Whole ${if (charging) "charge" else "drive"}${if (zoomed) "   ·   Zoom ${one((1 / (winB - winA)).toDouble())}×   ·   ${windowText()}" else "   ·   drag an end or pinch the graph to zoom in"}",
                px(26).toFloat(), px(38).toFloat(), 22f, MUTED, maxWidth = width - px(60).toFloat())
            ink.well(c, l, t, r, b)
            fun xf(f: Float) = l + f * (r - l)
            val prev = if (compare && charging) previousCharge() else null
            val (low, high, _) = kwScale(s, prev)
            fun y(v: Float) = b - (v - low) / (high - low) * (b - t)
            c.save(); c.clipRect(l, t, r, b)
            if (charging) {
                prev?.let { p -> trace.trace(p.points, { frac(it)?.let(::xf) }, { kw(it)?.let(::y) }, b); ink.reset(0xFF8A9095.toInt(), Paint.Style.STROKE, px(1.5f).toFloat()); paint.pathEffect = ink.dash; c.drawPath(trace.curve, paint) }
                trace.trace(s.points, { frac(it)?.let(::xf) }, { kw(it)?.let(::y) }, b)
                ink.reset(0x55E8EAED); c.drawPath(trace.area, paint); ink.reset(WHITE, Paint.Style.STROKE, px(2).toFloat()); c.drawPath(trace.curve, paint)
            } else {
                val zero = y(0f)
                trace.trace(s.points, { frac(it)?.let(::xf) }, { kw(it)?.let(::y) }, zero)
                c.save(); c.clipRect(l, t, r, zero); ink.reset(0xB0EE2044.toInt()); c.drawPath(trace.area, paint); c.restore()
                c.save(); c.clipRect(l, zero, r, b); ink.reset(0xB072D65C.toInt()); c.drawPath(trace.area, paint); c.restore()
                val top = max(10f, s.points.mapNotNull(::speedOf).maxOrNull() ?: 0f)
                trace.trace(s.points, { frac(it)?.let(::xf) }, { speedOf(it)?.let { v -> b - v / top * (b - t) } }, b)
                ink.reset(0xFFC9CED2.toInt(), Paint.Style.STROKE, px(1.5f).toFloat()); c.drawPath(trace.curve, paint)
            }
            // Outside the window is dimmed; the window is outlined with a handle at each end.
            ink.reset(0xB0000000.toInt()); c.drawRect(l, t, xf(winA), b, paint); c.drawRect(xf(winB), t, r, b, paint)
            c.restore()
            ink.box.set(xf(winA), t - px(4), xf(winB), b + px(4))
            ink.reset(WHITE, Paint.Style.STROKE, px(3).toFloat()); paint.setShadowLayer(px(8).toFloat(), 0f, 0f, 0x99FFFFFF.toInt()); c.drawRoundRect(ink.box, px(8).toFloat(), px(8).toFloat(), paint)
            for (edge in listOf(xf(winA), xf(winB))) { ink.reset(WHITE); ink.box.set(edge - px(6), (t + b) / 2 - px(20), edge + px(6), (t + b) / 2 + px(20)); c.drawRoundRect(ink.box, px(6).toFloat(), px(6).toFloat(), paint) }
            cursorPoint()?.let(::frac)?.let { f -> ink.reset(0xCCFFFFFF.toInt(), Paint.Style.STROKE, px(1.5f).toFloat()); c.drawLine(xf(f), t, xf(f), b, paint) }
            val end = if (charging && soc) "100%" else mmss(timeSpan())
            ink.text(c, if (charging && soc) "0%" else "0:00", l - px(14), b - px(6), 21f, MUTED, Paint.Align.RIGHT)
            ink.text(c, end, r + px(14), b - px(6), 21f, MUTED)
            // While an end is dragged, its time rides on the handle (owner, 12/7).
            if (edge != 0) {
                val f = if (edge < 0) winA else winB
                val x = xf(f).coerceIn(l + px(50), r - px(50))
                ink.reset(0xF0000000.toInt()); ink.box.set(x - px(50), t - px(40), x + px(50), t - px(4)); c.drawRoundRect(ink.box, px(8).toFloat(), px(8).toFloat(), paint)
                ink.text(c, at(f), x, t - px(12), 24f, WHITE, Paint.Align.CENTER)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (chosen == null) return false
            val f = ((event.x - l) / (r - l).coerceAtLeast(1f))
            val w = winB - winA
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    edge = endAt(event.x)
                    grab = if (f in winA..winB) f - winA else w / 2
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false); edge = 0; invalidate()
                    if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                }
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE) {
                when {
                    edge < 0 -> winA = f.coerceIn(0f, winB - MIN_WINDOW)
                    edge > 0 -> winB = f.coerceIn(winA + MIN_WINDOW, 1f)
                    else -> { val a = (f - grab).coerceIn(0f, 1f - w); winA = a; winB = a + w }
                }
                zoomChanged()
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick(); return true }
        /** Which end handle a touch at x grabs: the nearer one within reach, or 0 for the window itself. */
        private fun endAt(x: Float): Int {
            val a = l + winA * (r - l); val b = l + winB * (r - l)
            val reach = minOf(px(36).toFloat(), (b - a) / 3)  // the middle third always moves a narrow window
            val da = abs(x - a); val db = abs(x - b)
            return when { da > reach && db > reach -> 0; da <= db -> -1; else -> 1 }
        }
    }

    private companion object {
        const val RED = 0xFFEE2044.toInt()
        const val GM_RED = 0xFFC62828.toInt()  // the weather card's picked day and Close
        const val GREEN = 0xFF72D65C.toInt()
        const val STRIP_H = 120
        /** Live drive's meter: twice the strip's height, room for the peak numbers above the bars (owner, 12/8). */
        const val LIVE_METER_H = STRIP_H * 2
        /** Live drive's kW number, top right above the power graph. */
        const val LIVE_NOW = 64f
        const val SPEED_GAP = 72  // room for the speed graph's title row
        const val SHORT_METERS = 160.9344  // 0.1 mi
        /** Pinching stops at 25 times. */
        const val MIN_WINDOW = 0.04f
    }
}

/** Where [kw] sits on the live meter, 0..1 from −250 kW regen to +570 kW power, like the truck bar's meter (zero at 250/820). */
internal fun liveMeterAt(kw: Float): Float {
    val zero = 250f / 820f
    return (if (kw < 0) zero * (1 + kw / 250f) else zero + (1 - zero) * kw / 570f).coerceIn(0f, 1f)
}

/** Live drive's graph starts at the drive's start and fills up to 30 minutes, then keeps the last 30 (owner, 12/11; was 10). */
internal fun liveStart(spanMs: Long): Float = max(0f, 1f - LIVE_WINDOW_MS / spanMs.coerceAtLeast(1).toFloat())
internal const val LIVE_WINDOW_MS = 30 * 60_000f

/** Where a peak's number is centered: over its tick at [x], but inside the meter [l]..[r] and at least [gap] from [zero]
 *  on its own side (regen left, power right). [half] is half the number's width. */
internal fun peakLabelX(x: Float, half: Float, l: Float, r: Float, zero: Float, gap: Float, regen: Boolean): Float =
    if (regen) x.coerceIn(l + half, max(l + half, zero - gap - half)) else x.coerceIn(min(r - half, zero + gap + half), r - half)

/** The live meter's peak ticks from this drive's kW readings: (most regen, below zero; most power, above zero), each null until there is one. */
/** [s]'s peaks with the live [kw]: its plot points plus its own peaks, which saw every reading the points dropped. */
internal fun livePeaks(s: EnergySession?, kw: Float?) =
    livePeaks(s?.let { d -> d.points.mapNotNull { it.kw } + listOfNotNull(d.peakKw, d.peakRegenKw) }.orEmpty() + listOfNotNull(kw))

internal fun livePeaks(kw: List<Float>): Pair<Float?, Float?> {
    val ok = kw.filter { it.isFinite() }
    return ok.filter { it < 0 }.minOrNull() to ok.filter { it > 0 }.maxOrNull()
}
