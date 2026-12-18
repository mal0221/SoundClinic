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
        String.format(Locale.US, "m.%03d", measureNumber)

    fun formatBeat(beatInMeasure: Double): String {
        if (!beatInMeasure.isFinite()) return "--"
        val displayBeat = beatInMeasure + 1.0
        val rounded = (displayBeat * 10.0).roundToInt() / 10.0
        return if (abs(rounded - rounded.roundToInt()) < 0.05) {
            String.format(Locale.US, "%d拍目", rounded.roundToInt())
        } else {
            String.format(Locale.US, "%.1f拍目", rounded)
        }
    }

    fun formatCents(cents: Double): String {
        if (!cents.isFinite()) return "--"
        val rounded = cents.roundToInt()
        return if (rounded > 0) "+${rounded}¢" else "${rounded}¢"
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

    /** Short tabular metric label rendered on score canvas flags and compact list cells. */
    fun issueShortMetric(issue: ClinicIssue): String {
        issue.deviationCents?.takeIf { it.isFinite() }?.let { return formatCents(it) }
        issue.deviationMs?.takeIf { it.isFinite() }?.let { return formatMs(it) }
        val localBpm = issue.localBpm
        val expectedBpm = issue.expectedBpm
        if (localBpm != null && expectedBpm != null && localBpm.isFinite() && expectedBpm.isFinite() && localBpm > 0.0) {
            return formatBpm(localBpm)
        }
        return when (issue.type) {
            IssueType.HARMONY_WRONG_TONE -> "誤音"
            IssueType.HARMONY_MISSING_TONE -> "欠音"
            IssueType.HARMONY_UNISON_SPREAD -> "ユニゾン濁り"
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
