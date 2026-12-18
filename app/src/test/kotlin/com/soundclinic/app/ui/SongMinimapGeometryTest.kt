package com.soundclinic.app.ui

import com.soundclinic.app.ui.components.SongMinimapGeometry
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongMinimapGeometryTest {

    private fun issueAt(
        id: String,
        measureNumber: Int,
        severity: IssueSeverity
    ): ClinicIssue = ClinicIssue(
        id = id,
        category = IssueCategory.HARMONY,
        type = IssueType.HARMONY_FLAT,
        severity = severity,
        measureNumber = measureNumber,
        beatInMeasure = 0.0,
        scoreStartSec = measureNumber * 2.0,
        scoreEndSec = measureNumber * 2.0 + 1.0,
        audioStartSec = measureNumber * 2.0,
        audioEndSec = measureNumber * 2.0 + 1.0,
        deviationCents = -25.0,
        attributedParts = listOf("Lead"),
        attributionConfidence = AttributionConfidence.HIGH,
        titleJa = "テスト指摘",
        detailJa = "詳細",
        adviceJa = "助言"
    )

    @Test
    fun `buildBuckets handles zero issues and preserves contiguous 1-to-N measure coverage`() {
        val buckets = SongMinimapGeometry.buildBuckets(
            totalMeasures = 12,
            issues = emptyList(),
            maxBuckets = 96
        )
        assertEquals(12, buckets.size)
        assertEquals(1, buckets.first().startMeasure)
        assertEquals(12, buckets.last().endMeasure)
        assertTrue(buckets.all { it.criticalCount == 0 && it.warningCount == 0 })
        for (i in 0 until buckets.size - 1) {
            assertEquals(buckets[i].endMeasure + 1, buckets[i + 1].startMeasure)
        }

        assertTrue(SongMinimapGeometry.buildBuckets(0, emptyList()).isEmpty())
        assertTrue(SongMinimapGeometry.buildBuckets(-5, emptyList()).isEmpty())
        assertTrue(SongMinimapGeometry.buildBuckets(10, emptyList(), maxBuckets = 0).isEmpty())
        assertTrue(SongMinimapGeometry.buildBuckets(10, emptyList(), maxBuckets = -1).isEmpty())
    }

    @Test
    fun `buildBuckets aggregates 201 measures into maxBuckets preserving exact critical and warning totals`() {
        val issues = listOf(
            issueAt("c1", measureNumber = 1, severity = IssueSeverity.CRITICAL),
            issueAt("w1", measureNumber = 1, severity = IssueSeverity.WARNING),
            issueAt("c2", measureNumber = 2, severity = IssueSeverity.CRITICAL),
            issueAt("w2", measureNumber = 53, severity = IssueSeverity.WARNING),
            issueAt("c3", measureNumber = 201, severity = IssueSeverity.CRITICAL),
            // Out-of-range issue beyond totalMeasures must be ignored safely
            issueAt("oob202", measureNumber = 202, severity = IssueSeverity.WARNING)
        )

        val buckets = SongMinimapGeometry.buildBuckets(
            totalMeasures = 201,
            issues = issues,
            maxBuckets = 96
        )

        assertEquals(96, buckets.size)
        assertEquals(1, buckets.first().startMeasure)
        assertEquals(201, buckets.last().endMeasure)
        for (i in 0 until buckets.size - 1) {
            assertEquals(buckets[i].endMeasure + 1, buckets[i + 1].startMeasure)
        }

        // Exact conservation of in-range critical and warning counts
        assertEquals(3, buckets.sumOf { it.criticalCount })
        assertEquals(2, buckets.sumOf { it.warningCount })

        // First bucket covers m.1..m.2 -> 2 critical (m.1, m.2) and 1 warning (m.1)
        assertEquals(2, buckets.first().criticalCount)
        assertEquals(1, buckets.first().warningCount)

        // Last bucket covers through m.201 -> 1 critical
        assertEquals(1, buckets.last().criticalCount)
        assertEquals(0, buckets.last().warningCount)
    }

    @Test
    fun `tapXToMeasure guards 0px width, NaN, and invalid measure counts safely`() {
        assertNull(SongMinimapGeometry.tapXToMeasure(10f, widthPx = 0f, totalMeasures = 201))
        assertNull(SongMinimapGeometry.tapXToMeasure(10f, widthPx = -50f, totalMeasures = 201))
        assertNull(SongMinimapGeometry.tapXToMeasure(Float.NaN, widthPx = 300f, totalMeasures = 201))
        assertNull(SongMinimapGeometry.tapXToMeasure(Float.POSITIVE_INFINITY, widthPx = 300f, totalMeasures = 201))
        assertNull(SongMinimapGeometry.tapXToMeasure(Float.NEGATIVE_INFINITY, widthPx = 300f, totalMeasures = 201))
        assertNull(SongMinimapGeometry.tapXToMeasure(50f, widthPx = Float.NaN, totalMeasures = 201))
        assertNull(SongMinimapGeometry.tapXToMeasure(50f, widthPx = Float.POSITIVE_INFINITY, totalMeasures = 201))
        assertNull(SongMinimapGeometry.tapXToMeasure(50f, widthPx = 300f, totalMeasures = 0))
        assertNull(SongMinimapGeometry.tapXToMeasure(50f, widthPx = 300f, totalMeasures = -1))
    }

    @Test
    fun `tapXToMeasure maps single measure, 201 measures, and clamps out-of-bounds taps cleanly`() {
        assertEquals(1, SongMinimapGeometry.tapXToMeasure(0f, widthPx = 200f, totalMeasures = 1))
        assertEquals(1, SongMinimapGeometry.tapXToMeasure(150f, widthPx = 200f, totalMeasures = 1))

        val width = 400f
        // Left boundary & negative overshoot clamp to measure 1
        assertEquals(1, SongMinimapGeometry.tapXToMeasure(0f, widthPx = width, totalMeasures = 201))
        assertEquals(1, SongMinimapGeometry.tapXToMeasure(-30f, widthPx = width, totalMeasures = 201))

        // Midpoint of 201 measures hits measure 101
        assertEquals(101, SongMinimapGeometry.tapXToMeasure(width * 0.5f, widthPx = width, totalMeasures = 201))

        // Right boundary & positive overshoot clamp to measure 201
        assertEquals(201, SongMinimapGeometry.tapXToMeasure(width, widthPx = width, totalMeasures = 201))
        assertEquals(201, SongMinimapGeometry.tapXToMeasure(width + 100f, widthPx = width, totalMeasures = 201))

        // Round-trip consistency with measureToFraction across every measure 1..201
        for (m in 1..201) {
            val frac = SongMinimapGeometry.measureToFraction(m, 201)
            val mapped = SongMinimapGeometry.tapXToMeasure(frac * width, widthPx = width, totalMeasures = 201)
            assertEquals("Round-trip mismatch at measure $m", m, mapped)
        }
    }
}
