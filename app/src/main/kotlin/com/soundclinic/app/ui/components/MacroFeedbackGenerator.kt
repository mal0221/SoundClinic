package com.soundclinic.app.ui.components

import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.model.AnalysisMode
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.ScoreDocument
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Contiguous or section-grouped measure cluster highlighting where pitch or rhythm issues concentrate.
 */
data class MacroZoneCluster(
    val labelJa: String,
    val startMeasure: Int,
    val endMeasure: Int,
    val issueCount: Int,
    val criticalCount: Int,
    val dominantPatternJa: String
)

/**
 * Macro breakdown of a song phase (`序盤` / `中盤` / `終盤`, or `全曲` for short pieces).
 */
data class SongPhaseProfile(
    val phaseNameJa: String,
    val measureRangeLabel: String,
    val startMeasure: Int,
    val endMeasure: Int,
    val harmonyCount: Int,
    val rhythmCount: Int,
    val pitchStatusJa: String,
    val rhythmStatusJa: String,
    val pitchHasConcern: Boolean,
    val rhythmHasConcern: Boolean
)

/**
 * Category-level macro diagnostic summary for Pitch/Harmony or Rhythm/Tempo.
 */
data class MacroCategoryInsight(
    val tendencyBadgeJa: String,
    val hasConcern: Boolean,
    val hotspotZones: List<MacroZoneCluster>,
    val narrativeJa: String,
    val vulnerablePartsJa: String?
)

/**
 * Complete deterministic macro review (`全体総評`) synthesized from an [AnalysisReport]
 * and optional [ScoreDocument].
 */
data class MacroFeedbackSummary(
    val headlineJa: String,
    val overallVerdictJa: String,
    val pitchInsight: MacroCategoryInsight,
    val rhythmInsight: MacroCategoryInsight,
    val phaseProfiles: List<SongPhaseProfile>,
    val strengthsJa: List<String>,
    val actionPlanJa: List<String>
)

/**
 * Raw diagnostic metric row used by [MacroFeedbackGenerator.generateFromRaw] so non-finite
 * (`NaN` / `Infinity`) inputs can be sanitized deterministically without throwing.
 */
data class RawMeasureMetric(
    val measureNumber: Int,
    val pitchDriftCents: Double? = null,
    val localBpm: Double? = null
)

/**
 * Raw issue snapshot used by [MacroFeedbackGenerator.generateFromRaw] for defensive sanitization.
 */
data class RawIssueMetric(
    val category: IssueCategory,
    val type: IssueType,
    val severity: IssueSeverity,
    val measureNumber: Int,
    val deviationCents: Double? = null,
    val deviationMs: Double? = null,
    val localBpm: Double? = null,
    val expectedBpm: Double? = null,
    val attributedParts: List<String> = emptyList(),
    val attributionConfidence: AttributionConfidence = AttributionConfidence.ENSEMBLE,
    val isMixedHighLow: Boolean = false
)

/**
 * Pure deterministic macro feedback engine producing human-readable Japanese overall reviews
 * (`全体総評`) strictly grounded in actual [AnalysisReport] and [ScoreDocument] metrics.
 */
object MacroFeedbackGenerator {

    private const val PITCH_DRIFT_CONCERN_CENTS = 15.0
    private const val PITCH_STABLE_AXIS_CENTS = 12.0
    private const val HALF_DRIFT_SHIFT_CENTS = 10.0
    private const val TEMPO_CONCERN_PCT = 4.0
    private const val TEMPO_STABLE_PCT = 3.0
    private const val DEFAULT_PRE_MARK_LABEL = "Intro"

    fun generate(
        report: AnalysisReport,
        score: ScoreDocument? = null
    ): MacroFeedbackSummary {
        val rawIssues = report.issues.map { issue ->
            RawIssueMetric(
                category = issue.category,
                type = issue.type,
                severity = issue.severity,
                measureNumber = issue.measureNumber,
                deviationCents = issue.deviationCents,
                deviationMs = issue.deviationMs,
                localBpm = issue.localBpm,
                expectedBpm = issue.expectedBpm,
                attributedParts = issue.attributedParts,
                attributionConfidence = issue.attributionConfidence,
                isMixedHighLow = issue.isMixedHighLow
            )
        }
        val rawDiagnostics = report.measureDiagnostics.map { d ->
            RawMeasureMetric(
                measureNumber = d.measureNumber,
                pitchDriftCents = d.pitchDriftCents,
                localBpm = d.localBpm
            )
        }
        return generateFromRaw(
            mode = report.mode,
            reportedTotalMeasures = report.totalMeasures,
            issues = rawIssues,
            measureMetrics = rawDiagnostics,
            overallPitchDriftCents = report.overallPitchDriftCents,
            averageBpm = report.averageBpm,
            expectedBpm = report.expectedBpm,
            score = score
        )
    }

