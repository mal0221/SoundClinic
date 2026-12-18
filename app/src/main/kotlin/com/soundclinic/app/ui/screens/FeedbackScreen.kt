package com.soundclinic.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.soundclinic.app.data.TakeComparisonSummary
import com.soundclinic.app.ui.components.AnalyticsChartsView
import com.soundclinic.app.ui.components.CheckIcon
import com.soundclinic.app.ui.components.ChevronLeftIcon
import com.soundclinic.app.ui.components.ChevronRightIcon
import com.soundclinic.app.ui.components.CollapsibleChevronIcon
import com.soundclinic.app.ui.components.InteractiveScoreCanvas
import com.soundclinic.app.ui.components.MeasureDetailSheet
import com.soundclinic.app.ui.components.PdfOverlayViewer
import com.soundclinic.app.ui.components.PianoRollCanvas
import com.soundclinic.app.ui.components.PianoRollContourPoint
import com.soundclinic.app.ui.components.PlayIcon
import com.soundclinic.app.ui.components.RehearsalSectionTarget
import com.soundclinic.app.ui.components.ScoreCanvasGeometry
import com.soundclinic.app.ui.components.SongMinimapScrubber
import com.soundclinic.app.ui.components.StopIcon
import com.soundclinic.app.ui.components.SwissCategoryTag
import com.soundclinic.app.ui.components.SwissErrorBanner
import com.soundclinic.app.ui.components.SwissFilterChip
import com.soundclinic.app.ui.components.SwissHairlineDivider
import com.soundclinic.app.ui.components.SwissOutlineButton
import com.soundclinic.app.ui.components.SwissSegmentedSwitch
import com.soundclinic.app.ui.components.SwissSeverityBadge
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.state.ClinicUiCallbacks
import com.soundclinic.app.ui.state.ClinicUiState
import com.soundclinic.app.ui.state.DEFAULT_MAX_ISSUES_PER_CATEGORY
import com.soundclinic.app.ui.state.FeedbackFilterState
import com.soundclinic.app.ui.state.FeedbackTab
import com.soundclinic.app.ui.state.PlaybackSourceUi
import com.soundclinic.app.ui.state.PlaybackUiState
import com.soundclinic.app.ui.state.extractOrderedPartFilterNames
import com.soundclinic.app.ui.state.filterIssues
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.app.ui.theme.tabular
import com.soundclinic.app.viewmodel.AnalysisCoordinator
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.TimeSignature
import com.soundclinic.score.JustIntonationGuide
import kotlin.math.roundToInt

/** Active notation visualizer inside [FeedbackTab.SCORE_CANVAS]. */
private enum class ScoreViewMode {
    PIANO_ROLL,
    STAFF
}

/**
 * Maps PR-25's [AnalysisReport.visualContour] into [PianoRollContourPoint] samples
 * for live recorded audio waveform and pitch-contour overlay rendering.
 */
internal fun extractPianoRollContour(report: AnalysisReport?): List<PianoRollContourPoint> {
    val contour = report?.visualContour ?: return emptyList()
    val count = minOf(
        contour.scoreSecPoints.size,
        contour.rmsEnvelope.size,
        contour.dominantMidiPitches.size,
        contour.pitchConfidence.size
    )
    if (count == 0) return emptyList()
    return List(count) { i ->
        val midi = contour.dominantMidiPitches[i]
        PianoRollContourPoint(
            scoreSec = contour.scoreSecPoints[i].toDouble(),
            rms = contour.rmsEnvelope[i],
            dominantMidi = if (midi.isFinite()) midi else null,
            confidence = contour.pitchConfidence[i]
        )
    }
}

/**
 * Main Swiss diagnostic feedback workspace hosting:
 * - Spacious 2-row portrait top chrome with collapsible `表示設定` drawer (Top-N slider, filters, summary metrics)
 * - Slim 1-row Synchronized Playback & Quick Nav Bar (`全曲再生`, `前の指摘`/`次の指摘`, `ピアノロール | 五線譜`, `ループ範囲`, `全体マップ`)
 * - Active viewport ([PianoRollCanvas], [InteractiveScoreCanvas], [PdfOverlayViewer], [AnalyticsChartsView], or full-height IssueList)
 * - Expandable docked [MeasureDetailSheet] with PitchDeviationGauge, Prev/Next nav, and 3-way A/B playback
 */
