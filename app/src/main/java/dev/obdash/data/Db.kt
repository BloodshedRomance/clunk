package dev.obdash.data

import android.content.Context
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
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "dashboards")
data class Dashboard(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val position: Int, val widgets: String) {
    fun parsed(): List<Widget> = json.decodeFromString(widgets)
    companion object { fun of(name: String, position: Int, w: List<Widget>, id: Long = 0) = Dashboard(id, name, position, json.encodeToString(w)) }
}

@Entity(tableName = "sessions")
data class Session(
    @PrimaryKey(autoGenerate = true) val id: Long = 0, val startedAt: Long, val endedAt: Long? = null,
    val auto: Boolean = false, val demo: Boolean = false, val adapter: String = "", val protocol: String = "",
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

data class SessionInfo(val id: Long, val startedAt: Long, val endedAt: Long?, val auto: Boolean, val demo: Boolean, val samples: Int, val lastT: Long?, val drops: Int)
data class SensorCount(val sensor: String, val n: Int, val unit: String)

@Dao
interface ObdDao {
    @Query("SELECT * FROM dashboards ORDER BY position, id") fun dashboards(): Flow<List<Dashboard>>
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
    @Query("""SELECT s.id, s.startedAt, s.endedAt, s.auto, s.demo, (SELECT COUNT(*) FROM samples WHERE sessionId = s.id) AS samples,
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

    @Insert suspend fun add(s: ScanRow): Long
    @Query("SELECT * FROM scans ORDER BY takenAt DESC LIMIT 50") fun scans(): Flow<List<ScanRow>>
}

@Database(entities = [Dashboard::class, Session::class, SampleRow::class, EventRow::class, ScanRow::class], version = 1)
abstract class Db : RoomDatabase() {
    abstract fun dao(): ObdDao
    companion object { fun open(c: Context) = Room.databaseBuilder(c, Db::class.java, "obd.db").build() }
}
