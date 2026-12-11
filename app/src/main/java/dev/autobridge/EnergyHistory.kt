package dev.autobridge

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class EnergyKind { DRIVE, CHARGE }

data class EnergyPoint(val ms: Long, val kw: Float?, val speed: Float?, val percent: Float?, val gap: Boolean = false)

data class EnergySession(
    val id: Long, val kind: EnergyKind, val start: Long, val end: Long, val active: Boolean = true,
    val points: List<EnergyPoint> = emptyList(), val used: Double = 0.0, val recovered: Double = 0.0,
    val meters: Double = 0.0, val speedMeters: Double = 0.0, val speedMs: Long = 0,
    val powerMs: Long = 0, val peakKw: Float? = null, val peakSpeed: Float? = null,
    val firstWh: Float? = null, val lastWh: Float? = null, val startOdo: Float? = null,
    val incomplete: Boolean = false, val step: Long = 1000,
    /** Outside temperature (°C) at the start, for the Efficiency tab; null for drives saved before it was kept. */
    val outsideC: Float? = null,
    /** A drive's most regen (negative kW) from every reading, since the plot points keep only some; null before 0.8.77. */
    val peakRegenKw: Float? = null,
) {
    val net get() = used - recovered
    val hasEnergy get() = powerMs > 0
    val added get() = if (firstWh != null && lastWh != null && lastWh >= firstWh) (lastWh - firstWh) / 1000.0 else recovered
    val measuredAdded get() = firstWh != null && lastWh != null && lastWh >= firstWh
    val avgSpeed get() = if (speedMs > 0) (speedMeters / (speedMs / 1000.0)).toFloat() else null
    val avgKw get() = if (powerMs > 0) (recovered * 3_600_000 / powerMs).toFloat() else null
}

/** Bounded recording from actual telemetry. No interpolation across a sleep/restart or a >120 s gap. */
class EnergyHistory(initial: List<EnergySession> = emptyList()) {
    var sessions: List<EnergySession> = trim(initial)
        private set
    private var previous: Truck? = null
    private var previousAt = 0L
    private var clockShift = 0L
    private var pinnedAt = 0L
    private var flowAt = 0L

