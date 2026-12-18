package com.soundclinic.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundclinic.app.audio.PitchPipeEngine
import com.soundclinic.app.data.SessionSummary
import com.soundclinic.app.ui.components.RecordDotIcon
import com.soundclinic.app.ui.components.StopIcon
import com.soundclinic.app.ui.components.SwissErrorBanner
import com.soundclinic.app.ui.components.SwissHairlineDivider
import com.soundclinic.app.ui.components.SwissOutlineButton
import com.soundclinic.app.ui.components.SwissSolidButton
import com.soundclinic.app.ui.state.AudioSourceSummary
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.state.ClinicUiCallbacks
import com.soundclinic.app.ui.state.ClinicUiState
import com.soundclinic.app.ui.state.ImportedScoreSummary
import com.soundclinic.app.ui.state.PitchPipeUiState
import com.soundclinic.app.ui.state.RecorderUiState
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.app.ui.theme.tabular
import com.soundclinic.model.AnalysisMode
import com.soundclinic.model.AnalysisSensitivity
import com.soundclinic.model.MusicTheoryUtil
import kotlin.math.abs

/**
 * Swiss International Typographic Style Home screen with 4 asymmetric architectural bands:
 * 01 Score / MIDI + optional PDF, 02 Practice Audio / In-App Recorder, 03 Diagnostic Settings,
 * and 04 Practice Session History, anchored by a solid Ink bottom bar with a Swiss Red primary CTA.
 */
@Composable
fun HomeScreen(
    state: ClinicUiState,
    callbacks: ClinicUiCallbacks,
    modifier: Modifier = Modifier
) {
    val plannedMode = when {
        state.scoreSummary != null && state.scoreDocument != null -> AnalysisMode.SCORE_GUIDED
        state.scoreSummary?.hasPdf == true || state.pdfTotalPages > 0 -> AnalysisMode.AUDIO_ONLY_WITH_PDF
        else -> AnalysisMode.AUDIO_ONLY
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(SwissColors.White)
            .statusBarsPadding()
    ) {
        // Editorial Swiss Masthead
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(6.dp)
                        .height(26.dp)
                        .background(SwissColors.SwissRed)
                )
                Text(
                    text = "SoundClinic",
                    style = MaterialTheme.typography.displaySmall,
                    color = SwissColors.Ink
                )
            }
            Text(
                text = "アカペラ和声・リズム診断",
                style = MaterialTheme.typography.bodySmall,
                color = SwissColors.InkSecondary
            )
        }
        SwissHairlineDivider(color = SwissColors.Ink, thickness = 1.5.dp)

        // Optional error banner
        state.errorMessageJa?.let { errorMsg ->
            SwissErrorBanner(
                message = errorMsg,
                onDismiss = callbacks.onDismissError
            )
        }

        // Scrollable 3-band Swiss grid body
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            // BAND 01: Score & PDF
            SwissBandSection(
                index = "01",
                title = "楽譜・MIDI",
                subtitle = "和声・拍基準の照合に使用（任意）"
            ) {
                ScoreBandContent(
                    summary = state.scoreSummary,
                    hasSampleAssets = state.hasSampleAssets,
                    onPickScore = callbacks.onPickScore,
                    onPickPdf = callbacks.onPickPdf,
                    onClearScore = callbacks.onClearScore,
                    onLoadSampleAssets = callbacks.onLoadSampleAssets
                )
            }

            SwissHairlineDivider()

            // BAND 02: Practice Audio & Live In-App Recorder
            SwissBandSection(
                index = "02",
                title = "練習音源・録音",
                subtitle = "音声ファイル読込、またはその場で録音"
            ) {
                AudioAndRecorderBandContent(
                    audioSummary = state.audioSummary,
                    recorder = state.recorder,
                    pitchPipe = state.pitchPipe,
                    hasLoadedScore = state.scoreDocument != null,
                    countInEnabled = state.countInEnabled,
                    countInBeat = state.countInBeat,
                    targetTempoBpm = state.scoreDocument?.measures?.firstOrNull()?.tempoBpm
                        ?: state.scoreSummary?.tempoBpm,
                    onPickAudio = callbacks.onPickAudio,
                    onClearAudio = callbacks.onClearAudio,
                    onStartRecording = {
                        if (state.recorder.hasPermission) {
                            callbacks.onStartRecording()
                        } else {
                            callbacks.onRequestRecordPermission()
                        }
                    },
                    onStopRecording = callbacks.onStopRecording,
                    onToggleCountIn = callbacks.onToggleCountIn,
                    onPlayPitchPipeNote = callbacks.onPlayPitchPipeNote,
                    onPlayOpeningChord = callbacks.onPlayOpeningChord,
                    onStopPitchPipe = callbacks.onStopPitchPipe
                )
            }

            SwissHairlineDivider()

            // BAND 03: Diagnostic Settings Strip
            SwissBandSection(
                index = "03",
                title = "診断設定",
                subtitle = "アカペラ純正律および解析モード"
            ) {
                SettingsBandContent(
                    analysisSensitivity = state.analysisSensitivity,
                    justIntonationTolerance = state.analysisConfig.justIntonationTolerance,
                    plannedMode = plannedMode,
                    hasScore = state.scoreSummary != null,
                    onSelectSensitivity = callbacks.onSelectSensitivity,
                    onToggleJustIntonation = callbacks.onToggleJustIntonation
                )
            }

            SwissHairlineDivider()

            // BAND 04: Practice Session History
            SwissBandSection(
                index = "04",
                title = "練習履歴",
                subtitle = "過去の診断レポートを再閲覧・前回比較"
            ) {
                SessionHistoryBandContent(
                    sessions = state.sessionHistory,
                    onOpenSession = callbacks.onOpenSession,
                    onDeleteSession = callbacks.onDeleteSession
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }

        // Bottom pinned solid Ink action bar with Swiss Red CTA
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.Ink)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = ClinicFormatters.analysisModeLabelJa(plannedMode),
                    style = MaterialTheme.typography.labelLarge,
                    color = SwissColors.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = when {
                        state.countInBeat != null -> "カウントイン中（${state.countInBeat} / 4）"
                        state.recorder.isRecording -> "録音停止後に解析できます"
                        state.audioSummary == null -> "音源を選択または録音してください"
                        else -> state.audioSummary.fileName
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = SwissColors.Hairline,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            SwissSolidButton(
                text = "解析を開始",
                onClick = callbacks.onStartAnalysis,
                enabled = state.canStartAnalysis,
                backgroundColor = SwissColors.SwissRed,
                contentColor = SwissColors.White
            )
        }
    }
}

