package com.soundclinic.model

/**
 * Single diagnosed musical issue with timing, attribution, and Japanese clinical feedback.
 */
data class ClinicIssue(
    val id: String,
    val category: IssueCategory,
    val type: IssueType,
    val severity: IssueSeverity,
    val measureNumber: Int,
    val beatInMeasure: Double,
    val scoreStartSec: Double,
    val scoreEndSec: Double,
    val audioStartSec: Double,
    val audioEndSec: Double,
    val deviationCents: Double? = null,
    val deviationMs: Double? = null,
    val localBpm: Double? = null,
    val expectedBpm: Double? = null,
    val expectedMidiPitches: IntArray = intArrayOf(),
    val observedMidiPitch: Int? = null,
    val attributedParts: List<String> = emptyList(),
    val attributionConfidence: AttributionConfidence = AttributionConfidence.ENSEMBLE,
    val titleJa: String,
    val detailJa: String,
    val adviceJa: String,
    val isMixedHighLow: Boolean = false
) {
    init {
        require(id.isNotBlank()) { "ClinicIssue.id must not be blank" }
        require(measureNumber >= 1) { "ClinicIssue.measureNumber must be >= 1, was $measureNumber" }
        require(beatInMeasure.isFinite() && beatInMeasure >= 0.0) {
            "ClinicIssue.beatInMeasure must be finite and >= 0.0, was $beatInMeasure"
        }
        require(scoreStartSec.isFinite() && scoreStartSec >= 0.0) {
            "ClinicIssue.scoreStartSec must be finite and >= 0.0, was $scoreStartSec"
        }
        require(scoreEndSec.isFinite() && scoreEndSec >= scoreStartSec) {
            "ClinicIssue.scoreEndSec ($scoreEndSec) must be finite and >= scoreStartSec ($scoreStartSec)"
        }
        require(audioStartSec.isFinite() && audioStartSec >= 0.0) {
            "ClinicIssue.audioStartSec must be finite and >= 0.0, was $audioStartSec"
        }
        require(audioEndSec.isFinite() && audioEndSec >= audioStartSec) {
            "ClinicIssue.audioEndSec ($audioEndSec) must be finite and >= audioStartSec ($audioStartSec)"
        }
        deviationCents?.let {
            require(it.isFinite()) { "ClinicIssue.deviationCents must be finite, was $it" }
        }
        deviationMs?.let {
            require(it.isFinite()) { "ClinicIssue.deviationMs must be finite, was $it" }
        }
        localBpm?.let {
            require(it.isFinite() && it > 0.0) { "ClinicIssue.localBpm must be finite and > 0.0, was $it" }
        }
        expectedBpm?.let {
            require(it.isFinite() && it > 0.0) { "ClinicIssue.expectedBpm must be finite and > 0.0, was $it" }
        }
        require(expectedMidiPitches.all { it in 0..127 }) {
            "ClinicIssue.expectedMidiPitches values must be in 0..127"
        }
        if (observedMidiPitch != null) {
            require(observedMidiPitch in 0..127) {
                "ClinicIssue.observedMidiPitch must be in 0..127, was $observedMidiPitch"
            }
        }
        require(titleJa.isNotBlank()) { "ClinicIssue.titleJa must not be blank" }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ClinicIssue) return false
        return id == other.id &&
            category == other.category &&
            type == other.type &&
            severity == other.severity &&
            measureNumber == other.measureNumber &&
            doubleEquals(beatInMeasure, other.beatInMeasure) &&
            doubleEquals(scoreStartSec, other.scoreStartSec) &&
            doubleEquals(scoreEndSec, other.scoreEndSec) &&
            doubleEquals(audioStartSec, other.audioStartSec) &&
            doubleEquals(audioEndSec, other.audioEndSec) &&
            nullableDoubleEquals(deviationCents, other.deviationCents) &&
            nullableDoubleEquals(deviationMs, other.deviationMs) &&
            nullableDoubleEquals(localBpm, other.localBpm) &&
            nullableDoubleEquals(expectedBpm, other.expectedBpm) &&
            expectedMidiPitches.contentEquals(other.expectedMidiPitches) &&
            observedMidiPitch == other.observedMidiPitch &&
            attributedParts == other.attributedParts &&
            attributionConfidence == other.attributionConfidence &&
            titleJa == other.titleJa &&
            detailJa == other.detailJa &&
            adviceJa == other.adviceJa &&
            isMixedHighLow == other.isMixedHighLow
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + category.hashCode()
        result = 31 * result + type.hashCode()
        result = 31 * result + severity.hashCode()
        result = 31 * result + measureNumber
        result = 31 * result + beatInMeasure.hashCode()
        result = 31 * result + scoreStartSec.hashCode()
        result = 31 * result + scoreEndSec.hashCode()
        result = 31 * result + audioStartSec.hashCode()
        result = 31 * result + audioEndSec.hashCode()
        result = 31 * result + (deviationCents?.hashCode() ?: 0)
        result = 31 * result + (deviationMs?.hashCode() ?: 0)
        result = 31 * result + (localBpm?.hashCode() ?: 0)
        result = 31 * result + (expectedBpm?.hashCode() ?: 0)
        result = 31 * result + expectedMidiPitches.contentHashCode()
        result = 31 * result + (observedMidiPitch ?: 0)
        result = 31 * result + attributedParts.hashCode()
        result = 31 * result + attributionConfidence.hashCode()
        result = 31 * result + titleJa.hashCode()
        result = 31 * result + detailJa.hashCode()
        result = 31 * result + adviceJa.hashCode()
        result = 31 * result + isMixedHighLow.hashCode()
        return result
    }
}

