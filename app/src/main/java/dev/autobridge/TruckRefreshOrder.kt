package dev.autobridge

/** Orders live sensor updates and deferred wake reads for one service instance. */
internal class TruckRefreshOrder {
    private val versions = mutableMapOf<Int, Long>()
    private var version = 0L
    private var active = true

    /** A new refresh supersedes older batches, independently for every property. */
    @Synchronized fun begin(ids: List<Int>): Map<Int, Long> {
        if (!active) return emptyMap()
        return ids.associateWith { id -> (++version).also { versions[id] = it } }
    }

    @Synchronized fun live(id: Int, update: () -> Unit) {
        if (!active) return
        try { update() } finally {
            // update may itself detect a wake and begin a query: invalidate that property's token too.
            versions[id] = ++version
        }
    }

    /** Successes and failures share the same guard; either may otherwise overwrite newer live data. */
    @Synchronized fun apply(id: Int, token: Long?, update: () -> Unit): Boolean {
        if (!active || token == null || versions[id] != token) return false
        try { update() } finally { versions[id] = ++version }
        return true
    }

    @Synchronized fun close() { active = false; versions.clear() }
}
