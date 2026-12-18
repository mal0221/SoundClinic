package com.soundclinic.app.ui

import com.soundclinic.app.ui.components.AnalyticsChartGeometry
import com.soundclinic.app.ui.components.ChartPlotBounds
import com.soundclinic.app.ui.components.PartHealthAggregator
import com.soundclinic.app.ui.components.RehearsalScoreCalculator
import com.soundclinic.app.ui.components.ScoreCanvasGeometry
import com.soundclinic.app.ui.components.SectionHotspotRanker
import com.soundclinic.app.ui.state.extractOrderedPartFilterNames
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

class AnalyticsChartsAndScoreTest {

    private fun sevenPartScore(): ScoreDocument {
        val parts = listOf(
            ScorePart(id = "P1", name = "Lead", shortName = "Lead", clef = "G"),
            ScorePart(id = "P2", name = "1st-1", shortName = "1st-1", clef = "G"),
            ScorePart(id = "P3", name = "1st-2", shortName = "1st-2", clef = "G"),
            ScorePart(id = "P4", name = "2nd", shortName = "2nd", clef = "G"),
            ScorePart(id = "P5", name = "3rd-1", shortName = "3rd-1", clef = "G8vb", octaveShift = -1),
            ScorePart(id = "P6", name = "3rd-2", shortName = "3rd-2", clef = "G8vb", octaveShift = -1),
            ScorePart(id = "P7", name = "Bass", shortName = "Bass", clef = "F")
        )
        val measures = (1..8).map { num ->
            MeasureInfo(
                number = num,
                startSec = (num - 1) * 1.5,
                durationSec = 1.5,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = 160.0,
                rehearsalMark = when (num) {
                    1 -> "Intro"
                    5 -> "1A"
                    else -> null
                }
            )
        }
        return ScoreDocument(
            title = "Seven-Part A Cappella",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = emptyList(),
            totalDurationSec = 12.0
        )
    }

    private fun issue(
        id: String,
        category: IssueCategory = IssueCategory.HARMONY,
        type: IssueType = IssueType.HARMONY_FLAT,
        severity: IssueSeverity = IssueSeverity.WARNING,
        measureNumber: Int = 1,
        beatInMeasure: Double = 0.0,
        attributedParts: List<String> = emptyList(),
        confidence: AttributionConfidence = if (attributedParts.isEmpty()) {
            AttributionConfidence.ENSEMBLE
        } else {
            AttributionConfidence.HIGH
        },
        deviationCents: Double? = null,
        deviationMs: Double? = null
    ): ClinicIssue = ClinicIssue(
        id = id,
        category = category,
        type = type,
        severity = severity,
        measureNumber = measureNumber,
        beatInMeasure = beatInMeasure,
        scoreStartSec = (measureNumber - 1) * 1.5,
        scoreEndSec = (measureNumber - 1) * 1.5 + 0.75,
        audioStartSec = (measureNumber - 1) * 1.5,
        audioEndSec = (measureNumber - 1) * 1.5 + 0.75,
        deviationCents = deviationCents,
        deviationMs = deviationMs,
        attributedParts = attributedParts,
        attributionConfidence = confidence,
        titleJa = "指摘 $id",
        detailJa = "詳細",
        adviceJa = "助言"
    )

    private fun report(
        totalMeasures: Int,
        issues: List<ClinicIssue>,
        diagnostics: List<MeasureDiagnostic>,
        overallPitchDriftCents: Double? = 0.0,
        averageBpm: Double? = 185.0,
        expectedBpm: Double? = 185.0,
        alignmentConfidence: Float = 0.92f
    ): AnalysisReport = AnalysisReport(
        id = "rep-1",
        mode = AnalysisMode.SCORE_GUIDED,
        scoreTitle = "Test Song",
        audioFileName = "take1.wav",
        analysisDurationMs = 1200L,
        alignmentConfidence = alignmentConfidence,
        overallPitchDriftCents = overallPitchDriftCents,
        averageBpm = averageBpm,
        expectedBpm = expectedBpm,
        totalMeasures = totalMeasures,
        issues = issues,
        measureDiagnostics = diagnostics,
        alignmentCurve = emptyList(),
        pageLayouts = emptyList()
    )

    // --- 1. RehearsalScoreCalculator tests ---

