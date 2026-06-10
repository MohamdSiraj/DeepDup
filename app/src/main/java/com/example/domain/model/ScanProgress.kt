package com.example.domain.model

sealed class ScanProgress {
    object Collecting : ScanProgress()
    
    data class Phase1Complete(
        val total: Int, 
        val candidates: Int, 
        val candidateSize: Long
    ) : ScanProgress()
    
    data class PartialHashing(
        val totalToHash: Int, 
        val currentProgress: Int, 
        val currentName: String
    ) : ScanProgress()
    
    data class FullHashing(
        val totalToHash: Int, 
        val currentProgress: Int, 
        val currentName: String
    ) : ScanProgress()
    
    data class HashingFile(
        val index: Int, 
        val name: String
    ) : ScanProgress()
    
    data class Complete(val result: ScanResult) : ScanProgress()
    data class Error(val message: String, val cause: Throwable? = null) : ScanProgress()
    object Cancelled : ScanProgress()
}
