package com.soundclinic.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.app.ui.theme.tabular
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.MeasureDiagnostic
import com.soundclinic.model.ScoreDocument
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Swiss International Typographic Style Analytics Dashboard (`総評` tab):
 * - 00 全体総評（マクロ診断）(Macro Overall Review: Pitch, Rhythm, 3-Phase Breakdown, Strengths, Action Plan)
 * - 01 優先練習箇所 Top 5 (Priority Practice Plan)
 * - 02 ピッチドリフト推移 (`cents` vs 小節)
 * - 03 テンポ安定度推移 (`BPM` vs 小節)
 * - 04 パート別診断サマリー (score-ordered part health bars)
 * - 05 総合スコア (Rehearsal Health Index 0–100)
 */
@Composable
fun AnalyticsChartsView(
    report: AnalysisReport,
    scoreDocument: ScoreDocument?,
    selectedMeasureNumber: Int?,
    onJumpToMeasure: (Int) -> Unit,
    onSelectPartFilter: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val diagnostics = remember(report) {
        report.measureDiagnostics.sortedBy { it.measureNumber }
    }
    val rehearsalMarks = remember(scoreDocument) {
        scoreDocument?.measures
            ?.mapNotNull { m ->
                val mark = m.rehearsalMark?.trim()?.takeIf { it.isNotEmpty() }
                if (mark != null) m.number to mark else null
            }
            .orEmpty()
    }
    val macroSummary = remember(report, scoreDocument) {
        MacroFeedbackGenerator.generate(
            report = report,
            score = scoreDocument
        )
    }
    val partRows = remember(report, scoreDocument) {
        PartHealthAggregator.buildRows(
            issues = report.issues,
            scoreParts = scoreDocument?.parts.orEmpty()
        )
    }
    val healthScore = remember(report) {
        RehearsalScoreCalculator.compute(report)
    }
    val hotspots = remember(report, scoreDocument) {
        SectionHotspotRanker.rankTopHotspots(
            report = report,
            score = scoreDocument,
            maxCount = 5
        )
    }

    val measureRange = remember(diagnostics, report, scoreDocument) {
        val fromDiagMin = diagnostics.firstOrNull()?.measureNumber
        val fromDiagMax = diagnostics.lastOrNull()?.measureNumber
        val fromScoreMax = scoreDocument?.measures?.maxOfOrNull { it.number }
        val minM = fromDiagMin ?: 1
        val maxM = maxOf(
            fromDiagMax ?: 1,
            report.totalMeasures.coerceAtLeast(1),
            fromScoreMax ?: 1
        )
        minM to maxM
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(SwissColors.White)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 00 Macro Overall Review
        MacroOverallReviewSection(
            summary = macroSummary,
            onJumpToMeasure = onJumpToMeasure
        )

        // 01 Priority Practice Plan Top 5
        if (hotspots.isNotEmpty()) {
            PriorityHotspotsCard(
                hotspots = hotspots,
                onSelectMeasure = onJumpToMeasure
            )
        }

        // 02 Pitch Drift Curve
        PitchDriftChartCard(
            diagnostics = diagnostics,
            overallPitchDriftCents = report.overallPitchDriftCents,
            rehearsalMarks = rehearsalMarks,
            minMeasure = measureRange.first,
            maxMeasure = measureRange.second,
            selectedMeasureNumber = selectedMeasureNumber,
            onJumpToMeasure = onJumpToMeasure
        )

        // 03 Tempo Stability Curve
        TempoStabilityChartCard(
            diagnostics = diagnostics,
            expectedBpm = report.expectedBpm,
            averageBpm = report.averageBpm,
            rehearsalMarks = rehearsalMarks,
            minMeasure = measureRange.first,
            maxMeasure = measureRange.second,
            selectedMeasureNumber = selectedMeasureNumber,
            onJumpToMeasure = onJumpToMeasure
        )

        // 04 Part Health Breakdown
        PartHealthBreakdownCard(
            rows = partRows,
            onSelectPartFilter = onSelectPartFilter
        )

        // 05 Rehearsal Health Index (0–100)
        RehearsalHealthIndexCard(score = healthScore)

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun MacroOverallReviewSection(
    summary: MacroFeedbackSummary,
    onJumpToMeasure: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("macro_review_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AnalyticsSectionHeader(
            indexLabel = "00",
            titleJa = "全体総評（マクロ診断）",
            subtitleJa = "曲全体のピッチ・リズム傾向 / 序盤・中盤・終盤や集中箇所タップで小節へ移動"
        )

        // 1. Overall Verdict Box + 3-Phase Overview Table
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SwissColors.Ink)
                .background(SwissColors.White)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = summary.headlineJa,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink
                )
                Text(
                    text = summary.overallVerdictJa,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = SwissColors.InkSecondary
                )
            }

            if (summary.phaseProfiles.isNotEmpty()) {
                SwissHairlineDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                ) {
                    summary.phaseProfiles.forEachIndexed { index, phase ->
                        if (index > 0) {
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(SwissColors.Hairline)
                            )
                        }
                        SongPhaseOverviewCell(
                            phase = phase,
                            onClick = { onJumpToMeasure(phase.startMeasure) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // 2. Pitch Macro Insight Card
        MacroCategoryInsightCard(
            titleJa = "ピッチ・和声の傾向",
            isPitch = true,
            insight = summary.pitchInsight,
            onJumpToMeasure = onJumpToMeasure
        )

        // 3. Rhythm Macro Insight Card
        MacroCategoryInsightCard(
            titleJa = "リズム・テンポの傾向",
            isPitch = false,
            insight = summary.rhythmInsight,
            onJumpToMeasure = onJumpToMeasure
        )

        // 4. Strengths & Practice Plan Box
        if (summary.strengthsJa.isNotEmpty() || summary.actionPlanJa.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, SwissColors.Hairline)
                    .background(SwissColors.White)
            ) {
                if (summary.strengthsJa.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "良い点",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = SwissColors.Ink
                        )
                        summary.strengthsJa.forEach { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Box(modifier = Modifier.padding(top = 3.dp)) {
                                    CheckIcon(color = SwissColors.Ink, size = 11.dp)
                                }
                                Text(
                                    text = item,
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = SwissColors.Ink,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }

                if (summary.strengthsJa.isNotEmpty() && summary.actionPlanJa.isNotEmpty()) {
                    SwissHairlineDivider()
                }

                if (summary.actionPlanJa.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SwissColors.NeutralSurface)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "次の練習ポイント",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = SwissColors.SwissRed
                        )
                        summary.actionPlanJa.forEachIndexed { idx, action ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%02d", idx + 1),
                                    style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                                    color = SwissColors.SwissRed,
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                                Text(
                                    text = action,
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = SwissColors.Ink,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SongPhaseOverviewCell(
    phase: SongPhaseProfile,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .background(if (phase.pitchHasConcern || phase.rhythmHasConcern) SwissColors.White else SwissColors.NeutralSurface)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = phase.phaseNameJa,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = SwissColors.Ink,
                maxLines = 1
            )
            ChevronRightIcon(color = SwissColors.InkMuted, size = 10.dp)
        }
        Text(
            text = phase.measureRangeLabel,
            style = MaterialTheme.typography.labelSmall.tabular(),
            color = SwissColors.InkMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        PhaseStatusLine(
            label = "音程",
            status = phase.pitchStatusJa,
            count = phase.harmonyCount,
            hasConcern = phase.pitchHasConcern
        )
        PhaseStatusLine(
            label = "リズム",
            status = phase.rhythmStatusJa,
            count = phase.rhythmCount,
            hasConcern = phase.rhythmHasConcern
        )
    }
}

@Composable
private fun PhaseStatusLine(
    label: String,
    status: String,
    count: Int,
    hasConcern: Boolean
) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = SwissColors.InkMuted,
                maxLines = 1
            )
            Text(
                text = "${count}件",
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = if (hasConcern && count > 0) SwissColors.SwissRed else SwissColors.InkSecondary,
                maxLines = 1
            )
        }
        Text(
            text = status,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (hasConcern) FontWeight.Bold else FontWeight.Medium
            ),
            color = if (hasConcern) SwissColors.SwissRed else SwissColors.Ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MacroCategoryInsightCard(
    titleJa: String,
    isPitch: Boolean,
    insight: MacroCategoryInsight,
    onJumpToMeasure: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, SwissColors.Hairline)
            .background(SwissColors.White)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.NeutralSurface)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                if (isPitch) {
                    HarmonyBracketIcon(color = SwissColors.Ink, size = 12.dp)
                } else {
                    RhythmTickIcon(color = SwissColors.Ink, size = 12.dp)
                }
                Text(
                    text = titleJa,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Box(
                modifier = Modifier
                    .background(if (insight.hasConcern) SwissColors.SwissRed else SwissColors.Ink)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = insight.tendencyBadgeJa,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.White,
                    maxLines = 1
                )
            }
        }

        SwissHairlineDivider()

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (insight.hotspotZones.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    insight.hotspotZones.forEachIndexed { idx, zone ->
                        val isTop = idx == 0
                        Row(
                            modifier = Modifier
                                .border(1.dp, if (isTop) SwissColors.SwissRed else SwissColors.Hairline)
                                .background(if (isTop) SwissColors.SwissRedTint else SwissColors.NeutralSurface)
                                .clickable { onJumpToMeasure(zone.startMeasure) }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(
                                    text = "${zone.labelJa} · ${zone.issueCount}件",
                                    style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                                    color = if (isTop) SwissColors.SwissRed else SwissColors.Ink,
                                    maxLines = 1
                                )
                                Text(
                                    text = zone.dominantPatternJa,
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = SwissColors.InkSecondary,
                                    maxLines = 1
                                )
                            }
                            ChevronRightIcon(
                                color = if (isTop) SwissColors.SwissRed else SwissColors.InkMuted,
                                size = 10.dp
                            )
                        }
                    }
                }
            }

            Text(
                text = insight.narrativeJa,
                style = MaterialTheme.typography.bodySmall.tabular(),
                color = SwissColors.Ink
            )

            insight.vulnerablePartsJa?.let { partsText ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, SwissColors.Hairline)
                        .background(SwissColors.NeutralSurface)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "要確認パート",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = SwissColors.InkSecondary,
                        maxLines = 1
                    )
                    Text(
                        text = partsText,
                        style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.SemiBold),
                        color = SwissColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun PriorityHotspotsCard(
    hotspots: List<SectionHotspot>,
    onSelectMeasure: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AnalyticsSectionHeader(
            indexLabel = "01",
            titleJa = "優先練習箇所 Top 5",
            subtitleJa = "重要度・密度順のリハーサル重点小節 / タップで先頭小節へ移動",
            trailingMetric = "${hotspots.size}か所"
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SwissColors.Ink)
                .background(SwissColors.White)
        ) {
            hotspots.forEachIndexed { index, hotspot ->
                if (index > 0) {
                    SwissHairlineDivider()
                }
                val isTopRank = hotspot.rank == 1
                val rankText = String.format(Locale.US, "%02d", hotspot.rank)
                val measureRangeText = ClinicFormatters.formatMeasureRange(
                    hotspot.startMeasure,
                    hotspot.endMeasure
                )
                val showSeparateRange = hotspot.sectionLabel != measureRangeText

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isTopRank) SwissColors.SwissRedTint else SwissColors.White)
                        .clickable { onSelectMeasure(hotspot.startMeasure) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = rankText,
                        style = MaterialTheme.typography.headlineSmall.tabular().copy(fontWeight = FontWeight.Bold),
                        color = if (isTopRank) SwissColors.SwissRed else SwissColors.Ink,
                        maxLines = 1
                    )

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .border(
                                        1.dp,
                                        if (isTopRank) SwissColors.SwissRed else SwissColors.Ink
                                    )
                                    .background(if (isTopRank) SwissColors.SwissRed else SwissColors.NeutralSurface)
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = hotspot.sectionLabel,
                                    style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                                    color = if (isTopRank) SwissColors.White else SwissColors.Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            if (showSeparateRange) {
                                Text(
                                    text = measureRangeText,
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = SwissColors.InkSecondary,
                                    maxLines = 1
                                )
                            }

                            Text(
                                text = "和声${hotspot.harmonyCount} / リズム${hotspot.rhythmCount}",
                                style = MaterialTheme.typography.labelSmall.tabular().copy(
                                    fontWeight = if (hotspot.criticalCount > 0) FontWeight.SemiBold else FontWeight.Normal
                                ),
                                color = if (hotspot.criticalCount > 0) SwissColors.SwissRed else SwissColors.InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Text(
                            text = hotspot.primaryCauseJa,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = SwissColors.Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    ChevronRightIcon(
                        color = if (isTopRank) SwissColors.SwissRed else SwissColors.InkMuted,
                        size = 12.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun AnalyticsSectionHeader(
    indexLabel: String,
    titleJa: String,
    subtitleJa: String,
    trailingMetric: String? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = indexLabel,
                    style = MaterialTheme.typography.labelMedium.tabular().copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.SwissRed
                )
                Text(
                    text = titleJa,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = subtitleJa,
                style = MaterialTheme.typography.labelSmall,
                color = SwissColors.InkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (trailingMetric != null) {
            Text(
                text = trailingMetric,
                style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.Bold),
                color = SwissColors.Ink,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun PitchDriftChartCard(
    diagnostics: List<MeasureDiagnostic>,
    overallPitchDriftCents: Double?,
    rehearsalMarks: List<Pair<Int, String>>,
    minMeasure: Int,
    maxMeasure: Int,
    selectedMeasureNumber: Int?,
    onJumpToMeasure: (Int) -> Unit
) {
    val textMeasurer = rememberTextMeasurer()
    val pitchPoints = remember(diagnostics) {
        diagnostics.mapNotNull { d ->
            val drift = d.pitchDriftCents?.takeIf { it.isFinite() } ?: return@mapNotNull null
            d.measureNumber to drift
        }
    }
    val allMeasureNumbers = remember(diagnostics, minMeasure, maxMeasure) {
        if (diagnostics.isNotEmpty()) {
            diagnostics.map { it.measureNumber }
        } else {
            (minMeasure..maxMeasure).toList()
        }
    }
    val yRange = remember(pitchPoints) {
        AnalyticsChartGeometry.pitchYRange(pitchPoints.map { it.second })
    }
    val maxAbsDrift = remember(pitchPoints) {
        pitchPoints.maxOfOrNull { abs(it.second) }
    }
    val safeOverallDrift = overallPitchDriftCents?.takeIf { it.isFinite() }
    val trailingSummary = remember(safeOverallDrift, maxAbsDrift) {
        when {
            safeOverallDrift != null -> "平均 ${ClinicFormatters.formatCents(safeOverallDrift)}"
            maxAbsDrift != null -> "最大 ${ClinicFormatters.formatCents(maxAbsDrift)}"
            else -> "--"
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AnalyticsSectionHeader(
            indexLabel = "02",
            titleJa = "ピッチドリフト推移",
            subtitleJa = "±15¢ 許容ライン / 赤点: 超過 / 横軸タップで小節へ移動",
            trailingMetric = trailingSummary
        )

        if (pitchPoints.isEmpty()) {
            ChartEmptyPlaceholder(message = "小節ごとのピッチドリフトデータがありません。")
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(196.dp)
                    .border(1.dp, SwissColors.Hairline)
                    .background(SwissColors.White)
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(allMeasureNumbers) {
                            detectTapGestures { offset ->
                                val bounds = chartPlotBounds(
                                    canvasWidth = size.width.toFloat(),
                                    canvasHeight = size.height.toFloat(),
                                    leftPad = 42.dp.toPx(),
                                    topPad = 24.dp.toPx(),
                                    rightPad = 12.dp.toPx(),
                                    bottomPad = 22.dp.toPx()
                                )
                                val measure = AnalyticsChartGeometry.tapXToMeasure(
                                    tapX = offset.x,
                                    measureNumbers = allMeasureNumbers,
                                    bounds = bounds
                                )
                                if (measure != null) {
                                    onJumpToMeasure(measure)
                                }
                            }
                        }
                ) {
                    val bounds = chartPlotBounds(
                        canvasWidth = size.width,
                        canvasHeight = size.height,
                        leftPad = 42.dp.toPx(),
                        topPad = 24.dp.toPx(),
                        rightPad = 12.dp.toPx(),
                        bottomPad = 22.dp.toPx()
                    )
                    if (bounds.width <= 0f || bounds.height <= 0f) return@Canvas

                    val (minY, maxY) = yRange
                    val dashGuide = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()), 0f)
                    val hairline = 1.dp.toPx()

                    // Subtle ±15¢ tolerance band
                    val yPlus15 = AnalyticsChartGeometry.valueToY(
                        AnalyticsChartGeometry.PITCH_WARN_CENTS, minY, maxY, bounds
                    )
                    val yMinus15 = AnalyticsChartGeometry.valueToY(
                        -AnalyticsChartGeometry.PITCH_WARN_CENTS, minY, maxY, bounds
                    )
                    drawRect(
                        color = SwissColors.NeutralSurface,
                        topLeft = Offset(bounds.left, yPlus15),
                        size = Size(bounds.width, (yMinus15 - yPlus15).coerceAtLeast(0f))
                    )

                    // Vertical rehearsal mark dividers
                    drawRehearsalDividers(
                        rehearsalMarks = rehearsalMarks,
                        minMeasure = minMeasure,
                        maxMeasure = maxMeasure,
                        bounds = bounds,
                        textMeasurer = textMeasurer
                    )

                    // Horizontal guides: ±25¢, ±15¢, 0¢
                    val guideValues = listOf(
                        AnalyticsChartGeometry.PITCH_CRIT_CENTS to "+25¢",
                        AnalyticsChartGeometry.PITCH_WARN_CENTS to "+15¢",
                        0.0 to "0¢",
                        -AnalyticsChartGeometry.PITCH_WARN_CENTS to "-15¢",
                        -AnalyticsChartGeometry.PITCH_CRIT_CENTS to "-25¢"
                    )
                    val axisStyle = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Medium,
                        fontSize = 9.sp,
                        color = SwissColors.InkMuted,
                        fontFeatureSettings = "tnum"
                    )

                    val minLabelSepPx = 16.dp.toPx()
                    val drawnLabelCenters = ArrayList<Float>(guideValues.size)
                    for ((valCents, _) in guideValues) {
                        if (valCents !in minY..maxY) continue
                        val y = AnalyticsChartGeometry.valueToY(valCents, minY, maxY, bounds)
                        val isZero = valCents == 0.0
                        val isCrit = abs(valCents) >= AnalyticsChartGeometry.PITCH_CRIT_CENTS
                        drawLine(
                            color = when {
                                isZero -> SwissColors.InkSecondary
                                isCrit -> SwissColors.SwissRed.copy(alpha = 0.35f)
                                else -> SwissColors.Hairline
                            },
                            start = Offset(bounds.left, y),
                            end = Offset(bounds.right, y),
                            strokeWidth = hairline,
                            pathEffect = if (isZero) null else dashGuide
                        )
                    }
                    val prioritizedGuides = listOf(
                        0.0 to "0¢",
                        AnalyticsChartGeometry.PITCH_WARN_CENTS to "+15¢",
                        -AnalyticsChartGeometry.PITCH_WARN_CENTS to "-15¢",
                        AnalyticsChartGeometry.PITCH_CRIT_CENTS to "+25¢",
                        -AnalyticsChartGeometry.PITCH_CRIT_CENTS to "-25¢"
                    )
                    for ((valCents, label) in prioritizedGuides) {
                        if (valCents !in minY..maxY) continue
                        val y = AnalyticsChartGeometry.valueToY(valCents, minY, maxY, bounds)
                        drawNonOverlappingYAxisLabel(
                            label = label,
                            y = y,
                            bounds = bounds,
                            axisStyle = axisStyle,
                            textMeasurer = textMeasurer,
                            drawnCenterYs = drawnLabelCenters,
                            minSeparationPx = minLabelSepPx
                        )
                    }

                    // Plot frame axes
                    drawLine(
                        color = SwissColors.Hairline,
                        start = Offset(bounds.left, bounds.top),
                        end = Offset(bounds.left, bounds.bottom),
                        strokeWidth = hairline
                    )
                    drawLine(
                        color = SwissColors.Hairline,
                        start = Offset(bounds.left, bounds.bottom),
                        end = Offset(bounds.right, bounds.bottom),
                        strokeWidth = hairline
                    )

                    // Selected measure vertical marker
                    if (selectedMeasureNumber != null && selectedMeasureNumber in minMeasure..maxMeasure) {
                        val selX = AnalyticsChartGeometry.measureToX(
                            selectedMeasureNumber, minMeasure, maxMeasure, bounds
                        )
                        drawLine(
                            color = SwissColors.SwissRed.copy(alpha = 0.45f),
                            start = Offset(selX, bounds.top),
                            end = Offset(selX, bounds.bottom),
                            strokeWidth = 1.25.dp.toPx()
                        )
                    }

                    // Plotted polyline + Swiss Red out-of-tolerance spikes/markers
                    val mapped = pitchPoints.map { (m, drift) ->
                        Triple(
                            AnalyticsChartGeometry.measureToX(m, minMeasure, maxMeasure, bounds),
                            AnalyticsChartGeometry.valueToY(drift, minY, maxY, bounds),
                            abs(drift) >= AnalyticsChartGeometry.PITCH_WARN_CENTS
                        )
                    }
                    val normalStroke = 1.5.dp.toPx()
                    val alertStroke = 2.dp.toPx()
                    for (i in 1 until mapped.size) {
                        val prev = mapped[i - 1]
                        val curr = mapped[i]
                        val outOfTol = prev.third || curr.third
                        drawLine(
                            color = if (outOfTol) SwissColors.SwissRed else SwissColors.Ink,
                            start = Offset(prev.first, prev.second),
                            end = Offset(curr.first, curr.second),
                            strokeWidth = if (outOfTol) alertStroke else normalStroke
                        )
                    }
                    val dotRadius = 3.dp.toPx()
                    val smallDotRadius = 2.dp.toPx()
                    for ((px, py, isAlert) in mapped) {
                        if (isAlert) {
                            drawCircle(
                                color = SwissColors.SwissRed,
                                radius = dotRadius,
                                center = Offset(px, py)
                            )
                        } else if (mapped.size <= 32) {
                            drawCircle(
                                color = SwissColors.Ink,
                                radius = smallDotRadius,
                                center = Offset(px, py)
                            )
                        }
                    }

                    // X-axis measure ticks (1小節 .. N小節)
                    drawMeasureXAxisTicks(
                        minMeasure = minMeasure,
                        maxMeasure = maxMeasure,
                        bounds = bounds,
                        textMeasurer = textMeasurer
                    )
                }
            }
        }
    }
}

@Composable
private fun TempoStabilityChartCard(
    diagnostics: List<MeasureDiagnostic>,
    expectedBpm: Double?,
    averageBpm: Double?,
    rehearsalMarks: List<Pair<Int, String>>,
    minMeasure: Int,
    maxMeasure: Int,
    selectedMeasureNumber: Int?,
    onJumpToMeasure: (Int) -> Unit
) {
    val textMeasurer = rememberTextMeasurer()
    val bpmPoints = remember(diagnostics) {
        diagnostics.mapNotNull { d ->
            val bpm = d.localBpm?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
            d.measureNumber to bpm
        }
    }
    val smoothedBpmPoints = remember(bpmPoints) {
        AnalyticsChartGeometry.smoothBpmSeries(bpmPoints)
    }
    val allMeasureNumbers = remember(diagnostics, minMeasure, maxMeasure) {
        if (diagnostics.isNotEmpty()) {
            diagnostics.map { it.measureNumber }
        } else {
            (minMeasure..maxMeasure).toList()
        }
    }
    val refBpm = remember(expectedBpm, averageBpm, bpmPoints) {
        expectedBpm?.takeIf { it.isFinite() && it > 0.0 }
            ?: averageBpm?.takeIf { it.isFinite() && it > 0.0 }
            ?: bpmPoints.map { it.second }.takeIf { it.isNotEmpty() }?.average()
    }
    val yRange = remember(smoothedBpmPoints, refBpm) {
        AnalyticsChartGeometry.tempoYRange(
            localBpms = smoothedBpmPoints.map { it.second },
            referenceBpm = refBpm ?: 120.0
        )
    }
    val safeAverageBpm = averageBpm?.takeIf { it.isFinite() && it > 0.0 }
    val safeExpectedBpm = expectedBpm?.takeIf { it.isFinite() && it > 0.0 }
    val trailingSummary = remember(safeAverageBpm, safeExpectedBpm) {
        when {
            safeAverageBpm != null && safeExpectedBpm != null ->
                "${ClinicFormatters.formatBpm(safeAverageBpm)} / 基準 ${safeExpectedBpm.roundToInt()}"
            safeAverageBpm != null -> ClinicFormatters.formatBpm(safeAverageBpm)
            safeExpectedBpm != null -> "基準 ${ClinicFormatters.formatBpm(safeExpectedBpm)}"
            else -> "-- BPM"
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AnalyticsSectionHeader(
            indexLabel = "03",
            titleJa = "テンポ安定度推移",
            subtitleJa = "基準BPM ±4% 許容帯 / 赤: 走り・モタり超過 / タップで小節へ移動",
            trailingMetric = trailingSummary
        )

        if (smoothedBpmPoints.isEmpty() || refBpm == null) {
            ChartEmptyPlaceholder(message = "小節ごとのテンポ推移データがありません。")
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(196.dp)
                    .border(1.dp, SwissColors.Hairline)
                    .background(SwissColors.White)
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(allMeasureNumbers) {
                            detectTapGestures { offset ->
                                val bounds = chartPlotBounds(
                                    canvasWidth = size.width.toFloat(),
                                    canvasHeight = size.height.toFloat(),
                                    leftPad = 42.dp.toPx(),
                                    topPad = 24.dp.toPx(),
                                    rightPad = 12.dp.toPx(),
                                    bottomPad = 22.dp.toPx()
                                )
                                val measure = AnalyticsChartGeometry.tapXToMeasure(
                                    tapX = offset.x,
                                    measureNumbers = allMeasureNumbers,
                                    bounds = bounds
                                )
                                if (measure != null) {
                                    onJumpToMeasure(measure)
                                }
                            }
                        }
                ) {
                    val bounds = chartPlotBounds(
                        canvasWidth = size.width,
                        canvasHeight = size.height,
                        leftPad = 42.dp.toPx(),
                        topPad = 24.dp.toPx(),
                        rightPad = 12.dp.toPx(),
                        bottomPad = 22.dp.toPx()
                    )
                    if (bounds.width <= 0f || bounds.height <= 0f) return@Canvas

                    val (minY, maxY) = yRange
                    val upperTol = refBpm * (1.0 + AnalyticsChartGeometry.TEMPO_TOLERANCE_RATIO)
                    val lowerTol = refBpm * (1.0 - AnalyticsChartGeometry.TEMPO_TOLERANCE_RATIO)
                    val dashGuide = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()), 0f)
                    val hairline = 1.dp.toPx()

                    // ±4% tempo corridor band
                    val yUpper = AnalyticsChartGeometry.valueToY(upperTol, minY, maxY, bounds)
                    val yLower = AnalyticsChartGeometry.valueToY(lowerTol, minY, maxY, bounds)
                    drawRect(
                        color = SwissColors.NeutralSurface,
                        topLeft = Offset(bounds.left, yUpper),
                        size = Size(bounds.width, (yLower - yUpper).coerceAtLeast(0f))
                    )

                    // Rehearsal mark vertical dividers
                    drawRehearsalDividers(
                        rehearsalMarks = rehearsalMarks,
                        minMeasure = minMeasure,
                        maxMeasure = maxMeasure,
                        bounds = bounds,
                        textMeasurer = textMeasurer
                    )

                    val axisStyle = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Medium,
                        fontSize = 9.sp,
                        color = SwissColors.InkMuted,
                        fontFeatureSettings = "tnum"
                    )

                    // ±4% dashed corridor lines + reference BPM dashed center line (reference BPM prioritized for labels)
                    val bpmGuides = listOf(
                        refBpm to "${refBpm.roundToInt()}",
                        upperTol to "${upperTol.roundToInt()}",
                        lowerTol to "${lowerTol.roundToInt()}"
                    )
                    val minLabelSepPx = 16.dp.toPx()
                    val drawnLabelCenters = ArrayList<Float>(bpmGuides.size)
                    for ((valBpm, label) in bpmGuides) {
                        val y = AnalyticsChartGeometry.valueToY(valBpm, minY, maxY, bounds)
                        val isRef = valBpm == refBpm
                        drawLine(
                            color = if (isRef) SwissColors.InkSecondary else SwissColors.Hairline,
                            start = Offset(bounds.left, y),
                            end = Offset(bounds.right, y),
                            strokeWidth = hairline,
                            pathEffect = dashGuide
                        )
                        drawNonOverlappingYAxisLabel(
                            label = label,
                            y = y,
                            bounds = bounds,
                            axisStyle = axisStyle,
                            textMeasurer = textMeasurer,
                            drawnCenterYs = drawnLabelCenters,
                            minSeparationPx = minLabelSepPx
                        )
                    }

                    // Plot frame axes
                    drawLine(
                        color = SwissColors.Hairline,
                        start = Offset(bounds.left, bounds.top),
                        end = Offset(bounds.left, bounds.bottom),
                        strokeWidth = hairline
                    )
                    drawLine(
                        color = SwissColors.Hairline,
                        start = Offset(bounds.left, bounds.bottom),
                        end = Offset(bounds.right, bounds.bottom),
                        strokeWidth = hairline
                    )

                    // Selected measure vertical marker
                    if (selectedMeasureNumber != null && selectedMeasureNumber in minMeasure..maxMeasure) {
                        val selX = AnalyticsChartGeometry.measureToX(
                            selectedMeasureNumber, minMeasure, maxMeasure, bounds
                        )
                        drawLine(
                            color = SwissColors.SwissRed.copy(alpha = 0.45f),
                            start = Offset(selX, bounds.top),
                            end = Offset(selX, bounds.bottom),
                            strokeWidth = 1.25.dp.toPx()
                        )
                    }

                    // Plotted smoothed BPM curve with Swiss Red out-of-corridor & clipped-border highlights
                    val mapped = smoothedBpmPoints.map { (m, bpm) ->
                        val ratioDiff = abs(bpm - refBpm) / refBpm
                        val clipState = when {
                            bpm > maxY -> 1
                            bpm < minY -> -1
                            else -> 0
                        }
                        TempoPlotPoint(
                            x = AnalyticsChartGeometry.measureToX(m, minMeasure, maxMeasure, bounds),
                            y = AnalyticsChartGeometry.valueToY(bpm, minY, maxY, bounds),
                            isAlert = ratioDiff >= AnalyticsChartGeometry.TEMPO_TOLERANCE_RATIO || clipState != 0,
                            clipState = clipState
                        )
                    }
                    val normalStroke = 1.5.dp.toPx()
                    val alertStroke = 2.dp.toPx()
                    for (i in 1 until mapped.size) {
                        val prev = mapped[i - 1]
                        val curr = mapped[i]
                        val outOfTol = prev.isAlert || curr.isAlert
                        drawLine(
                            color = if (outOfTol) SwissColors.SwissRed else SwissColors.Ink,
                            start = Offset(prev.x, prev.y),
                            end = Offset(curr.x, curr.y),
                            strokeWidth = if (outOfTol) alertStroke else normalStroke
                        )
                    }
                    val dotRadius = 3.dp.toPx()
                    val smallDotRadius = 2.dp.toPx()
                    for (pt in mapped) {
                        when {
                            pt.clipState != 0 -> drawClippedBorderDiamondMarker(
                                x = pt.x,
                                y = pt.y,
                                isTopBorder = pt.clipState > 0
                            )
                            pt.isAlert -> drawCircle(
                                color = SwissColors.SwissRed,
                                radius = dotRadius,
                                center = Offset(pt.x, pt.y)
                            )
                            mapped.size <= 32 -> drawCircle(
                                color = SwissColors.Ink,
                                radius = smallDotRadius,
                                center = Offset(pt.x, pt.y)
                            )
                        }
                    }

                    // X-axis ticks
                    drawMeasureXAxisTicks(
                        minMeasure = minMeasure,
                        maxMeasure = maxMeasure,
                        bounds = bounds,
                        textMeasurer = textMeasurer
                    )
                }
            }
        }
    }
}