@Composable
private fun SwissBandSection(
    index: String,
    title: String,
    subtitle: String,
    content: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top
    ) {
        // Asymmetric left index column
        Column(
            modifier = Modifier.width(44.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = index,
                style = MaterialTheme.typography.headlineSmall.tabular().copy(
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = SwissColors.Ink
            )
            Box(
                modifier = Modifier
                    .width(20.dp)
                    .height(2.dp)
                    .background(SwissColors.SwissRed)
            )
        }

        // Right content column
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = SwissColors.InkSecondary
                )
            }
            content()
        }
    }
}

@Composable
private fun ScoreBandContent(
    summary: ImportedScoreSummary?,
    hasSampleAssets: Boolean,
    onPickScore: () -> Unit,
    onPickPdf: () -> Unit,
    onClearScore: () -> Unit,
    onLoadSampleAssets: () -> Unit
) {
    if (summary != null) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SwissColors.Hairline)
                .background(SwissColors.NeutralSurface)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = summary.title.ifBlank { summary.fileName },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "解除",
                    style = MaterialTheme.typography.labelMedium,
                    color = SwissColors.InkSecondary,
                    modifier = Modifier
                        .clickable(onClick = onClearScore)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = summary.formatLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.White,
                    modifier = Modifier
                        .background(SwissColors.Ink)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
                val metadataText = if (summary.hasPdf && summary.partCount == 0 && summary.measureCount == 0) {
                    "PDF原譜のみ（音響単独診断）"
                } else {
                    "${summary.partCount}パート / ${summary.measureCount}小節"
                }
                Text(
                    text = metadataText,
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = SwissColors.Ink
                )
                summary.tempoBpm?.let { bpm ->
                    Text(
                        text = ClinicFormatters.formatBpm(bpm),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = SwissColors.InkSecondary
                    )
                }
            }
            if (summary.hasPdf) {
                Text(
                    text = "PDF原譜 連携済",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.SwissRed
                )
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SwissOutlineButton(
            text = "楽譜を選択",
            onClick = onPickScore,
            modifier = Modifier.weight(1f)
        )
        SwissOutlineButton(
            text = "PDF原譜を追加",
            onClick = onPickPdf,
            modifier = Modifier.weight(1f)
        )
    }

    Text(
        text = "対応形式: .mxl / .musicxml / .mscz / .mid / .pdf",
        style = MaterialTheme.typography.labelSmall,
        color = SwissColors.InkMuted
    )

    if (hasSampleAssets) {
        SwissOutlineButton(
            text = "サンプル曲を読込",
            onClick = onLoadSampleAssets,
            accent = true
        )
    }
}

