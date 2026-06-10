package com.example.services

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.R
import com.example.core.hashing.HashEngine
import com.example.data.cache.AppDatabase
import com.example.data.datasource.FileSystemDataSource
import com.example.domain.model.ScanConfig
import com.example.domain.model.ScanProgress
import com.example.domain.usecase.FindDuplicatesUseCase
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class ScanForegroundService : Service() {

    companion object {
        const val NOTIFICATION_ID = 1001
        const val CHANNEL_ID = "deepdupe_scan_channel"
        
        const val ACTION_START_SCAN = "com.example.action.START_SCAN"
        const val ACTION_CANCEL_SCAN = "com.example.action.CANCEL_SCAN"
        const val EXTRA_FOLDER_URI = "com.example.extra.FOLDER_URI"
        const val EXTRA_SCAN_MODE = "com.example.extra.SCAN_MODE"
        const val EXTRA_ENABLE_PARANOID = "com.example.extra.ENABLE_PARANOID"
        const val EXTRA_FILE_TYPES = "com.example.extra.FILE_TYPES"
        
        // Single static observer of the active scan progress from the Service to the ViewModel
        private val _scanProgressFlow = MutableSharedFlow<ScanProgress>(replay = 1)
        val scanProgressFlow: SharedFlow<ScanProgress> = _scanProgressFlow.asSharedFlow()

        private var isServiceActive = false
        fun isActive() = isServiceActive
    }

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var scanJob: Job? = null

    private lateinit var findDuplicatesUseCase: FindDuplicatesUseCase

    override fun onCreate() {
        super.onCreate()
        isServiceActive = true
        createNotificationChannel()

        // Manual dependency injection matching single container pattern
        val db = AppDatabase.getDatabase(this)
        val dataSource = com.example.data.datasource.FileSystemDataSource(this)
        val mediaStoreDataSource = com.example.data.datasource.MediaStoreDataSource(this)
        val hashEngine = HashEngine(this)
        findDuplicatesUseCase = FindDuplicatesUseCase(this, dataSource, mediaStoreDataSource, hashEngine, db)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_SCAN -> {
                val uriString = intent.getStringExtra(EXTRA_FOLDER_URI)
                val scanModeStr = intent.getStringExtra(EXTRA_SCAN_MODE) ?: "FOLDER"
                val mode = if (scanModeStr == "FULL_STORAGE") com.example.domain.model.ScanMode.FULL_STORAGE else com.example.domain.model.ScanMode.FOLDER
                
                val paranoid = intent.getBooleanExtra(EXTRA_ENABLE_PARANOID, false)
                val fileTypesList = intent.getStringArrayListExtra(EXTRA_FILE_TYPES)
                val fileTypes = fileTypesList?.mapNotNull {
                    try { com.example.domain.model.FileTypeFilter.valueOf(it) } catch(e: Exception) { null }
                }?.toSet() ?: setOf(com.example.domain.model.FileTypeFilter.ALL)

                val config = ScanConfig(
                    mode = mode,
                    enableByteVerification = paranoid,
                    fileTypeFilters = fileTypes
                )

                val folderUri = uriString?.let { Uri.parse(it) }
                startForegroundScan(folderUri, config)
            }
            ACTION_CANCEL_SCAN -> {
                cancelScan()
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundScan(uri: Uri?, config: ScanConfig) {
        // Promote to Foreground Service immediately to protect scan execution
        val initialNotification = buildNotification("Initializing Scan...", 0, true)
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID, 
                initialNotification, 
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        scanJob?.cancel()
        scanJob = serviceScope.launch {
            findDuplicatesUseCase.execute(uri, config).collect { progress ->
                // Update stream flow for VM listening
                _scanProgressFlow.emit(progress)

                // Update Foreground Notification details
                val notification = when (progress) {
                    is ScanProgress.Collecting -> {
                        buildNotification("Discovering folder files and size indexes...", 0, true)
                    }
                    is ScanProgress.Phase1Complete -> {
                        buildNotification("Size sorting complete: ${progress.total} items.", 0, true)
                    }
                    is ScanProgress.PartialHashing -> {
                        val pct = if (progress.totalToHash > 0) (progress.currentProgress * 100 / progress.totalToHash) else 0
                        buildNotification("Phase 2: Partial checking (${progress.currentProgress}/${progress.totalToHash})", pct, false)
                    }
                    is ScanProgress.FullHashing -> {
                        val pct = if (progress.totalToHash > 0) (progress.currentProgress * 100 / progress.totalToHash) else 0
                        buildNotification("Phase 3: Calculating deep cryptographic hash...", pct, false)
                    }
                    is ScanProgress.Complete -> null
                    is ScanProgress.Error -> null
                    is ScanProgress.Cancelled -> null
                    else -> null
                }

                if (notification != null) {
                    val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    notificationManager.notify(NOTIFICATION_ID, notification)
                }

                if (progress is ScanProgress.Complete || progress is ScanProgress.Error || progress is ScanProgress.Cancelled) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun cancelScan() {
        scanJob?.cancel()
        serviceScope.launch {
            _scanProgressFlow.emit(ScanProgress.Cancelled)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(text: String, progressPercent: Int, indeterminate: Boolean): Notification {
        val cancelIntent = Intent(this, ScanForegroundService::class.java).apply {
            action = ACTION_CANCEL_SCAN
        }
        val pendingCancel = PendingIntent.getService(
            this, 
            0, 
            cancelIntent, 
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Return user back to MainActivity
        val appIntent = Intent(this, Class.forName("com.example.MainActivity")).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingApp = PendingIntent.getActivity(
            this, 
            0, 
            appIntent, 
            PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DeepDupe Analyzer")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setContentIntent(pendingApp)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", pendingCancel)

        if (indeterminate) {
            builder.setProgress(100, 0, true)
        } else {
            builder.setProgress(100, progressPercent, false)
        }

        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DeepDupe Background Scanner",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows real-time duplicate file search progress"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isServiceActive = false
        scanJob?.cancel()
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }
}
