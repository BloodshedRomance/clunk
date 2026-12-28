package dev.obdash.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Looper
import android.util.Log
import dev.obdash.obd.Sample
import kotlinx.coroutines.delay

/** The phone's own GPS, only while switched on in settings and the app is connected. No Google location services. */
class Gps(private val c: Context, private val emit: (List<Sample>) -> Unit) : LocationListener {
    private var on = false
    @SuppressLint("MissingPermission")
    @Synchronized fun set(want: Boolean) {
        val m = c.getSystemService(LocationManager::class.java) ?: return
        if (want && !on && allowed(c)) try { m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper()); on = true } catch (e: Exception) { Log.w("ObdDash", "GPS not available", e) }
        else if (!want && on) { m.removeUpdates(this); on = false }
    }
    override fun onLocationChanged(l: Location) = emit(samples(l))
    override fun onProviderEnabled(p: String) {}
    override fun onProviderDisabled(p: String) {}

    companion object {
        fun allowed(c: Context) = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        /** Only what this fix really contains; a phone standing still often has no heading. */
        fun samples(l: Location): List<Sample> { val t = l.elapsedRealtimeNanos / 1_000_000
            return listOfNotNull(Sample("gps.lat", l.latitude, "deg", t), Sample("gps.lon", l.longitude, "deg", t),
                if (l.hasSpeed()) Sample("gps.speed", l.speed * 3.6, "km/h", t) else null, if (l.hasAltitude()) Sample("gps.alt", l.altitude, "m", t) else null,
                if (l.hasBearing()) Sample("gps.heading", l.bearing.toDouble(), "°", t) else null, if (l.hasAccuracy()) Sample("gps.accuracy", l.accuracy.toDouble(), "m", t) else null) }
    }
}

/** Two short beeps on the media channel, so they come out wherever music does, the truck's speakers included. */
object Beeper {
    suspend fun warn() {
        val t = try { ToneGenerator(AudioManager.STREAM_MUSIC, 100) } catch (e: RuntimeException) { Log.w("ObdDash", "No tone", e); return }
        try { repeat(2) { t.startTone(ToneGenerator.TONE_CDMA_HIGH_L, 250); delay(400) } } finally { t.release() }
    }
}