@Composable
private fun PartHealthBreakdownCard(
    rows: List<PartHealthRow>,
    onSelectPartFilter: (String?) -> Unit
) {
    val maxTotal = remember(rows) { rows.maxOfOrNull { it.totalCount }?.coerceAtLeast(1) ?: 1 }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AnalyticsSectionHeader(
            indexLabel = "04",
            titleJa = "パート別診断サマリー",
            subtitleJa = "楽譜順パート別指摘件数 / 行をタップで該当パートに絞り込み"
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SwissColors.Hairline)
                .background(SwissColors.White)
        ) {
            rows.forEachIndexed { index, row ->
                if (index > 0) {
                    SwissHairlineDivider()
                }
                val isEnsembleRow = row.partName == null
                val fillFraction = (row.totalCount.toFloat() / maxTotal.toFloat()).coerceIn(0f, 1f)
                val barColor = when {
                    row.criticalCount > 0 -> SwissColors.SwissRed
                    row.totalCount > 0 -> SwissColors.Ink
                    else -> SwissColors.Hairline
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isEnsembleRow) SwissColors.NeutralSurface else SwissColors.White)
                        .clickable { onSelectPartFilter(row.partName) }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = row.displayLabel,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (isEnsembleRow) FontWeight.Bold else FontWeight.SemiBold
                        ),
                        color = SwissColors.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(104.dp)
                    )

                    // Horizontal Swiss hairline / red bar
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(8.dp)
                            .border(1.dp, SwissColors.Hairline)
                            .background(SwissColors.White)
                    ) {
                        if (row.totalCount > 0) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(fillFraction.coerceAtLeast(0.04f))
                                    .fillMaxHeight()
                                    .background(barColor)
                            )
                        }
                    }

                    // Tabular Harmony / Rhythm counts
                    Text(
                        text = "和${row.harmonyCount} リ${row.rhythmCount}",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = SwissColors.InkSecondary,
                        maxLines = 1,
                        modifier = Modifier.width(58.dp)
                    )

                    Text(
                        text = "${row.totalCount}件",
                        style = MaterialTheme.typography.labelMedium.tabular().copy(fontWeight = FontWeight.Bold),
                        color = if (row.criticalCount > 0) SwissColors.SwissRed else SwissColors.Ink,
                        maxLines = 1,
                        modifier = Modifier.width(36.dp)
                    )

                    ChevronRightIcon(color = SwissColors.InkMuted, size = 11.dp)
                }
            }
        }
    }
}

