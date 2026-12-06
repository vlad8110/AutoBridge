package dev.autobridge.phone

import android.annotation.SuppressLint
import android.net.wifi.WifiManager

/** What a car's AutoBridge needs about its hotspot (everything except the password). */
data class WifiDetails(val ssid: String, val bssid: String, val frequencyMhz: Int, val gateway: Int = 0) {
    val channel get() = channelOf(frequencyMhz)
    val band get() = when {
        frequencyMhz in 2400..2500 -> "2.4 GHz"
        frequencyMhz in 4900..5900 -> "5 GHz"
        frequencyMhz in 5925..7125 -> "6 GHz"
        else -> "unknown band"
    }

    /** For a new truck: what AutoBridge on the truck saves (Wireless.parseSetup in the car app). */
    fun setupMessage(password: String) = "AUTOBRIDGE-WIFI\n$ssid\n$bssid\n$password\n"

    /** False for what Android reports when it hides the network (Location off, or the app in the background). */
    val usable get() = ssid != "<unknown ssid>" && bssid.isNotEmpty() && bssid != "02:00:00:00:00:00"

    companion object {
        /** The hotspot password the owner typed in, per network name (Android never lets apps read saved ones). */
        fun password(context: android.content.Context, ssid: String): String? =
            context.getSharedPreferences("hotspots", android.content.Context.MODE_PRIVATE).getString(ssid, null)
        /** Hotspots with a saved password: the trucks this phone is set up for. */
        fun savedHotspots(context: android.content.Context): Set<String> =
            context.getSharedPreferences("hotspots", android.content.Context.MODE_PRIVATE).all.keys
        fun savedPasswords(context: android.content.Context): List<String> =
            context.getSharedPreferences("hotspots", android.content.Context.MODE_PRIVATE).all.values.filterIsInstance<String>().filter { it.isNotEmpty() }
        /**
         * Each truck's pairing code, typed once (the truck shows it in Settings), newest last; empty until then. One phone
         * can drive several trucks: each one proves it knows one of these. Before "codes", each was saved under its own key
         * ("code" for the older single one).
         */
        fun pairCodes(context: android.content.Context): List<String> = savedCodes(pairing(context).all)
        /** Updating must keep every existing pairing, including older installs with more than four codes. */
        internal fun savedCodes(stored: Map<String, *>): List<String> =
            (stored["codes"] as? String)?.split("\n")?.filter { it.isNotEmpty() } ?: stored.values.filterIsInstance<String>().filter { it.isNotEmpty() }.distinct()
        /**
         * Codes that sign a Wi-Fi answer: the code the connected truck proved first (if still saved), then the newest.
         * Never that one alone: right after New code the truck checks the new code while the session still holds the old one.
         * Newest first, so if the truck's 1 KB read ever cuts the answer short, it is an old truck's line that's lost.
         */
        internal fun setupCodes(codes: List<String>, authenticatedCode: String?, message: String? = null): List<String> {
            val selected = (listOfNotNull(authenticatedCode?.takeIf { it in codes }) + codes.asReversed()).distinct().take(MAX_CODES)
            // Each proof is "MAC " + 64 ASCII hex characters + newline. Preserve the proved code first, then the newest.
            val room = message?.let { ((1024 - it.toByteArray(Charsets.UTF_8).size) / 69).coerceAtLeast(0) } ?: MAX_CODES
            return selected.take(room)
        }
        @Synchronized fun addPairCode(context: android.content.Context, code: String) {
            val codes = withCode(pairCodes(context), code)
            pairing(context).edit().clear().putString("codes", codes.joinToString("\n")).apply()
        }
        @Synchronized fun forgetPairCodes(context: android.content.Context) {
            pairing(context).edit().clear().apply()
            truckHotspots(context).edit().clear().apply()  // each was kept per code
        }
        /** [code] moved to the newest end; every other truck's code stays. [setupCodes] keeps the Wi-Fi answer small. */
        fun withCode(codes: List<String>, code: String) = codes - code + code
        /** Maximum proof lines; the actual UTF-8 reply size may reduce this, never the stored pairings. */
        const val MAX_CODES = 12
        private fun pairing(context: android.content.Context) = context.getSharedPreferences("pairing", android.content.Context.MODE_PRIVATE)
        fun setPassword(context: android.content.Context, ssid: String, password: String) =
            context.getSharedPreferences("hotspots", android.content.Context.MODE_PRIVATE).edit().putString(ssid, password).apply()

        /**
         * What to tell a truck that asks for its hotspot details, and a line for this app's status.
         * Problems go to the truck as "AUTOBRIDGE-WIFI-ERROR\n<what to do>" so its screen says what to fix.
         */
        fun setupReply(located: Boolean, d: WifiDetails?, password: String?): Pair<String, String> {
            val problem = when {
                !located -> "allow Location for AutoBridge Phone, so it can read the hotspot name"
                // The truck reached us over its hotspot, so we are on Wi-Fi; null means Android hid it and we never saw it.
                d == null || !d.usable -> "open AutoBridge Phone on the phone for a few seconds, so it can read the hotspot name"
                password == null -> "tap Password in AutoBridge Phone and type the ${d.ssid} password"
                else -> null
            }
            return if (problem != null) "AUTOBRIDGE-WIFI-ERROR\n${problem.replaceFirstChar { it.uppercase() }}\n" to "The truck asked for its Wi-Fi details: $problem"
            else d!!.setupMessage(password!!) to "Sent ${d.ssid} details to the truck"
        }

        /** Saved whenever the app is open on a hotspot: Android hides the name from the relay running in the background. */
        fun remember(context: android.content.Context, d: WifiDetails) =
            context.getSharedPreferences("lastHotspot", android.content.Context.MODE_PRIVATE).edit()
                .putString("ssid", d.ssid).putString("bssid", d.bssid).putInt("mhz", d.frequencyMhz).putInt("gateway", d.gateway).apply()
        fun remembered(context: android.content.Context): WifiDetails? =
            context.getSharedPreferences("lastHotspot", android.content.Context.MODE_PRIVATE).let { p ->
                WifiDetails(p.getString("ssid", null) ?: return null, p.getString("bssid", "")!!, p.getInt("mhz", 0), p.getInt("gateway", 0))
            }

        /**
         * The hotspot to tell a truck about: what Android shows now, else one seen with the app open, but only
         * when the phone is plainly on that same network: same router address and frequency, which Android doesn't hide.
         * Otherwise any device on, say, home Wi-Fi on a common channel could ask for the truck's password.
         * [truckOwn]: the hotspot this phone saw while connected to the asking truck, which has proved its pairing code;
         * it settles which truck this is. Without it, the last one seen is used only with one truck saved ([trucks]):
         * two trucks' hotspots can share router address and frequency, so it could be the wrong one.
         */
        fun pick(now: WifiDetails?, last: WifiDetails?, trucks: Int = 1, truckOwn: WifiDetails? = null): WifiDetails? = when {
            now != null && now.usable -> now
            now == null -> null
            truckOwn != null && sameNetwork(now, truckOwn) -> truckOwn
            last == null || trucks > 1 -> null
            sameNetwork(now, last) -> last
            else -> null
        }
        private fun sameNetwork(now: WifiDetails, seen: WifiDetails) =
            now.gateway != 0 && now.gateway == seen.gateway && now.frequencyMhz == seen.frequencyMhz

        /**
         * Kept per truck (by its pairing code) whenever the phone can read the hotspot while that truck is connected, so a
         * Test from the truck is answered with the app in the background too (Android hides the name there), 12/5.
         */
        fun rememberFor(context: android.content.Context, code: String, d: WifiDetails) {
            if (!d.usable) return
            val k = key(code)
            truckHotspots(context).edit().putString("$k.ssid", d.ssid).putString("$k.bssid", d.bssid)
                .putInt("$k.mhz", d.frequencyMhz).putInt("$k.gateway", d.gateway).apply()
        }
        fun rememberedFor(context: android.content.Context, code: String): WifiDetails? = truckHotspots(context).let { p ->
            val k = key(code)
            WifiDetails(p.getString("$k.ssid", null) ?: return null, p.getString("$k.bssid", "")!!, p.getInt("$k.mhz", 0), p.getInt("$k.gateway", 0))
        }
        // Not the code itself: the key only has to tell trucks apart.
        private fun key(code: String) = java.security.MessageDigest.getInstance("SHA-256").digest(code.toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
        private fun truckHotspots(context: android.content.Context) = context.getSharedPreferences("truckHotspots", android.content.Context.MODE_PRIVATE)

        fun channelOf(mhz: Int): Int = when {
            mhz == 2484 -> 14
            mhz in 2412..2472 -> (mhz - 2407) / 5
            mhz in 5925..7125 -> (mhz - 5950) / 5
            mhz in 4900..5900 -> (mhz - 5000) / 5
            else -> 0
        }

        /**
         * The Wi-Fi the phone is on right now, or null if it isn't on Wi-Fi.
         * Android hides SSID/BSSID unless the app has location permission and location is on.
         */
        @Suppress("DEPRECATION")  // connectionInfo is still the simplest way to read the current BSSID
        @SuppressLint("MissingPermission")
        fun current(wifi: WifiManager): WifiDetails? {
            val info = wifi.connectionInfo ?: return null
            if (info.networkId == -1 && info.bssid == null) return null
            return WifiDetails(info.ssid.trim('"'), info.bssid ?: "", info.frequency, wifi.dhcpInfo?.gateway ?: 0)
        }
    }
}
