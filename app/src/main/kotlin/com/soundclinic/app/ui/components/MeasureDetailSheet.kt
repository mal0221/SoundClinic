package com.soundclinic.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.state.PlaybackSourceUi
import com.soundclinic.app.ui.state.PlaybackUiState
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.app.ui.theme.tabular
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueType
import com.soundclinic.model.MeasureDiagnostic
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScorePart
import com.soundclinic.model.TimeSignature
import com.soundclinic.score.MeasureChordGuide

import kotlin.math.abs

/**
 * Swiss detail panel docked beneath the score/PDF view (portrait) or filling the right-hand
 * Conductor Desk pane (landscape/tablet) when a measure/issue is selected.
 * Provides clinical metrics, Japanese rehearsal advice, collapsible Just Intonation voicing guide,
 * slowdown trainer (`0.75x / 0.85x / 1.0x`), multi-part reference mixer, and A/B playback.
 */
@Composable
fun MeasureDetailSheet(
    measureNumber: Int,
    measureDiagnostic: MeasureDiagnostic?,
    measureIssues: List<ClinicIssue>,
    activeIssue: ClinicIssue?,
    parts: List<ScorePart>,
    hasScoreReference: Boolean,
    playback: PlaybackUiState,
    playbackAvailable: Boolean = true,
    preferFlats: Boolean = false,
    isActiveIssueResolved: Boolean = false,
    chordGuide: MeasureChordGuide? = null,
    timeSignature: TimeSignature = TimeSignature(4, 4),
    isSplitPane: Boolean = false,
    portraitMaxHeight: Dp = 360.dp,
    isExpanded: Boolean = false,
    onToggleExpand: (() -> Unit)? = null,
    hasPrevNextIssues: Boolean = false,
    onJumpToPrevIssue: () -> Unit = {},
    onJumpToNextIssue: () -> Unit = {},
    onToggleIssueResolved: (String) -> Unit = {},
    onSelectIssue: (ClinicIssue) -> Unit,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSelectPlaybackSource: (PlaybackSourceUi) -> Unit,
    onToggleReferencePart: (String) -> Unit,
    onClearReferenceParts: () -> Unit,
    onSelectPlaybackSpeed: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var isChordGuideExpanded by remember(measureNumber, measureIssues.isEmpty()) {
        mutableStateOf(measureIssues.isEmpty())
    }
    val pinPlaybackDock = isSplitPane || portraitMaxHeight >= 280.dp

    val containerModifier = if (isSplitPane) {
        modifier
            .fillMaxSize()
            .background(SwissColors.NeutralSurface)
    } else {
        modifier
            .fillMaxWidth()
            .heightIn(max = portraitMaxHeight)
            .background(SwissColors.NeutralSurface)
    }

    Column(modifier = containerModifier) {
        // Sharp 1.5dp solid Ink top architectural border in portrait bottom-sheet mode
        if (!isSplitPane) {
            SwissHairlineDivider(color = SwissColors.Ink, thickness = 1.5.dp)
        }

        // Band 1: Pinned Top Header
        // Wide portrait (`>= 440dp` inner width): single-row `1小節 | 拍 | カテゴリ | 重大度 ... 確認済 | 拡大 | ×`
        // Split-pane & compact phones (`< 440dp` inner width): crisp 2-line header so `重大`/`注意` never squeeze or clip
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            val useTwoLineHeader = activeIssue != null && (isSplitPane || maxWidth < 440.dp)

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = ClinicFormatters.formatMeasureIndex(measureNumber),
                            style = MaterialTheme.typography.headlineSmall.tabular().copy(
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = SwissColors.Ink,
                            maxLines = 1,
                            softWrap = false
                        )
                        if (activeIssue != null && !useTwoLineHeader) {
                            IssueHeaderMetaStrip(
                                activeIssue = activeIssue,
                                timeSignature = timeSignature
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (activeIssue != null) {
                            Row(
                                modifier = Modifier
                                    .testTag("detail_resolve_toggle")
                                    .border(1.dp, SwissColors.Ink)
                                    .background(if (isActiveIssueResolved) SwissColors.Ink else SwissColors.White)
                                    .clickable { onToggleIssueResolved(activeIssue.id) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                CheckIcon(
                                    color = if (isActiveIssueResolved) SwissColors.White else SwissColors.Ink,
                                    size = 11.dp
                                )
                                Text(
                                    text = if (isActiveIssueResolved) "確認済" else "確認済にする",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = if (isActiveIssueResolved) SwissColors.White else SwissColors.Ink,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        if (!isSplitPane && onToggleExpand != null) {
                            Box(
                                modifier = Modifier
                                    .testTag("detail_expand_toggle")
                                    .border(1.dp, if (isExpanded) SwissColors.SwissRed else SwissColors.Ink)
                                    .background(if (isExpanded) SwissColors.SwissRed else SwissColors.White)
                                    .clickable(onClick = onToggleExpand)
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (isExpanded) "標準" else "拡大",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = if (isExpanded) SwissColors.White else SwissColors.Ink,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .semantics { contentDescription = "詳細を閉じる" }
                                .border(1.dp, SwissColors.Hairline)
                                .background(SwissColors.White)
                                .clickable(onClick = onDismiss)
                                .padding(8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CloseIcon(color = SwissColors.Ink, size = 12.dp)
                        }
                    }
                }

                if (activeIssue != null && useTwoLineHeader) {
                    IssueHeaderMetaStrip(
                        activeIssue = activeIssue,
                        timeSignature = timeSignature,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    )
                }

                if (hasPrevNextIssues) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .testTag("detail_prev_issue_button")
                                .border(1.dp, SwissColors.Hairline)
                                .background(SwissColors.White)
                                .clickable(onClick = onJumpToPrevIssue)
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            ChevronLeftIcon(color = SwissColors.Ink, size = 10.dp)
                            Text(
                                text = "前の指摘",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = SwissColors.Ink,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .testTag("detail_next_issue_button")
                                .border(1.dp, SwissColors.Hairline)
                                .background(SwissColors.White)
                                .clickable(onClick = onJumpToNextIssue)
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = "次の指摘",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = SwissColors.Ink,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(end = 4.dp)
                            )
                            ChevronRightIcon(color = SwissColors.Ink, size = 10.dp)
                        }
                    }
                }
            }
        }

        // Multi-issue pager chips pinned inside Band 1 when the selected measure has multiple issues
        if (measureIssues.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                measureIssues.forEachIndexed { index, issue ->
                    val isSelected = issue.id == activeIssue?.id
                    SwissFilterChip(
                        label = "${index + 1}/${measureIssues.size} ${ClinicFormatters.categoryLabelJa(issue.category)} ${ClinicFormatters.issueShortMetric(issue)}",
                        selected = isSelected,
                        onClick = { onSelectIssue(issue) },
                        accentWhenSelected = true
                    )
                }
            }
        }

        SwissHairlineDivider()

        // Band 2: Scrollable Middle Body (wraps cleanly up to portraitMaxHeight in portrait, fills remaining height in split-pane)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = isSplitPane)
                .verticalScroll(rememberScrollState())
        ) {
            // Clinical feedback body
            if (activeIssue != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SwissColors.White)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = activeIssue.titleJa,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = SwissColors.Ink
                    )

                    if (activeIssue.deviationCents != null || activeIssue.isMixedHighLow || activeIssue.type == IssueType.HARMONY_UNISON_SPREAD) {
                        PitchDeviationGauge(
                            deviationCents = activeIssue.deviationCents,
                            isMixedHighLow = activeIssue.isMixedHighLow || activeIssue.type == IssueType.HARMONY_UNISON_SPREAD
                        )
                    }

                    // Crisp 1px hairline metrics strip
                    IssueMetricsRow(issue = activeIssue, preferFlats = preferFlats)

                    if (activeIssue.detailJa.isNotBlank()) {
                        Text(
                            text = activeIssue.detailJa,
                            style = MaterialTheme.typography.bodySmall,
                            color = SwissColors.Ink
                        )
                    }

                    if (activeIssue.adviceJa.isNotBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, SwissColors.Hairline)
                                .background(SwissColors.NeutralSurface)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "助言",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = SwissColors.SwissRed
                            )
                            Text(
                                text = activeIssue.adviceJa,
                                style = MaterialTheme.typography.bodySmall,
                                color = SwissColors.Ink
                            )
                        }
                    }
                }
            } else {
                // Measure with no detected issues
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SwissColors.White)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "この小節に基準超過の指摘はありません",
                        style = MaterialTheme.typography.titleSmall,
                        color = SwissColors.Ink
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        measureDiagnostic?.pitchDriftCents?.let { drift ->
                            Text(
                                text = "音程偏差 ${ClinicFormatters.formatCents(drift)}",
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = SwissColors.InkSecondary
                            )
                        }
                        measureDiagnostic?.localBpm?.let { bpm ->
                            Text(
                                text = "実測テンポ ${ClinicFormatters.formatBpm(bpm)}",
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = SwissColors.InkSecondary
                            )
                        }
                    }
                }
            }

            // Collapsible Just Intonation Voicing Guide (`純正律ガイド: B♭`)
            if (chordGuide != null) {
                SwissHairlineDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 40.dp)
                        .background(SwissColors.NeutralSurface)
                        .clickable { isChordGuideExpanded = !isChordGuideExpanded }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        HarmonyBracketIcon(color = SwissColors.Ink, size = 12.dp)
                        Text(
                            text = "純正律ガイド: ${chordGuide.chordSymbol}",
                            style = MaterialTheme.typography.labelLarge.tabular().copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = SwissColors.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (isChordGuideExpanded) "閉じる" else "表示",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = SwissColors.InkSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                        CollapsibleChevronIcon(
                            expanded = isChordGuideExpanded,
                            color = SwissColors.Ink,
                            size = 11.dp
                        )
                    }
                }
                if (isChordGuideExpanded) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SwissColors.White)
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        ChordTuningStrip(
                            guide = chordGuide,
                            measureIssues = measureIssues,
                            selectedPartIds = playback.selectedPartIds,
                            onTapPart = onToggleReferencePart
                        )
                    }
                }
            }

            // On ultra-compact portrait heights (< 280dp), keep playback dock inside scroll so Band 2 never collapses to 0dp
            if (!pinPlaybackDock) {
                SwissHairlineDivider(color = SwissColors.Hairline, thickness = 1.dp)
                PinnedPlaybackDock(
                    playback = playback,
                    playbackAvailable = playbackAvailable,
                    hasScoreReference = hasScoreReference,
                    parts = parts,
                    onTogglePlayPause = onTogglePlayPause,
                    onSelectPlaybackSource = onSelectPlaybackSource,
                    onToggleReferencePart = onToggleReferencePart,
                    onClearReferenceParts = onClearReferenceParts,
                    onSelectPlaybackSpeed = onSelectPlaybackSpeed
                )
            }
        }

        // Band 3: Pinned Bottom Playback Dock (always visible outside verticalScroll on standard phones & split-pane)
        if (pinPlaybackDock) {
            SwissHairlineDivider(color = SwissColors.Hairline, thickness = 1.dp)
            PinnedPlaybackDock(
                playback = playback,
                playbackAvailable = playbackAvailable,
                hasScoreReference = hasScoreReference,
                parts = parts,
                onTogglePlayPause = onTogglePlayPause,
                onSelectPlaybackSource = onSelectPlaybackSource,
                onToggleReferencePart = onToggleReferencePart,
                onClearReferenceParts = onClearReferenceParts,
                onSelectPlaybackSpeed = onSelectPlaybackSpeed
            )
        }
    }
}