@Composable
private fun RehearsalHealthIndexCard(score: RehearsalHealthScore) {
    val gradeAccent = if (score.overallScore < 60) SwissColors.SwissRed else SwissColors.Ink

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AnalyticsSectionHeader(
            indexLabel = "05",
            titleJa = "総合スコア",
            subtitleJa = "Rehearsal Health Index (0–100)"
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SwissColors.Ink)
                .background(SwissColors.White)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "${score.overallScore}",
                        style = MaterialTheme.typography.displaySmall.tabular().copy(fontWeight = FontWeight.Bold),
                        color = gradeAccent
                    )
                    Text(
                        text = "/ 100",
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = SwissColors.InkMuted,
                        modifier = Modifier.padding(bottom = 5.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .background(gradeAccent)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "GRADE ${score.gradeLabel}",
                        style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.Bold),
                        color = SwissColors.White
                    )
                }
            }

            Text(
                text = score.summaryJa,
                style = MaterialTheme.typography.bodySmall,
                color = SwissColors.InkSecondary,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
            )

            SwissHairlineDivider()

            Row(modifier = Modifier.fillMaxWidth()) {
                SubScoreCell(
                    label = "音程精度",
                    value = score.pitchScore,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(56.dp)
                        .background(SwissColors.Hairline)
                )
                SubScoreCell(
                    label = "リズム安定",
                    value = score.rhythmScore,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(56.dp)
                        .background(SwissColors.Hairline)
                )
                SubScoreCell(
                    label = "アンサンブル",
                    value = score.ensembleScore,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun SubScoreCell(
    label: String,
    value: Int,
    modifier: Modifier = Modifier
) {
    val accent = if (value < 60) SwissColors.SwissRed else SwissColors.Ink
    Column(
        modifier = modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = SwissColors.InkMuted,
            maxLines = 1
        )
        Text(
            text = "$value",
            style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
            color = accent,
            maxLines = 1
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .background(SwissColors.Hairline)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth((value / 100f).coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .background(accent)
            )
        }
    }
}

@Composable
private fun ChartEmptyPlaceholder(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp)
            .border(1.dp, SwissColors.Hairline)
            .background(SwissColors.NeutralSurface)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = SwissColors.InkSecondary
        )
    }
}

