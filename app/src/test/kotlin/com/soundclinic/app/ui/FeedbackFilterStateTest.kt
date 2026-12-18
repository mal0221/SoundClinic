package com.soundclinic.app.ui

import com.soundclinic.app.ui.state.DEFAULT_MAX_ISSUES_PER_CATEGORY
import com.soundclinic.app.ui.state.FeedbackFilterState
import com.soundclinic.app.ui.state.applyCategoryTopN
import com.soundclinic.app.ui.state.filterIssues
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackFilterStateTest {

    private fun makeIssue(
        id: String,
        category: IssueCategory,
        severity: IssueSeverity,
        measureNumber: Int,
        beatInMeasure: Double = 0.0,
        deviationCents: Double? = if (category == IssueCategory.HARMONY) -25.0 else null,
        deviationMs: Double? = if (category == IssueCategory.RHYTHM) 55.0 else null
    ): ClinicIssue = ClinicIssue(
        id = id,
        category = category,
        type = if (category == IssueCategory.HARMONY) IssueType.HARMONY_FLAT else IssueType.RHYTHM_LATE_ONSET,
        severity = severity,
        measureNumber = measureNumber,
        beatInMeasure = beatInMeasure,
        scoreStartSec = (measureNumber - 1) * 2.0,
        scoreEndSec = (measureNumber - 1) * 2.0 + 1.0,
        audioStartSec = (measureNumber - 1) * 2.0,
        audioEndSec = (measureNumber - 1) * 2.0 + 1.0,
        deviationCents = deviationCents,
        deviationMs = deviationMs,
        attributionConfidence = AttributionConfidence.ENSEMBLE,
        titleJa = "指摘 $id",
        detailJa = "詳細",
        adviceJa = "助言"
    )

    @Test
    fun defaultFilterState_isTop10LimitedButNotFilterActive() {
        val defaultState = FeedbackFilterState()
        assertEquals(10, DEFAULT_MAX_ISSUES_PER_CATEGORY)
        assertEquals(10, defaultState.maxIssuesPerCategory)
        assertFalse(defaultState.isActive)
        assertTrue(defaultState.isTopNLimited)

        val unlimitedState = FeedbackFilterState(maxIssuesPerCategory = null)
        assertFalse(unlimitedState.isActive)
        assertFalse(unlimitedState.isTopNLimited)
    }

    @Test
    fun applyCategoryTopN_keepsTop10HarmonyAndTop10RhythmSortedChronologically() {
        val harmony = (1..15).map { idx ->
            makeIssue(
                id = "h-%02d".format(idx),
                category = IssueCategory.HARMONY,
                severity = if (idx <= 4) IssueSeverity.CRITICAL else IssueSeverity.WARNING,
                measureNumber = 30 - idx, // deliberately reverse chronological
                deviationCents = -(20.0 + idx * 3.0)
            )
        }
        val rhythm = (1..14).map { idx ->
            makeIssue(
                id = "r-%02d".format(idx),
                category = IssueCategory.RHYTHM,
                severity = if (idx <= 3) IssueSeverity.CRITICAL else IssueSeverity.WARNING,
                measureNumber = 40 - idx,
                deviationMs = 45.0 + idx * 4.0
            )
        }
        val all = harmony + rhythm

        // Default Top-10 via FeedbackFilterState
        val top10 = filterIssues(all, FeedbackFilterState())
        assertEquals(20, top10.size)
        assertEquals(10, top10.count { it.category == IssueCategory.HARMONY })
        assertEquals(10, top10.count { it.category == IssueCategory.RHYTHM })

        // All 4 CRITICAL harmony & all 3 CRITICAL rhythm issues must survive
        assertTrue(top10.map { it.id }.containsAll(listOf("h-01", "h-02", "h-03", "h-04")))
        assertTrue(top10.map { it.id }.containsAll(listOf("r-01", "r-02", "r-03")))

        // Output is strictly chronological by (measureNumber, beatInMeasure, severity, id)
        for (i in 1 until top10.size) {
            assertTrue(top10[i - 1].measureNumber <= top10[i].measureNumber)
        }

        // Explicit-argument filterIssues defaults to unlimited (null) for backward compatibility
        val rawAll = filterIssues(all)
        assertEquals(29, rawAll.size)

        // FeedbackFilterState(maxIssuesPerCategory = null) also returns all 29
        assertEquals(29, filterIssues(all, FeedbackFilterState(maxIssuesPerCategory = null)).size)
    }

    @Test
    fun applyCategoryTopN_supportsContinuousLimitsZeroNegativeAndTies() {
        val issues = (1..12).map { idx ->
            makeIssue(
                id = "h-%02d".format(idx),
                category = IssueCategory.HARMONY,
                severity = IssueSeverity.WARNING,
                measureNumber = idx,
                beatInMeasure = 0.0,
                deviationCents = -30.0 // identical impact -> breaks ties by measureNumber ASC, beat ASC, id ASC
            )
        } + (1..12).map { idx ->
            makeIssue(
                id = "r-%02d".format(idx),
                category = IssueCategory.RHYTHM,
                severity = IssueSeverity.WARNING,
                measureNumber = idx,
                beatInMeasure = 1.0,
                deviationMs = 60.0
            )
        }

        assertEquals(10, applyCategoryTopN(issues, maxPerCategory = 5).size)
        assertEquals(20, applyCategoryTopN(issues, maxPerCategory = 10).size)
        assertEquals(24, applyCategoryTopN(issues, maxPerCategory = 25).size)
        assertEquals(24, applyCategoryTopN(issues, maxPerCategory = null).size)
        assertTrue(applyCategoryTopN(issues, maxPerCategory = 0).isEmpty())
        assertTrue(applyCategoryTopN(issues, maxPerCategory = -5).isEmpty())

        // Tie stability: identical impact picks earliest measures 1..5 in each category
        val top5 = applyCategoryTopN(issues, maxPerCategory = 5)
        assertEquals(
            listOf("h-01", "h-02", "h-03", "h-04", "h-05"),
            top5.filter { it.category == IssueCategory.HARMONY }.map { it.id }
        )
        assertEquals(
            listOf("r-01", "r-02", "r-03", "r-04", "r-05"),
            top5.filter { it.category == IssueCategory.RHYTHM }.map { it.id }
        )
    }

    @Test
    fun applyCategoryTopN_ranksBySeverityThenImpactDescAndGuardsNonFiniteScores() {
        val a = makeIssue("a", IssueCategory.HARMONY, IssueSeverity.WARNING, measureNumber = 1)
        val b = makeIssue("b", IssueCategory.HARMONY, IssueSeverity.WARNING, measureNumber = 2)
        val c = makeIssue("c", IssueCategory.HARMONY, IssueSeverity.WARNING, measureNumber = 3)
        val crit = makeIssue("crit", IssueCategory.HARMONY, IssueSeverity.CRITICAL, measureNumber = 10)

        val scores = mapOf(
            "a" to Double.NaN,                // treated as 0.0
            "b" to Double.POSITIVE_INFINITY,  // treated as 0.0
            "c" to 75.0,                      // highest WARNING impact
            "crit" to 1.0                     // CRITICAL always outranks WARNING regardless of impact
        )

        val top2 = applyCategoryTopN(
            issues = listOf(a, b, c, crit),
            maxPerCategory = 2,
            impactScoreProvider = { scores[it.id] ?: 0.0 }
        )
        // Selected: crit (CRITICAL) + c (75.0); returned chronologically: c (m.3), crit (m.10)
        assertEquals(listOf("c", "crit"), top2.map { it.id })

        // With maxPerCategory = 3, tie between a (0.0, m.1) and b (0.0, m.2) selects a first
        val top3 = applyCategoryTopN(
            issues = listOf(b, a, c, crit),
            maxPerCategory = 3,
            impactScoreProvider = { scores[it.id] ?: 0.0 }
        )
        assertEquals(listOf("a", "c", "crit"), top3.map { it.id })
    }
}
