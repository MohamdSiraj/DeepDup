package com.example.core.hashing

import android.content.Context
import android.net.Uri
import java.io.InputStream
import java.security.MessageDigest
import java.util.ArrayDeque

class HashEngine(private val context: Context) {

    companion object {
        private const val CHUNK_SIZE = 65536 // 64KB
        private const val BUFFER_SIZE = 131072 // 128KB
    }

    // High performance Buffer Pool for GC optimization
    private object BufferPool {
        private val pool = ArrayDeque<ByteArray>()
        
        fun acquire(size: Int): ByteArray = synchronized(pool) {
            if (pool.isNotEmpty()) pool.pollLast() else ByteArray(size)
        }
        
        fun release(buffer: ByteArray) = synchronized(pool) {
            if (pool.size < 8) pool.addLast(buffer)
        }
    }

    /**
     * Computes partial hash: MD5 of first 64KB and last 64KB of the file.
     * Fast pre-filtering to identify potential duplicate candidates.
     */
    fun computePartialHash(uri: Uri): String {
        val digest = MessageDigest.getInstance("MD5")
        val buffer = BufferPool.acquire(CHUNK_SIZE)
        
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                // 1. Read first 64KB
                val firstRead = stream.read(buffer, 0, CHUNK_SIZE)
                if (firstRead > 0) {
                    digest.update(buffer, 0, firstRead)
                }

                // 2. Seek to last 64KB if possible
                val fileSize = getFileSize(uri)
                if (fileSize > CHUNK_SIZE * 2) {
                    // Try to skip to last 64KB
                    val skipBytes = fileSize - CHUNK_SIZE.toLong() * 2 - firstRead.toLong()
                    if (skipBytes > 0) {
                        skipFully(stream, skipBytes)
                    }
                    val lastRead = stream.read(buffer, 0, CHUNK_SIZE)
                    if (lastRead > 0) {
                        digest.update(buffer, 0, lastRead)
                    }
                }
            }
        } catch (e: Exception) {
            // Return empty or fallback unique string in case of read error, to avoid crashing the pipeline
            return "ERROR_${System.nanoTime()}"
        } finally {
            BufferPool.release(buffer)
        }

        return bytesToHex(digest.digest())
    }

    /**
     * Computes full hash: SHA-256 of the entire file.
     * Guarantees byte-per-byte identification.
     */
    fun computeFullHash(uri: Uri, onBytesProcessed: ((Long) -> Unit)? = null): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = BufferPool.acquire(BUFFER_SIZE)
        var totalRead = 0L

        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                var bytesRead: Int
                while (stream.read(buffer).also { bytesRead = it } != -1) {
                    digest.update(buffer, 0, bytesRead)
                    totalRead += bytesRead
                    onBytesProcessed?.invoke(totalRead)
                }
            }
        } catch (e: Exception) {
            return "ERROR_FULL_${System.nanoTime()}"
        } finally {
            BufferPool.release(buffer)
        }

        return bytesToHex(digest.digest())
    }

    private fun getFileSize(uri: Uri): Long {
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { 
                it.length
            } ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private fun skipFully(inputStream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        while (remaining > 0) {
            val skipped = inputStream.skip(remaining)
            if (skipped <= 0) {
                // Seek alternative: read and discard
                val bufferSize = Math.min(remaining, 8192L).toInt()
                val tempBuffer = ByteArray(bufferSize)
                val read = inputStream.read(tempBuffer, 0, bufferSize)
                if (read < 0) break // EOF
                remaining -= read
            } else {
                remaining -= skipped
            }
        }
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hexChars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hexChars[i * 2] = "0123456789abcdef"[v ushr 4]
            hexChars[i * 2 + 1] = "0123456789abcdef"[v and 0x0F]
        }
        return String(hexChars)
    }
}