@Composable
fun FeedbackScreen(
    state: ClinicUiState,
    callbacks: ClinicUiCallbacks,
    modifier: Modifier = Modifier
) {
    val report = state.report
    val effectiveScoreDoc = if (state.isArchivedReport) null else state.scoreDocument
    val effectivePdfBitmap = if (state.isArchivedReport) null else state.pdfPageBitmap
    val effectivePdfTotalPages = if (state.isArchivedReport) 0 else state.pdfTotalPages
    val allIssues = report?.issues.orEmpty()
    val filteredIssues = remember(allIssues, state.filterState, state.resolvedIssueIds) {
        filterIssues(allIssues, state.filterState, state.resolvedIssueIds)
    }
    val harmonyTotalCount = remember(allIssues) {
        allIssues.count { it.category == IssueCategory.HARMONY }
    }
    val rhythmTotalCount = remember(allIssues) {
        allIssues.count { it.category == IssueCategory.RHYTHM }
    }
    val resolvedCount = remember(allIssues, state.resolvedIssueIds) {
        allIssues.count { it.id in state.resolvedIssueIds }
    }
    val orderedPartNames = remember(allIssues, effectiveScoreDoc) {
        extractOrderedPartFilterNames(
            issues = allIssues,
            scoreParts = effectiveScoreDoc?.parts.orEmpty()
        )
    }
    val measureTimeSignatures = remember(effectiveScoreDoc) {
        effectiveScoreDoc?.measures?.associate { it.number to it.timeSignature }.orEmpty()
    }
    val pianoRollContour = remember(report) { extractPianoRollContour(report) }

    val selectedIssue = remember(allIssues, state.selectedIssueId) {
        allIssues.firstOrNull { it.id == state.selectedIssueId }
    }
    val effectiveMeasureNumber = state.selectedMeasureNumber ?: selectedIssue?.measureNumber
    val selectedMeasureTimeSignature = remember(measureTimeSignatures, effectiveMeasureNumber) {
        effectiveMeasureNumber?.let { measureTimeSignatures[it] } ?: TimeSignature(4, 4)
    }
    val issuesForSelectedMeasure = remember(filteredIssues, allIssues, effectiveMeasureNumber) {
        if (effectiveMeasureNumber == null) {
            emptyList()
        } else {
            val fromFiltered = filteredIssues.filter { it.measureNumber == effectiveMeasureNumber }
            if (fromFiltered.isNotEmpty()) fromFiltered else allIssues.filter { it.measureNumber == effectiveMeasureNumber }
        }
    }
    val activeDetailIssue = selectedIssue ?: issuesForSelectedMeasure.firstOrNull()
    val chordGuide = remember(effectiveScoreDoc, effectiveMeasureNumber, activeDetailIssue?.beatInMeasure) {
        effectiveMeasureNumber?.let { m ->
            effectiveScoreDoc?.let { doc ->
                JustIntonationGuide.buildForMeasure(doc, m, activeDetailIssue?.beatInMeasure)
            }
        }
    }
    val selectedMeasureDiag = remember(report, effectiveMeasureNumber) {
        if (effectiveMeasureNumber == null) null
        else report?.measureDiagnostics?.firstOrNull { it.measureNumber == effectiveMeasureNumber }
    }
    val selectedMeasurePreferFlats = remember(effectiveScoreDoc, effectiveMeasureNumber) {
        if (effectiveMeasureNumber == null) {
            false
        } else {
            val fifths = effectiveScoreDoc?.measures
                ?.firstOrNull { it.number == effectiveMeasureNumber }
                ?.keyFifths
                ?: effectiveScoreDoc?.measures?.firstOrNull()?.keyFifths
                ?: 0
            fifths < 0
        }
    }
    val rehearsalSections = remember(effectiveScoreDoc) {
        ScoreCanvasGeometry.extractRehearsalSections(effectiveScoreDoc)
    }
    val audioAvailable = !state.isArchivedReport && report != null && state.audioSummary != null
    val maxMeasureCount = remember(effectiveScoreDoc, report) {
        maxOf(
            effectiveScoreDoc?.measures?.maxOfOrNull { it.number } ?: 0,
            report?.totalMeasures ?: 0,
            report?.measureDiagnostics?.maxOfOrNull { it.measureNumber } ?: 0,
            1
        )
    }

    val tabItems = remember {
        listOf(
            FeedbackTab.SCORE_CANVAS to "楽譜",
            FeedbackTab.PDF_OVERLAY to "PDF原譜",
            FeedbackTab.ANALYTICS to "推移",
            FeedbackTab.ISSUE_LIST to "一覧"
        )
    }

    var scoreViewMode by remember { mutableStateOf(ScoreViewMode.PIANO_ROLL) }
    var pianoRollZoom by remember { mutableFloatStateOf(1.0f) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(SwissColors.White)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val screenWidth = maxWidth
        val screenHeight = maxHeight
        val isLandscapeSplitPane = screenWidth >= 600.dp
        val isCompactHeightLandscape = isLandscapeSplitPane && screenHeight < 520.dp

        var isCompactChromeExpanded by remember(isCompactHeightLandscape) { mutableStateOf(false) }
        var isDisplaySettingsExpanded by remember { mutableStateOf(false) }
        var isLoopPanelExpanded by remember { mutableStateOf(false) }
        var isMinimapExpanded by remember { mutableStateOf(false) }
        var isDetailExpanded by remember { mutableStateOf(false) }

        val hasCustomDisplaySettings = state.filterState.isActive ||
            state.filterState.maxIssuesPerCategory != DEFAULT_MAX_ISSUES_PER_CATEGORY ||
            report?.warnings?.isNotEmpty() == true

        val isScoreOrPdfTab = state.activeFeedbackTab == FeedbackTab.SCORE_CANVAS ||
            state.activeFeedbackTab == FeedbackTab.PDF_OVERLAY

        Column(modifier = Modifier.fillMaxSize()) {
            when {
                isCompactHeightLandscape -> {
                    // Compact landscape 1-row top chrome
                    val hasActiveControls = hasCustomDisplaySettings ||
                        state.playback.loopStartMeasure != null ||
                        state.playback.isRangeLoopActive
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SwissColors.NeutralSurface)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .border(1.dp, SwissColors.Hairline)
                                .background(SwissColors.White)
                                .clickable(onClick = callbacks.onNavigateHome)
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ChevronLeftIcon(color = SwissColors.Ink, size = 12.dp)
                            Text(
                                text = "戻る",
                                style = MaterialTheme.typography.labelMedium,
                                color = SwissColors.Ink,
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        SwissSegmentedSwitch(
                            items = tabItems,
                            selected = state.activeFeedbackTab,
                            onSelect = callbacks.onSelectFeedbackTab,
                            modifier = Modifier.weight(1f)
                        )

                        Row(
                            modifier = Modifier
                                .testTag("display_settings_toggle")
                                .border(
                                    1.dp,
                                    when {
                                        isCompactChromeExpanded -> SwissColors.Ink
                                        hasActiveControls -> SwissColors.SwissRed
                                        else -> SwissColors.Ink
                                    }
                                )
                                .background(if (isCompactChromeExpanded) SwissColors.Ink else SwissColors.White)
                                .clickable { isCompactChromeExpanded = !isCompactChromeExpanded }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = if (isCompactChromeExpanded) "閉じる" else "表示設定",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = when {
                                    isCompactChromeExpanded -> SwissColors.White
                                    hasActiveControls -> SwissColors.SwissRed
                                    else -> SwissColors.Ink
                                },
                                maxLines = 1,
                                softWrap = false
                            )
                            CollapsibleChevronIcon(
                                expanded = isCompactChromeExpanded,
                                color = when {
                                    isCompactChromeExpanded -> SwissColors.White
                                    hasActiveControls -> SwissColors.SwissRed
                                    else -> SwissColors.Ink
                                },
                                size = 10.dp
                            )
                        }

                        if (report != null) {
                            Box(
                                modifier = Modifier
                                    .border(1.dp, SwissColors.Ink)
                                    .background(SwissColors.White)
                                    .clickable(onClick = callbacks.onShareReport)
                                    .padding(horizontal = 9.dp, vertical = 7.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "共有",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = SwissColors.Ink,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                    SwissHairlineDivider(color = SwissColors.Ink)

                    state.errorMessageJa?.let { errorMsg ->
                        SwissErrorBanner(
                            message = errorMsg,
                            onDismiss = callbacks.onDismissError
                        )
                    }

                    if (isCompactChromeExpanded) {
                        DisplaySettingsDrawer(
                            report = report,
                            state = state,
                            harmonyTotalCount = harmonyTotalCount,
                            rhythmTotalCount = rhythmTotalCount,
                            filteredCount = filteredIssues.size,
                            totalIssueCount = allIssues.size,
                            orderedPartNames = orderedPartNames,
                            resolvedCount = resolvedCount,
                            maxHeightDp = 210.dp,
                            includeLoopBar = audioAvailable && isScoreOrPdfTab,
                            effectiveMeasureNumber = effectiveMeasureNumber,
                            maxMeasureCount = maxMeasureCount,
                            hasScoreReference = effectiveScoreDoc != null,
                            callbacks = callbacks
                        )
                    }

                    if (isScoreOrPdfTab) {
                        PlaybackQuickNavBar(
                            playback = state.playback,
                            audioAvailable = audioAvailable,
                            hasVisibleIssues = filteredIssues.isNotEmpty(),
                            showScoreViewToggle = state.activeFeedbackTab == FeedbackTab.SCORE_CANVAS && effectiveScoreDoc != null,
                            scoreViewMode = scoreViewMode,
                            onSelectScoreViewMode = { scoreViewMode = it },
                            showLoopToggle = false,
                            isLoopExpanded = false,
                            onToggleLoopExpanded = {},
                            showMinimapToggle = false,
                            isMinimapExpanded = false,
                            onToggleMinimapExpanded = {},
                            onToggleFullSongPlayback = callbacks.onToggleFullSongPlayback,
                            onJumpToPrevIssue = callbacks.onJumpToPrevIssue,
                            onJumpToNextIssue = callbacks.onJumpToNextIssue
                        )
                        SwissHairlineDivider()
                    }
                }

                isLandscapeSplitPane -> {
                    // Tall tablet / landscape Conductor Desk header
                    FeedbackTopHeaderRow(
                        report = report,
                        isArchivedReport = state.isArchivedReport,
                        harmonyTotalCount = harmonyTotalCount,
                        rhythmTotalCount = rhythmTotalCount,
                        isSettingsExpanded = isDisplaySettingsExpanded,
                        hasCustomDisplaySettings = hasCustomDisplaySettings,
                        onNavigateHome = callbacks.onNavigateHome,
                        onToggleSettings = { isDisplaySettingsExpanded = !isDisplaySettingsExpanded },
                        onShareReport = callbacks.onShareReport
                    )
                    SwissHairlineDivider(color = SwissColors.Ink)

                    state.errorMessageJa?.let { errorMsg ->
                        SwissErrorBanner(
                            message = errorMsg,
                            onDismiss = callbacks.onDismissError
                        )
                    }

                    if (isDisplaySettingsExpanded) {
                        DisplaySettingsDrawer(
                            report = report,
                            state = state,
                            harmonyTotalCount = harmonyTotalCount,
                            rhythmTotalCount = rhythmTotalCount,
                            filteredCount = filteredIssues.size,
                            totalIssueCount = allIssues.size,
                            orderedPartNames = orderedPartNames,
                            resolvedCount = resolvedCount,
                            maxHeightDp = 260.dp,
                            includeLoopBar = false,
                            effectiveMeasureNumber = effectiveMeasureNumber,
                            maxMeasureCount = maxMeasureCount,
                            hasScoreReference = effectiveScoreDoc != null,
                            callbacks = callbacks
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SwissColors.NeutralSurface)
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        SwissSegmentedSwitch(
                            items = tabItems,
                            selected = state.activeFeedbackTab,
                            onSelect = callbacks.onSelectFeedbackTab,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    SwissHairlineDivider()

                    if (isScoreOrPdfTab) {
                        PlaybackQuickNavBar(
                            playback = state.playback,
                            audioAvailable = audioAvailable,
                            hasVisibleIssues = filteredIssues.isNotEmpty(),
                            showScoreViewToggle = state.activeFeedbackTab == FeedbackTab.SCORE_CANVAS && effectiveScoreDoc != null,
                            scoreViewMode = scoreViewMode,
                            onSelectScoreViewMode = { scoreViewMode = it },
                            showLoopToggle = audioAvailable,
                            isLoopExpanded = isLoopPanelExpanded,
                            onToggleLoopExpanded = { isLoopPanelExpanded = !isLoopPanelExpanded },
                            showMinimapToggle = false,
                            isMinimapExpanded = true,
                            onToggleMinimapExpanded = {},
                            onToggleFullSongPlayback = callbacks.onToggleFullSongPlayback,
                            onJumpToPrevIssue = callbacks.onJumpToPrevIssue,
                            onJumpToNextIssue = callbacks.onJumpToNextIssue
                        )
                        SwissHairlineDivider()

                        if (audioAvailable && isLoopPanelExpanded) {
                            MeasureRangeLoopBar(
                                playback = state.playback,
                                selectedMeasureNumber = effectiveMeasureNumber,
                                maxMeasure = maxMeasureCount,
                                hasScoreReference = effectiveScoreDoc != null,
                                onSetLoopRange = callbacks.onSetLoopRange,
                                onClearLoopRange = callbacks.onClearLoopRange,
                                onToggleRangePlayback = callbacks.onToggleRangePlayback,
                                onSelectPlaybackSource = callbacks.onSelectPlaybackSource
                            )
                            SwissHairlineDivider()
                        }
                    } else if (state.activeFeedbackTab == FeedbackTab.ISSUE_LIST) {
                        TopNIssueLimitSlider(
                            filterState = state.filterState,
                            harmonyTotalCount = harmonyTotalCount,
                            rhythmTotalCount = rhythmTotalCount,
                            filteredCount = filteredIssues.size,
                            totalIssueCount = allIssues.size,
                            onUpdateFilter = callbacks.onUpdateFilter
                        )
                        SwissHairlineDivider()
                        IssueFilterStrip(
                            filterState = state.filterState,
                            partNames = orderedPartNames,
                            resolvedCount = resolvedCount,
                            totalIssueCount = allIssues.size,
                            onUpdateFilter = callbacks.onUpdateFilter
                        )
                        SwissHairlineDivider()
                    }
                }

                else -> {
                    // Spacious Portrait Mode:
                    // Row 1: ← 戻る | Song title + pill 和声X / リズムY | 表示設定 toggle | 共有
                    FeedbackTopHeaderRow(
                        report = report,
                        isArchivedReport = state.isArchivedReport,
                        harmonyTotalCount = harmonyTotalCount,
                        rhythmTotalCount = rhythmTotalCount,
                        isSettingsExpanded = isDisplaySettingsExpanded,
                        hasCustomDisplaySettings = hasCustomDisplaySettings,
                        onNavigateHome = callbacks.onNavigateHome,
                        onToggleSettings = { isDisplaySettingsExpanded = !isDisplaySettingsExpanded },
                        onShareReport = callbacks.onShareReport
                    )
                    SwissHairlineDivider(color = SwissColors.Ink)

                    state.errorMessageJa?.let { errorMsg ->
                        SwissErrorBanner(
                            message = errorMsg,
                            onDismiss = callbacks.onDismissError
                        )
                    }

                    // Row 2: 4 Tabs (`楽譜 | PDF原譜 | 推移 | 一覧`)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SwissColors.NeutralSurface)
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        SwissSegmentedSwitch(
                            items = tabItems,
                            selected = state.activeFeedbackTab,
                            onSelect = callbacks.onSelectFeedbackTab,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    SwissHairlineDivider()

                    // Collapsible `表示設定` drawer (closed by default in portrait)
                    if (isDisplaySettingsExpanded) {
                        DisplaySettingsDrawer(
                            report = report,
                            state = state,
                            harmonyTotalCount = harmonyTotalCount,
                            rhythmTotalCount = rhythmTotalCount,
                            filteredCount = filteredIssues.size,
                            totalIssueCount = allIssues.size,
                            orderedPartNames = orderedPartNames,
                            resolvedCount = resolvedCount,
                            maxHeightDp = 290.dp,
                            includeLoopBar = false,
                            effectiveMeasureNumber = effectiveMeasureNumber,
                            maxMeasureCount = maxMeasureCount,
                            hasScoreReference = effectiveScoreDoc != null,
                            callbacks = callbacks
                        )
                    }

                    // Tab-specific slim control strip
                    when {
                        isScoreOrPdfTab -> {
                            // Row 3: Slim 1-row Synchronized Playback & Quick Nav Bar
                            PlaybackQuickNavBar(
                                playback = state.playback,
                                audioAvailable = audioAvailable,
                                hasVisibleIssues = filteredIssues.isNotEmpty(),
                                showScoreViewToggle = state.activeFeedbackTab == FeedbackTab.SCORE_CANVAS && effectiveScoreDoc != null,
                                scoreViewMode = scoreViewMode,
                                onSelectScoreViewMode = { scoreViewMode = it },
                                showLoopToggle = audioAvailable,
                                isLoopExpanded = isLoopPanelExpanded,
                                onToggleLoopExpanded = { isLoopPanelExpanded = !isLoopPanelExpanded },
                                showMinimapToggle = maxMeasureCount >= 2,
                                isMinimapExpanded = isMinimapExpanded,
                                onToggleMinimapExpanded = { isMinimapExpanded = !isMinimapExpanded },
                                onToggleFullSongPlayback = callbacks.onToggleFullSongPlayback,
                                onJumpToPrevIssue = callbacks.onJumpToPrevIssue,
                                onJumpToNextIssue = callbacks.onJumpToNextIssue
                            )
                            SwissHairlineDivider()

                            if (audioAvailable && isLoopPanelExpanded) {
                                MeasureRangeLoopBar(
                                    playback = state.playback,
                                    selectedMeasureNumber = effectiveMeasureNumber,
                                    maxMeasure = maxMeasureCount,
                                    hasScoreReference = effectiveScoreDoc != null,
                                    onSetLoopRange = callbacks.onSetLoopRange,
                                    onClearLoopRange = callbacks.onClearLoopRange,
                                    onToggleRangePlayback = callbacks.onToggleRangePlayback,
                                    onSelectPlaybackSource = callbacks.onSelectPlaybackSource
                                )
                                SwissHairlineDivider()
                            }
                        }

                        state.activeFeedbackTab == FeedbackTab.ISSUE_LIST -> {
                            // Issue List tab: sleek compact Top-N Slider + Quick Filter bar ONLY
                            TopNIssueLimitSlider(
                                filterState = state.filterState,
                                harmonyTotalCount = harmonyTotalCount,
                                rhythmTotalCount = rhythmTotalCount,
                                filteredCount = filteredIssues.size,
                                totalIssueCount = allIssues.size,
                                onUpdateFilter = callbacks.onUpdateFilter
                            )
                            SwissHairlineDivider()
                            IssueFilterStrip(
                                filterState = state.filterState,
                                partNames = orderedPartNames,
                                resolvedCount = resolvedCount,
                                totalIssueCount = allIssues.size,
                                onUpdateFilter = callbacks.onUpdateFilter
                            )
                            SwissHairlineDivider()
                        }

                        else -> Unit
                    }
                }
            }

            // Adaptive Workspace: Portrait vertical stack (< 600dp) vs Landscape/Tablet Conductor Desk (>= 600dp)
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val availableHeight = maxHeight
                val showMinimapInPrimaryPane = if (isLandscapeSplitPane) {
                    maxMeasureCount >= 2 && isScoreOrPdfTab
                } else {
                    maxMeasureCount >= 2 && isScoreOrPdfTab && isMinimapExpanded
                }

                if (isLandscapeSplitPane) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        // Left 62%: Optional Minimap + Active Diagnostic Viewport + Live Playback Banner
                        FeedbackPrimaryPane(
                            state = state,
                            report = report,
                            effectiveScoreDoc = effectiveScoreDoc,
                            effectivePdfBitmap = effectivePdfBitmap,
                            effectivePdfTotalPages = effectivePdfTotalPages,
                            allIssues = allIssues,
                            filteredIssues = filteredIssues,
                            measureTimeSignatures = measureTimeSignatures,
                            rehearsalSections = rehearsalSections,
                            maxMeasureCount = maxMeasureCount,
                            effectiveMeasureNumber = effectiveMeasureNumber,
                            activeDetailIssue = activeDetailIssue,
                            scoreViewMode = scoreViewMode,
                            pianoRollContour = pianoRollContour,
                            pianoRollZoom = pianoRollZoom,
                            onPianoRollZoomChange = { pianoRollZoom = it },
                            showMinimap = showMinimapInPrimaryPane,
                            isSplitPane = true,
                            callbacks = callbacks,
                            modifier = Modifier
                                .weight(0.62f)
                                .fillMaxHeight()
                        )

                        // Crisp 1dp architectural vertical hairline separator
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(SwissColors.Hairline)
                        )

                        // Right 38%: Full-height MeasureDetailSheet or Quick-Reference Pane
                        Box(
                            modifier = Modifier
                                .weight(0.38f)
                                .fillMaxHeight()
                                .background(SwissColors.White)
                        ) {
                            if (effectiveMeasureNumber != null) {
                                MeasureDetailSheet(
                                    measureNumber = effectiveMeasureNumber,
                                    measureDiagnostic = selectedMeasureDiag,
                                    measureIssues = issuesForSelectedMeasure,
                                    activeIssue = activeDetailIssue,
                                    parts = effectiveScoreDoc?.parts.orEmpty(),
                                    hasScoreReference = effectiveScoreDoc != null,
                                    playback = state.playback,
                                    playbackAvailable = !state.isArchivedReport,
                                    preferFlats = selectedMeasurePreferFlats,
                                    isActiveIssueResolved = activeDetailIssue != null && activeDetailIssue.id in state.resolvedIssueIds,
                                    chordGuide = chordGuide,
                                    timeSignature = selectedMeasureTimeSignature,
                                    isSplitPane = true,
                                    hasPrevNextIssues = filteredIssues.isNotEmpty(),
                                    onJumpToPrevIssue = callbacks.onJumpToPrevIssue,
                                    onJumpToNextIssue = callbacks.onJumpToNextIssue,
                                    onToggleIssueResolved = callbacks.onToggleIssueResolved,
                                    onSelectIssue = callbacks.onSelectIssue,
                                    onDismiss = callbacks.onDismissSelection,
                                    onTogglePlayPause = callbacks.onTogglePlayPause,
                                    onSelectPlaybackSource = callbacks.onSelectPlaybackSource,
                                    onToggleReferencePart = callbacks.onToggleReferencePart,
                                    onClearReferenceParts = callbacks.onClearReferenceParts,
                                    onSelectPlaybackSpeed = callbacks.onSelectPlaybackSpeed
                                )
                            } else if (state.activeFeedbackTab != FeedbackTab.ISSUE_LIST) {
                                Column(modifier = Modifier.fillMaxSize()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(SwissColors.NeutralSurface)
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "指摘一覧クイック参照",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                            color = SwissColors.Ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${filteredIssues.size}件",
                                            style = MaterialTheme.typography.labelMedium.tabular().copy(
                                                fontWeight = FontWeight.Bold
                                            ),
                                            color = if (filteredIssues.isNotEmpty()) SwissColors.SwissRed else SwissColors.InkSecondary,
                                            maxLines = 1
                                        )
                                    }
                                    SwissHairlineDivider()
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxWidth()
                                    ) {
                                        IssueListViewport(
                                            issues = filteredIssues,
                                            measureTimeSignatures = measureTimeSignatures,
                                            selectedIssueId = null,
                                            resolvedIssueIds = state.resolvedIssueIds,
                                            onTapIssue = callbacks.onSelectIssue,
                                            onToggleIssueResolved = callbacks.onToggleIssueResolved
                                        )
                                    }
                                }
                            } else {
                                SplitPaneSelectionPrompt(
                                    totalIssues = filteredIssues.size,
                                    criticalCount = filteredIssues.count { it.severity == IssueSeverity.CRITICAL },
                                    resolvedCount = resolvedCount
                                )
                            }
                        }
                    }
                } else {
                    // Portrait phone layout: Spacious Viewport + Expandable MeasureDetailSheet
                    val portraitSheetMaxHeight = if (isDetailExpanded) {
                        (availableHeight * 0.78f).coerceAtMost(availableHeight)
                    } else {
                        (availableHeight * 0.48f).coerceAtMost(360.dp).coerceAtMost(availableHeight)
                    }
                    Column(modifier = Modifier.fillMaxSize()) {
                        FeedbackPrimaryPane(
                            state = state,
                            report = report,
                            effectiveScoreDoc = effectiveScoreDoc,
                            effectivePdfBitmap = effectivePdfBitmap,
                            effectivePdfTotalPages = effectivePdfTotalPages,
                            allIssues = allIssues,
                            filteredIssues = filteredIssues,
                            measureTimeSignatures = measureTimeSignatures,
                            rehearsalSections = rehearsalSections,
                            maxMeasureCount = maxMeasureCount,
                            effectiveMeasureNumber = effectiveMeasureNumber,
                            activeDetailIssue = activeDetailIssue,
                            scoreViewMode = scoreViewMode,
                            pianoRollContour = pianoRollContour,
                            pianoRollZoom = pianoRollZoom,
                            onPianoRollZoomChange = { pianoRollZoom = it },
                            showMinimap = showMinimapInPrimaryPane,
                            isSplitPane = false,
                            callbacks = callbacks,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )

                        if (effectiveMeasureNumber != null) {
                            MeasureDetailSheet(
                                measureNumber = effectiveMeasureNumber,
                                measureDiagnostic = selectedMeasureDiag,
                                measureIssues = issuesForSelectedMeasure,
                                activeIssue = activeDetailIssue,
                                parts = effectiveScoreDoc?.parts.orEmpty(),
                                hasScoreReference = effectiveScoreDoc != null,
                                playback = state.playback,
                                playbackAvailable = !state.isArchivedReport,
                                preferFlats = selectedMeasurePreferFlats,
                                isActiveIssueResolved = activeDetailIssue != null && activeDetailIssue.id in state.resolvedIssueIds,
                                chordGuide = chordGuide,
                                timeSignature = selectedMeasureTimeSignature,
                                isSplitPane = false,
                                portraitMaxHeight = portraitSheetMaxHeight,
                                isExpanded = isDetailExpanded,
                                onToggleExpand = { isDetailExpanded = !isDetailExpanded },
                                hasPrevNextIssues = filteredIssues.isNotEmpty(),
                                onJumpToPrevIssue = callbacks.onJumpToPrevIssue,
                                onJumpToNextIssue = callbacks.onJumpToNextIssue,
                                onToggleIssueResolved = callbacks.onToggleIssueResolved,
                                onSelectIssue = callbacks.onSelectIssue,
                                onDismiss = callbacks.onDismissSelection,
                                onTogglePlayPause = callbacks.onTogglePlayPause,
                                onSelectPlaybackSource = callbacks.onSelectPlaybackSource,
                                onToggleReferencePart = callbacks.onToggleReferencePart,
                                onClearReferenceParts = callbacks.onClearReferenceParts,
                                onSelectPlaybackSpeed = callbacks.onSelectPlaybackSpeed
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedbackTopHeaderRow(
    report: AnalysisReport?,
    isArchivedReport: Boolean,
    harmonyTotalCount: Int,
    rhythmTotalCount: Int,
    isSettingsExpanded: Boolean,
    hasCustomDisplaySettings: Boolean,
    onNavigateHome: () -> Unit,
    onToggleSettings: () -> Unit,
    onShareReport: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SwissColors.White)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // ← 戻る
        Row(
            modifier = Modifier
                .border(1.dp, SwissColors.Hairline)
                .background(SwissColors.White)
                .clickable(onClick = onNavigateHome)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ChevronLeftIcon(color = SwissColors.Ink, size = 12.dp)
            Text(
                text = "戻る",
                style = MaterialTheme.typography.labelMedium,
                color = SwissColors.Ink,
                maxLines = 1,
                softWrap = false
            )
        }

        // Song title + compact pill `和声X / リズムY`
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = report?.scoreTitle?.takeIf { it.isNotBlank() }
                    ?: report?.audioFileName
                    ?: "診断結果",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = SwissColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (report != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "和声${harmonyTotalCount} / リズム${rhythmTotalCount}",
                        style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.SemiBold),
                        color = if (harmonyTotalCount + rhythmTotalCount > 0) SwissColors.SwissRed else SwissColors.InkSecondary,
                        modifier = Modifier
                            .border(1.dp, SwissColors.Hairline)
                            .background(SwissColors.NeutralSurface)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                        maxLines = 1,
                        softWrap = false
                    )
                    if (isArchivedReport) {
                        Text(
                            text = "履歴",
                            style = MaterialTheme.typography.labelSmall,
                            color = SwissColors.InkMuted,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        // `表示設定` expandable toggle button (highlights Swiss Red when filter or custom Top-N active)
        Row(
            modifier = Modifier
                .testTag("display_settings_toggle")
                .border(
                    1.dp,
                    when {
                        isSettingsExpanded -> SwissColors.Ink
                        hasCustomDisplaySettings -> SwissColors.SwissRed
                        else -> SwissColors.Ink
                    }
                )
                .background(if (isSettingsExpanded) SwissColors.Ink else SwissColors.White)
                .clickable(onClick = onToggleSettings)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "表示設定",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = when {
                    isSettingsExpanded -> SwissColors.White
                    hasCustomDisplaySettings -> SwissColors.SwissRed
                    else -> SwissColors.Ink
                },
                maxLines = 1,
                softWrap = false
            )
            CollapsibleChevronIcon(
                expanded = isSettingsExpanded,
                color = when {
                    isSettingsExpanded -> SwissColors.White
                    hasCustomDisplaySettings -> SwissColors.SwissRed
                    else -> SwissColors.Ink
                },
                size = 9.dp
            )
        }

        // `共有`
        if (report != null) {
            Box(
                modifier = Modifier
                    .border(1.dp, SwissColors.Ink)
                    .background(SwissColors.White)
                    .clickable(onClick = onShareReport)
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "共有",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun DisplaySettingsDrawer(
    report: AnalysisReport?,
    state: ClinicUiState,
    harmonyTotalCount: Int,
    rhythmTotalCount: Int,
    filteredCount: Int,
    totalIssueCount: Int,
    orderedPartNames: List<String>,
    resolvedCount: Int,
    maxHeightDp: androidx.compose.ui.unit.Dp,
    includeLoopBar: Boolean,
    effectiveMeasureNumber: Int?,
    maxMeasureCount: Int,
    hasScoreReference: Boolean,
    callbacks: ClinicUiCallbacks
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SwissColors.White)
            .heightIn(max = maxHeightDp)
            .verticalScroll(rememberScrollState())
    ) {
        TopNIssueLimitSlider(
            filterState = state.filterState,
            harmonyTotalCount = harmonyTotalCount,
            rhythmTotalCount = rhythmTotalCount,
            filteredCount = filteredCount,
            totalIssueCount = totalIssueCount,
            onUpdateFilter = callbacks.onUpdateFilter
        )
        SwissHairlineDivider()

        IssueFilterStrip(
            filterState = state.filterState,
            partNames = orderedPartNames,
            resolvedCount = resolvedCount,
            totalIssueCount = totalIssueCount,
            onUpdateFilter = callbacks.onUpdateFilter
        )
        SwissHairlineDivider()

        if (report != null) {
            ReportSummaryStrip(
                report = report,
                isArchivedReport = state.isArchivedReport
            )
            SwissHairlineDivider()

            state.takeComparison?.let { comparison ->
                TakeComparisonBanner(comparison = comparison)
                SwissHairlineDivider()
            }

            if (report.warnings.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SwissColors.SwissRedTint)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    report.warnings.forEach { warning ->
                        Text(
                            text = warning,
                            style = MaterialTheme.typography.labelSmall,
                            color = SwissColors.SwissRed
                        )
                    }
                }
                SwissHairlineDivider(color = SwissColors.SwissRed)
            }
        }

        if (includeLoopBar) {
            MeasureRangeLoopBar(
                playback = state.playback,
                selectedMeasureNumber = effectiveMeasureNumber,
                maxMeasure = maxMeasureCount,
                hasScoreReference = hasScoreReference,
                onSetLoopRange = callbacks.onSetLoopRange,
                onClearLoopRange = callbacks.onClearLoopRange,
                onToggleRangePlayback = callbacks.onToggleRangePlayback,
                onSelectPlaybackSource = callbacks.onSelectPlaybackSource
            )
            SwissHairlineDivider()
        }
    }
}

@Composable
private fun PlaybackQuickNavBar(
    playback: PlaybackUiState,
    audioAvailable: Boolean,
    hasVisibleIssues: Boolean,
    showScoreViewToggle: Boolean,
    scoreViewMode: ScoreViewMode,
    onSelectScoreViewMode: (ScoreViewMode) -> Unit,
    showLoopToggle: Boolean,
    isLoopExpanded: Boolean,
    onToggleLoopExpanded: () -> Unit,
    showMinimapToggle: Boolean,
    isMinimapExpanded: Boolean,
    onToggleMinimapExpanded: () -> Unit,
    onToggleFullSongPlayback: () -> Unit,
    onJumpToPrevIssue: () -> Unit,
    onJumpToNextIssue: () -> Unit
) {
    val isPlaying = playback.isPlaying
    val hasActiveLoop = playback.loopStartMeasure != null || playback.isRangeLoopActive

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SwissColors.White)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (audioAvailable) {
            Row(
                modifier = Modifier
                    .testTag("full_song_play_button")
                    .background(if (isPlaying) SwissColors.SwissRed else SwissColors.Ink)
                    .clickable(onClick = onToggleFullSongPlayback)
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (isPlaying) {
                    StopIcon(color = SwissColors.White, size = 10.dp)
                } else {
                    PlayIcon(color = SwissColors.White, size = 10.dp)
                }
                Text(
                    text = if (isPlaying) "停止して確認" else "全曲再生",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.White,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        // Prev / Next Issue Jump buttons
        Row(
            modifier = Modifier
                .border(1.dp, if (hasVisibleIssues) SwissColors.Ink else SwissColors.Hairline)
                .background(SwissColors.White),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .testTag("prev_issue_button")
                    .clickable(enabled = hasVisibleIssues, onClick = onJumpToPrevIssue)
                    .padding(horizontal = 7.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                ChevronLeftIcon(
                    color = if (hasVisibleIssues) SwissColors.Ink else SwissColors.InkMuted,
                    size = 10.dp
                )
                Text(
                    text = "前の指摘",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (hasVisibleIssues) SwissColors.Ink else SwissColors.InkMuted,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(18.dp)
                    .background(if (hasVisibleIssues) SwissColors.Ink else SwissColors.Hairline)
            )
            Row(
                modifier = Modifier
                    .testTag("next_issue_button")
                    .clickable(enabled = hasVisibleIssues, onClick = onJumpToNextIssue)
                    .padding(horizontal = 7.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = "次の指摘",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (hasVisibleIssues) SwissColors.Ink else SwissColors.InkMuted,
                    maxLines = 1,
                    softWrap = false
                )
                ChevronRightIcon(
                    color = if (hasVisibleIssues) SwissColors.Ink else SwissColors.InkMuted,
                    size = 10.dp
                )
            }
        }

        // Compact 2-segment toggle: `ピアノロール | 五線譜`
        if (showScoreViewToggle) {
            Row(
                modifier = Modifier
                    .testTag("score_view_mode_toggle")
                    .border(1.dp, SwissColors.Ink)
                    .background(SwissColors.White),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val isPianoRoll = scoreViewMode == ScoreViewMode.PIANO_ROLL
                Box(
                    modifier = Modifier
                        .background(if (isPianoRoll) SwissColors.Ink else SwissColors.White)
                        .clickable { onSelectScoreViewMode(ScoreViewMode.PIANO_ROLL) }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "ピアノロール",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (isPianoRoll) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (isPianoRoll) SwissColors.White else SwissColors.Ink,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(20.dp)
                        .background(SwissColors.Ink)
                )
                Box(
                    modifier = Modifier
                        .background(if (!isPianoRoll) SwissColors.Ink else SwissColors.White)
                        .clickable { onSelectScoreViewMode(ScoreViewMode.STAFF) }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "五線譜",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (!isPianoRoll) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (!isPianoRoll) SwissColors.White else SwissColors.Ink,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        if (showLoopToggle) {
            Row(
                modifier = Modifier
                    .testTag("loop_range_toggle")
                    .border(
                        1.dp,
                        when {
                            playback.isRangeLoopActive -> SwissColors.SwissRed
                            isLoopExpanded -> SwissColors.Ink
                            hasActiveLoop -> SwissColors.SwissRed
                            else -> SwissColors.Hairline
                        }
                    )
                    .background(
                        when {
                            playback.isRangeLoopActive -> SwissColors.SwissRed
                            isLoopExpanded -> SwissColors.Ink
                            else -> SwissColors.White
                        }
                    )
                    .clickable(onClick = onToggleLoopExpanded)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "ループ範囲",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = when {
                        playback.isRangeLoopActive || isLoopExpanded -> SwissColors.White
                        hasActiveLoop -> SwissColors.SwissRed
                        else -> SwissColors.Ink
                    },
                    maxLines = 1,
                    softWrap = false
                )
                CollapsibleChevronIcon(
                    expanded = isLoopExpanded,
                    color = when {
                        playback.isRangeLoopActive || isLoopExpanded -> SwissColors.White
                        hasActiveLoop -> SwissColors.SwissRed
                        else -> SwissColors.Ink
                    },
                    size = 8.dp
                )
            }
        }

        if (showMinimapToggle) {
            Row(
                modifier = Modifier
                    .testTag("minimap_toggle")
                    .border(1.dp, if (isMinimapExpanded) SwissColors.Ink else SwissColors.Hairline)
                    .background(if (isMinimapExpanded) SwissColors.Ink else SwissColors.White)
                    .clickable(onClick = onToggleMinimapExpanded)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "全体マップ",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isMinimapExpanded) SwissColors.White else SwissColors.Ink,
                    maxLines = 1,
                    softWrap = false
                )
                CollapsibleChevronIcon(
                    expanded = isMinimapExpanded,
                    color = if (isMinimapExpanded) SwissColors.White else SwissColors.Ink,
                    size = 8.dp
                )
            }
        }
    }
}

@Composable
private fun TopNIssueLimitSlider(
    filterState: FeedbackFilterState,
    harmonyTotalCount: Int,
    rhythmTotalCount: Int,
    filteredCount: Int,
    totalIssueCount: Int,
    onUpdateFilter: (FeedbackFilterState) -> Unit
) {
    val minLimit = 5
    val maxCategoryCount = maxOf(harmonyTotalCount, rhythmTotalCount, DEFAULT_MAX_ISSUES_PER_CATEGORY)
    val sliderMax = maxCategoryCount + 1
    val currentLimit = filterState.maxIssuesPerCategory
    val sliderPos = (currentLimit ?: sliderMax).coerceIn(minLimit, sliderMax).toFloat()
    val isStandardSelected = currentLimit == DEFAULT_MAX_ISSUES_PER_CATEGORY
    val isAllSelected = currentLimit == null

    val readoutText = if (currentLimit == null) {
        "表示件数上限: 全件（${totalIssueCount}件）"
    } else {
        "表示件数上限: 和声・リズム各${currentLimit}件（表示 ${filteredCount} / 全${totalIssueCount}件）"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SwissColors.NeutralSurface)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = readoutText,
                style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                color = SwissColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 8.dp)
            ) {
                SwissFilterChip(
                    label = "標準(各10件)",
                    selected = isStandardSelected,
                    onClick = {
                        onUpdateFilter(filterState.copy(maxIssuesPerCategory = DEFAULT_MAX_ISSUES_PER_CATEGORY))
                    }
                )
                SwissFilterChip(
                    label = "全件",
                    selected = isAllSelected,
                    onClick = {
                        onUpdateFilter(filterState.copy(maxIssuesPerCategory = null))
                    },
                    accentWhenSelected = true
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "5件",
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = SwissColors.InkSecondary,
                maxLines = 1
            )
            Slider(
                value = sliderPos,
                onValueChange = { rawValue ->
                    if (!rawValue.isFinite()) return@Slider
                    val rounded = rawValue.roundToInt().coerceIn(minLimit, sliderMax)
                    val nextLimit = if (rounded >= sliderMax) null else rounded
                    if (nextLimit != filterState.maxIssuesPerCategory) {
                        onUpdateFilter(filterState.copy(maxIssuesPerCategory = nextLimit))
                    }
                },
                valueRange = minLimit.toFloat()..sliderMax.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = SwissColors.SwissRed,
                    activeTrackColor = SwissColors.Ink,
                    inactiveTrackColor = SwissColors.Hairline,
                    activeTickColor = Color.Transparent,
                    inactiveTickColor = Color.Transparent
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(28.dp)
                    .testTag("top_n_issue_slider")
            )
            Text(
                text = "全件",
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = SwissColors.InkSecondary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun FeedbackPrimaryPane(
    state: ClinicUiState,
    report: AnalysisReport?,
    effectiveScoreDoc: ScoreDocument?,
    effectivePdfBitmap: android.graphics.Bitmap?,
    effectivePdfTotalPages: Int,
    allIssues: List<ClinicIssue>,
    filteredIssues: List<ClinicIssue>,
    measureTimeSignatures: Map<Int, TimeSignature>,
    rehearsalSections: List<RehearsalSectionTarget>,
    maxMeasureCount: Int,
    effectiveMeasureNumber: Int?,
    activeDetailIssue: ClinicIssue?,
    scoreViewMode: ScoreViewMode,
    pianoRollContour: List<PianoRollContourPoint>,
    pianoRollZoom: Float,
    onPianoRollZoomChange: (Float) -> Unit,
    showMinimap: Boolean,
    isSplitPane: Boolean,
    callbacks: ClinicUiCallbacks,
    modifier: Modifier = Modifier
) {
    val livePlayingMeasure = if (state.playback.isPlaying) {
        state.playback.currentPlayingMeasure
    } else {
        null
    }
    val activeLoopIntRange = if (state.playback.loopStartMeasure != null && state.playback.loopEndMeasure != null) {
        val lo = minOf(state.playback.loopStartMeasure, state.playback.loopEndMeasure)
        val hi = maxOf(state.playback.loopStartMeasure, state.playback.loopEndMeasure)
        lo..hi
    } else {
        null
    }
    val activeSelectedPartId = remember(effectiveScoreDoc, state.filterState.partFilter) {
        val filterName = state.filterState.partFilter?.trim()?.takeIf { it.isNotEmpty() } ?: return@remember null
        effectiveScoreDoc?.parts?.firstOrNull { part ->
            part.name.equals(filterName, ignoreCase = true) ||
                part.shortName.equals(filterName, ignoreCase = true) ||
                part.id.equals(filterName, ignoreCase = true)
        }?.id
    }

    Column(modifier = modifier) {
        if (showMinimap) {
            SongMinimapScrubber(
                totalMeasures = maxMeasureCount,
                issues = filteredIssues,
                selectedMeasureNumber = effectiveMeasureNumber,
                currentPlayingMeasure = livePlayingMeasure,
                loopStartMeasure = state.playback.loopStartMeasure,
                loopEndMeasure = state.playback.loopEndMeasure,
                rehearsalSections = rehearsalSections,
                onSelectMeasure = callbacks.onSelectMeasure
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when (state.activeFeedbackTab) {
                FeedbackTab.SCORE_CANVAS -> {
                    val scoreDoc = effectiveScoreDoc
                    if (scoreDoc != null) {
                        if (scoreViewMode == ScoreViewMode.PIANO_ROLL) {
                            PianoRollCanvas(
                                score = scoreDoc,
                                issues = filteredIssues,
                                contourPoints = pianoRollContour,
                                selectedMeasureNumber = effectiveMeasureNumber,
                                selectedIssueId = activeDetailIssue?.id,
                                loopRange = activeLoopIntRange,
                                playheadScoreSec = state.playback.currentScorePlayheadSec,
                                isPlaying = state.playback.isPlaying,
                                zoomLevel = pianoRollZoom,
                                onZoomChange = onPianoRollZoomChange,
                                selectedPartId = activeSelectedPartId,
                                onSelectMeasure = callbacks.onSelectMeasure,
                                onSelectIssue = callbacks.onSelectIssue
                            )
                        } else {
                            InteractiveScoreCanvas(
                                score = scoreDoc,
                                issues = filteredIssues,
                                selectedMeasureNumber = effectiveMeasureNumber,
                                selectedIssueId = activeDetailIssue?.id,
                                playback = state.playback,
                                onSelectMeasure = callbacks.onSelectMeasure,
                                onSelectIssue = callbacks.onSelectIssue
                            )
                        }
                    } else {
                        NoScoreCanvasFallback(
                            isArchivedReport = state.isArchivedReport,
                            onJumpToAnalytics = { callbacks.onSelectFeedbackTab(FeedbackTab.ANALYTICS) },
                            onJumpToIssueList = { callbacks.onSelectFeedbackTab(FeedbackTab.ISSUE_LIST) },
                            onPickScore = callbacks.onNavigateHome
                        )
                    }
                }

                FeedbackTab.PDF_OVERLAY -> {
                    PdfOverlayViewer(
                        pageBitmap = effectivePdfBitmap,
                        currentPage = if (state.isArchivedReport) 0 else state.pdfCurrentPage,
                        totalPages = effectivePdfTotalPages,
                        pageLayouts = if (state.isArchivedReport) emptyList() else report?.pageLayouts.orEmpty(),
                        issues = filteredIssues,
                        selectedMeasureNumber = effectiveMeasureNumber,
                        currentPlayingMeasure = livePlayingMeasure,
                        loopStartMeasure = state.playback.loopStartMeasure,
                        loopEndMeasure = state.playback.loopEndMeasure,
                        rehearsalSections = rehearsalSections,
                        onSelectPage = { page ->
                            if (!state.isArchivedReport) {
                                callbacks.onSelectPdfPage(page)
                            }
                        },
                        onSelectMeasure = callbacks.onSelectMeasure,
                        onPickPdf = if (state.isArchivedReport) null else callbacks.onPickPdf,
                        isArchivedReport = state.isArchivedReport
                    )
                }

                FeedbackTab.ANALYTICS -> {
                    if (report != null) {
                        AnalyticsChartsView(
                            report = report,
                            scoreDocument = effectiveScoreDoc,
                            selectedMeasureNumber = effectiveMeasureNumber,
                            onJumpToMeasure = { measure ->
                                callbacks.onSelectMeasure(measure)
                                if (effectiveScoreDoc != null) {
                                    callbacks.onSelectFeedbackTab(FeedbackTab.SCORE_CANVAS)
                                }
                            },
                            onSelectPartFilter = { partName ->
                                callbacks.onUpdateFilter(state.filterState.copy(partFilter = partName))
                                callbacks.onSelectFeedbackTab(
                                    if (effectiveScoreDoc != null) {
                                        FeedbackTab.SCORE_CANVAS
                                    } else {
                                        FeedbackTab.ISSUE_LIST
                                    }
                                )
                            }
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                text = "解析結果がありません。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SwissColors.InkSecondary
                            )
                        }
                    }
                }

                FeedbackTab.ISSUE_LIST -> {
                    IssueListViewport(
                        issues = filteredIssues,
                        measureTimeSignatures = measureTimeSignatures,
                        selectedIssueId = activeDetailIssue?.id,
                        resolvedIssueIds = state.resolvedIssueIds,
                        onTapIssue = { issue ->
                            callbacks.onSelectIssue(issue)
                            if (!isSplitPane && effectiveScoreDoc != null) {
                                callbacks.onSelectFeedbackTab(FeedbackTab.SCORE_CANVAS)
                            }
                        },
                        onToggleIssueResolved = callbacks.onToggleIssueResolved
                    )
                }
            }
        }

        // Live Playback Status Banner right beneath Piano-Roll / Score / PDF when playing with no detail sheet open
        if (state.playback.isPlaying &&
            effectiveMeasureNumber == null &&
            (state.activeFeedbackTab == FeedbackTab.SCORE_CANVAS || state.activeFeedbackTab == FeedbackTab.PDF_OVERLAY)
        ) {
            val playingMeasure = state.playback.currentPlayingMeasure
            val hasIssueInPlayingMeasure = playingMeasure != null && (
                filteredIssues.any { it.measureNumber == playingMeasure } ||
                    allIssues.any { it.measureNumber == playingMeasure }
                )
            LivePlaybackStatusBanner(
                playingMeasure = playingMeasure,
                hasIssueInMeasure = hasIssueInPlayingMeasure,
                onTapStopAndInspect = callbacks.onToggleFullSongPlayback
            )
        }
    }
}

@Composable
private fun LivePlaybackStatusBanner(
    playingMeasure: Int?,
    hasIssueInMeasure: Boolean,
    onTapStopAndInspect: () -> Unit
) {
    val labelText = when {
        playingMeasure != null && hasIssueInMeasure ->
            "再生中: ${ClinicFormatters.formatMeasureIndex(playingMeasure)} — 指摘あり（停止して詳細確認）"
        playingMeasure != null ->
            "再生中: ${ClinicFormatters.formatMeasureIndex(playingMeasure)}（タップで停止して確認）"
        else ->
            "再生中（タップで停止して確認）"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("live_playback_status_banner")
    ) {
        SwissHairlineDivider(
            color = if (hasIssueInMeasure) SwissColors.SwissRed else SwissColors.Ink,
            thickness = 1.5.dp
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (hasIssueInMeasure) SwissColors.SwissRedTint else SwissColors.NeutralSurface)
                .clickable(onClick = onTapStopAndInspect)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .background(if (hasIssueInMeasure) SwissColors.SwissRed else SwissColors.Ink)
                    .padding(5.dp),
                contentAlignment = Alignment.Center
            ) {
                StopIcon(color = SwissColors.White, size = 9.dp)
            }
            Text(
                text = labelText,
                style = MaterialTheme.typography.labelMedium.tabular().copy(
                    fontWeight = FontWeight.Bold
                ),
                color = if (hasIssueInMeasure) SwissColors.SwissRed else SwissColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SplitPaneSelectionPrompt(
    totalIssues: Int,
    criticalCount: Int,
    resolvedCount: Int
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SwissColors.NeutralSurface)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "コンダクターデスク詳細",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = SwissColors.Ink
        )
        SwissHairlineDivider()
        Text(
            text = "左の一覧から指摘事項をタップすると、ここに小節詳細・純正律ボイシングガイド・A/B比較再生パネルが表示されます。",
            style = MaterialTheme.typography.bodySmall,
            color = SwissColors.InkSecondary
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SwissColors.Hairline)
                .background(SwissColors.White)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "表示中",
                    style = MaterialTheme.typography.labelSmall,
                    color = SwissColors.InkMuted
                )
                Text(
                    text = "${totalIssues}件",
                    style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "重大",
                    style = MaterialTheme.typography.labelSmall,
                    color = SwissColors.InkMuted
                )
                Text(
                    text = "${criticalCount}件",
                    style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                    color = if (criticalCount > 0) SwissColors.SwissRed else SwissColors.Ink
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "確認済",
                    style = MaterialTheme.typography.labelSmall,
                    color = SwissColors.InkMuted
                )
                Text(
                    text = "${resolvedCount}件",
                    style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink
                )
            }
        }
    }
}

@Composable
private fun MeasureRangeLoopBar(
    playback: PlaybackUiState,
    selectedMeasureNumber: Int?,
    maxMeasure: Int,
    hasScoreReference: Boolean,
    onSetLoopRange: (Int, Int) -> Unit,
    onClearLoopRange: () -> Unit,
    onToggleRangePlayback: () -> Unit,
    onSelectPlaybackSource: (PlaybackSourceUi) -> Unit
) {
    val safeMax = maxMeasure.coerceAtLeast(1)
    val hasExplicitRange = playback.loopStartMeasure != null && playback.loopEndMeasure != null
    val isRangePlaying = playback.isPlaying && playback.isRangeLoopActive
    val anchorMeasure = (selectedMeasureNumber ?: playback.loopStartMeasure ?: 1).coerceIn(1, safeMax)
    val startMeasure = (playback.loopStartMeasure ?: anchorMeasure).coerceIn(1, safeMax)
    val maxReachableEnd = minOf(safeMax, startMeasure + AnalysisCoordinator.MAX_LOOP_RANGE_MEASURES - 1)
    val endMeasure = (playback.loopEndMeasure ?: (startMeasure + 3).coerceAtMost(maxReachableEnd))
        .coerceIn(startMeasure, maxReachableEnd)

    val canDecStart = startMeasure > 1
    val canIncStart = startMeasure < endMeasure
    val canDecEnd = endMeasure > startMeasure
    val canIncEnd = endMeasure < maxReachableEnd

    val expandedStart = (startMeasure - 1).coerceAtLeast(1)
    val expandedEnd = (endMeasure + 1).coerceAtMost(
        minOf(safeMax, expandedStart + AnalysisCoordinator.MAX_LOOP_RANGE_MEASURES - 1)
    )
    val canExpandBoth = (endMeasure - startMeasure + 1) < AnalysisCoordinator.MAX_LOOP_RANGE_MEASURES &&
        (expandedStart < startMeasure || expandedEnd > endMeasure)
    val canShrinkBoth = endMeasure > startMeasure

    val sourceShortLabel = when {
        !hasScoreReference -> "録音"
        playback.source == PlaybackSourceUi.RECORDING -> "録音"
        playback.source == PlaybackSourceUi.MIX -> "重ね"
        else -> "お手本"
    }
    val nextSource = when (playback.source) {
        PlaybackSourceUi.RECORDING -> PlaybackSourceUi.MIX
        PlaybackSourceUi.MIX -> PlaybackSourceUi.REFERENCE
        PlaybackSourceUi.REFERENCE -> PlaybackSourceUi.RECORDING
    }

    val rangeLabel = ClinicFormatters.formatMeasureRange(startMeasure, endMeasure)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SwissColors.NeutralSurface)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Row A: Primary loop playback CTA (`1〜4小節をループ再生` / `ループ停止`) + audio source + clear
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .testTag("loop_range_play_button")
                    .semantics {
                        contentDescription = if (isRangePlaying) "小節ループ再生を停止" else "小節ループ再生を開始"
                    }
                    .background(if (isRangePlaying) SwissColors.SwissRed else SwissColors.Ink)
                    .clickable(onClick = onToggleRangePlayback)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                if (isRangePlaying) {
                    StopIcon(color = SwissColors.White, size = 10.dp)
                } else {
                    PlayIcon(color = SwissColors.White, size = 10.dp)
                }
                Text(
                    text = if (isRangePlaying) "ループ停止" else "${rangeLabel}をループ再生",
                    style = MaterialTheme.typography.labelMedium.tabular().copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }

            // Quick 3-way playback mode indicator (`録音 / 重ね / お手本`)
            Box(
                modifier = Modifier
                    .border(
                        1.dp,
                        if (hasScoreReference && playback.source == PlaybackSourceUi.MIX) SwissColors.SwissRed else SwissColors.Ink
                    )
                    .background(
                        when {
                            !hasScoreReference -> SwissColors.White
                            playback.source == PlaybackSourceUi.MIX -> SwissColors.SwissRed
                            playback.source == PlaybackSourceUi.REFERENCE -> SwissColors.Ink
                            else -> SwissColors.White
                        }
                    )
                    .clickable(enabled = hasScoreReference) {
                        onSelectPlaybackSource(nextSource)
                    }
                    .padding(horizontal = 8.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = sourceShortLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = when {
                        !hasScoreReference -> SwissColors.InkSecondary
                        playback.source == PlaybackSourceUi.RECORDING -> SwissColors.Ink
                        else -> SwissColors.White
                    },
                    maxLines = 1,
                    softWrap = false
                )
            }

            if (hasExplicitRange) {
                Box(
                    modifier = Modifier
                        .border(1.dp, SwissColors.Hairline)
                        .background(SwissColors.White)
                        .clickable(onClick = onClearLoopRange)
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "解除",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = SwissColors.InkSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        // Row B: Two-endpoint steppers (`開始` / `終了`) + quick expansion/shrinking pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MeasureEndpointStepper(
                label = "開始",
                measureNumber = startMeasure,
                canDecrease = canDecStart,
                canIncrease = canIncStart,
                decreaseContentDescription = "開始小節を1小節前にする",
                increaseContentDescription = "開始小節を1小節後ろにする",
                onDecrease = {
                    val nextStart = (startMeasure - 1).coerceAtLeast(1)
                    val nextEnd = minOf(endMeasure, nextStart + AnalysisCoordinator.MAX_LOOP_RANGE_MEASURES - 1)
                    onSetLoopRange(nextStart, nextEnd)
                },
                onIncrease = {
                    onSetLoopRange((startMeasure + 1).coerceAtMost(endMeasure), endMeasure)
                }
            )

            MeasureEndpointStepper(
                label = "終了",
                measureNumber = endMeasure,
                canDecrease = canDecEnd,
                canIncrease = canIncEnd,
                decreaseContentDescription = "終了小節を1小節前にする",
                increaseContentDescription = "終了小節を1小節後ろにする",
                onDecrease = {
                    onSetLoopRange(startMeasure, (endMeasure - 1).coerceAtLeast(startMeasure))
                },
                onIncrease = {
                    onSetLoopRange(startMeasure, (endMeasure + 1).coerceAtMost(maxReachableEnd))
                }
            )

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(22.dp)
                    .background(SwissColors.Hairline)
            )

            LoopQuickActionPill(
                label = "前後+1小節",
                enabled = canExpandBoth,
                onClick = { onSetLoopRange(expandedStart, expandedEnd) }
            )
            LoopQuickActionPill(
                label = "前後-1小節",
                enabled = canShrinkBoth,
                onClick = {
                    if (endMeasure - startMeasure >= 2) {
                        onSetLoopRange(startMeasure + 1, endMeasure - 1)
                    } else {
                        onSetLoopRange(startMeasure, startMeasure)
                    }
                }
            )
            LoopQuickActionPill(
                label = "現在小節だけ",
                enabled = true,
                onClick = { onSetLoopRange(anchorMeasure, anchorMeasure) }
            )
        }
    }
}