/**
 * Aggregated per-measure diagnostic summary for score overlay rendering.
 */
data class MeasureDiagnostic(
    val measureNumber: Int,
    val pitchDriftCents: Double? = null,
    val localBpm: Double? = null,
    val issueIds: List<String> = emptyList(),
    val worstSeverity: IssueSeverity? = null
) {
    init {
        require(measureNumber >= 1) {
            "MeasureDiagnostic.measureNumber must be >= 1, was $measureNumber"
        }
        if (pitchDriftCents != null) {
            require(pitchDriftCents.isFinite()) {
                "MeasureDiagnostic.pitchDriftCents must be finite, was $pitchDriftCents"
            }
        }
        if (localBpm != null) {
            require(localBpm.isFinite() && localBpm > 0.0) {
                "MeasureDiagnostic.localBpm must be finite and > 0.0, was $localBpm"
            }
        }
    }
}

/**
 * Tunable thresholds for harmony and rhythm diagnostic detection.
 */
data class AnalysisConfig(
    val justIntonationTolerance: Boolean = true,
    val harmonyWarnCents: Double = 22.0,
    val harmonyCritCents: Double = 35.0,
    val rhythmWarnMs: Double = 45.0,
    val rhythmCritMs: Double = 80.0,
    val tempoDriftWarnPct: Double = 4.0,
    val tempoDriftCritPct: Double = 8.0,
    val spreadWarnMs: Double = 50.0,
    val spreadCritMs: Double = 80.0
) {
    init {
        require(harmonyWarnCents.isFinite() && harmonyCritCents.isFinite()) {
            "Harmony thresholds must be finite"
        }
        require(harmonyWarnCents > 0.0 && harmonyWarnCents < harmonyCritCents) {
            "Expected 0 < harmonyWarnCents ($harmonyWarnCents) < harmonyCritCents ($harmonyCritCents)"
        }
        require(rhythmWarnMs.isFinite() && rhythmCritMs.isFinite()) {
            "Rhythm thresholds must be finite"
        }
        require(rhythmWarnMs > 0.0 && rhythmWarnMs < rhythmCritMs) {
            "Expected 0 < rhythmWarnMs ($rhythmWarnMs) < rhythmCritMs ($rhythmCritMs)"
        }
        require(tempoDriftWarnPct.isFinite() && tempoDriftCritPct.isFinite()) {
            "Tempo drift thresholds must be finite"
        }
        require(tempoDriftWarnPct > 0.0 && tempoDriftWarnPct < tempoDriftCritPct) {
            "Expected 0 < tempoDriftWarnPct ($tempoDriftWarnPct) < tempoDriftCritPct ($tempoDriftCritPct)"
        }
        require(spreadWarnMs.isFinite() && spreadCritMs.isFinite()) {
            "Spread thresholds must be finite"
        }
        require(spreadWarnMs > 0.0 && spreadWarnMs < spreadCritMs) {
            "Expected 0 < spreadWarnMs ($spreadWarnMs) < spreadCritMs ($spreadCritMs)"
        }
    }

    companion object {
        /**
         * Builds an [AnalysisConfig] calibrated for the requested [AnalysisSensitivity] preset.
         */
        fun fromSensitivity(
            sensitivity: AnalysisSensitivity,
            justIntonationTolerance: Boolean = true
        ): AnalysisConfig = when (sensitivity) {
            AnalysisSensitivity.STRICT -> AnalysisConfig(
                justIntonationTolerance = justIntonationTolerance,
                harmonyWarnCents = 18.0,
                harmonyCritCents = 28.0,
                rhythmWarnMs = 35.0,
                rhythmCritMs = 65.0,
                tempoDriftWarnPct = 3.0,
                tempoDriftCritPct = 6.0,
                spreadWarnMs = 42.0,
                spreadCritMs = 70.0
            )
            AnalysisSensitivity.STANDARD -> AnalysisConfig(
                justIntonationTolerance = justIntonationTolerance,
                harmonyWarnCents = 22.0,
                harmonyCritCents = 35.0,
                rhythmWarnMs = 45.0,
                rhythmCritMs = 80.0,
                tempoDriftWarnPct = 4.0,
                tempoDriftCritPct = 8.0,
                spreadWarnMs = 50.0,
                spreadCritMs = 80.0
            )
            AnalysisSensitivity.REHEARSAL -> AnalysisConfig(
                justIntonationTolerance = justIntonationTolerance,
                harmonyWarnCents = 28.0,
                harmonyCritCents = 42.0,
                rhythmWarnMs = 60.0,
                rhythmCritMs = 100.0,
                tempoDriftWarnPct = 5.5,
                tempoDriftCritPct = 10.0,
                spreadWarnMs = 75.0,
                spreadCritMs = 115.0
            )
        }
    }
}

