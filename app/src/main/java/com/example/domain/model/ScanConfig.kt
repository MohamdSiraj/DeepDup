package com.example.domain.model

enum class FileTypeFilter {
    IMAGES, VIDEO, AUDIO, DOCUMENTS, ARCHIVES, ALL
}

data class ScanConfig(
    val mode: ScanMode = ScanMode.FOLDER,
    val includeHiddenFiles: Boolean = false,      // files starting with "."
    val minFileSizeBytes: Long = 1024L,           // default skip tiny files (< 1KB) to optimize scan
    val maxFileSizeBytes: Long = Long.MAX_VALUE,  // no upper limit by default
    val enableByteVerification: Boolean = false,  // Phase 4 paranoid mode
    val followSymlinks: Boolean = false,          // dangerous, off by default
    val fileTypeFilters: Set<FileTypeFilter> = setOf(FileTypeFilter.ALL)
) {
    companion object {
        val DEFAULT = ScanConfig()
    }
}

