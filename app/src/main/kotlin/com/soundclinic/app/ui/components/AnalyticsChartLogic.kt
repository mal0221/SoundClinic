package com.soundclinic.app.ui.components

import com.soundclinic.app.ui.state.extractOrderedPartFilterNames
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.ScorePart
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Deterministic rehearsal health scorecard (0–100) derived from an [AnalysisReport].
 */
data class RehearsalHealthScore(
    val overallScore: Int,
    val pitchScore: Int,
    val rhythmScore: Int,
    val ensembleScore: Int,
    val gradeLabel: String,
    val summaryJa: String
)

/**
 * Pure deterministic calculator for the Swiss Rehearsal Health Index (0–100).
 * Guaranteed finite, bounded in `0..100`, and safe for empty or non-finite inputs.
 */
object RehearsalScoreCalculator {

    private val ENSEMBLE_SCORED_TYPES: Set<IssueType> = setOf(
        IssueType.HARMONY_CHORD_DRIFT,
        IssueType.HARMONY_UNISON_SPREAD,
        IssueType.RHYTHM_RUSHING,
        IssueType.RHYTHM_DRAGGING,
        IssueType.RHYTHM_ENSEMBLE_SPREAD
    )

    fun compute(report: AnalysisReport): RehearsalHealthScore {
        val drifts = report.measureDiagnostics.mapNotNull { it.pitchDriftCents }
        val localBpms = report.measureDiagnostics.mapNotNull { it.localBpm }
        return computeFromRaw(
            totalMeasures = maxOf(report.totalMeasures, report.measureDiagnostics.size),
            issues = report.issues,
            measurePitchDrifts = drifts,
            overallPitchDriftCents = report.overallPitchDriftCents,
            measureLocalBpms = localBpms,
            referenceBpm = report.expectedBpm ?: report.averageBpm,
            alignmentConfidence = report.alignmentConfidence
        )
    }

    /**
     * Low-level calculation entry point that defensively sanitizes non-finite (`NaN`/`Infinity`)
     * or empty metric inputs without throwing.
     */
    fun computeFromRaw(
        totalMeasures: Int,
        issues: List<ClinicIssue>,
        measurePitchDrifts: List<Double>,
        overallPitchDriftCents: Double?,
        measureLocalBpms: List<Double>,
        referenceBpm: Double?,
        alignmentConfidence: Float
    ): RehearsalHealthScore {
        val effectiveMeasures = totalMeasures.coerceAtLeast(1).toDouble()

        // 1. Pitch Score (0..100)
        var weightedHarmony = 0.0
        for (issue in issues) {
            if (issue.category == IssueCategory.HARMONY) {
                weightedHarmony += if (issue.severity == IssueSeverity.CRITICAL) 1.0 else 0.45
            }
        }
        val finiteDrifts = measurePitchDrifts.filter { it.isFinite() }.map { abs(it) }
        val avgAbsDrift = when {
            finiteDrifts.isNotEmpty() -> finiteDrifts.average()
            overallPitchDriftCents != null && overallPitchDriftCents.isFinite() -> abs(overallPitchDriftCents)
            else -> 0.0
        }
        val harmonyRatePenalty = (weightedHarmony / effectiveMeasures) * 55.0
        val harmonyFloorPenalty = (weightedHarmony * 2.5).coerceAtMost(25.0)
        val driftPenalty = ((avgAbsDrift - 5.0).coerceAtLeast(0.0) * 1.1).coerceAtMost(35.0)
        val pitchScore = sanitizeScore(100.0 - harmonyRatePenalty - harmonyFloorPenalty - driftPenalty)

        // 2. Rhythm Score (0..100)
        var weightedRhythm = 0.0
        for (issue in issues) {
            if (issue.category == IssueCategory.RHYTHM) {
                weightedRhythm += if (issue.severity == IssueSeverity.CRITICAL) 1.0 else 0.45
            }
        }
        val safeRefBpm = referenceBpm?.takeIf { it.isFinite() && it > 0.0 }
        val finiteBpms = measureLocalBpms.filter { it.isFinite() && it > 0.0 }
        val avgTempoErrorPct = if (safeRefBpm != null && finiteBpms.isNotEmpty()) {
            finiteBpms.map { abs(it - safeRefBpm) / safeRefBpm * 100.0 }.average()
        } else {
            0.0
        }
        val rhythmRatePenalty = (weightedRhythm / effectiveMeasures) * 55.0
        val rhythmFloorPenalty = (weightedRhythm * 2.5).coerceAtMost(25.0)
        val tempoPenalty = ((avgTempoErrorPct - 1.5).coerceAtLeast(0.0) * 3.5).coerceAtMost(35.0)
        val rhythmScore = sanitizeScore(100.0 - rhythmRatePenalty - rhythmFloorPenalty - tempoPenalty)

        // 3. Ensemble Score (0..100)
        var weightedEnsemble = 0.0
        for (issue in issues) {
            val isEnsemble = issue.type in ENSEMBLE_SCORED_TYPES ||
                issue.attributionConfidence == AttributionConfidence.ENSEMBLE
            if (isEnsemble) {
                weightedEnsemble += if (issue.severity == IssueSeverity.CRITICAL) 1.0 else 0.5
            }
        }
        val ensembleRatePenalty = (weightedEnsemble / effectiveMeasures) * 65.0
        val ensembleFloorPenalty = (weightedEnsemble * 3.0).coerceAtMost(30.0)
        val safeConf = if (alignmentConfidence.isFinite()) alignmentConfidence.coerceIn(0f, 1f) else 0f
        val alignmentPenalty = if (totalMeasures > 0 && safeConf < 0.6f) {
            (0.6f - safeConf) * 20.0
        } else {
            0.0
        }
        val ensembleScore = sanitizeScore(
            100.0 - ensembleRatePenalty - ensembleFloorPenalty - alignmentPenalty
        )

        val overall = sanitizeScore(pitchScore * 0.40 + rhythmScore * 0.35 + ensembleScore * 0.25)
        val (grade, summaryJa) = gradeAndSummary(overall)

        return RehearsalHealthScore(
            overallScore = overall,
            pitchScore = pitchScore,
            rhythmScore = rhythmScore,
            ensembleScore = ensembleScore,
            gradeLabel = grade,
            summaryJa = summaryJa
        )
    }

