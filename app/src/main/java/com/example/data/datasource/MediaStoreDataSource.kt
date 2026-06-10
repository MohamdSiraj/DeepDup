package com.example.data.datasource

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.example.domain.model.FileTypeFilter
import com.example.domain.model.ScanConfig
import com.example.domain.model.ScannedFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File

class MediaStoreDataSource(private val context: Context) {

    /**
     * Queries MediaStore tables to find all accessible user files on the device.
     */
    fun collectAllStorageFiles(config: ScanConfig): Flow<ScannedFile> = flow {
        val collectionUri = MediaStore.Files.getContentUri("external")

        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DATA
        )

        val selection = "${MediaStore.Files.FileColumns.SIZE} > 0"
        
        try {
            context.contentResolver.query(
                collectionUri,
                projection,
                selection,
                null,
                "${MediaStore.Files.FileColumns.SIZE} ASC" // Faster bucketing
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                val mimeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)
                val dateCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val pathCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)

                while (cursor.moveToNext()) {
                    val id = if (idCol >= 0) cursor.getLong(idCol) else continue
                    val name = if (nameCol >= 0) cursor.getString(nameCol) ?: "" else ""
                    val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                    val mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) ?: "" else ""
                    val dateModified = if (dateCol >= 0) cursor.getLong(dateCol) * 1000L else 0L // s -> ms
                    val absolutePath = if (pathCol >= 0) cursor.getString(pathCol) else ""

                    // ── Filters ──
                    if (!config.includeHiddenFiles && name.startsWith(".")) continue
                    if (size < config.minFileSizeBytes) continue
                    if (size > config.maxFileSizeBytes) continue
                    if (!matchFileTypeFilter(name, mimeType, config.fileTypeFilters)) continue

                    val itemUri = ContentUris.withAppendedId(collectionUri, id)

                    // Human readable storage path
                    val displayPath = if (absolutePath.isNotEmpty()) {
                        absolutePath.substringAfter("/storage/emulated/0/", absolutePath)
                    } else {
                        "Internal Storage/$name"
                    }

                    emit(
                        ScannedFile(
                            uri = itemUri,
                            name = name,
                            size = size,
                            mimeType = mimeType,
                            lastModified = dateModified,
                            partialHash = null,
                            fullHash = null
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // Log or ignore errors querying media store
        }
    }

    private fun matchFileTypeFilter(name: String, mimeType: String, filters: Set<FileTypeFilter>): Boolean {
        if (filters.isEmpty() || filters.contains(FileTypeFilter.ALL)) return true
        
        val ext = name.substringAfterLast('.', "").lowercase()
        return filters.any { filter ->
            when (filter) {
                FileTypeFilter.IMAGES -> {
                    mimeType.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "tiff")
                }
                FileTypeFilter.VIDEO -> {
                    mimeType.startsWith("video/") || ext in setOf("mp4", "mkv", "mov", "avi", "3gp", "webm", "flv", "wmv")
                }
                FileTypeFilter.AUDIO -> {
                    mimeType.startsWith("audio/") || ext in setOf("mp3", "wav", "m4a", "flac", "ogg", "aac", "wma")
                }
                FileTypeFilter.DOCUMENTS -> {
                    mimeType.startsWith("text/") || mimeType.contains("pdf") || mimeType.contains("word") || mimeType.contains("excel") || 
                            ext in setOf("pdf", "txt", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "xml", "json")
                }
                FileTypeFilter.ARCHIVES -> {
                    mimeType.contains("zip") || mimeType.contains("rar") || mimeType.contains("tar") || mimeType.contains("gzip") ||
                            ext in setOf("zip", "rar", "7z", "tar", "gz")
                }
                else -> true
            }
        }
    }
}
