package dev.obdash.obd

/**
 * Decides what to ask next. Only sensors that are on screen or being logged are asked for at all;
 * among those, whichever is most overdue for its pace goes first, so slow temperatures never starve
 * and fast signals get whatever time is left.
 */
class Planner {
    private val last = HashMap<Int, Long>()
    private val misses = HashMap<Int, Int>()

    private fun interval(pace: Pace) = when (pace) { Pace.FAST -> 100L; else -> pace.targetMs }

    fun next(now: Long, visible: Set<Int>, logged: Set<Int>, pace: (Int) -> Pace, max: Int): List<Int> {
        val scored = (visible + logged).map { pid ->
            val l = last[pid]
            val backoff = if ((misses[pid] ?: 0) >= 3) 10_000L else 0L
            val weight = if (pid in visible) 1.5 else 1.0
            val score = if (l == null) 1e9 else if (now - l < backoff) 0.0 else (now - l) * weight / maxOf(interval(pace(pid)), backoff)
            pid to score
        }.filter { it.second >= 0.9 }.sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { it.first })
        return scored.take(max).map { it.first }
    }

    fun asked(pids: Collection<Int>, now: Long) = pids.forEach { last[it] = now }
    fun result(pid: Int, ok: Boolean) { if (ok) misses.remove(pid) else misses.merge(pid, 1, Int::plus) }
    fun reset() { last.clear(); misses.clear() }
}