    private fun sanitizeScore(raw: Double): Int {
        if (!raw.isFinite()) return 0
        return raw.roundToInt().coerceIn(0, 100)
    }

    private fun gradeAndSummary(overall: Int): Pair<String, String> = when {
        overall >= 90 -> "S" to "極めて安定 — 音程・テンポともに高い精度を維持"
        overall >= 78 -> "A" to "良好 — 局所的な指摘箇所の調整でさらに向上"
        overall >= 62 -> "B" to "標準 — 重点パートとテンポ揺れの補強を推奨"
        overall >= 45 -> "C" to "要強化 — 音程の軸と縦の揃いを中心に再確認"
        else -> "D" to "要重点練習 — テンポを落としたパート別確認を推奨"
    }
}

/**
 * Rectangular plot area inside an analytics chart Canvas.
 */
data class ChartPlotBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float
        get() = if (left.isFinite() && right.isFinite()) (right - left).coerceAtLeast(0f) else 0f

    val height: Float
        get() = if (top.isFinite() && bottom.isFinite()) (bottom - top).coerceAtLeast(0f) else 0f
}

/**
 * Pure deterministic coordinate mapping & hit-testing for the Pitch Drift and Tempo charts.
 */
object AnalyticsChartGeometry {

    const val PITCH_WARN_CENTS = 15.0
    const val PITCH_CRIT_CENTS = 25.0
    const val TEMPO_TOLERANCE_RATIO = 0.04

    /**
     * Maps [measureNumber] in `[minMeasure..maxMeasure]` to an X pixel position inside [bounds].
     */
    fun measureToX(
        measureNumber: Int,
        minMeasure: Int,
        maxMeasure: Int,
        bounds: ChartPlotBounds
    ): Float {
        if (bounds.width <= 0f) return if (bounds.left.isFinite()) bounds.left else 0f
        if (maxMeasure <= minMeasure) return bounds.left + bounds.width * 0.5f
        val fraction = ((measureNumber - minMeasure).toFloat() / (maxMeasure - minMeasure).toFloat())
            .coerceIn(0f, 1f)
        return bounds.left + fraction * bounds.width
    }

    /**
     * Maps a metric [value] in `[minValue..maxValue]` to a Y pixel position inside [bounds]
     * (higher values map closer to `bounds.top`).
     */
    fun valueToY(
        value: Double,
        minValue: Double,
        maxValue: Double,
        bounds: ChartPlotBounds
    ): Float {
        if (bounds.height <= 0f) return if (bounds.top.isFinite()) bounds.top else 0f
        if (!value.isFinite() || !minValue.isFinite() || !maxValue.isFinite() || maxValue <= minValue) {
            return bounds.top + bounds.height * 0.5f
        }
        val fraction = ((value - minValue) / (maxValue - minValue)).coerceIn(0.0, 1.0)
        return bounds.bottom - (fraction.toFloat() * bounds.height)
    }

