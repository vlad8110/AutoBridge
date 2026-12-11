package dev.autobridge

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Rect
import android.graphics.Path
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the bar shows, worked out from [Truck] (pure, so it's unit-tested). "—" where the truck shares nothing. */
object BarText {
    data class Bar(
        val gear: String, val gearWord: String,
        val range: String, val rangeUnit: String,
        val mid: String, val midUnit: String,                              // speed
        val timeLeft: String,                                             // charging only: "1 h 45 min"
        val meterRight: String,
        val meterFrom: Float, val meterTo: Float, val meterMark: Float,      // 0..1 across the meter
        val power: String, val caption: String,
        val brakeOn: Boolean,
        val percent: String,
        val showSpeed: Boolean = true,  // only out of Park (also when the gear is unknown)
        val drivingMeter: Boolean = false,
        val regenNow: Boolean = false,
    )

    private const val NONE = "—"
    /**
     * The owner's Sierra scale: equal kW occupy equal distance on both sides of zero.
     */
    const val REGEN_KW = 250f
    const val POWER_KW = 570f
    const val METER_ZERO = REGEN_KW / (REGEN_KW + POWER_KW)

    /** Where [kw] sits across the driving meter (0..1); negative kW is regen. */
    fun meterAt(kw: Float): Float = if (kw < 0f) METER_ZERO * (1 - (-kw / REGEN_KW).coerceAtMost(1f))
        else METER_ZERO + (1 - METER_ZERO) * (kw / POWER_KW).coerceAtMost(1f)

    fun of(t: Truck, localeMiles: Boolean): Bar {
        val miles = t.miles ?: localeMiles
        val gear = t.gear?.let(Truck::gearName) ?: NONE
        val kw = t.rateMw?.let { it / 1_000_000f }
        val pct = t.batteryPercent
        val common = Bar(
            gear = gear,
            gearWord = when (gear) { "P" -> "Park"; "R" -> "Reverse"; "N" -> "Neutral"; "D" -> "Drive"; NONE -> ""; else -> "Gear $gear" },
            range = t.rangeM?.let { "${(if (miles) it / 1609.344f else it / 1000).toInt()}" } ?: NONE,  // rounded down, like GM's own display
            rangeUnit = if (miles) "mi" else "km",
            mid = t.speedMs?.let { "${(it * if (miles) 2.23694f else 3.6f).roundToInt()}" } ?: NONE,
            midUnit = if (miles) "mph" else "km/h", timeLeft = "",
            meterRight = "", meterFrom = 0f, meterTo = 0f, meterMark = -1f,
            power = NONE, caption = "",
            brakeOn = t.parkingBrake == true,
            percent = pct?.toString() ?: NONE,
            showSpeed = gear != "P",
        )
        return if (t.charging) common.copy(
            timeLeft = t.chargeSec?.let(::duration) ?: "",
            meterRight = t.chargeLimit?.let { "Limit ${it.roundToInt()}%" } ?: "",
            meterFrom = 0f, meterTo = (pct ?: 0) / 100f, meterMark = t.chargeLimit?.let { it / 100f } ?: -1f,
            power = kw?.let { number(abs(it)) } ?: NONE,
            caption = t.currentA?.let { "${it.roundToInt()} A max" } ?: "",
        ) else if (gear == "P") common.copy(
            meterTo = (pct ?: 0) / 100f,
        ) else {
            // Truck reports power positive when the battery is drained, negative when regen fills it.
            val at = meterAt(kw ?: 0f)
            common.copy(
                drivingMeter = true, regenNow = (kw ?: 0f) < 0f,
                meterFrom = minOf(METER_ZERO, at), meterTo = maxOf(METER_ZERO, at), meterMark = at,
                power = kw?.let { if (it < 0f) "−" + number(-it) else number(it) } ?: NONE,
                caption = when (t.regen) { 1 -> "Regen off"; 2 -> "Partial regen"; 3 -> "One-pedal"; else -> "" },
            )
        }
    }

    /** The charge port is open with no cable in and the truck isn't charging: close it. Plugged in (waiting for scheduled
     *  charging, or full) is not an alert (owner, 12/8). Never a reason to switch the driving meter into charging mode. */
    fun portAlert(t: Truck) = !t.charging && t.portOpen == true && t.portConnected != true

    enum class Temperature { COLD, NORMAL, HOT }
    fun temperature(c: Double?, fahrenheit: Boolean = false): Temperature {
        if (c == null || !c.isFinite()) return Temperature.NORMAL
        val shown = Weather.temp(c, fahrenheit)
        return when {
            shown <= if (fahrenheit) 41 else 5 -> Temperature.COLD
            shown >= if (fahrenheit) 86 else 30 -> Temperature.HOT
            else -> Temperature.NORMAL
        }
    }

    /** 900 -> "15 min", 6300 -> "1 h 45 min", 3600 -> "1 h" (minutes rounded up, so it never says 0 while charging). */
    fun duration(sec: Int): String {
        val min = (sec.coerceAtLeast(0) + 59) / 60
        return when { min < 60 -> "$min min"; min % 60 == 0 -> "${min / 60} h"; else -> "${min / 60} h ${min % 60} min" }
    }

    /** 8 -> "8", 7.36 -> "7.4", 62.4 -> "62" (whole kW once it's 10 or more). */
    fun number(kw: Float): String = if (kw >= 10) "${kw.roundToInt()}" else String.format(java.util.Locale.US, "%.1f", kw).removeSuffix(".0")
}

/** The approved black/gray instrument strip. Range, weather, EQ and the meter respond to taps, the Park tile to a hold. */
class TruckBar(context: Context, private val historySource: () -> List<EnergySession> = EnergyReports::sessions) : FrameLayout(context) {
    var onWeather: (() -> Unit)? = null
    var onEq: (() -> Unit)? = null
    /** Long press while the EQ tile is the Android Auto button: straight to the EQ. */
    var onEqHold: (() -> Unit)? = null
    var onReport: ((EnergyKind) -> Unit)? = null
    /** The Park tile held, or tapped while it's dog mode's Close button. */
    var onDog: (() -> Unit)? = null
    private var reports = emptyList<EnergySession>()
    private val barH = height(context)
    private var truck = Truck()
    private var b = BarText.of(truck, Truck.localeMiles())
    private var weather: Weather.Sample? = null
    private var eqOn = false
    private var efficiency = "—"
    private var distance = "—"
    private val gearTrip = Tile(Part.GEAR)
    private val range = Tile(Part.RANGE)
    private val meter = Tile(Part.METER)
    private val outside = Tile(Part.WEATHER)
    private val eq = Tile(Part.EQ)
    // Big tiles at both ends, small ones beside the middle, the last drive / power meter centered.
    private val tiles = listOf(gearTrip, eq, meter, outside, range)
    private val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private var updatedAt = 0L
    private val sierra = !Settings.silverado(context)
    /** When the open-port alert began; in Park it waits 15 s, the time it takes to plug the cable in (owner, 12/8). */
    private var portOpenAt = 0L
    /** Rain, snow or a storm's flash animate the temperature tile; otherwise it redraws only with new readings. */
    private fun falling() = weather?.let { Weather.kind(it.code) in listOf("rain", "snow") || it.code in 95..99 } == true
    private fun portShown() = BarText.portAlert(truck) && (truck.gear?.let { it != 4 } == true || SystemClock.uptimeMillis() - portOpenAt >= 15_000)  // gear not known yet: wait as in Park
    private fun dogHold() = sierra && truck.gear == 4 && !gearTrip.closes
    private fun meterTaps() = truck.gear == 4 || meter.closes || sierra
    private fun reportKind() = if (truck.charging) EnergyKind.CHARGE else reports.lastOrNull()?.kind ?: EnergyKind.DRIVE
    private val tick = object : Runnable {
        override fun run() {
            val live = isShown && windowVisibility == VISIBLE
            if (live) {
                val now = SystemClock.uptimeMillis()
                if (now - updatedAt >= 1000) {
                    Weather.refresh(context)
                    show(truck)
                    updatedAt = now
                } else { if (falling()) outside.invalidate(); if (truck.charging || BarText.portAlert(truck)) meter.invalidate() }
            }
            if (live) postDelayed(this, if (truck.charging || BarText.portAlert(truck) || falling()) 80L else 1000L)
        }
    }

    init {
        setBackgroundColor(BLACK)
        tiles.forEach { row.addView(it, LinearLayout.LayoutParams(0, -1, if (it === meter) 1f else 0f)) }
        addView(row, LayoutParams(-1, -1))
        layoutParams = LinearLayout.LayoutParams(-1, barH.coerceAtLeast(64))
        range.setOnClickListener { BridgeService.instance?.showDriverMap() }
        outside.setOnClickListener { onWeather?.invoke() }
        eq.setOnClickListener { onEq?.invoke() }
        eq.setOnLongClickListener { (eq.home && !eqOpen).also { if (it) onEqHold?.invoke() } }
        eq.isLongClickable = false  // only while it's the Android Auto button
        eq.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (eq.home && !eqOpen) info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK, "Open equalizer"))
            }
        }
        // Park: the reports; driving: live drive (Sierra; the Silverado look keeps it display only).
        gearTrip.setOnClickListener { if (gearTrip.closes) onDog?.invoke() }
        gearTrip.setOnLongClickListener { dogHold().also { if (it) onDog?.invoke() } }
        meter.setOnClickListener { if (meterTaps()) onReport?.invoke(reportKind()) }
        show(truck)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = resolveSize(barH.coerceAtLeast(64), heightMeasureSpec)
        val unit = minOf(h * 0.82f, w / 8f).roundToInt().coerceAtLeast(1)
        val gap = (unit * 0.08f).roundToInt()
        // Tiles sit on the bottom edge (just room for their outline); the space that was below them goes back to the screen above.
        val above = (h - unit) / 2; val below = (gap / 4).coerceAtLeast(2)
        row.setPadding(gap, above, gap, below)
        // EQ as wide as the temperature, both 25% narrower than before for the middle tile (owner, 12/8); the two end tiles
        // give up the difference, so the middle tile stays centered.
        val small = (unit * 1.2f * 0.75f).roundToInt(); val big = (unit * 1.775f).roundToInt()
        val widths = listOf(big, small, 0, small, big)  // gear and trip, EQ, meter, outside, range
        tiles.forEachIndexed { i, tile ->
            (tile.layoutParams as LinearLayout.LayoutParams).apply {
                width = widths[i]; height = unit; marginEnd = if (i == tiles.lastIndex) 0 else gap
                resolveLayoutDirection(layoutDirection)
            }
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(above + unit + below, MeasureSpec.EXACTLY))
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        removeCallbacks(tick)
        if (visibility == VISIBLE && isShown) post(tick)
    }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) {
            removeCallbacks(tick)
            if (isShown && windowVisibility == VISIBLE) post(tick)
        }
    }

    /** Optional snapshot inputs also let the Android rendering check exercise real views without a truck. */
    fun show(t: Truck, currentWeather: Weather.Sample? = Weather.forecast?.let { Weather.current(it) }, equalizerOn: Boolean = Equalizer.music.enabled, history: List<EnergySession> = historySource()) {
        truck = t; b = BarText.of(t, Truck.localeMiles()); weather = currentWeather; eqOn = equalizerOn
        portOpenAt = if (!BarText.portAlert(t)) 0L else portOpenAt.takeIf { it != 0L } ?: SystemClock.uptimeMillis()
        reports = history
        meter.isClickable = meterTaps()
        gearTrip.isClickable = gearTrip.closes; gearTrip.isLongClickable = dogHold()
        val miles = t.miles ?: Truck.localeMiles()
        val trip = Trip.now; val meters = trip.meters(t.odometerKm)
        efficiency = Trip.perKwh(trip.usedWh, meters, miles)?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "—"
        distance = CardText.trip(meters, miles).removePrefix("Trip ")
        gearTrip.contentDescription = "${b.gearWord}, ${if (b.showSpeed) "${b.mid} ${b.midUnit}, " else ""}" +
            "trip $distance, $efficiency ${if (miles) "mi/kWh" else "km/kWh"}${if (b.brakeOn) ", parking brake on" else ""}. ${if (dogHold()) "Hold for dog mode" else "Display only"}"
        if (gearTrip.closes) gearTrip.contentDescription = "Close dog mode"
        range.contentDescription = "Range ${b.range} ${b.rangeUnit}, battery ${b.percent} percent. Shows the driver map"
        val c = temperature()
        outside.contentDescription = "${c?.let { "Outside ${Weather.temp(it, fahrenheit())} degrees ${if (fahrenheit()) "Fahrenheit" else "Celsius"}" } ?: "Outside temperature unavailable"}" +
            ". Opens Weather"
        eq.contentDescription = "Equalizer ${if (eqOn) "on" else "off"}. ${if (BridgeService.instance?.eqEditing == true) "Opens equalizer" else "Opens EQ presets"}"
        meter.contentDescription = when {
            t.charging -> "Charging, ${b.percent} percent, ${b.power} kilowatts, ${b.timeLeft} left, ${b.meterRight}, ${b.caption}"
            b.gear == "P" -> reports.lastOrNull()?.let { s ->
                if (s.kind == EnergyKind.CHARGE) "Last charge, ${energy(s.added)} kilowatt hours added. Tap for charging report."
                else "Last drive, ${if (s.hasEnergy) energy(s.used) else "unknown"} kilowatt hours used, ${if (s.hasEnergy) energy(s.recovered) else "unknown"} kilowatt hours regen. Tap for drive report."
            } ?: "No drive history yet. Tap to open reports."
            else -> "Power ${b.power} kilowatts, ${b.caption}. ${if (sierra) "Tap for live drive" else "Display only"}"
        }
        if (meter.closes) meter.contentDescription = "Close the energy report"
        if (portShown()) meter.contentDescription = "Charge port open. Please close the charge port. " + meter.contentDescription
        if (outside.closes) outside.contentDescription = "Close the weather"
        if (eq.home) eq.contentDescription = "Android Auto: closes this and goes back to Android Auto" + if (eqOpen) "" else ". Hold for the equalizer"
        // Called on every truck event and each second: redraw only when something shown changed (animations drive themselves).
        val shown = listOf(t, b, weather, eqOn, efficiency, distance, reports.lastOrNull(), gearTrip.closes, meter.closes, outside.closes, eq.home, eqOpen, portShown())
        if (shown != lastShown) { lastShown = shown; tiles.forEach { it.invalidate() } }
    }
    private var lastShown: List<Any?>? = null

    /** The tile that opened a card turns into that card's close button while it's up, and with any card up (settings and
     *  the EQ too) the EQ tile is the way back to Android Auto (owner, 12/8). */
    fun cardsOpen(report: Boolean, weather: Boolean, settings: Boolean, eqShown: Boolean = false, dog: Boolean = false, dogSign: Boolean = false) {
        val home = report || weather || settings || dog
        // The sign is up: a paw on the bar can't swap it for another card, so only Close works.
        tiles.forEach { if (it !== gearTrip && it.isEnabled == dogSign) { it.isEnabled = !dogSign; it.isPressed = false } }
        if (gearTrip.closes == dog && meter.closes == report && outside.closes == weather && eq.home == home && eqOpen == eqShown) return
        gearTrip.closes = dog; meter.closes = report; outside.closes = weather; eq.home = home; eqOpen = eqShown; eq.isLongClickable = home && !eqShown
        show(truck)
    }
    /** The EQ page is up: the Android Auto tile drops "Hold for EQ" and its long press. */
    private var eqOpen = false

    private fun temperature() = truck.outsideC?.toDouble()?.takeIf { it.isFinite() } ?: weather?.temp?.takeIf { it.isFinite() }
    private fun fahrenheit() = truck.fahrenheit ?: (java.util.Locale.getDefault().country == "US")
    private fun energy(n: Double) = String.format(java.util.Locale.US, "%.1f", n)

    private enum class Part { GEAR, RANGE, METER, WEATHER, EQ }
    private inner class Tile(val part: Part) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val box = RectF()
        private val glyphBounds = Rect()
        private var w = 0f
        private val red = LampDrawable.LAMP_ON
        private val gray = 0xFF34373A.toInt()
        private val border = 0xFF666B70.toInt()
        private val green = 0xFF72D65C.toInt()

        /** Shows a down arrow and Close instead of its readout: the card it opened is up. */
        var closes = false
        /** EQ tile only: a card is up, so it's the Android Auto button (tap) with the EQ on a long press. */
        var home = false
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }
        /** Dims under the finger, so a tap shows before the card does (no second tap that closes it again). */
        override fun setPressed(pressed: Boolean) { super.setPressed(pressed); alpha = if (pressed) 0.55f else if (isEnabled) 1f else 0.35f }
        private fun line(color: Int, stroke: Float = 2f) {
            p.color = color; p.style = Paint.Style.STROKE; p.strokeWidth = stroke; p.strokeCap = Paint.Cap.ROUND; p.shader = null
        }
        private fun fill(color: Int) { p.color = color; p.style = Paint.Style.FILL; p.shader = null }
        private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int = WHITE, align: Paint.Align = Paint.Align.CENTER, max: Float = w) {
            fill(color); p.typeface = Fonts.of(context); p.textAlign = align; p.textSize = size
            val measured = p.measureText(s)
            if (measured > max && measured > 0) p.textSize *= max / measured
            c.drawText(s, x, y, p)
        }
        private fun rect(c: Canvas, l: Float, t: Float, r: Float, bottom: Float, radius: Float = 2f) {
            box.set(l, t, r, bottom); c.drawRoundRect(box, radius, radius, p)
        }
        private fun frame(c: Canvas) {
            // The cut corner faces the middle of the bar: top right on the left half, top left on the right half.
            val mirror = part == Part.WEATHER || part == Part.RANGE
            if (mirror) { c.save(); c.scale(-1f, 1f, w / 2, 0f) }
            path.reset(); path.moveTo(2f, 2f); path.lineTo(w - 22, 2f); path.lineTo(w - 2, 22f)
            path.lineTo(w - 2, 151f); path.quadTo(w - 2, 158f, w - 9, 158f)
            path.lineTo(9f, 158f); path.quadTo(2f, 158f, 2f, 151f); path.close()
            line(border, 1.6f); c.drawPath(path, p)
            line(LIGHT, 4f); c.drawLine(w - 22, 3f, w - 3, 22f, p)
            if (mirror) c.restore()
        }

        override fun onDraw(c: Canvas) {
            val k = height / 160f
            if (k <= 0) return
            w = width / k
            c.save(); c.scale(k, k)
            if (part != Part.METER || closes) frame(c)
            if (part == Part.METER && portShown()) { if (!closes) frame(c); drawPort(c); c.restore(); return }
            if (closes) { drawClose(c); c.restore(); return }
            when (part) {
                Part.GEAR -> drawGear(c)
                Part.RANGE -> drawRange(c)
                Part.METER -> drawMeter(c)
                Part.WEATHER -> drawWeather(c)
                Part.EQ -> if (home) drawHome(c) else drawEq(c)
            }
            c.restore()
        }

        /** Fit the truck's real UI font into the same readout area as the surrounding instruments. */
        private fun digits(c: Canvas, s: String, cx: Float, top: Float, height: Float, maxWidth: Float, color: Int = WHITE) {
            fill(color); p.typeface = Fonts.of(context); p.textAlign = Paint.Align.CENTER; p.textSize = height
            p.getTextBounds("0", 0, 1, glyphBounds)
            if (glyphBounds.height() > 0) p.textSize *= height / glyphBounds.height()
            val measured = p.measureText(s)
            if (measured > maxWidth && measured > 0) p.textSize *= maxWidth / measured
            p.getTextBounds(s, 0, s.length, glyphBounds)
            c.drawText(s, cx, top + (height - glyphBounds.height()) / 2 - glyphBounds.top, p)
        }

        /** The open charge port takes over the middle tile: the port icon blinks, the words stay steady (owner, 12/8). */
        private fun drawPort(c: Canvas) {
            val lit = SystemClock.uptimeMillis() / 500 % 2 == 0L
            line(if (lit) red else border, 5f); p.strokeJoin = Paint.Join.ROUND
            // Open flap beside a socket with contact pins, distinct from a speaker.
            path.reset(); path.moveTo(34f, 44f); path.lineTo(22f, 54f); path.lineTo(22f, 116f); path.lineTo(34f, 126f)
            c.drawPath(path, p); rect(c, 44f, 56f, 96f, 114f, 12f)
            fill(if (lit) red else border); c.drawCircle(58f, 74f, 4f, p); c.drawCircle(82f, 74f, 4f, p); c.drawCircle(70f, 98f, 4f, p)
            // Over an open card's Close: a small Close at the right end, so the tile still says what a tap does.
            val room = if (closes) w - 260 else w - 140
            text(c, "Port open", 120f, 82f, 40f, align = Paint.Align.LEFT, max = room)
            text(c, "Please close the charge port", 120f, 122f, 22f, MUTED, Paint.Align.LEFT, room)
            if (closes) {
                val cx = w - 62
                line(WHITE, 6f); path.reset(); path.moveTo(cx - 18, 60f); path.lineTo(cx, 78f); path.lineTo(cx + 18, 60f); c.drawPath(path, p)
                text(c, "Close", cx, 116f, 24f, max = 100f)
            }
        }

        /** A down arrow (the card goes down) over "Close". */
        private fun drawClose(c: Canvas) {
            val cx = w / 2
            line(WHITE, 9f); p.strokeJoin = Paint.Join.ROUND
            path.reset(); path.moveTo(cx - 30, 44f); path.lineTo(cx, 72f); path.lineTo(cx + 30, 44f); c.drawPath(path, p)
            text(c, "Close", cx, 128f, 32f, max = w - 24)
        }

        private fun drawGear(c: Canvas) {
            val split = w * 0.48f; val mid = split / 2
            line(gray, 1.5f); c.drawLine(split, 16f, split, 144f, p)
            val speedShown = b.showSpeed && b.mid != "—"
            if (speedShown) {
                val h = if (b.mid.length > 2) 72f else 108f
                digits(c, b.mid, mid, 19f + (108f - h) / 2, h, split - 24)
                text(c, b.gear, 18f, 146f, 19f, max = split * 0.25f)
                text(c, b.midUnit, split - 14, 146f, 16f, MUTED, Paint.Align.RIGHT, split * 0.65f)
            } else {
                digits(c, b.gear, mid, 26f, 70f, split - 50)
                text(c, b.gearWord, mid, 118f, 16f, MUTED, max = split - 12)
                listOf("P", "R", "N", "D", "L").forEachIndexed { i, s -> text(c, s, 24 + i * (split - 48) / 4, 146f, 18f, if (s == b.gear) WHITE else gray) }
            }
            if (b.brakeOn) {
                line(red, if (speedShown) 2f else 4f)
                if (speedShown) box.set(7f, 127f, 29f, 149f)
                else box.set(mid - 42, 28f, mid + 42, 108f)
                c.drawArc(box, 140f, 80f, false, p); c.drawArc(box, -40f, 80f, false, p)
            }
            val right = split + (w - split) / 2
            text(c, "Trip", split + 14, 24f, 16f, MUTED, Paint.Align.LEFT)
            digits(c, efficiency, right, 40f, 48f, w - split - 28)
            text(c, if (truck.miles ?: Truck.localeMiles()) "mi/kWh" else "km/kWh", right, 111f, 17f, max = w - split - 24)
            text(c, distance, right, 144f, 22f, max = w - split - 24)
        }

        private fun drawRange(c: Canvas) {
            val split = w * 0.62f
            line(gray, 1.5f); c.drawLine(split, 32f, split, 128f, p)
            val dw = split - 52
            digits(c, b.range, 14 + dw / 2, 52f, 56f, dw)
            text(c, b.rangeUnit, split - 10, 108f, 18f, MUTED, Paint.Align.RIGHT, 34f)
            val pct = truck.batteryPercent
            val color = if (pct != null && pct <= 15) red else if (pct != null && pct <= 30) AMBER else WHITE
            text(c, if (pct == null) "—" else "$pct%", split + (w - split) / 2, 101f, 40f, color, max = w - split - 18)
            // A small folded map over the battery %: this tile opens the driver map (owner, 12/8).
            val mx = split + (w - split) / 2; val my = 44f
            line(MUTED, 2.5f); p.strokeJoin = Paint.Join.ROUND
            path.reset(); path.moveTo(mx - 18, my - 10); path.lineTo(mx - 6, my - 14); path.lineTo(mx + 6, my - 10); path.lineTo(mx + 18, my - 14)
            path.lineTo(mx + 18, my + 10); path.lineTo(mx + 6, my + 14); path.lineTo(mx - 6, my + 10); path.lineTo(mx - 18, my + 14); path.close()
            c.drawPath(path, p); c.drawLine(mx - 6, my - 14, mx - 6, my + 10, p); c.drawLine(mx + 6, my - 10, mx + 6, my + 14, p)
        }

        private fun drawMeter(c: Canvas) {
            if (truck.gear == 4 && !truck.charging) { drawLastSession(c); return }
            val left = 10f; val right = w - 10
            val top = if (b.drivingMeter || truck.charging) 50f else 64f
            val bottom = top + 35
            val n = if (b.drivingMeter) 140 else 20; val step = (right - left) / n; val gap = minOf(2f, step * 0.25f)  // driving: about 6 kW a bar
            line(border, 1.5f); rect(c, left - 3, top - 5, right + 3, bottom + 5, 5f)
            val from = if (b.drivingMeter) b.meterFrom else 0f
            val to = b.meterTo
            // Charging: a green glow runs along the filled bars every 1.6 s, so it's obvious it's charging (owner, 12/8).
            val sweep = if (truck.charging && !b.drivingMeter) SystemClock.uptimeMillis() % 1600L / 1600f * (to + 0.15f) else -1f
            for (i in 0 until n) {
                val l = left + i * step + gap; val r = left + (i + 1) * step - gap
                fill(gray); rect(c, l, top, r, bottom)
                val fl = maxOf(l, left + from * (right - left)); val fr = minOf(r, left + to * (right - left))
                val mid = ((l + r) / 2 - left) / (right - left)
                if (fr > fl) { fill(if (b.drivingMeter) if (b.regenNow) green else red else if (mid in sweep - 0.15f..sweep) green else WHITE); rect(c, fl, top, fr, bottom) }
            }
            if (b.drivingMeter) {
                val zero = left + (right - left) * BarText.METER_ZERO
                text(c, "−${BarText.REGEN_KW.roundToInt()} kW", left, 32f, 17f, MUTED, Paint.Align.LEFT, (w - 20) * (BarText.METER_ZERO - 0.05f))
                text(c, "0", zero, 32f, 17f)
                text(c, "+${BarText.POWER_KW.roundToInt()} kW", right, 32f, 17f, MUTED, Paint.Align.RIGHT, (w - 20) * 0.5f)
                line(if (b.meterTo > b.meterFrom) if (b.regenNow) green else red else WHITE, 3f)  // white only at 0 kW
                c.drawLine(zero, top - 10, zero, bottom + 10, p)
                text(c, "${b.power} kW", left, 135f, 28f, align = Paint.Align.LEFT, max = (w - 20) * 0.53f)
                text(c, b.caption, right, 135f, 18f, MUTED, Paint.Align.RIGHT, (w - 20) * 0.42f)
            } else if (truck.charging) {
                if (b.meterMark in 0f..1f) {
                    val at = left + (right - left) * b.meterMark
                    line(WHITE, 3f); c.drawLine(at, top - 10, at, bottom + 10, p)
                    text(c, b.meterRight, right, 30f, 18f, MUTED, Paint.Align.RIGHT)
                }
                text(c, "${b.power} kW", left, 135f, 23f, align = Paint.Align.LEFT, max = (w - 20) * 0.26f)
                text(c, if (b.timeLeft.isEmpty()) "—" else "${b.timeLeft} left", w / 2, 135f, 21f, max = (w - 20) * 0.36f)
                text(c, b.caption, right, 135f, 19f, MUTED, Paint.Align.RIGHT, (w - 20) * 0.26f)
            }
        }

        private fun drawLastSession(c: Canvas) {
            frame(c)
            val s = reports.lastOrNull()
            if (s?.kind == EnergyKind.CHARGE) {
                val pct = s.points.mapNotNull { it.percent }
                val split = w * 0.42f
                text(c, if (s.active) "Charging" else "Charge complete", 16f, 30f, 22f, align = Paint.Align.LEFT, max = split - 24)
                text(c, "${pct.firstOrNull()?.roundToInt() ?: "—"}% → ${pct.lastOrNull()?.roundToInt() ?: "—"}%", 16f, 77f, 40f, align = Paint.Align.LEFT, max = split - 24)
                val added = if (s.measuredAdded || s.hasEnergy) BarText.number(s.added.toFloat()) else "—"
                text(c, "$added kWh added  |  ${BarText.duration(((s.end - s.start) / 1000).toInt())}", 16f, 107f, 19f, align = Paint.Align.LEFT, max = split - 24)
                line(gray, 1.5f); c.drawLine(split, 24f, split, 112f, p)
                // Mini charging curve: filled, like the report's.
                val l = split + 22; val r = w - 22; val peak = (s.peakKw ?: 1f).coerceAtLeast(1f)
                fun x(pt: EnergyPoint) = l + (r - l) * pt.ms / (s.end - s.start).coerceAtLeast(1)
                fun y(kw: Float) = 112f - 84f * (-kw / peak).coerceIn(0f, 1f)
                val known = s.points.filter { it.kw != null && !it.gap }
                if (known.size > 1) {
                    path.reset(); path.moveTo(x(known[0]), 112f)
                    known.forEach { path.lineTo(x(it), y(it.kw!!)) }
                    path.lineTo(x(known.last()), 112f); path.close()
                    fill(0x40DADCE0); c.drawPath(path, p)
                    path.reset(); known.forEachIndexed { i, pt -> if (i == 0) path.moveTo(x(pt), y(pt.kw!!)) else path.lineTo(x(pt), y(pt.kw!!)) }
                    line(WHITE, 2.5f); c.drawPath(path, p)
                }
                text(c, "Tap for report", 16f, 141f, 16f, MUTED, Paint.Align.LEFT, w * 0.3f)
                return
            }
            val known = s?.takeIf { it.hasEnergy }
            text(c, "Last drive", 16f, 38f, 24f, align = Paint.Align.LEFT, max = w * 0.3f)
            val totals = known?.let { "${energy(it.used)} kWh used · ${energy(it.recovered)} kWh regen" } ?: "No drive yet"
            text(c, totals, w - 46, 38f, 21f, align = Paint.Align.RIGHT, max = w * 0.6f)
            val max = maxOf(known?.used ?: 0.0, known?.recovered ?: 0.0, 0.001)
            val bl = w * 0.26f; val br = w - 50
            for ((i, row) in listOf("Energy used" to known?.used, "Regen" to known?.recovered).withIndex()) {
                val y = 82f + i * 38
                text(c, row.first, 16f, y, 18f, align = Paint.Align.LEFT, max = bl - 26)
                fill(gray); rect(c, bl, y - 15, br, y + 1)
                row.second?.let { value -> fill(if (i == 0) red else green); rect(c, bl, y - 15, bl + (br - bl) * (value / max).toFloat(), y + 1) }
            }
            line(WHITE, 3f); path.reset(); path.moveTo(w - 30, 84f); path.lineTo(w - 20, 96f); path.lineTo(w - 30, 108f); c.drawPath(path, p)
        }

        private fun drawWeather(c: Canvas) {
            val celsius = temperature()
            val color = when (BarText.temperature(celsius, fahrenheit())) { BarText.Temperature.COLD -> BLUE; BarText.Temperature.HOT -> red; else -> WHITE }
            val now = SystemClock.uptimeMillis()
            val code = weather?.code ?: -1
            c.save(); c.clipRect(6f, 6f, w - 6, 150f)
            val kind = Weather.kind(code)
            if (kind == "rain" || kind == "snow") {
                for (i in 0 until 16) {
                    val x = (i * 37f + 11) % (w - 20) + 10
                    val y = ((i * 19 + now / if (kind == "snow") 60f else 12f) % 140)
                    line(0x668AB4F8, if (kind == "snow") 1.6f else 1f)
                    if (kind == "rain") c.drawLine(x, y, x - 5, y + 13, p)
                    else { c.drawLine(x - 3, y, x + 3, y, p); c.drawLine(x, y - 3, x, y + 3, p) }
                }
            }
            if (code in 95..99 && now % 6000 < 180) {
                line(WHITE, 1.5f); path.reset(); path.moveTo(w * 0.6f, 8f); path.lineTo(w * 0.47f, 28f)
                path.lineTo(w * 0.58f, 26f); path.lineTo(w * 0.46f, 46f); c.drawPath(path, p)
            }
            c.restore()
            val start = 12f
            val value = celsius?.let { Weather.temp(it, fahrenheit()).toString() } ?: "—"
            digits(c, value, start + (w - start - 36) / 2, 42f, 53f, w - start - 42, color)
            text(c, if (fahrenheit()) "°F" else "°C", w - 10, 62f, 26f, color, Paint.Align.RIGHT, 40f)  // top lined up with the digits' top
            text(c, when { code in 95..99 -> "Storm"; kind == "rain" -> "Rain"; kind == "snow" -> "Snow"; else -> "Outside" }, w / 2, 134f, 19f, max = w - 18)
        }

        /** The same Android Auto button as Settings (blue while it runs, grey when not), with "Hold for EQ" unless the EQ is
         *  already open; no lamp, it means "EQ on" on this tile (owner, 12/8). */
        private fun drawHome(c: Canvas) {
            val running = BridgeService.instance?.video != null
            if (eqOpen) { SettingsPanel.GlyphView.drawAa(c, p, w / 2, 80f, 44f, running); return }
            SettingsPanel.GlyphView.drawAa(c, p, w / 2, 62f, 36f, running)
            text(c, "Hold for EQ", w / 2, 126f, 17f, MUTED, max = w - 18)
        }

        private fun drawEq(c: Canvas) {
            val xs = floatArrayOf(w * 0.28f, w * 0.5f, w * 0.72f)
            val ys = floatArrayOf(77f, 44f, 61f)
            for (i in xs.indices) {
                line(WHITE, 2f); c.drawLine(xs[i], 27f, xs[i], 99f, p)
                fill(BLACK); rect(c, xs[i] - 8, ys[i] - 5, xs[i] + 8, ys[i] + 5)
                line(WHITE, 2f); rect(c, xs[i] - 8, ys[i] - 5, xs[i] + 8, ys[i] + 5)
            }
            text(c, "EQ", w / 2, 130f, 21f, max = w - 18)
            line(if (eqOn) red else gray, 4f); c.drawLine(w * 0.31f, 146f, w * 0.69f, 146f, p)
        }
    }

    companion object {
        /** The bar's height on this screen; cards that sit above it use it to fit. */
        fun height(c: Context) = (minOf(c.resources.displayMetrics.heightPixels, c.resources.displayMetrics.widthPixels) * 0.14f).roundToInt() - 15

        /** Existing Settings pages use the same chamfer shape. */
        fun chamfer(fill: Int, stroke: Int, cut: Float): android.graphics.drawable.Drawable = Chamfer(fill, stroke, cut)
    }
}