    /**
     * Low-level entry point that defensively filters `NaN`/`Infinity` and invalid measure numbers.
     */
    fun generateFromRaw(
        mode: AnalysisMode = AnalysisMode.SCORE_GUIDED,
        reportedTotalMeasures: Int,
        issues: List<RawIssueMetric>,
        measureMetrics: List<RawMeasureMetric>,
        overallPitchDriftCents: Double? = null,
        averageBpm: Double? = null,
        expectedBpm: Double? = null,
        score: ScoreDocument? = null
    ): MacroFeedbackSummary {
        val sanitizedIssues = issues.map { it.sanitize() }
        val sanitizedMetrics = measureMetrics
            .filter { it.measureNumber >= 1 }
            .sortedBy { it.measureNumber }
            .map { m ->
                RawMeasureMetric(
                    measureNumber = m.measureNumber,
                    pitchDriftCents = m.pitchDriftCents?.takeIf { it.isFinite() },
                    localBpm = m.localBpm?.takeIf { it.isFinite() && it > 0.0 }
                )
            }

        val safeOverallDrift = overallPitchDriftCents?.takeIf { it.isFinite() }
        val safeAverageBpm = averageBpm?.takeIf { it.isFinite() && it > 0.0 }
        val safeExpectedBpm = expectedBpm?.takeIf { it.isFinite() && it > 0.0 }
        val referenceBpm = safeExpectedBpm ?: safeAverageBpm

        val totalMeasures = maxOf(
            reportedTotalMeasures,
            score?.measures?.maxOfOrNull { it.number } ?: 0,
            sanitizedMetrics.maxOfOrNull { it.measureNumber } ?: 0,
            sanitizedIssues.maxOfOrNull { it.measureNumber } ?: 0,
            1
        )

        val scorePartOrder = score?.parts.orEmpty()
            .mapIndexed { idx, part -> part.name.trim().lowercase(Locale.ROOT) to idx }
            .toMap()
        val allowPartAttribution = mode == AnalysisMode.SCORE_GUIDED

        val rehearsalSections = buildRehearsalSections(score, totalMeasures)
        val phaseBounds = buildPhaseBounds(totalMeasures)

        val harmonyIssues = sanitizedIssues.filter { it.category == IssueCategory.HARMONY }
        val rhythmIssues = sanitizedIssues.filter { it.category == IssueCategory.RHYTHM }

        val phaseProfiles = phaseBounds.map { bound ->
            buildPhaseProfile(
                bound = bound,
                harmonyIssues = harmonyIssues.filter { it.measureNumber in bound.startMeasure..bound.endMeasure },
                rhythmIssues = rhythmIssues.filter { it.measureNumber in bound.startMeasure..bound.endMeasure },
                metrics = sanitizedMetrics.filter { it.measureNumber in bound.startMeasure..bound.endMeasure },
                referenceBpm = referenceBpm
            )
        }

        val halfPitchDelta = computeHalfPitchDelta(sanitizedMetrics, totalMeasures)

        val pitchHotspots = clusterIssues(
            category = IssueCategory.HARMONY,
            categoryIssues = harmonyIssues,
            metrics = sanitizedMetrics,
            totalMeasures = totalMeasures,
            phaseProfiles = phaseProfiles,
            rehearsalSections = rehearsalSections,
            referenceBpm = referenceBpm
        )
        val rhythmHotspots = clusterIssues(
            category = IssueCategory.RHYTHM,
            categoryIssues = rhythmIssues,
            metrics = sanitizedMetrics,
            totalMeasures = totalMeasures,
            phaseProfiles = phaseProfiles,
            rehearsalSections = rehearsalSections,
            referenceBpm = referenceBpm
        )

        val pitchInsight = buildPitchInsight(
            harmonyIssues = harmonyIssues,
            hotspotZones = pitchHotspots,
            overallPitchDriftCents = safeOverallDrift,
            halfPitchDelta = halfPitchDelta,
            allowPartAttribution = allowPartAttribution,
            scorePartOrder = scorePartOrder
        )

        val rhythmInsight = buildRhythmInsight(
            rhythmIssues = rhythmIssues,
            hotspotZones = rhythmHotspots,
            phaseProfiles = phaseProfiles,
            averageBpm = safeAverageBpm,
            expectedBpm = safeExpectedBpm,
            allowPartAttribution = allowPartAttribution,
            scorePartOrder = scorePartOrder
        )

        val strengths = buildStrengths(
            totalMeasures = totalMeasures,
            allIssues = sanitizedIssues,
            pitchInsight = pitchInsight,
            rhythmInsight = rhythmInsight,
            phaseProfiles = phaseProfiles,
            overallPitchDriftCents = safeOverallDrift,
            averageBpm = safeAverageBpm,
            expectedBpm = safeExpectedBpm
        )

        val actionPlan = buildActionPlan(
            allIssues = sanitizedIssues,
            pitchInsight = pitchInsight,
            rhythmInsight = rhythmInsight,
            allowPartAttribution = allowPartAttribution,
            scorePartOrder = scorePartOrder
        )

        val headline = buildHeadline(
            allIssues = sanitizedIssues,
            pitchInsight = pitchInsight,
            rhythmInsight = rhythmInsight
        )

        val overallVerdict = buildOverallVerdict(
            totalMeasures = totalMeasures,
            harmonyCount = harmonyIssues.size,
            rhythmCount = rhythmIssues.size,
            criticalCount = sanitizedIssues.count { it.severity == IssueSeverity.CRITICAL },
            phaseProfiles = phaseProfiles,
            pitchInsight = pitchInsight,
            rhythmInsight = rhythmInsight,
            overallPitchDriftCents = safeOverallDrift,
            averageBpm = safeAverageBpm,
            expectedBpm = safeExpectedBpm
        )

        return MacroFeedbackSummary(
            headlineJa = headline,
            overallVerdictJa = overallVerdict,
            pitchInsight = pitchInsight,
            rhythmInsight = rhythmInsight,
            phaseProfiles = phaseProfiles,
            strengthsJa = strengths,
            actionPlanJa = actionPlan
        )
    }

    private data class PhaseBound(
        val nameJa: String,
        val startMeasure: Int,
        val endMeasure: Int
    )

    private data class RehearsalSectionSpan(
        val label: String,
        val startMeasure: Int,
        val endMeasure: Int
    )

    private fun RawIssueMetric.sanitize(): RawIssueMetric = copy(
        measureNumber = measureNumber.coerceAtLeast(1),
        deviationCents = deviationCents?.takeIf { it.isFinite() },
        deviationMs = deviationMs?.takeIf { it.isFinite() },
        localBpm = localBpm?.takeIf { it.isFinite() && it > 0.0 },
        expectedBpm = expectedBpm?.takeIf { it.isFinite() && it > 0.0 }
    )

    private fun buildPhaseBounds(totalMeasures: Int): List<PhaseBound> {
        if (totalMeasures < 6) {
            return listOf(PhaseBound(nameJa = "全曲", startMeasure = 1, endMeasure = totalMeasures))
        }
        val p1 = totalMeasures / 3
        val p2 = ((totalMeasures.toLong() * 2L) / 3L).toInt()
        return listOf(
            PhaseBound(nameJa = "序盤", startMeasure = 1, endMeasure = p1),
            PhaseBound(nameJa = "中盤", startMeasure = p1 + 1, endMeasure = p2),
            PhaseBound(nameJa = "終盤", startMeasure = p2 + 1, endMeasure = totalMeasures)
        )
    }

    private fun buildRehearsalSections(
        score: ScoreDocument?,
        totalMeasures: Int
    ): List<RehearsalSectionSpan> {
        val sortedMeasures = score?.measures?.sortedBy { it.number }.orEmpty()
        if (sortedMeasures.none { !it.rehearsalMark.isNullOrBlank() }) return emptyList()

        val result = ArrayList<RehearsalSectionSpan>()
        var currentLabel: String? = null
        var currentStart = 1
        var currentEnd = 1

        for (measure in sortedMeasures) {
            val mark = measure.rehearsalMark?.trim()?.takeIf { it.isNotEmpty() }
            if (mark != null) {
                if (currentLabel != null) {
                    result.add(RehearsalSectionSpan(currentLabel, currentStart, currentEnd))
                }
                currentLabel = mark
                currentStart = measure.number.coerceAtLeast(1)
                currentEnd = currentStart
            } else if (currentLabel == null) {
                currentLabel = DEFAULT_PRE_MARK_LABEL
                currentStart = measure.number.coerceAtLeast(1)
                currentEnd = currentStart
            } else {
                currentEnd = maxOf(currentEnd, measure.number)
            }
        }
        if (currentLabel != null) {
            result.add(RehearsalSectionSpan(currentLabel, currentStart, maxOf(currentEnd, totalMeasures)))
        }
        return if (result.size >= 2) result else emptyList()
    }

