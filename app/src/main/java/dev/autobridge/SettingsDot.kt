package dev.autobridge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A see-through gear over Android Auto, for reaching AutoBridge's settings without restarting it.
 * Tap opens settings; hold for 0.8 s while parked to unlock dragging. A white progress ring turns red with
 * move handles when ready. It stays where it was left (kept as a fraction of the screen, so it also
 * stays put when the bars change Android Auto's size). Its touches never reach Android Auto.
 */
@SuppressLint("ViewConstructor")
class SettingsDot(c: Context, k: Float, private val onOpen: () -> Unit) : FrameLayout(c) {
    private val prefs = c.getSharedPreferences("autobridge", Context.MODE_PRIVATE)
    private val size = (112 * k).roundToInt()
    private val slop = ViewConfiguration.get(c).scaledTouchSlop

    private val gear = Gear(c)
    private val eq = SettingsPanel.GlyphView(c, SettingsPanel.Glyph.EQ)
    private val drag = SettingsDrag(slop.toFloat())
    private var downX = 0f; private var downY = 0f
    private var lastX = 0f; private var lastY = 0f
    private var startX = 0f; private var startY = 0f
    private var originalX = 0f; private var originalY = 0f
    private var displaced = false
    private val ring = RectF()
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 3 * k; strokeCap = Paint.Cap.ROUND }
    private val handleSize = 3 * k

    private fun parked() = BridgeService.instance?.moving == false

    private val progress = object : Runnable {
        override fun run() {
            if (drag.phase != SettingsDrag.Phase.HOLDING) return
            if (!parked()) { finishGesture(cancelled = true); return }
            invalidate()
            postOnAnimation(this)
        }
    }
    private val hold = Runnable {
        if (drag.arm(SystemClock.uptimeMillis(), parked())) {
            // Start the drag at the finger's current position: a little hold jitter must not make the icon jump.
            downX = lastX; downY = lastY; startX = x; startY = y
            parent?.requestDisallowInterceptTouchEvent(true)
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            contentDescription = "Ready to move. Drag, then lift to lock the button."
            announceForAccessibility(contentDescription)
        }
        removeCallbacks(progress)
        invalidate()
    }

    init {
        // No disc behind it: just the gear, with a soft shadow so it still reads over a light map.
        addView(gear, LayoutParams(-1, -1))
        val m = (size * 0.2f).roundToInt()
        addView(eq, LayoutParams(-1, -1).apply { setMargins(m, m, m, m) })
        layoutParams = LayoutParams(size, size)
        moving()
    }

    /** Every car: while driving it's the EQ icon; a tap opens EQ with its current speed-based access. */
    fun moving() {
        val driving = BridgeService.instance?.moving != false  // unknown counts as driving
        if (driving && drag.phase != SettingsDrag.Phase.IDLE) finishGesture(cancelled = true)
        gear.visibility = if (driving) GONE else VISIBLE
        eq.visibility = if (driving) VISIBLE else GONE
        describe()
    }

    private fun describe() {
        contentDescription = if (parked()) "AutoBridge settings. Hold for 0.8 seconds to move. Then drag and lift to lock."
            else "Equalizer"
    }

    /** Puts the gear where it was left, once the screen has a size. */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // Starts in the empty stretch of Android Auto's bottom bar, between the mic and the app icons (its top-right
        // corner held Android Auto's own buttons). New keys, so a gear left in the old corner moves too.
        if (changed) reposition()
    }

    /** Back to its saved spot in the current screen area: also when that area changes size (truck bar on or off). */
    fun reposition() = place(prefs.getFloat("gearX", 0.22f), prefs.getFloat("gearY", 0.97f))

    private fun place(fx: Float, fy: Float) {
        val p = parent as? android.view.View ?: return
        x = (fx * (p.width - size)).coerceIn(0f, (p.width - size).toFloat().coerceAtLeast(0f))
        y = (fy * (p.height - size)).coerceIn(0f, (p.height - size).toFloat().coerceAtLeast(0f))
    }

    @SuppressLint("ClickableViewAccessibility")  // a tap calls performClick below
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val p = parent as? android.view.View ?: return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finishGesture(cancelled = true)
                downX = e.rawX; downY = e.rawY; lastX = downX; lastY = downY
                originalX = x; originalY = y; startX = x; startY = y
                drag.down(SystemClock.uptimeMillis(), parked())
                if (drag.phase == SettingsDrag.Phase.HOLDING) {
                    postDelayed(hold, SettingsDrag.HOLD_MS)
                    postOnAnimation(progress)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                lastX = e.rawX; lastY = e.rawY
                drag.move(lastX - downX, lastY - downY, parked())
                if (drag.phase == SettingsDrag.Phase.CANCELLED) finishGesture(cancelled = true)
                if (drag.phase == SettingsDrag.Phase.DRAGGING) {
                    x = (startX + lastX - downX).coerceIn(0f, (p.width - size).toFloat().coerceAtLeast(0f))
                    y = (startY + lastY - downY).coerceIn(0f, (p.height - size).toFloat().coerceAtLeast(0f))
                    displaced = true
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> finishGesture(cancelled = !parked() && drag.phase != SettingsDrag.Phase.TAP)
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> finishGesture(cancelled = true)
        }
        return true
    }

    private fun finishGesture(cancelled: Boolean) {
        removeCallbacks(hold); removeCallbacks(progress)
        val end = drag.finish(cancelled)
        if (end == SettingsDrag.End.DROP) {
            (parent as? android.view.View)?.let { p ->
                prefs.edit().putFloat("gearX", x / (p.width - size).coerceAtLeast(1))
                    .putFloat("gearY", y / (p.height - size).coerceAtLeast(1)).apply()
            }
        } else if (displaced) { x = originalX; y = originalY }  // cancelled moves never change the saved or shown position
        displaced = false
        parent?.requestDisallowInterceptTouchEvent(false)
        describe(); invalidate()
        if (end == SettingsDrag.End.TAP) performClick()
    }

    override fun onDetachedFromWindow() {
        finishGesture(cancelled = true)
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        val phase = drag.phase
        if (phase != SettingsDrag.Phase.HOLDING && phase != SettingsDrag.Phase.READY && phase != SettingsDrag.Phase.DRAGGING) return
        val inset = ringPaint.strokeWidth * 2
        ring.set(inset, inset, width - inset, height - inset)
        ringPaint.style = Paint.Style.STROKE; ringPaint.color = 0xFF3C4043.toInt()
        c.drawOval(ring, ringPaint)
        if (phase == SettingsDrag.Phase.HOLDING) {
            ringPaint.color = 0xFFDADCE0.toInt()
            c.drawArc(ring, -90f, 360f * drag.progress(SystemClock.uptimeMillis()), false, ringPaint)
        } else {
            ringPaint.color = LampDrawable.LAMP_ON
            c.drawOval(ring, ringPaint)
            ringPaint.style = Paint.Style.FILL
            for (i in 0..3) {
                val a = i * Math.PI / 2
                val cx = ring.centerX() + ring.width() / 2 * kotlin.math.cos(a).toFloat()
                val cy = ring.centerY() + ring.height() / 2 * kotlin.math.sin(a).toFloat()
                c.drawRect(cx - handleSize, cy - handleSize, cx + handleSize, cy + handleSize, ringPaint)
            }
        }
    }

    override fun performClick(): Boolean { super.performClick(); onOpen(); return true }

    /** The owner's gear: a thin outline with eight tapered teeth and a large round hub, light grey like the truck's icons. */
    private class Gear(c: Context) : android.view.View(c) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE; color = 0xFFDADCE0.toInt(); strokeJoin = android.graphics.Paint.Join.ROUND
        }
        private val path = android.graphics.Path()

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            val r = minOf(w, h) / 2f * 0.66f; val cx = w / 2f; val cy = h / 2f
            val step = (2 * Math.PI / 8).toFloat()
            path.reset()
            for (i in 0 until 8) for ((j, pt) in listOf(-0.39f to 0.76f, -0.21f to 1f, 0.21f to 1f, 0.39f to 0.76f).withIndex()) {
                val a = i * step + pt.first * step
                val x = cx + pt.second * r * kotlin.math.cos(a); val y = cy + pt.second * r * kotlin.math.sin(a)
                if (i == 0 && j == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            path.addCircle(cx, cy, r * 0.50f, android.graphics.Path.Direction.CW)
            p.strokeWidth = r * 0.10f
            p.pathEffect = android.graphics.CornerPathEffect(r * 0.07f)
            p.setShadowLayer(r * 0.25f, 0f, 0f, 0xD0000000.toInt())
        }

        override fun onDraw(c: android.graphics.Canvas) = c.drawPath(path, p)
    }
}

