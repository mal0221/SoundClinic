package com.soundclinic.app.ui

import com.soundclinic.app.ui.components.MacroFeedbackGenerator
import com.soundclinic.app.ui.components.MacroFeedbackSummary
import com.soundclinic.app.ui.components.RawIssueMetric
import com.soundclinic.app.ui.components.RawMeasureMetric
import com.soundclinic.model.AnalysisMode
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MeasureDiagnostic
import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.ScorePart
import com.soundclinic.model.TimeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroFeedbackGeneratorTest {

    private fun issue(
        id: String,
        category: IssueCategory,
        type: IssueType,
        severity: IssueSeverity,
        measureNumber: Int,
        deviationCents: Double? = null,
        deviationMs: Double? = null,
        localBpm: Double? = null,
        expectedBpm: Double? = null,
        attributedParts: List<String> = emptyList(),
        confidence: AttributionConfidence = if (attributedParts.isEmpty()) {
            AttributionConfidence.ENSEMBLE
        } else {
            AttributionConfidence.HIGH
        },
        isMixedHighLow: Boolean = false
    ): ClinicIssue = ClinicIssue(
        id = id,
        category = category,
        type = type,
        severity = severity,
        measureNumber = measureNumber,
        beatInMeasure = 0.0,
        scoreStartSec = (measureNumber - 1) * 1.5,
        scoreEndSec = measureNumber * 1.5,
        audioStartSec = (measureNumber - 1) * 1.5,
        audioEndSec = measureNumber * 1.5,
        deviationCents = deviationCents,
        deviationMs = deviationMs,
        localBpm = localBpm,
        expectedBpm = expectedBpm,
        attributedParts = attributedParts,
        attributionConfidence = confidence,
        titleJa = "指摘 $id",
        detailJa = "詳細 $id",
        adviceJa = "助言 $id",
        isMixedHighLow = isMixedHighLow
    )

    private fun report(
        mode: AnalysisMode = AnalysisMode.SCORE_GUIDED,
        totalMeasures: Int,
        issues: List<ClinicIssue>,
        diagnostics: List<MeasureDiagnostic>,
        overallPitchDriftCents: Double? = 0.0,
        averageBpm: Double? = 120.0,
        expectedBpm: Double? = 120.0
    ): AnalysisReport = AnalysisReport(
        id = "macro-test-1",
        mode = mode,
        scoreTitle = "Macro Review Test Song",
        audioFileName = "take.wav",
        analysisDurationMs = 900L,
        alignmentConfidence = 0.90f,
        overallPitchDriftCents = overallPitchDriftCents,
        averageBpm = averageBpm,
        expectedBpm = expectedBpm,
        totalMeasures = totalMeasures,
        issues = issues,
        measureDiagnostics = diagnostics,
        alignmentCurve = emptyList(),
        pageLayouts = emptyList()
    )

    private fun assertNoForbiddenTerminology(summary: MacroFeedbackSummary) {
        val allStrings = buildList {
            add(summary.headlineJa)
            add(summary.overallVerdictJa)
            add(summary.pitchInsight.tendencyBadgeJa)
            add(summary.pitchInsight.narrativeJa)
            summary.pitchInsight.vulnerablePartsJa?.let { add(it) }
            summary.pitchInsight.hotspotZones.forEach {
                add(it.labelJa)
                add(it.dominantPatternJa)
            }
            add(summary.rhythmInsight.tendencyBadgeJa)
            add(summary.rhythmInsight.narrativeJa)
            summary.rhythmInsight.vulnerablePartsJa?.let { add(it) }
            summary.rhythmInsight.hotspotZones.forEach {
                add(it.labelJa)
                add(it.dominantPatternJa)
            }
            summary.phaseProfiles.forEach {
                add(it.phaseNameJa)
                add(it.measureRangeLabel)
                add(it.pitchStatusJa)
                add(it.rhythmStatusJa)
            }
            addAll(summary.strengthsJa)
            addAll(summary.actionPlanJa)
        }
        for (text in allStrings) {
            assertFalse("Forbidden 'm.0' token found in: $text", text.contains("m.0"))
            assertFalse("Forbidden '区間' token found in: $text", text.contains("区間"))
        }
    }

    @Test
    fun multiZonePitchAndRhythmClustering_detectsMidMixedSecondHalfFlatAndFinalThirdRushing() {
        val totalMeasures = 90
        val parts = listOf(
            ScorePart("P1", "Lead", "Lead"),
            ScorePart("P2", "3rd", "3rd"),
            ScorePart("P3", "Bass", "Bass")
        )
        val score = ScoreDocument(
            title = "Multi-Zone Choir Piece",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = (1..totalMeasures).map { m ->
                MeasureInfo(
                    number = m,
                    startSec = (m - 1) * 1.5,
                    durationSec = 1.5,
                    timeSignature = TimeSignature(4, 4),
                    tempoBpm = 120.0
                )
            },
            notes = emptyList(),
            totalDurationSec = totalMeasures * 1.5
        )

        // Diagnostics: 1st half stable around +2c, 2nd half drops to -24c; final third rushes to 132 BPM (+10%)
        val diagnostics = (1..totalMeasures).map { m ->
            val drift = if (m <= 45) 2.0 else -24.0
            val bpm = if (m >= 65) 132.0 else 120.0
            MeasureDiagnostic(measureNumber = m, pitchDriftCents = drift, localBpm = bpm)
        }

        // Issues:
        // - Middle third (35..44): mixed high/low harmony issues (attributed to 3rd / Bass) -> top pitch hotspot
        // - Final third (66..76): rushing rhythm issues (+10% BPM) -> top rhythm hotspot
        // - Measures 1..34 remain completely clean -> genuine strength!
        val issues = listOf(
            issue("h1", IssueCategory.HARMONY, IssueType.HARMONY_UNISON_SPREAD, IssueSeverity.CRITICAL, 36, deviationCents = -30.0, attributedParts = listOf("3rd"), isMixedHighLow = true),
            issue("h2", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.CRITICAL, 38, deviationCents = -38.0, attributedParts = listOf("Bass"), isMixedHighLow = true),
            issue("h3", IssueCategory.HARMONY, IssueType.HARMONY_SHARP, IssueSeverity.WARNING, 40, deviationCents = 28.0, attributedParts = listOf("3rd"), isMixedHighLow = true),
            issue("h4", IssueCategory.HARMONY, IssueType.HARMONY_UNISON_SPREAD, IssueSeverity.CRITICAL, 42, deviationCents = -34.0, attributedParts = listOf("3rd", "Bass"), isMixedHighLow = true),
            issue("r1", IssueCategory.RHYTHM, IssueType.RHYTHM_RUSHING, IssueSeverity.CRITICAL, 68, localBpm = 134.0, expectedBpm = 120.0),
            issue("r2", IssueCategory.RHYTHM, IssueType.RHYTHM_RUSHING, IssueSeverity.CRITICAL, 71, localBpm = 132.0, expectedBpm = 120.0),
            issue("r3", IssueCategory.RHYTHM, IssueType.RHYTHM_RUSHING, IssueSeverity.WARNING, 74, localBpm = 130.0, expectedBpm = 120.0)
        )

        val rep = report(
            totalMeasures = totalMeasures,
            issues = issues,
            diagnostics = diagnostics,
            overallPitchDriftCents = -11.0,
            averageBpm = 123.0,
            expectedBpm = 120.0
        )

        val summary = MacroFeedbackGenerator.generate(rep, score)
        assertNoForbiddenTerminology(summary)

        // Exact 3-phase coverage: 1..30, 31..60, 61..90
        assertEquals(3, summary.phaseProfiles.size)
        assertEquals("序盤", summary.phaseProfiles[0].phaseNameJa)
        assertEquals("1〜30小節", summary.phaseProfiles[0].measureRangeLabel)
        assertFalse(summary.phaseProfiles[0].pitchHasConcern)
        assertFalse(summary.phaseProfiles[0].rhythmHasConcern)
        assertEquals("安定", summary.phaseProfiles[0].pitchStatusJa)
        assertEquals("安定", summary.phaseProfiles[0].rhythmStatusJa)

        assertEquals("中盤", summary.phaseProfiles[1].phaseNameJa)
        assertEquals("31〜60小節", summary.phaseProfiles[1].measureRangeLabel)
        assertTrue(summary.phaseProfiles[1].pitchHasConcern)
        assertTrue("Expected mixed pitch status in 中盤, got ${summary.phaseProfiles[1].pitchStatusJa}", summary.phaseProfiles[1].pitchStatusJa.contains("高低混在"))

        assertEquals("終盤", summary.phaseProfiles[2].phaseNameJa)
        assertEquals("61〜90小節", summary.phaseProfiles[2].measureRangeLabel)
        assertTrue(summary.phaseProfiles[2].rhythmHasConcern)
        assertEquals("走り傾向", summary.phaseProfiles[2].rhythmStatusJa)

        // Pitch insight: mixed hotspot in 中盤 + 2nd-half gradual sag + vulnerable parts 3rd・Bass
        assertTrue(summary.pitchInsight.hasConcern)
        assertEquals("高低混在傾向", summary.pitchInsight.tendencyBadgeJa)
        assertEquals(1, summary.pitchInsight.hotspotZones.size)
        val pitchZone = summary.pitchInsight.hotspotZones.first()
        assertEquals(36, pitchZone.startMeasure)
        assertEquals(42, pitchZone.endMeasure)
        assertEquals("中盤（36〜42小節）", pitchZone.labelJa)
        assertEquals("高低混在", pitchZone.dominantPatternJa)
        assertEquals(4, pitchZone.issueCount)
        assertEquals(3, pitchZone.criticalCount)
        assertTrue("Expected 2nd-half pitch drop narrative, got: ${summary.pitchInsight.narrativeJa}", summary.pitchInsight.narrativeJa.contains("後半にかけてピッチが徐々に下がる傾向"))
        assertNotNull(summary.pitchInsight.vulnerablePartsJa)
        assertTrue(summary.pitchInsight.vulnerablePartsJa!!.contains("3rd"))
        assertTrue(summary.pitchInsight.vulnerablePartsJa!!.contains("Bass"))

        // Rhythm insight: rushing hotspot in 終盤 with +10% BPM + no part attribution (all ENSEMBLE)
        assertTrue(summary.rhythmInsight.hasConcern)
        assertEquals("走り傾向", summary.rhythmInsight.tendencyBadgeJa)
        assertEquals(1, summary.rhythmInsight.hotspotZones.size)
        val rhythmZone = summary.rhythmInsight.hotspotZones.first()
        assertEquals(68, rhythmZone.startMeasure)
        assertEquals(74, rhythmZone.endMeasure)
        assertEquals("終盤（68〜74小節）", rhythmZone.labelJa)
        assertTrue("Expected rushing % in pattern, got: ${rhythmZone.dominantPatternJa}", rhythmZone.dominantPatternJa.contains("テンポ走り（+"))
        assertNull(summary.rhythmInsight.vulnerablePartsJa)

        // Strengths should include the long clean stretch (1..35小節) and stable pitch/tempo
        assertTrue("Expected clean stretch strength, got: ${summary.strengthsJa}", summary.strengthsJa.any { it.contains("1〜35小節") })
        assertTrue("Expected at least 2 concrete action plan items", summary.actionPlanJa.size in 2..3)
        assertTrue(summary.actionPlanJa.any { it.contains("36〜42小節") })
        assertTrue(summary.actionPlanJa.any { it.contains("68〜74小節") })
        assertTrue(summary.headlineJa.contains("36〜42小節") && summary.headlineJa.contains("68〜74小節"))
    }

    @Test
    fun rehearsalMarkScore_labelsHotspotZonesWithRehearsalMarks() {
        val score = ScoreDocument(
            title = "Marked Choir Song",
            format = ScoreFormat.MUSIC_XML,
            parts = listOf(ScorePart("P1", "Lead", "Lead")),
            measures = (1..24).map { m ->
                MeasureInfo(
                    number = m,
                    startSec = (m - 1) * 2.0,
                    durationSec = 2.0,
                    timeSignature = TimeSignature(4, 4),
                    tempoBpm = 120.0,
                    rehearsalMark = when (m) {
                        1 -> "A"
                        9 -> "B"
                        17 -> "C"
                        else -> null
                    }
                )
            },
            notes = emptyList(),
            totalDurationSec = 48.0
        )

        val issues = listOf(
            issue("b1", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.CRITICAL, 10, deviationCents = -40.0, attributedParts = listOf("Lead")),
            issue("b2", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.WARNING, 14, deviationCents = -32.0, attributedParts = listOf("Lead"))
        )
        val rep = report(totalMeasures = 24, issues = issues, diagnostics = emptyList(), overallPitchDriftCents = -8.0)

        val summary = MacroFeedbackGenerator.generate(rep, score)
        assertNoForbiddenTerminology(summary)
        assertEquals(1, summary.pitchInsight.hotspotZones.size)
        assertEquals("[B] 10〜14小節", summary.pitchInsight.hotspotZones.first().labelJa)
        assertTrue(
            "Expected semitone flat description, got: ${summary.pitchInsight.hotspotZones.first().dominantPatternJa}",
            summary.pitchInsight.hotspotZones.first().dominantPatternJa.contains("音程低め（半音約0.4個分 ↓）")
        )
    }

    @Test
    fun perfectZeroIssueRecording_emitsPositiveVerdictZeroConcernsAndValidStrengths() {
        val diagnostics = (1..36).map { m ->
            MeasureDiagnostic(measureNumber = m, pitchDriftCents = 1.5, localBpm = 120.0)
        }
        val cleanReport = report(
            totalMeasures = 36,
            issues = emptyList(),
            diagnostics = diagnostics,
            overallPitchDriftCents = 1.5,
            averageBpm = 120.0,
            expectedBpm = 120.0
        )

        val summary = MacroFeedbackGenerator.generate(cleanReport, score = null)
        assertNoForbiddenTerminology(summary)

        assertFalse(summary.pitchInsight.hasConcern)
        assertFalse(summary.rhythmInsight.hasConcern)
        assertEquals("安定", summary.pitchInsight.tendencyBadgeJa)
        assertEquals("安定", summary.rhythmInsight.tendencyBadgeJa)
        assertTrue(summary.pitchInsight.hotspotZones.isEmpty())
        assertTrue(summary.rhythmInsight.hotspotZones.isEmpty())
        assertTrue(summary.phaseProfiles.all { !it.pitchHasConcern && !it.rhythmHasConcern && it.pitchStatusJa == "安定" && it.rhythmStatusJa == "安定" })
        assertTrue("Expected positive headline, got: ${summary.headlineJa}", summary.headlineJa.contains("安定"))
        assertTrue("Expected strengths for clean take", summary.strengthsJa.size >= 2)
        assertTrue("Expected maintenance action plan items", summary.actionPlanJa.size >= 2)
    }

    @Test
    fun audioOnlyMode_producesTruthfulMacroReviewWithoutFabricatedPartNames() {
        val audioOnlyIssues = listOf(
            issue("ao1", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.WARNING, 4, deviationCents = -28.0, attributedParts = listOf("GhostPart"), confidence = AttributionConfidence.LOW),
            issue("ao2", IssueCategory.RHYTHM, IssueType.RHYTHM_DRAGGING, IssueSeverity.WARNING, 10, localBpm = 104.0, expectedBpm = 120.0)
        )
        val audioOnlyReport = report(
            mode = AnalysisMode.AUDIO_ONLY,
            totalMeasures = 12,
            issues = audioOnlyIssues,
            diagnostics = listOf(
                MeasureDiagnostic(4, pitchDriftCents = -25.0, localBpm = 118.0),
                MeasureDiagnostic(10, pitchDriftCents = -10.0, localBpm = 104.0)
            ),
            overallPitchDriftCents = -16.0,
            averageBpm = 112.0,
            expectedBpm = null
        )

        val summary = MacroFeedbackGenerator.generate(audioOnlyReport, score = null)
        assertNoForbiddenTerminology(summary)

        assertNull("AUDIO_ONLY must not fabricate vulnerable part attribution", summary.pitchInsight.vulnerablePartsJa)
        assertNull("AUDIO_ONLY must not fabricate vulnerable rhythm part attribution", summary.rhythmInsight.vulnerablePartsJa)
        assertFalse("Action plan must not mention GhostPart in AUDIO_ONLY", summary.actionPlanJa.any { it.contains("GhostPart") })
        assertTrue(summary.pitchInsight.hasConcern)
        assertTrue(summary.rhythmInsight.hasConcern)
    }

    @Test
    fun extremeEdgeCases_zeroOneThreeMeasuresAndNonFiniteMetricsAreHandledSafely() {
        // 1. totalMeasures == 0, empty everything
        val zeroReport = report(
            totalMeasures = 0,
            issues = emptyList(),
            diagnostics = emptyList(),
            overallPitchDriftCents = null,
            averageBpm = null,
            expectedBpm = null
        )
        val zeroSummary = MacroFeedbackGenerator.generate(zeroReport, score = null)
        assertNoForbiddenTerminology(zeroSummary)
        assertEquals(1, zeroSummary.phaseProfiles.size)
        assertEquals("全曲", zeroSummary.phaseProfiles.first().phaseNameJa)
        assertEquals("1小節", zeroSummary.phaseProfiles.first().measureRangeLabel)

        // 2. totalMeasures == 1 and totalMeasures == 3 (< 6 -> single phase 全曲)
        val threeSummary = MacroFeedbackGenerator.generate(
            report(totalMeasures = 3, issues = emptyList(), diagnostics = emptyList()),
            score = null
        )
        assertNoForbiddenTerminology(threeSummary)
        assertEquals(1, threeSummary.phaseProfiles.size)
        assertEquals("全曲", threeSummary.phaseProfiles.first().phaseNameJa)
        assertEquals("1〜3小節", threeSummary.phaseProfiles.first().measureRangeLabel)

        // 3. Direct NaN / Infinity / unsorted diagnostics stress test via generateFromRaw
        val rawSummary = MacroFeedbackGenerator.generateFromRaw(
            mode = AnalysisMode.SCORE_GUIDED,
            reportedTotalMeasures = 12,
            issues = listOf(
                RawIssueMetric(
                    category = IssueCategory.HARMONY,
                    type = IssueType.HARMONY_FLAT,
                    severity = IssueSeverity.CRITICAL,
                    measureNumber = 8,
                    deviationCents = Double.NaN
                ),
                RawIssueMetric(
                    category = IssueCategory.RHYTHM,
                    type = IssueType.RHYTHM_RUSHING,
                    severity = IssueSeverity.WARNING,
                    measureNumber = 3,
                    deviationMs = Double.POSITIVE_INFINITY,
                    localBpm = Double.NaN,
                    expectedBpm = Double.NEGATIVE_INFINITY
                )
            ),
            measureMetrics = listOf(
                RawMeasureMetric(measureNumber = 10, pitchDriftCents = Double.NaN, localBpm = -5.0),
                RawMeasureMetric(measureNumber = 2, pitchDriftCents = Double.POSITIVE_INFINITY, localBpm = Double.POSITIVE_INFINITY),
                RawMeasureMetric(measureNumber = 5, pitchDriftCents = -20.0, localBpm = 125.0)
            ),
            overallPitchDriftCents = Double.NaN,
            averageBpm = Double.POSITIVE_INFINITY,
            expectedBpm = Double.NaN,
            score = null
        )
        assertNoForbiddenTerminology(rawSummary)
        assertEquals(3, rawSummary.phaseProfiles.size)
        assertTrue(rawSummary.headlineJa.isNotBlank())
        assertTrue(rawSummary.overallVerdictJa.isNotBlank())
        assertFalse("Must never leak NaN into Japanese text", rawSummary.overallVerdictJa.contains("NaN"))
        assertFalse("Must never leak Infinity into Japanese text", rawSummary.pitchInsight.narrativeJa.contains("Infinity"))
        assertFalse("Must never leak NaN into rhythm text", rawSummary.rhythmInsight.narrativeJa.contains("NaN"))
    }

    @Test
    fun phasePartitioningAndOverflowSafety_cover5_6_7_8_201AndIntMaxValueMeasures() {
        // 1. totalMeasures = 5 (< 6 -> single phase 全曲)
        val s5 = MacroFeedbackGenerator.generate(
            report(totalMeasures = 5, issues = emptyList(), diagnostics = emptyList()),
            score = null
        )
        assertNoForbiddenTerminology(s5)
        assertEquals(1, s5.phaseProfiles.size)
        assertEquals("全曲", s5.phaseProfiles[0].phaseNameJa)
        assertEquals(1, s5.phaseProfiles[0].startMeasure)
        assertEquals(5, s5.phaseProfiles[0].endMeasure)

        // 2. totalMeasures = 6, 7, 8, 201 -> exact contiguous non-overlapping 3-phase coverage
        for (total in listOf(6, 7, 8, 201)) {
            val summary = MacroFeedbackGenerator.generate(
                report(
                    totalMeasures = total,
                    issues = listOf(
                        issue("h-$total", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.WARNING, total / 2, deviationCents = -25.0)
                    ),
                    diagnostics = emptyList()
                ),
                score = null
            )
            assertNoForbiddenTerminology(summary)
            assertEquals("Expected 3 phases for totalMeasures=$total", 3, summary.phaseProfiles.size)
            val p0 = summary.phaseProfiles[0]
            val p1 = summary.phaseProfiles[1]
            val p2 = summary.phaseProfiles[2]
            assertEquals(1, p0.startMeasure)
            assertEquals(p0.endMeasure + 1, p1.startMeasure)
            assertEquals(p1.endMeasure + 1, p2.startMeasure)
            assertEquals(total, p2.endMeasure)
            assertTrue(p0.startMeasure <= p0.endMeasure)
            assertTrue(p1.startMeasure <= p1.endMeasure)
            assertTrue(p2.startMeasure <= p2.endMeasure)
        }

        // 3. Int.MAX_VALUE without issues and with issues (including Int.MAX_VALUE & mid-range cluster)
        val startNs = System.nanoTime()
        val maxClean = MacroFeedbackGenerator.generate(
            report(totalMeasures = Int.MAX_VALUE, issues = emptyList(), diagnostics = emptyList()),
            score = null
        )
        val maxWithIssues = MacroFeedbackGenerator.generate(
            report(
                totalMeasures = Int.MAX_VALUE,
                issues = listOf(
                    issue("mid-1", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.CRITICAL, 1_100_000_000, deviationCents = -35.0),
                    issue("mid-2", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.WARNING, 1_100_000_005, deviationCents = -30.0),
                    issue("edge-max", IssueCategory.RHYTHM, IssueType.RHYTHM_RUSHING, IssueSeverity.WARNING, Int.MAX_VALUE, localBpm = 132.0, expectedBpm = 120.0)
                ),
                diagnostics = emptyList()
            ),
            score = null
        )
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("Int.MAX_VALUE macro generation must finish in < 500ms, took ${elapsedMs}ms", elapsedMs < 500L)

        for (summary in listOf(maxClean, maxWithIssues)) {
            assertNoForbiddenTerminology(summary)
            assertEquals(3, summary.phaseProfiles.size)
            val p0 = summary.phaseProfiles[0]
            val p1 = summary.phaseProfiles[1]
            val p2 = summary.phaseProfiles[2]
            assertEquals(1, p0.startMeasure)
            assertEquals(p0.endMeasure + 1, p1.startMeasure)
            assertEquals(p1.endMeasure + 1, p2.startMeasure)
            assertEquals(Int.MAX_VALUE, p2.endMeasure)
            assertTrue(p0.startMeasure < p0.endMeasure)
            assertTrue(p1.startMeasure < p1.endMeasure)
            assertTrue(p2.startMeasure < p2.endMeasure)
            for (phase in summary.phaseProfiles) {
                assertFalse("Phase range must never contain '0小節': ${phase.measureRangeLabel}", phase.measureRangeLabel.startsWith("0小節"))
                assertFalse("Phase range must never contain negative measure: ${phase.measureRangeLabel}", phase.measureRangeLabel.contains("-"))
            }
        }

        // Verify mid-range cluster (1_100_000_000..1_100_000_005) classifies as 中盤 without Int overflow
        val midCluster = maxWithIssues.pitchInsight.hotspotZones.first()
        assertEquals(1_100_000_000, midCluster.startMeasure)
        assertEquals(1_100_000_005, midCluster.endMeasure)
        assertTrue("Expected 中盤 label for mid-range Int.MAX_VALUE cluster, got: ${midCluster.labelJa}", midCluster.labelJa.startsWith("中盤（"))

        // Also test wide cluster 1_100_000_000..1_200_000_000 via rehearsal mark-free wide span:
        // two points in the middle third verifying startM + (endM - startM) / 2 avoids (startM + endM) overflow
        val wideMidSummary = MacroFeedbackGenerator.generateFromRaw(
            mode = AnalysisMode.SCORE_GUIDED,
            reportedTotalMeasures = Int.MAX_VALUE,
            issues = listOf(
                RawIssueMetric(IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.CRITICAL, 1_100_000_000, deviationCents = -30.0),
                RawIssueMetric(IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.CRITICAL, 1_200_000_000, deviationCents = -30.0)
            ),
            measureMetrics = emptyList(),
            score = ScoreDocument(
                title = "Wide Span Score",
                format = ScoreFormat.MUSIC_XML,
                parts = listOf(ScorePart("P1", "Lead", "Lead")),
                measures = listOf(
                    MeasureInfo(1, 0.0, 2.0, TimeSignature(4, 4), 120.0),
                    MeasureInfo(Int.MAX_VALUE, 10.0, 2.0, TimeSignature(4, 4), 120.0)
                ),
                notes = emptyList(),
                totalDurationSec = 12.0
            )
        )
        assertNoForbiddenTerminology(wideMidSummary)
        assertTrue(
            "All clusters in 1.1B..1.2B must classify as 中盤, got: ${wideMidSummary.pitchInsight.hotspotZones.map { it.labelJa }}",
            wideMidSummary.pitchInsight.hotspotZones.all { it.labelJa.startsWith("中盤（") }
        )

        // Verify AUDIO_ONLY_WITH_PDF never exposes part attribution even if a score object is accidentally supplied
        val pdfOnlySummary = MacroFeedbackGenerator.generate(
            report(
                mode = AnalysisMode.AUDIO_ONLY_WITH_PDF,
                totalMeasures = 12,
                issues = listOf(
                    issue("pdf-1", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.WARNING, 4, deviationCents = -25.0, attributedParts = listOf("Lead"))
                ),
                diagnostics = emptyList()
            ),
            score = ScoreDocument(
                title = "PDF Mode",
                format = ScoreFormat.PDF,
                parts = listOf(ScorePart("P1", "Lead", "Lead")),
                measures = emptyList(),
                notes = emptyList(),
                totalDurationSec = 12.0
            )
        )
        assertNull(pdfOnlySummary.pitchInsight.vulnerablePartsJa)
    }
}
