package com.soundclinic.app.ui.state

import com.soundclinic.model.AnalysisMode
import com.soundclinic.model.AnalysisStage
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure deterministic Japanese copy & tabular numeric formatters for the Swiss UI.
 */
object ClinicFormatters {

    fun formatMeasureIndex(measureNumber: Int): String =
        "${measureNumber}小節"

    fun formatMeasureRange(startMeasure: Int, endMeasure: Int): String {
        val lo = minOf(startMeasure, endMeasure)
        val hi = maxOf(startMeasure, endMeasure)
        return if (lo == hi) "${lo}小節" else "${lo}〜${hi}小節"
    }

    fun formatBeat(
        beatInMeasure: Double,
        numerator: Int = 4,
        denominator: Int = 4
    ): String {
        if (!beatInMeasure.isFinite()) return "--"
        val safeNumerator = if (numerator > 0) numerator.coerceIn(1, 64) else 4
        val safeDenominator = if (denominator > 0) denominator.coerceIn(1, 32) else 4
        val safeBeat = beatInMeasure.coerceAtLeast(0.0)

        // Convert quarter-note-based beatInMeasure into denominator-based meter beats
        val meterBeat = safeBeat * (safeDenominator / 4.0)
        val oneBasedMeterBeat = meterBeat + 1.0

        // 1. Within 0.12 meter beats of an integer beat k (1..safeNumerator) -> "k/N拍目"
        if (oneBasedMeterBeat <= safeNumerator + 0.12) {
            val nearestIntBeat = oneBasedMeterBeat.roundToInt()
            if (nearestIntBeat in 1..safeNumerator && abs(oneBasedMeterBeat - nearestIntBeat) <= 0.12) {
                return "${nearestIntBeat}/${safeNumerator}拍目"
            }
        }

        // 2. For quarter/half/whole-note beat meters (denominator <= 4),
        //    within 0.12 meter beats of a half-beat k + 0.5 -> "k.5/N拍目"
        if (safeDenominator <= 4 && oneBasedMeterBeat <= safeNumerator + 0.62) {
            val halfBaseBeat = (oneBasedMeterBeat - 0.5).roundToInt()
            if (halfBaseBeat in 1..safeNumerator && abs(oneBasedMeterBeat - (halfBaseBeat + 0.5)) <= 0.12) {
                return "${halfBaseBeat}.5/${safeNumerator}拍目"
            }
        }

        // 3. Finer subdivisions: 16th-note grid when denominator <= 16, else safe double-subdivision
        return if (safeDenominator <= 16) {
            val totalSixteenths = ((safeNumerator * 16) / safeDenominator).coerceAtLeast(safeNumerator)
            val idx = (safeBeat * 4.0)
                .coerceIn(0.0, (totalSixteenths - 1).toDouble())
                .roundToInt() + 1
            "${idx}/${totalSixteenths}拍目"
        } else {
            val totalSub = safeNumerator * 2
            val idx = (meterBeat * 2.0)
                .coerceIn(0.0, (totalSub - 1).toDouble())
                .roundToInt() + 1
            "${idx}/${totalSub}拍目"
        }
    }

    fun formatCents(cents: Double): String {
        if (!cents.isFinite()) return "--"
        val rounded = cents.roundToInt()
        return if (rounded > 0) "+${rounded}¢" else "${rounded}¢"
    }

    /**
     * Human-readable Japanese pitch deviation description expressed in semitones
     * (e.g. `+35¢` -> `"高い（半音約0.4個分 ↑）"`).
     */
    fun formatPitchHumanJa(
        cents: Double,
        isMixedHighLow: Boolean = false
    ): String {
        if (isMixedHighLow) return "高低が混在（高い声と低い声が入り乱れ）"
        if (!cents.isFinite()) return "--"
        if (abs(cents) < 5.0) return "ほぼぴったり"
        val tenths = (abs(cents) / 10.0).roundToInt().coerceAtLeast(1)
        val semitonesText = String.format(Locale.US, "%.1f", tenths / 10.0)
        return if (cents > 0.0) {
            "高い（半音約${semitonesText}個分 ↑）"
        } else {
            "低い（半音約${semitonesText}個分 ↓）"
        }
    }

    /**
     * Compact human-readable pitch label for badges, canvas flags, and compact table cells
     * (e.g. `+35¢` -> `"↑半音0.4"`, `-45¢` -> `"↓半音0.5"`).
     */
    fun formatPitchShortHumanJa(
        cents: Double,
        isMixedHighLow: Boolean = false
    ): String {
        if (isMixedHighLow) return "↕高低混在"
        if (!cents.isFinite()) return "--"
        if (abs(cents) < 5.0) return "±0"
        val tenths = (abs(cents) / 10.0).roundToInt().coerceAtLeast(1)
        val semitonesText = String.format(Locale.US, "%.1f", tenths / 10.0)
        return if (cents > 0.0) {
            "↑半音${semitonesText}"
        } else {
            "↓半音${semitonesText}"
        }
    }

    fun formatMs(ms: Double): String {
        if (!ms.isFinite()) return "--"
        val rounded = ms.roundToInt()
        return if (rounded > 0) "+${rounded}ms" else "${rounded}ms"
    }

    fun formatBpm(bpm: Double): String {
        if (!bpm.isFinite() || bpm <= 0.0) return "-- BPM"
        return String.format(Locale.US, "%.0f BPM", bpm)
    }

