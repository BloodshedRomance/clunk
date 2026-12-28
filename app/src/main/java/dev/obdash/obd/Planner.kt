package dev.obdash.obd

/**
 * Decides what to ask next. Only sensors that are on screen or being logged are asked for at all;
 * among those, whichever is most overdue for its pace goes first, so slow temperatures never starve
 * and fast signals get whatever time is left.
 */
class Planner<K : Comparable<K>> {
    private val last = HashMap<K, Long>()
    private val misses = HashMap<K, Int>()

    private fun interval(pace: Pace) = when (pace) { Pace.FAST -> 100L; else -> pace.targetMs }

    fun next(now: Long, visible: Set<K>, logged: Set<K>, pace: (K) -> Pace, max: Int): List<K> {
        val scored = (visible + logged).map { pid ->
            val l = last[pid]
            val backoff = if ((misses[pid] ?: 0) >= 3) 10_000L else 0L
            // How overdue it is decides whether to ask; being on screen only decides who goes first.
            val due = if (l == null) 1e9 else (now - l).toDouble() / maxOf(interval(pace(pid)), backoff)
            val score = if (due < 0.6) 0.0 else due * (if (pid in visible) 3.0 else 1.0)
            pid to score
        }.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<K, Double>> { it.second }.thenBy { it.first })
        return scored.take(max).map { it.first }
    }

    fun asked(pids: Collection<K>, now: Long) = pids.forEach { last[it] = now }
    fun result(pid: K, ok: Boolean) { if (ok) misses.remove(pid) else misses.merge(pid, 1, Int::plus) }
    fun reset() { last.clear(); misses.clear() }
}
