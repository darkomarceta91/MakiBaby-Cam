package com.makibaby.sleep.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface SleepSessionDao {
    @Query("SELECT * FROM sleep_sessions ORDER BY startTimeMillis DESC")
    fun observeAll(): Flow<List<SleepSessionEntity>>

    @Query("SELECT * FROM sleep_sessions WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): SleepSessionEntity?

    @Insert
    suspend fun insert(session: SleepSessionEntity): Long

    @Update
    suspend fun update(session: SleepSessionEntity)

    @Query("UPDATE sleep_sessions SET acknowledgedAlertsCount = acknowledgedAlertsCount + :delta WHERE id = :sessionId")
    suspend fun incrementAcknowledgedAlerts(sessionId: Long, delta: Int = 1)

    @Query("DELETE FROM sleep_sessions WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM sleep_sessions")
    suspend fun clearAll()
}

@Dao
interface SleepEventDao {
    @Query("SELECT * FROM sleep_events WHERE sessionId = :sessionId ORDER BY timestampMillis DESC")
    fun observeForSession(sessionId: Long): Flow<List<SleepEventEntity>>

    @Query("SELECT * FROM sleep_events ORDER BY timestampMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<SleepEventEntity>>

    @Query("SELECT * FROM sleep_events WHERE requiresAck = 1 AND acknowledged = 0 ORDER BY timestampMillis DESC")
    fun observeUnacknowledged(): Flow<List<SleepEventEntity>>

    @Query("SELECT sessionId FROM sleep_events WHERE id = :eventId AND requiresAck = 1 AND acknowledged = 0 LIMIT 1")
    suspend fun getUnacknowledgedSessionId(eventId: Long): Long?

    @Query("SELECT sessionId FROM sleep_events WHERE requiresAck = 1 AND acknowledged = 0")
    suspend fun getAllUnacknowledgedSessionIds(): List<Long>

    @Insert
    suspend fun insert(event: SleepEventEntity): Long

    @Query("UPDATE sleep_events SET acknowledged = 1, acknowledgedAtMillis = :ackMillis WHERE id = :eventId AND acknowledged = 0")
    suspend fun acknowledgeEvent(eventId: Long, ackMillis: Long): Int

    @Query("UPDATE sleep_events SET acknowledged = 1, acknowledgedAtMillis = :ackMillis WHERE requiresAck = 1 AND acknowledged = 0")
    suspend fun acknowledgeAllPending(ackMillis: Long): Int

    @Query("DELETE FROM sleep_events WHERE sessionId = :sessionId")
    suspend fun deleteForSession(sessionId: Long)

    @Query("DELETE FROM sleep_events")
    suspend fun clearAll()
}

@Database(
    entities = [SleepSessionEntity::class, SleepEventEntity::class],
    version = 2,
    exportSchema = false
)
abstract class SleepDatabase : RoomDatabase() {
    abstract fun sleepSessionDao(): SleepSessionDao
    abstract fun sleepEventDao(): SleepEventDao

    @Transaction
    open suspend fun acknowledgeEventAndUpdateSession(eventId: Long, ackMillis: Long) {
        val sid = sleepEventDao().getUnacknowledgedSessionId(eventId)
        val updated = sleepEventDao().acknowledgeEvent(eventId, ackMillis)
        if (updated > 0 && sid != null && sid > 0L) {
            sleepSessionDao().incrementAcknowledgedAlerts(sid, updated)
        }
    }

    @Transaction
    open suspend fun acknowledgeAllAndUpdateSessions(ackMillis: Long) {
        val sessionIds = sleepEventDao().getAllUnacknowledgedSessionIds()
        if (sessionIds.isEmpty()) return
        val updated = sleepEventDao().acknowledgeAllPending(ackMillis)
        if (updated > 0) {
            sessionIds.groupingBy { it }.eachCount().forEach { (sid, count) ->
                if (sid > 0L && count > 0) {
                    sleepSessionDao().incrementAcknowledgedAlerts(sid, count)
                }
            }
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: SleepDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sleep_sessions ADD COLUMN roomId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE sleep_sessions ADD COLUMN connectionRestorations INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE sleep_sessions ADD COLUMN batteryWarningsCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE sleep_sessions ADD COLUMN acknowledgedAlertsCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sleep_events (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        sessionId INTEGER NOT NULL,
                        roomId TEXT NOT NULL DEFAULT '',
                        roomName TEXT NOT NULL DEFAULT '',
                        timestampMillis INTEGER NOT NULL,
                        eventType TEXT NOT NULL,
                        title TEXT NOT NULL,
                        detail TEXT NOT NULL,
                        severity TEXT NOT NULL DEFAULT 'INFO',
                        requiresAck INTEGER NOT NULL DEFAULT 0,
                        acknowledged INTEGER NOT NULL DEFAULT 0,
                        acknowledgedAtMillis INTEGER
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): SleepDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SleepDatabase::class.java,
                    "makibaby_sleep_local.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
