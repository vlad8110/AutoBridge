package dev.autobridge

/** The Efficiency tab's numbers: mi/kWh (or km/kWh) per finished drive, its trend, and by outside temperature. */
object Efficiency {
    class Drive(val session: EnergySession, val perKwh: Float)
    class Band(val label: String, val perKwh: Float?, val count: Int)

    /** Finished drives with complete power data, oldest first. A partial recording would read too high, like the drive table's "—". */
    fun drives(all: List<EnergySession>, miles: Boolean): List<Drive> = all
        .filter { it.kind == EnergyKind.DRIVE && !it.active && !it.incomplete }
        .sortedBy { it.start }
        .mapNotNull { s -> Trip.perKwh((s.net * 1000).toFloat(), s.meters.toFloat(), miles)?.let { Drive(s, it) } }

    /** Total distance over total energy, so a long drive counts for more than a short one. */
    fun average(drives: List<Drive>, miles: Boolean): Float? =
        Trip.perKwh((drives.sumOf { it.session.net } * 1000).toFloat(), drives.sumOf { it.session.meters }.toFloat(), miles)

    /** The average of each drive and up to [n] - 1 before it. */
    fun trend(drives: List<Drive>, n: Int = 5): List<Float> =
        drives.indices.map { i -> drives.subList(maxOf(0, i - n + 1), i + 1).map { it.perKwh }.average().toFloat() }

    /** Four outside-temperature ranges (freezing, cool, mild, warm); drives without a temperature aren't counted. */
    fun bands(drives: List<Drive>, miles: Boolean, fahrenheit: Boolean): List<Band> {
        val edges = listOf(Float.NEGATIVE_INFINITY, 0f, 10f, 21.1f, Float.POSITIVE_INFINITY)
        val names = if (fahrenheit) listOf("Below 32°F", "32–50°F", "50–70°F", "Above 70°F") else listOf("Below 0°C", "0–10°C", "10–21°C", "Above 21°C")
        return names.indices.map { i ->
            val inBand = drives.filter { d -> d.session.outsideC?.let { it >= edges[i] && it < edges[i + 1] } == true }
            Band(names[i], average(inBand, miles), inBand.size)
        }
    }
}
