package dev.autobridge

import kotlin.math.roundToInt

/** What the truck shares about itself. null = the truck didn't share it (not supported, or not allowed). */
data class Truck(
    val speedMs: Float? = null,
    val gear: Int? = null,              // android.car.VehicleGear
    val parkingBrake: Boolean? = null,
    val batteryWh: Float? = null,
    val capacityWh: Float? = null,
    val rangeM: Float? = null,
    // For the bar under Android Auto (TruckBar). Charging power is in mW, negative while charging.
    val rateMw: Float? = null,
    val chargeState: Int? = null,        // 1 charging, 2 full, 3 not charging
    val chargeSec: Int? = null,
    val chargeLimit: Float? = null,      // %
    val currentA: Float? = null,
    val portOpen: Boolean? = null,
    val portConnected: Boolean? = null,
    val regen: Int? = null,              // 1 off, 2 partial, 3 full (one-pedal)
    val miles: Boolean? = null,          // the truck's own display units
    val odometerKm: Float? = null,       // for the trip on the driver display's card
    val outsideC: Float? = null,        // the truck's exterior temperature, always Celsius in the vehicle API
    val fahrenheit: Boolean? = null,    // independent of the truck's distance unit
    val ignition: Int? = null,          // android.car.VehicleIgnitionState; Trip.isOff reads it
) {
    /** A wake is not a new reading. Keep only static units/capacity until the car is queried again. */
    fun afterSleep() = Truck(capacityWh = capacityWh, miles = miles, fahrenheit = fahrenheit)
    /** Charging when the truck says so, or when plugged in with power flowing into the battery. */
    val charging get() = chargeState == 1 || (portConnected == true && (rateMw ?: 0f) < 0f)

    val batteryPercent: Int?
        get() = if (batteryWh != null && capacityWh != null && capacityWh > 0) (batteryWh / capacityWh * 100).roundToInt().coerceIn(0, 100) else null

    /** For Native: [speed mm/s, Android Auto gear, parking brake 0/1, battery %, range m]; UNKNOWN where not shared. */
    fun toArray() = intArrayOf(
        speedMs?.let { (it * 1000).roundToInt() } ?: UNKNOWN,
        gear?.let(::aaGear) ?: UNKNOWN,
        parkingBrake?.let { if (it) 1 else 0 } ?: UNKNOWN,
        batteryPercent ?: UNKNOWN,
        rangeM?.roundToInt() ?: UNKNOWN,
    )

    companion object {
        const val UNKNOWN = Int.MIN_VALUE

        /**
         * The truck's range scaled by the battery used since it sent it. The Sierra sends RANGE_REMAINING rarely
         * (12/4: once at 5:04p, still 367 mi two hours and 19% later), so the bar showed about 100 mi too much.
         */
        /** 1 kWh: below this the battery reading is too small to scale a range by. */
        const val MIN_SCALE_WH = 1000f
        fun scaledRange(readM: Float?, readWh: Float?, nowWh: Float?): Float? =
            // Only from sane readings: a NaN or near-empty battery reading would scale the range to nonsense.
            if (readM == null || readWh == null || nowWh == null || !readM.isFinite() || !nowWh.isFinite() || nowWh < 0f ||
                !readWh.isFinite() || readWh < MIN_SCALE_WH) readM else readM * nowWh / readWh

        /** Miles when the truck doesn't say: the countries that drive in miles. */
        fun localeMiles() = java.util.Locale.getDefault().country in setOf("US", "GB", "LR", "MM")

        /** android.car.VehicleGear (bit flags) to Android Auto's Gear numbers. */
        fun aaGear(vehicleGear: Int): Int? = when (vehicleGear) {
            0x1 -> 0      // neutral
            0x2 -> 102    // reverse
            0x4 -> 101    // park
            0x8 -> 100    // drive
            else -> (1..9).firstOrNull { vehicleGear == 0x8 shl it }  // GEAR_1 = 0x10 … GEAR_9 = 0x1000
        }

        fun gearName(vehicleGear: Int): String? = when (aaGear(vehicleGear)) {
            null -> null
            0 -> "N"; 102 -> "R"; 101 -> "P"; 100 -> "D"
            else -> aaGear(vehicleGear).toString()
        }
    }
}