private fun chartPlotBounds(
    canvasWidth: Float,
    canvasHeight: Float,
    leftPad: Float,
    topPad: Float,
    rightPad: Float,
    bottomPad: Float
): ChartPlotBounds = ChartPlotBounds(
    left = leftPad,
    top = topPad,
    right = (canvasWidth - rightPad).coerceAtLeast(leftPad),
    bottom = (canvasHeight - bottomPad).coerceAtLeast(topPad)
)

private fun DrawScope.drawRehearsalDividers(
    rehearsalMarks: List<Pair<Int, String>>,
    minMeasure: Int,
    maxMeasure: Int,
    bounds: ChartPlotBounds,
    textMeasurer: TextMeasurer
) {
    if (rehearsalMarks.isEmpty()) return
    val style = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 8.5.sp,
        color = SwissColors.Ink
    )
    val hairline = 1.dp.toPx()
    val minLabelGap = 28.dp.toPx()
    var lastLabelRightX = Float.NEGATIVE_INFINITY

    for ((measureNum, mark) in rehearsalMarks) {
        if (measureNum !in minMeasure..maxMeasure) continue
        val x = AnalyticsChartGeometry.measureToX(measureNum, minMeasure, maxMeasure, bounds)
        drawLine(
            color = SwissColors.Hairline,
            start = Offset(x, bounds.top),
            end = Offset(x, bounds.bottom),
            strokeWidth = hairline
        )

        val measured = textMeasurer.measure(mark, style)
        val padX = 3.dp.toPx()
        val padY = 1.dp.toPx()
        val boxW = measured.size.width + padX * 2
        val boxH = measured.size.height + padY * 2
        val boxX = x.coerceAtMost((bounds.right - boxW).coerceAtLeast(bounds.left))
        val boxY = (bounds.top - boxH - 3.dp.toPx()).coerceAtLeast(3.dp.toPx())

        if (boxX >= lastLabelRightX + 4.dp.toPx() && (lastLabelRightX == Float.NEGATIVE_INFINITY || x - lastLabelRightX >= minLabelGap - boxW)) {
            drawRect(
                color = SwissColors.NeutralSurface,
                topLeft = Offset(boxX, boxY),
                size = Size(boxW, boxH)
            )
            drawRect(
                color = SwissColors.Hairline,
                topLeft = Offset(boxX, boxY),
                size = Size(boxW, boxH),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = hairline)
            )
            drawText(
                textLayoutResult = measured,
                topLeft = Offset(boxX + padX, boxY + padY)
            )
            lastLabelRightX = boxX + boxW
        }
    }
}

