package dev.obdash.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "dashboards")
data class Dashboard(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val position: Int, val widgets: String, @ColumnInfo(defaultValue = "1") val vehicle: Long = 1) {
    fun parsed(): List<Widget> = json.decodeFromString(widgets)
    companion object { fun of(name: String, position: Int, w: List<Widget>, id: Long = 0, vehicle: Long = 1) = Dashboard(id, name, position, json.encodeToString(w), vehicle) }
}

@Entity(tableName = "sessions")
data class Session(
    @PrimaryKey(autoGenerate = true) val id: Long = 0, val startedAt: Long, val endedAt: Long? = null,
    val auto: Boolean = false, val demo: Boolean = false, val adapter: String = "", val protocol: String = "",
    /** Minutes per log file, 0 for none; how far files have been written, how many, and whether that is finished. */
    @ColumnInfo(defaultValue = "0") val logEvery: Int = 0, @ColumnInfo(defaultValue = "0") val filedTo: Long = 0,
    @ColumnInfo(defaultValue = "0") val parts: Int = 0, @ColumnInfo(defaultValue = "0") val filed: Boolean = false,
    /** The vehicle's name at the time, empty if it had none. */
    @ColumnInfo(defaultValue = "") val vehicle: String = "",
)

/** [t] is milliseconds since the session started, from a clock that never jumps. */
@Entity(tableName = "samples", indices = [Index("sessionId", "sensor", "t")],
    foreignKeys = [ForeignKey(Session::class, ["id"], ["sessionId"], onDelete = ForeignKey.CASCADE)])
data class SampleRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sessionId: Long, val t: Long, val sensor: String, val value: Double, val unit: String)

@Entity(tableName = "events", indices = [Index("sessionId")],
    foreignKeys = [ForeignKey(Session::class, ["id"], ["sessionId"], onDelete = ForeignKey.CASCADE)])
data class EventRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sessionId: Long, val t: Long, val kind: String, val detail: String)

@Entity(tableName = "scans")
data class ScanRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val takenAt: Long, val demo: Boolean, val body: String)

@Entity(tableName = "logfiles")
data class LogFile(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sessionId: Long, val name: String, val uri: String, val bytes: Long, val createdAt: Long, val uploaded: Boolean = false)

/** A timed acceleration run. Seconds and mph; null where the run did not get that far. */
@Entity(tableName = "runs")
data class RunRow(@PrimaryKey(autoGenerate = true) val id: Long = 0, val at: Long, val demo: Boolean, val zeroTo60: Double?, val eighth: Double?, val eighthMph: Double?, val quarter: Double?, val quarterMph: Double?)

data class SessionInfo(val id: Long, val startedAt: Long, val endedAt: Long?, val auto: Boolean, val demo: Boolean, val samples: Int, val lastT: Long?, val drops: Int, val vehicle: String)
data class SensorCount(val sensor: String, val n: Int, val unit: String)

@Dao
interface ObdDao {
    @Query("SELECT * FROM dashboards WHERE vehicle = :v ORDER BY position, id") fun dashboards(v: Long): Flow<List<Dashboard>>
    @Query("SELECT * FROM dashboards WHERE vehicle = :v ORDER BY position, id") suspend fun dashboardsNow(v: Long): List<Dashboard>
    @Query("DELETE FROM dashboards WHERE vehicle = :v") suspend fun deleteDashboards(v: Long)
    @Query("SELECT * FROM dashboards ORDER BY position, id") suspend fun dashboardsNow(): List<Dashboard>
    @Upsert suspend fun save(d: Dashboard): Long
    @Insert suspend fun addAll(d: List<Dashboard>)
    @Query("DELETE FROM dashboards WHERE id = :id") suspend fun deleteDashboard(id: Long)

    @Insert suspend fun add(s: Session): Long
    @Query("UPDATE sessions SET endedAt = :at WHERE id = :id") suspend fun end(id: Long, at: Long)
    @Query("UPDATE sessions SET adapter = :a, protocol = :p WHERE id = :id") suspend fun describe(id: Long, a: String, p: String)
    @Query("SELECT * FROM sessions WHERE id = :id") suspend fun session(id: Long): Session?
    @Query("SELECT * FROM sessions WHERE endedAt IS NULL ORDER BY id DESC") suspend fun open(): List<Session>
    @Query("DELETE FROM sessions WHERE id = :id") suspend fun deleteSession(id: Long)
    @Query("""SELECT s.id, s.startedAt, s.endedAt, s.auto, s.demo, s.vehicle, (SELECT COUNT(*) FROM samples WHERE sessionId = s.id) AS samples,
        (SELECT MAX(t) FROM samples WHERE sessionId = s.id) AS lastT, (SELECT COUNT(*) FROM events WHERE sessionId = s.id AND kind = 'disconnect') AS drops
        FROM sessions s ORDER BY s.startedAt DESC""") fun sessions(): Flow<List<SessionInfo>>