    fun formatDurationSec(durationSec: Double): String {
        if (!durationSec.isFinite()) return "--:--.-"
        val safeSec = durationSec.coerceIn(0.0, 359_999.9)
        val totalTenths = (safeSec * 10.0).roundToLong()
        val minutes = totalTenths / 600L
        val seconds = (totalTenths % 600L) / 10L
        val tenths = totalTenths % 10L
        return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
    }

    fun formatElapsedMs(elapsedMs: Long): String =
        formatDurationSec(elapsedMs.coerceAtLeast(0L) / 1000.0)

    fun formatDb(db: Float): String {
        if (!db.isFinite()) return "-- dB"
        return String.format(Locale.US, "%.1f dB", db.coerceIn(-96f, 6f))
    }

    fun formatPageIndex(currentPageZeroBased: Int, totalPages: Int): String {
        if (totalPages <= 0) return "p.--/--"
        val pageOneBased = (currentPageZeroBased + 1).coerceIn(1, totalPages)
        return String.format(Locale.US, "p.%02d/%02d", pageOneBased, totalPages)
    }

    fun formatPercent(progress: Float): String {
        if (!progress.isFinite()) return "--%"
        val pct = (progress.coerceIn(0f, 1f) * 100f).roundToInt()
        return String.format(Locale.US, "%d%%", pct)
    }

    fun categoryLabelJa(category: IssueCategory): String = when (category) {
        IssueCategory.HARMONY -> "和声"
        IssueCategory.RHYTHM -> "リズム"
    }

    fun severityLabelJa(severity: IssueSeverity): String = when (severity) {
        IssueSeverity.CRITICAL -> "重大"
        IssueSeverity.WARNING -> "注意"
    }

    fun confidenceLabelJa(confidence: AttributionConfidence): String = when (confidence) {
        AttributionConfidence.HIGH -> "高信頼"
        AttributionConfidence.MEDIUM -> "推定"
        AttributionConfidence.LOW -> "参考推定"
        AttributionConfidence.ENSEMBLE -> "全体"
    }

    fun analysisModeLabelJa(mode: AnalysisMode): String = when (mode) {
        AnalysisMode.SCORE_GUIDED -> "楽譜照合診断"
        AnalysisMode.AUDIO_ONLY_WITH_PDF -> "PDF付き音響単独診断"
        AnalysisMode.AUDIO_ONLY -> "音響単独診断"
    }

    fun stageIndexLabel(stage: AnalysisStage): String = when (stage) {
        AnalysisStage.SCORE_PARSING -> "01"
        AnalysisStage.AUDIO_DECODING -> "02"
        AnalysisStage.FEATURE_EXTRACTION -> "03"
        AnalysisStage.TIME_ALIGNMENT -> "04"
        AnalysisStage.DIAGNOSIS -> "05"
    }

    fun stageTitleJa(stage: AnalysisStage): String = when (stage) {
        AnalysisStage.SCORE_PARSING -> "楽譜解析"
        AnalysisStage.AUDIO_DECODING -> "音声デコード"
        AnalysisStage.FEATURE_EXTRACTION -> "特徴抽出"
        AnalysisStage.TIME_ALIGNMENT -> "楽譜同期 (DTW)"
        AnalysisStage.DIAGNOSIS -> "診断生成"
    }

    private val SESSION_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM/dd HH:mm", Locale.US)

    fun formatSessionTimestamp(
        epochMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        if (epochMs <= 0L) return "--/-- --:--"
        return runCatching {
            Instant.ofEpochMilli(epochMs).atZone(zoneId).format(SESSION_TIME_FORMATTER)
        }.getOrDefault("--/-- --:--")
    }

    fun formatSignedDelta(delta: Int, unit: String): String = when {
        delta > 0 -> "+${delta}$unit"
        delta < 0 -> "${delta}$unit"
        else -> "±0$unit"
    }

    /** Short human-readable tabular metric label rendered on canvas flags and compact list cells. */
    fun issueShortMetric(issue: ClinicIssue): String {
        if (issue.isMixedHighLow || issue.type == IssueType.HARMONY_UNISON_SPREAD) {
            return formatPitchShortHumanJa(
                cents = issue.deviationCents ?: 0.0,
                isMixedHighLow = true
            )
        }
        issue.deviationCents?.takeIf { it.isFinite() }?.let {
            return formatPitchShortHumanJa(it)
        }
        issue.deviationMs?.takeIf { it.isFinite() }?.let { return formatMs(it) }
        issue.localBpm?.takeIf { it.isFinite() && it > 0.0 }?.let { return formatBpm(it) }
        return when (issue.type) {
            IssueType.HARMONY_WRONG_TONE -> "誤音"
            IssueType.HARMONY_MISSING_TONE -> "欠音"
            IssueType.HARMONY_UNISON_SPREAD -> "↕高低混在"
            IssueType.HARMONY_FLAT -> "音程低め"
            IssueType.HARMONY_SHARP -> "音程高め"
            IssueType.HARMONY_CHORD_DRIFT -> "和音ズレ"
            IssueType.RHYTHM_RUSHING -> "走り"
            IssueType.RHYTHM_DRAGGING -> "モタり"
            IssueType.RHYTHM_EARLY_ONSET -> "早入り"
            IssueType.RHYTHM_LATE_ONSET -> "遅れ"
            IssueType.RHYTHM_ENSEMBLE_SPREAD -> "縦ズレ"
        }
    }
}
