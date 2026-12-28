package dev.obdash.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** The warning sounds that come with the app, made on the spot from plain tones. */
enum class Tone(val label: String) {
    BEEPS("Two beeps"), CHIME("Chime"), LOW("Low tone"), URGENT("Urgent");

    fun pcm(): ShortArray = when (this) {
        BEEPS -> beep(880.0, 160) + rest(120) + beep(880.0, 160)
        CHIME -> beep(659.3, 220, true) + beep(880.0, 500, true)
        LOW -> beep(330.0, 260) + rest(140) + beep(330.0, 260)
        URGENT -> (1..4).fold(ShortArray(0)) { a, _ -> a + beep(1175.0, 90) + rest(70) }
    }

    companion object {
        const val RATE = 44_100
        private fun rest(ms: Int) = ShortArray(RATE * ms / 1000)
        /** Fades in and out so that it never clicks. */
        private fun beep(hz: Double, ms: Int, ring: Boolean = false): ShortArray { val n = RATE * ms / 1000; val fade = RATE / 100.0
            return ShortArray(n) { i -> val edge = minOf(i / fade, (n - 1 - i) / fade, 1.0); val body = if (ring) exp(-3.0 * i / n) else 1.0
                (sin(2 * PI * hz * i / RATE) * edge * body * 0.8 * Short.MAX_VALUE).toInt().toShort() } }
    }
}

/** Plays on the media channel, so it comes out wherever music does, the truck's speakers included. */
object Beeper {
    private val one = Mutex()
    /** Hearing is not linear: half on the slider should sound about half as loud. */
    fun gain(percent: Int): Float = (percent.coerceIn(0, 100) / 100f).let { it * it }

    /** [sound] is a [Tone] name or the address of a sound on the phone. Returns false if that one could not be played and a built-in was used. */
    suspend fun play(c: Context, sound: String, percent: Int): Boolean {
        if (percent <= 0 || !one.tryLock()) return true
        try {
            val tone = Tone.entries.firstOrNull { it.name == sound }
            if (tone == null) try { file(c, Uri.parse(sound), gain(percent)); return true } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("ObdDash", "Cannot play the chosen sound", e) }
            try { tone(tone ?: Tone.BEEPS, gain(percent)) } catch (e: IllegalStateException) { Log.w("ObdDash", "No sound", e) } catch (e: UnsupportedOperationException) { Log.w("ObdDash", "No sound", e) }
            return tone != null
        } finally { one.unlock() }
    }

    private fun attributes() = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    private suspend fun tone(t: Tone, g: Float) = withContext(Dispatchers.IO) {
        val d = t.pcm()
        val a = AudioTrack.Builder().setAudioAttributes(attributes()).setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(d.size * 2)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Tone.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).build()
        try { a.write(d, 0, d.size); a.setVolume(g); a.play(); delay(d.size * 1000L / Tone.RATE + 150) } finally { a.release() }
    }

    /** Phone sounds can be long ringtones that loop, so a warning stops after a few seconds. */
    private suspend fun file(c: Context, u: Uri, g: Float) = withContext(Dispatchers.IO) {
        val m = MediaPlayer()
        try { m.setAudioAttributes(attributes()); m.setDataSource(c, u); m.prepare(); m.setVolume(g, g); m.start(); delay(if (m.duration > 0) minOf(m.duration.toLong() + 100, 4000L) else 4000L) } finally { m.release() }
    }
}
