package com.example.domain.model

import android.net.Uri

data class ScannedFile(
    val uri: Uri,
    val name: String,
    val size: Long,           // bytes
    val mimeType: String,
    val lastModified: Long,   // epoch ms
    val partialHash: String?,
    val fullHash: String?
)
