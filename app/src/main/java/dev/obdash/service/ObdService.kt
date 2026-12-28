package dev.obdash.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.obdash.R
import dev.obdash.core
import dev.obdash.obd.Link
import dev.obdash.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps the adapter link and recording alive with the screen off. */
class ObdService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wake: PowerManager.WakeLock? = null
    private var shown = ""
    private var started = false

    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        try {
            val base = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            // GPS with the screen off needs its own declaration, which Android only accepts while the app is open.
            if (core.settings.now.gps && Gps.allowed(this)) try { ServiceCompat.startForeground(this, 1, note(), base or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) } catch (e: SecurityException) { ServiceCompat.startForeground(this, 1, note(), base) }
            else ServiceCompat.startForeground(this, 1, note(), base)
        } catch (e: Exception) { // Permission missing, or Android refused a background restart.
            Log.w("ObdDash", "Cannot run in the foreground", e); stopSelf(); return START_NOT_STICKY
        }
        when (i?.action) { STOP_REC -> core.launch { core.recorder.stop() }; RETRY -> core.engine.retryNow() }
        if (!started) { started = true; core.ensureRunning(false); scope.launch { loop() } }
        return START_STICKY
    }

    private suspend fun loop() {
        while (core.alive) {
            val rec = core.recorder.current.value != null
            if (rec && wake == null) wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "obdash:recording").apply { acquire(12 * 3600_000L) }
            if (!rec) release()
            if (describe() != shown) getSystemService(NotificationManager::class.java).notify(1, note())
            delay(1000)
        }
        stopSelf()
    }

    private fun release() { wake?.let { if (it.isHeld) it.release() }; wake = null }

    private fun describe(): String {
        val l = when (val s = core.engine.link.value) {
            is Link.Connected -> "Connected"; is Link.Connecting -> "Connecting"; is Link.NoVehicle -> "Adapter connected, ${s.why.lowercase()}"
            is Link.Waiting -> "${s.why}, retrying"; is Link.Blocked -> s.why; Link.Idle -> "Not connected"
        }
        return (if (core.demo.value) "DEMO · " else "") + (if (core.recorder.current.value != null) "Recording · " else "") + l
    }

    private fun note(): Notification {
        shown = describe()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("link", getString(R.string.channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun act(a: String) = PendingIntent.getService(this, a.hashCode(), Intent(this, ObdService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, "link").setSmallIcon(R.drawable.ic_gauge).setContentTitle(getString(R.string.app_name)).setContentText(shown)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply { if (core.recorder.current.value != null) addAction(0, "Stop recording", act(STOP_REC)) else if (core.engine.link.value is Link.Waiting) addAction(0, "Retry", act(RETRY)) }.build()
    }

    override fun onDestroy() {
        scope.cancel(); release()
        super.onDestroy()
    }

    companion object {
        private const val STOP_REC = "stop"; private const val RETRY = "retry"
        fun start(c: Context) { try { ContextCompat.startForegroundService(c, Intent(c, ObdService::class.java)) } catch (e: Exception) { Log.w("ObdDash", "Service start refused", e) } }
    }
}
