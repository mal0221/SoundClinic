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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.soundclinic.app.ui.components.CollapsibleChevronIcon
import com.soundclinic.app.ui.components.InteractiveScoreCanvas
import com.soundclinic.app.ui.components.MeasureDetailSheet
import com.soundclinic.app.ui.components.MinusIcon
import com.soundclinic.app.ui.components.PdfOverlayViewer
import com.soundclinic.app.ui.components.PlayIcon
import com.soundclinic.app.ui.components.PlusIcon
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
import com.soundclinic.score.JustIntonationGuide

/**
 * Main Swiss diagnostic feedback workspace hosting:
 * - Summary telemetry strip (pitch drift, BPM, harmony/rhythm counts, warnings)
 * - 4-segment switcher (`楽譜` | `PDF原譜` | `推移` | `一覧`) + score-ordered filter controls
 * - Active viewport ([InteractiveScoreCanvas], [PdfOverlayViewer], [AnalyticsChartsView], or dense tabular IssueList)
 * - Docked [MeasureDetailSheet] with one-touch Recording <-> Reference A/B playback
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
    val resolvedCount = remember(allIssues, state.resolvedIssueIds) {
        allIssues.count { it.id in state.resolvedIssueIds }
    }
    val orderedPartNames = remember(allIssues, effectiveScoreDoc) {
        extractOrderedPartFilterNames(
            issues = allIssues,
            scoreParts = effectiveScoreDoc?.parts.orEmpty()
        )
    }

    val selectedIssue = remember(allIssues, state.selectedIssueId) {
        allIssues.firstOrNull { it.id == state.selectedIssueId }
    }
    val effectiveMeasureNumber = state.selectedMeasureNumber ?: selectedIssue?.measureNumber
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

        Column(modifier = Modifier.fillMaxSize()) {
            if (isCompactHeightLandscape) {
                // Sleek 1-row compact landscape top bar (`< 戻る` | 4-segment tabs | `指標・フィルタ` toggle | `共有`)
                val hasActiveControls = state.filterState.isActive ||
                    state.playback.loopStartMeasure != null ||
                    state.playback.isRangeLoopActive ||
                    report?.warnings?.isNotEmpty() == true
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
                            text = if (isCompactChromeExpanded) "閉じる" else "指標・フィルタ",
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

                // Error banner for share / PDF / playback errors
                state.errorMessageJa?.let { errorMsg ->
                    SwissErrorBanner(
                        message = errorMsg,
                        onDismiss = callbacks.onDismissError
                    )
                }

                // Expandable chrome drawer on compact-height landscape phones
                if (isCompactChromeExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        if (report != null) {
                            ReportSummaryStrip(report = report)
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

                        if (state.activeFeedbackTab != FeedbackTab.ANALYTICS) {
                            IssueFilterStrip(
                                filterState = state.filterState,
                                partNames = orderedPartNames,
                                resolvedCount = resolvedCount,
                                totalIssueCount = allIssues.size,
                                onUpdateFilter = callbacks.onUpdateFilter
                            )
                            SwissHairlineDivider()
                        }

                        if (audioAvailable && state.activeFeedbackTab != FeedbackTab.ANALYTICS) {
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
                }
            } else {
                // Standard top navigation & title bar (Portrait & tall tablets >= 520dp height)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Row(
                            modifier = Modifier
                                .border(1.dp, SwissColors.Hairline)
                                .background(SwissColors.White)
                                .clickable(onClick = callbacks.onNavigateHome)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ChevronLeftIcon(color = SwissColors.Ink, size = 12.dp)
                            Text(
                                text = "戻る",
                                style = MaterialTheme.typography.labelMedium,
                                color = SwissColors.Ink
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = report?.scoreTitle?.takeIf { it.isNotBlank() }
                                    ?: report?.audioFileName
                                    ?: "診断結果",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = SwissColors.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (report != null) {
                                val modeLabel = ClinicFormatters.analysisModeLabelJa(report.mode)
                                Text(
                                    text = if (state.isArchivedReport) "$modeLabel・履歴アーカイブ" else modeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SwissColors.InkSecondary
                                )
                            }
                        }
                    }

                    if (report != null) {
                        Box(
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .border(1.dp, SwissColors.Ink)
                                .background(SwissColors.White)
                                .clickable(onClick = callbacks.onShareReport)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "共有",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = SwissColors.Ink,
                                maxLines = 1
                            )
                        }
                    }
                }
                SwissHairlineDivider(color = SwissColors.Ink)

                // Error banner for share / PDF / playback errors
                state.errorMessageJa?.let { errorMsg ->
                    SwissErrorBanner(
                        message = errorMsg,
                        onDismiss = callbacks.onDismissError
                    )
                }

                // Summary metrics bar
                if (report != null) {
                    ReportSummaryStrip(report = report)
                    SwissHairlineDivider()

                    // Take-to-take comparison banner (`前回比較`)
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

                // 4-segment Swiss view switcher (`楽譜` | `PDF原譜` | `推移` | `一覧`)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SwissColors.NeutralSurface)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    SwissSegmentedSwitch(
                        items = tabItems,
                        selected = state.activeFeedbackTab,
                        onSelect = callbacks.onSelectFeedbackTab,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Compact score-ordered filter strip (shown for score, PDF, and list views)
                if (state.activeFeedbackTab != FeedbackTab.ANALYTICS) {
                    IssueFilterStrip(
                        filterState = state.filterState,
                        partNames = orderedPartNames,
                        resolvedCount = resolvedCount,
                        totalIssueCount = allIssues.size,
                        onUpdateFilter = callbacks.onUpdateFilter
                    )
                }
                SwissHairlineDivider()

                // Sleek 1-row Swiss A–B measure range loop bar (`区間ループ: m.001 〜 m.004`)
                if (audioAvailable && state.activeFeedbackTab != FeedbackTab.ANALYTICS) {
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

            // Adaptive Workspace: Portrait vertical stack (< 600dp) vs Landscape/Tablet Conductor Desk (>= 600dp)
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val workspaceHeight = maxHeight

                if (isLandscapeSplitPane) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        // Left 62%: Global Minimap + Active Diagnostic Viewport
                        FeedbackPrimaryPane(
                            state = state,
                            report = report,
                            effectiveScoreDoc = effectiveScoreDoc,
                            effectivePdfBitmap = effectivePdfBitmap,
                            effectivePdfTotalPages = effectivePdfTotalPages,
                            filteredIssues = filteredIssues,
                            rehearsalSections = rehearsalSections,
                            maxMeasureCount = maxMeasureCount,
                            effectiveMeasureNumber = effectiveMeasureNumber,
                            activeDetailIssue = activeDetailIssue,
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
                                    isSplitPane = true,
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
                    // Portrait phone layout: Minimap + Main Viewport + dynamically bounded docked MeasureDetailSheet
                    val portraitSheetMaxHeight = minOf(380.dp, workspaceHeight * 0.52f).coerceAtLeast(180.dp)
                    Column(modifier = Modifier.fillMaxSize()) {
                        FeedbackPrimaryPane(
                            state = state,
                            report = report,
                            effectiveScoreDoc = effectiveScoreDoc,
                            effectivePdfBitmap = effectivePdfBitmap,
                            effectivePdfTotalPages = effectivePdfTotalPages,
                            filteredIssues = filteredIssues,
                            rehearsalSections = rehearsalSections,
                            maxMeasureCount = maxMeasureCount,
                            effectiveMeasureNumber = effectiveMeasureNumber,
                            activeDetailIssue = activeDetailIssue,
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
                                isSplitPane = false,
                                portraitMaxHeight = portraitSheetMaxHeight,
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
private fun FeedbackPrimaryPane(
    state: ClinicUiState,
    report: AnalysisReport?,
    effectiveScoreDoc: ScoreDocument?,
    effectivePdfBitmap: android.graphics.Bitmap?,
    effectivePdfTotalPages: Int,
    filteredIssues: List<ClinicIssue>,
    rehearsalSections: List<RehearsalSectionTarget>,
    maxMeasureCount: Int,
    effectiveMeasureNumber: Int?,
    activeDetailIssue: ClinicIssue?,
    isSplitPane: Boolean,
    callbacks: ClinicUiCallbacks,
    modifier: Modifier = Modifier
) {
    val showMinimap = maxMeasureCount >= 2 &&
        (state.activeFeedbackTab == FeedbackTab.SCORE_CANVAS || state.activeFeedbackTab == FeedbackTab.PDF_OVERLAY)
    val livePlayingMeasure = if (state.playback.isPlaying) {
        state.playback.currentPlayingMeasure
    } else {
        null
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
                        InteractiveScoreCanvas(
                            score = scoreDoc,
                            issues = filteredIssues,
                            selectedMeasureNumber = effectiveMeasureNumber,
                            selectedIssueId = activeDetailIssue?.id,
                            playback = state.playback,
                            onSelectMeasure = callbacks.onSelectMeasure,
                            onSelectIssue = callbacks.onSelectIssue
                        )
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

    val canShrink = endMeasure > startMeasure
    val canExpand = endMeasure < maxReachableEnd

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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SwissColors.NeutralSurface)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Compact Play / Stop toggle
        Box(
            modifier = Modifier
                .semantics {
                    contentDescription = if (isRangePlaying) "区間ループ再生を停止" else "区間ループ再生を開始"
                }
                .background(if (isRangePlaying) SwissColors.SwissRed else SwissColors.Ink)
                .clickable(onClick = onToggleRangePlayback)
                .padding(horizontal = 9.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isRangePlaying) {
                StopIcon(color = SwissColors.White, size = 10.dp)
            } else {
                PlayIcon(color = SwissColors.White, size = 10.dp)
            }
        }

        // Active span readout (`区間ループ: m.001 〜 m.004`)
        Text(
            text = "区間ループ: ${ClinicFormatters.formatMeasureIndex(startMeasure)} 〜 ${ClinicFormatters.formatMeasureIndex(endMeasure)}",
            style = MaterialTheme.typography.labelMedium.tabular().copy(
                fontWeight = if (hasExplicitRange || isRangePlaying) FontWeight.Bold else FontWeight.Medium
            ),
            color = if (isRangePlaying) SwissColors.SwissRed else SwissColors.Ink,
            maxLines = 1,
            softWrap = false
        )

        // Compact `-` / `+` end-measure step controls
        Row(
            modifier = Modifier
                .border(1.dp, SwissColors.Ink)
                .background(SwissColors.White),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .semantics { contentDescription = "ループ終了小節を1小節短くする" }
                    .clickable(enabled = canShrink) {
                        onSetLoopRange(startMeasure, (endMeasure - 1).coerceAtLeast(startMeasure))
                    }
                    .padding(horizontal = 7.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                MinusIcon(
                    color = if (canShrink) SwissColors.Ink else SwissColors.InkMuted,
                    size = 10.dp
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
                    .semantics { contentDescription = "ループ終了小節を1小節延ばす" }
                    .clickable(enabled = canExpand) {
                        onSetLoopRange(startMeasure, (endMeasure + 1).coerceAtMost(maxReachableEnd))
                    }
                    .padding(horizontal = 7.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                PlusIcon(
                    color = if (canExpand) SwissColors.Ink else SwissColors.InkMuted,
                    size = 10.dp
                )
            }
        }

        // Quick 4-measure / 8-measure span presets anchored at selected measure
        val preset4End = (anchorMeasure + 3).coerceAtMost(safeMax)
        val preset8End = (anchorMeasure + 7).coerceAtMost(safeMax)
        val is4Selected = hasExplicitRange && startMeasure == anchorMeasure && endMeasure == preset4End
        val is8Selected = hasExplicitRange && startMeasure == anchorMeasure && endMeasure == preset8End && preset8End > preset4End

        SwissFilterChip(
            label = "4小節",
            selected = is4Selected,
            onClick = { onSetLoopRange(anchorMeasure, preset4End) }
        )
        if (safeMax > 4) {
            SwissFilterChip(
                label = "8小節",
                selected = is8Selected,
                onClick = { onSetLoopRange(anchorMeasure, preset8End) }
            )
        }

        if (hasExplicitRange) {
            Box(
                modifier = Modifier
                    .border(1.dp, SwissColors.Hairline)
                    .background(SwissColors.White)
                    .clickable(onClick = onClearLoopRange)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "解除",
                    style = MaterialTheme.typography.labelSmall,
                    color = SwissColors.InkSecondary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        Box(
            modifier = Modifier
                .width(1.dp)
                .height(18.dp)
                .background(SwissColors.Hairline)
        )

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
                .padding(horizontal = 7.dp, vertical = 4.dp),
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
    }
}

@Composable
private fun ReportSummaryStrip(report: AnalysisReport) {
    val harmonyCount = report.issues.count { it.category == IssueCategory.HARMONY }
    val rhythmCount = report.issues.count { it.category == IssueCategory.RHYTHM }

    val driftText = report.overallPitchDriftCents?.let { ClinicFormatters.formatCents(it) } ?: "--"
    val avgBpm = report.averageBpm
    val expBpm = report.expectedBpm
    val bpmText = when {
        avgBpm != null && expBpm != null ->
            "${ClinicFormatters.formatBpm(avgBpm)} / ${ClinicFormatters.formatBpm(expBpm)}"
        avgBpm != null -> ClinicFormatters.formatBpm(avgBpm)
        else -> "--"
    }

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
            onClick = { onUpdateFilter(FeedbackFilterState()) }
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
                    modifier = Modifier.width(56.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = ClinicFormatters.formatMeasureIndex(issue.measureNumber),
                        style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                        color = if (isResolved) SwissColors.InkMuted else SwissColors.Ink
                    )
                    Text(
                        text = ClinicFormatters.formatBeat(issue.beatInMeasure),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = SwissColors.InkMuted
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
                    "音響単独診断の結果は「指摘一覧」タブから確認できます。楽譜（.mxl / .mscz / .mid）を追加すると五線譜上に直接指摘を重ねて表示できます。"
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