@Composable
private fun MeasureEndpointStepper(
    label: String,
    measureNumber: Int,
    canDecrease: Boolean,
    canIncrease: Boolean,
    decreaseContentDescription: String,
    increaseContentDescription: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = SwissColors.InkSecondary,
            maxLines = 1,
            softWrap = false
        )
        Row(
            modifier = Modifier
                .border(1.dp, SwissColors.Ink)
                .background(SwissColors.White),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .semantics { contentDescription = decreaseContentDescription }
                    .clickable(enabled = canDecrease, onClick = onDecrease)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                ChevronLeftIcon(
                    color = if (canDecrease) SwissColors.Ink else SwissColors.InkMuted,
                    size = 10.dp
                )
            }
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(20.dp)
                    .background(SwissColors.Hairline)
            )
            Text(
                text = ClinicFormatters.formatMeasureIndex(measureNumber),
                style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                color = SwissColors.Ink,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(20.dp)
                    .background(SwissColors.Hairline)
            )
            Box(
                modifier = Modifier
                    .semantics { contentDescription = increaseContentDescription }
                    .clickable(enabled = canIncrease, onClick = onIncrease)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                ChevronRightIcon(
                    color = if (canIncrease) SwissColors.Ink else SwissColors.InkMuted,
                    size = 10.dp
                )
            }
        }
    }
}

