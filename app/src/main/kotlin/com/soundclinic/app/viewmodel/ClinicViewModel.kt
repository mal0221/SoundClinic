package com.soundclinic.app.viewmodel

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.soundclinic.app.audio.AbAudioPlayer
import com.soundclinic.app.audio.AudioFormatRegistry
import com.soundclinic.app.audio.InAppAudioRecorder
import com.soundclinic.app.audio.PlaybackSource
import com.soundclinic.app.audio.UniversalAudioDecoder
import com.soundclinic.app.pdf.PdfBitmapRepository
import com.soundclinic.app.ui.state.AppScreen
import com.soundclinic.app.ui.state.AudioSourceSummary
import com.soundclinic.app.ui.state.ClinicUiCallbacks
import com.soundclinic.app.ui.state.ClinicUiState
import com.soundclinic.app.ui.state.FeedbackFilterState
import com.soundclinic.app.ui.state.FeedbackTab
import com.soundclinic.app.ui.state.ImportedScoreSummary
import com.soundclinic.app.ui.state.PlaybackSourceUi
import com.soundclinic.model.AnalysisProgress
import com.soundclinic.model.AnalysisStage
import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreFormat
import com.soundclinic.score.GrayscalePage
import com.soundclinic.score.ReferenceAudioSynthesizer
import com.soundclinic.score.ScoreParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Root Android [AndroidViewModel] orchestrating SoundClinic's end-to-end workflow:
 * score/PDF import, audio import & in-app WAV recording, sample-asset quick loading,
 * cancellable 5-stage analysis, PDF overlay paging, and click-free A/B playback.
 */
class ClinicViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val audioDecoder = UniversalAudioDecoder()
    private val recorder = InAppAudioRecorder(externalScope = viewModelScope)
    private val player = AbAudioPlayer(externalScope = viewModelScope)
    private val pdfRepository = PdfBitmapRepository()
    private val analysisCoordinator = AnalysisCoordinator()

    private val _uiState = MutableStateFlow(ClinicUiState())
    val uiState: StateFlow<ClinicUiState> = _uiState.asStateFlow()

    /** True when sample audio/score assets are present in a standard device sample directory. */
    val isSampleAvailable: Boolean
        get() = _uiState.value.hasSampleAssets

    private var activeAudioSource: AudioSourceRef? = null
    private var lastAnalyzedAudio16k: AudioBuffer? = null
    private var activePlaybackWindow: PlaybackWindow? = null

    private var importJob: Job? = null
    private var analysisJob: Job? = null
    private var pdfRenderJob: Job? = null
    private var playbackPrepJob: Job? = null

    init {
        observeRecorderState()
        observePlayerState()
        refreshSampleAvailability()
    }

    /**
     * Builds the complete [ClinicUiCallbacks] contract wiring activity-owned SAF/permission
     * launchers together with ViewModel state actions.
     */
    fun createUiCallbacks(
        onPickScore: () -> Unit,
        onPickPdf: () -> Unit,
        onPickAudio: () -> Unit,
        onRequestRecordPermission: () -> Unit
    ): ClinicUiCallbacks = ClinicUiCallbacks(
        onPickScore = onPickScore,
        onPickPdf = onPickPdf,
        onClearScore = ::clearScore,
        onLoadSampleAssets = ::loadDefaultSampleAssets,
        onPickAudio = onPickAudio,
        onClearAudio = ::clearAudio,
        onStartRecording = ::startRecording,
        onStopRecording = ::stopRecording,
        onRequestRecordPermission = onRequestRecordPermission,
        onToggleJustIntonation = ::setJustIntonationTolerance,
        onStartAnalysis = ::startAnalysis,
        onCancelAnalysis = ::cancelAnalysis,
        onNavigateHome = ::navigateHome,
        onSelectFeedbackTab = ::selectFeedbackTab,
        onUpdateFilter = ::updateFilter,
        onSelectMeasure = ::selectMeasure,
        onSelectIssue = ::selectIssue,
        onDismissSelection = ::dismissSelection,
        onTogglePlayPause = ::togglePlayPause,
        onSelectPlaybackSource = ::selectPlaybackSource,
        onSelectSoloPart = ::selectSoloPart,
        onSelectPdfPage = ::selectPdfPage,
        onDismissError = ::dismissError
    )

    // -------------------------------------------------------------------------
    // Score & PDF Import
    // -------------------------------------------------------------------------

    fun importScoreUri(uri: Uri) {
        viewModelScope.launch {
            importScoreUriInternal(uri)
        }
    }

    fun importPdfUri(uri: Uri) {
        viewModelScope.launch {
            importPdfUriInternal(uri)
        }
    }

    fun importScoreFile(file: File) {
        viewModelScope.launch {
            importScoreFileInternal(file)
        }
    }

    fun importPdfFile(file: File) {
        viewModelScope.launch {
            importPdfFileInternal(file)
        }
    }

    fun clearScore() {
        pdfRenderJob?.cancel()
        pdfRenderJob = null
        viewModelScope.launch {
            pdfRepository.close()
        }
        _uiState.update {
            it.copy(
                scoreDocument = null,
                scoreSummary = null,
                pdfPageBitmap = null,
                pdfCurrentPage = 0,
                pdfTotalPages = 0,
                errorMessageJa = null
            )
        }
    }

    private suspend fun importScoreUriInternal(uri: Uri) {
        val displayName = withContext(Dispatchers.IO) {
            audioDecoder.resolveDisplayName(appContext, uri)
        }
        val format = AudioFormatRegistry.detectScoreFormat(displayName)
        if (format == ScoreFormat.PDF) {
            importPdfUriInternal(uri)
            return
        }
        if (format == null) {
            showError("未対応の楽譜形式です（対応形式: .mxl / .xml / .musicxml / .mscz / .mscx / .mid / .midi / .pdf）")
            return
        }

        try {
            val scoreDoc = withContext(Dispatchers.IO) {
                val bytes = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    readBoundedBytes(stream, MAX_SCORE_BYTES)
                } ?: throw IllegalArgumentException("楽譜ファイルを開けませんでした")
                ScoreParser.parseAuto(bytes, displayName)
            }
            applyParsedScore(scoreDoc, displayName, format)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showError("楽譜の読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun importScoreFileInternal(file: File) {
        if (!file.exists() || !file.isFile) {
            showError("楽譜ファイルが見つかりません: ${file.name}")
            return
        }
        val displayName = MusicTheoryUtil.normalizeFileName(file.name)
        val format = AudioFormatRegistry.detectScoreFormat(displayName)
        if (format == ScoreFormat.PDF) {
            importPdfFileInternal(file)
            return
        }
        if (format == null) {
            showError("未対応の楽譜形式です: $displayName")
            return
        }
        if (file.length() > MAX_SCORE_BYTES) {
            showError("楽譜ファイルサイズが上限（50MB）を超えています。")
            return
        }

        try {
            val scoreDoc = withContext(Dispatchers.IO) {
                ScoreParser.parseAuto(file.readBytes(), displayName)
            }
            applyParsedScore(scoreDoc, displayName, format)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showError("楽譜の読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun applyParsedScore(
        scoreDoc: ScoreDocument,
        displayName: String,
        format: ScoreFormat
    ) {
        val hasPdf = pdfRepository.pageCount > 0
        val summary = ImportedScoreSummary(
            fileName = displayName,
            formatLabel = formatLabelFor(format),
            title = scoreDoc.title.ifBlank { displayName.substringBeforeLast('.') },
            partCount = scoreDoc.parts.size,
            measureCount = scoreDoc.measures.size,
            tempoBpm = scoreDoc.measures.firstOrNull()?.tempoBpm,
            hasPdf = hasPdf
        )
        _uiState.update {
            it.copy(
                scoreDocument = scoreDoc,
                scoreSummary = summary,
                errorMessageJa = null
            )
        }
    }

    private suspend fun importPdfUriInternal(uri: Uri) {
        try {
            val displayName = withContext(Dispatchers.IO) {
                audioDecoder.resolveDisplayName(appContext, uri)
            }
            val pageCount = pdfRepository.open(appContext, uri)
            applyOpenedPdf(displayName, pageCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showError("PDFの読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun importPdfFileInternal(file: File) {
        if (!file.exists() || !file.isFile) {
            showError("PDFファイルが見つかりません: ${file.name}")
            return
        }
        try {
            val displayName = MusicTheoryUtil.normalizeFileName(file.name)
            val pageCount = pdfRepository.openFile(file)
            applyOpenedPdf(displayName, pageCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showError("PDFの読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun applyOpenedPdf(displayName: String, pageCount: Int) {
        if (pageCount <= 0) {
            showError("PDFに有効なページが含まれていません。")
            return
        }
        _uiState.update { current ->
            val updatedSummary = current.scoreSummary?.copy(hasPdf = true)
                ?: ImportedScoreSummary(
                    fileName = displayName,
                    formatLabel = formatLabelFor(ScoreFormat.PDF),
                    title = displayName.substringBeforeLast('.'),
                    partCount = 0,
                    measureCount = 0,
                    tempoBpm = null,
                    hasPdf = true
                )
            current.copy(
                scoreSummary = updatedSummary,
                pdfCurrentPage = 0,
                pdfTotalPages = pageCount,
                pdfPageBitmap = null,
                errorMessageJa = null
            )
        }
        if (_uiState.value.screen == AppScreen.FEEDBACK) {
            selectPdfPage(0)
        }
    }

    // -------------------------------------------------------------------------
    // Audio Import & In-App Recording
    // -------------------------------------------------------------------------

    fun importAudioUri(uri: Uri) {
        viewModelScope.launch {
            importAudioUriInternal(uri)
        }
    }

    fun importAudioFile(file: File) {
        viewModelScope.launch {
            importAudioFileInternal(file)
        }
    }

    fun clearAudio() {
        player.stop()
        activePlaybackWindow = null
        activeAudioSource = null
        lastAnalyzedAudio16k = null
        _uiState.update {
            it.copy(
                audioSummary = null,
                errorMessageJa = null
            )
        }
    }

    private suspend fun importAudioUriInternal(uri: Uri) {
        val displayName = withContext(Dispatchers.IO) {
            audioDecoder.resolveDisplayName(appContext, uri)
        }
        if (!AudioFormatRegistry.isSupportedAudioFile(displayName)) {
            showError("未対応の音声形式です: $displayName（対応: .m4a / .wav / .mp3 / .flac / .ogg 等）")
            return
        }

        try {
            val durationSec = withContext(Dispatchers.IO) {
                probeUriDurationSec(uri) ?: audioDecoder.decode(appContext, uri).durationSec
            }
            activeAudioSource = AudioSourceRef.UriSource(uri, displayName)
            lastAnalyzedAudio16k = null
            _uiState.update {
                it.copy(
                    audioSummary = AudioSourceSummary(
                        fileName = displayName,
                        durationSec = durationSec,
                        isRecordedInApp = false
                    ),
                    errorMessageJa = null
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showError("音声ファイルの読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun importAudioFileInternal(file: File, isRecordedInApp: Boolean = false) {
        if (!file.exists() || !file.isFile) {
            showError("音声ファイルが見つかりません: ${file.name}")
            return
        }
        val displayName = MusicTheoryUtil.normalizeFileName(file.name)
        if (!AudioFormatRegistry.isSupportedAudioFile(displayName)) {
            showError("未対応の音声形式です: $displayName")
            return
        }

        try {
            val durationSec = withContext(Dispatchers.IO) {
                probeFileDurationSec(file) ?: audioDecoder.decodeFile(file).durationSec
            }
            activeAudioSource = AudioSourceRef.FileSource(file, displayName)
            lastAnalyzedAudio16k = null
            _uiState.update {
                it.copy(
                    audioSummary = AudioSourceSummary(
                        fileName = displayName,
                        durationSec = durationSec,
                        isRecordedInApp = isRecordedInApp
                    ),
                    errorMessageJa = null
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showError("音声ファイルの読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun updateRecordPermission(granted: Boolean) {
        _uiState.update { current ->
            current.copy(recorder = current.recorder.copy(hasPermission = granted))
        }
    }

    fun onRecordPermissionResult(granted: Boolean, startIfGranted: Boolean = true) {
        updateRecordPermission(granted)
        if (granted) {
            if (startIfGranted && !_uiState.value.recorder.isRecording) {
                startRecording()
            }
        } else {
            showError("マイク録音権限が許可されませんでした。アプリ設定からマイク権限を許可してください。")
        }
    }

    fun toggleRecording() {
        if (_uiState.value.recorder.isRecording) {
            stopRecording()
        } else {
            startRecording()
        }
    }

    fun startRecording() {
        if (_uiState.value.recorder.isRecording) return
        if (!_uiState.value.recorder.hasPermission) {
            showError("録音を開始するにはマイク権限が必要です。")
            return
        }
        player.stop()
        val outputDir = File(appContext.cacheDir, RECORDINGS_SUBDIR)
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessageJa = null) }
            recorder.start(outputDir)
        }
    }

    fun stopRecording() {
        if (!_uiState.value.recorder.isRecording) return
        viewModelScope.launch {
            val elapsedSecHint = _uiState.value.recorder.elapsedMs / 1000.0
            val recordedFile = recorder.stop()
            if (recordedFile != null && recordedFile.exists() && recordedFile.length() > 0L) {
                val displayName = MusicTheoryUtil.normalizeFileName(recordedFile.name)
                val durationSec = withContext(Dispatchers.IO) {
                    probeFileDurationSec(recordedFile)
                        ?: elapsedSecHint.takeIf { it > 0.0 }
                        ?: 0.0
                }
                activeAudioSource = AudioSourceRef.FileSource(recordedFile, displayName)
                lastAnalyzedAudio16k = null
                _uiState.update {
                    it.copy(
                        audioSummary = AudioSourceSummary(
                            fileName = displayName,
                            durationSec = durationSec,
                            isRecordedInApp = true
                        ),
                        errorMessageJa = null
                    )
                }
            } else {
                showError("録音データが短すぎるか保存に失敗しました。もう一度お試しください。")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Sample Song Quick-Loader & Automated E2E Support
    // -------------------------------------------------------------------------

    fun refreshSampleAvailability() {
        val available = findDefaultSampleDirectory() != null
        _uiState.update { it.copy(hasSampleAssets = available) }
    }

    fun loadDefaultSampleAssets() {
        val sampleDir = findDefaultSampleDirectory()
        if (sampleDir == null) {
            refreshSampleAvailability()
            showError("端末内にサンプル音源ディレクトリが見つかりません。")
            return
        }
        loadSampleFromDirectory(dir = sampleDir, scoreMode = "mxl", autoAnalyze = false)
    }

    fun loadSampleFromDirectory(
        dir: File,
        scoreMode: String = "mxl",
        autoAnalyze: Boolean = false
    ) {
        importJob?.cancel()
        importJob = viewModelScope.launch {
            if (!dir.exists() || !dir.isDirectory) {
                showError("サンプルディレクトリが見つかりません: ${dir.absolutePath}")
                return@launch
            }

            val files = withContext(Dispatchers.IO) {
                dir.listFiles()
                    ?.filter { it.isFile }
                    ?.sortedBy { MusicTheoryUtil.normalizeFileName(it.name).lowercase(Locale.ROOT) }
                    .orEmpty()
            }
            if (files.isEmpty()) {
                showError("サンプルディレクトリ内にファイルがありません: ${dir.name}")
                return@launch
            }

            val normalizedMode = scoreMode.trim().lowercase(Locale.ROOT)
            val pdfFile = files.firstOrNull { AudioFormatRegistry.extractExtension(it.name) == "pdf" }
            val audioFile = selectPreferredAudioFile(files)
            val scoreFile = selectPreferredScoreFile(files, normalizedMode)

            // Reset prior score/PDF before loading the requested mode cleanly.
            pdfRenderJob?.cancel()
            pdfRenderJob = null
            pdfRepository.close()
            _uiState.update {
                it.copy(
                    scoreDocument = null,
                    scoreSummary = null,
                    pdfPageBitmap = null,
                    pdfCurrentPage = 0,
                    pdfTotalPages = 0,
                    errorMessageJa = null
                )
            }

            when (normalizedMode) {
                "pdf" -> {
                    if (pdfFile != null) {
                        importPdfFileInternal(pdfFile)
                    } else {
                        showError("PDFサンプルファイルが見つかりません。")
                    }
                }

                "audio", "none", "audio_only" -> {
                    // Intentionally leave score & PDF cleared for pure audio-only mode.
                }

                else -> {
                    if (scoreFile != null) {
                        importScoreFileInternal(scoreFile)
                    }
                    if (pdfFile != null) {
                        importPdfFileInternal(pdfFile)
                    }
                }
            }

            if (audioFile != null) {
                importAudioFileInternal(audioFile, isRecordedInApp = false)
            } else {
                showError("対応する音声サンプルファイルが見つかりません。")
                return@launch
            }

            refreshSampleAvailability()

            if (autoAnalyze && activeAudioSource != null) {
                startAnalysis()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Settings & Analysis Execution
    // -------------------------------------------------------------------------

    fun setJustIntonationTolerance(enabled: Boolean) {
        _uiState.update { current ->
            current.copy(
                analysisConfig = current.analysisConfig.copy(justIntonationTolerance = enabled)
            )
        }
    }

    fun startAnalysis() {
        val audioSource = activeAudioSource
        if (audioSource == null) {
            showError("解析する音声ファイルを選択するか、アプリ内で録音してください。")
            return
        }
        if (_uiState.value.recorder.isRecording) {
            showError("録音を停止してから解析を開始してください。")
            return
        }

        player.stop()
        activePlaybackWindow = null
        analysisJob?.cancel()

        val scoreDoc = _uiState.value.scoreDocument
        val config = _uiState.value.analysisConfig
        val pdfPages = pdfRepository.pageCount

        _uiState.update {
            it.copy(
                screen = AppScreen.ANALYZING,
                analysisProgress = AnalysisProgress(
                    stage = AnalysisStage.SCORE_PARSING,
                    stageProgress = 0f,
                    overallProgress = 0f,
                    messageJa = "解析を準備しています..."
                ),
                errorMessageJa = null
            )
        }

        analysisJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                val outcome = analysisCoordinator.execute(
                    scoreDocument = scoreDoc,
                    pdfPageCount = pdfPages,
                    extractPdfGrayscalePages = if (pdfPages > 0) {
                        { count -> extractAllPdfGrayscalePages(count) }
                    } else {
                        null
                    },
                    decodeAudio = { decodeActiveAudio(audioSource) },
                    config = config,
                    onProgress = { progress ->
                        _uiState.update { current ->
                            if (current.screen == AppScreen.ANALYZING) {
                                current.copy(analysisProgress = progress)
                            } else {
                                current
                            }
                        }
                    }
                )

                lastAnalyzedAudio16k = outcome.audio16k
                val defaultTab = when {
                    outcome.scoreDocument != null -> FeedbackTab.SCORE_CANVAS
                    pdfRepository.pageCount > 0 -> FeedbackTab.PDF_OVERLAY
                    else -> FeedbackTab.ISSUE_LIST
                }

                _uiState.update { current ->
                    current.copy(
                        screen = AppScreen.FEEDBACK,
                        scoreDocument = outcome.scoreDocument,
                        report = outcome.report,
                        analysisProgress = null,
                        activeFeedbackTab = defaultTab,
                        filterState = FeedbackFilterState(),
                        selectedMeasureNumber = null,
                        selectedIssueId = null,
                        pdfCurrentPage = 0,
                        pdfTotalPages = pdfRepository.pageCount,
                        audioSummary = current.audioSummary?.copy(
                            durationSec = outcome.audio16k.durationSec
                        ),
                        playback = current.playback.copy(
                            isPlaying = false,
                            source = if (outcome.scoreDocument != null) {
                                current.playback.source
                            } else {
                                PlaybackSourceUi.RECORDING
                            },
                            currentSec = 0.0,
                            soloPartId = null
                        ),
                        errorMessageJa = null
                    )
                }

                if (pdfRepository.pageCount > 0) {
                    selectPdfPage(0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        screen = AppScreen.HOME,
                        analysisProgress = null,
                        errorMessageJa = "解析中にエラーが発生しました: ${e.message ?: e.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    fun cancelAnalysis() {
        analysisJob?.cancel()
        analysisJob = null
        _uiState.update {
            it.copy(
                screen = AppScreen.HOME,
                analysisProgress = null
            )
        }
    }

    fun navigateHome() {
        player.stop()
        activePlaybackWindow = null
        _uiState.update {
            it.copy(
                screen = AppScreen.HOME,
                selectedMeasureNumber = null,
                selectedIssueId = null
            )
        }
    }

    // -------------------------------------------------------------------------
    // Feedback Interaction, PDF Paging & A/B Playback
    // -------------------------------------------------------------------------

    fun selectFeedbackTab(tab: FeedbackTab) {
        _uiState.update { it.copy(activeFeedbackTab = tab) }
        if (tab == FeedbackTab.PDF_OVERLAY &&
            _uiState.value.pdfTotalPages > 0 &&
            _uiState.value.pdfPageBitmap == null
        ) {
            selectPdfPage(_uiState.value.pdfCurrentPage)
        }
    }

    fun updateFilter(filterState: FeedbackFilterState) {
        _uiState.update { it.copy(filterState = filterState) }
    }

    fun selectMeasure(measureNumber: Int) {
        player.stop()
        activePlaybackWindow = null

        val report = _uiState.value.report
        val firstIssueInMeasure = report?.issues?.firstOrNull { it.measureNumber == measureNumber }
        _uiState.update {
            it.copy(
                selectedMeasureNumber = measureNumber,
                selectedIssueId = firstIssueInMeasure?.id
            )
        }
        syncPdfPageForMeasure(measureNumber)
    }

    fun selectIssue(issue: ClinicIssue) {
        player.stop()
        activePlaybackWindow = null

        _uiState.update {
            it.copy(
                selectedMeasureNumber = issue.measureNumber,
                selectedIssueId = issue.id
            )
        }
        syncPdfPageForMeasure(issue.measureNumber)
    }

    fun dismissSelection() {
        player.stop()
        activePlaybackWindow = null
        _uiState.update {
            it.copy(
                selectedMeasureNumber = null,
                selectedIssueId = null
            )
        }
    }

    fun selectPdfPage(pageIndex: Int) {
        val totalPages = pdfRepository.pageCount
        if (totalPages <= 0) return
        val clamped = pageIndex.coerceIn(0, totalPages - 1)
        _uiState.update { it.copy(pdfCurrentPage = clamped, pdfTotalPages = totalPages) }

        pdfRenderJob?.cancel()
        pdfRenderJob = viewModelScope.launch {
            try {
                val bitmap = pdfRepository.renderPage(
                    pageIndex = clamped,
                    targetWidthPx = PDF_RENDER_TARGET_WIDTH_PX
                )
                if (isActive) {
                    _uiState.update { current ->
                        if (current.pdfCurrentPage == clamped) {
                            current.copy(pdfPageBitmap = bitmap)
                        } else {
                            current
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError("PDFページの描画に失敗しました: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun togglePlayPause() {
        if (_uiState.value.playback.isPlaying) {
            playbackPrepJob?.cancel()
            playbackPrepJob = null
            player.stop()
            return
        }
        startPlaybackForCurrentSelection()
    }

    fun selectPlaybackSource(source: PlaybackSourceUi) {
        val effectiveSource = if (source == PlaybackSourceUi.REFERENCE && _uiState.value.scoreDocument == null) {
            PlaybackSourceUi.RECORDING
        } else {
            source
        }
        _uiState.update { current ->
            current.copy(playback = current.playback.copy(source = effectiveSource))
        }
        player.switchMode(effectiveSource.toAudioSource())
    }

    fun selectSoloPart(partId: String?) {
        val wasPlaying = _uiState.value.playback.isPlaying
        _uiState.update { current ->
            current.copy(playback = current.playback.copy(soloPartId = partId))
        }
        if (wasPlaying) {
            startPlaybackForCurrentSelection()
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessageJa = null) }
    }

    override fun onCleared() {
        super.onCleared()
        importJob?.cancel()
        analysisJob?.cancel()
        pdfRenderJob?.cancel()
        playbackPrepJob?.cancel()
        recorder.release()
        player.release()
        pdfRepository.closeBlocking()
    }

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private fun observeRecorderState() {
        viewModelScope.launch {
            recorder.state.collect { recState ->
                _uiState.update { current ->
                    current.copy(
                        recorder = current.recorder.copy(
                            isRecording = recState.isRecording,
                            elapsedMs = recState.elapsedMs,
                            currentDb = recState.currentDb,
                            waveformPeaks = recState.waveformPeaks
                        ),
                        errorMessageJa = recState.errorMessage ?: current.errorMessageJa
                    )
                }
            }
        }
    }

    private fun observePlayerState() {
        viewModelScope.launch {
            player.state.collect { playState ->
                val scoreCursorSec = mapAudioCursorToScoreSec(playState.currentPositionSec)
                _uiState.update { current ->
                    current.copy(
                        playback = current.playback.copy(
                            isPlaying = playState.isPlaying,
                            source = playState.mode.toUiSource(),
                            currentSec = scoreCursorSec
                        )
                    )
                }
            }
        }
    }

    private fun mapAudioCursorToScoreSec(audioPosSec: Double): Double {
        val window = activePlaybackWindow ?: return audioPosSec.coerceAtLeast(0.0)
        val audioSpan = window.audioEndSec - window.audioStartSec
        val scoreSpan = window.scoreEndSec - window.scoreStartSec
        if (audioSpan <= 1e-6 || scoreSpan <= 1e-6) {
            return window.scoreStartSec
        }
        val frac = ((audioPosSec - window.audioStartSec) / audioSpan).coerceIn(0.0, 1.0)
        return window.scoreStartSec + frac * scoreSpan
    }

    private fun startPlaybackForCurrentSelection() {
        val state = _uiState.value
        val report = state.report ?: return
        val audio16k = lastAnalyzedAudio16k
        if (audio16k == null || audio16k.samples.isEmpty()) {
            showError("再生可能な解析済み音声データがありません。")
            return
        }

        val selectedIssue = state.selectedIssueId?.let { id ->
            report.issues.firstOrNull { it.id == id }
        }
        val effectiveMeasure = state.selectedMeasureNumber ?: selectedIssue?.measureNumber
        val scoreDoc = state.scoreDocument
        val window = analysisCoordinator.computePlaybackWindow(
            issue = selectedIssue,
            measureNumber = effectiveMeasure,
            report = report,
            score = scoreDoc,
            audioDurationSec = audio16k.durationSec
        )
        if (window.audioEndSec <= window.audioStartSec) {
            showError("再生区間が短すぎるため再生できません。")
            return
        }

        val initialSource = if (scoreDoc != null) {
            state.playback.source
        } else {
            PlaybackSourceUi.RECORDING
        }
        val soloPartId = state.playback.soloPartId

        playbackPrepJob?.cancel()
        playbackPrepJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                val referenceSamples = if (scoreDoc != null && window.scoreEndSec > window.scoreStartSec) {
                    val soloSet = soloPartId?.let { setOf(it) } ?: emptySet()
                    ReferenceAudioSynthesizer.synthesizeSnippet(
                        score = scoreDoc,
                        startSec = window.scoreStartSec,
                        endSec = window.scoreEndSec,
                        sampleRate = REFERENCE_SAMPLE_RATE,
                        soloPartIds = soloSet
                    )
                } else {
                    FloatArray(0)
                }
                if (!isActive) return@launch

                activePlaybackWindow = window
                player.playSegment(
                    recordingSamples = audio16k.samples,
                    recordingRate = audio16k.sampleRate,
                    referenceSamples = referenceSamples,
                    referenceRate = REFERENCE_SAMPLE_RATE,
                    startSec = window.audioStartSec,
                    endSec = window.audioEndSec,
                    initialMode = initialSource.toAudioSource(),
                    loop = true
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError("A/B再生の開始に失敗しました: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun syncPdfPageForMeasure(measureNumber: Int) {
        val totalPages = pdfRepository.pageCount
        if (totalPages <= 0) return
        val targetPage = _uiState.value.report
            ?.pageLayouts
            ?.firstOrNull { it.measureNumber == measureNumber }
            ?.pageIndex
            ?: return
        if (targetPage in 0 until totalPages &&
            (targetPage != _uiState.value.pdfCurrentPage || _uiState.value.pdfPageBitmap == null)
        ) {
            selectPdfPage(targetPage)
        }
    }

    private suspend fun extractAllPdfGrayscalePages(pageCount: Int): List<GrayscalePage> {
        val pages = ArrayList<GrayscalePage>(pageCount)
        for (pageIndex in 0 until pageCount) {
            val data = pdfRepository.extractGrayscaleLuma(pageIndex)
            pages.add(
                GrayscalePage(
                    pageIndex = data.pageIndex,
                    width = data.width,
                    height = data.height,
                    luma = data.luma
                )
            )
        }
        return pages
    }

    private suspend fun decodeActiveAudio(source: AudioSourceRef): AudioBuffer = when (source) {
        is AudioSourceRef.UriSource -> audioDecoder.decode(appContext, source.uri)
        is AudioSourceRef.FileSource -> audioDecoder.decodeFile(source.file)
    }

    private fun findDefaultSampleDirectory(): File? {
        val candidates = listOfNotNull(
            appContext.getExternalFilesDir(SAMPLES_DIR_NAME),
            File(SHARED_DOWNLOAD_SAMPLES_PATH)
        )
        return candidates.firstOrNull { dir ->
            dir.exists() && dir.isDirectory && hasSupportedSampleFiles(dir)
        }
    }

    private fun hasSupportedSampleFiles(dir: File): Boolean {
        val files = dir.listFiles() ?: return false
        return files.any { file ->
            file.isFile && (
                AudioFormatRegistry.isSupportedAudioFile(file.name) ||
                    AudioFormatRegistry.isSupportedScoreFile(file.name)
                )
        }
    }

    private fun selectPreferredScoreFile(files: List<File>, scoreMode: String): File? {
        val preferenceOrder = when (scoreMode) {
            "mscz", "mscx", "musescore" -> listOf("mscz", "mscx")
            "mid", "midi" -> listOf("mid", "midi")
            "mxl", "musicxml", "xml" -> listOf("mxl", "musicxml", "xml", "mscz", "mscx", "mid", "midi")
            else -> listOf("mxl", "musicxml", "xml", "mscz", "mscx", "mid", "midi")
        }
        for (ext in preferenceOrder) {
            val match = files.firstOrNull { AudioFormatRegistry.extractExtension(it.name) == ext }
            if (match != null) return match
        }
        return null
    }

    private fun selectPreferredAudioFile(files: List<File>): File? {
        val preferredExts = listOf("m4a", "wav", "mp3", "flac", "ogg", "aac")
        for (ext in preferredExts) {
            val match = files.firstOrNull { AudioFormatRegistry.extractExtension(it.name) == ext }
            if (match != null) return match
        }
        return files.firstOrNull { AudioFormatRegistry.isSupportedAudioFile(it.name) }
    }

    private fun probeUriDurationSec(uri: Uri): Double? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            ms?.takeIf { it > 0L }?.let { it / 1000.0 }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun probeFileDurationSec(file: File): Double? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            ms?.takeIf { it > 0L }?.let { it / 1000.0 }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun readBoundedBytes(inputStream: InputStream, maxBytes: Long): ByteArray {
        val buffer = ByteArray(16 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val read = inputStream.read(buffer)
            if (read < 0) break
            total += read
            require(total <= maxBytes) {
                "楽譜ファイルサイズが上限（${maxBytes / (1024 * 1024)}MB）を超えています"
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun formatLabelFor(format: ScoreFormat): String = when (format) {
        ScoreFormat.MUSIC_XML -> "MusicXML"
        ScoreFormat.MUSESCORE -> "MuseScore"
        ScoreFormat.MIDI -> "MIDI"
        ScoreFormat.PDF -> "PDF"
    }

    private fun PlaybackSourceUi.toAudioSource(): PlaybackSource = when (this) {
        PlaybackSourceUi.RECORDING -> PlaybackSource.RECORDING
        PlaybackSourceUi.REFERENCE -> PlaybackSource.REFERENCE
    }

    private fun PlaybackSource.toUiSource(): PlaybackSourceUi = when (this) {
        PlaybackSource.RECORDING -> PlaybackSourceUi.RECORDING
        PlaybackSource.REFERENCE -> PlaybackSourceUi.REFERENCE
    }

    private fun showError(messageJa: String) {
        _uiState.update { it.copy(errorMessageJa = messageJa) }
    }

    private sealed interface AudioSourceRef {
        val displayName: String

        data class UriSource(
            val uri: Uri,
            override val displayName: String
        ) : AudioSourceRef

        data class FileSource(
            val file: File,
            override val displayName: String
        ) : AudioSourceRef
    }

    companion object {
        private const val MAX_SCORE_BYTES: Long = 50L * 1024L * 1024L
        private const val PDF_RENDER_TARGET_WIDTH_PX: Int = 1080
        private const val REFERENCE_SAMPLE_RATE: Int = 22_050
        private const val RECORDINGS_SUBDIR: String = "recordings"
        private const val SAMPLES_DIR_NAME: String = "samples"
        private const val SHARED_DOWNLOAD_SAMPLES_PATH: String = "/sdcard/Download/SoundClinicSamples"
    }
}
