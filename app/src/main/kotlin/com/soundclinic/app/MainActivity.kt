package com.soundclinic.app

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.soundclinic.app.ui.SoundClinicApp
import com.soundclinic.app.ui.theme.SoundClinicTheme
import com.soundclinic.app.viewmodel.ClinicViewModel
import java.io.File

/**
 * Single-activity Jetpack Compose host for SoundClinic wiring SAF document pickers,
 * runtime `RECORD_AUDIO` permission handling, debug-only E2E launch extras,
 * and [ClinicViewModel] unidirectional state flow.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: ClinicViewModel by viewModels()

    private val scorePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermissionSafely(uri)
            viewModel.importScoreUri(uri)
        }
    }

    private val pdfPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermissionSafely(uri)
            viewModel.importPdfUri(uri)
        }
    }

    private val audioPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermissionSafely(uri)
            viewModel.importAudioUri(uri)
        }
    }

    private val recordPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onRecordPermissionResult(granted = granted, startIfGranted = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        syncRecordPermissionState()

        if (savedInstanceState == null && isAppDebuggable()) {
            handleLaunchExtras()
        }

        setContent {
            val uiState by viewModel.uiState.collectAsState()
            val callbacks = remember(viewModel) {
                viewModel.createUiCallbacks(
                    onPickScore = {
                        // Broad MIME filter because Android MIME maps often omit .mxl / .mscz.
                        scorePickerLauncher.launch(arrayOf("*/*"))
                    },
                    onPickPdf = {
                        pdfPickerLauncher.launch(arrayOf("application/pdf"))
                    },
                    onPickAudio = {
                        audioPickerLauncher.launch(arrayOf("audio/*", "application/octet-stream", "*/*"))
                    },
                    onRequestRecordPermission = {
                        if (hasRecordAudioPermission()) {
                            viewModel.updateRecordPermission(true)
                            viewModel.startRecording()
                        } else {
                            recordPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onShareReport = {
                        viewModel.exportCurrentReportForShare { exported ->
                            launchReportShareChooser(exported)
                        }
                    }
                )
            }

            SoundClinicTheme {
                SoundClinicApp(
                    state = uiState,
                    callbacks = callbacks
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncRecordPermissionState()
        viewModel.refreshSampleAvailability()
    }

    private fun isAppDebuggable(): Boolean =
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun takePersistableReadPermissionSafely(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    private fun syncRecordPermissionState() {
        viewModel.updateRecordPermission(hasRecordAudioPermission())
    }

    private fun launchReportShareChooser(exported: ClinicViewModel.ExportedClinicReport) {
        runCatching {
            val authority = "${applicationContext.packageName}.fileprovider"
            val htmlUri = FileProvider.getUriForFile(this, authority, exported.htmlFile)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/html"
                putExtra(Intent.EXTRA_SUBJECT, "SoundClinic 診断レポート: ${exported.title}")
                putExtra(Intent.EXTRA_TEXT, exported.markdownText)
                putExtra(Intent.EXTRA_STREAM, htmlUri)
                clipData = ClipData.newUri(contentResolver, "SoundClinic Report", htmlUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "診断レポートを共有")
            startActivity(chooser)
        }.onFailure { err ->
            viewModel.reportShareError(
                "共有メニューを起動できませんでした: ${err.message ?: err.javaClass.simpleName}"
            )
        }
    }

    private fun handleLaunchExtras() {
        val sampleDirPath = intent?.getStringExtra(EXTRA_SAMPLE_DIR)?.trim().orEmpty()
        if (sampleDirPath.isEmpty()) return

        val scoreMode = intent?.getStringExtra(EXTRA_SCORE_MODE)?.trim()?.ifEmpty { DEFAULT_SCORE_MODE }
            ?: DEFAULT_SCORE_MODE
        val autoAnalyze = intent?.getBooleanExtra(EXTRA_AUTO_ANALYZE, false) ?: false

        viewModel.loadSampleFromDirectory(
            dir = File(sampleDirPath),
            scoreMode = scoreMode,
            autoAnalyze = autoAnalyze
        )
    }

    companion object {
        const val EXTRA_SAMPLE_DIR: String = "sample_dir"
        const val EXTRA_SCORE_MODE: String = "score_mode"
        const val EXTRA_AUTO_ANALYZE: String = "auto_analyze"
        private const val DEFAULT_SCORE_MODE: String = "mxl"
    }
}
