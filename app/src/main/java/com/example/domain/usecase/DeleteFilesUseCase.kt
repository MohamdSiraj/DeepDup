package com.example.domain.usecase

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class DeleteResult(
    val deletedCount: Int,
    val freedBytes: Long,
    val failedUris: List<Pair<Uri, String>>
)

class DeleteFilesUseCase(private val context: Context) {

    /**
     * Deletes a list of files using their Uri on a background thread.
     * Computes the final statistics of reclaimed memory space accurately.
     */
    suspend fun execute(uris: List<Uri>, fileSizeMap: Map<Uri, Long>): DeleteResult = withContext(Dispatchers.IO) {
        var deletedCount = 0
        var freedBytes = 0L
        val failedUris = mutableListOf<Pair<Uri, String>>()

        uris.forEach { uri ->
            try {
                // Obtain a single document reference
                val document = DocumentFile.fromSingleUri(context, uri)
                if (document != null && document.exists() && document.delete()) {
                    deletedCount++
                    freedBytes += fileSizeMap[uri] ?: 0L
                } else {
                    failedUris.add(uri to "File not found or permission denied")
                }
            } catch (e: SecurityException) {
                failedUris.add(uri to "Security permission revoked or missing")
            } catch (e: Exception) {
                failedUris.add(uri to (e.message ?: "Unknown delete failure"))
            }
        }

        DeleteResult(deletedCount, freedBytes, failedUris)
    }
}