@Composable
private fun AudioAndRecorderBandContent(
    audioSummary: AudioSourceSummary?,
    recorder: RecorderUiState,
    pitchPipe: PitchPipeUiState,
    hasLoadedScore: Boolean,
    countInEnabled: Boolean,
    countInBeat: Int?,
    targetTempoBpm: Double?,
    onPickAudio: () -> Unit,
    onClearAudio: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onToggleCountIn: (Boolean) -> Unit,
    onPlayPitchPipeNote: (Int) -> Unit,
    onPlayOpeningChord: () -> Unit,
    onStopPitchPipe: () -> Unit
) {
    val isCountingIn = countInBeat != null
    val isRecorderBusy = recorder.isRecording || isCountingIn
    val clampedCountInBpm = targetTempoBpm
        ?.takeIf { it.isFinite() && it > 0.0 }
        ?.coerceIn(PitchPipeEngine.MIN_BPM, PitchPipeEngine.MAX_BPM)
    val countInBpmLabel = ClinicFormatters.formatBpm(clampedCountInBpm ?: PitchPipeEngine.DEFAULT_BPM)

    if (audioSummary != null && !isRecorderBusy) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SwissColors.Hairline)
                .background(SwissColors.NeutralSurface)
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = audioSummary.fileName,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = ClinicFormatters.formatDurationSec(audioSummary.durationSec),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = SwissColors.InkSecondary
                    )
                    if (audioSummary.isRecordedInApp) {
                        Text(
                            text = "アプリ内録音",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = SwissColors.SwissRed
                        )
                    }
                }
            }
            Text(
                text = "解除",
                style = MaterialTheme.typography.labelMedium,
                color = SwissColors.InkSecondary,
                modifier = Modifier
                    .clickable(onClick = onClearAudio)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }
    }

    SwissOutlineButton(
        text = "音声ファイルを選択",
        onClick = onPickAudio,
        enabled = !isRecorderBusy,
        modifier = Modifier.fillMaxWidth()
    )

    // Integrated Swiss In-App Recorder Strip
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, if (isRecorderBusy) SwissColors.SwissRed else SwissColors.Hairline)
            .background(SwissColors.NeutralSurface)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            when {
                isCountingIn -> {
                    SwissSolidButton(
                        text = "カウントイン $countInBeat / 4 ・ キャンセル",
                        onClick = onStopRecording,
                        backgroundColor = SwissColors.SwissRed,
                        contentColor = SwissColors.White
                    )
                }
                recorder.isRecording -> {
                    SwissSolidButton(
                        text = "録音停止",
                        onClick = onStopRecording,
                        backgroundColor = SwissColors.SwissRed,
                        contentColor = SwissColors.White,
                        leadingIcon = { StopIcon(color = SwissColors.White, size = 12.dp) }
                    )
                }
                else -> {
                    SwissOutlineButton(
                        text = "録音開始",
                        onClick = onStartRecording,
                        accent = true,
                        leadingIcon = { RecordDotIcon(color = SwissColors.SwissRed, size = 12.dp) }
                    )
                }
            }

            if (!isCountingIn) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = ClinicFormatters.formatElapsedMs(recorder.elapsedMs),
                        style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
                        color = if (recorder.isRecording) SwissColors.SwissRed else SwissColors.Ink
                    )
                    Text(
                        text = ClinicFormatters.formatDb(recorder.currentDb),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = SwissColors.InkSecondary
                    )
                }
            }
        }

        // Compact Swiss 4-beat count-in toggle & live beat indicator
        if (isCountingIn) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, SwissColors.SwissRed)
                    .background(SwissColors.White)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = countInBpmLabel,
                    style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink
                )
                for (beat in 1..4) {
                    val active = beat == countInBeat
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(22.dp)
                            .background(if (active) SwissColors.SwissRed else SwissColors.NeutralSurface)
                            .border(1.dp, if (active) SwissColors.SwissRed else SwissColors.Hairline),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = beat.toString(),
                            style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                            color = if (active) SwissColors.White else SwissColors.InkMuted
                        )
                    }
                }
            }
        } else if (!recorder.isRecording) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, SwissColors.Hairline)
                    .background(SwissColors.White)
                    .clickable { onToggleCountIn(!countInEnabled) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "4拍カウントイン",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = SwissColors.Ink,
                        maxLines = 1
                    )
                    Text(
                        text = countInBpmLabel,
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = if (clampedCountInBpm != null) SwissColors.Ink else SwissColors.InkMuted,
                        maxLines = 1
                    )
                }
                Box(
                    modifier = Modifier
                        .width(44.dp)
                        .height(22.dp)
                        .background(if (countInEnabled) SwissColors.Ink else SwissColors.White)
                        .border(1.dp, SwissColors.Ink),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (countInEnabled) "ON" else "OFF",
                        style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                        color = if (countInEnabled) SwissColors.White else SwissColors.Ink
                    )
                }
            }
        }

        // Live 1px Swiss waveform bars rendered on Compose Canvas
        RecorderWaveformStrip(
            peaks = recorder.waveformPeaks,
            isRecording = recorder.isRecording,
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
        )

        // Real-time chromatic pitch tuner strip during active recording
        if (recorder.isRecording) {
            LiveChromaticTunerStrip(
                midiPitch = recorder.detectedMidiPitch,
                centsOffset = recorder.detectedCentsOffset
            )
        }
    }

    // Swiss Vocal Pitch Pipe & Opening-Chord Sounder Strip
    SwissPitchPipeStrip(
        pitchPipe = pitchPipe,
        hasLoadedScore = hasLoadedScore,
        enabled = !isRecorderBusy,
        onPlayNote = onPlayPitchPipeNote,
        onPlayOpeningChord = onPlayOpeningChord,
        onStop = onStopPitchPipe
    )
}