    @Test
    fun rehearsalScoreCalculator_cleanZeroIssueReportScoresNear100() {
        val cleanDiagnostics = (1..32).map { m ->
            MeasureDiagnostic(measureNumber = m, pitchDriftCents = 1.5, localBpm = 185.0)
        }
        val cleanReport = report(
            totalMeasures = 32,
            issues = emptyList(),
            diagnostics = cleanDiagnostics,
            overallPitchDriftCents = 1.5,
            averageBpm = 185.0,
            expectedBpm = 185.0,
            alignmentConfidence = 0.96f
        )

        val score = RehearsalScoreCalculator.compute(cleanReport)
        assertTrue("Expected clean score >= 92, was ${score.overallScore}", score.overallScore >= 92)
        assertEquals(100, score.overallScore)
        assertEquals(100, score.pitchScore)
        assertEquals(100, score.rhythmScore)
        assertEquals(100, score.ensembleScore)
        assertEquals("S", score.gradeLabel)
        assertTrue(score.summaryJa.isNotBlank())
    }

    @Test
    fun rehearsalScoreCalculator_moderate201MeasurePracticeTakeScoresEncouragingly() {
        // Simulate real 201-measure take: +3c overall drift, 184/185 BPM (plus 2 isolated DTW outliers),
        // and ~1.0 issue/measure (120 harmony + 81 rhythm, realistic mix of WARNING & CRITICAL)
        val diagnostics = (1..201).map { m ->
            val bpm = when (m) {
                51, 137 -> 275.0 // isolated outlier bars must not tank rhythmScore
                else -> 184.0 + ((m % 5) - 2) * 0.8
            }
            val drift = 3.0 + ((m % 7) - 3) * 1.2
            MeasureDiagnostic(measureNumber = m, pitchDriftCents = drift, localBpm = bpm)
        }
        val issues = buildList {
            for (m in 1..201) {
                if (m % 2 == 1) {
                    add(
                        issue(
                            id = "h-$m",
                            category = IssueCategory.HARMONY,
                            type = if (m % 6 == 1) IssueType.HARMONY_CHORD_DRIFT else IssueType.HARMONY_FLAT,
                            severity = if (m % 5 == 0) IssueSeverity.CRITICAL else IssueSeverity.WARNING,
                            measureNumber = m,
                            attributedParts = if (m % 6 == 1) emptyList() else listOf("Lead"),
                            deviationCents = -22.0
                        )
                    )
                }
                if (m % 5 == 0 || m % 7 == 0) {
                    add(
                        issue(
                            id = "r-$m",
                            category = IssueCategory.RHYTHM,
                            type = if (m % 7 == 0) IssueType.RHYTHM_ENSEMBLE_SPREAD else IssueType.RHYTHM_LATE_ONSET,
                            severity = if (m % 14 == 0) IssueSeverity.CRITICAL else IssueSeverity.WARNING,
                            measureNumber = m,
                            attributedParts = if (m % 7 == 0) emptyList() else listOf("Bass"),
                            deviationMs = 58.0
                        )
                    )
                }
            }
        }
        val practiceReport = report(
            totalMeasures = 201,
            issues = issues,
            diagnostics = diagnostics,
            overallPitchDriftCents = 3.0,
            averageBpm = 184.0,
            expectedBpm = 185.0,
            alignmentConfidence = 0.86f
        )

        val score = RehearsalScoreCalculator.compute(practiceReport)
        assertTrue(
            "Expected moderate 201-measure practice score in 50..85, was ${score.overallScore} " +
                "(pitch=${score.pitchScore}, rhythm=${score.rhythmScore}, ensemble=${score.ensembleScore})",
            score.overallScore in 50..85
        )
        assertTrue(
            "Expected grade A, B, or C for moderate practice take, was ${score.gradeLabel}",
            score.gradeLabel in setOf("A", "B", "C")
        )
    }

    @Test
    fun rehearsalScoreCalculator_heavyCriticalReportScoresLow() {
        val heavyIssues = buildList {
            for (m in 1..16) {
                add(
                    issue(
                        id = "h-$m",
                        category = IssueCategory.HARMONY,
                        type = IssueType.HARMONY_CHORD_DRIFT,
                        severity = IssueSeverity.CRITICAL,
                        measureNumber = m,
                        deviationCents = -42.0
                    )
                )
                add(
                    issue(
                        id = "r-$m",
                        category = IssueCategory.RHYTHM,
                        type = IssueType.RHYTHM_RUSHING,
                        severity = IssueSeverity.CRITICAL,
                        measureNumber = m,
                        deviationMs = -95.0
                    )
                )
            }
        }
        val heavyDiagnostics = (1..16).map { m ->
            MeasureDiagnostic(
                measureNumber = m,
                pitchDriftCents = -42.0,
                localBpm = 212.0,
                worstSeverity = IssueSeverity.CRITICAL
            )
        }
        val badReport = report(
            totalMeasures = 16,
            issues = heavyIssues,
            diagnostics = heavyDiagnostics,
            overallPitchDriftCents = -42.0,
            averageBpm = 212.0,
            expectedBpm = 185.0,
            alignmentConfidence = 0.40f
        )

        val score = RehearsalScoreCalculator.compute(badReport)
        assertTrue("Expected low overall score (< 45), was ${score.overallScore}", score.overallScore < 45)
        assertTrue("Expected low overall score (< 35), was ${score.overallScore}", score.overallScore < 35)
        assertTrue("Expected low pitch score (< 35), was ${score.pitchScore}", score.pitchScore < 35)
        assertTrue("Expected low rhythm score (< 35), was ${score.rhythmScore}", score.rhythmScore < 35)
        assertTrue("Expected low ensemble score (< 35), was ${score.ensembleScore}", score.ensembleScore < 35)
        assertEquals("D", score.gradeLabel)
    }