/**
 * Compact visual contour of performed audio aligned onto score time (~20 points/sec)
 * for piano-roll waveform and pitch overlay rendering.
 */
data class AudioVisualContour(
    val hopSec: Double,
    val scoreSecPoints: List<Float>,
    val rmsEnvelope: List<Float>,
    val dominantMidiPitches: List<Float>,
    val pitchConfidence: List<Float>
) {
    init {
        require(hopSec.isFinite() && hopSec > 0.0) {
            "AudioVisualContour.hopSec must be finite and > 0.0, was $hopSec"
        }
        val size = scoreSecPoints.size
        require(rmsEnvelope.size == size) {
            "AudioVisualContour.rmsEnvelope size (${rmsEnvelope.size}) must match scoreSecPoints ($size)"
        }
        require(dominantMidiPitches.size == size) {
            "AudioVisualContour.dominantMidiPitches size (${dominantMidiPitches.size}) must match scoreSecPoints ($size)"
        }
        require(pitchConfidence.size == size) {
            "AudioVisualContour.pitchConfidence size (${pitchConfidence.size}) must match scoreSecPoints ($size)"
        }
        require(scoreSecPoints.all { it.isFinite() && it >= 0f }) {
            "AudioVisualContour.scoreSecPoints values must be finite and >= 0f"
        }
        require(rmsEnvelope.all { it.isFinite() && it in 0f..1f }) {
            "AudioVisualContour.rmsEnvelope values must be finite and in 0f..1f"
        }
        require(dominantMidiPitches.all { it.isNaN() || (it.isFinite() && it in 0f..127f) }) {
            "AudioVisualContour.dominantMidiPitches values must be NaN or finite in 0f..127f"
        }
        require(pitchConfidence.all { it.isFinite() && it in 0f..1f }) {
            "AudioVisualContour.pitchConfidence values must be finite and in 0f..1f"
        }
    }
}

/**
 * Complete output report produced by a SoundClinic analysis run.
 */
data class AnalysisReport(
    val id: String,
    val mode: AnalysisMode,
    val scoreTitle: String,
    val audioFileName: String,
    val analysisDurationMs: Long,
    val alignmentConfidence: Float,
    val overallPitchDriftCents: Double?,
    val averageBpm: Double?,
    val expectedBpm: Double?,
    val totalMeasures: Int,
    val issues: List<ClinicIssue>,
    val measureDiagnostics: List<MeasureDiagnostic>,
    val alignmentCurve: List<BeatAlignmentPoint>,
    val pageLayouts: List<MeasureLayoutBox>,
    val warnings: List<String> = emptyList(),
    val visualContour: AudioVisualContour? = null
) {
    init {
        require(id.isNotBlank()) { "AnalysisReport.id must not be blank" }
        require(analysisDurationMs >= 0L) {
            "AnalysisReport.analysisDurationMs must be >= 0, was $analysisDurationMs"
        }
        require(alignmentConfidence.isFinite() && alignmentConfidence in 0f..1f) {
            "AnalysisReport.alignmentConfidence must be in 0f..1f, was $alignmentConfidence"
        }
        require(totalMeasures >= 0) {
            "AnalysisReport.totalMeasures must be >= 0, was $totalMeasures"
        }
        overallPitchDriftCents?.let {
            require(it.isFinite()) {
                "AnalysisReport.overallPitchDriftCents must be finite, was $it"
            }
        }
        averageBpm?.let {
            require(it.isFinite() && it > 0.0) {
                "AnalysisReport.averageBpm must be finite and > 0.0, was $it"
            }
        }
        expectedBpm?.let {
            require(it.isFinite() && it > 0.0) {
                "AnalysisReport.expectedBpm must be finite and > 0.0, was $it"
            }
        }
    }
}

/**
 * Progress snapshot emitted during analysis pipeline execution.
 */
data class AnalysisProgress(
    val stage: AnalysisStage,
    val stageProgress: Float,
    val overallProgress: Float,
    val messageJa: String
) {
    init {
        require(stageProgress.isFinite() && stageProgress in 0f..1f) {
            "AnalysisProgress.stageProgress must be in 0f..1f, was $stageProgress"
        }
        require(overallProgress.isFinite() && overallProgress in 0f..1f) {
            "AnalysisProgress.overallProgress must be in 0f..1f, was $overallProgress"
        }
    }
}