    fun record(t: Truck, wallTime: Long) {
        if (wallTime <= 0) return
        val earliest = if (previousAt != 0L) previousAt else sessions.maxOfOrNull { it.end } ?: wallTime
        if (clockShift != 0L && wallTime >= earliest) clockShift = 0L  // the clock synced forward: no correction needed now
        val adjusted = wallTime + clockShift < earliest
        if (adjusted) { clockShift += earliest - (wallTime + clockShift); pinnedAt = earliest }
        val now = wallTime + clockShift
        // A drive left open by a crash or update isn't continued the next morning (charges go on while the truck sleeps).
        sessions.lastOrNull { it.active && it.kind == EnergyKind.DRIVE && now - it.end > NEW_DRIVE_MS }?.let { replace(it.copy(active = false)); previous = null }
        val current = sessions.lastOrNull { it.active }?.let { if (adjusted) it.copy(incomplete = true) else it }
        if (current?.kind != EnergyKind.CHARGE) flowAt = 0L
        // Only known near-zero readings, back to back, count as idle; unknown values and sleep gaps never do.
        else if (flowAt == 0L || t.rateMw?.takeIf { it.isFinite() }?.let { abs(it) >= FLOW_MW } != false || now - previousAt > MAX_GAP_MS) flowAt = now
        // A plugged-in pause stays part of the charge for up to 10 minutes without current; a full truck left plugged in overnight ends it.
        val idle = current?.kind == EnergyKind.CHARGE && now - flowAt > IDLE_MS
        val connectedPause = !idle && current?.kind == EnergyKind.CHARGE && t.gear == 4 && t.portConnected == true && (t.chargeState == null || t.chargeState == NOT_CHARGING) && t.rateMw?.isFinite() == true
        val mode = when { t.charging || connectedPause -> EnergyKind.CHARGE; t.gear != null && Truck.gearName(t.gear) != null && t.gear != 4 -> EnergyKind.DRIVE; else -> null }
        val dt = now - previousAt
        if (current != null) {
            var s = current
            val prev = previous
            val known = prev != null && dt in 0..MAX_GAP_MS
            val unknown = mode == null && !idle && (t.gear != 4 || (s.kind == EnergyKind.CHARGE && t.chargeState == null && t.portConnected != false))
            val ending = mode != s.kind && !unknown
            // Woke up to find it over (charged while asleep): it ended at its last reading, not now.
            val endedAsleep = ending && !known
            if (known) {
                val kw = prev!!.rateMw?.takeIf { it.isFinite() }?.div(1_000_000f)
                val speed = prev.speedMs?.takeIf { it.isFinite() }?.let(::abs)
                val hours = dt / 3_600_000.0
                s = s.copy(
                    used = s.used + if (kw != null && kw > 0) kw * hours else 0.0,
                    recovered = s.recovered + if (kw != null && kw < 0) -kw * hours else 0.0,
                    speedMeters = s.speedMeters + if (speed != null) speed * dt / 1000.0 else 0.0,
                    speedMs = s.speedMs + if (speed != null) dt else 0,
                    powerMs = s.powerMs + if (kw != null) dt else 0,
                    meters = s.meters + if (s.startOdo == null && speed != null) speed * dt / 1000.0 else 0.0,
                    incomplete = s.incomplete || (dt > 0 && (kw == null || (s.kind == EnergyKind.DRIVE && speed == null))),
                )
            } else if (now > s.end && !endedAsleep) s = append(s.copy(incomplete = true), EnergyPoint((s.end - s.start + 1).coerceAtLeast(0), null, null, null, true), true)
            // The final power/speed event belongs to the new mode, not the old session.
            if (!unknown && !endedAsleep) s = sample(s, if (ending && mode != null) previous ?: t else t, now)
            s = s.copy(end = if (endedAsleep) s.end else now, active = !ending)
            replace(s)
            if (unknown) { previous = null; previousAt = now; return }
        }
        if (mode != null && sessions.none { it.active }) {
            val last = sessions.lastOrNull()
            val resume = last?.takeIf { it.end > pinnedAt && it.kind == mode && now - it.end in 0..if (mode == EnergyKind.DRIVE) NEW_DRIVE_MS else MAX_GAP_MS }
            val s = if (resume != null) {
                if (now > resume.end) append(resume.copy(active = true, incomplete = resume.incomplete || previousAt == 0L || now - previousAt > MAX_GAP_MS), EnergyPoint(resume.end - resume.start + 1, null, null, null, true), true)
                else resume.copy(active = true)
            } else EnergySession(id = max(now, (sessions.maxOfOrNull { it.id } ?: 0) + 1), kind = mode, start = now, end = now, incomplete = clockShift != 0L)
            replace(sample(s, t, now))
        }
        sessions = trim(sessions)
        previous = if (mode != null) t else null
        previousAt = now
    }

    private fun sample(s: EnergySession, t: Truck, now: Long): EnergySession {
        val kw = t.rateMw?.takeIf { it.isFinite() }?.div(1_000_000f)
        val speed = t.speedMs?.takeIf { it.isFinite() }?.let(::abs)
        val wh = t.batteryWh?.takeIf { it.isFinite() && it >= 0 }
        val capacity = t.capacityWh?.takeIf { it.isFinite() && it > 0 }
        val pct = if (wh != null && capacity != null) (100f * wh / capacity).coerceIn(0f, 100f) else null
        val odo = t.odometerKm?.takeIf { it.isFinite() && it >= 0 }
        val origin = s.startOdo ?: odo?.let { it - s.meters.toFloat() / 1000 }
        return append(s.copy(end = now,
            firstWh = s.firstWh ?: wh, lastWh = wh ?: s.lastWh, startOdo = origin,
            outsideC = s.outsideC ?: t.outsideC?.takeIf { it.isFinite() && it in -60f..70f },
            meters = if (odo != null && origin != null) max(s.meters, (odo - origin) * 1000.0) else s.meters,
            peakKw = kw?.let { max(s.peakKw ?: 0f, if (s.kind == EnergyKind.CHARGE) max(0f, -it) else max(0f, it)) } ?: s.peakKw,
            peakSpeed = speed?.let { max(s.peakSpeed ?: 0f, it) } ?: s.peakSpeed,
            // A drive saved before peakRegenKw existed starts from its points' most regen.
            peakRegenKw = kw?.takeIf { s.kind == EnergyKind.DRIVE && it < 0 }?.let { min(s.peakRegenKw ?: s.points.mapNotNull { p -> p.kw }.minOrNull()?.coerceAtMost(0f) ?: 0f, it) } ?: s.peakRegenKw,
        ), EnergyPoint((now - s.start).coerceAtLeast(0), kw, speed, pct))
    }

