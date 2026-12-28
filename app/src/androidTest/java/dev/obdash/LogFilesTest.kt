package dev.obdash

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.obdash.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Needs a phone or emulator: only real Android decides which shared files an app may delete. */
@RunWith(AndroidJUnit4::class)
class LogFilesTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private fun exists(u: String) = c.contentResolver.query(Uri.parse(u), null, null, null, null)!!.use { it.count == 1 } && runCatching { c.contentResolver.openInputStream(Uri.parse(u))!!.close() }.isSuccess

    @Test fun oldFilesLeaveTheFolderButMovedOnesStay() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(c, Db::class.java).build(); val sink = DownloadsSink(c); val made = mutableListOf<String>()
        try {
            repeat(12) { val (u, n) = sink.write("test-${System.nanoTime()}.csv") { w -> w.write("a,b\n") }; made += u; db.dao().add(LogFile(sessionId = 1, name = "test-$it", uri = u, bytes = n, createdAt = 1)) }
            assertEquals(1, c.contentResolver.update(Uri.parse(made[1]), ContentValues().apply { put(MediaStore.Downloads.RELATIVE_PATH, "Download/Kept") }, null, null))
            assertTrue(made.all(::exists))
            DataLog(db.dao(), sink) { null }.tick(0)
            assertFalse("the oldest is deleted", exists(made[0])); assertTrue("a moved file is kept", exists(made[1])); assertTrue(made.drop(2).all(::exists))
            assertEquals(10, db.dao().logFilesNow().size)
        } finally { made.forEach { c.contentResolver.delete(Uri.parse(it), null, null) }; db.close() }
    }
}