@Composable
private fun IssueHeaderMetaStrip(
    activeIssue: ClinicIssue,
    timeSignature: TimeSignature = TimeSignature(4, 4),
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = ClinicFormatters.formatBeat(
                beatInMeasure = activeIssue.beatInMeasure,
                numerator = timeSignature.numerator,
                denominator = timeSignature.denominator
            ),
            style = MaterialTheme.typography.labelMedium.tabular(),
            color = SwissColors.InkSecondary,
            maxLines = 1,
            softWrap = false
        )
        SwissCategoryTag(category = activeIssue.category)
        SwissSeverityBadge(severity = activeIssue.severity)
    }
}

@Composable
private fun PinnedPlaybackDock(
    playback: PlaybackUiState,
    playbackAvailable: Boolean,
    hasScoreReference: Boolean,
    parts: List<ScorePart>,
    onTogglePlayPause: () -> Unit,
    onSelectPlaybackSource: (PlaybackSourceUi) -> Unit,
    onToggleReferencePart: (String) -> Unit,
    onClearReferenceParts: () -> Unit,
    onSelectPlaybackSpeed: (Float) -> Unit
) {
    if (!playbackAvailable) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.NeutralSurface)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "履歴アーカイブ閲覧モード",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = SwissColors.Ink,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = "音声再生なし（診断レポートのみ保存）",
                style = MaterialTheme.typography.labelSmall,
                color = SwissColors.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SwissColors.NeutralSurface)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SwissSolidButton(
                text = if (playback.isPlaying) "停止" else "再生",
                onClick = onTogglePlayPause,
                backgroundColor = if (playback.isPlaying) SwissColors.SwissRed else SwissColors.Ink,
                contentColor = SwissColors.White,
                leadingIcon = {
                    if (playback.isPlaying) {
                        StopIcon(color = SwissColors.White, size = 12.dp)
                    } else {
                        PlayIcon(color = SwissColors.White, size = 12.dp)
                    }
                },
                modifier = Modifier.widthIn(min = 80.dp)
            )

            if (hasScoreReference) {
                SwissSegmentedSwitch(
                    items = listOf(
                        PlaybackSourceUi.RECORDING to "録音",
                        PlaybackSourceUi.MIX to "重ね聴き",
                        PlaybackSourceUi.REFERENCE to "お手本"
                    ),
                    selected = playback.source,
                    onSelect = onSelectPlaybackSource,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .border(1.dp, SwissColors.Hairline)
                        .background(SwissColors.White)
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = "録音再生",
                        style = MaterialTheme.typography.labelMedium,
                        color = SwissColors.InkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Compact slowdown trainer (`0.75x` | `0.85x` | `1.0x`) + horizontally scrollable Part Mixer
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SpeedSelectorPills(
                selectedSpeed = playback.speed,
                onSelectSpeed = onSelectPlaybackSpeed
            )

            val showReferenceParts = hasScoreReference &&
                (playback.source == PlaybackSourceUi.REFERENCE || playback.source == PlaybackSourceUi.MIX) &&
                parts.isNotEmpty()
            if (showReferenceParts) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(22.dp)
                        .background(SwissColors.Hairline)
                )
                Text(
                    text = "パート",
                    style = MaterialTheme.typography.labelSmall,
                    color = SwissColors.InkSecondary,
                    maxLines = 1,
                    softWrap = false
                )
                SwissFilterChip(
                    label = "全パート",
                    selected = playback.selectedPartIds.isEmpty(),
                    onClick = onClearReferenceParts
                )
                parts.forEach { part ->
                    SwissFilterChip(
                        label = part.shortName.ifBlank { part.name },
                        selected = part.id in playback.selectedPartIds,
                        onClick = { onToggleReferencePart(part.id) }
                    )
                }
            }
        }
    }
}

