package com.example.domain.model

data class DuplicateGroup(
    val id: Int,
    val contentHash: String,
    val files: List<ScannedFile>,   // always size >= 2
    val totalWastedBytes: Long      // size * (count - 1)
)