    private fun buildPhaseProfile(
        bound: PhaseBound,
        harmonyIssues: List<RawIssueMetric>,
        rhythmIssues: List<RawIssueMetric>,
        metrics: List<RawMeasureMetric>,
        referenceBpm: Double?
    ): SongPhaseProfile {
        val finiteDrifts = metrics.mapNotNull { it.pitchDriftCents }
        val medianDrift = medianOrNull(finiteDrifts)

        val finiteBpms = metrics.mapNotNull { it.localBpm }
        val medianBpm = medianOrNull(finiteBpms)
        val bpmDiffPct = if (medianBpm != null && referenceBpm != null && referenceBpm > 0.0) {
            ((medianBpm - referenceBpm) / referenceBpm * 100.0).takeIf { it.isFinite() }
        } else {
            null
        }

        // Pitch classification
        var mixedCount = 0
        var flatCount = 0
        var sharpCount = 0
        var wrongMissingCount = 0
        var harmonyCrit = 0
        for (issue in harmonyIssues) {
            if (issue.severity == IssueSeverity.CRITICAL) harmonyCrit++
            when {
                issue.isMixedHighLow || issue.type == IssueType.HARMONY_UNISON_SPREAD -> mixedCount++
                issue.type == IssueType.HARMONY_WRONG_TONE || issue.type == IssueType.HARMONY_MISSING_TONE -> wrongMissingCount++
                issue.type == IssueType.HARMONY_FLAT -> flatCount++
                issue.type == IssueType.HARMONY_SHARP -> sharpCount++
                issue.type == IssueType.HARMONY_CHORD_DRIFT -> {
                    val cents = issue.deviationCents
                    when {
                        cents != null && cents > 0.0 -> sharpCount++
                        cents != null && cents < 0.0 -> flatCount++
                        else -> flatCount++
                    }
                }
            }
        }

        val hasStrongDrift = medianDrift != null && abs(medianDrift) >= PITCH_DRIFT_CONCERN_CENTS
        val pitchHasConcern = harmonyIssues.isNotEmpty() || hasStrongDrift
        val isMixedDominant = mixedCount > 0 && mixedCount >= maxOf(flatCount, sharpCount, wrongMissingCount) ||
            (flatCount >= 2 && sharpCount >= 2 && minOf(flatCount, sharpCount) * 2 >= maxOf(flatCount, sharpCount))

        val pitchStatusJa = when {
            !pitchHasConcern -> "安定"
            isMixedDominant -> if (mixedCount >= 3 || harmonyCrit >= 2 || harmonyIssues.size >= 4) "高低混在多" else "高低混在"
            wrongMissingCount > 0 && wrongMissingCount >= maxOf(flatCount, sharpCount) -> "誤音・欠音あり"
            flatCount > sharpCount -> "低め傾向"
            sharpCount > flatCount -> "高め傾向"
            flatCount > 0 && sharpCount > 0 -> "高低混在"
            medianDrift != null && medianDrift <= -PITCH_DRIFT_CONCERN_CENTS -> "低め傾向"
            medianDrift != null && medianDrift >= PITCH_DRIFT_CONCERN_CENTS -> "高め傾向"
            else -> "音程揺れ"
        }

        // Rhythm classification
        var rushingCount = 0
        var draggingCount = 0
        var earlyCount = 0
        var lateCount = 0
        var spreadCount = 0
        var rhythmCrit = 0
        for (issue in rhythmIssues) {
            if (issue.severity == IssueSeverity.CRITICAL) rhythmCrit++
            when (issue.type) {
                IssueType.RHYTHM_RUSHING -> rushingCount++
                IssueType.RHYTHM_DRAGGING -> draggingCount++
                IssueType.RHYTHM_EARLY_ONSET -> earlyCount++
                IssueType.RHYTHM_LATE_ONSET -> lateCount++
                IssueType.RHYTHM_ENSEMBLE_SPREAD -> spreadCount++
                else -> Unit
            }
        }

        val hasStrongTempoShift = bpmDiffPct != null && abs(bpmDiffPct) >= TEMPO_CONCERN_PCT
        val rhythmHasConcern = rhythmIssues.isNotEmpty() || hasStrongTempoShift
        val tempoTotal = rushingCount + draggingCount
        val onsetTotal = earlyCount + lateCount

        val rhythmStatusJa = when {
            !rhythmHasConcern -> "安定"
            rushingCount > 0 && draggingCount > 0 &&
                minOf(rushingCount, draggingCount) * 2 >= maxOf(rushingCount, draggingCount) -> "テンポ揺れ"
            spreadCount > 0 && spreadCount >= maxOf(rushingCount, draggingCount, onsetTotal) ->
                if (spreadCount >= 3 || rhythmCrit >= 2) "縦ズレ多" else "縦ズレ"
            rushingCount > draggingCount && rushingCount >= onsetTotal + spreadCount -> "走り傾向"
            draggingCount > rushingCount && draggingCount >= onsetTotal + spreadCount -> "モタり傾向"
            earlyCount > lateCount && earlyCount >= maxOf(tempoTotal, spreadCount) -> "早入り傾向"
            lateCount > earlyCount && lateCount >= maxOf(tempoTotal, spreadCount) -> "遅れ傾向"
            tempoTotal > 0 && (onsetTotal + spreadCount) > 0 -> "テンポ・縦ズレ"
            rushingCount > draggingCount -> "走り傾向"
            draggingCount > rushingCount -> "モタり傾向"
            bpmDiffPct != null && bpmDiffPct >= TEMPO_CONCERN_PCT -> "走り傾向"
            bpmDiffPct != null && bpmDiffPct <= -TEMPO_CONCERN_PCT -> "モタり傾向"
            else -> "縦ズレ"
        }

        return SongPhaseProfile(
            phaseNameJa = bound.nameJa,
            measureRangeLabel = ClinicFormatters.formatMeasureRange(bound.startMeasure, bound.endMeasure),
            startMeasure = bound.startMeasure,
            endMeasure = bound.endMeasure,
            harmonyCount = harmonyIssues.size,
            rhythmCount = rhythmIssues.size,
            pitchStatusJa = pitchStatusJa,
            rhythmStatusJa = rhythmStatusJa,
            pitchHasConcern = pitchHasConcern,
            rhythmHasConcern = rhythmHasConcern
        )
    }

    private fun computeHalfPitchDelta(
        metrics: List<RawMeasureMetric>,
        totalMeasures: Int
    ): Double? {
        if (totalMeasures < 4) return null
        val mid = totalMeasures / 2
        val firstHalf = metrics.filter { it.measureNumber <= mid }.mapNotNull { it.pitchDriftCents }
        val secondHalf = metrics.filter { it.measureNumber > mid }.mapNotNull { it.pitchDriftCents }
        if (firstHalf.isEmpty() || secondHalf.isEmpty()) return null
        val m1 = medianOrNull(firstHalf) ?: return null
        val m2 = medianOrNull(secondHalf) ?: return null
        val delta = m2 - m1
        return delta.takeIf { it.isFinite() }
    }

    private data class ClusterCandidate(
        val labelJa: String,
        val startMeasure: Int,
        val endMeasure: Int,
        val issues: List<RawIssueMetric>,
        val criticalCount: Int,
        val weight: Int,
        val dominantPatternJa: String
    )