    private fun append(s: EnergySession, p: EnergyPoint, force: Boolean = false): EnergySession {
        val last = s.points.lastOrNull()
        val points = if (!force && last != null && last.ms != 0L && last.ms / s.step == p.ms / s.step) s.points.dropLast(1) + p.copy(gap = p.gap || last.gap) else s.points + p
        return if (points.size <= MAX_POINTS) s.copy(points = points)
        else {
            var gap = false
            val reduced = points.mapIndexedNotNull { i, point ->
                gap = gap || point.gap
                if (i % 2 == 0 || i == points.lastIndex) point.copy(gap = gap).also { gap = false } else null
            }
            s.copy(points = reduced, step = s.step * 2)
        }
    }

    private fun replace(s: EnergySession) { sessions = sessions.filterNot { it.id == s.id } + s }

    companion object {
        const val MAX_GAP_MS = 120_000L
        /** Reports only: more than 5 minutes in Park starts a new drive (the trip readout keeps its own 2 minutes). */
        const val NEW_DRIVE_MS = 5 * 60_000L
        const val MAX_POINTS = 1200
        const val IDLE_MS = 600_000L
        /** EV_CHARGE_STATE "not charging": a paused charge (scheduled, off-peak) with the cable still in. */
        const val NOT_CHARGING = 3
        const val FLOW_MW = 500_000f // 0.5 kW: below this nothing is really charging
        fun trim(all: List<EnergySession>) = (all.filter { it.kind == EnergyKind.DRIVE }.takeLast(30) + all.filter { it.kind == EnergyKind.CHARGE }.takeLast(3)).sortedBy { it.end }

        fun encode(all: List<EnergySession>): String = JSONObject().put("version", 1).put("sessions", JSONArray().apply {
            all.forEach { s -> put(JSONObject().apply {
                put("id", s.id); put("kind", s.kind.name); put("start", s.start); put("end", s.end); put("active", s.active)
                put("used", s.used); put("recovered", s.recovered); put("meters", s.meters); put("speedMeters", s.speedMeters)
                put("speedMs", s.speedMs); put("powerMs", s.powerMs); put("peakKw", s.peakKw); put("peakSpeed", s.peakSpeed)
                put("firstWh", s.firstWh); put("lastWh", s.lastWh); put("startOdo", s.startOdo); put("incomplete", s.incomplete); put("step", s.step); s.outsideC?.let { put("outsideC", it.toDouble()) }; s.peakRegenKw?.let { put("peakRegenKw", it.toDouble()) }
                put("points", JSONArray().apply { s.points.forEach { p -> put(JSONArray().put(p.ms).put(p.kw).put(p.speed).put(p.percent).put(p.gap)) } })
            }) }
        }).toString()

        fun decode(json: String): List<EnergySession> {
            val root = JSONObject(json); require(root.getInt("version") == 1) { "Unsupported energy history version" }
            val a = root.getJSONArray("sessions"); require(a.length() <= 33) { "Too many saved sessions" }
            fun JSONObject.f(key: String) = if (isNull(key)) null else getDouble(key).toFloat().also { require(it.isFinite()) }
            return (0 until a.length()).map { i ->
                val o = a.getJSONObject(i); val p = o.getJSONArray("points"); require(p.length() <= MAX_POINTS)
                val points = (0 until p.length()).map { n ->
                    val row = p.getJSONArray(n)
                    fun f(j: Int) = if (row.isNull(j)) null else row.getDouble(j).toFloat().also { require(it.isFinite()) }
                    EnergyPoint(row.getLong(0), f(1), f(2), f(3), row.optBoolean(4, false))
                }
                EnergySession(o.getLong("id"), EnergyKind.valueOf(o.getString("kind")), o.getLong("start"), o.getLong("end"), o.getBoolean("active"), points,
                    o.getDouble("used"), o.getDouble("recovered"), o.getDouble("meters"), o.getDouble("speedMeters"), o.getLong("speedMs"), o.getLong("powerMs"),
                    o.f("peakKw"), o.f("peakSpeed"), o.f("firstWh"), o.f("lastWh"), o.f("startOdo"), o.getBoolean("incomplete"), o.getLong("step"), o.f("outsideC"), o.f("peakRegenKw"))
                    .also { s ->
                        require(s.id > 0 && s.start > 0 && s.end >= s.start && s.step > 0)
                        require(listOf(s.used, s.recovered, s.meters, s.speedMeters).all { it.isFinite() && it >= 0 })
                        require(s.speedMs >= 0 && s.powerMs >= 0 && points.all { it.ms in 0..(s.end - s.start) })
                        require(points.zipWithNext().all { (a, b) -> a.ms <= b.ms })
                    }
            }.also { require(it.map { s -> s.id }.distinct().size == it.size && it.count { s -> s.active } <= 1) }
        }
    }
}

