package com.soundclinic.app.ui.state

import android.graphics.Bitmap
import com.soundclinic.app.data.SessionSummary
import com.soundclinic.app.data.TakeComparisonSummary
import com.soundclinic.model.AnalysisConfig
import com.soundclinic.model.AnalysisProgress
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AnalysisSensitivity
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.ScoreDocument

/** Top-level screen route in the SoundClinic workflow. */
enum class AppScreen {
    HOME,
    ANALYZING,
    FEEDBACK
}

/** Active diagnostic viewport inside [AppScreen.FEEDBACK]. */
enum class FeedbackTab {
    SCORE_CANVAS,
    PDF_OVERLAY,
    ANALYTICS,
    ISSUE_LIST
}

/** Active audio source for one-touch 3-way comparison playback (`録音` | `重ね聴き` | `お手本`). */
enum class PlaybackSourceUi {
    RECORDING,
    MIX,
    REFERENCE
}

/** Summary metadata of an imported score file shown on the Home screen. */
data class ImportedScoreSummary(
    val fileName: String,
    val formatLabel: String,
    val title: String,
    val partCount: Int,
    val measureCount: Int,
    val tempoBpm: Double?,
    val hasPdf: Boolean
)

/** Summary metadata of a selected or recorded audio source. */
data class AudioSourceSummary(
    val fileName: String,
    val durationSec: Double,
    val isRecordedInApp: Boolean
)

/** Live state of the in-app microphone recorder strip. */
data class RecorderUiState(
    val isRecording: Boolean = false,
    val elapsedMs: Long = 0L,
    val currentDb: Float = -60f,
    val waveformPeaks: List<Float> = emptyList(),
    val hasPermission: Boolean = false,
    val detectedMidiPitch: Int? = null,
    val detectedCentsOffset: Double? = null,
    val detectedFreqHz: Double? = null
)

/** Live state of the built-in Swiss vocal pitch pipe & opening-chord sounder. */
data class PitchPipeUiState(
    val activeMidiPitches: List<Int> = emptyList(),
    val isPlaying: Boolean = false
)

/** Playback state shared between the score playhead, range loop bar, and MeasureDetailSheet controls. */
data class PlaybackUiState(
    val isPlaying: Boolean = false,
    val isRangeLoopActive: Boolean = false,
    val isFullSongPlaybackActive: Boolean = false,
    val source: PlaybackSourceUi = PlaybackSourceUi.RECORDING,
    val currentSec: Double = 0.0,
    val selectedPartIds: Set<String> = emptySet(),
    val speed: Float = 1.0f,
    val loopStartMeasure: Int? = null,
    val loopEndMeasure: Int? = null,
    val currentScorePlayheadSec: Double? = null,
    val currentPlayingMeasure: Int? = null
)

/**
 * Single immutable root UI state rendered by [com.soundclinic.app.ui.SoundClinicApp].
 * Designed for unidirectional data flow from PR-6 (`ClinicViewModel`).
 */
data class ClinicUiState(
    val screen: AppScreen = AppScreen.HOME,
    val scoreSummary: ImportedScoreSummary? = null,
    val scoreDocument: ScoreDocument? = null,
    val audioSummary: AudioSourceSummary? = null,
    val recorder: RecorderUiState = RecorderUiState(),
    val pitchPipe: PitchPipeUiState = PitchPipeUiState(),
    val countInEnabled: Boolean = false,
    val countInBeat: Int? = null,
    val analysisSensitivity: AnalysisSensitivity = AnalysisSensitivity.STANDARD,
    val analysisConfig: AnalysisConfig = AnalysisConfig(),
    val analysisProgress: AnalysisProgress? = null,
    val report: AnalysisReport? = null,
    val activeFeedbackTab: FeedbackTab = FeedbackTab.SCORE_CANVAS,
    val filterState: FeedbackFilterState = FeedbackFilterState(),
    val resolvedIssueIds: Set<String> = emptySet(),
    val selectedMeasureNumber: Int? = null,
    val selectedIssueId: String? = null,
    val playback: PlaybackUiState = PlaybackUiState(),
    val pdfPageBitmap: Bitmap? = null,
    val pdfCurrentPage: Int = 0,
    val pdfTotalPages: Int = 0,
    val hasSampleAssets: Boolean = false,
    val sessionHistory: List<SessionSummary> = emptyList(),
    val takeComparison: TakeComparisonSummary? = null,
    val isArchivedReport: Boolean = false,
    val errorMessageJa: String? = null
) {
    /** True when the user can launch diagnostic analysis from the Home screen. */
    val canStartAnalysis: Boolean
        get() = audioSummary != null && !recorder.isRecording && countInBeat == null
}

/**
 * Pure UI event callbacks emitted upward to the controller / ViewModel.
 */
data class ClinicUiCallbacks(
    val onPickScore: () -> Unit = {},
    val onPickPdf: () -> Unit = {},
    val onClearScore: () -> Unit = {},
    val onLoadSampleAssets: () -> Unit = {},
    val onPickAudio: () -> Unit = {},
    val onClearAudio: () -> Unit = {},
    val onStartRecording: () -> Unit = {},
    val onStopRecording: () -> Unit = {},
    val onRequestRecordPermission: () -> Unit = {},
    val onToggleCountIn: (Boolean) -> Unit = {},
    val onSelectSensitivity: (AnalysisSensitivity) -> Unit = {},
    val onToggleJustIntonation: (Boolean) -> Unit = {},
    val onStartAnalysis: () -> Unit = {},
    val onCancelAnalysis: () -> Unit = {},
    val onNavigateHome: () -> Unit = {},
    val onSelectFeedbackTab: (FeedbackTab) -> Unit = {},
    val onUpdateFilter: (FeedbackFilterState) -> Unit = {},
    val onToggleIssueResolved: (String) -> Unit = {},
    val onSelectMeasure: (Int) -> Unit = {},
    val onSelectIssue: (ClinicIssue) -> Unit = {},
    val onDismissSelection: () -> Unit = {},
    val onTogglePlayPause: () -> Unit = {},
    val onSelectPlaybackSource: (PlaybackSourceUi) -> Unit = {},
    val onToggleReferencePart: (String) -> Unit = {},
    val onClearReferenceParts: () -> Unit = {},
    val onSelectPlaybackSpeed: (Float) -> Unit = {},
    val onSetLoopRange: (Int, Int) -> Unit = { _, _ -> },
    val onClearLoopRange: () -> Unit = {},
    val onToggleRangePlayback: () -> Unit = {},
    val onToggleFullSongPlayback: () -> Unit = {},
    val onJumpToPrevIssue: () -> Unit = {},
    val onJumpToNextIssue: () -> Unit = {},
    val onPlayPitchPipeNote: (Int) -> Unit = {},
    val onPlayOpeningChord: () -> Unit = {},
    val onStopPitchPipe: () -> Unit = {},
    val onShareReport: () -> Unit = {},
    val onSelectPdfPage: (Int) -> Unit = {},
    val onOpenSession: (String) -> Unit = {},
    val onDeleteSession: (String) -> Unit = {},
    val onDismissError: () -> Unit = {}
)