    private fun clusterIssues(
        category: IssueCategory,
        categoryIssues: List<RawIssueMetric>,
        metrics: List<RawMeasureMetric>,
        totalMeasures: Int,
        phaseProfiles: List<SongPhaseProfile>,
        rehearsalSections: List<RehearsalSectionSpan>,
        referenceBpm: Double?
    ): List<MacroZoneCluster> {
        if (categoryIssues.isEmpty()) return emptyList()

        val rawGroups: List<Pair<String?, List<RawIssueMetric>>> = if (rehearsalSections.isNotEmpty()) {
            val bySection = LinkedHashMap<Int, MutableList<RawIssueMetric>>()
            for (issue in categoryIssues) {
                val secIdx = rehearsalSections.indexOfFirst {
                    issue.measureNumber in it.startMeasure..it.endMeasure
                }.takeIf { it >= 0 }
                    ?: rehearsalSections.indexOfLast { it.startMeasure <= issue.measureNumber }
                        .takeIf { it >= 0 }
                    ?: 0
                bySection.getOrPut(secIdx) { ArrayList() }.add(issue)
            }
            bySection.entries.map { (idx, list) ->
                rehearsalSections[idx].label to list
            }
        } else {
            val sorted = categoryIssues.sortedBy { it.measureNumber }
            val mergeGap = maxOf(4, totalMeasures / 16).coerceAtMost(12)
            val groups = ArrayList<MutableList<RawIssueMetric>>()
            var current = ArrayList<RawIssueMetric>()
            var lastMeasure = sorted.first().measureNumber
            for (issue in sorted) {
                if (current.isEmpty() || issue.measureNumber - lastMeasure <= mergeGap) {
                    current.add(issue)
                } else {
                    groups.add(current)
                    current = ArrayList()
                    current.add(issue)
                }
                lastMeasure = issue.measureNumber
            }
            if (current.isNotEmpty()) {
                groups.add(current)
            }
            groups.map { null to it }
        }

        val candidates = rawGroups.map { (markLabel, groupIssues) ->
            val startM = groupIssues.minOf { it.measureNumber }
            val endM = groupIssues.maxOf { it.measureNumber }
            val rangeText = ClinicFormatters.formatMeasureRange(startM, endM)
            val labelJa = when {
                markLabel != null -> "[$markLabel] $rangeText"
                phaseProfiles.size > 1 -> {
                    val mid = startM + (endM - startM) / 2
                    val phase = phaseProfiles.firstOrNull { mid in it.startMeasure..it.endMeasure }
                        ?: phaseProfiles.last()
                    "${phase.phaseNameJa}（$rangeText）"
                }
                else -> rangeText
            }
            val critCount = groupIssues.count { it.severity == IssueSeverity.CRITICAL }
            val warnCount = groupIssues.size - critCount
            val weight = critCount * 2 + warnCount
            val dominantPatternJa = if (category == IssueCategory.HARMONY) {
                classifyPitchClusterPattern(groupIssues)
            } else {
                classifyRhythmClusterPattern(groupIssues, metrics, startM, endM, referenceBpm)
            }
            ClusterCandidate(
                labelJa = labelJa,
                startMeasure = startM,
                endMeasure = endM,
                issues = groupIssues,
                criticalCount = critCount,
                weight = weight,
                dominantPatternJa = dominantPatternJa
            )
        }

        return candidates
            .sortedWith(
                compareByDescending<ClusterCandidate> { it.weight }
                    .thenByDescending { it.criticalCount }
                    .thenByDescending { it.issues.size }
                    .thenBy { it.startMeasure }
            )
            .take(3)
            .map { c ->
                MacroZoneCluster(
                    labelJa = c.labelJa,
                    startMeasure = c.startMeasure,
                    endMeasure = c.endMeasure,
                    issueCount = c.issues.size,
                    criticalCount = c.criticalCount,
                    dominantPatternJa = c.dominantPatternJa
                )
            }
    }

    private fun classifyPitchClusterPattern(issues: List<RawIssueMetric>): String {
        var mixed = 0
        var flat = 0
        var sharp = 0
        var wrongMissing = 0
        val negCents = ArrayList<Double>()
        val posCents = ArrayList<Double>()

        for (issue in issues) {
            val w = if (issue.severity == IssueSeverity.CRITICAL) 2 else 1
            when {
                issue.isMixedHighLow || issue.type == IssueType.HARMONY_UNISON_SPREAD -> mixed += w
                issue.type == IssueType.HARMONY_WRONG_TONE || issue.type == IssueType.HARMONY_MISSING_TONE -> wrongMissing += w
                issue.type == IssueType.HARMONY_FLAT -> {
                    flat += w
                    issue.deviationCents?.takeIf { it < 0.0 }?.let { negCents.add(it) }
                }
                issue.type == IssueType.HARMONY_SHARP -> {
                    sharp += w
                    issue.deviationCents?.takeIf { it > 0.0 }?.let { posCents.add(it) }
                }
                issue.type == IssueType.HARMONY_CHORD_DRIFT -> {
                    val cents = issue.deviationCents
                    if (cents != null && cents > 0.0) {
                        sharp += w
                        posCents.add(cents)
                    } else {
                        flat += w
                        cents?.takeIf { it < 0.0 }?.let { negCents.add(it) }
                    }
                }
            }
        }

        val isMixed = mixed > 0 && mixed >= maxOf(flat, sharp, wrongMissing) ||
            (flat > 0 && sharp > 0 && minOf(flat, sharp) * 2 >= maxOf(flat, sharp))

        return when {
            isMixed -> "高低混在"
            wrongMissing > 0 && wrongMissing >= maxOf(flat, sharp) -> "誤音・欠音"
            flat >= sharp && flat > 0 -> {
                val med = medianOrNull(negCents)
                if (med != null && abs(med) >= 5.0) "音程低め（${formatSemitoneAmountJa(med)}）" else "音程低め"
            }
            sharp > 0 -> {
                val med = medianOrNull(posCents)
                if (med != null && abs(med) >= 5.0) "音程高め（${formatSemitoneAmountJa(med)}）" else "音程高め"
            }
            else -> "音程ズレ"
        }
    }

    private fun classifyRhythmClusterPattern(
        issues: List<RawIssueMetric>,
        metrics: List<RawMeasureMetric>,
        startMeasure: Int,
        endMeasure: Int,
        referenceBpm: Double?
    ): String {
        var rushing = 0
        var dragging = 0
        var early = 0
        var late = 0
        var spread = 0
        val rushPcts = ArrayList<Double>()
        val dragPcts = ArrayList<Double>()
        val absMsValues = ArrayList<Double>()

        for (issue in issues) {
            val w = if (issue.severity == IssueSeverity.CRITICAL) 2 else 1
            when (issue.type) {
                IssueType.RHYTHM_RUSHING -> {
                    rushing += w
                    tempoPctOf(issue, referenceBpm)?.takeIf { it > 0.0 }?.let { rushPcts.add(it) }
                }
                IssueType.RHYTHM_DRAGGING -> {
                    dragging += w
                    tempoPctOf(issue, referenceBpm)?.takeIf { it < 0.0 }?.let { dragPcts.add(it) }
                }
                IssueType.RHYTHM_EARLY_ONSET -> {
                    early += w
                    issue.deviationMs?.let { absMsValues.add(abs(it)) }
                }
                IssueType.RHYTHM_LATE_ONSET -> {
                    late += w
                    issue.deviationMs?.let { absMsValues.add(abs(it)) }
                }
                IssueType.RHYTHM_ENSEMBLE_SPREAD -> {
                    spread += w
                    issue.deviationMs?.let { absMsValues.add(abs(it)) }
                }
                else -> Unit
            }
        }

        // Fall back to measure diagnostics inside the cluster if issue-level localBpm was absent
        if (rushPcts.isEmpty() && dragPcts.isEmpty() && referenceBpm != null && referenceBpm > 0.0) {
            val clusterBpms = metrics
                .filter { it.measureNumber in startMeasure..endMeasure }
                .mapNotNull { it.localBpm }
            for (bpm in clusterBpms) {
                val pct = (bpm - referenceBpm) / referenceBpm * 100.0
                if (pct > 0.0) rushPcts.add(pct) else if (pct < 0.0) dragPcts.add(pct)
            }
        }

        val onsetTotal = early + late
        return when {
            rushing > 0 && dragging > 0 && minOf(rushing, dragging) * 2 >= maxOf(rushing, dragging) ->
                "テンポ揺れ"
            rushing > 0 && rushing >= maxOf(dragging, onsetTotal, spread) -> {
                val medPct = medianOrNull(rushPcts)
                if (medPct != null && medPct >= 1.0) "テンポ走り（+${medPct.roundToInt()}%）" else "テンポ走り"
            }
            dragging > 0 && dragging >= maxOf(rushing, onsetTotal, spread) -> {
                val medPct = medianOrNull(dragPcts)
                if (medPct != null && medPct <= -1.0) "モタり（${medPct.roundToInt()}%）" else "モタり"
            }
            spread > 0 && onsetTotal > 0 -> {
                when {
                    early > late -> "縦ズレ・早入り"
                    late > early -> "縦ズレ・遅れ"
                    else -> "縦ズレ・入りズレ"
                }
            }
            spread > 0 -> {
                val medMs = medianOrNull(absMsValues)
                if (medMs != null && medMs >= 10.0) "縦ズレ（約${medMs.roundToInt()}ms）" else "縦ズレ"
            }
            early > late -> "早入り"
            late > 0 -> "入りの遅れ"
            else -> "リズム揺れ"
        }
    }

