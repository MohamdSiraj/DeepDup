package com.example.data.cache

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "scan_history")
data class ScanHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val folderUri: String,
    val folderName: String,
    val scanTimestamp: Long,
    val totalFilesScanned: Int,
    val totalDuplicatesFound: Int,
    val totalReclaimableBytes: Long,
    val durationMs: Long
)
