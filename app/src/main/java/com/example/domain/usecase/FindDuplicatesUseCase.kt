package com.example.domain.usecase

import android.content.Context
import android.net.Uri
import com.example.core.hashing.HashEngine
import com.example.data.cache.AppDatabase
import com.example.data.cache.ScanHistoryEntity
import com.example.data.datasource.FileSystemDataSource
import com.example.data.datasource.MediaStoreDataSource
import com.example.domain.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import java.io.InputStream
import kotlin.system.measureTimeMillis


class FindDuplicatesUseCase(
    private val context: Context,
    private val fileSystemDataSource: FileSystemDataSource,
    private val mediaStoreDataSource: MediaStoreDataSource,
    private val hashEngine: HashEngine,
    private val appDatabase: AppDatabase
) {

    /**
     * Executes the multi-phase duplicate discovery pipeline using high-performance parallel Coroutines.
     * Guaranteed zero UI thread blocks. Supports both targeted Folder mode and Full Storage mode.
     */
    fun execute(rootUri: Uri?, config: ScanConfig = ScanConfig.DEFAULT): Flow<ScanProgress> = channelFlow {
        val startTime = System.currentTimeMillis()
        
        // Multi-threaded parallelism on IO Dispatcher matching hardware scale
        val dispatcher = Dispatchers.IO

        try {
            // PHASE 1: Discovering files & Size Bucketing
            send(ScanProgress.Collecting)
            
            // Collect all files matching our basic filters depending on Mode
            val allFilesResult = mutableListOf<ScannedFile>()
            
            if (config.mode == ScanMode.FULL_STORAGE) {
                mediaStoreDataSource.collectAllStorageFiles(config).collect { file ->
                    allFilesResult.add(file)
                }
            } else {
                if (rootUri != null) {
                    fileSystemDataSource.collectFiles(rootUri, config).collect { file ->
                        allFilesResult.add(file)
                    }
                }
            }

            if (allFilesResult.isEmpty()) {
                send(ScanProgress.Complete(
                    ScanResult(
                        groups = emptyList(),
                        totalFilesScanned = 0,
                        totalDuplicatesFound = 0,
                        totalReclaimableBytes = 0L,
                        scanDurationMs = System.currentTimeMillis() - startTime,
                        scannedUri = if (config.mode == ScanMode.FULL_STORAGE) null else rootUri
                    )
                ))
                return@channelFlow
            }

            // Group by size to find initial duplicate candidates (size duplicates)
            val sizeCandidates = allFilesResult.groupBy { it.size }.filter { it.value.size >= 2 }
            val candidateCountPhase1 = sizeCandidates.values.sumOf { it.size }
            val candidateBytesPhase1 = sizeCandidates.values.flatten().sumOf { it.size }

            send(ScanProgress.Phase1Complete(
                total = allFilesResult.size, 
                candidates = candidateCountPhase1, 
                candidateSize = candidateBytesPhase1
            ))

            if (sizeCandidates.isEmpty()) {
                send(ScanProgress.Complete(
                    ScanResult(
                        groups = emptyList(),
                        totalFilesScanned = allFilesResult.size,
                        totalDuplicatesFound = 0,
                        totalReclaimableBytes = 0L,
                        scanDurationMs = System.currentTimeMillis() - startTime,
                        scannedUri = if (config.mode == ScanMode.FULL_STORAGE) null else rootUri
                    )
                ))
                return@channelFlow
            }

            // PHASE 2: Partial Content Hashing (First 64KB + Last 64KB) on candidate survivors
            val totalToPartialHash = sizeCandidates.values.flatten().size
            send(ScanProgress.PartialHashing(totalToPartialHash, 0, ""))

            val partialHashingSurvivors = withContext(dispatcher) {
                var processedCount = 0
                sizeCandidates.values.flatten().map { file ->
                    async {
                        val pHash = hashEngine.computePartialHash(file.uri)
                        processedCount++
                        send(ScanProgress.PartialHashing(totalToPartialHash, processedCount, file.name))
                        file.copy(partialHash = pHash)
                    }
                }.awaitAll()
            }

            // Regroup candidates by combination of size and partial hash
            val partialHashGroups = partialHashingSurvivors
                .groupBy { "${it.size}_${it.partialHash}" }
                .filter { it.value.size >= 2 }

            // PHASE 3: Full SHA-256 Hashing only on surviving candidates
            val totalToFullHash = partialHashGroups.values.flatten().size
            if (totalToFullHash == 0) {
                send(ScanProgress.Complete(
                    ScanResult(
                        groups = emptyList(),
                        totalFilesScanned = allFilesResult.size,
                        totalDuplicatesFound = 0,
                        totalReclaimableBytes = 0L,
                        scanDurationMs = System.currentTimeMillis() - startTime,
                        scannedUri = if (config.mode == ScanMode.FULL_STORAGE) null else rootUri
                    )
                ))
                return@channelFlow
            }

            send(ScanProgress.FullHashing(totalToFullHash, 0, ""))

            val fullHashingSurvivors = withContext(dispatcher) {
                var processedCount = 0
                partialHashGroups.values.flatten().map { file ->
                    async {
                        val fHash = hashEngine.computeFullHash(file.uri)
                        processedCount++
                        send(ScanProgress.FullHashing(totalToFullHash, processedCount, file.name))
                        file.copy(fullHash = fHash)
                    }
                }.awaitAll()
            }

            // Regroup by their full content hash
            var finalClusters = fullHashingSurvivors
                .groupBy { it.fullHash ?: "ERROR_${System.nanoTime()}" }
                .filter { it.value.size >= 2 }

            // PHASE 4: Byte-by-byte direct verification (if paranoid mode is toggled)
            if (config.enableByteVerification) {
                finalClusters = finalClusters.mapValues { (_, files) ->
                    verifyParanoidGroups(files)
                }.filter { it.value.size >= 2 }
            }

            // Convert to duplicate groups
            val duplicateGroups = finalClusters.entries.mapIndexed { i, (hash, files) ->
                DuplicateGroup(
                    id = i,
                    contentHash = hash,
                    files = files.sortedBy { it.lastModified }, // oldest first
                    totalWastedBytes = (files.size - 1) * files.first().size
                )
            }.sortedByDescending { it.totalWastedBytes } // show biggest waste first

            val totalDuplicates = duplicateGroups.sumOf { it.files.size }
            val totalReclaimable = duplicateGroups.sumOf { it.totalWastedBytes }
            val duration = System.currentTimeMillis() - startTime

            val result = ScanResult(
                groups = duplicateGroups,
                totalFilesScanned = allFilesResult.size,
                totalDuplicatesFound = totalDuplicates,
                totalReclaimableBytes = totalReclaimable,
                scanDurationMs = duration,
                scannedUri = if (config.mode == ScanMode.FULL_STORAGE) null else rootUri
            )

            // Persist search history to Local SQLite DB via ROOM
            withContext(dispatcher) {
                appDatabase.scanHistoryDao().insert(
                    ScanHistoryEntity(
                        folderUri = if (config.mode == ScanMode.FULL_STORAGE) "full_storage" else rootUri?.toString() ?: "",
                        folderName = if (config.mode == ScanMode.FULL_STORAGE) "Full Storage" else rootUri?.let { getFolderNameFromUri(it) } ?: "Folder",
                        scanTimestamp = System.currentTimeMillis(),
                        totalFilesScanned = allFilesResult.size,
                        totalDuplicatesFound = totalDuplicates,
                        totalReclaimableBytes = totalReclaimable,
                        durationMs = duration
                    )
                )
            }

            send(ScanProgress.Complete(result))

        } catch (e: Exception) {
            send(ScanProgress.Error(e.message ?: "An unexpected error occurred during scan.", e))
        }
    }

    private fun getFolderNameFromUri(uri: Uri): String {
        return try {
            val decodedPath = Uri.decode(uri.toString())
            decodedPath.substringAfterLast("%3A", "").substringAfterLast("/", "Folder")
                .ifEmpty { "Folder" }
        } catch (e: Exception) {
            "Shared Folder"
        }
    }

    /**
     * Extra cryptographic security protection. Compares files byte-by-byte.
     * Prevents false-positives under any real-word multi-collision or custom attacker attacks.
     */
    private fun verifyParanoidGroups(files: List<ScannedFile>): List<ScannedFile> {
        if (files.size < 2) return files
        val verified = mutableListOf<ScannedFile>()
        val primary = files.first()
        verified.add(primary)

        val buffer1 = ByteArray(16384)
        val buffer2 = ByteArray(16384)

        for (i in 1 until files.size) {
            val candidate = files[i]
            var isIdentical = true

            try {
                context.contentResolver.openInputStream(primary.uri)?.use { stream1 ->
                    context.contentResolver.openInputStream(candidate.uri)?.use { stream2 ->
                        while (true) {
                            val r1 = readFully(stream1, buffer1)
                            val r2 = readFully(stream2, buffer2)

                            if (r1 != r2) {
                                isIdentical = false
                                break
                            }
                            if (r1 == -1) break // complete read matched

                            if (!buffer1.sliceArray(0 until r1).contentEquals(buffer2.sliceArray(0 until r2))) {
                                isIdentical = false
                                break
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                isIdentical = false
            }

            if (isIdentical) {
                verified.add(candidate)
            }
        }
        return verified
    }

    private fun readFully(stream: InputStream, buffer: ByteArray): Int {
        var bytesRead = 0
        var totalRead = 0
        while (totalRead < buffer.size) {
            bytesRead = stream.read(buffer, totalRead, buffer.size - totalRead)
            if (bytesRead == -1) {
                if (totalRead == 0) return -1
                break
            }
            totalRead += bytesRead
        }
        return totalRead
    }
}