private fun DrawScope.drawMeasureXAxisTicks(
    minMeasure: Int,
    maxMeasure: Int,
    bounds: ChartPlotBounds,
    textMeasurer: TextMeasurer
) {
    val style = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 9.sp,
        color = SwissColors.InkMuted,
        fontFeatureSettings = "tnum"
    )
    val ticks = if (maxMeasure <= minMeasure) {
        listOf(minMeasure)
    } else if (maxMeasure - minMeasure <= 3) {
        listOf(minMeasure, maxMeasure)
    } else {
        val mid = (minMeasure + maxMeasure) / 2
        listOf(minMeasure, mid, maxMeasure).distinct()
    }
    val labelY = (bounds.bottom + 4.dp.toPx()).coerceAtMost((size.height - 12.dp.toPx()).coerceAtLeast(0f))
    for ((index, m) in ticks.withIndex()) {
        val x = AnalyticsChartGeometry.measureToX(m, minMeasure, maxMeasure, bounds)
        val measured = textMeasurer.measure(ClinicFormatters.formatMeasureIndex(m), style)
        val maxX = (bounds.right - measured.size.width).coerceAtLeast(bounds.left)
        val drawX = when {
            ticks.size == 1 -> (x - measured.size.width * 0.5f).coerceIn(bounds.left, maxX)
            index == 0 -> bounds.left
            index == ticks.lastIndex -> maxX
            else -> (x - measured.size.width * 0.5f).coerceIn(bounds.left, maxX)
        }
        drawText(
            textLayoutResult = measured,
            topLeft = Offset(drawX, labelY)
        )
    }
}

