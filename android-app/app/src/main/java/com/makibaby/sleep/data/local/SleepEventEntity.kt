package com.makibaby.sleep.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sleep_events")
data class SleepEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val roomId: String = "",
    val roomName: String = "",
    val timestampMillis: Long,
    val eventType: String,
    val title: String,
    val detail: String,
    val severity: String = "INFO", // INFO | WARN | CRITICAL
    val requiresAck: Boolean = false,
    val acknowledged: Boolean = false,
    val acknowledgedAtMillis: Long? = null
)
