package dev.autobridge

import android.app.Dialog
import android.content.Context
import android.graphics.drawable.LayerDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Dog mode (Sierra): a sign in the window while a dog waits in the parked truck. Press and hold the Park tile: first the
 * setup page, then the sign. It is only a sign: the truck doesn't let AutoBridge run the climate or read the cabin
 * temperature, so nothing here may claim the cabin is cool. Late, or the truck switched off: red, "Please check on me".
 */
class DogMode(c: Context) : FrameLayout(c) {
    private val settings = Settings(c)
    private val s = resources.displayMetrics.let { minOf((it.heightPixels - TruckBar.height(c)) / 760f, it.widthPixels / 1006f) }
    private fun px(v: Number) = (v.toFloat() * s).roundToInt()
    /** The sign is up (not the setup page). */
    val on get() = visibility == VISIBLE && settings.dogBack != 0L
    private var minutes = 30
    private var number: Dialog? = null

    private fun text(size: Number, weight: Int = Fonts.REGULAR, color: Int = WHITE, t: String = "") = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size).toFloat()); setTextColor(color); typeface = Fonts.of(context, weight); text = t
    }
    private fun column(vararg v: View) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; v.forEach { addView(it) } }
    private fun gap() = View(context).apply { layoutParams = LinearLayout.LayoutParams(1, 0, 1f) }
    private fun top(v: View, margin: Int, h: Int = -2) = v.apply { layoutParams = LinearLayout.LayoutParams(-1, h).apply { topMargin = px(margin) } }
    private fun dog(size: Int) = ImageView(context).apply { layoutParams = LinearLayout.LayoutParams(px(size), px(size)); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private fun face(worried: Boolean) = LayerDrawable(arrayOf(context.getDrawable(R.drawable.dog_face), context.getDrawable(if (worried) R.drawable.dog_worried else R.drawable.dog_happy)))
    private val happy = face(false)
    private val worried = face(true)

    // ---- setup page ----

    private val temp = text(32, Fonts.MEDIUM).apply { gravity = Gravity.CENTER }
    private val back = text(32, Fonts.MEDIUM).apply { gravity = Gravity.CENTER }
    private val phone = button("", 22, "") { editNumber() }

    private fun button(t: String, size: Int, say: String, tap: () -> Unit) = text(size, Fonts.MEDIUM, t = t).apply {
        gravity = Gravity.CENTER; background = TruckBar.chamfer(0xFF17191C.toInt(), OUTLINE, px(10).toFloat())
        if (say.isNotEmpty()) contentDescription = say
        setOnClickListener { tap() }
    }
    private fun stepper(value: TextView, what: String, step: (Int) -> Unit) = LinearLayout(context).apply {
        fun side(t: String, say: String, d: Int) = addView(button(t, 30, "$say $what") { step(d); show() }, LinearLayout.LayoutParams(px(72), px(60)))
        side("−", "Lower", -1); addView(value, LinearLayout.LayoutParams(px(140), px(60))); side("+", "Raise", 1)
    }
    private fun row(name: String, note: String, control: View) = column(
        View(context).apply { setBackgroundColor(OUTLINE_DULL); layoutParams = LinearLayout.LayoutParams(-1, px(1).coerceAtLeast(1)) },
        LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(88)
            addView(column(text(26, Fonts.MEDIUM, t = name), text(18, color = MUTED, t = note)), LinearLayout.LayoutParams(0, -2, 1f))
            addView(control)
        })
    private val setup = column(
        LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(dog(112).apply { setImageDrawable(face(false)) })
            addView(column(text(46, Fonts.MEDIUM, t = "Dog mode"), text(22, color = MUTED, t = "Shows a message for people walking by.")).apply { setPadding(px(24), 0, 0, 0) })
        },
        gap(),
        column(text(25, Fonts.MEDIUM, AMBER, "AutoBridge can’t turn on or check the climate"),
            top(text(20, t = "Set it in the truck’s own climate controls first. The truck may shut itself off after about an hour, and the air stops with it."), 6)).apply {
            setPadding(px(22), px(18), px(22), px(18)); background = TruckBar.chamfer(0xFF33230C.toInt(), AMBER, px(12).toFloat())
        },
        gap(),
        row("Temperature you set", "Shown on the message. It doesn’t change the truck.", stepper(temp, "the temperature shown") { settings.setDogTemp(fahrenheit(), settings.dogTemp(fahrenheit()) + it) }),
        row("I’ll be back in", "60 minutes at most", stepper(back, "the time away") { minutes = (minutes + 5 * it).coerceIn(5, 60) }),
        row("Phone number on the screen", "So someone can reach you", phone.apply { minWidth = px(240); minHeight = px(60); setPadding(px(20), 0, px(20), 0) }),
        gap(),
        top(button("The climate is on. Start dog mode", 28, "") { start() }.apply { background = TruckBar.chamfer(RED, RED, px(16).toFloat()) }, 0, px(80)),
    ).apply { setPadding(px(44), px(28), px(44), px(26)) }

    // ---- the sign ----

    private val picture = dog(320)
    private val title = text(80, Fonts.MEDIUM)
    private val line = text(38, Fonts.MEDIUM)
    private val ask = text(30, t = "Worried about me?")
    private val call = text(52, Fonts.MEDIUM)
    private val help = text(30, Fonts.MEDIUM, t = "If I look too hot or sick, call 911.")
    private val facts = List(5) { text(20, color = LIGHT) to text(34, Fonts.MEDIUM) }
    private val sign = column(
        gap(),
        LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; addView(picture)
            addView(column(title, top(line, 14)), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(36) })
        },
        gap(), ask, call, help, gap(),
        View(context).apply { setBackgroundColor(OUTLINE); layoutParams = LinearLayout.LayoutParams(-1, px(1).coerceAtLeast(1)) },
        top(LinearLayout(context).apply { facts.forEach { (name, value) -> addView(column(name, value), LinearLayout.LayoutParams(0, -2, 1f)) } }, 20),
    ).apply { setPadding(px(48), px(20), px(48), px(26)) }

    init {
        visibility = GONE; isClickable = true  // nothing reaches Android Auto underneath
        addView(setup, LayoutParams(-1, -1)); addView(sign, LayoutParams(-1, -1))
        // The screen was rebuilt or the app restarted with a dog waiting: the sign comes back. Not one forgotten half a day ago.
        if (settings.dogBack != 0L) { if (System.currentTimeMillis() - settings.dogBack < 12 * 3_600_000L) { visibility = VISIBLE; show() } else settings.setDog(0, 0) }
    }

    /** The Park tile held: the setup page. Park only. */
    fun open() {
        if (BridgeService.latestTruck.gear != 4) return
        minutes = 30; visibility = VISIBLE; bringToFront(); show()
    }

    internal fun start(now: Long = System.currentTimeMillis()) { settings.setDog(now, now + minutes * 60_000L); show(now) }

    /** True if it was open. */
    fun close(): Boolean = (visibility == VISIBLE).also { if (it) { visibility = GONE; settings.setDog(0, 0); number?.dismiss(); number = null } }

    /** Every second and on every reading. Out of Park closes it; a gear not known (the truck asleep) doesn't. */
    fun truck(t: Truck) { if (visibility != VISIBLE) return; if (t.gear != null && t.gear != 4) close() else show() }

    private fun fahrenheit() = BridgeService.latestTruck.fahrenheit ?: (Locale.getDefault().country == "US")
    private fun put(v: TextView, t: String) { if (v.text.toString() != t) v.text = t }  // no new layout every second

    internal fun show(now: Long = System.currentTimeMillis()) {
        val f = fahrenheit(); val on = settings.dogBack != 0L; val degrees = "${settings.dogTemp(f)}°"; val num = settings.dogPhone
        setup.visibility = if (on) GONE else VISIBLE; sign.visibility = if (on) VISIBLE else GONE
        if (!on) {
            setBackgroundColor(0xFF0E1012.toInt())
            put(temp, degrees); put(back, "$minutes min"); put(phone, num.ifEmpty { "Add number" })
            return
        }
        val t = BridgeService.latestTruck
        val off = Trip.isOff(t.ignition); val alarm = off || now >= settings.dogBack
        setBackgroundColor(if (alarm) 0xFF7A1515.toInt() else 0xFF10211F.toInt())
        (if (alarm) worried else happy).let { if (picture.drawable !== it) picture.setImageDrawable(it) }
        put(title, if (alarm) "Please check on me" else "My owner will be back soon")
        put(line, if (off) "The truck turned off. My climate may have stopped." else if (alarm) "My owner should be back by now." else "They left the climate on at $degrees for me.")
        line.setTextColor(if (alarm) WHITE else AMBER)
        put(call, "Call $num")
        call.visibility = if (num.isEmpty()) GONE else VISIBLE
        ask.visibility = if (num.isEmpty() || alarm) GONE else VISIBLE
        help.visibility = if (alarm) VISIBLE else GONE
        val time = android.text.format.DateFormat.getTimeFormat(context)
        val outside = (t.outsideC?.toDouble() ?: Weather.forecast?.let { Weather.current(it) }?.temp)?.takeIf { it.isFinite() }  // as on the bar's tile
        listOf("Owner left" to time.format(Date(settings.dogLeft)), (if (alarm) "Due back" else "Back by") to time.format(Date(settings.dogBack)),
            "Truck" to if (off) "Off" else if (t.ignition == null) "—" else "On",
            "Battery" to (t.batteryPercent?.let { "$it%" } ?: "—"), "Outside" to (outside?.let { "${Weather.temp(it, f)}°" } ?: "—"))
            .forEachIndexed { i, (name, value) -> put(facts[i].first, name); put(facts[i].second, value) }
    }

    private fun editNumber() {
        val k = TruckDialog.scale(context)
        val field = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_PHONE; filters = arrayOf(android.text.InputFilter.LengthFilter(20)); setSingleLine()
            setText(settings.dogPhone); setTextSize(TypedValue.COMPLEX_UNIT_PX, 58 * k); setTextColor(WHITE); typeface = Fonts.of(context)
            backgroundTintList = android.content.res.ColorStateList.valueOf(OUTLINE); contentDescription = "Phone number"
        }
        number = TruckDialog.show(context, "Your phone number", "Anyone walking by can read it while dog mode is on. Leave it empty to show no number.", field, ok = "Save") {
            settings.dogPhone = field.text.toString().trim(); show(); true
        }
    }

    private companion object { const val RED = 0xFFC62828.toInt() }  // GM's red, as on the weather card
}
