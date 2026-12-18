package com.soundclinic.app.ui

import com.soundclinic.app.ui.components.PianoRollContourPoint
import com.soundclinic.app.ui.components.PianoRollGeometry
import com.soundclinic.app.ui.components.computePitchGaugeNormalizedPosition
import com.soundclinic.app.ui.components.pitchGaugeHeadlineJa
import com.soundclinic.app.ui.screens.extractPianoRollContour
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.model.AnalysisMode
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AudioVisualContour
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.NoteEvent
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

class PianoRollAndPitchGaugeTest {

    private fun sampleScore(): ScoreDocument {
        val parts = listOf(
            ScorePart("P1", "Lead", "Lead"),
            ScorePart("P2", "Bass", "Bass", clef = "F")
        )
        val measures = listOf(
            MeasureInfo(1, 0.0, 2.0, TimeSignature(4, 4), 120.0),
            MeasureInfo(2, 2.0, 1.0, TimeSignature(2, 4), 120.0),
            MeasureInfo(3, 3.0, 2.0, TimeSignature(4, 4), 120.0)
        )
        val notes = listOf(
            NoteEvent("P1", 1, 0.0, 0.0, 1.0, midiPitch = 64), // E4
            NoteEvent("P2", 1, 0.0, 0.0, 2.0, midiPitch = 52), // E3
            NoteEvent("P1", 2, 0.0, 2.0, 1.0, midiPitch = 67)  // G4
        )
        return ScoreDocument(
            title = "PianoRoll Sample",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = notes,
            totalDurationSec = 5.0
        )
    }

    private fun sampleIssue(
        id: String,
        measureNumber: Int,
        scoreStartSec: Double,
        expectedMidi: Int,
        severity: IssueSeverity = IssueSeverity.CRITICAL
    ): ClinicIssue = ClinicIssue(
        id = id,
        category = IssueCategory.HARMONY,
        type = IssueType.HARMONY_FLAT,
        severity = severity,
        measureNumber = measureNumber,
        beatInMeasure = 0.0,
        scoreStartSec = scoreStartSec,
        scoreEndSec = scoreStartSec + 0.5,
        audioStartSec = scoreStartSec,
        audioEndSec = scoreStartSec + 0.5,
        deviationCents = -35.0,
        expectedMidiPitches = intArrayOf(expectedMidi),
        attributionConfidence = AttributionConfidence.HIGH,
        titleJa = "音程低下",
        detailJa = "詳細",
        adviceJa = "助言"
    )

    @Test
    fun pianoRollGeometry_computesMidiRangeLayoutAndCoordinates() {
        val score = sampleScore()
        val layout = PianoRollGeometry.computeLayout(
            score = score,
            zoomLevel = 1.0f,
            baseBeatWidthPx = 50f,
            headerHeightPx = 26f,
            semitoneRowHeightPx = 14f,
            waveformBandHeightPx = 44f,
            leftPaddingPx = 10f
        )

        // Notes span 52..67 -> padded ±2 -> 50..69
        assertEquals(50, layout.minMidi)
        assertEquals(69, layout.maxMidi)
        assertEquals(20, layout.semitoneCount)

        // Measure 1 (4/4) = 200px starting at 10, Measure 2 (2/4) = 100px starting at 210
        val span1 = layout.spanForMeasure(1)!!
        val span2 = layout.spanForMeasure(2)!!
        assertEquals(10f, span1.startX, 0.01f)
        assertEquals(200f, span1.width, 0.01f)
        assertEquals(210f, span2.startX, 0.01f)
        assertEquals(100f, span2.width, 0.01f)

        // Time-to-X mapping
        assertEquals(110f, PianoRollGeometry.scoreSecToX(layout, 1.0)!!, 0.01f)
        assertEquals(260f, PianoRollGeometry.scoreSecToX(layout, 2.5)!!, 0.01f)

        // Pitch-to-Y mapping: higher pitch has smaller Y
        val yG4 = PianoRollGeometry.midiToY(layout, 67f)
        val yE3 = PianoRollGeometry.midiToY(layout, 52f)
        assertTrue(yG4 < yE3)

        // Black-key & label checks
        assertFalse(PianoRollGeometry.isBlackKey(60)) // C4
        assertTrue(PianoRollGeometry.isBlackKey(61))  // C#4
        assertTrue(PianoRollGeometry.shouldLabelPianoKey(60)) // C4
        assertTrue(PianoRollGeometry.shouldLabelPianoKey(65)) // F4
        assertFalse(PianoRollGeometry.shouldLabelPianoKey(61))
    }

