package com.soundclinic.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.state.PlaybackSourceUi
import com.soundclinic.app.ui.state.PlaybackUiState
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.app.ui.theme.tabular
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.MeasureDiagnostic
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScorePart

import kotlin.math.abs

/**
 * Swiss bottom detail panel docked beneath the score or PDF view when a measure/issue is selected.
 * Provides clinical metrics, Japanese rehearsal advice, slowdown trainer (`0.75x / 0.85x / 1.0x`),
 * multi-part reference mixer, and one-touch Recording vs Reference A/B playback.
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
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(SwissColors.NeutralSurface)
    ) {
        // Sharp 1dp solid Ink top architectural border
        SwissHairlineDivider(color = SwissColors.Ink, thickness = 1.5.dp)

        // Header row: Giant tabular measure index + issue badges + check-off toggle + dismiss button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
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
                    maxLines = 1
                )
                if (activeIssue != null) {
                    Text(
                        text = ClinicFormatters.formatBeat(activeIssue.beatInMeasure),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = SwissColors.InkSecondary,
                        maxLines = 1
                    )
                    SwissCategoryTag(category = activeIssue.category)
                    SwissSeverityBadge(severity = activeIssue.severity)
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (activeIssue != null) {
                    Row(
                        modifier = Modifier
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

        // Multi-issue switcher strip when the selected measure has more than one issue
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

        SwissHairlineDivider()

        // One-Touch 3-Way Playback Bar (`録音` | `重ね聴き` | `お手本`) or Archive Notice
        if (!playbackAvailable) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SwissColors.NeutralSurface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "履歴アーカイブ閲覧モード",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink
                )
                Text(
                    text = "音声再生なし（診断レポートのみ保存）",
                    style = MaterialTheme.typography.labelSmall,
                    color = SwissColors.InkSecondary
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SwissColors.NeutralSurface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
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
                        modifier = Modifier.width(80.dp)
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

                // Slowdown trainer (`0.75x` | `0.85x` | `1.0x`) + multi-part reference mixer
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
                            color = SwissColors.InkSecondary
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
                        .height(36.dp)
                        .background(SwissColors.Ink)
                )
            }
            Box(
                modifier = Modifier
                    .height(36.dp)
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
                    maxLines = 1
                )
            }
        }
    }
}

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
        add("対象" to "$partText (${ClinicFormatters.confidenceLabelJa(issue.attributionConfidence)})")

        issue.deviationCents?.let { cents ->
            add("音程差" to ClinicFormatters.formatCents(cents))
        }
        issue.deviationMs?.let { ms ->
            add("タイミング差" to ClinicFormatters.formatMs(ms))
        }
        val localBpm = issue.localBpm
        val expectedBpm = issue.expectedBpm
        if (localBpm != null && expectedBpm != null) {
            add(
                "テンポ" to "${ClinicFormatters.formatBpm(localBpm)} / 基準 ${ClinicFormatters.formatBpm(expectedBpm)}"
            )
        }
        if (issue.expectedMidiPitches.isNotEmpty()) {
            val expectedNames = issue.expectedMidiPitches
                .distinct()
                .sorted()
                .joinToString(" ") { MusicTheoryUtil.midiToNoteName(it, preferFlats) }
            add("基準音" to expectedNames)
        }
        issue.observedMidiPitch?.let { obs ->
            add("実測音" to MusicTheoryUtil.midiToNoteName(obs, preferFlats))
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .border(1.dp, SwissColors.Hairline)
            .background(SwissColors.NeutralSurface)
    ) {
        cells.forEachIndexed { index, (label, value) ->
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(40.dp)
                        .background(SwissColors.Hairline)
                )
            }
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = SwissColors.InkMuted
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelLarge.tabular(),
                    color = SwissColors.Ink
                )
            }
        }
    }
}
