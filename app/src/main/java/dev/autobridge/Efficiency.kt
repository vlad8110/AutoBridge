package dev.autobridge

/** The Efficiency tab's numbers: mi/kWh (or km/kWh) per finished drive, its trend, and by outside temperature. */
object Efficiency {
    /** Far past any real drive in a truck; above it the drive is left out of the tab. */
    const val MAX_MI_PER_KWH = 20f
    class Drive(val session: EnergySession, val perKwh: Float)
    class Band(val label: String, val perKwh: Float?, val count: Int)

    /** Finished drives with complete power data, oldest first. A partial recording would read too high, like the drive table's "—". */
    fun drives(all: List<EnergySession>, miles: Boolean): List<Drive> = all
        .filter { it.kind == EnergyKind.DRIVE && !it.active && !it.incomplete }
        .sortedBy { it.start }
        // A drive that used almost no net energy (downhill, regen) reads hundreds of mi/kWh and would flatten the chart.
        .mapNotNull { s -> Trip.perKwh((s.net * 1000).toFloat(), s.meters.toFloat(), miles)?.takeIf { it <= MAX_MI_PER_KWH * if (miles) 1f else 1.609344f }?.let { Drive(s, it) } }

    /** Total distance over total energy, so a long drive counts for more than a short one. */
    fun average(drives: List<Drive>, miles: Boolean): Float? =
        Trip.perKwh((drives.sumOf { it.session.net } * 1000).toFloat(), drives.sumOf { it.session.meters }.toFloat(), miles)

    /** Each drive with up to [n] - 1 before it, weighted like [average] so a short drive doesn't swing the line. */
    fun trend(drives: List<Drive>, miles: Boolean, n: Int = 5): List<Float> =
        drives.indices.map { i -> average(drives.subList(maxOf(0, i - n + 1), i + 1), miles) ?: drives[i].perKwh }

    /** Four outside-temperature ranges (freezing, cool, mild, warm); drives without a temperature aren't counted. */
    fun bands(drives: List<Drive>, miles: Boolean, fahrenheit: Boolean): List<Band> {
        val edges = listOf(Float.NEGATIVE_INFINITY, 0f, 10f, (70f - 32) * 5 / 9, Float.POSITIVE_INFINITY)
        val names = if (fahrenheit) listOf("Below 32°F", "32–50°F", "50–70°F", "Above 70°F") else listOf("Below 0°C", "0–10°C", "10–21°C", "Above 21°C")
        return names.indices.map { i ->
            val inBand = drives.filter { d -> d.session.outsideC?.let { it >= edges[i] && it < edges[i + 1] } == true }
            Band(names[i], average(inBand, miles), inBand.size)
        }
    }
}