    @Insert suspend fun addSamples(r: List<SampleRow>)
    @Insert suspend fun addEvents(r: List<EventRow>)
    @Transaction suspend fun write(s: List<SampleRow>, e: List<EventRow>) { if (s.isNotEmpty()) addSamples(s); if (e.isNotEmpty()) addEvents(e) }
    @Query("SELECT * FROM samples WHERE sessionId = :s ORDER BY t, id LIMIT :n OFFSET :o") suspend fun page(s: Long, n: Int, o: Int): List<SampleRow>
    @Query("SELECT * FROM samples WHERE sessionId = :s AND sensor = :k ORDER BY t") suspend fun series(s: Long, k: String): List<SampleRow>
    @Query("SELECT sensor, COUNT(*) AS n, MIN(unit) AS unit FROM samples WHERE sessionId = :s GROUP BY sensor") suspend fun sensors(s: Long): List<SensorCount>
    @Query("SELECT * FROM events WHERE sessionId = :s ORDER BY t, id") suspend fun events(s: Long): List<EventRow>
    @Query("SELECT MAX(t) FROM samples WHERE sessionId = :s") suspend fun lastT(s: Long): Long?

    @Query("SELECT * FROM sessions WHERE logEvery > 0 AND filed = 0 ORDER BY id") suspend fun unfiled(): List<Session>
    @Query("UPDATE sessions SET filedTo = :to, parts = :parts, filed = :done WHERE id = :id") suspend fun filed(id: Long, to: Long, parts: Int, done: Boolean)
    @Query("UPDATE sessions SET logEvery = :n, filed = 0 WHERE id = :id") suspend fun logEvery(id: Long, n: Int)
    @Query("SELECT MAX(t) FROM events WHERE sessionId = :s") suspend fun lastEvent(s: Long): Long?
    @Query("SELECT (SELECT COUNT(*) FROM samples WHERE sessionId = :s AND t >= :from AND t < :to) + (SELECT COUNT(*) FROM events WHERE sessionId = :s AND t >= :from AND t < :to)") suspend fun countIn(s: Long, from: Long, to: Long): Int
    @Query("SELECT * FROM samples WHERE sessionId = :s AND t >= :from AND t < :to ORDER BY t, id LIMIT :n OFFSET :o") suspend fun part(s: Long, from: Long, to: Long, n: Int, o: Int): List<SampleRow>
    @Insert suspend fun add(f: LogFile): Long
    @Query("SELECT * FROM logfiles WHERE uploaded = 0 ORDER BY id") suspend fun notUploaded(): List<LogFile>
    @Query("UPDATE logfiles SET uploaded = 1 WHERE id = :id") suspend fun uploaded(id: Long)
    @Query("SELECT * FROM logfiles ORDER BY id DESC LIMIT 200") fun logFiles(): Flow<List<LogFile>>
    @Query("SELECT * FROM logfiles ORDER BY id DESC") suspend fun logFilesNow(): List<LogFile>
    @Query("DELETE FROM logfiles WHERE id = :id") suspend fun deleteLogFile(id: Long)
    @Insert suspend fun add(r: RunRow): Long
    @Query("SELECT * FROM runs ORDER BY at DESC") fun runs(): Flow<List<RunRow>>
    @Query("DELETE FROM runs WHERE id = :id") suspend fun deleteRun(id: Long)

    @Insert suspend fun add(s: ScanRow): Long
    @Query("SELECT * FROM scans ORDER BY takenAt DESC LIMIT 50") fun scans(): Flow<List<ScanRow>>
}

@Database(entities = [Dashboard::class, Session::class, SampleRow::class, EventRow::class, ScanRow::class, LogFile::class, RunRow::class], version = 3)
abstract class Db : RoomDatabase() {
    abstract fun dao(): ObdDao
    companion object {
        /** 0.1 to 0.2: log files and timed runs. Only adds, so saved dashboards and recordings are untouched. */
        val V2 = object : Migration(1, 2) { override fun migrate(db: SupportSQLiteDatabase) {
            for (c in listOf("logEvery", "filedTo", "parts", "filed")) db.execSQL("ALTER TABLE sessions ADD COLUMN $c INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE TABLE IF NOT EXISTS logfiles (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId INTEGER NOT NULL, name TEXT NOT NULL, uri TEXT NOT NULL, bytes INTEGER NOT NULL, createdAt INTEGER NOT NULL, uploaded INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS runs (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, at INTEGER NOT NULL, demo INTEGER NOT NULL, zeroTo60 REAL, eighth REAL, eighthMph REAL, quarter REAL, quarterMph REAL)")
        } }
        /** 0.2 to 0.3: vehicles. What exists belongs to the first one. */
        val V3 = object : Migration(2, 3) { override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE dashboards ADD COLUMN vehicle INTEGER NOT NULL DEFAULT 1"); db.execSQL("ALTER TABLE sessions ADD COLUMN vehicle TEXT NOT NULL DEFAULT ''")
        } }
        fun open(c: Context, name: String = "obd.db") = Room.databaseBuilder(c, Db::class.java, name).addMigrations(V2, V3).build()
    }
}
