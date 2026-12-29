package dev.obdash.obd

import kotlinx.serialization.Serializable

/** How many sensors go in one request and how long the adapter rests between requests. */
data class Step(val batch: Int, val pauseMs: Long)

/** What automatic speed has learned about one adapter: where it runs well, and a step that went wrong and how often. */
@Serializable data class Tune(val level: Int = 1, val badLevel: Int = 99, val strikes: Int = 0)

/**
 * Finds the fastest speed an adapter copes with. Starts easy, goes up a step after a clean spell, and comes down on
 * trouble, waiting longer before each new try. A step that twice cost the connection right after going up is not tried again.
 */
class Tuner(tune: Tune = Tune(), private val changed: (Tune) -> Unit = {}) {
    var tune = tune; private set
    private var hold = FIRST_HOLD
    private var cleanSince = 0L; private var climbedAt: Long? = null
    private var blocked = if (tune.strikes >= 2) tune.badLevel else 99
    private val errors = ArrayDeque<Long>()

    fun top(batchCap: Int) = steps.indexOfLast { it.batch <= maxOf(batchCap, 1) }
    fun step(batchCap: Int) = steps[tune.level.coerceIn(0, top(batchCap))]
    fun connected(now: Long) { cleanSince = now; climbedAt = null; errors.clear() }

    fun clean(now: Long, batchCap: Int) {
        val next = tune.level + 1
        if (now - cleanSince < hold || next > top(batchCap) || next >= blocked) return
        set(tune.copy(level = next)); cleanSince = now; climbedAt = now
    }
    /** Damaged replies. One can happen to anyone; several close together mean slow down. */
    fun errors(now: Long, n: Int) {
        repeat(n) { errors += now }; cleanSince = now
        while (errors.isNotEmpty() && now - errors.first() > 20_000) errors.removeFirst()
        if (errors.size >= 3) down(now)
    }
    /** The connection was lost or the adapter froze. */
    fun lost(now: Long) {
        val at = tune.level
        if (climbedAt?.let { now - it < 120_000 } == true) { blocked = at; tune = tune.copy(badLevel = at, strikes = if (tune.badLevel == at) tune.strikes + 1 else 1) }
        down(now)
    }
    private fun down(now: Long) { errors.clear(); cleanSince = now; climbedAt = null; hold = minOf(hold * 2, 600_000L); set(tune.copy(level = maxOf(0, tune.level - 1))) }
    private fun set(t: Tune) { tune = t; changed(t) }

    companion object { const val FIRST_HOLD = 30_000L
        val steps = listOf(Step(1, 150), Step(3, 100), Step(3, 50), Step(3, 0), Step(6, 0)) }
}

/** How the adapter itself has behaved, so a bad adapter can be told from a bad app. */
@Serializable data class AdapterStats(val requests: Int = 0, val errors: Int = 0, val restarts: Int = 0, val freezes: Int = 0, val drops: Int = 0) {
    enum class Verdict(val text: String) {
        UNKNOWN("Not enough readings yet to judge."), GOOD("Working well."),
        CONTACT("It loses power or contact at times. Push it in firmly. If it keeps happening, try another adapter."),
        NOISY("Some replies arrive damaged. Check that it sits firmly in the socket."),
        DROPS("The connection drops often. Keep the phone close. If it keeps happening, try another adapter."),
    }
    val verdict get() = when {
        restarts > 0 -> Verdict.CONTACT
        drops + freezes >= 3 -> Verdict.DROPS
        errors >= 3 && errors * 1000L > requests -> Verdict.NOISY
        requests < 300 -> Verdict.UNKNOWN
        else -> Verdict.GOOD
    }
    val counts get() = "$requests requests, $errors damaged replies, $restarts restarts, $freezes freezes, $drops drops"
}