    @Test
    fun pianoRollGeometry_classifiesPitchDeviationAt20CentBoundary() {
        val notes = sampleScore().notes

        val inTune = PianoRollContourPoint(scoreSec = 0.5, rms = 0.6f, dominantMidi = 64.15f, confidence = 0.9f)
        val sharpDeviating = PianoRollContourPoint(scoreSec = 0.5, rms = 0.6f, dominantMidi = 64.32f, confidence = 0.9f)
        val flatDeviating = PianoRollContourPoint(scoreSec = 0.5, rms = 0.6f, dominantMidi = 51.72f, confidence = 0.9f)
        val unvoiced = PianoRollContourPoint(scoreSec = 0.5, rms = 0.05f, dominantMidi = null, confidence = 0.0f)
        val duringRest = PianoRollContourPoint(scoreSec = 4.0, rms = 0.4f, dominantMidi = 66.5f, confidence = 0.8f)

        assertFalse(PianoRollGeometry.isPitchDeviating(inTune, notes, toleranceCents = 20f))
        assertTrue(PianoRollGeometry.isPitchDeviating(sharpDeviating, notes, toleranceCents = 20f))
        assertTrue(PianoRollGeometry.isPitchDeviating(flatDeviating, notes, toleranceCents = 20f))
        assertFalse(PianoRollGeometry.isPitchDeviating(unvoiced, notes, toleranceCents = 20f))
        assertFalse(PianoRollGeometry.isPitchDeviating(duringRest, notes, toleranceCents = 20f))

        // NaN or low confidence is never treated as a pitch deviation
        val nanConf = PianoRollContourPoint(scoreSec = 0.5, rms = 0.6f, dominantMidi = 66.0f, confidence = Float.NaN)
        val lowConf = PianoRollContourPoint(scoreSec = 0.5, rms = 0.6f, dominantMidi = 66.0f, confidence = 0.05f)
        assertFalse(PianoRollGeometry.isPitchDeviating(nanConf, notes, toleranceCents = 20f))
        assertFalse(PianoRollGeometry.isPitchDeviating(lowConf, notes, toleranceCents = 20f))
    }

    @Test
    fun pianoRollGeometry_precomputeContourSamplesAndBinarySearchSlicingWorkAccurately() {
        val score = sampleScore()
        val layout = PianoRollGeometry.computeLayout(score, baseBeatWidthPx = 50f, leftPaddingPx = 10f)

        val rawPoints = listOf(
            // Deliberately unsorted + includes NaN scoreSec and NaN confidence
            PianoRollContourPoint(scoreSec = 2.5, rms = 0.7f, dominantMidi = 67.35f, confidence = 0.9f), // m.2, deviating from G4 (67)
            PianoRollContourPoint(scoreSec = 0.5, rms = 0.5f, dominantMidi = 64.10f, confidence = 0.85f), // m.1, in-tune E4 (64)
            PianoRollContourPoint(scoreSec = 0.8, rms = 0.4f, dominantMidi = 66.0f, confidence = Float.NaN), // m.1, NaN conf -> ignored
            PianoRollContourPoint(scoreSec = Double.NaN, rms = 0.9f, dominantMidi = 60f, confidence = 0.9f), // dropped
            PianoRollContourPoint(scoreSec = 4.0, rms = 0.2f, dominantMidi = 65.0f, confidence = 0.8f) // m.3, rest -> not deviating
        )

        val precomputed = PianoRollGeometry.precomputeContourSamples(score, rawPoints, toleranceCents = 20f)
        assertEquals(4, precomputed.size)
        assertEquals(listOf(0.5, 0.8, 2.5, 4.0), precomputed.map { it.point.scoreSec })

        // t=0.5: m.1, expected E4 (64), not deviating
        assertEquals(1, precomputed[0].measureNumber)
        assertEquals(64f, precomputed[0].expectedMidi!!, 0.01f)
        assertFalse(precomputed[0].isDeviating)

        // t=0.8: NaN confidence -> unvoiced, expectedMidi null, not deviating
        assertEquals(1, precomputed[1].measureNumber)
        assertNull(precomputed[1].expectedMidi)
        assertFalse(precomputed[1].isDeviating)

        // t=2.5: m.2, expected G4 (67), deviating (+35¢)
        assertEquals(2, precomputed[2].measureNumber)
        assertEquals(67f, precomputed[2].expectedMidi!!, 0.01f)
        assertTrue(precomputed[2].isDeviating)

        // t=4.0: m.3, rest -> no active note
        assertEquals(3, precomputed[3].measureNumber)
        assertNull(precomputed[3].expectedMidi)
        assertFalse(precomputed[3].isDeviating)

        // Binary-search inverse mapping xToScoreSec matches scoreSecToX
        val x25 = PianoRollGeometry.scoreSecToX(layout, 2.5)!!
        assertEquals(2.5, PianoRollGeometry.xToScoreSec(layout, x25)!!, 1e-4)

        // Visible span range slicing (only measure 2 spans 210..310)
        val visSpans = PianoRollGeometry.findVisibleSpanRange(layout, visibleLeftPx = 220f, visibleRightPx = 290f)
        assertEquals(1..1, visSpans)

        // Visible contour slicing for [0.7, 2.6] selects indices 1..2 (0.8 and 2.5)
        val visContour = PianoRollGeometry.findVisibleContourRange(precomputed, minSec = 0.7, maxSec = 2.6)
        assertEquals(1..2, visContour)
        assertTrue(PianoRollGeometry.findVisibleContourRange(precomputed, minSec = 10.0, maxSec = 12.0).isEmpty())

        // Gap query strictly between adjacent contour points (0.8 and 2.5) must return EMPTY
        assertTrue(PianoRollGeometry.findVisibleContourRange(precomputed, minSec = 1.0, maxSec = 2.0).isEmpty())

        // Inverted visible span range must return EMPTY
        assertTrue(PianoRollGeometry.findVisibleSpanRange(layout, visibleLeftPx = 290f, visibleRightPx = 220f).isEmpty())
    }