private val PITCH_PIPE_ROW_1: List<Pair<Int, String>> = listOf(
    60 to "C",
    61 to "D♭",
    62 to "D",
    63 to "E♭",
    64 to "E",
    65 to "F"
)

private val PITCH_PIPE_ROW_2: List<Pair<Int, String>> = listOf(
    66 to "G♭",
    67 to "G",
    68 to "A♭",
    69 to "A",
    70 to "B♭",
    71 to "B"
)

@Composable
private fun SwissPitchPipeStrip(
    pitchPipe: PitchPipeUiState,
    hasLoadedScore: Boolean,
    enabled: Boolean,
    onPlayNote: (Int) -> Unit,
    onPlayOpeningChord: () -> Unit,
    onStop: () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    val activePitchClasses = if (pitchPipe.isPlaying) {
        pitchPipe.activeMidiPitches.map { it % 12 }.toSet()
    } else {
        emptySet()
    }
    val activeNotesText = if (pitchPipe.isPlaying && pitchPipe.activeMidiPitches.isNotEmpty()) {
        pitchPipe.activeMidiPitches.joinToString(" ") { MusicTheoryUtil.midiToNoteName(it, preferFlats = true) }
    } else {
        "C4–B4"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, if (pitchPipe.isPlaying) SwissColors.SwissRed else SwissColors.Hairline)
            .background(SwissColors.NeutralSurface)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "音取りピッチパイプ",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink,
                    maxLines = 1
                )
                Text(
                    text = activeNotesText,
                    style = MaterialTheme.typography.labelSmall.tabular().copy(
                        fontWeight = if (pitchPipe.isPlaying) FontWeight.Bold else FontWeight.Medium
                    ),
                    color = if (pitchPipe.isPlaying) SwissColors.SwissRed else SwissColors.InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (hasLoadedScore) {
                    Box(
                        modifier = Modifier
                            .border(1.dp, if (enabled) SwissColors.SwissRed else SwissColors.Hairline)
                            .background(SwissColors.White)
                            .clickable(enabled = enabled, onClick = onPlayOpeningChord)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "曲頭和音",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (enabled) SwissColors.SwissRed else SwissColors.InkMuted,
                            maxLines = 1
                        )
                    }
                }
                if (pitchPipe.isPlaying) {
                    Box(
                        modifier = Modifier
                            .background(SwissColors.SwissRed)
                            .clickable(onClick = onStop)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "停止",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = SwissColors.White,
                            maxLines = 1
                        )
                    }
                }
                Text(
                    text = if (expanded) "閉じる" else "開く",
                    style = MaterialTheme.typography.labelSmall,
                    color = SwissColors.InkSecondary,
                    modifier = Modifier
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }

        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, SwissColors.Ink)
                    .background(SwissColors.White)
            ) {
                PitchPipeKeyRow(
                    keys = PITCH_PIPE_ROW_1,
                    activeMidiPitches = if (pitchPipe.isPlaying) pitchPipe.activeMidiPitches else emptyList(),
                    activePitchClasses = activePitchClasses,
                    enabled = enabled,
                    onPlayNote = onPlayNote
                )
                SwissHairlineDivider(color = SwissColors.Ink)
                PitchPipeKeyRow(
                    keys = PITCH_PIPE_ROW_2,
                    activeMidiPitches = if (pitchPipe.isPlaying) pitchPipe.activeMidiPitches else emptyList(),
                    activePitchClasses = activePitchClasses,
                    enabled = enabled,
                    onPlayNote = onPlayNote
                )
            }
        }
    }
}

