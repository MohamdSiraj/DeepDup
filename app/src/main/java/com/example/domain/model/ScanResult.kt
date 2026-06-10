package com.example.domain.model

import android.net.Uri

data class ScanResult(
    val groups: List<DuplicateGroup>,
    val totalFilesScanned: Int,
    val totalDuplicatesFound: Int,
    val totalReclaimableBytes: Long,
    val scanDurationMs: Long,
    val scannedUri: Uri?,
    val timestamp: Long = System.currentTimeMillis()
)