    private fun buildPitchInsight(
        harmonyIssues: List<RawIssueMetric>,
        hotspotZones: List<MacroZoneCluster>,
        overallPitchDriftCents: Double?,
        halfPitchDelta: Double?,
        allowPartAttribution: Boolean,
        scorePartOrder: Map<String, Int>
    ): MacroCategoryInsight {
        var mixed = 0
        var flat = 0
        var sharp = 0
        var wrongMissing = 0
        val finiteCents = ArrayList<Double>()

        for (issue in harmonyIssues) {
            val w = if (issue.severity == IssueSeverity.CRITICAL) 2 else 1
            issue.deviationCents?.let { finiteCents.add(it) }
            when {
                issue.isMixedHighLow || issue.type == IssueType.HARMONY_UNISON_SPREAD -> mixed += w
                issue.type == IssueType.HARMONY_WRONG_TONE || issue.type == IssueType.HARMONY_MISSING_TONE -> wrongMissing += w
                issue.type == IssueType.HARMONY_FLAT -> flat += w
                issue.type == IssueType.HARMONY_SHARP -> sharp += w
                issue.type == IssueType.HARMONY_CHORD_DRIFT -> {
                    val c = issue.deviationCents
                    if (c != null && c > 0.0) sharp += w else flat += w
                }
            }
        }

        val hasOverallDriftConcern = overallPitchDriftCents != null && abs(overallPitchDriftCents) >= PITCH_DRIFT_CONCERN_CENTS
        val hasHalfDriftConcern = halfPitchDelta != null && abs(halfPitchDelta) >= PITCH_DRIFT_CONCERN_CENTS
        val hasConcern = harmonyIssues.isNotEmpty() || hasOverallDriftConcern || hasHalfDriftConcern

        val isMixedDominant = mixed > 0 && mixed >= maxOf(flat, sharp, wrongMissing) ||
            (flat > 0 && sharp > 0 && minOf(flat, sharp) * 2 >= maxOf(flat, sharp))

        val tendencyBadgeJa = when {
            !hasConcern -> "安定"
            isMixedDominant -> "高低混在傾向"
            wrongMissing > 0 && wrongMissing >= maxOf(flat, sharp) -> "誤音・音取り要確認"
            flat > sharp -> "音程低め傾向"
            sharp > flat -> "音程高め傾向"
            overallPitchDriftCents != null && overallPitchDriftCents <= -PITCH_DRIFT_CONCERN_CENTS -> "音程低め傾向"
            overallPitchDriftCents != null && overallPitchDriftCents >= PITCH_DRIFT_CONCERN_CENTS -> "音程高め傾向"
            halfPitchDelta != null && halfPitchDelta <= -PITCH_DRIFT_CONCERN_CENTS -> "後半低下傾向"
            halfPitchDelta != null && halfPitchDelta >= PITCH_DRIFT_CONCERN_CENTS -> "後半上ずり傾向"
            else -> "局所的な音程ズレ"
        }

        val vulnerablePartsJa = if (allowPartAttribution) {
            summarizeTopPartsJa(harmonyIssues, scorePartOrder)
        } else {
            null
        }

        val narrativeJa = if (!hasConcern) {
            if (overallPitchDriftCents != null && abs(overallPitchDriftCents) <= PITCH_STABLE_AXIS_CENTS) {
                "ピッチ・和声の大きな乱れは見られず、曲全体の基準ピッチ軸も安定しています。"
            } else {
                "ピッチ・和声の大きな乱れは見られず、全体を通して安定した音程で歌えています。"
            }
        } else {
            val parts = ArrayList<String>(3)
            if (hotspotZones.isNotEmpty()) {
                val zoneSummary = hotspotZones.take(2).joinToString("・") { it.labelJa }
                parts.add("${zoneSummary}を中心に和声・音程の指摘が集中しています（計${harmonyIssues.size}件）。")
            } else {
                parts.add("個別の和声指摘は少ないものの、曲全体としてピッチ軸のズレが観測されています。")
            }

            val patternDetail = when {
                isMixedDominant -> "高い声と低い声が入り乱れる高低混在が目立ち、和音の響きが濁りやすい状態です。"
                wrongMissing > 0 && wrongMissing >= maxOf(flat, sharp) -> "誤音・欠音による和声の崩れが主な要因となっています。"
                flat > sharp -> {
                    val medNeg = medianOrNull(finiteCents.filter { it < 0.0 })
                    if (medNeg != null && abs(medNeg) >= 5.0) {
                        "全体として音程が低めにぶら下がる傾向（代表値 ${formatSemitoneAmountJa(medNeg)}）が目立ちます。"
                    } else {
                        "全体として音程が低めにぶら下がる傾向が目立ちます。"
                    }
                }
                sharp > flat -> {
                    val medPos = medianOrNull(finiteCents.filter { it > 0.0 })
                    if (medPos != null && abs(medPos) >= 5.0) {
                        "全体として音程が高めに上ずる傾向（代表値 ${formatSemitoneAmountJa(medPos)}）が目立ちます。"
                    } else {
                        "全体として音程が高めに上ずる傾向が目立ちます。"
                    }
                }
                overallPitchDriftCents != null && abs(overallPitchDriftCents) >= PITCH_DRIFT_CONCERN_CENTS -> {
                    "全体のピッチ中心は${ClinicFormatters.formatPitchHumanJa(overallPitchDriftCents)}方向に寄っています。"
                }
                else -> "局所的な音程の揺れが見られます。"
            }
            parts.add(patternDetail)

            when {
                halfPitchDelta != null && halfPitchDelta <= -HALF_DRIFT_SHIFT_CENTS ->
                    parts.add("また、前半から後半にかけてピッチが徐々に下がる傾向（${formatSemitoneAmountJa(halfPitchDelta)}）が見られます。")
                halfPitchDelta != null && halfPitchDelta >= HALF_DRIFT_SHIFT_CENTS ->
                    parts.add("また、前半から後半にかけてピッチが徐々に上ずる傾向（${formatSemitoneAmountJa(halfPitchDelta)}）が見られます。")
                overallPitchDriftCents != null && abs(overallPitchDriftCents) <= PITCH_STABLE_AXIS_CENTS ->
                    parts.add("一方で曲全体の基準ピッチ軸は大きく崩れていません。")
            }
            parts.joinToString("")
        }

        return MacroCategoryInsight(
            tendencyBadgeJa = tendencyBadgeJa,
            hasConcern = hasConcern,
            hotspotZones = hotspotZones,
            narrativeJa = narrativeJa,
            vulnerablePartsJa = vulnerablePartsJa
        )
    }