/** Separate from pairings and current-trip storage. AtomicFile retains its backup on an interrupted write. */
object EnergyReports {
    private var history = EnergyHistory()
    private var file: AtomicFile? = null
    private var ready = false // false while the saved file is still being read
    private var savedAt = 0L
    private var clockWall = System.currentTimeMillis()
    private var clockElapsed = android.os.SystemClock.elapsedRealtime()
    private val disk = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** Whole-file rewrites (up to about 1.6 MB) wear the head unit's flash: every 5 minutes, plus at every start and end of a drive or charge. */
    const val SAVE_EVERY_MS = 5 * 60_000L
    @Volatile var problem = ""
        private set
    @Synchronized fun sessions(): List<EnergySession> = history.sessions

    /** Reads the saved history on the disk thread, so the service starts without waiting. Readings that arrive meanwhile are skipped. */
    fun load(c: Context): java.util.concurrent.Future<*> {
        val target = AtomicFile(File(c.filesDir, "energy-history.json"))
        synchronized(this) {
            problem = ""; savedAt = 0L; ready = false; history = EnergyHistory(); file = target
            clockWall = System.currentTimeMillis(); clockElapsed = android.os.SystemClock.elapsedRealtime()
        }
        return disk.submit {
            val backup = File(target.baseFile.path + ".bak")
            val saved = try {
                if (target.baseFile.exists() || backup.exists()) EnergyHistory.decode(target.readFully().toString(Charsets.UTF_8)) else emptyList()
            } catch (e: Exception) {
                // Keep the unreadable file beside the new one and start fresh, so one bad file doesn't stop recording for good.
                File(c.filesDir, BAD).delete(); File(c.filesDir, "$BAD.bak").delete()
                if (target.baseFile.exists()) target.baseFile.renameTo(File(c.filesDir, BAD))
                if (backup.exists()) backup.renameTo(File(c.filesDir, "$BAD.bak"))
                problem = "Saved report data could not be read. It was kept as $BAD and recording started fresh."
                Log.w("EnergyReports", problem, e); emptyList()
            }
            synchronized(this) { if (file === target) { history = EnergyHistory(saved); ready = true } }
        }
    }
    const val BAD = "energy-history.bad.json"

    @Synchronized fun record(t: Truck, now: Long = wallNow()) {
        if (!ready) return
        val before = history.sessions
        history.record(t, now)
        if (before == history.sessions) return
        val after = history.sessions.lastOrNull()
        if (before.lastOrNull()?.id != after?.id || before.lastOrNull()?.active != after?.active || now - savedAt >= SAVE_EVERY_MS) save(now)
    }

    /** Wall time from elapsed time; a clock that syncs forward after the service started is picked up (back is clockShift's job). */
    private fun wallNow(): Long {
        val elapsed = android.os.SystemClock.elapsedRealtime(); val real = System.currentTimeMillis()
        if (real - (clockWall + elapsed - clockElapsed) > 60_000) { clockWall = real; clockElapsed = elapsed }
        return clockWall + elapsed - clockElapsed
    }

    @Synchronized fun save(now: Long = System.currentTimeMillis()): java.util.concurrent.Future<*>? {
        val target = file?.takeIf { ready } ?: return null
        val snapshot = history.sessions; savedAt = now
        return disk.submit {
            var stream: java.io.FileOutputStream? = null
            try {
                stream = target.startWrite()
                stream.write(EnergyHistory.encode(snapshot).toByteArray(Charsets.UTF_8))
                target.finishWrite(stream); if (!problem.contains(BAD)) problem = ""
            } catch (e: Exception) {
                target.failWrite(stream); problem = "Report history could not be saved. Previous saved data is intact."
                Log.w("EnergyReports", problem, e)
            }
        }
    }
}