@Composable
private fun LoopQuickActionPill(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .border(1.dp, if (enabled) SwissColors.Ink else SwissColors.Hairline)
            .background(SwissColors.White)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.SemiBold),
            color = if (enabled) SwissColors.Ink else SwissColors.InkMuted,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun ReportSummaryStrip(
    report: AnalysisReport,
    isArchivedReport: Boolean = false
) {
    val harmonyCount = report.issues.count { it.category == IssueCategory.HARMONY }
    val rhythmCount = report.issues.count { it.category == IssueCategory.RHYTHM }

    val driftText = report.overallPitchDriftCents?.let {
        ClinicFormatters.formatPitchShortHumanJa(it)
    } ?: "--"
    val avgBpm = report.averageBpm
    val expBpm = report.expectedBpm
    val bpmText = when {
        avgBpm != null && expBpm != null ->
            "${ClinicFormatters.formatBpm(avgBpm)} / ${ClinicFormatters.formatBpm(expBpm)}"
        avgBpm != null -> ClinicFormatters.formatBpm(avgBpm)
        else -> "--"
    }
    val modeLabel = ClinicFormatters.analysisModeLabelJa(report.mode)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SwissColors.White)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.NeutralSurface)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (isArchivedReport) "$modeLabel・履歴アーカイブ" else modeLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = SwissColors.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "全${report.totalMeasures}小節",
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = SwissColors.InkMuted,
                maxLines = 1
            )
        }
        SwissHairlineDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.White)
        ) {
            SummaryMetricCell(
                label = "全体ピッチ",
                value = driftText,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(44.dp)
                    .background(SwissColors.Hairline)
            )
            SummaryMetricCell(
                label = "平均 / 基準BPM",
                value = bpmText,
                modifier = Modifier.weight(1.35f)
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(44.dp)
                    .background(SwissColors.Hairline)
            )
            SummaryMetricCell(
                label = "和声",
                value = "${harmonyCount}件",
                highlight = harmonyCount > 0,
                modifier = Modifier.weight(0.75f)
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(44.dp)
                    .background(SwissColors.Hairline)
            )
            SummaryMetricCell(
                label = "リズム",
                value = "${rhythmCount}件",
                highlight = rhythmCount > 0,
                modifier = Modifier.weight(0.75f)
            )
        }
    }
}