    private fun buildRhythmInsight(
        rhythmIssues: List<RawIssueMetric>,
        hotspotZones: List<MacroZoneCluster>,
        phaseProfiles: List<SongPhaseProfile>,
        averageBpm: Double?,
        expectedBpm: Double?,
        allowPartAttribution: Boolean,
        scorePartOrder: Map<String, Int>
    ): MacroCategoryInsight {
        var rushing = 0
        var dragging = 0
        var early = 0
        var late = 0
        var spread = 0

        for (issue in rhythmIssues) {
            val w = if (issue.severity == IssueSeverity.CRITICAL) 2 else 1
            when (issue.type) {
                IssueType.RHYTHM_RUSHING -> rushing += w
                IssueType.RHYTHM_DRAGGING -> dragging += w
                IssueType.RHYTHM_EARLY_ONSET -> early += w
                IssueType.RHYTHM_LATE_ONSET -> late += w
                IssueType.RHYTHM_ENSEMBLE_SPREAD -> spread += w
                else -> Unit
            }
        }

        val overallBpmDiffPct = if (averageBpm != null && expectedBpm != null && expectedBpm > 0.0) {
            ((averageBpm - expectedBpm) / expectedBpm * 100.0).takeIf { it.isFinite() }
        } else {
            null
        }
        val hasOverallBpmConcern = overallBpmDiffPct != null && abs(overallBpmDiffPct) >= TEMPO_CONCERN_PCT
        val hasPhaseRhythmConcern = phaseProfiles.any { it.rhythmHasConcern }
        val hasConcern = rhythmIssues.isNotEmpty() || hasOverallBpmConcern || hasPhaseRhythmConcern

        val onsetTotal = early + late
        val tendencyBadgeJa = when {
            !hasConcern -> "安定"
            rushing > 0 && dragging > 0 && minOf(rushing, dragging) * 2 >= maxOf(rushing, dragging) -> "テンポ揺れ傾向"
            rushing > 0 && rushing >= maxOf(dragging, onsetTotal, spread) -> "走り傾向"
            dragging > 0 && dragging >= maxOf(rushing, onsetTotal, spread) -> "モタり傾向"
            spread > 0 && spread >= maxOf(rushing, dragging, onsetTotal) -> "縦ズレ傾向"
            early > late && early > 0 -> "早入り傾向"
            late > 0 -> "入り遅れ傾向"
            overallBpmDiffPct != null && overallBpmDiffPct >= TEMPO_CONCERN_PCT -> "走り傾向"
            overallBpmDiffPct != null && overallBpmDiffPct <= -TEMPO_CONCERN_PCT -> "モタり傾向"
            else -> "局所的なリズムズレ"
        }

        val vulnerablePartsJa = if (allowPartAttribution) {
            summarizeTopPartsJa(rhythmIssues, scorePartOrder)
        } else {
            null
        }

        val narrativeJa = if (!hasConcern) {
            if (averageBpm != null && expectedBpm != null) {
                "平均テンポは ${ClinicFormatters.formatBpm(averageBpm)}（基準 ${ClinicFormatters.formatBpm(expectedBpm)}）と安定しており、縦の揃いも良好です。"
            } else {
                "テンポや縦の揃いに大きな乱れは見られず、安定した拍感で演奏できています。"
            }
        } else {
            val parts = ArrayList<String>(3)
            if (hotspotZones.isNotEmpty()) {
                val zoneSummary = hotspotZones.take(2).joinToString("・") { it.labelJa }
                parts.add("${zoneSummary}を中心にリズム・テンポの乱れが集中しています（計${rhythmIssues.size}件）。")
            } else {
                val affectedPhases = phaseProfiles.filter { it.rhythmHasConcern }
                if (affectedPhases.isNotEmpty()) {
                    val phaseText = affectedPhases.joinToString("・") { "${it.phaseNameJa}（${it.measureRangeLabel}）" }
                    parts.add("${phaseText}にかけてテンポの変動が見られます。")
                } else {
                    parts.add("曲全体として基準テンポからのズレが見られます。")
                }
            }

            val patternDetail = when {
                rushing > 0 && dragging > 0 && minOf(rushing, dragging) * 2 >= maxOf(rushing, dragging) ->
                    "走りとモタりが混在し、場面によってテンポが前後しやすい傾向です。"
                rushing > 0 && rushing >= maxOf(dragging, onsetTotal, spread) ->
                    "拍が前へ詰まる走り傾向が主体です。"
                dragging > 0 && dragging >= maxOf(rushing, onsetTotal, spread) ->
                    "拍が後ろへ重くなるモタり傾向が主体です。"
                spread > 0 && spread >= maxOf(rushing, dragging, onsetTotal) ->
                    "パート間のアタックの縦ズレが主な要因です。"
                early > late && early > 0 ->
                    "フレーズや拍頭での早入りが目立ちます。"
                late > 0 ->
                    "フレーズや拍頭での入りの遅れが目立ちます。"
                overallBpmDiffPct != null && overallBpmDiffPct >= TEMPO_CONCERN_PCT ->
                    "全体的に基準より走りがちなテンポ推移になっています。"
                overallBpmDiffPct != null && overallBpmDiffPct <= -TEMPO_CONCERN_PCT ->
                    "全体的に基準よりモタりがちなテンポ推移になっています。"
                else -> "局所的なタイミングのばらつきが見られます。"
            }
            parts.add(patternDetail)

            if (averageBpm != null && expectedBpm != null) {
                parts.add("平均テンポは ${ClinicFormatters.formatBpm(averageBpm)}（基準 ${ClinicFormatters.formatBpm(expectedBpm)}）です。")
            } else if (averageBpm != null) {
                parts.add("平均テンポは ${ClinicFormatters.formatBpm(averageBpm)} です。")
            }
            parts.joinToString("")
        }

        return MacroCategoryInsight(
            tendencyBadgeJa = tendencyBadgeJa,
            hasConcern = hasConcern,
            hotspotZones = hotspotZones,
            narrativeJa = narrativeJa,
            vulnerablePartsJa = vulnerablePartsJa
        )
    }