@Composable
private fun PitchPipeKeyRow(
    keys: List<Pair<Int, String>>,
    activeMidiPitches: List<Int>,
    activePitchClasses: Set<Int>,
    enabled: Boolean,
    onPlayNote: (Int) -> Unit
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        keys.forEachIndexed { index, (midi, label) ->
            val isActive = midi in activeMidiPitches ||
                (activeMidiPitches.size > 1 && (midi % 12) in activePitchClasses)
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(34.dp)
                        .background(SwissColors.Hairline)
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .background(if (isActive) SwissColors.SwissRed else SwissColors.White)
                    .clickable(enabled = enabled) { onPlayNote(midi) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.tabular().copy(
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium
                    ),
                    color = when {
                        !enabled -> SwissColors.InkMuted
                        isActive -> SwissColors.White
                        else -> SwissColors.Ink
                    },
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun RecorderWaveformStrip(
    peaks: List<Float>,
    isRecording: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .background(SwissColors.White)
            .border(1.dp, SwissColors.Hairline)
    ) {
        val midY = size.height * 0.5f
        // Center hairline axis
        drawLine(
            color = SwissColors.Hairline,
            start = Offset(0f, midY),
            end = Offset(size.width, midY),
            strokeWidth = 1.dp.toPx()
        )

        if (peaks.isEmpty()) return@Canvas

        val barSpacing = 4.dp.toPx()
        val maxBars = ((size.width - 8.dp.toPx()) / barSpacing).toInt().coerceAtLeast(1)
        val visiblePeaks = if (peaks.size > maxBars) peaks.takeLast(maxBars) else peaks
        val barColor = if (isRecording) SwissColors.SwissRed else SwissColors.Ink
        val barStroke = 1.5.dp.toPx()
        val maxHalfHeight = (size.height * 0.44f).coerceAtLeast(2f)

        visiblePeaks.forEachIndexed { index, rawPeak ->
            val peak = if (rawPeak.isFinite()) rawPeak.coerceIn(0f, 1f) else 0f
            val x = 4.dp.toPx() + index * barSpacing
            val halfH = (peak * maxHalfHeight).coerceAtLeast(1.dp.toPx())
            drawLine(
                color = barColor,
                start = Offset(x, midY - halfH),
                end = Offset(x, midY + halfH),
                strokeWidth = barStroke
            )
        }
    }
}

@Composable
private fun LiveChromaticTunerStrip(
    midiPitch: Int?,
    centsOffset: Double?,
    modifier: Modifier = Modifier
) {
    val validCents = centsOffset?.takeIf { it.isFinite() }
    val validMidi = midiPitch?.takeIf { it in 0..127 }
    val hasReading = validMidi != null && validCents != null
    val isInTune = hasReading && abs(validCents!!) <= 15.0
    val accentColor = when {
        !hasReading -> SwissColors.InkMuted
        isInTune -> SwissColors.Ink
        else -> SwissColors.SwissRed
    }
    val readoutText = if (hasReading) {
        val noteName = MusicTheoryUtil.midiToNoteName(validMidi!!, preferFlats = true)
        "$noteName ${ClinicFormatters.formatCents(validCents!!)}"
    } else {
        "--"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, SwissColors.Hairline)
            .background(SwissColors.White)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "検出音高:",
            style = MaterialTheme.typography.labelSmall,
            color = SwissColors.InkSecondary,
            maxLines = 1
        )
        Text(
            text = readoutText,
            style = MaterialTheme.typography.labelMedium.tabular().copy(fontWeight = FontWeight.Bold),
            color = accentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(min = 68.dp)
        )
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(14.dp)
                .background(SwissColors.NeutralSurface)
                .border(1.dp, SwissColors.Hairline)
        ) {
            val midX = size.width * 0.5f
            val h = size.height
            // Subtle ±15¢ in-tune reference ticks
            val tolOffset = (15f / 50f) * (size.width * 0.5f)
            drawLine(
                color = SwissColors.Hairline,
                start = Offset(midX - tolOffset, 0f),
                end = Offset(midX - tolOffset, h),
                strokeWidth = 1.dp.toPx()
            )
            drawLine(
                color = SwissColors.Hairline,
                start = Offset(midX + tolOffset, 0f),
                end = Offset(midX + tolOffset, h),
                strokeWidth = 1.dp.toPx()
            )
            // Center 0¢ hairline axis
            drawLine(
                color = SwissColors.Ink,
                start = Offset(midX, 0f),
                end = Offset(midX, h),
                strokeWidth = 1.dp.toPx()
            )

            if (hasReading) {
                val clampedNorm = (validCents!!.toFloat() / 50f).coerceIn(-1f, 1f)
                val targetX = midX + clampedNorm * (size.width * 0.5f - 2.dp.toPx())
                val barLeft = minOf(midX, targetX)
                val barWidth = abs(targetX - midX).coerceAtLeast(2.dp.toPx())
                val barColor = if (isInTune) SwissColors.Ink else SwissColors.SwissRed
                drawRect(
                    color = barColor,
                    topLeft = Offset(barLeft, 2.dp.toPx()),
                    size = Size(barWidth, (h - 4.dp.toPx()).coerceAtLeast(2f))
                )
            }
        }
    }
}

