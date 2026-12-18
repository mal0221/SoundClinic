package com.soundclinic.app.ui.components

import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.state.extractOrderedPartFilterNames
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScorePart
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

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

    private const val WARNING_ISSUE_WEIGHT = 0.65
    private const val CRITICAL_ISSUE_WEIGHT = 1.0
    private const val HARMONY_DECAY_K = 0.98
    private const val RHYTHM_DECAY_K = 0.98
    private const val ENSEMBLE_DECAY_K = 0.98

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
     * or empty metric inputs without throwing, using density-normalized exponential decay.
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
                weightedHarmony += if (issue.severity == IssueSeverity.CRITICAL) {
                    CRITICAL_ISSUE_WEIGHT
                } else {
                    WARNING_ISSUE_WEIGHT
                }
            }
        }
        val harmonyDensity = weightedHarmony / effectiveMeasures
        val finiteDrifts = measurePitchDrifts.filter { it.isFinite() }.map { abs(it) }
        val safeOverallDrift = overallPitchDriftCents?.takeIf { it.isFinite() }?.let { abs(it) }
        val effectiveDrift = when {
            finiteDrifts.isNotEmpty() && safeOverallDrift != null ->
                maxOf(medianOf(finiteDrifts), safeOverallDrift)
            finiteDrifts.isNotEmpty() -> medianOf(finiteDrifts)
            safeOverallDrift != null -> safeOverallDrift
            else -> 0.0
        }
        val driftExcess = (effectiveDrift - 5.0).coerceAtLeast(0.0)
        val pitchScore = sanitizeScore(
            100.0 * exp(-HARMONY_DECAY_K * harmonyDensity) * exp(-0.028 * driftExcess)
        )

        // 2. Rhythm Score (0..100)
        var weightedRhythm = 0.0
        for (issue in issues) {
            if (issue.category == IssueCategory.RHYTHM) {
                weightedRhythm += if (issue.severity == IssueSeverity.CRITICAL) {
                    CRITICAL_ISSUE_WEIGHT
                } else {
                    WARNING_ISSUE_WEIGHT
                }
            }
        }
        val rhythmDensity = weightedRhythm / effectiveMeasures
        val safeRefBpm = referenceBpm?.takeIf { it.isFinite() && it > 0.0 }
        val finiteBpms = measureLocalBpms.filter { it.isFinite() && it > 0.0 }
        val medianTempoErrorPct = if (safeRefBpm != null && finiteBpms.isNotEmpty()) {
            medianOf(finiteBpms.map { abs(it - safeRefBpm) / safeRefBpm * 100.0 })
        } else {
            0.0
        }
        val tempoExcess = (medianTempoErrorPct - 2.0).coerceAtLeast(0.0)
        val rhythmScore = sanitizeScore(
            100.0 * exp(-RHYTHM_DECAY_K * rhythmDensity) * exp(-0.075 * tempoExcess)
        )

        // 3. Ensemble Score (0..100)
        var weightedEnsemble = 0.0
        for (issue in issues) {
            val isEnsemble = issue.type in ENSEMBLE_SCORED_TYPES ||
                issue.attributionConfidence == AttributionConfidence.ENSEMBLE
            if (isEnsemble) {
                weightedEnsemble += if (issue.severity == IssueSeverity.CRITICAL) {
                    CRITICAL_ISSUE_WEIGHT
                } else {
                    WARNING_ISSUE_WEIGHT
                }
            }
        }
        val ensembleDensity = weightedEnsemble / effectiveMeasures
        val totalDensity = harmonyDensity + rhythmDensity
        val safeConf = if (alignmentConfidence.isFinite()) alignmentConfidence.coerceIn(0f, 1f) else 0f
        val alignmentFactor = if (totalMeasures > 0 && safeConf < 0.6f) {
            exp(-1.5 * (0.6f - safeConf))
        } else {
            1.0
        }
        val severeGlobalFactor = exp(
            -0.015 * (driftExcess - 20.0).coerceAtLeast(0.0) -
                0.04 * (tempoExcess - 8.0).coerceAtLeast(0.0)
        )
        val ensembleScore = sanitizeScore(
            100.0 * exp(-ENSEMBLE_DECAY_K * (ensembleDensity + 0.25 * totalDensity)) *
                alignmentFactor *
                severeGlobalFactor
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

    private fun medianOf(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            0.5 * (sorted[mid - 1] + sorted[mid])
        }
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
    const val TEMPO_Y_MIN_RATIO = 0.84
    const val TEMPO_Y_MAX_RATIO = 1.16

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
     * Applies a 3-measure display median smoother to `(measureNumber, bpm)` points so isolated
     * single-measure tempo outliers do not stretch or spike the plotted curve.
     */
    fun smoothBpmSeries(points: List<Pair<Int, Double>>): List<Pair<Int, Double>> {
        val valid = points.filter { it.second.isFinite() && it.second > 0.0 }
        if (valid.size < 3) return valid
        val out = ArrayList<Pair<Int, Double>>(valid.size)
        for (i in valid.indices) {
            val smoothed = if (i == 0 || i == valid.lastIndex) {
                valid[i].second
            } else {
                median3(valid[i - 1].second, valid[i].second, valid[i + 1].second)
            }
            out.add(valid[i].first to smoothed)
        }
        return out
    }

    private fun median3(a: Double, b: Double, c: Double): Double =
        maxOf(minOf(a, b), minOf(maxOf(a, b), c))

    /**
     * Computes a clean Y-axis range `[minBpm, maxBpm]` around [referenceBpm] for the tempo chart,
     * tightly clamped to `[referenceBpm * 0.84, referenceBpm * 1.16]` so ±4% corridor labels remain legible.
     */
    fun tempoYRange(localBpms: List<Double>, referenceBpm: Double): Pair<Double, Double> {
        val safeRef = if (referenceBpm.isFinite() && referenceBpm > 0.0) referenceBpm else 120.0
        val minClamp = (safeRef * TEMPO_Y_MIN_RATIO).coerceAtLeast(20.0)
        val maxClamp = (safeRef * TEMPO_Y_MAX_RATIO).coerceAtLeast(minClamp + 10.0)
        val finiteBpms = localBpms
            .asSequence()
            .filter { it.isFinite() && it > 0.0 }
            .map { it.coerceIn(minClamp, maxClamp) }
            .toList()
        val minObserved = finiteBpms.minOrNull() ?: safeRef
        val maxObserved = finiteBpms.maxOrNull() ?: safeRef
        val minSpan = safeRef * 0.10
        val delta = maxOf(
            minSpan,
            abs(maxObserved - safeRef) + 4.0,
            abs(safeRef - minObserved) + 4.0
        )
        val maxLow = maxOf(minClamp, safeRef - 5.0)
        val minHigh = minOf(maxClamp, safeRef + 5.0)
        val low = (floor((safeRef - delta) / 5.0) * 5.0).coerceIn(minClamp, maxLow)
        val high = (ceil((safeRef + delta) / 5.0) * 5.0).coerceIn(minHigh, maxClamp)
        return low.coerceAtLeast(20.0) to high.coerceAtLeast(low + 10.0)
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

/**
 * Ranked priority rehearsal hotspot representing a score rehearsal section (or 8-measure chunk)
 * that requires immediate practice attention.
 */
data class SectionHotspot(
    val rank: Int,
    val sectionLabel: String,
    val startMeasure: Int,
    val endMeasure: Int,
    val totalIssues: Int,
    val criticalCount: Int,
    val harmonyCount: Int,
    val rhythmCount: Int,
    val primaryCauseJa: String,
    val priorityScore: Double
)

/**
 * Segments an [AnalysisReport] by rehearsal marks (when present in [ScoreDocument.measures])
 * or deterministic 8-measure chunks (`m.001–m.008`, `m.009–m.016`, ...), scores trouble density,
 * and returns the top priority practice hotspots (`1..maxCount`).
 */
object SectionHotspotRanker {

    private const val CRITICAL_WEIGHT = 3.0
    private const val WARNING_WEIGHT = 1.2
    private const val DEFAULT_CHUNK_MEASURES = 8
    private const val DEFAULT_PRE_MARK_LABEL = "Intro"

    fun rankTopHotspots(
        report: AnalysisReport,
        score: ScoreDocument?,
        maxCount: Int = 5
    ): List<SectionHotspot> {
        if (maxCount <= 0 || report.issues.isEmpty()) return emptyList()

        val scorePartOrder = score?.parts.orEmpty()
            .mapIndexed { idx, part -> part.name.trim().lowercase() to idx }
            .toMap()

        val segments = buildSegments(report, score)
        if (segments.isEmpty()) return emptyList()

        val candidates = ArrayList<HotspotCandidate>(segments.size)
        for (segment in segments) {
            if (segment.issues.isEmpty()) continue
            var criticalCount = 0
            var warningCount = 0
            var harmonyCount = 0
            var rhythmCount = 0
            for (issue in segment.issues) {
                if (issue.severity == IssueSeverity.CRITICAL) {
                    criticalCount++
                } else {
                    warningCount++
                }
                when (issue.category) {
                    IssueCategory.HARMONY -> harmonyCount++
                    IssueCategory.RHYTHM -> rhythmCount++
                }
            }
            val rawScore = criticalCount * CRITICAL_WEIGHT + warningCount * WARNING_WEIGHT
            val measureSpan = (segment.endMeasure - segment.startMeasure + 1).coerceAtLeast(1)
            // Gentle sublinear normalization anchored at 8 measures so short dense trouble spots surface cleanly
            val normDivisor = sqrt(measureSpan.toDouble() / DEFAULT_CHUNK_MEASURES.toDouble())
                .coerceIn(0.75, 1.35)
            val priorityScore = rawScore / normDivisor
            val primaryCauseJa = summarizePrimaryCauseJa(
                issues = segment.issues,
                harmonyCount = harmonyCount,
                rhythmCount = rhythmCount,
                scorePartOrder = scorePartOrder
            )

            candidates.add(
                HotspotCandidate(
                    sectionLabel = segment.label,
                    startMeasure = segment.startMeasure,
                    endMeasure = segment.endMeasure,
                    totalIssues = segment.issues.size,
                    criticalCount = criticalCount,
                    harmonyCount = harmonyCount,
                    rhythmCount = rhythmCount,
                    primaryCauseJa = primaryCauseJa,
                    priorityScore = priorityScore
                )
            )
        }

        return candidates
            .sortedWith(
                compareByDescending<HotspotCandidate> { it.priorityScore }
                    .thenByDescending { it.criticalCount }
                    .thenByDescending { it.totalIssues }
                    .thenBy { it.startMeasure }
            )
            .take(maxCount)
            .mapIndexed { index, c ->
                SectionHotspot(
                    rank = index + 1,
                    sectionLabel = c.sectionLabel,
                    startMeasure = c.startMeasure,
                    endMeasure = c.endMeasure,
                    totalIssues = c.totalIssues,
                    criticalCount = c.criticalCount,
                    harmonyCount = c.harmonyCount,
                    rhythmCount = c.rhythmCount,
                    primaryCauseJa = c.primaryCauseJa,
                    priorityScore = c.priorityScore
                )
            }
    }

    private data class MutableSegment(
        val label: String,
        val startMeasure: Int,
        var endMeasure: Int,
        val issues: MutableList<ClinicIssue> = ArrayList()
    )

    private data class HotspotCandidate(
        val sectionLabel: String,
        val startMeasure: Int,
        val endMeasure: Int,
        val totalIssues: Int,
        val criticalCount: Int,
        val harmonyCount: Int,
        val rhythmCount: Int,
        val primaryCauseJa: String,
        val priorityScore: Double
    )

    private fun buildSegments(
        report: AnalysisReport,
        score: ScoreDocument?
    ): List<MutableSegment> {
        val sortedMeasures = score?.measures?.sortedBy { it.number }.orEmpty()
        val hasRehearsalMarks = sortedMeasures.any { !it.rehearsalMark.isNullOrBlank() }

        if (hasRehearsalMarks) {
            val segments = ArrayList<MutableSegment>()
            var active: MutableSegment? = null
            for (measure in sortedMeasures) {
                val mark = measure.rehearsalMark?.trim()?.takeIf { it.isNotEmpty() }
                if (mark != null) {
                    active = MutableSegment(
                        label = mark,
                        startMeasure = measure.number,
                        endMeasure = measure.number
                    )
                    segments.add(active)
                } else if (active == null) {
                    active = MutableSegment(
                        label = DEFAULT_PRE_MARK_LABEL,
                        startMeasure = measure.number,
                        endMeasure = measure.number
                    )
                    segments.add(active)
                } else {
                    if (measure.number > active.endMeasure) {
                        active.endMeasure = measure.number
                    }
                }
            }

            if (segments.isNotEmpty()) {
                for (issue in report.issues) {
                    val m = issue.measureNumber
                    val target = segments.firstOrNull { m in it.startMeasure..it.endMeasure }
                        ?: segments.lastOrNull { it.startMeasure <= m }
                        ?: segments.first()
                    target.issues.add(issue)
                }
                return segments
            }
        }

        // Fallback: deterministic 8-measure chunks (m.001–m.008, m.009–m.016, ...)
        val maxMeasure = maxOf(
            report.totalMeasures,
            report.issues.maxOfOrNull { it.measureNumber } ?: 1,
            sortedMeasures.lastOrNull()?.number ?: 1
        ).coerceAtLeast(1)

        val chunkMap = LinkedHashMap<Int, MutableSegment>()
        for (issue in report.issues) {
            val m = issue.measureNumber.coerceAtLeast(1)
            val chunkIndex = (m - 1) / DEFAULT_CHUNK_MEASURES
            val chunkStart = chunkIndex * DEFAULT_CHUNK_MEASURES + 1
            val chunkEnd = minOf(chunkStart + DEFAULT_CHUNK_MEASURES - 1, maxOf(maxMeasure, m))
            val segment = chunkMap.getOrPut(chunkIndex) {
                val label = if (chunkStart == chunkEnd) {
                    ClinicFormatters.formatMeasureIndex(chunkStart)
                } else {
                    "${ClinicFormatters.formatMeasureIndex(chunkStart)}–${ClinicFormatters.formatMeasureIndex(chunkEnd)}"
                }
                MutableSegment(
                    label = label,
                    startMeasure = chunkStart,
                    endMeasure = chunkEnd
                )
            }
            segment.issues.add(issue)
        }
        return chunkMap.entries.sortedBy { it.key }.map { it.value }
    }

    private fun summarizePrimaryCauseJa(
        issues: List<ClinicIssue>,
        harmonyCount: Int,
        rhythmCount: Int,
        scorePartOrder: Map<String, Int>
    ): String {
        val partWeights = LinkedHashMap<String, Int>()
        val partDisplay = HashMap<String, String>()
        var wrongOrMissingCount = 0
        var flatCount = 0
        var sharpCount = 0
        var chordDriftCount = 0
        var unisonSpreadCount = 0
        var rushingCount = 0
        var draggingCount = 0
        var onsetCount = 0
        var ensembleSpreadCount = 0
        var harmonyCrit = 0
        var rhythmCrit = 0

        for (issue in issues) {
            val w = if (issue.severity == IssueSeverity.CRITICAL) 2 else 1
            if (issue.severity == IssueSeverity.CRITICAL) {
                if (issue.category == IssueCategory.HARMONY) harmonyCrit++ else rhythmCrit++
            }
            for (rawPart in issue.attributedParts) {
                val trimmed = rawPart.trim()
                if (trimmed.isNotEmpty()) {
                    val key = trimmed.lowercase()
                    partDisplay.putIfAbsent(key, trimmed)
                    partWeights[key] = (partWeights[key] ?: 0) + w
                }
            }
            when (issue.type) {
                IssueType.HARMONY_WRONG_TONE, IssueType.HARMONY_MISSING_TONE -> wrongOrMissingCount += w
                IssueType.HARMONY_FLAT -> flatCount += w
                IssueType.HARMONY_SHARP -> sharpCount += w
                IssueType.HARMONY_CHORD_DRIFT -> chordDriftCount += w
                IssueType.HARMONY_UNISON_SPREAD -> unisonSpreadCount += w
                IssueType.RHYTHM_RUSHING -> rushingCount += w
                IssueType.RHYTHM_DRAGGING -> draggingCount += w
                IssueType.RHYTHM_EARLY_ONSET, IssueType.RHYTHM_LATE_ONSET -> onsetCount += w
                IssueType.RHYTHM_ENSEMBLE_SPREAD -> ensembleSpreadCount += w
            }
        }

        val topParts = partWeights.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenBy { scorePartOrder[it.key] ?: Int.MAX_VALUE }
                    .thenBy { it.key }
            )
            .take(2)
            .mapNotNull { partDisplay[it.key] }
        val partPrefix = if (topParts.isNotEmpty()) "${topParts.joinToString("・")} " else ""

        val harmonyDominant = harmonyCount > rhythmCount ||
            (harmonyCount == rhythmCount && harmonyCrit > rhythmCrit)
        val rhythmDominant = rhythmCount > harmonyCount ||
            (harmonyCount == rhythmCount && rhythmCrit > harmonyCrit)

        return when {
            harmonyDominant -> {
                val pitchCount = flatCount + sharpCount
                val cause = when {
                    wrongOrMissingCount > 0 && pitchCount > 0 -> "音程/誤音中心"
                    wrongOrMissingCount >= maxOf(pitchCount, chordDriftCount, unisonSpreadCount) && wrongOrMissingCount > 0 ->
                        "誤音・欠音中心"
                    chordDriftCount > maxOf(pitchCount, wrongOrMissingCount, unisonSpreadCount) ->
                        "和音ドリフト中心"
                    unisonSpreadCount > maxOf(pitchCount, wrongOrMissingCount, chordDriftCount) ->
                        "ユニゾン音程の濁り"
                    flatCount > 0 && sharpCount > 0 -> "音程ズレ中心"
                    flatCount > 0 -> "音程のぶら下がり中心"
                    sharpCount > 0 -> "音程の上ずり中心"
                    else -> "和声・音程の調整が必要"
                }
                if (chordDriftCount > maxOf(pitchCount, wrongOrMissingCount, unisonSpreadCount) && topParts.isEmpty()) {
                    "和音全体の音程ドリフト"
                } else {
                    "$partPrefix$cause"
                }
            }
            rhythmDominant -> {
                val tempoCount = rushingCount + draggingCount
                val attackCount = onsetCount + ensembleSpreadCount
                val cause = when {
                    tempoCount > 0 && attackCount > 0 -> "アタック縦ずれ・テンポ変動"
                    ensembleSpreadCount >= maxOf(tempoCount, onsetCount) && ensembleSpreadCount > 0 ->
                        "アタック縦ずれ中心"
                    rushingCount > 0 && draggingCount > 0 -> "テンポ変動中心"
                    rushingCount > 0 -> "テンポ走り傾向"
                    draggingCount > 0 -> "テンポモタり傾向"
                    onsetCount > 0 -> "入りタイミングのズレ"
                    else -> "リズム・縦の揃い中心"
                }
                if (onsetCount > 0 && tempoCount == 0 && ensembleSpreadCount == 0) {
                    "$partPrefix$cause"
                } else {
                    cause
                }
            }
            else -> {
                if (partPrefix.isNotEmpty()) "${partPrefix}音程・リズム複合" else "音程・リズム複合課題"
            }
        }
    }
}