/** Timing and cancellation rules for the floating button, independent of Android's event loop. */
internal class SettingsDrag(private val slop: Float) {
    enum class Phase { IDLE, TAP, HOLDING, READY, DRAGGING, CANCELLED }
    enum class End { TAP, DROP, NONE }
    var phase = Phase.IDLE
        private set
    private var pressedAt = 0L

    fun down(now: Long, parked: Boolean) {
        pressedAt = now
        phase = if (parked) Phase.HOLDING else Phase.TAP
    }

    fun arm(now: Long, parked: Boolean): Boolean {
        if (phase != Phase.HOLDING) return false
        if (!parked) { phase = Phase.CANCELLED; return false }
        if (now - pressedAt < HOLD_MS) return false
        phase = Phase.READY
        return true
    }

    fun move(dx: Float, dy: Float, parked: Boolean) {
        // A hurried tap that slides while driving still opens the presets, but never moves the button.
        if (phase == Phase.IDLE || phase == Phase.TAP || phase == Phase.CANCELLED) return
        if (!parked) { phase = Phase.CANCELLED; return }
        if (abs(dx) <= slop && abs(dy) <= slop) return
        phase = when (phase) {
            Phase.HOLDING -> Phase.CANCELLED  // an early swipe is not a stationary hold or a tap
            Phase.READY -> Phase.DRAGGING
            else -> phase
        }
    }

    fun progress(now: Long) = ((now - pressedAt).toFloat() / HOLD_MS).coerceIn(0f, 1f)

    fun finish(cancelled: Boolean): End {
        val end = if (cancelled) End.NONE else when (phase) {
            Phase.TAP, Phase.HOLDING -> End.TAP
            Phase.DRAGGING -> End.DROP
            else -> End.NONE
        }
        phase = Phase.IDLE
        return end
    }

    companion object { const val HOLD_MS = 800L }
}