    private fun buildStrengths(
        totalMeasures: Int,
        allIssues: List<RawIssueMetric>,
        pitchInsight: MacroCategoryInsight,
        rhythmInsight: MacroCategoryInsight,
        phaseProfiles: List<SongPhaseProfile>,
        overallPitchDriftCents: Double?,
        averageBpm: Double?,
        expectedBpm: Double?
    ): List<String> {
        val out = ArrayList<String>(4)

        if (!pitchInsight.hasConcern) {
            out.add("音程・和声の大きな乱れはなく、安定した響きを維持できています")
        }
        if (!rhythmInsight.hasConcern) {
            out.add("リズム・テンポの大きな乱れはなく、安定した拍感で演奏できています")
        }

        if (allIssues.isNotEmpty()) {
            val minCleanRun = maxOf(4, totalMeasures / 12).toLong()
            val issueMeasures = allIssues.map { it.measureNumber }.toSet()
            val zeroStretch = findLongestCleanStretch(totalMeasures, issueMeasures)
            if (zeroStretch != null && (zeroStretch.second.toLong() - zeroStretch.first.toLong() + 1L) >= minCleanRun) {
                val rangeText = ClinicFormatters.formatMeasureRange(zeroStretch.first, zeroStretch.second)
                out.add("${rangeText}は指摘がなく安定して歌えています")
            } else {
                val critMeasures = allIssues
                    .filter { it.severity == IssueSeverity.CRITICAL }
                    .map { it.measureNumber }
                    .toSet()
                val noCritStretch = findLongestCleanStretch(totalMeasures, critMeasures)
                if (noCritStretch != null && (noCritStretch.second.toLong() - noCritStretch.first.toLong() + 1L) >= minCleanRun) {
                    val rangeText = ClinicFormatters.formatMeasureRange(noCritStretch.first, noCritStretch.second)
                    out.add("${rangeText}は重大な乱れがなく安定して歌えています")
                }
            }
        } else if (totalMeasures >= 2) {
            out.add("全${totalMeasures}小節を通して基準超過の乱れなく安定して歌えています")
        }

        if (overallPitchDriftCents != null && abs(overallPitchDriftCents) <= PITCH_STABLE_AXIS_CENTS) {
            out.add("曲全体の基準ピッチ軸は安定しています（全体ズレ ±0.1半音以内）")
        }

        if (averageBpm != null && expectedBpm != null && expectedBpm > 0.0) {
            val diffPct = (abs(averageBpm - expectedBpm) / expectedBpm * 100.0).takeIf { it.isFinite() }
            if (diffPct != null && diffPct <= TEMPO_STABLE_PCT) {
                out.add(
                    "平均テンポは ${ClinicFormatters.formatBpm(averageBpm)}（基準 ${ClinicFormatters.formatBpm(expectedBpm)}）と大きく崩れていません"
                )
            }
        }

        if (out.size < 2 && phaseProfiles.size > 1) {
            val cleanPhase = phaseProfiles.firstOrNull { !it.pitchHasConcern && !it.rhythmHasConcern }
            if (cleanPhase != null) {
                out.add("${cleanPhase.phaseNameJa}（${cleanPhase.measureRangeLabel}）は音程・リズムともに安定しています")
            }
        }

        return out.distinct().take(4)
    }

    private fun buildActionPlan(
        allIssues: List<RawIssueMetric>,
        pitchInsight: MacroCategoryInsight,
        rhythmInsight: MacroCategoryInsight,
        allowPartAttribution: Boolean,
        scorePartOrder: Map<String, Int>
    ): List<String> {
        val plan = ArrayList<String>(3)

        val topPitchZone = pitchInsight.hotspotZones.firstOrNull()
        if (topPitchZone != null) {
            val pitchAction = when {
                topPitchZone.dominantPatternJa.contains("高低混在") ->
                    "${topPitchZone.labelJa}: 基準音に合わせて高低のぶつかりを整理し、和音の響きを揃える"
                topPitchZone.dominantPatternJa.contains("誤音") ->
                    "${topPitchZone.labelJa}: 0.75x テンポで音取りを確認し、誤音・欠音が出やすい音程を定着させる"
                topPitchZone.dominantPatternJa.contains("低め") ->
                    "${topPitchZone.labelJa}: ピッチが下がりやすいため、息の支えを保ち基準音に合わせて音程を持ち上げる"
                topPitchZone.dominantPatternJa.contains("高め") ->
                    "${topPitchZone.labelJa}: 上ずりを抑えるため、0.75x テンポで基準音に溶け込む音程を確認する"
                else ->
                    "${topPitchZone.labelJa}: 0.75x テンポで音程の中心と和音の響きを確認する"
            }
            plan.add(pitchAction)
        } else if (pitchInsight.hasConcern) {
            plan.add("曲全体のピッチ軸を基準音（ピッチパイプ等）と照合し、後半までの音程維持を確認する")
        }

        val topRhythmZone = rhythmInsight.hotspotZones.firstOrNull()
        if (topRhythmZone != null) {
            val rhythmAction = when {
                topRhythmZone.dominantPatternJa.contains("走り") ->
                    "${topRhythmZone.labelJa}: 加速しやすい小節をメトロノーム基準で抑制し、拍の裏を意識して保つ"
                topRhythmZone.dominantPatternJa.contains("モタり") ->
                    "${topRhythmZone.labelJa}: テンポが重くなりやすいため、子音の立ち上がりを早めて拍頭を揃える"
                topRhythmZone.dominantPatternJa.contains("テンポ揺れ") ->
                    "${topRhythmZone.labelJa}: メトロノーム基準で一定のテンポを保ち、場面転換での加減速を抑える"
                topRhythmZone.dominantPatternJa.contains("縦ズレ") ||
                    topRhythmZone.dominantPatternJa.contains("早入り") ||
                    topRhythmZone.dominantPatternJa.contains("遅れ") ->
                    "${topRhythmZone.labelJa}: 0.75x テンポでブレスとアタックのタイミングを合わせ、縦の揃いを確認する"
                else ->
                    "${topRhythmZone.labelJa}: メトロノームに合わせて拍感と入りのタイミングを確認する"
            }
            plan.add(rhythmAction)
        } else if (rhythmInsight.hasConcern) {
            plan.add("基準BPMをメトロノームで確認しながら通し、セクション間のテンポ維持を練習する")
        }

        if (allowPartAttribution && allIssues.isNotEmpty()) {
            val topPartNames = rankPartNames(allIssues, scorePartOrder).take(2)
            if (topPartNames.isNotEmpty()) {
                plan.add(
                    "${topPartNames.joinToString("・")}パートを中心に、お手本音源との重ね聴き（0.75x テンポ）で重点確認する"
                )
            }
        }

        if (plan.isEmpty()) {
            plan.add("現在の安定した音程・テンポ軸を保ちつつ、強弱やフレーズ表現の統一を深める")
            plan.add("次回の録音でも同じ基準で通し、曲全体を通した再現性を確認する")
        } else if (plan.size == 1 && allIssues.isNotEmpty()) {
            val secondZone = (pitchInsight.hotspotZones.drop(1) + rhythmInsight.hotspotZones.drop(1)).firstOrNull()
            if (secondZone != null) {
                plan.add("${secondZone.labelJa}: 0.75x テンポで確認し、${secondZone.dominantPatternJa}を解消する")
            } else {
                plan.add("重点箇所をループ再生しながら 0.75x → 1.0x の順で定着させる")
            }
        }

        return plan.take(3)
    }

    private fun buildHeadline(
        allIssues: List<RawIssueMetric>,
        pitchInsight: MacroCategoryInsight,
        rhythmInsight: MacroCategoryInsight
    ): String {
        if (allIssues.isEmpty() && !pitchInsight.hasConcern && !rhythmInsight.hasConcern) {
            return "音程・リズムともに安定しており、全体として完成度の高い演奏です"
        }

        val pitchFocus = pitchInsight.hotspotZones.firstOrNull()?.let { z ->
            "${z.labelJa}の${simplifyPatternForHeadline(z.dominantPatternJa)}"
        } ?: pitchInsight.tendencyBadgeJa

        val rhythmFocus = rhythmInsight.hotspotZones.firstOrNull()?.let { z ->
            "${z.labelJa}の${simplifyPatternForHeadline(z.dominantPatternJa)}"
        } ?: rhythmInsight.tendencyBadgeJa

        return when {
            pitchInsight.hasConcern && rhythmInsight.hasConcern ->
                "${pitchFocus}と${rhythmFocus}が主な改善ポイントです"
            pitchInsight.hasConcern ->
                "${pitchFocus}が主な改善ポイントです（リズム面は安定）"
            rhythmInsight.hasConcern ->
                "${rhythmFocus}が主な改善ポイントです（ピッチ面は安定）"
            else ->
                "全体として安定しており、細部の仕上げでさらに向上できます"
        }
    }

