package dev.autobridge

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

/**
 * This trip, for the driver display's card: its distance and the energy it used. A new trip starts when the truck
 * leaves Park after more than 10 minutes in it; a short stop, a phone reconnecting or AutoBridge restarting mid-drive
 * keeps the same trip (it's saved).
 */
object Trip {
    const val NEW_TRIP_MS = 10 * 60_000L

    /** [startKm]: the odometer when the trip began; [speedM]: metres added up from the speed (trucks that don't share the
     *  odometer); [wh]: energy out of the battery, regen taken back off; [parkedAt]: when it went into Park, 0 while not in Park;
     *  [pendingWh]: power x time since the last battery reading (not saved). */
    data class State(val startKm: Float? = null, val speedM: Float = 0f, val wh: Float = 0f, val parkedAt: Long = 0L, val pendingWh: Float = 0f) {
        fun meters(odoKm: Float?): Float = if (startKm != null && odoKm != null) (odoKm - startKm) * 1000 else speedM
        /** What the display shows: the battery's own count plus the estimate since its last reading. */
        val usedWh get() = wh + pendingWh
    }

    /** The gear at [now]: Park starts the clock; leaving Park after more than 10 minutes in it starts a new trip at [odoKm]. */
    fun gear(s: State, park: Boolean, now: Long, odoKm: Float?): State = when {
        park -> if (s.parkedAt == 0L) s.copy(parkedAt = now) else s
        s.parkedAt != 0L && now - s.parkedAt > NEW_TRIP_MS -> State(startKm = odoKm)
        else -> s.copy(parkedAt = 0L)
    }

    /** The battery went from [before] to [after] Wh: a drop is energy used, a rise (regen) gives some back; nothing while
     *  charging. Power x time missed about 30% on the Sierra: it only sends whole kW, and only when the number changes.
     *  A reading replaces the [State.pendingWh] estimate. */
    fun battery(s: State, before: Float?, after: Float?, charging: Boolean): State = when {
        after == null -> s
        before == null || charging -> s.copy(pendingWh = 0f)
        // Regen needs motion: a rise in Park is the charger's late last reading (12/4 log: +150 Wh read 30 s after it stopped).
        after > before && s.parkedAt != 0L -> s.copy(pendingWh = 0f)
        else -> s.copy(wh = s.wh + before - after, pendingWh = 0f)
    }

    /** [mw] (the truck's power, regen negative) held for [sec]. The Sierra reads the battery only every ~100 s, in 10 Wh
     *  steps, so without this the trip misses up to 100 s of driving: 22.9 mi/kWh at 1.4 mi against GM's 2.1 (2026-12-03). */
    fun power(s: State, mw: Float?, sec: Float, charging: Boolean): State =
        if (mw == null || charging || sec !in 0f..120f) s else s.copy(pendingWh = s.pendingWh + mw * sec / 3_600_000f)

    /** Miles (or km) per kWh; null for the first half mile, while the number still jumps around. */
    fun perKwh(wh: Float, meters: Float, miles: Boolean): Float? =
        if (meters < 800f || wh <= 0f) null else meters / (if (miles) 1609.344f else 1000f) / (wh / 1000f)

    /** "2.0 mi/kWh" like GM's Current Trip (or "3.2 km/kWh"). */
    fun efficiency(wh: Float, meters: Float, miles: Boolean): String? =
        perKwh(wh, meters, miles)?.let { String.format(Locale.US, "%.1f %s/kWh", it, if (miles) "mi" else "km") }

    @Volatile var now = State()
        private set
    private var prefs: SharedPreferences? = null
    private var savedAt = 0L

    fun load(c: Context) {
        val p = c.getSharedPreferences("trip", Context.MODE_PRIVATE).also { prefs = it }
        now = State(if (p.contains("startKm")) p.getFloat("startKm", 0f) else null, p.getFloat("speedM", 0f), p.getFloat("wh", 0f), p.getLong("parkedAt", 0L))
    }

    /** Changes the trip; saved at most every 10 s while driving, at once when [now] matters (gear changes). */
    fun update(save: Boolean = false, f: (State) -> State) {
        val s = f(now).also { now = it }
        val t = System.currentTimeMillis()
        if (!save && t - savedAt < 10_000) return
        savedAt = t
        prefs?.edit()?.apply {
            if (s.startKm != null) putFloat("startKm", s.startKm) else remove("startKm")
            putFloat("speedM", s.speedM); putFloat("wh", s.wh); putLong("parkedAt", s.parkedAt)
        }?.apply()
    }
}
