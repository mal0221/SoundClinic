package com.soundclinic.app.viewmodel

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.soundclinic.app.audio.AbAudioPlayer
import com.soundclinic.app.audio.AudioFormatRegistry
import com.soundclinic.app.audio.InAppAudioRecorder
import com.soundclinic.app.audio.PitchPipeEngine
import com.soundclinic.app.audio.PlaybackSource
import com.soundclinic.app.audio.UniversalAudioDecoder
import com.soundclinic.app.data.ClinicReportExporter
import com.soundclinic.app.data.SessionHistoryRepository
import com.soundclinic.app.data.TakeComparisonEngine
import com.soundclinic.app.pdf.PdfBitmapRepository
import com.soundclinic.app.ui.components.RehearsalScoreCalculator
import com.soundclinic.app.ui.state.AppScreen
import com.soundclinic.app.ui.state.AudioSourceSummary
import com.soundclinic.app.ui.state.ClinicUiCallbacks
import com.soundclinic.app.ui.state.ClinicUiState
import com.soundclinic.app.ui.state.FeedbackFilterState
import com.soundclinic.app.ui.state.FeedbackTab
import com.soundclinic.app.ui.state.ImportedScoreSummary
import com.soundclinic.app.ui.state.PitchPipeUiState
import com.soundclinic.app.ui.state.PlaybackSourceUi
import com.soundclinic.app.ui.state.filterIssues
import com.soundclinic.app.ui.state.findAdjacentIssue
import com.soundclinic.app.ui.state.selectPreferredIssueForMeasure
import com.soundclinic.model.AnalysisConfig
import com.soundclinic.model.AnalysisProgress
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AnalysisSensitivity
import com.soundclinic.model.AnalysisStage
import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Root Android [AndroidViewModel] orchestrating SoundClinic's end-to-end workflow:
 * score/PDF import, audio import & in-app WAV recording, sample-asset quick loading,
 * cancellable 5-stage analysis, PDF overlay paging, and click-free A/B playback.
 */
class ClinicViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val audioDecoder = UniversalAudioDecoder()

    // Dedicated background IO/Default scopes prevent blocking audio read/write loops on Main.
    private val recorder = InAppAudioRecorder()
    private val player = AbAudioPlayer()
    private val pitchPipe = PitchPipeEngine()
    private val pdfRepository = PdfBitmapRepository()
    private val analysisCoordinator = AnalysisCoordinator()
    private val sessionRepository = SessionHistoryRepository(File(appContext.filesDir, SESSIONS_SUBDIR))

    private val _uiState = MutableStateFlow(ClinicUiState())
    val uiState: StateFlow<ClinicUiState> = _uiState.asStateFlow()

    /** True when sample audio/score assets are present in a standard device sample directory. */
    val isSampleAvailable: Boolean
        get() = _uiState.value.hasSampleAssets

    private val pdfOpMutex = Mutex()
    private val recorderMutex = Mutex()
    private val playbackLaunchLock = Any()
    private val isRecorderTransitioning = AtomicBoolean(false)
    private val isFinalizingRecording = AtomicBoolean(false)

    private val analysisRunId = AtomicLong(0L)
    private val playbackSessionId = AtomicLong(0L)
    private val scoreGeneration = AtomicLong(0L)
    private val audioGeneration = AtomicLong(0L)
    private val countInGeneration = AtomicLong(0L)

    @Volatile
    private var activeAudioSource: AudioSourceRef? = null

    @Volatile
    private var preDecodedAudio: Pair<AudioSourceRef, AudioBuffer>? = null

    @Volatile
    private var lastAnalyzedAudio16k: AudioBuffer? = null

    @Volatile
    private var activePlaybackWindow: PlaybackWindow? = null

    @Volatile
    private var isRangeLoopPlaybackActive: Boolean = false

    @Volatile
    private var isFullSongPlaybackActive: Boolean = false

    @Volatile
    private var fullSongHasReferenceAudio: Boolean = false

    @Volatile
    private var latestUserSelectedSource: PlaybackSourceUi = PlaybackSourceUi.RECORDING

    @Volatile
    private var lastAutoSyncedPdfMeasure: Int? = null

    private var scoreImportJob: Job? = null
    private var audioImportJob: Job? = null
    private var sampleLoadJob: Job? = null
    private var sampleRefreshJob: Job? = null
    private var analysisJob: Job? = null
    private var pdfRenderJob: Job? = null
    private var playbackPrepJob: Job? = null
    private var historyLoadJob: Job? = null
    private var sessionOpenJob: Job? = null
    private var exportJob: Job? = null
    private var countInJob: Job? = null

    init {
        observeRecorderState()
        observePlayerState()
        observePitchPipeState()
        refreshSampleAvailability()
        refreshSessionHistory()
    }

    /**
     * Builds the complete [ClinicUiCallbacks] contract wiring activity-owned SAF/permission
     * launchers together with ViewModel state actions.
     */
    fun createUiCallbacks(
        onPickScore: () -> Unit,
        onPickPdf: () -> Unit,
        onPickAudio: () -> Unit,
        onRequestRecordPermission: () -> Unit,
        onShareReport: () -> Unit = {}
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
        onToggleCountIn = ::setCountInEnabled,
        onSelectSensitivity = ::setAnalysisSensitivity,
        onToggleJustIntonation = ::setJustIntonationTolerance,
        onStartAnalysis = ::startAnalysis,
        onCancelAnalysis = ::cancelAnalysis,
        onNavigateHome = ::navigateHome,
        onSelectFeedbackTab = ::selectFeedbackTab,
        onUpdateFilter = ::updateFilter,
        onToggleIssueResolved = ::toggleIssueResolved,
        onSelectMeasure = ::selectMeasure,
        onSelectIssue = ::selectIssue,
        onDismissSelection = ::dismissSelection,
        onTogglePlayPause = ::togglePlayPause,
        onSelectPlaybackSource = ::selectPlaybackSource,
        onToggleReferencePart = ::toggleReferencePart,
        onClearReferenceParts = ::clearReferenceParts,
        onSelectPlaybackSpeed = ::selectPlaybackSpeed,
        onSetLoopRange = ::setLoopRange,
        onClearLoopRange = ::clearLoopRange,
        onToggleRangePlayback = ::toggleRangePlayback,
        onToggleFullSongPlayback = ::toggleFullSongPlayback,
        onJumpToPrevIssue = ::jumpToPrevIssue,
        onJumpToNextIssue = ::jumpToNextIssue,
        onPlayPitchPipeNote = ::playPitchPipeNote,
        onPlayOpeningChord = ::playOpeningChord,
        onStopPitchPipe = ::stopPitchPipe,
        onShareReport = onShareReport,
        onSelectPdfPage = ::selectPdfPage,
        onOpenSession = ::openSession,
        onDeleteSession = ::deleteSession,
        onDismissError = ::dismissError
    )

    // -------------------------------------------------------------------------
    // Score & PDF Import
    // -------------------------------------------------------------------------

    fun importScoreUri(uri: Uri) {
        if (isAnalysisRunning()) return
        val gen = scoreGeneration.incrementAndGet()
        scoreImportJob?.cancel()
        scoreImportJob = viewModelScope.launch {
            importScoreUriInternal(uri, gen)
        }
    }

    fun importPdfUri(uri: Uri) {
        if (isAnalysisRunning()) return
        val gen = scoreGeneration.incrementAndGet()
        scoreImportJob?.cancel()
        scoreImportJob = viewModelScope.launch {
            importPdfUriInternal(uri, gen)
        }
    }

    fun importScoreFile(file: File) {
        if (isAnalysisRunning()) return
        val gen = scoreGeneration.incrementAndGet()
        scoreImportJob?.cancel()
        scoreImportJob = viewModelScope.launch {
            importScoreFileInternal(file, gen)
        }
    }

    fun importPdfFile(file: File) {
        if (isAnalysisRunning()) return
        val gen = scoreGeneration.incrementAndGet()
        scoreImportJob?.cancel()
        scoreImportJob = viewModelScope.launch {
            importPdfFileInternal(file, gen)
        }
    }

    fun clearScore() {
        if (isAnalysisRunning()) return
        val gen = scoreGeneration.incrementAndGet()
        scoreImportJob?.cancel()
        scoreImportJob = null
        pdfRenderJob?.cancel()
        pdfRenderJob = null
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
        viewModelScope.launch {
            pdfOpMutex.withLock {
                if (gen == scoreGeneration.get()) {
                    pdfRepository.close()
                }
            }
        }
    }

    private suspend fun importScoreUriInternal(uri: Uri, expectedGen: Long): String? {
        val displayName = withContext(Dispatchers.IO) {
            audioDecoder.resolveDisplayName(appContext, uri)
        }
        if (expectedGen != scoreGeneration.get()) return null

        val format = AudioFormatRegistry.detectScoreFormat(displayName)
        if (format == ScoreFormat.PDF) {
            return importPdfUriInternal(uri, expectedGen)
        }
        if (format == null) {
            val msg = "未対応の楽譜形式です（対応形式: .mxl / .xml / .musicxml / .mscz / .mscx / .mid / .midi / .pdf）"
            showError(msg)
            return msg
        }

        return try {
            val scoreDoc = withContext(Dispatchers.IO) {
                val bytes = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    readBoundedBytes(stream, MAX_SCORE_BYTES)
                } ?: throw IllegalArgumentException("楽譜ファイルを開けませんでした")
                ScoreParser.parseAuto(bytes, displayName)
            }
            if (expectedGen != scoreGeneration.get()) return null
            applyParsedScore(scoreDoc, displayName, format)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = "楽譜の読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}"
            if (expectedGen == scoreGeneration.get()) showError(msg)
            msg
        }
    }

    private suspend fun importScoreFileInternal(file: File, expectedGen: Long): String? {
        if (!file.exists() || !file.isFile) {
            val msg = "楽譜ファイルが見つかりません: ${file.name}"
            if (expectedGen == scoreGeneration.get()) showError(msg)
            return msg
        }
        val displayName = MusicTheoryUtil.normalizeFileName(file.name)
        val format = AudioFormatRegistry.detectScoreFormat(displayName)
        if (format == ScoreFormat.PDF) {
            return importPdfFileInternal(file, expectedGen)
        }
        if (format == null) {
            val msg = "未対応の楽譜形式です: $displayName"
            if (expectedGen == scoreGeneration.get()) showError(msg)
            return msg
        }

        return try {
            val scoreDoc = withContext(Dispatchers.IO) {
                val bytes = file.inputStream().use { stream ->
                    readBoundedBytes(stream, MAX_SCORE_BYTES)
                }
                ScoreParser.parseAuto(bytes, displayName)
            }
            if (expectedGen != scoreGeneration.get()) return null
            applyParsedScore(scoreDoc, displayName, format)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = "楽譜の読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}"
            if (expectedGen == scoreGeneration.get()) showError(msg)
            msg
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

    private suspend fun importPdfUriInternal(uri: Uri, expectedGen: Long): String? {
        return try {
            val displayName = withContext(Dispatchers.IO) {
                audioDecoder.resolveDisplayName(appContext, uri)
            }
            val pageCount = pdfOpMutex.withLock {
                if (expectedGen != scoreGeneration.get()) return@withLock -1
                pdfRenderJob?.cancel()
                pdfRenderJob = null
                pdfRepository.open(appContext, uri)
            }
            if (pageCount < 0 || expectedGen != scoreGeneration.get()) return null
            applyOpenedPdf(displayName, pageCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = "PDFの読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}"
            if (expectedGen == scoreGeneration.get()) showError(msg)
            msg
        }
    }

    private suspend fun importPdfFileInternal(file: File, expectedGen: Long): String? {
        if (!file.exists() || !file.isFile) {
            val msg = "PDFファイルが見つかりません: ${file.name}"
            if (expectedGen == scoreGeneration.get()) showError(msg)
            return msg
        }
        return try {
            val displayName = MusicTheoryUtil.normalizeFileName(file.name)
            val pageCount = pdfOpMutex.withLock {
                if (expectedGen != scoreGeneration.get()) return@withLock -1
                pdfRenderJob?.cancel()
                pdfRenderJob = null
                pdfRepository.openFile(file)
            }
            if (pageCount < 0 || expectedGen != scoreGeneration.get()) return null
            applyOpenedPdf(displayName, pageCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = "PDFの読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}"
            if (expectedGen == scoreGeneration.get()) showError(msg)
            msg
        }
    }

    private fun applyOpenedPdf(displayName: String, pageCount: Int): String? {
        pdfRenderJob?.cancel()
        pdfRenderJob = null
        if (pageCount <= 0) {
            val msg = "PDFに有効なページが含まれていません。"
            showError(msg)
            return msg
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
        return null
    }

    // -------------------------------------------------------------------------
    // Audio Import & In-App Recording
    // -------------------------------------------------------------------------

    fun importAudioUri(uri: Uri) {
        if (isAnalysisRunning()) return
        val gen = audioGeneration.incrementAndGet()
        audioImportJob?.cancel()
        audioImportJob = viewModelScope.launch {
            importAudioUriInternal(uri, gen)
        }
    }

    fun importAudioFile(file: File) {
        if (isAnalysisRunning()) return
        val gen = audioGeneration.incrementAndGet()
        audioImportJob?.cancel()
        audioImportJob = viewModelScope.launch {
            importAudioFileInternal(file, isRecordedInApp = false, expectedGen = gen)
        }
    }

    fun clearAudio() {
        if (isAnalysisRunning()) return
        audioGeneration.incrementAndGet()
        audioImportJob?.cancel()
        audioImportJob = null
        stopAndResetPlayback()
        activeAudioSource = null
        preDecodedAudio = null
        lastAnalyzedAudio16k = null
        _uiState.update {
            it.copy(
                audioSummary = null,
                errorMessageJa = null
            )
        }
    }

    private suspend fun importAudioUriInternal(uri: Uri, expectedGen: Long): String? {
        val displayName = withContext(Dispatchers.IO) {
            audioDecoder.resolveDisplayName(appContext, uri)
        }
        if (expectedGen != audioGeneration.get()) return null

        val hasSupportedExt = AudioFormatRegistry.isSupportedAudioFile(displayName)
        val hasSupportedMime = if (!hasSupportedExt) {
            val mime = runCatching { appContext.contentResolver.getType(uri) }.getOrNull()
            isSupportedAudioMime(mime)
        } else {
            true
        }
        if (!hasSupportedExt && !hasSupportedMime) {
            val msg = "未対応の音声形式です: $displayName（対応: .m4a / .wav / .mp3 / .flac / .ogg 等）"
            showError(msg)
            return msg
        }

        return try {
            val sourceRef = AudioSourceRef.UriSource(uri, displayName)
            var fallbackDecoded: AudioBuffer? = null
            val durationSec = withContext(Dispatchers.IO) {
                probeUriDurationSec(uri) ?: run {
                    val decoded = audioDecoder.decode(appContext, uri)
                    fallbackDecoded = decoded
                    decoded.durationSec
                }
            }
            if (expectedGen != audioGeneration.get()) return null

            stopAndResetPlayback()
            activeAudioSource = sourceRef
            preDecodedAudio = fallbackDecoded?.let { sourceRef to it }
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
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = "音声ファイルの読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}"
            if (expectedGen == audioGeneration.get()) showError(msg)
            msg
        }
    }

    private suspend fun importAudioFileInternal(
        file: File,
        isRecordedInApp: Boolean,
        expectedGen: Long,
        clearExistingError: Boolean = true
    ): String? {
        if (!file.exists() || !file.isFile) {
            val msg = "音声ファイルが見つかりません: ${file.name}"
            if (expectedGen == audioGeneration.get()) showError(msg)
            return msg
        }
        val displayName = MusicTheoryUtil.normalizeFileName(file.name)
        if (!AudioFormatRegistry.isSupportedAudioFile(displayName)) {
            val msg = "未対応の音声形式です: $displayName"
            if (expectedGen == audioGeneration.get()) showError(msg)
            return msg
        }

        return try {
            val sourceRef = AudioSourceRef.FileSource(file, displayName)
            var fallbackDecoded: AudioBuffer? = null
            val durationSec = withContext(Dispatchers.IO) {
                probeFileDurationSec(file) ?: run {
                    val decoded = audioDecoder.decodeFile(file)
                    fallbackDecoded = decoded
                    decoded.durationSec
                }
            }
            if (expectedGen != audioGeneration.get()) return null

            stopAndResetPlayback()
            activeAudioSource = sourceRef
            preDecodedAudio = fallbackDecoded?.let { sourceRef to it }
            lastAnalyzedAudio16k = null
            _uiState.update { current ->
                current.copy(
                    audioSummary = AudioSourceSummary(
                        fileName = displayName,
                        durationSec = durationSec,
                        isRecordedInApp = isRecordedInApp
                    ),
                    errorMessageJa = if (clearExistingError) null else current.errorMessageJa
                )
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = "音声ファイルの読み込みに失敗しました: ${e.message ?: e.javaClass.simpleName}"
            if (expectedGen == audioGeneration.get()) showError(msg)
            msg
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
        if (countInJob?.isActive == true) {
            cancelCountIn()
            return
        }
        if (_uiState.value.recorder.isRecording) {
            stopRecording()
        } else {
            startRecording()
        }
    }

    fun startRecording() {
        if (isAnalysisRunning()) return
        if (countInJob?.isActive == true) {
            cancelCountIn()
            return
        }
        if (_uiState.value.recorder.isRecording || isRecorderTransitioning.get()) return
        if (!_uiState.value.recorder.hasPermission) {
            showError("録音を開始するにはマイク権限が必要です。")
            return
        }
        if (_uiState.value.countInEnabled) {
            startCountInThenRecord()
        } else {
            beginRecordingImmediately()
        }
    }

    private fun startCountInThenRecord() {
        val gen = countInGeneration.incrementAndGet()
        countInJob?.cancel()
        pitchPipe.stop()
        stopAndResetPlayback()
        _uiState.update { it.copy(errorMessageJa = null, countInBeat = 1) }
        val targetBpm = _uiState.value.scoreDocument?.measures?.firstOrNull()?.tempoBpm
            ?: PitchPipeEngine.DEFAULT_BPM
        val job = viewModelScope.launch {
            var completed = false
            try {
                completed = pitchPipe.playCountIn(
                    bpm = targetBpm,
                    beats = COUNT_IN_BEATS
                ) { beat ->
                    if (gen == countInGeneration.get()) {
                        _uiState.update { it.copy(countInBeat = beat) }
                    }
                }
            } finally {
                if (gen == countInGeneration.get()) {
                    _uiState.update { it.copy(countInBeat = null) }
                }
            }
            if (completed && isActive && gen == countInGeneration.get() && !isAnalysisRunning()) {
                beginRecordingImmediately(expectedCountInGen = gen)
            }
        }
        countInJob = job
        job.invokeOnCompletion {
            if (countInJob === job) {
                countInJob = null
            }
        }
    }

    private fun beginRecordingImmediately(expectedCountInGen: Long? = null) {
        if ((expectedCountInGen != null && expectedCountInGen != countInGeneration.get()) || isAnalysisRunning()) {
            return
        }
        if (_uiState.value.recorder.isRecording || isRecorderTransitioning.get()) return
        if (!_uiState.value.recorder.hasPermission) {
            showError("録音を開始するにはマイク権限が必要です。")
            return
        }
        pitchPipe.stop()
        stopAndResetPlayback()
        val outputDir = File(appContext.cacheDir, RECORDINGS_SUBDIR)
        viewModelScope.launch {
            recorderMutex.withLock {
                if ((expectedCountInGen != null && expectedCountInGen != countInGeneration.get()) ||
                    isAnalysisRunning() ||
                    !_uiState.value.recorder.hasPermission ||
                    recorder.state.value.isRecording
                ) {
                    return@withLock
                }
                isRecorderTransitioning.set(true)
                try {
                    _uiState.update { it.copy(errorMessageJa = null) }
                    recorder.start(outputDir)
                } finally {
                    isRecorderTransitioning.set(false)
                }
            }
        }
    }

    private fun cancelCountIn() {
        countInGeneration.incrementAndGet()
        val job = countInJob
        countInJob = null
        if (job != null) {
            job.cancel()
            pitchPipe.stop()
        }
        if (_uiState.value.countInBeat != null) {
            _uiState.update { it.copy(countInBeat = null) }
        }
    }

    fun stopRecording() {
        if (countInJob?.isActive == true) {
            cancelCountIn()
            return
        }
        if (!recorder.state.value.isRecording && !_uiState.value.recorder.isRecording) return
        viewModelScope.launch {
            recorderMutex.withLock {
                if (!recorder.state.value.isRecording) return@withLock
                isRecorderTransitioning.set(true)
                isFinalizingRecording.set(true)
                try {
                    val elapsedSecHint = _uiState.value.recorder.elapsedMs / 1000.0
                    val recordedFile = recorder.stop()
                    if (recordedFile != null && recordedFile.exists() && recordedFile.length() > 0L) {
                        val gen = audioGeneration.incrementAndGet()
                        val displayName = MusicTheoryUtil.normalizeFileName(recordedFile.name)
                        val durationSec = withContext(Dispatchers.IO) {
                            probeFileDurationSec(recordedFile)
                                ?: elapsedSecHint.takeIf { it > 0.0 }
                                ?: 0.0
                        }
                        if (gen == audioGeneration.get()) {
                            val sourceRef = AudioSourceRef.FileSource(recordedFile, displayName)
                            activeAudioSource = sourceRef
                            preDecodedAudio = null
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
                        }
                    } else {
                        showError("録音データが短すぎるか保存に失敗しました。もう一度お試しください。")
                    }
                } finally {
                    isFinalizingRecording.set(false)
                    isRecorderTransitioning.set(false)
                    // Sync recording flag immediately after WAV registration completes.
                    val actualRecording = recorder.state.value.isRecording
                    _uiState.update { current ->
                        current.copy(recorder = current.recorder.copy(isRecording = actualRecording))
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Sample Song Quick-Loader & Automated E2E Support
    // -------------------------------------------------------------------------

    fun refreshSampleAvailability() {
        sampleRefreshJob?.cancel()
        sampleRefreshJob = viewModelScope.launch {
            val available = withContext(Dispatchers.IO) {
                findDefaultSampleDirectory() != null
            }
            _uiState.update { it.copy(hasSampleAssets = available) }
        }
    }

    fun loadDefaultSampleAssets() {
        if (isAnalysisRunning()) return
        sampleLoadJob?.cancel()
        sampleLoadJob = viewModelScope.launch {
            val sampleDir = withContext(Dispatchers.IO) {
                findDefaultSampleDirectory()
            }
            if (sampleDir == null) {
                _uiState.update { it.copy(hasSampleAssets = false) }
                showError("端末内にサンプル音源ディレクトリが見つかりません。")
                return@launch
            }
            loadSampleFromDirectoryInternal(dir = sampleDir, scoreMode = "mxl", autoAnalyze = false)
        }
    }

    fun loadSampleFromDirectory(
        dir: File,
        scoreMode: String = "mxl",
        autoAnalyze: Boolean = false
    ) {
        if (isAnalysisRunning()) return
        sampleLoadJob?.cancel()
        sampleLoadJob = viewModelScope.launch {
            loadSampleFromDirectoryInternal(dir = dir, scoreMode = scoreMode, autoAnalyze = autoAnalyze)
        }
    }

    private suspend fun loadSampleFromDirectoryInternal(
        dir: File,
        scoreMode: String,
        autoAnalyze: Boolean
    ) {
        val validatedDir = withContext(Dispatchers.IO) {
            validateAllowedSampleDirectory(dir)
        }
        if (validatedDir == null) {
            showError("許可されたサンプルディレクトリが見つかりません。")
            return
        }

        val files = withContext(Dispatchers.IO) {
            validatedDir.listFiles()
                ?.filter { it.isFile }
                ?.sortedBy { MusicTheoryUtil.normalizeFileName(it.name).lowercase(Locale.ROOT) }
                .orEmpty()
        }
        if (files.isEmpty()) {
            showError("サンプルディレクトリ内にファイルがありません。")
            return
        }

        val normalizedMode = scoreMode.trim().lowercase(Locale.ROOT)
        val pdfFile = files.firstOrNull { AudioFormatRegistry.extractExtension(it.name) == "pdf" }
        val audioFile = selectPreferredAudioFile(files)
        val scoreFile = selectPreferredScoreFile(files, normalizedMode)

        // Cancel in-flight imports and reset both score/PDF and audio state atomically.
        scoreImportJob?.cancel()
        scoreImportJob = null
        audioImportJob?.cancel()
        audioImportJob = null
        stopAndResetPlayback()

        val sGen = scoreGeneration.incrementAndGet()
        val aGen = audioGeneration.incrementAndGet()
        activeAudioSource = null
        preDecodedAudio = null
        lastAnalyzedAudio16k = null

        pdfOpMutex.withLock {
            pdfRenderJob?.cancel()
            pdfRenderJob = null
            pdfRepository.close()
        }

        _uiState.update {
            it.copy(
                scoreDocument = null,
                scoreSummary = null,
                audioSummary = null,
                pdfPageBitmap = null,
                pdfCurrentPage = 0,
                pdfTotalPages = 0,
                errorMessageJa = null
            )
        }

        val loadErrors = ArrayList<String>()

        when (normalizedMode) {
            "pdf" -> {
                if (pdfFile != null) {
                    importPdfFileInternal(pdfFile, sGen)?.let { loadErrors.add(it) }
                } else {
                    loadErrors.add("PDFサンプルファイルが見つかりません。")
                }
            }

            "audio", "none", "audio_only" -> {
                // Intentionally leave score & PDF cleared for pure audio-only mode.
            }

            else -> {
                if (scoreFile != null) {
                    importScoreFileInternal(scoreFile, sGen)?.let { loadErrors.add(it) }
                }
                if (pdfFile != null) {
                    importPdfFileInternal(pdfFile, sGen)?.let { loadErrors.add(it) }
                }
            }
        }

        if (audioFile != null) {
            importAudioFileInternal(
                file = audioFile,
                isRecordedInApp = false,
                expectedGen = aGen,
                clearExistingError = false
            )?.let { loadErrors.add(it) }
        } else {
            loadErrors.add("対応する音声サンプルファイルが見つかりません。")
        }

        if (loadErrors.isNotEmpty()) {
            showError(loadErrors.joinToString(" / "))
        }

        refreshSampleAvailability()

        if (autoAnalyze && activeAudioSource != null && loadErrors.isEmpty()) {
            startAnalysisInternal(fromSampleLoader = true)
        }
    }

    // -------------------------------------------------------------------------
    // Settings & Analysis Execution
    // -------------------------------------------------------------------------

    fun setAnalysisSensitivity(sensitivity: AnalysisSensitivity) {
        _uiState.update { current ->
            current.copy(
                analysisSensitivity = sensitivity,
                analysisConfig = AnalysisConfig.fromSensitivity(
                    sensitivity = sensitivity,
                    justIntonationTolerance = current.analysisConfig.justIntonationTolerance
                )
            )
        }
    }

    fun setCountInEnabled(enabled: Boolean) {
        _uiState.update { it.copy(countInEnabled = enabled) }
    }

    fun setJustIntonationTolerance(enabled: Boolean) {
        _uiState.update { current ->
            current.copy(
                analysisConfig = current.analysisConfig.copy(justIntonationTolerance = enabled)
            )
        }
    }

    fun startAnalysis() {
        startAnalysisInternal(fromSampleLoader = false)
    }

    private fun startAnalysisInternal(fromSampleLoader: Boolean) {
        // Guard against double-taps, in-flight imports/sample loads, and active recording.
        if (analysisJob?.isActive == true) return
        if (scoreImportJob?.isActive == true ||
            audioImportJob?.isActive == true ||
            (!fromSampleLoader && sampleLoadJob?.isActive == true)
        ) {
            return
        }
        if (countInJob?.isActive == true) {
            cancelCountIn()
            showError("カウントイン中は解析を開始できません。カウントインをキャンセルしました。")
            return
        }
        if (_uiState.value.recorder.isRecording ||
            recorder.state.value.isRecording ||
            isRecorderTransitioning.get() ||
            isFinalizingRecording.get()
        ) {
            showError("録音を停止して保存が完了してから解析を開始してください。")
            return
        }
        val audioSource = activeAudioSource
        if (audioSource == null) {
            showError("解析する音声ファイルを選択するか、アプリ内で録音してください。")
            return
        }

        sessionOpenJob?.cancel()
        sessionOpenJob = null
        pitchPipe.stop()
        stopAndResetPlayback()
        lastAutoSyncedPdfMeasure = null
        val runId = analysisRunId.incrementAndGet()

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
                        if (runId == analysisRunId.get()) {
                            _uiState.update { current ->
                                if (current.screen == AppScreen.ANALYZING) {
                                    current.copy(analysisProgress = progress)
                                } else {
                                    current
                                }
                            }
                        }
                    }
                )

                coroutineContext.ensureActive()
                if (runId != analysisRunId.get()) return@launch

                lastAnalyzedAudio16k = outcome.audio16k
                val latestPdfCount = pdfRepository.pageCount
                val defaultTab = when {
                    outcome.scoreDocument != null -> FeedbackTab.SCORE_CANVAS
                    latestPdfCount > 0 -> FeedbackTab.PDF_OVERLAY
                    else -> FeedbackTab.ISSUE_LIST
                }

                val healthScore = RehearsalScoreCalculator.compute(outcome.report).overallScore
                val priorHistory = runCatching { sessionRepository.listSummaries() }
                    .getOrElse { _uiState.value.sessionHistory }
                val takeComparison = TakeComparisonEngine.compare(
                    currentReport = outcome.report,
                    currentHealthScore = healthScore,
                    history = priorHistory
                )
                val updatedHistory = runCatching {
                    sessionRepository.saveSessionAndList(
                        report = outcome.report,
                        healthScore = healthScore
                    )
                }.getOrElse { priorHistory }

                coroutineContext.ensureActive()
                if (runId != analysisRunId.get()) return@launch

                if (outcome.scoreDocument == null) {
                    latestUserSelectedSource = PlaybackSourceUi.RECORDING
                }
                _uiState.update { current ->
                    current.copy(
                        screen = AppScreen.FEEDBACK,
                        scoreDocument = outcome.scoreDocument,
                        report = outcome.report,
                        analysisProgress = null,
                        activeFeedbackTab = defaultTab,
                        filterState = FeedbackFilterState(),
                        resolvedIssueIds = emptySet(),
                        selectedMeasureNumber = null,
                        selectedIssueId = null,
                        pdfCurrentPage = 0,
                        pdfTotalPages = latestPdfCount,
                        sessionHistory = updatedHistory,
                        takeComparison = takeComparison,
                        isArchivedReport = false,
                        audioSummary = current.audioSummary?.copy(
                            durationSec = outcome.audio16k.durationSec
                        ),
                        playback = current.playback.copy(
                            isPlaying = false,
                            isRangeLoopActive = false,
                            isFullSongPlaybackActive = false,
                            source = if (outcome.scoreDocument != null) {
                                current.playback.source
                            } else {
                                PlaybackSourceUi.RECORDING
                            },
                            currentSec = 0.0,
                            selectedPartIds = emptySet(),
                            loopStartMeasure = null,
                            loopEndMeasure = null,
                            currentScorePlayheadSec = null,
                            currentPlayingMeasure = null
                        ),
                        errorMessageJa = null
                    )
                }

                if (latestPdfCount > 0) {
                    selectPdfPage(0)
                }
                logAnalysisSummary(outcome.report)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                runCatching { Log.e(TAG, "Analysis failed", e) }
                if (runId == analysisRunId.get()) {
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
    }

    fun cancelAnalysis() {
        analysisRunId.incrementAndGet()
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
        cancelCountIn()
        sessionOpenJob?.cancel()
        sessionOpenJob = null
        exportJob?.cancel()
        exportJob = null
        stopAndResetPlayback()
        _uiState.update {
            it.copy(
                screen = AppScreen.HOME,
                selectedMeasureNumber = null,
                selectedIssueId = null,
                errorMessageJa = null
            )
        }
    }

    // -------------------------------------------------------------------------
    // Pitch Pipe & Opening-Chord Sounder
    // -------------------------------------------------------------------------

    fun playPitchPipeNote(midiPitch: Int) {
        if (midiPitch !in 0..127) return
        if (countInJob?.isActive == true) return
        stopAndResetPlayback()
        pitchPipe.playNote(midiPitch)
    }

    fun playOpeningChord() {
        if (countInJob?.isActive == true) return
        val scoreDoc = _uiState.value.scoreDocument
        if (scoreDoc == null) {
            showError("曲頭和音を鳴らすには楽譜を読み込んでください。")
            return
        }
        val chordPitches = PitchPipeEngine.extractOpeningChordPitches(scoreDoc)
        if (chordPitches.isEmpty()) {
            showError("楽譜から曲頭の和音を抽出できませんでした。")
            return
        }
        stopAndResetPlayback()
        pitchPipe.playChord(chordPitches)
    }

    fun stopPitchPipe() {
        pitchPipe.stop()
    }

    // -------------------------------------------------------------------------
    // Shareable Report Export
    // -------------------------------------------------------------------------

    data class ExportedClinicReport(
        val title: String,
        val markdownText: String,
        val htmlFile: File
    )

    fun exportCurrentReportForShare(onReady: (ExportedClinicReport) -> Unit) {
        val state = _uiState.value
        val report = state.report
        if (report == null) {
            showError("共有できる診断レポートがありません。")
            return
        }
        val effectiveScore = if (state.isArchivedReport) null else state.scoreDocument
        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            try {
                val exported = withContext(Dispatchers.IO) {
                    val nowMs = System.currentTimeMillis()
                    val healthScore = RehearsalScoreCalculator.compute(report)
                    val markdownText = ClinicReportExporter.toMarkdown(
                        report = report,
                        score = effectiveScore,
                        healthScore = healthScore,
                        exportedAtEpochMs = nowMs
                    )
                    val htmlText = ClinicReportExporter.toSwissHtml(
                        report = report,
                        score = effectiveScore,
                        healthScore = healthScore,
                        exportedAtEpochMs = nowMs
                    )
                    val exportDir = File(appContext.cacheDir, EXPORTS_SUBDIR)
                    if (!exportDir.exists()) {
                        exportDir.mkdirs()
                    }
                    val baseName = ClinicReportExporter.buildSafeExportBaseName(report)
                    val htmlFile = File(exportDir, "$baseName.html")
                    htmlFile.writeText(htmlText, Charsets.UTF_8)
                    val displayTitle = report.scoreTitle.ifBlank {
                        effectiveScore?.title?.ifBlank { null }
                            ?: report.audioFileName.ifBlank { "診断レポート" }
                    }
                    ExportedClinicReport(
                        title = displayTitle,
                        markdownText = markdownText,
                        htmlFile = htmlFile
                    )
                }
                coroutineContext.ensureActive()
                onReady(exported)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (coroutineContext.isActive) {
                    showError("診断レポートの出力に失敗しました: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    fun reportShareError(messageJa: String) {
        showError(messageJa)
    }

    // -------------------------------------------------------------------------
    // Practice Session History
    // -------------------------------------------------------------------------

    fun refreshSessionHistory() {
        historyLoadJob?.cancel()
        historyLoadJob = viewModelScope.launch {
            val summaries = runCatching { sessionRepository.listSummaries() }.getOrDefault(emptyList())
            _uiState.update { it.copy(sessionHistory = summaries) }
        }
    }

    fun openSession(sessionId: String) {
        if (isAnalysisRunning()) return
        sessionOpenJob?.cancel()
        sessionOpenJob = viewModelScope.launch {
            val loadedReport = runCatching { sessionRepository.loadReport(sessionId) }.getOrNull()
            coroutineContext.ensureActive()
            if (isAnalysisRunning()) return@launch
            if (loadedReport == null) {
                showError("保存された診断レポートを読み込めませんでした。")
                return@launch
            }
            val summaries = runCatching { sessionRepository.listSummaries() }
                .getOrElse { _uiState.value.sessionHistory }
            coroutineContext.ensureActive()
            if (isAnalysisRunning()) return@launch
            val openedSummary = summaries.firstOrNull { it.id == sessionId }
            val healthScore = RehearsalScoreCalculator.compute(loadedReport).overallScore
            val comparison = TakeComparisonEngine.compare(
                currentReport = loadedReport,
                currentHealthScore = healthScore,
                history = summaries,
                beforeEpochMs = openedSummary?.savedAtEpochMs
            )
            val initialTab = if (loadedReport.measureDiagnostics.isNotEmpty()) {
                FeedbackTab.ANALYTICS
            } else {
                FeedbackTab.ISSUE_LIST
            }

            coroutineContext.ensureActive()
            if (isAnalysisRunning()) return@launch
            stopAndResetPlayback()
            _uiState.update { current ->
                current.copy(
                    screen = AppScreen.FEEDBACK,
                    report = loadedReport,
                    isArchivedReport = true,
                    takeComparison = comparison,
                    sessionHistory = summaries,
                    activeFeedbackTab = initialTab,
                    filterState = FeedbackFilterState(),
                    resolvedIssueIds = emptySet(),
                    selectedMeasureNumber = null,
                    selectedIssueId = null,
                    playback = current.playback.copy(
                        isPlaying = false,
                        isRangeLoopActive = false,
                        isFullSongPlaybackActive = false,
                        currentSec = 0.0,
                        selectedPartIds = emptySet(),
                        loopStartMeasure = null,
                        loopEndMeasure = null,
                        currentScorePlayheadSec = null,
                        currentPlayingMeasure = null
                    ),
                    errorMessageJa = null
                )
            }
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            val updated = runCatching {
                sessionRepository.deleteSessionAndList(sessionId)
            }.getOrElse {
                _uiState.value.sessionHistory.filter { it.id != sessionId }
            }
            _uiState.update { it.copy(sessionHistory = updated) }
        }
    }

    // -------------------------------------------------------------------------
    // Feedback Interaction, PDF Paging & A/B Playback
    // -------------------------------------------------------------------------

    fun selectFeedbackTab(tab: FeedbackTab) {
        if (tab == FeedbackTab.PDF_OVERLAY) {
            lastAutoSyncedPdfMeasure = null
        }
        _uiState.update { it.copy(activeFeedbackTab = tab) }
        if (tab == FeedbackTab.PDF_OVERLAY &&
            !_uiState.value.isArchivedReport &&
            _uiState.value.pdfTotalPages > 0 &&
            _uiState.value.pdfPageBitmap == null
        ) {
            selectPdfPage(_uiState.value.pdfCurrentPage)
        }
    }

    fun updateFilter(filterState: FeedbackFilterState) {
        _uiState.update { it.copy(filterState = filterState) }
    }

    fun toggleIssueResolved(issueId: String) {
        if (issueId.isBlank()) return
        _uiState.update { current ->
            val nextResolved = if (issueId in current.resolvedIssueIds) {
                current.resolvedIssueIds - issueId
            } else {
                current.resolvedIssueIds + issueId
            }
            current.copy(resolvedIssueIds = nextResolved)
        }
    }

    fun selectMeasure(measureNumber: Int) {
        stopAndResetPlayback()

        _uiState.update { current ->
            val issues = current.report?.issues.orEmpty()
            val firstIssueInMeasure = selectPreferredIssueForMeasure(
                issues = issues,
                measureNumber = measureNumber,
                filterState = current.filterState,
                resolvedIssueIds = current.resolvedIssueIds
            )
            current.copy(
                selectedMeasureNumber = measureNumber,
                selectedIssueId = firstIssueInMeasure?.id
            )
        }
        syncPdfPageForMeasure(measureNumber)
    }

    fun selectIssue(issue: ClinicIssue) {
        stopAndResetPlayback()

        _uiState.update {
            it.copy(
                selectedMeasureNumber = issue.measureNumber,
                selectedIssueId = issue.id
            )
        }
        syncPdfPageForMeasure(issue.measureNumber)
    }

    fun jumpToPrevIssue() {
        jumpToAdjacentIssue(forward = false)
    }

    fun jumpToNextIssue() {
        jumpToAdjacentIssue(forward = true)
    }

    private fun jumpToAdjacentIssue(forward: Boolean) {
        val state = _uiState.value
        val report = state.report ?: return
        val visibleIssues = filterIssues(
            issues = report.issues,
            filterState = state.filterState,
            resolvedIssueIds = state.resolvedIssueIds
        )
        val target = findAdjacentIssue(
            visibleIssues = visibleIssues,
            currentIssueId = state.selectedIssueId,
            currentMeasureNumber = state.selectedMeasureNumber,
            forward = forward
        ) ?: return
        selectIssue(target)
    }

    fun dismissSelection() {
        stopAndResetPlayback()
        _uiState.update {
            it.copy(
                selectedMeasureNumber = null,
                selectedIssueId = null
            )
        }
    }

    fun selectPdfPage(pageIndex: Int) {
        if (_uiState.value.isArchivedReport) return
        val totalPages = pdfRepository.pageCount
        if (totalPages <= 0) return
        val clamped = pageIndex.coerceIn(0, totalPages - 1)
        val currentState = _uiState.value
        if (clamped == currentState.pdfCurrentPage &&
            (currentState.pdfPageBitmap != null || pdfRenderJob?.isActive == true)
        ) {
            return
        }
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
        if (_uiState.value.playback.isPlaying || playbackPrepJob?.isActive == true) {
            stopAndResetPlayback()
            return
        }
        startPlaybackForCurrentSelection()
    }

    fun setLoopRange(startMeasure: Int, endMeasure: Int) {
        val state = _uiState.value
        val maxMeasure = resolveMaxMeasure(state)
        val lo = minOf(startMeasure, endMeasure).coerceIn(1, maxMeasure)
        val rawHi = maxOf(startMeasure, endMeasure).coerceIn(1, maxMeasure)
        val hi = minOf(rawHi, lo + AnalysisCoordinator.MAX_LOOP_RANGE_MEASURES - 1).coerceAtMost(maxMeasure)

        val wasRangePlaying = isRangeLoopPlaybackActive &&
            (state.playback.isPlaying || playbackPrepJob?.isActive == true)

        _uiState.update { current ->
            current.copy(
                playback = current.playback.copy(
                    loopStartMeasure = lo,
                    loopEndMeasure = hi
                )
            )
        }

        if (wasRangePlaying) {
            startRangePlayback(lo, hi)
        }
    }

    fun clearLoopRange() {
        if (isRangeLoopPlaybackActive) {
            stopAndResetPlayback()
        }
        _uiState.update { current ->
            current.copy(
                playback = current.playback.copy(
                    loopStartMeasure = null,
                    loopEndMeasure = null
                )
            )
        }
    }

    fun toggleRangePlayback() {
        val state = _uiState.value
        if (state.isArchivedReport) return

        val isActiveNow = state.playback.isPlaying || playbackPrepJob?.isActive == true
        if (isActiveNow && isRangeLoopPlaybackActive) {
            stopAndResetPlayback()
            return
        }

        val maxMeasure = resolveMaxMeasure(state)
        val lo: Int
        val hi: Int
        if (state.playback.loopStartMeasure != null && state.playback.loopEndMeasure != null) {
            val rawLo = minOf(state.playback.loopStartMeasure, state.playback.loopEndMeasure).coerceIn(1, maxMeasure)
            val rawHi = maxOf(state.playback.loopStartMeasure, state.playback.loopEndMeasure).coerceIn(1, maxMeasure)
            lo = rawLo
            hi = minOf(rawHi, rawLo + AnalysisCoordinator.MAX_LOOP_RANGE_MEASURES - 1).coerceAtMost(maxMeasure)
        } else {
            val anchor = (state.selectedMeasureNumber ?: 1).coerceIn(1, maxMeasure)
            lo = anchor
            hi = (anchor + DEFAULT_LOOP_SPAN_MEASURES - 1).coerceAtMost(maxMeasure)
            _uiState.update { current ->
                current.copy(
                    playback = current.playback.copy(
                        loopStartMeasure = lo,
                        loopEndMeasure = hi
                    )
                )
            }
        }
        startRangePlayback(lo, hi)
    }

    fun toggleFullSongPlayback() {
        val state = _uiState.value
        if (state.isArchivedReport) return

        val isActiveNow = state.playback.isPlaying || playbackPrepJob?.isActive == true
        if (isActiveNow) {
            val stoppedMeasure = state.playback.currentPlayingMeasure
            stopAndResetPlayback()
            if (stoppedMeasure != null) {
                selectMeasure(stoppedMeasure)
            }
            return
        }

        val maxMeasure = resolveMaxMeasure(state)
        val startMeasure = (state.selectedMeasureNumber ?: 1).coerceIn(1, maxMeasure)
        // Collapse the bottom detail sheet during full-song playback so the Piano-Roll/Score
        // fills the viewport cleanly; stopping immediately opens the stopped measure's diagnostics.
        _uiState.update { current ->
            current.copy(
                selectedMeasureNumber = null,
                selectedIssueId = null
            )
        }
        startFullSongPlayback(startMeasure)
    }

    fun selectPlaybackSource(source: PlaybackSourceUi) {
        var needsFullSongRefRestart = false
        var restartMeasure = 1
        var restartSource = source
        synchronized(playbackLaunchLock) {
            val state = _uiState.value
            val requiresScore = source == PlaybackSourceUi.REFERENCE || source == PlaybackSourceUi.MIX
            val effectiveSource = if (requiresScore && state.scoreDocument == null) {
                PlaybackSourceUi.RECORDING
            } else {
                source
            }
            latestUserSelectedSource = effectiveSource
            _uiState.update { current ->
                current.copy(playback = current.playback.copy(source = effectiveSource))
            }
            val isPlayingFullSongWithoutRef = isFullSongPlaybackActive &&
                (state.playback.isPlaying || playbackPrepJob?.isActive == true) &&
                effectiveSource != PlaybackSourceUi.RECORDING &&
                !fullSongHasReferenceAudio
            if (isPlayingFullSongWithoutRef) {
                needsFullSongRefRestart = true
                restartMeasure = state.playback.currentPlayingMeasure ?: 1
                restartSource = effectiveSource
                // Immediately stop the old RECORDING-only session inside playbackLaunchLock so it
                // cannot emit stale RECORDING mode snapshots while reference synthesis is preparing.
                playbackSessionId.incrementAndGet()
                playbackPrepJob?.cancel()
                playbackPrepJob = null
                player.stop()
            } else {
                player.switchMode(effectiveSource.toAudioSource())
            }
        }
        if (needsFullSongRefRestart) {
            startFullSongPlayback(restartMeasure, requestedSource = restartSource)
        }
    }

    fun toggleReferencePart(partId: String) {
        val wasActive = _uiState.value.playback.isPlaying || playbackPrepJob?.isActive == true
        val wasRange = isRangeLoopPlaybackActive
        val wasFullSong = isFullSongPlaybackActive
        _uiState.update { current ->
            val currentSet = current.playback.selectedPartIds
            val nextSet = if (partId in currentSet) currentSet - partId else currentSet + partId
            current.copy(playback = current.playback.copy(selectedPartIds = nextSet))
        }
        if (wasActive) {
            restartActivePlayback(wasRange, wasFullSong)
        }
    }

    fun clearReferenceParts() {
        val wasActive = _uiState.value.playback.isPlaying || playbackPrepJob?.isActive == true
        val wasRange = isRangeLoopPlaybackActive
        val wasFullSong = isFullSongPlaybackActive
        if (_uiState.value.playback.selectedPartIds.isEmpty()) return
        _uiState.update { current ->
            current.copy(playback = current.playback.copy(selectedPartIds = emptySet()))
        }
        if (wasActive) {
            restartActivePlayback(wasRange, wasFullSong)
        }
    }

    fun selectPlaybackSpeed(speed: Float) {
        val safeSpeed = if (speed.isFinite()) {
            speed.coerceIn(AbAudioPlayer.MIN_SPEED, AbAudioPlayer.MAX_SPEED)
        } else {
            AbAudioPlayer.DEFAULT_SPEED
        }
        synchronized(playbackLaunchLock) {
            _uiState.update { current ->
                current.copy(playback = current.playback.copy(speed = safeSpeed))
            }
            player.setSpeed(safeSpeed)
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessageJa = null) }
    }

    override fun onCleared() {
        super.onCleared()
        analysisRunId.incrementAndGet()
        playbackSessionId.incrementAndGet()
        scoreImportJob?.cancel()
        audioImportJob?.cancel()
        sampleLoadJob?.cancel()
        sampleRefreshJob?.cancel()
        analysisJob?.cancel()
        pdfRenderJob?.cancel()
        playbackPrepJob?.cancel()
        historyLoadJob?.cancel()
        sessionOpenJob?.cancel()
        exportJob?.cancel()
        countInGeneration.incrementAndGet()
        countInJob?.cancel()
        countInJob = null
        recorder.release()
        player.release()
        pitchPipe.release()
        // Close native PdfRenderer off the Main thread without blocking ViewModel teardown.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            pdfOpMutex.withLock {
                pdfRepository.close()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private fun isAnalysisRunning(): Boolean = analysisJob?.isActive == true

    private fun stopAndResetPlayback() {
        synchronized(playbackLaunchLock) {
            playbackSessionId.incrementAndGet()
            playbackPrepJob?.cancel()
            playbackPrepJob = null
            activePlaybackWindow = null
            isRangeLoopPlaybackActive = false
            isFullSongPlaybackActive = false
            fullSongHasReferenceAudio = false
            lastAutoSyncedPdfMeasure = null
            player.stop()
        }
        _uiState.update { current ->
            if (current.playback.isPlaying ||
                current.playback.isRangeLoopActive ||
                current.playback.isFullSongPlaybackActive ||
                current.playback.currentScorePlayheadSec != null ||
                current.playback.currentPlayingMeasure != null
            ) {
                current.copy(
                    playback = current.playback.copy(
                        isPlaying = false,
                        isRangeLoopActive = false,
                        isFullSongPlaybackActive = false,
                        currentScorePlayheadSec = null,
                        currentPlayingMeasure = null
                    )
                )
            } else {
                current
            }
        }
    }

    private fun observeRecorderState() {
        viewModelScope.launch {
            recorder.state.collect { recState ->
                // Keep UI recording state active while stopRecording() finalizes WAV registration.
                val effectiveRecording = recState.isRecording || isFinalizingRecording.get()
                _uiState.update { current ->
                    current.copy(
                        recorder = current.recorder.copy(
                            isRecording = effectiveRecording,
                            elapsedMs = recState.elapsedMs,
                            currentDb = recState.currentDb,
                            waveformPeaks = recState.waveformPeaks,
                            detectedMidiPitch = if (effectiveRecording) recState.detectedMidiPitch else null,
                            detectedCentsOffset = if (effectiveRecording) recState.detectedCentsOffset else null,
                            detectedFreqHz = if (effectiveRecording) recState.detectedFreqHz else null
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
                val isPlaying = playState.isPlaying
                val scoreCursorSec = mapAudioCursorToScoreSec(playState.currentPositionSec)
                val playingMeasure = if (isPlaying) {
                    resolveMeasureAtScoreSec(scoreCursorSec)
                } else {
                    null
                }
                val activeRangeFlag = isPlaying && isRangeLoopPlaybackActive
                val activeFullSongFlag = isPlaying && isFullSongPlaybackActive
                _uiState.update { current ->
                    current.copy(
                        playback = current.playback.copy(
                            isPlaying = isPlaying,
                            isRangeLoopActive = activeRangeFlag,
                            isFullSongPlaybackActive = activeFullSongFlag,
                            source = if (isPlaying) playState.mode.toUiSource() else current.playback.source,
                            currentSec = scoreCursorSec,
                            speed = playState.speed,
                            currentScorePlayheadSec = if (isPlaying) scoreCursorSec else null,
                            currentPlayingMeasure = playingMeasure
                        )
                    )
                }
                if (!isPlaying) {
                    lastAutoSyncedPdfMeasure = null
                } else if (
                    playingMeasure != null &&
                    _uiState.value.activeFeedbackTab == FeedbackTab.PDF_OVERLAY &&
                    playingMeasure != lastAutoSyncedPdfMeasure
                ) {
                    lastAutoSyncedPdfMeasure = playingMeasure
                    syncPdfPageForMeasure(playingMeasure)
                }
            }
        }
    }

    private fun observePitchPipeState() {
        viewModelScope.launch {
            pitchPipe.state.collect { pipeState ->
                _uiState.update { current ->
                    current.copy(
                        pitchPipe = PitchPipeUiState(
                            activeMidiPitches = pipeState.activeMidiPitches,
                            isPlaying = pipeState.isPlaying
                        )
                    )
                }
            }
        }
    }

    private fun mapAudioCursorToScoreSec(audioPosSec: Double): Double {
        val window = activePlaybackWindow ?: return audioPosSec.coerceAtLeast(0.0)
        if (isFullSongPlaybackActive) {
            val curve = _uiState.value.report?.alignmentCurve
            if (!curve.isNullOrEmpty()) {
                val mapped = interpolateScoreTimeFromAudio(curve, audioPosSec)
                if (mapped != null) {
                    return mapped.coerceIn(window.scoreStartSec, window.scoreEndSec)
                }
            }
        }
        val audioSpan = window.audioEndSec - window.audioStartSec
        val scoreSpan = window.scoreEndSec - window.scoreStartSec
        if (audioSpan <= 1e-6 || scoreSpan <= 1e-6) {
            return window.scoreStartSec
        }
        val frac = ((audioPosSec - window.audioStartSec) / audioSpan).coerceIn(0.0, 1.0)
        return window.scoreStartSec + frac * scoreSpan
    }

    private fun interpolateScoreTimeFromAudio(
        curve: List<com.soundclinic.model.BeatAlignmentPoint>,
        targetAudioSec: Double
    ): Double? {
        if (curve.isEmpty() || !targetAudioSec.isFinite()) return null
        val sorted = ensureSortedByAudioSec(curve)
        val first = sorted.first()
        if (targetAudioSec <= first.audioSec) {
            return (first.scoreSec - (first.audioSec - targetAudioSec)).coerceAtLeast(0.0)
        }
        val last = sorted.last()
        if (targetAudioSec >= last.audioSec) {
            return (last.scoreSec + (targetAudioSec - last.audioSec)).coerceAtLeast(0.0)
        }
        var lo = 0
        var hi = sorted.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (sorted[mid].audioSec <= targetAudioSec) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }
        val a = sorted[lo]
        val b = sorted.getOrNull(lo + 1) ?: return a.scoreSec
        val denom = b.audioSec - a.audioSec
        if (denom <= 1e-6) return a.scoreSec
        val t = ((targetAudioSec - a.audioSec) / denom).coerceIn(0.0, 1.0)
        return (a.scoreSec + (b.scoreSec - a.scoreSec) * t).coerceAtLeast(0.0)
    }

    private fun ensureSortedByAudioSec(
        curve: List<com.soundclinic.model.BeatAlignmentPoint>
    ): List<com.soundclinic.model.BeatAlignmentPoint> {
        for (i in 1 until curve.size) {
            if (curve[i].audioSec < curve[i - 1].audioSec) {
                return curve.sortedBy { it.audioSec }
            }
        }
        return curve
    }

    private fun ensureSortedByScoreSec(
        curve: List<com.soundclinic.model.BeatAlignmentPoint>
    ): List<com.soundclinic.model.BeatAlignmentPoint> {
        for (i in 1 until curve.size) {
            if (curve[i].scoreSec < curve[i - 1].scoreSec) {
                return curve.sortedBy { it.scoreSec }
            }
        }
        return curve
    }

    private fun resolveMaxMeasure(state: ClinicUiState): Int = maxOf(
        state.scoreDocument?.measures?.maxOfOrNull { it.number } ?: 0,
        state.report?.totalMeasures ?: 0,
        state.report?.measureDiagnostics?.maxOfOrNull { it.measureNumber } ?: 0,
        state.report?.alignmentCurve?.maxOfOrNull { it.measureNumber } ?: 0,
        1
    )

    private fun resolveMeasureAtScoreSec(scoreSec: Double): Int? {
        if (!scoreSec.isFinite() || scoreSec < 0.0) return null
        val state = _uiState.value
        val scoreMeasures = state.scoreDocument?.measures
        if (!scoreMeasures.isNullOrEmpty()) {
            val first = scoreMeasures.first()
            if (scoreSec <= first.startSec) return first.number
            for (measure in scoreMeasures) {
                val endSec = measure.startSec + measure.durationSec
                if (scoreSec < endSec) {
                    return measure.number
                }
            }
            return scoreMeasures.last().number
        }

        val report = state.report ?: return null
        val curve = report.alignmentCurve
        if (curve.isNotEmpty()) {
            val sortedCurve = ensureSortedByScoreSec(curve)
            var matched = sortedCurve.first().measureNumber
            for (pt in sortedCurve) {
                if (pt.scoreSec <= scoreSec + 1e-6) {
                    matched = pt.measureNumber
                } else {
                    break
                }
            }
            if (matched > 0) return matched
        }

        val totalMeasures = report.totalMeasures
        val totalDur = lastAnalyzedAudio16k?.durationSec ?: return null
        if (totalMeasures > 0 && totalDur > 0.0) {
            val ratio = (scoreSec / totalDur).coerceIn(0.0, 0.9999)
            return (ratio * totalMeasures).toInt().coerceIn(0, totalMeasures - 1) + 1
        }
        return null
    }

    private fun restartActivePlayback(wasRangeMode: Boolean, wasFullSongMode: Boolean = false) {
        val state = _uiState.value
        when {
            wasFullSongMode -> {
                val startMeasure = (state.playback.currentPlayingMeasure ?: state.selectedMeasureNumber ?: 1)
                    .coerceIn(1, resolveMaxMeasure(state))
                startFullSongPlayback(startMeasure)
            }
            wasRangeMode &&
                state.playback.loopStartMeasure != null &&
                state.playback.loopEndMeasure != null -> {
                startRangePlayback(state.playback.loopStartMeasure, state.playback.loopEndMeasure)
            }
            else -> {
                startPlaybackForCurrentSelection()
            }
        }
    }

    private fun startPlaybackForCurrentSelection() {
        val state = _uiState.value
        if (state.isArchivedReport) return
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
        launchPlaybackForWindow(
            window = window,
            scoreDoc = scoreDoc,
            audio16k = audio16k,
            selectedPartIds = state.playback.selectedPartIds,
            rangeLoopMode = false
        )
    }

    private fun startRangePlayback(startMeasure: Int, endMeasure: Int) {
        val state = _uiState.value
        if (state.isArchivedReport) return
        val report = state.report ?: return
        val audio16k = lastAnalyzedAudio16k
        if (audio16k == null || audio16k.samples.isEmpty()) {
            showError("再生可能な解析済み音声データがありません。")
            return
        }

        val scoreDoc = state.scoreDocument
        val window = analysisCoordinator.computeMeasureRangeWindow(
            startMeasure = startMeasure,
            endMeasure = endMeasure,
            report = report,
            score = scoreDoc,
            audioDurationSec = audio16k.durationSec
        )
        launchPlaybackForWindow(
            window = window,
            scoreDoc = scoreDoc,
            audio16k = audio16k,
            selectedPartIds = state.playback.selectedPartIds,
            rangeLoopMode = true,
            fullSongMode = false,
            loop = true
        )
    }

    private fun startFullSongPlayback(
        startMeasure: Int,
        requestedSource: PlaybackSourceUi = latestUserSelectedSource
    ) {
        val state = _uiState.value
        if (state.isArchivedReport) return
        val report = state.report ?: return
        val audio16k = lastAnalyzedAudio16k
        if (audio16k == null || audio16k.samples.isEmpty()) {
            showError("再生可能な解析済み音声データがありません。")
            return
        }

        val scoreDoc = state.scoreDocument
        val alignEndToScore = scoreDoc != null && requestedSource != PlaybackSourceUi.RECORDING
        val window = analysisCoordinator.computeFullSongWindow(
            startMeasure = startMeasure,
            report = report,
            score = scoreDoc,
            audioDurationSec = audio16k.durationSec,
            alignEndToScore = alignEndToScore,
            maxScoreSpanSec = if (alignEndToScore) MAX_FULL_SONG_REF_SYNTH_SEC else null
        )
        launchPlaybackForWindow(
            window = window,
            scoreDoc = scoreDoc,
            audio16k = audio16k,
            selectedPartIds = state.playback.selectedPartIds,
            rangeLoopMode = false,
            fullSongMode = true,
            loop = false,
            requestedSource = requestedSource
        )
    }

    private fun launchPlaybackForWindow(
        window: PlaybackWindow,
        scoreDoc: ScoreDocument?,
        audio16k: AudioBuffer,
        selectedPartIds: Set<String>,
        rangeLoopMode: Boolean,
        fullSongMode: Boolean = false,
        loop: Boolean = true,
        requestedSource: PlaybackSourceUi = latestUserSelectedSource
    ) {
        if (window.audioEndSec <= window.audioStartSec) {
            showError("再生範囲が短すぎるため再生できません。")
            return
        }

        pitchPipe.stop()

        val reportSnapshot = _uiState.value.report
        val sessionId = synchronized(playbackLaunchLock) {
            playbackPrepJob?.cancel()
            playbackSessionId.incrementAndGet()
        }
        playbackPrepJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                // For full-song RECORDING playback, skip reference synthesis for instant zero-latency start.
                val shouldSynthesizeRef = scoreDoc != null &&
                    window.scoreEndSec > window.scoreStartSec &&
                    (!fullSongMode || requestedSource != PlaybackSourceUi.RECORDING)
                var effectiveWindow = window
                val referenceSamples = if (shouldSynthesizeRef) {
                    val safeEndSec = if (fullSongMode) {
                        minOf(window.scoreEndSec, window.scoreStartSec + MAX_FULL_SONG_REF_SYNTH_SEC)
                    } else {
                        window.scoreEndSec
                    }
                    if (fullSongMode) {
                        val mappedAudioEnd = reportSnapshot?.let {
                            analysisCoordinator.mapScoreSecToAudioSec(it, safeEndSec)
                        } ?: window.audioEndSec
                        val minEnd = (window.audioStartSec + 0.1).coerceAtMost(audio16k.durationSec)
                        val clampedAudioEnd = if (mappedAudioEnd.isFinite()) {
                            mappedAudioEnd.coerceIn(minEnd, audio16k.durationSec)
                        } else {
                            window.audioEndSec.coerceIn(minEnd, audio16k.durationSec)
                        }
                        effectiveWindow = window.copy(
                            audioEndSec = clampedAudioEnd,
                            scoreEndSec = safeEndSec
                        )
                    }
                    ReferenceAudioSynthesizer.synthesizeSnippet(
                        score = scoreDoc!!,
                        startSec = effectiveWindow.scoreStartSec,
                        endSec = effectiveWindow.scoreEndSec,
                        sampleRate = REFERENCE_SAMPLE_RATE,
                        soloPartIds = selectedPartIds
                    )
                } else {
                    FloatArray(0)
                }

                ensureActive()
                synchronized(playbackLaunchLock) {
                    if (sessionId == playbackSessionId.get()) {
                        val hasRefAudio = scoreDoc != null && referenceSamples.isNotEmpty()
                        val currentPlaybackSource = if (hasRefAudio) {
                            latestUserSelectedSource
                        } else {
                            PlaybackSourceUi.RECORDING
                        }
                        val currentSpeed = _uiState.value.playback.speed
                        activePlaybackWindow = effectiveWindow
                        isRangeLoopPlaybackActive = rangeLoopMode
                        isFullSongPlaybackActive = fullSongMode
                        fullSongHasReferenceAudio = fullSongMode && hasRefAudio
                        lastAutoSyncedPdfMeasure = null
                        _uiState.update { current ->
                            current.copy(
                                playback = current.playback.copy(
                                    isRangeLoopActive = rangeLoopMode,
                                    isFullSongPlaybackActive = fullSongMode,
                                    source = currentPlaybackSource
                                )
                            )
                        }
                        player.playSegment(
                            recordingSamples = audio16k.samples,
                            recordingRate = audio16k.sampleRate,
                            referenceSamples = referenceSamples,
                            referenceRate = REFERENCE_SAMPLE_RATE,
                            startSec = effectiveWindow.audioStartSec,
                            endSec = effectiveWindow.audioEndSec,
                            initialMode = currentPlaybackSource.toAudioSource(),
                            loop = loop,
                            playbackSpeed = currentSpeed,
                            referenceStartsAtZero = true
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (sessionId == playbackSessionId.get()) {
                    showError("再生の開始に失敗しました: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun syncPdfPageForMeasure(measureNumber: Int) {
        if (_uiState.value.isArchivedReport) return
        val totalPages = pdfRepository.pageCount
        if (totalPages <= 0) return
        val report = _uiState.value.report
        val layouts = report?.pageLayouts.orEmpty()
        val targetPage = layouts.firstOrNull { it.measureNumber == measureNumber }?.pageIndex
            ?: layouts.minByOrNull { kotlin.math.abs(it.measureNumber - measureNumber) }?.pageIndex
            ?: run {
                val totalMeasures = report?.totalMeasures?.takeIf { it > 0 }
                    ?: _uiState.value.scoreDocument?.measures?.size?.takeIf { it > 0 }
                    ?: return
                val clampedMeasure = measureNumber.coerceIn(1, totalMeasures)
                (((clampedMeasure - 1) * totalPages) / totalMeasures).coerceIn(0, totalPages - 1)
            }
        if (targetPage in 0 until totalPages &&
            (targetPage != _uiState.value.pdfCurrentPage || _uiState.value.pdfPageBitmap == null)
        ) {
            selectPdfPage(targetPage)
        }
    }

    private suspend fun extractAllPdfGrayscalePages(pageCount: Int): List<GrayscalePage> =
        pdfOpMutex.withLock {
            val safePageCount = minOf(pageCount, pdfRepository.pageCount)
            if (safePageCount <= 0) return@withLock emptyList()
            val pages = ArrayList<GrayscalePage>(safePageCount)
            for (pageIndex in 0 until safePageCount) {
                coroutineContext.ensureActive()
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
            pages
        }

    private suspend fun decodeActiveAudio(source: AudioSourceRef): AudioBuffer {
        val cached = preDecodedAudio
        if (cached != null && cached.first == source) {
            return cached.second
        }
        return when (source) {
            is AudioSourceRef.UriSource -> audioDecoder.decode(appContext, source.uri)
            is AudioSourceRef.FileSource -> audioDecoder.decodeFile(source.file)
        }
    }

    private fun allowedSampleRootDirs(): List<File> {
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val candidates = listOfNotNull(
            appContext.getExternalFilesDir(SAMPLES_DIR_NAME),
            File(downloadsDir, SHARED_DOWNLOAD_SAMPLES_NAME)
        )
        return candidates.mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
    }

    private fun validateAllowedSampleDirectory(dir: File): File? {
        val canonicalTarget = runCatching { dir.canonicalFile }.getOrNull() ?: return null
        if (!canonicalTarget.exists() || !canonicalTarget.isDirectory) return null
        val targetPath = canonicalTarget.toPath()
        val allowedRoots = allowedSampleRootDirs()
        val isAllowed = allowedRoots.any { root ->
            targetPath.startsWith(root.toPath())
        }
        return if (isAllowed) canonicalTarget else null
    }

    private fun findDefaultSampleDirectory(): File? {
        return allowedSampleRootDirs().firstOrNull { dir ->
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

    private fun isSupportedAudioMime(mime: String?): Boolean {
        if (mime.isNullOrBlank()) return false
        val normalized = mime.lowercase(Locale.ROOT)
        return normalized.startsWith("audio/") ||
            normalized == "application/ogg" ||
            normalized == "video/mp4" ||
            normalized == "video/webm" ||
            normalized == "video/3gpp"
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
        PlaybackSourceUi.MIX -> PlaybackSource.MIX
        PlaybackSourceUi.REFERENCE -> PlaybackSource.REFERENCE
    }

    private fun PlaybackSource.toUiSource(): PlaybackSourceUi = when (this) {
        PlaybackSource.RECORDING -> PlaybackSourceUi.RECORDING
        PlaybackSource.MIX -> PlaybackSourceUi.MIX
        PlaybackSource.REFERENCE -> PlaybackSourceUi.REFERENCE
    }

    private fun logAnalysisSummary(report: AnalysisReport) {
        val harmonyCount = report.issues.count { it.category == IssueCategory.HARMONY }
        val rhythmCount = report.issues.count { it.category == IssueCategory.RHYTHM }
        val confidenceText = String.format(Locale.US, "%.3f", report.alignmentConfidence)
        val driftText = report.overallPitchDriftCents?.let { String.format(Locale.US, "%.2f", it) } ?: "null"
        val avgBpmText = report.averageBpm?.let { String.format(Locale.US, "%.2f", it) } ?: "null"
        val expectedBpmText = report.expectedBpm?.let { String.format(Locale.US, "%.2f", it) } ?: "null"
        runCatching {
            Log.i(
                E2E_LOG_TAG,
                "ANALYSIS_DONE mode=${report.mode} durationMs=${report.analysisDurationMs} " +
                    "alignmentConfidence=$confidenceText totalMeasures=${report.totalMeasures} " +
                    "issues=${report.issues.size} harmonyCount=$harmonyCount rhythmCount=$rhythmCount " +
                    "driftCents=$driftText avgBpm=$avgBpmText expectedBpm=$expectedBpmText"
            )
        }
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
        private const val EXPORTS_SUBDIR: String = "exports"
        private const val SESSIONS_SUBDIR: String = "sessions"
        private const val SAMPLES_DIR_NAME: String = "samples"
        private const val SHARED_DOWNLOAD_SAMPLES_NAME: String = "SoundClinicSamples"
        private const val TAG: String = "ClinicViewModel"
        private const val E2E_LOG_TAG: String = "SoundClinicE2E"
        private const val COUNT_IN_BEATS: Int = 4
        private const val DEFAULT_LOOP_SPAN_MEASURES: Int = 4
        private const val MAX_FULL_SONG_REF_SYNTH_SEC: Double = 360.0
    }
}