private data class TempoPlotPoint(
    val x: Float,
    val y: Float,
    val isAlert: Boolean,
    val clipState: Int
)

private fun DrawScope.drawNonOverlappingYAxisLabel(
    label: String,
    y: Float,
    bounds: ChartPlotBounds,
    axisStyle: TextStyle,
    textMeasurer: TextMeasurer,
    drawnCenterYs: MutableList<Float>,
    minSeparationPx: Float
) {
    val measured = textMeasurer.measure(label, axisStyle)
    val maxLabelY = (size.height - measured.size.height).coerceAtLeast(0f)
    val topY = (y - measured.size.height * 0.5f).coerceIn(0f, maxLabelY)
    val centerY = topY + measured.size.height * 0.5f
    if (drawnCenterYs.any { abs(it - centerY) < minSeparationPx }) return
    drawnCenterYs.add(centerY)
    drawText(
        textLayoutResult = measured,
        topLeft = Offset(
            (bounds.left - measured.size.width - 5.dp.toPx()).coerceAtLeast(2.dp.toPx()),
            topY
        )
    )
}

private fun DrawScope.drawClippedBorderDiamondMarker(
    x: Float,
    y: Float,
    isTopBorder: Boolean
) {
    val r = 3.5.dp.toPx()
    val tickLen = 4.dp.toPx()
    val tickEndY = if (isTopBorder) {
        (y - tickLen).coerceAtLeast(0f)
    } else {
        (y + tickLen).coerceAtMost(size.height)
    }
    drawLine(
        color = SwissColors.SwissRed,
        start = Offset(x, y),
        end = Offset(x, tickEndY),
        strokeWidth = 1.5.dp.toPx()
    )
    val diamond = Path().apply {
        moveTo(x, y - r)
        lineTo(x + r, y)
        lineTo(x, y + r)
        lineTo(x - r, y)
        close()
    }
    drawPath(path = diamond, color = SwissColors.SwissRed)
}
