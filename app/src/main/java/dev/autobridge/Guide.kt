package dev.autobridge

import android.app.Dialog
import android.content.Context
import android.widget.LinearLayout
import kotlin.math.roundToInt

/**
 * The read-me: how to set up and what each feature does, with the driver's agreement. On first launch (in Park) it
 * stays until I agree; Settings' Read me opens it again with Close.
 */
object Guide {
    private const val SETUP = "1. Install AutoBridge Phone on your Android phone (from the AutoBridge GitHub page) and open it.\n" +
        "2. Pair the phone with the truck over Bluetooth, turn on the truck's Wi-Fi hotspot and connect the phone to it.\n" +
        "   IMPORTANT: in the truck's Bluetooth settings for your phone, turn Media audio OFF (keep Calls on). With it on, music keeps pausing or goes silent.\n" +
        "3. In AutoBridge Phone, save the hotspot password and type the pairing code from the truck's AutoBridge Settings.\n" +
        "4. From then on Android Auto starts by itself when you get in. If it doesn't, the start screen says why and offers Retry."
    private const val FEATURES = "Android Auto: full screen, wireless, through your phone's hotspot.\n" +
        "Truck bar: large speed, trip, range, battery and charging readings. Tap range for the driver map, temperature for Weather or EQ for the equalizer.\n" +
        "Energy reports: while parked, tap the center bar. Drives shows your last 3 drives (tap one to see its power, regen and speed in one graph); Charging shows the latest charge against the one before. Drag along the graph for the numbers; pinch to zoom in, and drag the strip below to move along. Keeps 30 drives and 3 charges. Recording may pause when the truck sleeps; gaps stay visible.\n" +
        "Equalizer: stop at 0 mph to unlock full controls; they stay unlocked through 35 mph, then lock until the next stop. Presets stay available. Other Settings require Park.\n" +
        "Settings: screen size, status bar, truck bar, Driver map, voice assistant, hotspot, and Send log to the phone.\n" +
        "Pairing code: tap it in Park to show it for 3 minutes. New code asks before replacing this truck's code and ending its connection. Every phone for this truck then needs the new code. Cancel keeps the old code. Hotspot details and other trucks stay saved.\n" +
        "What's new: after each update, once, while parked."
    private const val AGREEMENT = "You use AutoBridge at your own risk. Keep your eyes on the road, obey the law, and change settings only " +
        "while parked. You alone are responsible for how you drive and for any accident, injury or damage while using it; " +
        "the developer is not. AutoBridge is a test app, not made or approved by GM or Google."

    private var shown: Dialog? = null

    fun agreed(c: Context) = prefs(c).getBoolean("agreed", false)

    /** First launch, parked: the guide with I agree, which also counts as this version's What's new (it's all new to them). */
    fun welcome(c: Context) {
        if (shown != null) return
        shown = show(c, "Welcome to AutoBridge", "I agree") {
            prefs(c).edit().putBoolean("agreed", true).apply()
            WhatsNew.markSeen(c)
        }.apply { setCancelable(false) }  // only I agree closes it
    }

    /** Settings' Read me: the same guide, closed with Close. */
    fun readMe(c: Context) { hide(); shown = show(c, "Read me", "Close") {} }  // kept, so driving off puts it away too

    /** Driving: put the guide away; the welcome comes back at the next stop until I agree, Read me doesn't. */
    fun hide() { shown?.dismiss(); shown = null }

    private fun show(c: Context, title: String, ok: String, onOk: () -> Unit): Dialog {
        val k = TruckDialog.scale(c)
        fun px(v: Int) = (v * k).roundToInt()
        val body = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            for ((head, text) in listOf("SET UP" to SETUP, "WHAT IT DOES" to FEATURES, "YOUR AGREEMENT" to AGREEMENT)) {
                addView(TruckDialog.text(c, k, 28f, MUTED).apply { this.text = head; letterSpacing = 0.15f },
                    LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(44) })
                addView(TruckDialog.text(c, k, 34f).apply { this.text = text; setLineSpacing(0f, 1.25f) },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
            }
        }
        return TruckDialog.show(c, title, "Wireless Android Auto for your truck's screen.", body, ok, width = 1800, cancel = null) {
            onOk(); shown = null; true
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("guide", Context.MODE_PRIVATE)
}