@Composable
internal fun CollapsibleChevronIcon(
    expanded: Boolean,
    color: Color,
    size: Dp = 12.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = Path().apply {
            if (expanded) {
                moveTo(w * 0.18f, h * 0.66f)
                lineTo(w * 0.50f, h * 0.34f)
                lineTo(w * 0.82f, h * 0.66f)
            } else {
                moveTo(w * 0.18f, h * 0.34f)
                lineTo(w * 0.50f, h * 0.66f)
                lineTo(w * 0.82f, h * 0.34f)
            }
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(
                width = this.size.minDimension * 0.14f,
                cap = StrokeCap.Square,
                join = StrokeJoin.Miter
            )
        )
    }
}

private val PLAYBACK_SPEED_OPTIONS: List<Pair<Float, String>> = listOf(
    0.75f to "0.75x",
    0.85f to "0.85x",
    1.0f to "1.0x"
)

@Composable
private fun SpeedSelectorPills(
    selectedSpeed: Float,
    onSelectSpeed: (Float) -> Unit
) {
    Row(
        modifier = Modifier
            .border(1.dp, SwissColors.Ink)
            .background(SwissColors.White)
    ) {
        PLAYBACK_SPEED_OPTIONS.forEachIndexed { index, (speedValue, label) ->
            val isSelected = abs(selectedSpeed - speedValue) < 0.02f
            val isSlowMode = speedValue < 0.99f
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(32.dp)
                        .background(SwissColors.Ink)
                )
            }
            Box(
                modifier = Modifier
                    .height(32.dp)
                    .background(
                        when {
                            isSelected && isSlowMode -> SwissColors.SwissRed
                            isSelected -> SwissColors.Ink
                            else -> SwissColors.White
                        }
                    )
                    .clickable { onSelectSpeed(speedValue) }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.tabular().copy(
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    ),
                    color = if (isSelected) SwissColors.White else SwissColors.Ink,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

private data class MetricCellSpec(
    val label: String,
    val value: String,
    val isTargetCell: Boolean = false,
    val allowValueWrap: Boolean = isTargetCell
)

@Composable
private fun IssueMetricsRow(
    issue: ClinicIssue,
    preferFlats: Boolean
) {
    val cells = buildList {
        val partText = if (issue.attributedParts.isEmpty()) {
            "全体"
        } else {
            issue.attributedParts.joinToString(" / ")
        }
        add(
            MetricCellSpec(
                label = "対象",
                value = "$partText (${ClinicFormatters.confidenceLabelJa(issue.attributionConfidence)})",
                isTargetCell = true,
                allowValueWrap = true
            )
        )

        issue.deviationCents?.let { cents ->
            add(MetricCellSpec("音程差", ClinicFormatters.formatCents(cents)))
        }
        issue.deviationMs?.let { ms ->
            add(MetricCellSpec("タイミング差", ClinicFormatters.formatMs(ms)))
        }
        val localBpm = issue.localBpm
        val expectedBpm = issue.expectedBpm
        if (localBpm != null && expectedBpm != null) {
            add(
                MetricCellSpec(
                    label = "テンポ",
                    value = "${ClinicFormatters.formatBpm(localBpm)} / 基準 ${ClinicFormatters.formatBpm(expectedBpm)}",
                    allowValueWrap = true
                )
            )
        }
        if (issue.expectedMidiPitches.isNotEmpty()) {
            val expectedNames = issue.expectedMidiPitches
                .distinct()
                .sorted()
                .joinToString(" ") { MusicTheoryUtil.midiToNoteName(it, preferFlats) }
            add(MetricCellSpec("基準音", expectedNames))
        }
        issue.observedMidiPitch?.let { obs ->
            add(MetricCellSpec("実測音", MusicTheoryUtil.midiToNoteName(obs, preferFlats)))
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, SwissColors.Hairline)
            .background(SwissColors.NeutralSurface)
    ) {
        val stackVertically = maxWidth < 200.dp
        val useBalancedWeights = maxWidth < 220.dp
        val totalWeight = cells.sumOf {
            when {
                useBalancedWeights -> 1.0
                it.isTargetCell -> 1.25
                else -> 0.75
            }
        }.toFloat()
        val minSingleRowWidth = 88.dp * (totalWeight / 0.75f)
        val rows = when {
            stackVertically -> cells.map { listOf(it) }
            cells.size <= 2 || maxWidth >= minSingleRowWidth -> listOf(cells)
            else -> cells.chunked(2)
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            rows.forEachIndexed { rowIndex, rowCells ->
                if (rowIndex > 0) {
                    SwissHairlineDivider()
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                ) {
                    rowCells.forEachIndexed { cellIndex, cell ->
                        if (cellIndex > 0) {
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(SwissColors.Hairline)
                            )
                        }
                        val cellModifier = when {
                            rowCells.size == 1 -> Modifier.fillMaxWidth()
                            useBalancedWeights && rowCells.size == 2 -> {
                                if (cell.isTargetCell) {
                                    Modifier.weight(1.0f)
                                } else {
                                    Modifier
                                        .weight(1.0f)
                                        .widthIn(min = 88.dp)
                                }
                            }
                            cell.isTargetCell -> Modifier.weight(1.25f)
                            else -> Modifier
                                .weight(0.75f)
                                .widthIn(min = 88.dp)
                        }
                        MetricCell(
                            label = cell.label,
                            value = cell.value,
                            allowValueWrap = cell.allowValueWrap,
                            modifier = cellModifier
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricCell(
    label: String,
    value: String,
    allowValueWrap: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = SwissColors.InkMuted,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.tabular(),
            color = SwissColors.Ink,
            maxLines = if (allowValueWrap) 2 else 1,
            softWrap = allowValueWrap,
            overflow = TextOverflow.Ellipsis
        )
    }
}