@Composable
private fun TakeComparisonBanner(comparison: TakeComparisonSummary) {
    val scoreDeltaColor = if (comparison.healthScoreDelta < 0) SwissColors.SwissRed else SwissColors.Ink
    val issueDeltaColor = if (comparison.totalIssuesDelta > 0) SwissColors.SwissRed else SwissColors.Ink

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SwissColors.NeutralSurface)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "前回比較",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = SwissColors.White,
            modifier = Modifier
                .background(SwissColors.Ink)
                .padding(horizontal = 5.dp, vertical = 2.dp)
        )
        Text(
            text = comparison.headlineJa,
            style = MaterialTheme.typography.labelMedium.tabular(),
            color = SwissColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = ClinicFormatters.formatSignedDelta(comparison.healthScoreDelta, "点"),
            style = MaterialTheme.typography.labelMedium.tabular().copy(fontWeight = FontWeight.Bold),
            color = scoreDeltaColor,
            maxLines = 1
        )
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(12.dp)
                .background(SwissColors.Hairline)
        )
        Text(
            text = ClinicFormatters.formatSignedDelta(comparison.totalIssuesDelta, "件"),
            style = MaterialTheme.typography.labelMedium.tabular().copy(fontWeight = FontWeight.Bold),
            color = issueDeltaColor,
            maxLines = 1
        )
    }
}

