package com.soundclinic.app.ui

import com.soundclinic.app.ui.components.ChordTuningStripLogic
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.score.MeasureChordGuide
import com.soundclinic.score.PartVoicingGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChordTuningStripLogicTest {

    private fun sampleBbGuide(): MeasureChordGuide = MeasureChordGuide(
        measureNumber = 12,
        chordSymbol = "B♭",
        rootMidi = 46,
        rootNoteName = "B♭2",
        keyFifths = -2,
        parts = listOf(
            PartVoicingGuide(
                partId = "P1",
                partName = "Lead",
                midiPitch = 65,
                noteName = "F4",
                intervalLabelJa = "完全5度",
                justIntonationOffsetCents = 2.0,
                roleHintJa = "完全5度・わずかに高め"
            ),
            PartVoicingGuide(
                partId = "P2",
                partName = "1st-1",
                midiPitch = 62,
                noteName = "D4",
                intervalLabelJa = "長3度",
                justIntonationOffsetCents = -13.7,
                roleHintJa = "長3度・少し低め"
            ),
            PartVoicingGuide(
                partId = "P3",
                partName = "Bass",
                midiPitch = 46,
                noteName = "B♭2",
                intervalLabelJa = "根音",
                justIntonationOffsetCents = 0.0,
                roleHintJa = "根音・基準音"
            )
        ),
        tuningTipJa = "B♭メジャー和音: 長3度(D4)を-14¢ほど低めに収めると倍音が響き合います"
    )

    private fun buildIssue(
        id: String,
        type: IssueType,
        severity: IssueSeverity = IssueSeverity.WARNING,
        deviationCents: Double? = null,
        deviationMs: Double? = null,
        attributedParts: List<String> = emptyList()
    ): ClinicIssue = ClinicIssue(
        id = id,
        category = if (type.name.startsWith("HARMONY")) IssueCategory.HARMONY else IssueCategory.RHYTHM,
        type = type,
        severity = severity,
        measureNumber = 12,
        beatInMeasure = 0.0,
        scoreStartSec = 10.0,
        scoreEndSec = 11.0,
        audioStartSec = 10.0,
        audioEndSec = 11.0,
        deviationCents = deviationCents,
        deviationMs = deviationMs,
        attributedParts = attributedParts,
        attributionConfidence = if (attributedParts.isEmpty()) {
            AttributionConfidence.ENSEMBLE
        } else {
            AttributionConfidence.HIGH
        },
        titleJa = "テスト指摘",
        detailJa = "詳細",
        adviceJa = "助言"
    )

    @Test
    fun `maps flat and sharp harmony issues to matching parts and evaluates JI tolerance`() {
        val guide = sampleBbGuide()
        val issues = listOf(
            // 1st-1 (Major 3rd, ideal -13.7c) is -28c flat -> deviated!
            buildIssue(
                id = "i-flat",
                type = IssueType.HARMONY_FLAT,
                severity = IssueSeverity.WARNING,
                deviationCents = -28.0,
                attributedParts = listOf("1st-1")
            ),
            // Lead (5th, ideal +2.0c) is +8.0c sharp -> within ±12c JI tolerance!
            buildIssue(
                id = "i-sharp",
                type = IssueType.HARMONY_SHARP,
                severity = IssueSeverity.WARNING,
                deviationCents = 8.0,
                attributedParts = listOf("Lead")
            ),
            // Rhythm issue on Bass must be ignored by pitch tuning strip
            buildIssue(
                id = "i-rhythm",
                type = IssueType.RHYTHM_LATE_ONSET,
                severity = IssueSeverity.WARNING,
                deviationMs = 60.0,
                attributedParts = listOf("Bass")
            )
        )

        val rows = ChordTuningStripLogic.mapObservedDeviations(guide, issues)
        assertEquals(3, rows.size)

        val lead = rows[0]
        assertEquals(8.0, lead.observedDeviationCents!!, 0.01)
        assertEquals(0.58f, lead.observedPositionNorm!!, 1e-3f)
        assertEquals(0.52f, lead.idealPositionNorm, 1e-3f)
        assertFalse("Lead +8c vs ideal +2c should be within JI tolerance", lead.isDeviated)

        val first = rows[1]
        assertEquals(-28.0, first.observedDeviationCents!!, 0.01)
        assertEquals(0.22f, first.observedPositionNorm!!, 1e-3f)
        assertEquals(0.363f, first.idealPositionNorm, 1e-3f)
        assertTrue("1st-1 -28c vs ideal -13.7c should be marked deviated", first.isDeviated)
        assertFalse(first.isObservedClamped)

        val bass = rows[2]
        assertNull(bass.observedDeviationCents)
        assertNull(bass.observedPositionNorm)
        assertFalse(bass.isDeviated)
    }

    @Test
    fun `clamps extreme plus and minus 100c deviations safely into 0f to 1f bar range`() {
        val guide = sampleBbGuide()
        val issues = listOf(
            buildIssue(
                id = "i-extreme-flat",
                type = IssueType.HARMONY_FLAT,
                severity = IssueSeverity.CRITICAL,
                deviationCents = -100.0,
                attributedParts = listOf("1st-1")
            ),
            buildIssue(
                id = "i-extreme-sharp",
                type = IssueType.HARMONY_SHARP,
                severity = IssueSeverity.CRITICAL,
                deviationCents = 100.0,
                attributedParts = listOf("P3") // match by partId too
            )
        )

        val rows = ChordTuningStripLogic.mapObservedDeviations(guide, issues)
        val first = rows[1]
        assertEquals(0.0f, first.observedPositionNorm!!, 1e-5f)
        assertTrue(first.isObservedClamped)
        assertTrue(first.isDeviated)

        val bass = rows[2]
        assertEquals(1.0f, bass.observedPositionNorm!!, 1e-5f)
        assertTrue(bass.isObservedClamped)
        assertTrue(bass.isDeviated)
    }

    @Test
    fun `guards NaN and infinite cents safely without crashing`() {
        assertEquals(0.5f, ChordTuningStripLogic.normalizeCentsToBar(Double.NaN), 1e-5f)
        assertEquals(0.5f, ChordTuningStripLogic.normalizeCentsToBar(Double.POSITIVE_INFINITY), 1e-5f)
        assertEquals(0.5f, ChordTuningStripLogic.normalizeCentsToBar(Double.NEGATIVE_INFINITY), 1e-5f)

        val guideWithNaN = sampleBbGuide().copy(
            parts = listOf(
                sampleBbGuide().parts.first().copy(justIntonationOffsetCents = Double.NaN)
            )
        )
        val rows = ChordTuningStripLogic.mapObservedDeviations(guideWithNaN, emptyList())
        assertEquals(1, rows.size)
        assertEquals(0.0, rows[0].justIntonationOffsetCents, 1e-5)
        assertEquals(0.5f, rows[0].idealPositionNorm, 1e-5f)
        assertFalse(rows[0].isDeviated)
    }

    @Test
    fun `handles zero issues cleanly and prioritizes critical issue when duplicates target same part`() {
        val guide = sampleBbGuide()

        val emptyRows = ChordTuningStripLogic.mapObservedDeviations(guide, emptyList())
        assertEquals(3, emptyRows.size)
        assertTrue(emptyRows.all { it.observedDeviationCents == null && it.observedPositionNorm == null && !it.isDeviated })

        val duplicateIssues = listOf(
            buildIssue(
                id = "i-warn",
                type = IssueType.HARMONY_FLAT,
                severity = IssueSeverity.WARNING,
                deviationCents = -24.0,
                attributedParts = listOf("Bass")
            ),
            buildIssue(
                id = "i-crit",
                type = IssueType.HARMONY_SHARP,
                severity = IssueSeverity.CRITICAL,
                deviationCents = 38.0,
                attributedParts = listOf("Bass")
            )
        )
        val rows = ChordTuningStripLogic.mapObservedDeviations(guide, duplicateIssues)
        val bass = rows.first { it.partName == "Bass" }
        assertNotNull(bass.observedDeviationCents)
        assertEquals(38.0, bass.observedDeviationCents!!, 0.01)
        assertEquals(IssueSeverity.CRITICAL, bass.issueSeverity)
    }
}