    @Test
    fun extractPianoRollContour_mapsVisualContourAndHandlesNaNAndMixedFlag() {
        val contour = AudioVisualContour(
            hopSec = 0.05,
            scoreSecPoints = listOf(0.0f, 0.05f, 0.10f),
            rmsEnvelope = listOf(0.1f, 0.75f, 0.02f),
            dominantMidiPitches = listOf(60.2f, Float.NaN, 64.0f),
            pitchConfidence = listOf(0.9f, 0.0f, 0.85f)
        )
        val report = AnalysisReport(
            id = "rep-contour",
            mode = AnalysisMode.SCORE_GUIDED,
            scoreTitle = "Contour Test",
            audioFileName = "test.wav",
            analysisDurationMs = 100L,
            alignmentConfidence = 0.9f,
            overallPitchDriftCents = -12.0,
            averageBpm = 120.0,
            expectedBpm = 120.0,
            totalMeasures = 3,
            issues = emptyList(),
            measureDiagnostics = emptyList(),
            alignmentCurve = emptyList(),
            pageLayouts = emptyList(),
            visualContour = contour
        )
        val mapped = extractPianoRollContour(report)
        assertEquals(3, mapped.size)
        assertEquals(0.0, mapped[0].scoreSec, 1e-6)
        assertEquals(60.2f, mapped[0].dominantMidi!!, 1e-4f)
        assertNull("NaN dominantMidi must map to null", mapped[1].dominantMidi)
        assertEquals(0.75f, mapped[1].rms, 1e-4f)
        assertEquals(64.0f, mapped[2].dominantMidi!!, 1e-4f)
        assertTrue(extractPianoRollContour(null).isEmpty())

        // isMixedHighLow flag drives short metric even on non-unison-spread issue types
        val mixedIssue = sampleIssue("mixed-1", measureNumber = 1, scoreStartSec = 0.5, expectedMidi = 64)
            .copy(isMixedHighLow = true)
        assertEquals("↕高低混在", ClinicFormatters.issueShortMetric(mixedIssue))
    }