    private fun buildOverallVerdict(
        totalMeasures: Int,
        harmonyCount: Int,
        rhythmCount: Int,
        criticalCount: Int,
        phaseProfiles: List<SongPhaseProfile>,
        pitchInsight: MacroCategoryInsight,
        rhythmInsight: MacroCategoryInsight,
        overallPitchDriftCents: Double?,
        averageBpm: Double?,
        expectedBpm: Double?
    ): String {
        val totalIssues = harmonyCount + rhythmCount
        if (totalIssues == 0 && !pitchInsight.hasConcern && !rhythmInsight.hasConcern) {
            val metricsPart = buildMetricContextSentence(overallPitchDriftCents, averageBpm, expectedBpm)
            return "全${totalMeasures}小節で基準超過の指摘は検出されませんでした。$metricsPart".trim()
        }

        val summaryCounts = "全${totalMeasures}小節で和声${harmonyCount}件・リズム${rhythmCount}件（うち重大${criticalCount}件）を検出しました。"
        val busiestPhase = phaseProfiles.maxByOrNull { it.harmonyCount + it.rhythmCount }
        val phaseSentence = if (phaseProfiles.size > 1 && busiestPhase != null && (busiestPhase.harmonyCount + busiestPhase.rhythmCount) > 0) {
            "特に${busiestPhase.phaseNameJa}（${busiestPhase.measureRangeLabel}）に課題が集まりやすい傾向です。"
        } else {
            ""
        }
        val metricsPart = buildMetricContextSentence(overallPitchDriftCents, averageBpm, expectedBpm)
        return "$summaryCounts$phaseSentence$metricsPart".trim()
    }

    private fun buildMetricContextSentence(
        overallPitchDriftCents: Double?,
        averageBpm: Double?,
        expectedBpm: Double?
    ): String {
        val fragments = ArrayList<String>(2)
        if (overallPitchDriftCents != null) {
            val pitchDesc = if (abs(overallPitchDriftCents) < 5.0) {
                "全体ピッチ軸はほぼ基準通り"
            } else {
                "全体ピッチは${ClinicFormatters.formatPitchHumanJa(overallPitchDriftCents)}"
            }
            fragments.add(pitchDesc)
        }
        if (averageBpm != null && expectedBpm != null) {
            fragments.add("平均テンポは ${ClinicFormatters.formatBpm(averageBpm)}（基準 ${ClinicFormatters.formatBpm(expectedBpm)}）")
        } else if (averageBpm != null) {
            fragments.add("平均テンポは ${ClinicFormatters.formatBpm(averageBpm)}")
        }
        return if (fragments.isEmpty()) "" else "${fragments.joinToString("、")}です。"
    }

    private fun simplifyPatternForHeadline(patternJa: String): String {
        val parenIdx = patternJa.indexOf('（')
        return if (parenIdx > 0) patternJa.substring(0, parenIdx) else patternJa
    }

    private fun summarizeTopPartsJa(
        issues: List<RawIssueMetric>,
        scorePartOrder: Map<String, Int>
    ): String? {
        val counts = LinkedHashMap<String, Int>()
        val weights = LinkedHashMap<String, Int>()
        val display = HashMap<String, String>()

        for (issue in issues) {
            if (issue.attributionConfidence == AttributionConfidence.ENSEMBLE) continue
            val w = if (issue.severity == IssueSeverity.CRITICAL) 2 else 1
            for (rawPart in issue.attributedParts) {
                val trimmed = rawPart.trim()
                if (trimmed.isEmpty()) continue
                val key = trimmed.lowercase(Locale.ROOT)
                display.putIfAbsent(key, trimmed)
                counts[key] = (counts[key] ?: 0) + 1
                weights[key] = (weights[key] ?: 0) + w
            }
        }
        if (counts.isEmpty()) return null

        val top = weights.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenBy { scorePartOrder[it.key] ?: Int.MAX_VALUE }
                    .thenBy { it.key }
            )
            .take(2)

        return top.joinToString("・") { entry ->
            val name = display[entry.key] ?: entry.key
            val count = counts[entry.key] ?: 0
            "${name}（${count}件）"
        }
    }

    private fun rankPartNames(
        issues: List<RawIssueMetric>,
        scorePartOrder: Map<String, Int>
    ): List<String> {
        val weights = LinkedHashMap<String, Int>()
        val display = HashMap<String, String>()
        for (issue in issues) {
            if (issue.attributionConfidence == AttributionConfidence.ENSEMBLE) continue
            val w = if (issue.severity == IssueSeverity.CRITICAL) 2 else 1
            for (rawPart in issue.attributedParts) {
                val trimmed = rawPart.trim()
                if (trimmed.isEmpty()) continue
                val key = trimmed.lowercase(Locale.ROOT)
                display.putIfAbsent(key, trimmed)
                weights[key] = (weights[key] ?: 0) + w
            }
        }
        return weights.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenBy { scorePartOrder[it.key] ?: Int.MAX_VALUE }
                    .thenBy { it.key }
            )
            .mapNotNull { display[it.key] }
    }

    private fun findLongestCleanStretch(
        totalMeasures: Int,
        excludedMeasures: Set<Int>
    ): Pair<Int, Int>? {
        if (totalMeasures < 1) return null
        val sortedExcluded = excludedMeasures
            .asSequence()
            .filter { it in 1..totalMeasures }
            .sorted()
            .toList()
        if (sortedExcluded.isEmpty()) return 1 to totalMeasures

        var bestStart = -1
        var bestEnd = -1
        var bestLen = 0L
        var runStart = 1L
        val totalLong = totalMeasures.toLong()

        for (ex in sortedExcluded) {
            val exLong = ex.toLong()
            if (exLong > runStart) {
                val endLong = exLong - 1L
                val len = endLong - runStart + 1L
                if (len > bestLen) {
                    bestLen = len
                    bestStart = runStart.toInt()
                    bestEnd = endLong.toInt()
                }
            }
            runStart = exLong + 1L
        }

        if (runStart <= totalLong) {
            val len = totalLong - runStart + 1L
            if (len > bestLen) {
                bestLen = len
                bestStart = runStart.toInt()
                bestEnd = totalMeasures
            }
        }

        return if (bestLen > 0L) bestStart to bestEnd else null
    }

    private fun tempoPctOf(issue: RawIssueMetric, referenceBpm: Double?): Double? {
        val local = issue.localBpm ?: return null
        val ref = issue.expectedBpm ?: referenceBpm ?: return null
        if (ref <= 0.0) return null
        val pct = (local - ref) / ref * 100.0
        return pct.takeIf { it.isFinite() }
    }

    private fun formatSemitoneAmountJa(cents: Double): String {
        if (!cents.isFinite()) return "--"
        val tenths = (abs(cents) / 10.0).roundToInt().coerceAtLeast(1)
        val semitonesText = String.format(Locale.US, "%.1f", tenths / 10.0)
        val arrow = if (cents >= 0.0) "↑" else "↓"
        return "半音約${semitonesText}個分 $arrow"
    }

    private fun medianOrNull(values: List<Double>): Double? {
        val finite = values.filter { it.isFinite() }
        if (finite.isEmpty()) return null
        val sorted = finite.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            0.5 * sorted[mid - 1] + 0.5 * sorted[mid]
        }
    }
}