@Composable
private fun SettingsBandContent(
    analysisSensitivity: AnalysisSensitivity,
    justIntonationTolerance: Boolean,
    plannedMode: AnalysisMode,
    hasScore: Boolean,
    onSelectSensitivity: (AnalysisSensitivity) -> Unit,
    onToggleJustIntonation: (Boolean) -> Unit
) {
    // 3-segment Swiss Analysis Sensitivity selector
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, SwissColors.Hairline)
            .background(SwissColors.NeutralSurface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "診断感度",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = SwissColors.Ink
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SwissColors.Ink)
                .background(SwissColors.White)
        ) {
            val presets = listOf(
                AnalysisSensitivity.STRICT to "厳格",
                AnalysisSensitivity.STANDARD to "標準",
                AnalysisSensitivity.REHEARSAL to "実践"
            )
            presets.forEachIndexed { idx, (preset, label) ->
                if (idx > 0) {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(32.dp)
                            .background(SwissColors.Ink)
                    )
                }
                val selected = analysisSensitivity == preset
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(32.dp)
                        .background(if (selected) SwissColors.Ink else SwissColors.White)
                        .clickable { onSelectSensitivity(preset) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (selected) SwissColors.White else SwissColors.Ink,
                        maxLines = 1
                    )
                }
            }
        }

        val presetDescJa = when (analysisSensitivity) {
            AnalysisSensitivity.STRICT -> "本番・大会仕上げ向け（和声±18¢ / リズム±35ms / 縦ズレ42ms）"
            AnalysisSensitivity.STANDARD -> "通常練習のバランス基準（和声±22¢ / リズム±45ms / 縦ズレ50ms）"
            AnalysisSensitivity.REHEARSAL -> "初見・音取り・ライブ向け（和声±28¢ / リズム±60ms / 縦ズレ75ms）"
        }
        Text(
            text = presetDescJa,
            style = MaterialTheme.typography.labelSmall.tabular(),
            color = SwissColors.InkSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, SwissColors.Hairline)
            .background(SwissColors.NeutralSurface)
            .clickable { onToggleJustIntonation(!justIntonationTolerance) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = "純正律トレランス（3度・7度 +5¢許容）",
                style = MaterialTheme.typography.titleSmall.tabular(),
                color = SwissColors.Ink
            )
            Text(
                text = "長3度・短7度の純正響きによる自然な補正を許容",
                style = MaterialTheme.typography.labelSmall,
                color = SwissColors.InkSecondary
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        // Crisp architectural ON/OFF switch box
        Box(
            modifier = Modifier
                .width(52.dp)
                .height(28.dp)
                .background(if (justIntonationTolerance) SwissColors.Ink else SwissColors.White)
                .border(1.dp, SwissColors.Ink),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (justIntonationTolerance) "ON" else "OFF",
                style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                color = if (justIntonationTolerance) SwissColors.White else SwissColors.Ink
            )
        }
    }

    if (!hasScore) {
        Text(
            text = "楽譜未指定のため「${ClinicFormatters.analysisModeLabelJa(plannedMode)}」としてテンポ揺れ・音程ドリフトを自動検出します。",
            style = MaterialTheme.typography.bodySmall,
            color = SwissColors.InkSecondary
        )
    }
}

