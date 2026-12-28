package dev.obdash.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import dev.obdash.BuildConfig
import dev.obdash.core
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI

/** Sends finished log files to an address the person typed in. With no address nothing here ever runs. */
object Upload {
    /** Null when usable. */
    fun problem(url: String, plain: Boolean = BuildConfig.PLAIN_HTTP): String? = runCatching { URI(url) }.getOrNull().let { u -> val scheme = u?.scheme?.lowercase()
        if (u == null || scheme !in setOf("http", "https") || u.host.isNullOrBlank()) (if (plain) "Use an address like http://192.168.1.20:8080/upload" else "Use an address like https://example.com/upload")
        else if (scheme == "http" && !plain) "This version only sends over an encrypted connection. Use an https address." else null }

    /** One file as the body of a POST. Success is a 2xx answer and nothing else. */
    fun send(url: String, name: String, bytes: Long, body: () -> InputStream) {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10_000; c.readTimeout = 30_000; c.instanceFollowRedirects = false
            c.setRequestProperty("Content-Type", "text/csv"); c.setRequestProperty("X-File-Name", name)
            if (bytes >= 0) c.setFixedLengthStreamingMode(bytes) else c.setChunkedStreamingMode(0)
            body().use { i -> c.outputStream.use { i.copyTo(it) } }
            if (c.responseCode !in 200..299) throw IOException("The server answered ${c.responseCode}")
        } finally { c.disconnect() }
    }

    fun schedule(c: Context, wifiOnly: Boolean) {
        c.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(1, ComponentName(c, UploadJob::class.java))
            .setRequiredNetworkType(if (wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY).build())
    }
    fun cancel(c: Context) = c.getSystemService(JobScheduler::class.java).cancel(1)
}

/** Android runs this when a suitable network is there, even with the app closed. */
class UploadJob : JobService() {
    private var job: Job? = null
    override fun onStartJob(p: JobParameters): Boolean {
        val core = core
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            var retry = false; var n = 0
            try {
                val url = core.settings.now.uploadUrl
                if (Upload.problem(url) == null) for (f in core.dao.notUploaded()) {
                    ensureActive(); val uri = android.net.Uri.parse(f.uri)
                    val open = try { contentResolver.openInputStream(uri)?.close(); true } catch (e: java.io.FileNotFoundException) { false }
                    if (!open) { core.dao.uploaded(f.id); continue } // Deleted from the phone: nothing left to send.
                    Upload.send(url, f.name, f.bytes) { contentResolver.openInputStream(uri) ?: throw IOException("File missing") }; core.dao.uploaded(f.id); n++
                }
                core.settings.uploadNote(if (n > 0) "Sent $n files" else "Everything is sent")
            } catch (e: IOException) { core.settings.uploadNote("Upload failed: ${e.message}. It will try again."); retry = true
            } catch (e: SecurityException) { core.settings.uploadNote("Upload failed: Android did not allow the connection"); retry = false }
            jobFinished(p, retry)
        }
        return true
    }
    override fun onStopJob(p: JobParameters): Boolean { job?.cancel(); return true }
}
