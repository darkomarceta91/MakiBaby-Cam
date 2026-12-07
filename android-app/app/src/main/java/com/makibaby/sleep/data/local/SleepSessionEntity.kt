package com.makibaby.sleep.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sleep_sessions")
data class SleepSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startTimeMillis: Long,
    val endTimeMillis: Long?,
    val role: String, // "CAMERA" ili "PARENT"
    val pairedDeviceName: String,
    val roomId: String = "",
    val soundAlertsCount: Int = 0,
    val motionAlertsCount: Int = 0,
    val connectionInterruptions: Int = 0,
    val connectionRestorations: Int = 0,
    val batteryWarningsCount: Int = 0,
    val acknowledgedAlertsCount: Int = 0,
    val startBatteryPercent: Int = -1,
    val endBatteryPercent: Int = -1
)
