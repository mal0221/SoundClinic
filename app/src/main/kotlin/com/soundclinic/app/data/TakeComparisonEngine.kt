package com.soundclinic.app.data

import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.IssueCategory
import java.util.Locale
import kotlin.math.abs

/**
 * Take-to-take comparison delta between the active diagnostic report and the most recent
 * prior take of the same song (`前回比較`).
 */
data class TakeComparisonSummary(
    val previousSavedAtMs: Long,
    val healthScoreDelta: Int,
    val totalIssuesDelta: Int,
    val harmonyIssuesDelta: Int,
    val rhythmIssuesDelta: Int,
    val pitchStabilityDeltaCents: Double?,
    val headlineJa: String
)

/**
 * Pure Kotlin comparator computing take-to-take progression (`前回比較`) across persisted rehearsals.
 */
object TakeComparisonEngine {

    /**
     * Compares [currentReport] and [currentHealthScore] against the most recent prior take in [history]
     * matching the normalized song title (excluding [currentReport.id]).
     *
     * When [beforeEpochMs] is provided (for example when reopening an archived session), only takes
     * strictly older than [beforeEpochMs] are considered as the prior take.
     */
    fun compare(
        currentReport: AnalysisReport,
        currentHealthScore: Int,
        history: List<SessionSummary>,
        beforeEpochMs: Long? = null
    ): TakeComparisonSummary? {
        val currentKey = normalizeSongKey(
            scoreTitle = currentReport.scoreTitle,
            audioFileName = currentReport.audioFileName
        ) ?: return null

        val previous = history
            .asSequence()
            .filter { it.id != currentReport.id }
            .filter { beforeEpochMs == null || it.savedAtEpochMs < beforeEpochMs }
            .filter {
                normalizeSongKey(
                    scoreTitle = it.scoreTitle,
                    audioFileName = it.audioFileName
                ) == currentKey
            }
            .maxByOrNull { it.savedAtEpochMs }
            ?: return null

        val safeCurrentScore = currentHealthScore.coerceIn(0, 100)
        val safePrevScore = previous.healthScore.coerceIn(0, 100)
        val healthScoreDelta = safeCurrentScore - safePrevScore

        val currHarmony = currentReport.issues.count { it.category == IssueCategory.HARMONY }
        val currRhythm = currentReport.issues.count { it.category == IssueCategory.RHYTHM }
        val currTotal = currHarmony + currRhythm

        val harmonyIssuesDelta = currHarmony - previous.harmonyCount
        val rhythmIssuesDelta = currRhythm - previous.rhythmCount
        val totalIssuesDelta = currTotal - previous.totalIssues

        val prevDrift = previous.overallPitchDriftCents?.takeIf { it.isFinite() }
        val currDrift = currentReport.overallPitchDriftCents?.takeIf { it.isFinite() }
        val pitchStabilityDeltaCents = if (prevDrift != null && currDrift != null) {
            abs(prevDrift) - abs(currDrift)
        } else {
            null
        }

        val headlineJa = buildHeadlineJa(
            healthScoreDelta = healthScoreDelta,
            totalIssuesDelta = totalIssuesDelta
        )

        return TakeComparisonSummary(
            previousSavedAtMs = previous.savedAtEpochMs,
            healthScoreDelta = healthScoreDelta,
            totalIssuesDelta = totalIssuesDelta,
            harmonyIssuesDelta = harmonyIssuesDelta,
            rhythmIssuesDelta = rhythmIssuesDelta,
            pitchStabilityDeltaCents = pitchStabilityDeltaCents,
            headlineJa = headlineJa
        )
    }

    internal fun normalizeSongKey(scoreTitle: String, audioFileName: String): String? {
        val normalizedTitle = normalizeText(scoreTitle)
        if (normalizedTitle.isNotEmpty()) return "title:$normalizedTitle"
        val normalizedAudio = normalizeText(audioFileName)
        if (normalizedAudio.isNotEmpty()) return "audio:$normalizedAudio"
        return null
    }

    private fun normalizeText(raw: String): String =
        raw.trim()
            .replace(WHITESPACE_REGEX, " ")
            .lowercase(Locale.ROOT)

    private fun buildHeadlineJa(
        healthScoreDelta: Int,
        totalIssuesDelta: Int
    ): String {
        if (healthScoreDelta == 0 && totalIssuesDelta == 0) {
            return "前回比: 概ね同水準"
        }
        val segments = ArrayList<String>(2)
        if (healthScoreDelta != 0) {
            val scoreText = if (healthScoreDelta > 0) {
                "スコア +${healthScoreDelta}点"
            } else {
                "スコア ${healthScoreDelta}点"
            }
            segments.add(scoreText)
        }
        if (totalIssuesDelta != 0) {
            val issueText = if (totalIssuesDelta < 0) {
                "指摘 ${-totalIssuesDelta}件減少"
            } else {
                "指摘 ${totalIssuesDelta}件増加"
            }
            segments.add(issueText)
        }
        return "前回比: ${segments.joinToString("・")}"
    }

    private val WHITESPACE_REGEX: Regex = Regex("\\s+")
}