@Composable
private fun SessionHistoryBandContent(
    sessions: List<SessionSummary>,
    onOpenSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit
) {
    if (sessions.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SwissColors.Hairline)
                .background(SwissColors.NeutralSurface)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Text(
                text = "保存された練習履歴はありません。解析を完了すると自動で記録されます。",
                style = MaterialTheme.typography.bodySmall,
                color = SwissColors.InkSecondary
            )
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, SwissColors.Hairline)
            .background(SwissColors.White)
    ) {
        sessions.forEachIndexed { index, session ->
            if (index > 0) {
                SwissHairlineDivider()
            }
            SessionHistoryRow(
                session = session,
                onOpen = { onOpenSession(session.id) },
                onDelete = { onDeleteSession(session.id) }
            )
        }
    }
}

@Composable
private fun SessionHistoryRow(
    session: SessionSummary,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    val displayTitle = session.scoreTitle.ifBlank {
        session.audioFileName.ifBlank { "無題セッション" }
    }
    val scoreColor = if (session.healthScore < 60) SwissColors.SwissRed else SwissColors.Ink
    val driftText = session.overallPitchDriftCents?.let { ClinicFormatters.formatCents(it) } ?: "--"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${session.healthScore}/100",
                    style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.Bold),
                    color = scoreColor,
                    maxLines = 1
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = ClinicFormatters.formatSessionTimestamp(session.savedAtEpochMs),
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = SwissColors.InkMuted,
                    maxLines = 1
                )
                Text(
                    text = "和声${session.harmonyCount} / リズム${session.rhythmCount}",
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = if (session.criticalCount > 0) SwissColors.SwissRed else SwissColors.InkSecondary,
                    maxLines = 1
                )
                Text(
                    text = "ピッチ $driftText",
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = SwissColors.InkSecondary,
                    maxLines = 1
                )
            }
        }

        Text(
            text = "削除",
            style = MaterialTheme.typography.labelMedium,
            color = SwissColors.InkSecondary,
            modifier = Modifier
                .border(1.dp, SwissColors.Hairline)
                .background(SwissColors.NeutralSurface)
                .clickable(onClick = onDelete)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