    /**
     * Maps a horizontal tap at [tapX] to the nearest measure number in [measureNumbers].
     * Returns `null` when [measureNumbers] is empty, [tapX] is non-finite, or [bounds.width] <= 0.
     */
    fun tapXToMeasure(
        tapX: Float,
        measureNumbers: List<Int>,
        bounds: ChartPlotBounds
    ): Int? {
        if (measureNumbers.isEmpty() || !tapX.isFinite() || bounds.width <= 0f) return null
        if (measureNumbers.size == 1) return measureNumbers.first()

        val minMeasure = measureNumbers.min()
        val maxMeasure = measureNumbers.max()
        if (maxMeasure <= minMeasure) return minMeasure

        val normalized = ((tapX - bounds.left) / bounds.width).coerceIn(0f, 1f)
        val estimated = minMeasure + (normalized * (maxMeasure - minMeasure)).roundToInt()

        var bestMeasure = measureNumbers.first()
        var bestDistance = abs(bestMeasure - estimated)
        for (m in measureNumbers) {
            val d = abs(m - estimated)
            if (d < bestDistance) {
                bestDistance = d
                bestMeasure = m
            }
        }
        return bestMeasure
    }

    /**
     * Computes a symmetric Y-axis range `[-limit, +limit]` in cents for the pitch drift chart.
     */
    fun pitchYRange(drifts: List<Double>): Pair<Double, Double> {
        val maxAbs = drifts.asSequence()
            .filter { it.isFinite() }
            .map { abs(it) }
            .maxOrNull() ?: 0.0
        val padded = maxOf(35.0, ceil((maxAbs + 5.0) / 10.0) * 10.0).coerceAtMost(100.0)
        return -padded to padded
    }

    /**
     * Computes a clean Y-axis range `[minBpm, maxBpm]` around [referenceBpm] for the tempo chart.
     */
    fun tempoYRange(localBpms: List<Double>, referenceBpm: Double): Pair<Double, Double> {
        val safeRef = if (referenceBpm.isFinite() && referenceBpm > 0.0) referenceBpm else 120.0
        val finiteBpms = localBpms.filter { it.isFinite() && it > 0.0 }
        val minObserved = finiteBpms.minOrNull() ?: safeRef
        val maxObserved = finiteBpms.maxOrNull() ?: safeRef
        val minSpan = safeRef * 0.10
        val delta = maxOf(
            minSpan,
            abs(maxObserved - safeRef) + 4.0,
            abs(safeRef - minObserved) + 4.0
        )
        val low = floor((safeRef - delta) / 5.0) * 5.0
        val high = ceil((safeRef + delta) / 5.0) * 5.0
        return low.coerceAtLeast(20.0) to high.coerceAtLeast(low + 20.0)
    }
}

/**
 * Single row in the Swiss Part Health Breakdown table.
 * When [partName] is `null`, the row represents Ensemble-wide (`全体アンサンブル`) issues.
 */
data class PartHealthRow(
    val partName: String?,
    val displayLabel: String,
    val harmonyCount: Int,
    val rhythmCount: Int,
    val criticalCount: Int
) {
    val totalCount: Int
        get() = harmonyCount + rhythmCount
}

/**
 * Aggregates per-part Harmony, Rhythm, and Critical counts in exact [ScorePart] score order
 * plus an appended `全体アンサンブル` row.
 */
object PartHealthAggregator {

    const val ENSEMBLE_LABEL_JA = "全体アンサンブル"

    fun buildRows(
        issues: List<ClinicIssue>,
        scoreParts: List<ScorePart>
    ): List<PartHealthRow> {
        val orderedNames = extractOrderedPartFilterNames(issues, scoreParts)
        val rows = ArrayList<PartHealthRow>(orderedNames.size + 1)

        for (name in orderedNames) {
            var harmony = 0
            var rhythm = 0
            var critical = 0
            for (issue in issues) {
                if (issue.attributedParts.any { it.trim().equals(name, ignoreCase = true) }) {
                    when (issue.category) {
                        IssueCategory.HARMONY -> harmony++
                        IssueCategory.RHYTHM -> rhythm++
                    }
                    if (issue.severity == IssueSeverity.CRITICAL) critical++
                }
            }
            rows.add(
                PartHealthRow(
                    partName = name,
                    displayLabel = name,
                    harmonyCount = harmony,
                    rhythmCount = rhythm,
                    criticalCount = critical
                )
            )
        }

        // Ensemble-wide row
        var ensHarmony = 0
        var ensRhythm = 0
        var ensCritical = 0
        for (issue in issues) {
            if (ScoreCanvasGeometry.isEnsembleWideIssue(issue)) {
                when (issue.category) {
                    IssueCategory.HARMONY -> ensHarmony++
                    IssueCategory.RHYTHM -> ensRhythm++
                }
                if (issue.severity == IssueSeverity.CRITICAL) ensCritical++
            }
        }
        rows.add(
            PartHealthRow(
                partName = null,
                displayLabel = ENSEMBLE_LABEL_JA,
                harmonyCount = ensHarmony,
                rhythmCount = ensRhythm,
                criticalCount = ensCritical
            )
        )

        return rows
    }
}
