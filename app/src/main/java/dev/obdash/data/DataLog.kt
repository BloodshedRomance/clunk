package dev.obdash.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.io.Writer

/** Somewhere finished files go. Returns where the file ended up and its size. */
fun interface LogSink {
    suspend fun write(name: String, body: suspend (Writer) -> Unit): Pair<String, Long>
    /** Removes a file [write] made. One that is already gone, or was moved elsewhere to be kept, is left alone. */
    suspend fun delete(uri: String) {}
}

/** The phone's Download/CLUNK folder. A file only becomes visible there once it is complete. */
class DownloadsSink(private val c: Context) : LogSink {
    override suspend fun write(name: String, body: suspend (Writer) -> Unit): Pair<String, Long> {
        val r = c.contentResolver; val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "text/csv")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER); put(MediaStore.Downloads.IS_PENDING, 1) }
        val u = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw IOException("Android refused the new file")
        try {
            (r.openOutputStream(u) ?: throw IOException("The new file could not be opened")).bufferedWriter().use { body(it) }
            val n = r.openAssetFileDescriptor(u, "r")?.use { it.length } ?: -1
            r.update(u, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null); return u.toString() to n
        } catch (e: Exception) { runCatching { r.delete(u, null, null) }; throw e }
    }
    override suspend fun delete(uri: String) {
        c.contentResolver.delete(Uri.parse(uri), MediaStore.Downloads.RELATIVE_PATH + " = ?", arrayOf(Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "/"))
    }
    companion object { const val FOLDER = "CLUNK" }
}

/**
 * Turns a recording into finished files of a fixed length while it is still running. What has been written is
 * remembered in the database, so an app that was killed carries on with the next file and loses nothing.
 * Only the newest [KEEP] files stay on the phone; the recordings they came from are not touched.
 */
class DataLog(private val dao: ObdDao, private val sink: LogSink, private val uploading: () -> Boolean = { false }, private val recordingNow: () -> Pair<Long, Long>?) {
    private val lock = Mutex()
    /** Why the last file could not be written, or null. The readings stay in the app and are tried again. */
    val problem = MutableStateFlow<String?>(null)
    private var holdUntil = 0L
    private var pruned = false

    /** Writes every file that is due. Returns how many. [now] is any steady clock, for spacing out retries. */
    suspend fun tick(now: Long): Int = lock.withLock {
        if (now < holdUntil) return 0
        var n = 0
        try { for (s in dao.unfiled()) { val live = recordingNow()?.takeIf { it.first == s.id }
            if (s.endedAt != null) n += write(s, end(s.id), true) else if (live != null) n += write(s, live.second - SETTLE, false) }
            problem.value = null; if (n > 0 || !pruned) prune()
        } catch (e: IOException) { fail(e, now) } catch (e: SecurityException) { fail(e, now) } catch (e: IllegalStateException) { fail(e, now) }
        n
    }
    private fun fail(e: Exception, now: Long) { problem.value = "Could not save a log file: ${e.message}"; holdUntil = now + 30_000 }

    /** Closes the files for a recording that itself carries on. Call after the recorder has flushed. */
    suspend fun finish(id: Long): Unit = lock.withLock { dao.session(id)?.takeIf { it.logEvery > 0 && !it.filed }?.let { write(it, end(id), true); prune() } }

    /** Demo files are counted apart, so trying the demo never pushes out a real log. */
    private suspend fun prune() {
        pruned = true; val wait = uploading()
        for (l in dao.logFilesNow().partition { it.name.startsWith("DEMO-") }.toList()) l.drop(KEEP).filterIndexed { i, f -> f.uploaded || !wait || i >= KEEP_UNSENT - KEEP }.forEach { f ->
            // A file Android will not let go of is tried again after the next one is written.
            if (runCatching { sink.delete(f.uri) }.onFailure { if (it is CancellationException) throw it }.isSuccess) dao.deleteLogFile(f.id)
        }
    }

    private suspend fun end(id: Long) = maxOf(dao.lastT(id) ?: -1, dao.lastEvent(id) ?: -1) + 1

    private suspend fun write(s: Session, end: Long, last: Boolean): Int {
        val step = s.logEvery * 60_000L; var from = s.filedTo; var part = s.parts; var n = 0
        while (from < end && (last || from + step <= end)) {
            val to = minOf(from + step, end)
            if (dao.countIn(s.id, from, to) > 0) {
                part++; val name = Export.fileName(s, "csv").removeSuffix(".csv") + "-part%03d.csv".format(part)
                val (uri, size) = sink.write(name) { w -> Export.csvPart(dao, s, from, to, w) }
                dao.add(LogFile(sessionId = s.id, name = name, uri = uri, bytes = size, createdAt = s.startedAt + to, uploaded = s.demo)); n++
            }
            from = to; dao.filed(s.id, from, part, false)
        }
        if (last) dao.filed(s.id, from, part, true)
        return n
    }
    companion object {
        /** Readings reach the database about once a second, so wait a little before closing a file. */
        const val SETTLE = 3000L
        const val KEEP = 10
        /** With upload on, files not sent yet are kept longer, but a dead server must not fill the phone. */
        const val KEEP_UNSENT = 100
    }
}
