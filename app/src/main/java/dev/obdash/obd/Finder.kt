package dev.obdash.obd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** What came back for one brand-specific code. */
sealed interface Probe {
    data class Answer(val bytes: IntArray) : Probe { override fun equals(other: Any?) = other is Answer && bytes.contentEquals(other.bytes); override fun hashCode() = bytes.contentHashCode() }
    /** The module is there but has nothing under this code. */
    data object No : Probe
    /** The module does not do this kind of request at all, so the rest need not be tried. */
    data object Never : Probe
    data object Silent : Probe
}

/** A code that answered. What it means is unknown until someone compares it with the vehicle. */
@Serializable
data class Hit(val module: String, val request: String, val size: Int, val value: Long, /** It has had more than one value. */ val changed: Boolean = false) {
    val label get() = request.take(2) + "-" + request.drop(2)
    fun sensor(id: Long) = CustomSensor(id, "Unknown $label" + (if (module.isEmpty()) "" else " ($module)"), label, request, listOf("A", "A*256+B", "(A*256+B)*256+C", "((A*256+B)*256+C)*256+D")[size - 1],
        "", 0.0, (1L shl (8 * size)).toDouble() - 1, module, slow = true)
    fun same(c: CustomSensor) = c.request == request && c.module == module
}

/** How far a search has come. Kept per vehicle, so it can stop at any point and go on another day. */
@Serializable
data class Search(
    /** The kind of vehicle it was made on, see Vin.kind. Blank if the vehicle does not report a VIN. */
    val kind: String = "",
    val modules: List<String> = emptyList(), val at: Int = 0, val hits: List<Hit> = emptyList(),
    /** Module and mode pairs, like "7E1/22", that turned out not to answer. */
    val off: Set<String> = emptySet(),
    /** Answers too long to be one reading. They are counted, never kept, because they can hold serial numbers. */
    val blocks: Int = 0, val skipped: Int = 0,
) {
    val total get() = modules.size * Finder.pages.size * 256
    val started get() = modules.isNotEmpty()
    val done get() = started && at >= total
    val share get() = if (total == 0) 0f else (at.toFloat() / total).coerceIn(0f, 1f)
}

/**
 * Tries brand-specific codes one after another and remembers which answer. Vehicles have no way to list these.
 * Only read requests are sent, in short turns between normal readings, and only while the vehicle stands still.
 */
class Finder(private val engine: Engine, private val clock: () -> Long) {
    data class State(val search: Search = Search(), val running: Boolean = false, val note: String? = null, val perSecond: Double = 0.0)
    private val _state = MutableStateFlow(State()); val state: StateFlow<State> = _state
    private var failedAt = -1

    fun load(s: Search) { failedAt = -1; _state.value = State(s) }
    fun say(note: String?) { _state.value = _state.value.copy(note = note) }

    /** [moving] skips the check that the vehicle stands still; only the demo does. */
    suspend fun search(kind: String, moving: Boolean = false, save: (Search) -> Unit) {
        var s = _state.value.search; if (s.done) s = Search(); if (s.kind.isEmpty()) s = s.copy(kind = kind)
        _state.value = State(s, true); var note: String? = null
        val quiet = HashMap<String, Int>(); var asked = 0; var busy = 0L; var turns = 0
        try {
            if (!s.started) s = s.copy(modules = engine.modules())
            while (!s.done) {
                val block = s.at / 256; val module = s.modules[block % s.modules.size]; val page = pages[block / s.modules.size]
                val who = "$module/${page.take(2)}"
                if (who in s.off) { s = s.copy(at = (block + 1) * 256); continue }
                val codes = (s.at % 256 until minOf(256, s.at % 256 + TURN)).map { page + "%02X".format(it) }
                val began = clock()
                val got = when (val r = engine.probe(module, codes, moving)) { is Turn.Got -> r.replies; is Turn.Stop -> { note = r.why; break } }
                busy += clock() - began; asked += codes.size
                val hits = s.hits.toMutableList(); var blocks = s.blocks
                codes.zip(got) { c, p -> if (p is Probe.Answer) { if (p.bytes.size in 1..4) hits += Hit(module, c, p.bytes.size, number(p.bytes)) else blocks++ } }
                quiet[who] = if (got.all { it == Probe.Silent }) (quiet[who] ?: 0) + codes.size else -1_000_000
                val off = if (Probe.Never in got || quiet.getValue(who) >= GIVE_UP) s.off + who else s.off
                s = s.copy(at = s.at + codes.size, hits = hits, blocks = blocks, off = off)
                _state.value = State(s, true, null, if (busy > 0) asked * 1000.0 / busy else 0.0)
                if (++turns % SAVE_EVERY == 0) save(s)
            }
            if (s.done && s.hits.isEmpty()) note = "Nothing extra answered. This vehicle may not share more with this adapter."
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            // Some adapters choke on one particular request. The second time the same turn fails, go on past it.
            if (failedAt == s.at) s = s.copy(at = minOf(s.total, (s.at / TURN + 1) * TURN), skipped = s.skipped + TURN)
            failedAt = s.at; note = "The connection was interrupted. Continue when it is back."
        } finally { save(s); _state.value = State(s, false, note, _state.value.perSecond) }
    }

    /** Reads everything found once more and marks what has moved. A value that moves is a live reading; the rest may be settings. */
    suspend fun recheck(save: (Search) -> Unit) {
        var s = _state.value.search; if (s.hits.isEmpty()) return
        _state.value = _state.value.copy(running = true, note = null); var note: String? = null; var moved = 0
        try {
            for ((module, all) in s.hits.groupBy { it.module }) { for (some in all.chunked(TURN)) {
                val r = engine.probe(module, some.map { it.request }, moving = true)
                if (r !is Turn.Got) { note = (r as Turn.Stop).why; break }
                val now = some.zip(r.replies) { h, p -> if (p is Probe.Answer && p.bytes.size == h.size && number(p.bytes) != h.value) { moved++; h.copy(value = number(p.bytes), changed = true) } else h }.associateBy { it.module to it.request }
                s = s.copy(hits = s.hits.map { now[it.module to it.request] ?: it }); _state.value = _state.value.copy(search = s)
            }; if (note != null) break }
            if (note == null) note = if (moved == 0) "Nothing changed since last time." else "$moved changed since last time."
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { note = "The connection was interrupted. Try again when it is back."
        } finally { save(s); _state.value = _state.value.copy(search = s, running = false, note = note) }
    }

    private fun number(b: IntArray) = b.fold(0L) { a, x -> a * 256 + x }

    /** The outcome of one turn on the link. */
    sealed interface Turn { data class Got(val replies: List<Probe>) : Turn; data class Stop(val why: String) : Turn }

    companion object {
        /** Codes tried before normal readings get another turn. */
        const val TURN = 16
        /** A module that has not said anything after this many codes is left alone. */
        const val GIVE_UP = 512
        private const val SAVE_EVERY = 8
        /** Below this, with the engine off, the search stops so the vehicle can still start. */
        const val LOW_VOLTS = 11.8
        /**
         * First bytes of every code to try, common places first. F1 is left out because it holds the VIN and serial numbers,
         * and F4 because it repeats the standard sensors.
         */
        val pages: List<String> = listOf("21") + (listOf(0x10..0x1F, 0x00..0x0F, 0x20..0x33, 0xD0..0xDF, 0x40..0x4F, 0xA0..0xBF).flatten().let { first -> first + ((0..0xFF) - first.toSet() - setOf(0xF1, 0xF4)) }).map { "22%02X".format(it) }
    }
}
