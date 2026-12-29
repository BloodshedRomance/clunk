package dev.obdash.obd

/**
 * Decides what to ask next. Only sensors that are on screen or being logged are asked for at all. What is on screen
 * goes first and logging fills the space left over, but one request in [LOG_TURN] puts logging first so it never starves.
 * Within each group, whichever is most overdue for its pace goes first.
 */
class Planner<K : Comparable<K>> {
    private val last = HashMap<K, Long>()
    private val misses = HashMap<K, Int>()
    private var turn = 0

    private fun interval(pace: Pace) = when (pace) { Pace.FAST -> 100L; else -> pace.targetMs }

    private fun due(now: Long, keys: Set<K>, pace: (K) -> Pace): List<K> = keys.map { k ->
        val backoff = if ((misses[k] ?: 0) >= 3) 10_000L else 0L
        val due = last[k]?.let { (now - it).toDouble() / maxOf(interval(pace(k)), backoff) } ?: 1e9
        // Fast signals are always overdue on a cheap adapter, so a slow one whose turn has come goes ahead of them.
        k to if (due >= 1 && due < 1e9 && pace(k) == Pace.SLOW) due + 1e6 else due
    }.filter { (k, d) -> d >= if (pace(k) == Pace.RARE) 1.0 else 0.6 }.sortedWith(compareByDescending<Pair<K, Double>> { it.second }.thenBy { it.first }).map { it.first }

    fun next(now: Long, visible: Set<K>, logged: Set<K>, pace: (K) -> Pace, max: Int): List<K> {
        val front = due(now, visible, pace); val back = due(now, logged - visible, pace)
        if (front.isEmpty() || back.isEmpty()) return (front + back).take(max)
        return (if (++turn % LOG_TURN == 0) back + front else front + back).take(max)
    }

    fun asked(pids: Collection<K>, now: Long) = pids.forEach { last[it] = now }
    fun result(pid: K, ok: Boolean) { if (ok) misses.remove(pid) else misses[pid] = (misses[pid] ?: 0) + 1 }
    fun reset() { last.clear(); misses.clear() }
    private companion object { const val LOG_TURN = 3 }
}