    @Test
    fun rehearsalScoreCalculator_handlesEmptyAndNonFiniteInputsSafely() {
        val emptyReport = report(
            totalMeasures = 0,
            issues = emptyList(),
            diagnostics = emptyList(),
            overallPitchDriftCents = null,
            averageBpm = null,
            expectedBpm = null,
            alignmentConfidence = 0f
        )
        val emptyScore = RehearsalScoreCalculator.compute(emptyReport)
        assertTrue(emptyScore.overallScore in 0..100)
        assertTrue(emptyScore.pitchScore in 0..100)
        assertTrue(emptyScore.rhythmScore in 0..100)
        assertTrue(emptyScore.ensembleScore in 0..100)

        // Direct non-finite stress test (NaN / Infinity)
        val nanScore = RehearsalScoreCalculator.computeFromRaw(
            totalMeasures = 0,
            issues = emptyList(),
            measurePitchDrifts = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY),
            overallPitchDriftCents = Double.NaN,
            measureLocalBpms = listOf(Double.NaN, -10.0, Double.POSITIVE_INFINITY),
            referenceBpm = Double.NaN,
            alignmentConfidence = Float.NaN
        )
        assertTrue(nanScore.overallScore in 0..100)
        assertTrue(nanScore.pitchScore in 0..100)
        assertTrue(nanScore.rhythmScore in 0..100)
        assertTrue(nanScore.ensembleScore in 0..100)
        assertTrue(nanScore.gradeLabel.isNotBlank())
    }

    // --- 2. AnalyticsChartGeometry tests ---

    @Test
    fun analyticsChartGeometry_tapXToMeasureCoversEmptySingle201AndNaN() {
        val bounds = ChartPlotBounds(left = 50f, top = 20f, right = 450f, bottom = 180f)

        // Empty diagnostics -> null
        assertNull(AnalyticsChartGeometry.tapXToMeasure(100f, emptyList(), bounds))

        // Non-finite taps -> null
        val measures201 = (1..201).toList()
        assertNull(AnalyticsChartGeometry.tapXToMeasure(Float.NaN, measures201, bounds))
        assertNull(AnalyticsChartGeometry.tapXToMeasure(Float.POSITIVE_INFINITY, measures201, bounds))
        assertNull(AnalyticsChartGeometry.tapXToMeasure(Float.NEGATIVE_INFINITY, measures201, bounds))

        // Zero-width bounds -> null
        val zeroBounds = ChartPlotBounds(left = 50f, top = 20f, right = 50f, bottom = 180f)
        assertNull(AnalyticsChartGeometry.tapXToMeasure(50f, measures201, zeroBounds))

        // Single measure -> always maps to that single measure
        assertEquals(7, AnalyticsChartGeometry.tapXToMeasure(50f, listOf(7), bounds))
        assertEquals(7, AnalyticsChartGeometry.tapXToMeasure(250f, listOf(7), bounds))
        assertEquals(7, AnalyticsChartGeometry.tapXToMeasure(450f, listOf(7), bounds))

        // 201 measures (m.001..m.201) across 400px plot width
        assertEquals(1, AnalyticsChartGeometry.tapXToMeasure(50f, measures201, bounds))
        assertEquals(1, AnalyticsChartGeometry.tapXToMeasure(0f, measures201, bounds)) // clamped left
        assertEquals(101, AnalyticsChartGeometry.tapXToMeasure(250f, measures201, bounds)) // exact midpoint
        assertEquals(201, AnalyticsChartGeometry.tapXToMeasure(450f, measures201, bounds))
        assertEquals(201, AnalyticsChartGeometry.tapXToMeasure(600f, measures201, bounds)) // clamped right

        // Quarter point (50 + 100 = 150px) -> 1 + 0.25 * 200 = 51
        assertEquals(51, AnalyticsChartGeometry.tapXToMeasure(150f, measures201, bounds))
    }

    @Test
    fun analyticsChartGeometry_axisRangesHandleNormalAndNonFiniteData() {
        val (pMin, pMax) = AnalyticsChartGeometry.pitchYRange(listOf(-12.0, 28.0, Double.NaN))
        assertTrue(pMin < -25.0 && pMax > 25.0)
        assertEquals(-pMin, pMax, 0.001)

        val (tMin, tMax) = AnalyticsChartGeometry.tempoYRange(listOf(180.0, 196.0, Double.NaN), 185.0)
        assertTrue(tMin < 177.0 && tMax > 196.0)

        // Extreme BPM outliers must remain cleanly clamped to [refBpm * 0.84, refBpm * 1.16]
        val refBpm = 185.0
        val (clampedMin, clampedMax) = AnalyticsChartGeometry.tempoYRange(
            localBpms = listOf(85.0, 185.0, 310.0),
            referenceBpm = refBpm
        )
        assertTrue("clampedMin ($clampedMin) must be >= ${refBpm * 0.84}", clampedMin >= refBpm * 0.84 - 1e-6)
        assertTrue("clampedMax ($clampedMax) must be <= ${refBpm * 1.16}", clampedMax <= refBpm * 1.16 + 1e-6)
    }

    @Test
    fun analyticsChartGeometry_smoothBpmSeriesSuppressesSingleMeasureOutliers() {
        val raw = listOf(
            1 to 185.0,
            2 to 186.0,
            3 to 290.0, // single-measure outlier spike
            4 to 184.0,
            5 to Double.NaN, // non-finite dropped
            6 to 185.0
        )
        val smoothed = AnalyticsChartGeometry.smoothBpmSeries(raw)
        assertEquals(listOf(1, 2, 3, 4, 6), smoothed.map { it.first })
        assertEquals(185.0, smoothed[0].second, 1e-6)
        assertEquals(186.0, smoothed[1].second, 1e-6)
        // Measure 3 spike replaced by 3-measure median(186.0, 290.0, 184.0) = 186.0
        assertEquals(186.0, smoothed[2].second, 1e-6)
        assertEquals(185.0, smoothed[3].second, 1e-6)
        assertEquals(185.0, smoothed[4].second, 1e-6)
    }

    // --- 3. ScoreCanvasGeometry part-targeted lookup & top-rail tag consolidation ---

    @Test
    fun scoreCanvasGeometry_partTargetedRowLookupTargetsOnlyAttributedStaves() {
        val score = sevenPartScore()
        val layout = ScoreCanvasGeometry.computeLayout(score)

        // Part-targeted issue attributed to Bass and 1st-1 (given in reverse order)
        val targetedIssue = issue(
            id = "wrong-tone",
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_WRONG_TONE,
            severity = IssueSeverity.CRITICAL,
            measureNumber = 2,
            attributedParts = listOf("Bass", "1st-1"),
            confidence = AttributionConfidence.HIGH
        )
        assertFalse(ScoreCanvasGeometry.isEnsembleWideIssue(targetedIssue))
        val targetBands = ScoreCanvasGeometry.resolveTargetStaffBands(layout, targetedIssue)
        // Resolved strictly in score order: 1st-1 before Bass, and ONLY those 2 staves
        assertEquals(listOf("1st-1", "Bass"), targetBands.map { it.partName })

        // Ensemble issue types always resolve to full-height ensemble mode (empty targetBands)
        for (ensembleType in listOf(
            IssueType.HARMONY_CHORD_DRIFT,
            IssueType.RHYTHM_RUSHING,
            IssueType.RHYTHM_DRAGGING,
            IssueType.RHYTHM_ENSEMBLE_SPREAD
        )) {
            val ensIssue = issue(
                id = "ens-${ensembleType.name}",
                category = if (ensembleType == IssueType.HARMONY_CHORD_DRIFT) {
                    IssueCategory.HARMONY
                } else {
                    IssueCategory.RHYTHM
                },
                type = ensembleType,
                severity = IssueSeverity.WARNING,
                measureNumber = 3,
                attributedParts = listOf("Bass"),
                confidence = AttributionConfidence.MEDIUM
            )
            assertTrue(ScoreCanvasGeometry.isEnsembleWideIssue(ensIssue))
            assertTrue(ScoreCanvasGeometry.resolveTargetStaffBands(layout, ensIssue).isEmpty())
        }
    }

    @Test
    fun scoreCanvasGeometry_topRailTagConsolidationProducesSingleNonOverlappingBadgePerMeasure() {
        val multiMeasureIssues = listOf(
            // Measure 4 has 3 issues: WARNING +27¢, CRITICAL 誤音, WARNING 欠音
            issue(
                id = "m4-a",
                type = IssueType.HARMONY_SHARP,
                severity = IssueSeverity.WARNING,
                measureNumber = 4,
                beatInMeasure = 0.0,
                deviationCents = 27.0,
                attributedParts = listOf("3rd-1")
            ),
            issue(
                id = "m4-b",
                type = IssueType.HARMONY_WRONG_TONE,
                severity = IssueSeverity.CRITICAL,
                measureNumber = 4,
                beatInMeasure = 1.0,
                attributedParts = listOf("Bass")
            ),
            issue(
                id = "m4-c",
                type = IssueType.HARMONY_MISSING_TONE,
                severity = IssueSeverity.WARNING,
                measureNumber = 4,
                beatInMeasure = 2.0,
                attributedParts = listOf("2nd")
            ),
            // Measure 6 has 1 issue
            issue(
                id = "m6-a",
                type = IssueType.HARMONY_FLAT,
                severity = IssueSeverity.WARNING,
                measureNumber = 6,
                beatInMeasure = 0.5,
                deviationCents = -22.0,
                attributedParts = listOf("Lead")
            )
        )

        val tags = ScoreCanvasGeometry.buildTopRailTags(multiMeasureIssues)
        // Strictly 1 tag per measure (2 distinct measures -> 2 tags total, zero collisions)
        assertEquals(2, tags.size)

        val tagM4 = tags[4]
        assertNotNull(tagM4)
        assertEquals("m4-b", tagM4!!.primaryIssue.id)
        assertEquals(IssueSeverity.CRITICAL, tagM4.severity)
        assertEquals("誤音", tagM4.primaryLabel)
        assertEquals(2, tagM4.extraCount)
        assertEquals("誤音 +2", tagM4.displayLabel)

        val tagM6 = tags[6]
        assertNotNull(tagM6)
        assertEquals("-22¢", tagM6!!.displayLabel)
        assertEquals(0, tagM6.extraCount)
        assertEquals(IssueSeverity.WARNING, tagM6.severity)
    }

    // --- 4. Score-ordered part filter chips & PartHealthAggregator ---

    @Test
    fun partFilterOrdering_matchesScoreDocumentPartsOrderLeadToBass() {
        val score = sevenPartScore()
        // Issues appear in scrambled order starting with 3rd-1, 3rd-2, Bass (never Lead first!)
        val scrambledIssues = listOf(
            issue(id = "i1", measureNumber = 1, attributedParts = listOf("3rd-1")),
            issue(id = "i2", measureNumber = 2, attributedParts = listOf("3rd-2")),
            issue(id = "i3", measureNumber = 3, attributedParts = listOf("Bass")),
            issue(id = "i4", measureNumber = 5, attributedParts = listOf("Lead"))
        )

        val ordered = extractOrderedPartFilterNames(scrambledIssues, score.parts)
        assertEquals(
            listOf("Lead", "1st-1", "1st-2", "2nd", "3rd-1", "3rd-2", "Bass"),
            ordered
        )

        // Fallback when scoreDocument == null (empty scoreParts) preserves distinct attributedParts
        val fallback = extractOrderedPartFilterNames(scrambledIssues, emptyList())
        assertEquals(listOf("3rd-1", "3rd-2", "Bass", "Lead"), fallback)

        // PartHealthAggregator preserves exact score order + appends 全体アンサンブル
        val withEnsemble = scrambledIssues + issue(
            id = "i-ens",
            category = IssueCategory.RHYTHM,
            type = IssueType.RHYTHM_RUSHING,
            severity = IssueSeverity.CRITICAL,
            measureNumber = 6,
            attributedParts = emptyList()
        )
        val rows = PartHealthAggregator.buildRows(withEnsemble, score.parts)
        assertEquals(
            listOf("Lead", "1st-1", "1st-2", "2nd", "3rd-1", "3rd-2", "Bass", PartHealthAggregator.ENSEMBLE_LABEL_JA),
            rows.map { it.displayLabel }
        )
        assertEquals(1, rows.first { it.partName == "Lead" }.harmonyCount)
        assertEquals(0, rows.first { it.partName == "1st-1" }.totalCount)
        val ensRow = rows.last()
        assertNull(ensRow.partName)
        assertEquals(1, ensRow.rhythmCount)
        assertEquals(1, ensRow.criticalCount)
    }

    // --- 5. SectionHotspotRanker (優先練習箇所 Top 5) tests ---

    @Test
    fun sectionHotspotRanker_ranksRehearsalSectionsByPriorityAndCapsAtMaxCount() {
        val parts = listOf(
            ScorePart(id = "P1", name = "Lead", shortName = "Lead", clef = "G"),
            ScorePart(id = "P2", name = "3rd-1", shortName = "3rd-1", clef = "G8vb", octaveShift = -1),
            ScorePart(id = "P3", name = "3rd-2", shortName = "3rd-2", clef = "G8vb", octaveShift = -1),
            ScorePart(id = "P4", name = "Bass", shortName = "Bass", clef = "F")
        )
        // 7 sections: Intro (1..8), 1A (9..16), 1B (17..24), 1C (25..28 short dense),
        // 1D (29..36 zero issues), 2A (37..44), 2B (45..52), Outro (53..60)
        val marks = mapOf(
            9 to "1A",
            17 to "1B",
            25 to "1C",
            29 to "1D",
            37 to "2A",
            45 to "2B",
            53 to "Outro"
        )
        val measures = (1..60).map { num ->
            MeasureInfo(
                number = num,
                startSec = (num - 1) * 1.5,
                durationSec = 1.5,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = 140.0,
                rehearsalMark = marks[num]
            )
        }
        val score = ScoreDocument(
            title = "Multi-Section Choral Piece",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = emptyList(),
            totalDurationSec = 90.0
        )

        val issues = listOf(
            // 1C (4 measures, dense): 3 CRITICAL + 1 WARNING harmony on 3rd-1 / 3rd-2 -> top rank!
            issue("c1", IssueCategory.HARMONY, IssueType.HARMONY_WRONG_TONE, IssueSeverity.CRITICAL, 25, attributedParts = listOf("3rd-1")),
            issue("c2", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.CRITICAL, 26, attributedParts = listOf("3rd-2")),
            issue("c3", IssueCategory.HARMONY, IssueType.HARMONY_WRONG_TONE, IssueSeverity.CRITICAL, 27, attributedParts = listOf("3rd-1", "3rd-2")),
            issue("c4", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.WARNING, 28, attributedParts = listOf("3rd-1")),
            // 1B (8 measures): 2 CRITICAL + 1 WARNING rhythm (spread + rushing)
            issue("b1", IssueCategory.RHYTHM, IssueType.RHYTHM_ENSEMBLE_SPREAD, IssueSeverity.CRITICAL, 18),
            issue("b2", IssueCategory.RHYTHM, IssueType.RHYTHM_RUSHING, IssueSeverity.CRITICAL, 20),
            issue("b3", IssueCategory.RHYTHM, IssueType.RHYTHM_ENSEMBLE_SPREAD, IssueSeverity.WARNING, 22),
            // 2A (8 measures): 2 CRITICAL harmony
            issue("a2-1", IssueCategory.HARMONY, IssueType.HARMONY_CHORD_DRIFT, IssueSeverity.CRITICAL, 38),
            issue("a2-2", IssueCategory.HARMONY, IssueType.HARMONY_CHORD_DRIFT, IssueSeverity.CRITICAL, 40),
            // 1A (8 measures): 1 CRITICAL + 1 WARNING
            issue("a1-1", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.CRITICAL, 10, attributedParts = listOf("Lead")),
            issue("a1-2", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.WARNING, 12, attributedParts = listOf("Lead")),
            // 2B (8 measures): 2 WARNING
            issue("b2-1", IssueCategory.RHYTHM, IssueType.RHYTHM_DRAGGING, IssueSeverity.WARNING, 46),
            issue("b2-2", IssueCategory.RHYTHM, IssueType.RHYTHM_DRAGGING, IssueSeverity.WARNING, 48),
            // Intro (8 measures): 1 WARNING
            issue("in-1", IssueCategory.HARMONY, IssueType.HARMONY_SHARP, IssueSeverity.WARNING, 3, attributedParts = listOf("Bass")),
            // Outro (8 measures): 1 WARNING
            issue("out-1", IssueCategory.RHYTHM, IssueType.RHYTHM_LATE_ONSET, IssueSeverity.WARNING, 55, attributedParts = listOf("Bass"))
        )

        val rep = report(totalMeasures = 60, issues = issues, diagnostics = emptyList())
        val hotspots = SectionHotspotRanker.rankTopHotspots(rep, score, maxCount = 5)

        // Capped at maxCount = 5 and excludes zero-issue section 1D
        assertEquals(5, hotspots.size)
        assertEquals(listOf(1, 2, 3, 4, 5), hotspots.map { it.rank })
        assertFalse(hotspots.any { it.sectionLabel == "1D" })

        // Strictly descending by priorityScore
        for (i in 1 until hotspots.size) {
            assertTrue(
                "Hotspots must be strictly ordered by priorityScore: ${hotspots[i - 1].priorityScore} >= ${hotspots[i].priorityScore}",
                hotspots[i - 1].priorityScore >= hotspots[i].priorityScore
            )
        }

        // Top hotspot is dense 1C (m.025..m.028)
        val top1 = hotspots[0]
        assertEquals("1C", top1.sectionLabel)
        assertEquals(25, top1.startMeasure)
        assertEquals(28, top1.endMeasure)
        assertEquals(4, top1.totalIssues)
        assertEquals(3, top1.criticalCount)
        assertEquals(4, top1.harmonyCount)
        assertEquals(0, top1.rhythmCount)
        assertTrue("Expected 3rd-1・3rd-2 in primaryCauseJa, got: ${top1.primaryCauseJa}", top1.primaryCauseJa.contains("3rd-1・3rd-2"))
        assertTrue("Expected pitch/wrong-tone cause, got: ${top1.primaryCauseJa}", top1.primaryCauseJa.contains("音程/誤音"))

        // Second hotspot is 1B (rhythm spread + tempo rushing)
        val top2 = hotspots[1]
        assertEquals("1B", top2.sectionLabel)
        assertEquals(0, top2.harmonyCount)
        assertEquals(3, top2.rhythmCount)
        assertEquals("アタック縦ずれ・テンポ変動", top2.primaryCauseJa)
    }

    @Test
    fun sectionHotspotRanker_fallsBackToEightMeasureChunksWhenScoreIsNullOrUnmarked() {
        val issues = listOf(
            // Chunk 2 (m.009–m.016): 2 CRITICAL -> rank 1
            issue("m10", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.CRITICAL, 10, attributedParts = listOf("Lead")),
            issue("m14", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.CRITICAL, 14, attributedParts = listOf("Lead")),
            // Chunk 1 (m.001–m.008): 1 WARNING -> rank 2
            issue("m3", IssueCategory.RHYTHM, IssueType.RHYTHM_RUSHING, IssueSeverity.WARNING, 3),
            // Chunk 3 (m.017–m.020): 1 CRITICAL -> rank 2 (higher than 1 WARNING)
            issue("m18", IssueCategory.RHYTHM, IssueType.RHYTHM_DRAGGING, IssueSeverity.CRITICAL, 18)
        )
        val rep = report(totalMeasures = 20, issues = issues, diagnostics = emptyList())

        val hotspots = SectionHotspotRanker.rankTopHotspots(rep, score = null, maxCount = 5)
        assertEquals(3, hotspots.size)
        assertEquals("m.009–m.016", hotspots[0].sectionLabel)
        assertEquals(9, hotspots[0].startMeasure)
        assertEquals(16, hotspots[0].endMeasure)
        assertEquals("m.017–m.020", hotspots[1].sectionLabel)
        assertEquals(17, hotspots[1].startMeasure)
        assertEquals(20, hotspots[1].endMeasure)
        assertEquals("m.001–m.008", hotspots[2].sectionLabel)
        assertEquals(1, hotspots[2].startMeasure)
        assertEquals(8, hotspots[2].endMeasure)

        // Strict priority ordering
        assertTrue(hotspots[0].priorityScore >= hotspots[1].priorityScore)
        assertTrue(hotspots[1].priorityScore >= hotspots[2].priorityScore)
    }

    @Test
    fun sectionHotspotRanker_returnsEmptyListForZeroIssues() {
        val cleanReport = report(totalMeasures = 16, issues = emptyList(), diagnostics = emptyList())
        assertTrue(SectionHotspotRanker.rankTopHotspots(cleanReport, sevenPartScore()).isEmpty())
        assertTrue(SectionHotspotRanker.rankTopHotspots(cleanReport, null).isEmpty())
    }

    @Test
    fun sectionHotspotRanker_handlesBoundaryMaxCountZeroTotalMeasuresAndDuplicateOutOfOrderMarks() {
        val sampleIssues = listOf(
            issue("m5", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.CRITICAL, 5, attributedParts = listOf("Lead")),
            issue("m12", IssueCategory.RHYTHM, IssueType.RHYTHM_ENSEMBLE_SPREAD, IssueSeverity.WARNING, 12)
        )

        // 1. maxCount <= 0 must return empty list cleanly
        val repNormal = report(totalMeasures = 16, issues = sampleIssues, diagnostics = emptyList())
        assertTrue(SectionHotspotRanker.rankTopHotspots(repNormal, sevenPartScore(), maxCount = 0).isEmpty())
        assertTrue(SectionHotspotRanker.rankTopHotspots(repNormal, sevenPartScore(), maxCount = -3).isEmpty())

        // 2. totalMeasures == 0 with non-empty issues and score == null must produce valid 8-measure chunks
        val repZeroTotal = report(totalMeasures = 0, issues = sampleIssues, diagnostics = emptyList())
        val fallbackHotspots = SectionHotspotRanker.rankTopHotspots(repZeroTotal, score = null, maxCount = 5)
        assertEquals(2, fallbackHotspots.size)
        assertEquals(1, fallbackHotspots[0].rank)
        assertEquals("m.001–m.008", fallbackHotspots[0].sectionLabel)
        assertEquals(1, fallbackHotspots[0].startMeasure)
        assertEquals(8, fallbackHotspots[0].endMeasure)
        assertEquals(2, fallbackHotspots[1].rank)
        assertEquals("m.009–m.012", fallbackHotspots[1].sectionLabel)
        assertEquals(9, fallbackHotspots[1].startMeasure)
        assertEquals(12, fallbackHotspots[1].endMeasure)

        // 3. Out-of-order measures with duplicate rehearsal marks must sort and segment deterministically
        val unsortedDuplicateMeasures = listOf(
            MeasureInfo(12, 22.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = "A"),
            MeasureInfo(10, 18.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = null),
            MeasureInfo(1, 0.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = null),
            MeasureInfo(5, 8.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = "A"),
            MeasureInfo(6, 10.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = null),
            MeasureInfo(13, 24.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = null)
        )
        val chaoticScore = ScoreDocument(
            title = "Chaotic Marks",
            format = ScoreFormat.MUSIC_XML,
            parts = listOf(ScorePart("P1", "Lead", "Lead")),
            measures = unsortedDuplicateMeasures,
            notes = emptyList(),
            totalDurationSec = 26.0
        )
        val chaoticIssues = listOf(
            issue("pre", IssueCategory.HARMONY, IssueType.HARMONY_SHARP, IssueSeverity.WARNING, 1, attributedParts = listOf("Lead")),
            issue("a1", IssueCategory.HARMONY, IssueType.HARMONY_FLAT, IssueSeverity.CRITICAL, 5, attributedParts = listOf("Lead")),
            issue("a2-1", IssueCategory.RHYTHM, IssueType.RHYTHM_RUSHING, IssueSeverity.CRITICAL, 12),
            issue("a2-2", IssueCategory.RHYTHM, IssueType.RHYTHM_ENSEMBLE_SPREAD, IssueSeverity.CRITICAL, 13)
        )
        val chaoticRep = report(totalMeasures = 13, issues = chaoticIssues, diagnostics = emptyList())
        val chaoticHotspots = SectionHotspotRanker.rankTopHotspots(chaoticRep, chaoticScore, maxCount = 5)

        assertEquals(3, chaoticHotspots.size)
        // Second "A" (m.12..m.13, 2 CRITICAL over 2 measures) ranks #1
        assertEquals("A", chaoticHotspots[0].sectionLabel)
        assertEquals(12, chaoticHotspots[0].startMeasure)
        assertEquals(13, chaoticHotspots[0].endMeasure)
        assertEquals(2, chaoticHotspots[0].criticalCount)
        // First "A" (m.5..m.10, 1 CRITICAL) ranks #2
        assertEquals("A", chaoticHotspots[1].sectionLabel)
        assertEquals(5, chaoticHotspots[1].startMeasure)
        assertEquals(10, chaoticHotspots[1].endMeasure)
        assertEquals(1, chaoticHotspots[1].criticalCount)
        // Pre-mark "Intro" (m.1..m.1, 1 WARNING) ranks #3
        assertEquals("Intro", chaoticHotspots[2].sectionLabel)
        assertEquals(1, chaoticHotspots[2].startMeasure)
        assertEquals(1, chaoticHotspots[2].endMeasure)
        for (h in chaoticHotspots) {
            assertTrue("startMeasure <= endMeasure required", h.startMeasure <= h.endMeasure)
            assertTrue("priorityScore must be finite and positive", h.priorityScore.isFinite() && h.priorityScore > 0.0)
        }
    }
}
