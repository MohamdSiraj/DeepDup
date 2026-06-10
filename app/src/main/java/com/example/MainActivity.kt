package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import com.example.core.hashing.HashEngine
import com.example.core.locale.LocaleManager
import com.example.data.cache.AppDatabase
import com.example.data.datasource.FileSystemDataSource
import com.example.domain.usecase.DeleteFilesUseCase
import com.example.domain.usecase.FindDuplicatesUseCase
import com.example.presentation.scan.ScanViewModel
import com.example.presentation.ui.MainLayout
import com.example.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: ScanViewModel

    // Activity launcher for Android 13+ Notification Permission
    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Permission result handled gracefully; service notification adapts
    }

    override fun attachBaseContext(newBase: Context) {
        val localeManager = LocaleManager(newBase)
        super.attachBaseContext(localeManager.applyLocale(newBase, localeManager.getLanguage()))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Core Dependency Assembly (Surgical Constructor Injection)
        val db = AppDatabase.getDatabase(this)
        val dataSource = FileSystemDataSource(this)
        val mediaStoreDataSource = com.example.data.datasource.MediaStoreDataSource(this)
        val hashEngine = HashEngine(this)
        val findDuplicatesUseCase = FindDuplicatesUseCase(this, dataSource, mediaStoreDataSource, hashEngine, db)
        val deleteFilesUseCase = DeleteFilesUseCase(this)

        // Instantiate ViewModel with clean custom factory
        val factory = ScanViewModel.Factory(this, findDuplicatesUseCase, deleteFilesUseCase, db)
        viewModel = ViewModelProvider(this, factory)[ScanViewModel::class.java]

        // Handle notifications authorization for Android 13+ devices
        requestNotificationsPermission()

        setContent {
            val context = LocalContext.current
            val localeManager = remember { LocaleManager(context) }
            val isArabic = localeManager.getLanguage() == "ar"
            val layoutDirection = if (isArabic) LayoutDirection.Rtl else LayoutDirection.Ltr

            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                MyApplicationTheme {
                    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                        BoxWithPadding(modifier = Modifier.padding(innerPadding)) {
                            MainLayout(viewModel = viewModel)
                        }
                    }
                }
            }
        }
    }

    private fun requestNotificationsPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

            if (!hasPermission) {
                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
fun BoxWithPadding(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Box(modifier = modifier) {
        content()
    }
}