@Composable
private fun SummaryMetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    highlight: Boolean = false
) {
    Column(
        modifier = modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = SwissColors.InkMuted,
            maxLines = 1
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.Bold),
            color = if (highlight) SwissColors.SwissRed else SwissColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun IssueFilterStrip(
    filterState: FeedbackFilterState,
    partNames: List<String>,
    resolvedCount: Int,
    totalIssueCount: Int,
    onUpdateFilter: (FeedbackFilterState) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SwissColors.White)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SwissFilterChip(
            label = "すべて",
            selected = !filterState.isActive,
            onClick = {
                onUpdateFilter(
                    filterState.copy(
                        categoryFilter = null,
                        severityFilter = null,
                        partFilter = null,
                        unresolvedOnly = false
                    )
                )
            }
        )
        SwissFilterChip(
            label = "和声",
            selected = filterState.categoryFilter == IssueCategory.HARMONY,
            onClick = {
                val next = if (filterState.categoryFilter == IssueCategory.HARMONY) null else IssueCategory.HARMONY
                onUpdateFilter(filterState.copy(categoryFilter = next))
            }
        )
        SwissFilterChip(
            label = "リズム",
            selected = filterState.categoryFilter == IssueCategory.RHYTHM,
            onClick = {
                val next = if (filterState.categoryFilter == IssueCategory.RHYTHM) null else IssueCategory.RHYTHM
                onUpdateFilter(filterState.copy(categoryFilter = next))
            }
        )
        SwissFilterChip(
            label = "重大のみ",
            selected = filterState.severityFilter == IssueSeverity.CRITICAL,
            onClick = {
                val next = if (filterState.severityFilter == IssueSeverity.CRITICAL) null else IssueSeverity.CRITICAL
                onUpdateFilter(filterState.copy(severityFilter = next))
            },
            accentWhenSelected = true
        )
        SwissFilterChip(
            label = "未確認のみ",
            selected = filterState.unresolvedOnly,
            onClick = {
                onUpdateFilter(filterState.copy(unresolvedOnly = !filterState.unresolvedOnly))
            }
        )

        if (resolvedCount > 0 && totalIssueCount > 0) {
            Row(
                modifier = Modifier
                    .border(1.dp, SwissColors.Hairline)
                    .background(SwissColors.NeutralSurface)
                    .padding(horizontal = 7.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                CheckIcon(color = SwissColors.InkSecondary, size = 10.dp)
                Text(
                    text = "確認済 $resolvedCount/$totalIssueCount",
                    style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.InkSecondary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        if (partNames.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(20.dp)
                    .background(SwissColors.Hairline)
            )
            partNames.forEach { part ->
                val isPartSelected = filterState.partFilter.equals(part, ignoreCase = true)
                SwissFilterChip(
                    label = part,
                    selected = isPartSelected,
                    onClick = {
                        onUpdateFilter(
                            filterState.copy(partFilter = if (isPartSelected) null else part)
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun IssueListViewport(
    issues: List<ClinicIssue>,
    measureTimeSignatures: Map<Int, TimeSignature>,
    selectedIssueId: String?,
    resolvedIssueIds: Set<String>,
    onTapIssue: (ClinicIssue) -> Unit,
    onToggleIssueResolved: (String) -> Unit
) {
    if (issues.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Text(
                text = "条件に一致する指摘事項はありません。",
                style = MaterialTheme.typography.bodyMedium,
                color = SwissColors.InkSecondary
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(SwissColors.White)
    ) {
        itemsIndexed(
            items = issues,
            key = { index, issue -> "${issue.id}#$index" }
        ) { _, issue ->
            val isSelected = issue.id == selectedIssueId
            val isResolved = issue.id in resolvedIssueIds
            val ts = measureTimeSignatures[issue.measureNumber] ?: TimeSignature(4, 4)
            val rowBg = when {
                isSelected -> SwissColors.NeutralSurface
                isResolved -> SwissColors.NeutralSurface.copy(alpha = 0.55f)
                else -> SwissColors.White
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(rowBg)
                    .clickable { onTapIssue(issue) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Direct Swiss hairline check-off toggle box
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(22.dp)
                        .border(1.dp, if (isResolved) SwissColors.Ink else SwissColors.Hairline)
                        .background(if (isResolved) SwissColors.Ink else SwissColors.White)
                        .clickable { onToggleIssueResolved(issue.id) },
                    contentAlignment = Alignment.Center
                ) {
                    if (isResolved) {
                        CheckIcon(color = SwissColors.White, size = 12.dp)
                    }
                }

                // Left measure/beat tabular folio column
                Column(
                    modifier = Modifier.width(62.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = ClinicFormatters.formatMeasureIndex(issue.measureNumber),
                        style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                        color = if (isResolved) SwissColors.InkMuted else SwissColors.Ink,
                        maxLines = 1
                    )
                    Text(
                        text = ClinicFormatters.formatBeat(
                            beatInMeasure = issue.beatInMeasure,
                            numerator = ts.numerator,
                            denominator = ts.denominator
                        ),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = SwissColors.InkMuted,
                        maxLines = 1
                    )
                }

                // Center title, tags, and attributed parts
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SwissCategoryTag(category = issue.category)
                        SwissSeverityBadge(severity = issue.severity)
                        if (isResolved) {
                            Row(
                                modifier = Modifier
                                    .border(1.dp, SwissColors.Hairline)
                                    .background(SwissColors.White)
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                CheckIcon(color = SwissColors.InkSecondary, size = 9.dp)
                                Text(
                                    text = "確認済",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = SwissColors.InkSecondary,
                                    maxLines = 1
                                )
                            }
                        }
                        if (issue.attributedParts.isNotEmpty()) {
                            Text(
                                text = issue.attributedParts.joinToString("/"),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isResolved) SwissColors.InkMuted else SwissColors.InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Text(
                        text = issue.titleJa,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Medium,
                            textDecoration = if (isResolved) TextDecoration.LineThrough else TextDecoration.None
                        ),
                        color = if (isResolved) SwissColors.InkMuted else SwissColors.Ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Right quantitative tabular deviation badge
                Text(
                    text = ClinicFormatters.issueShortMetric(issue),
                    style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                    color = if (isResolved) SwissColors.InkMuted else SwissColors.SwissRed
                )
            }
            SwissHairlineDivider()
        }
    }
}

@Composable
private fun NoScoreCanvasFallback(
    isArchivedReport: Boolean,
    onJumpToAnalytics: () -> Unit,
    onJumpToIssueList: () -> Unit,
    onPickScore: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = if (isArchivedReport) {
                    "履歴アーカイブ閲覧中のため、楽譜Canvasは表示できません"
                } else {
                    "楽譜データが未読み込みのため、楽譜Canvasは表示できません"
                },
                style = MaterialTheme.typography.titleMedium,
                color = SwissColors.Ink
            )
            Text(
                text = if (isArchivedReport) {
                    "保存された診断レポートは「推移」および「一覧」タブで詳細を確認できます。"
                } else {
                    "音響単独診断の結果は「指摘一覧」タブから確認できます。楽譜（.mxl / .mscz / .mid）を追加するとピアノロール・五線譜上に直接指摘を重ねて表示できます。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = SwissColors.InkSecondary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isArchivedReport) {
                    SwissOutlineButton(
                        text = "推移を表示",
                        onClick = onJumpToAnalytics,
                        accent = true
                    )
                }
                SwissOutlineButton(
                    text = "指摘一覧を表示",
                    onClick = onJumpToIssueList,
                    accent = !isArchivedReport
                )
                SwissOutlineButton(
                    text = "ホームへ戻る",
                    onClick = onPickScore
                )
            }
        }
    }
}