    @Test
    fun pianoRollGeometry_hitTestingAndAutoScrollWorkAccurately() {
        val score = sampleScore()
        val notesByMeasure = score.notes.groupBy { it.measureNumber }
        val layout = PianoRollGeometry.computeLayout(score, baseBeatWidthPx = 50f, leftPaddingPx = 10f)

        val issueM1 = sampleIssue("i-m1", measureNumber = 1, scoreStartSec = 0.5, expectedMidi = 64)
        val issueM2 = sampleIssue("i-m2", measureNumber = 2, scoreStartSec = 2.5, expectedMidi = 67)

        // Hit-test measure
        assertEquals(1, PianoRollGeometry.hitTestMeasure(layout, 100f))
        assertEquals(2, PianoRollGeometry.hitTestMeasure(layout, 250f))
        assertNull(PianoRollGeometry.hitTestMeasure(layout, 2f))

        // Hit-test issue marker near (scoreSec=2.5 -> x=260, midi=67 -> y)
        val expectedX = PianoRollGeometry.scoreSecToX(layout, 2.5)!!
        val expectedY = PianoRollGeometry.midiToY(layout, 67f)
        val hit = PianoRollGeometry.hitTestIssue(
            layout = layout,
            issues = listOf(issueM1, issueM2),
            notesByMeasure = notesByMeasure,
            x = expectedX + 4f,
            y = expectedY - 3f,
            hitRadiusPx = 28f
        )
        assertEquals("i-m2", hit?.id)

        // Auto-scroll: within comfortable zone returns null
        assertNull(
            PianoRollGeometry.computeAutoScrollTargetX(
                playheadX = 250f,
                currentScrollX = 100f,
                viewportWidthPx = 400f,
                maxScrollX = 1000f
            )
        )
        // Auto-scroll: past right comfort edge places playhead at ~30% from left edge
        val target = PianoRollGeometry.computeAutoScrollTargetX(
            playheadX = 460f,
            currentScrollX = 100f,
            viewportWidthPx = 400f,
            maxScrollX = 1000f
        )
        assertNotNull(target)
        assertEquals(340, target) // 460 - 400*0.30 = 340
    }

    @Test
    fun pianoRollGeometry_guardsEmptyScoreZeroDurationAndNonFiniteInputs() {
        val emptyScore = ScoreDocument(
            title = "Empty",
            format = ScoreFormat.MIDI,
            parts = emptyList(),
            measures = emptyList(),
            notes = emptyList(),
            totalDurationSec = 0.0
        )
        val layout = PianoRollGeometry.computeLayout(
            score = emptyScore,
            contourPoints = listOf(
                PianoRollContourPoint(Double.NaN, Float.NaN, Float.POSITIVE_INFINITY, Float.NaN)
            ),
            zoomLevel = Float.NaN
        )
        assertTrue(layout.totalWidthPx.isFinite() && layout.totalWidthPx > 0f)
        assertTrue(layout.totalHeightPx.isFinite() && layout.totalHeightPx > 0f)
        assertEquals(PianoRollGeometry.DEFAULT_MIN_MIDI, layout.minMidi)
        assertEquals(PianoRollGeometry.DEFAULT_MAX_MIDI, layout.maxMidi)
        assertNull(PianoRollGeometry.scoreSecToX(layout, 1.0))
        assertNull(PianoRollGeometry.scoreSecToX(layout, Double.NaN))
        assertNull(PianoRollGeometry.hitTestMeasure(layout, Float.NaN))
        assertNull(PianoRollGeometry.hitTestIssue(layout, emptyList(), emptyMap(), Float.NaN, Float.NaN))
        assertNull(PianoRollGeometry.computeAutoScrollTargetX(Float.NaN, 0f, 400f, 800f))
        assertTrue(PianoRollGeometry.midiToY(layout, Float.NaN).isFinite())
    }

    @Test
    fun pitchDeviationGaugeHelpers_clampRangeAndHandleMixedAndNonFiniteSafely() {
        assertEquals(0f, computePitchGaugeNormalizedPosition(0.0), 1e-4f)
        assertEquals(0.35f, computePitchGaugeNormalizedPosition(35.0), 1e-4f)
        assertEquals(-0.45f, computePitchGaugeNormalizedPosition(-45.0), 1e-4f)
        assertEquals(1f, computePitchGaugeNormalizedPosition(180.0), 1e-4f)
        assertEquals(-1f, computePitchGaugeNormalizedPosition(-250.0), 1e-4f)

        // Non-finite guards
        assertEquals(0f, computePitchGaugeNormalizedPosition(Double.NaN), 1e-4f)
        assertEquals(0f, computePitchGaugeNormalizedPosition(Double.POSITIVE_INFINITY), 1e-4f)
        assertEquals(0f, computePitchGaugeNormalizedPosition(Double.NEGATIVE_INFINITY), 1e-4f)

        // Headline text
        assertEquals(
            "低い（半音約0.3個分 ↓）",
            pitchGaugeHeadlineJa(-32.0, isMixedHighLow = false)
        )
        assertEquals(
            "高い（半音約0.5個分 ↑）",
            pitchGaugeHeadlineJa(48.0, isMixedHighLow = false)
        )
        assertEquals(
            "高低が混在（高い声と低い声がぶつかっています）",
            pitchGaugeHeadlineJa(10.0, isMixedHighLow = true)
        )
        assertEquals(
            "音程データなし",
            pitchGaugeHeadlineJa(null, isMixedHighLow = false)
        )
    }
}
