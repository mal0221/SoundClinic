package com.soundclinic.app.ui

import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import org.junit.Assert.assertEquals
import org.junit.Test

class ClinicFormattersTest {

    private fun issue(
        id: String = "i-1",
        category: IssueCategory = IssueCategory.HARMONY,
        type: IssueType = IssueType.HARMONY_FLAT,
        deviationCents: Double? = null,
        deviationMs: Double? = null,
        localBpm: Double? = null,
        expectedBpm: Double? = null
    ): ClinicIssue = ClinicIssue(
        id = id,
        category = category,
        type = type,
        severity = IssueSeverity.WARNING,
        measureNumber = 1,
        beatInMeasure = 0.0,
        scoreStartSec = 0.0,
        scoreEndSec = 1.0,
        audioStartSec = 0.0,
        audioEndSec = 1.0,
        deviationCents = deviationCents,
        deviationMs = deviationMs,
        localBpm = localBpm,
        expectedBpm = expectedBpm,
        attributionConfidence = AttributionConfidence.ENSEMBLE,
        titleJa = "テスト",
        detailJa = "詳細",
        adviceJa = "助言"
    )

    @Test
    fun formatMeasureIndex_andRange_useUnifiedMeasureTerminology() {
        assertEquals("1小節", ClinicFormatters.formatMeasureIndex(1))
        assertEquals("52小節", ClinicFormatters.formatMeasureIndex(52))
        assertEquals("120小節", ClinicFormatters.formatMeasureIndex(120))

        assertEquals("8小節", ClinicFormatters.formatMeasureRange(8, 8))
        assertEquals("5〜8小節", ClinicFormatters.formatMeasureRange(5, 8))
        assertEquals("5〜8小節", ClinicFormatters.formatMeasureRange(8, 5))
    }

    @Test
    fun formatBeat_formatsIntegerHalfAndSixteenthBeatsAcrossMeters() {
        // Default 4/4 integer beats (1-arg compatibility + explicit meter)
        assertEquals("1/4拍目", ClinicFormatters.formatBeat(0.0))
        assertEquals("1/4拍目", ClinicFormatters.formatBeat(0.08))
        assertEquals("3/4拍目", ClinicFormatters.formatBeat(2.0))
        assertEquals("4/4拍目", ClinicFormatters.formatBeat(2.95))

        // Half-beats within ±0.12 tolerance
        assertEquals("2.5/4拍目", ClinicFormatters.formatBeat(1.5))
        assertEquals("2.5/4拍目", ClinicFormatters.formatBeat(1.58, numerator = 4, denominator = 4))
        assertEquals("1.5/2拍目", ClinicFormatters.formatBeat(0.5, numerator = 2, denominator = 4))
        assertEquals("3.5/3拍目", ClinicFormatters.formatBeat(2.5, numerator = 3, denominator = 4))

        // 16th-note subdivisions
        assertEquals("14/16拍目", ClinicFormatters.formatBeat(3.25, numerator = 4, denominator = 4))
        assertEquals("2/16拍目", ClinicFormatters.formatBeat(0.25, numerator = 4, denominator = 4))
        assertEquals("4/16拍目", ClinicFormatters.formatBeat(0.75, numerator = 4, denominator = 4))
        assertEquals("16/16拍目", ClinicFormatters.formatBeat(3.98, numerator = 4, denominator = 4))

        // Compound / eighth-note meter (6/8: quarter-note beatsPerMeasure = 3.0 -> 6 eighth beats)
        assertEquals("1/6拍目", ClinicFormatters.formatBeat(0.0, numerator = 6, denominator = 8))
        assertEquals("4/6拍目", ClinicFormatters.formatBeat(1.5, numerator = 6, denominator = 8))
        assertEquals("8/12拍目", ClinicFormatters.formatBeat(1.75, numerator = 6, denominator = 8))

        // Cut time / half-note meter (2/2: quarter-note beatsPerMeasure = 4.0 -> 2 half beats)
        assertEquals("2/2拍目", ClinicFormatters.formatBeat(2.0, numerator = 2, denominator = 2))
        assertEquals("1.5/2拍目", ClinicFormatters.formatBeat(1.0, numerator = 2, denominator = 2))

        // 16th-note meter (7/16: 0.25 quarter-beat = 1 sixteenth-beat -> 2/7拍目)
        assertEquals("1/7拍目", ClinicFormatters.formatBeat(0.0, numerator = 7, denominator = 16))
        assertEquals("2/7拍目", ClinicFormatters.formatBeat(0.25, numerator = 7, denominator = 16))

        // Guard non-finite, negative, huge finite values, huge numerators, and denominator > 16 safely
        assertEquals("--", ClinicFormatters.formatBeat(Double.NaN))
        assertEquals("--", ClinicFormatters.formatBeat(Double.POSITIVE_INFINITY))
        assertEquals("--", ClinicFormatters.formatBeat(Double.NEGATIVE_INFINITY))
        assertEquals("1/4拍目", ClinicFormatters.formatBeat(-0.25))
        assertEquals("1/4拍目", ClinicFormatters.formatBeat(0.0, numerator = 0, denominator = 0))
        assertEquals("16/16拍目", ClinicFormatters.formatBeat(1e10, numerator = 4, denominator = 4))
        assertEquals("1/64拍目", ClinicFormatters.formatBeat(0.0, numerator = Int.MAX_VALUE, denominator = 4))
        assertEquals("128/128拍目", ClinicFormatters.formatBeat(1e10, numerator = Int.MAX_VALUE, denominator = 32))
    }

    @Test
    fun formatPitchHumanJa_andShort_produceIntuitiveSemitoneDescriptions() {
        assertEquals("ほぼぴったり", ClinicFormatters.formatPitchHumanJa(0.0))
        assertEquals("ほぼぴったり", ClinicFormatters.formatPitchHumanJa(4.9))
        assertEquals("ほぼぴったり", ClinicFormatters.formatPitchHumanJa(-4.9))
        assertEquals("±0", ClinicFormatters.formatPitchShortHumanJa(0.0))
        assertEquals("±0", ClinicFormatters.formatPitchShortHumanJa(-3.2))

        assertEquals("高い（半音約0.4個分 ↑）", ClinicFormatters.formatPitchHumanJa(35.0))
        assertEquals("低い（半音約0.5個分 ↓）", ClinicFormatters.formatPitchHumanJa(-45.0))
        assertEquals("高い（半音約0.1個分 ↑）", ClinicFormatters.formatPitchHumanJa(5.0))
        assertEquals("低い（半音約1.0個分 ↓）", ClinicFormatters.formatPitchHumanJa(-100.0))

        assertEquals("↑半音0.4", ClinicFormatters.formatPitchShortHumanJa(35.0))
        assertEquals("↓半音0.5", ClinicFormatters.formatPitchShortHumanJa(-45.0))
        assertEquals("↓半音0.2", ClinicFormatters.formatPitchShortHumanJa(-22.0))

        // Mixed high/low clash overrides raw cents
        assertEquals(
            "高低が混在（高い声と低い声が入り乱れ）",
            ClinicFormatters.formatPitchHumanJa(12.0, isMixedHighLow = true)
        )
        assertEquals(
            "↕高低混在",
            ClinicFormatters.formatPitchShortHumanJa(-18.0, isMixedHighLow = true)
        )

        // Non-finite guards
        assertEquals("--", ClinicFormatters.formatPitchHumanJa(Double.NaN))
        assertEquals("--", ClinicFormatters.formatPitchShortHumanJa(Double.POSITIVE_INFINITY))
    }

    @Test
    fun issueShortMetric_usesHumanPitchAndMixedClashLabels() {
        assertEquals(
            "↑半音0.4",
            ClinicFormatters.issueShortMetric(
                issue(type = IssueType.HARMONY_SHARP, deviationCents = 35.0)
            )
        )
        assertEquals(
            "↓半音0.5",
            ClinicFormatters.issueShortMetric(
                issue(type = IssueType.HARMONY_FLAT, deviationCents = -45.0)
            )
        )
        assertEquals(
            "↕高低混在",
            ClinicFormatters.issueShortMetric(
                issue(type = IssueType.HARMONY_UNISON_SPREAD, deviationCents = null)
            )
        )
        assertEquals(
            "↕高低混在",
            ClinicFormatters.issueShortMetric(
                issue(type = IssueType.HARMONY_UNISON_SPREAD, deviationCents = 24.0)
            )
        )
        assertEquals(
            "+64ms",
            ClinicFormatters.issueShortMetric(
                issue(
                    category = IssueCategory.RHYTHM,
                    type = IssueType.RHYTHM_LATE_ONSET,
                    deviationMs = 64.0
                )
            )
        )
        assertEquals(
            "128 BPM",
            ClinicFormatters.issueShortMetric(
                issue(
                    category = IssueCategory.RHYTHM,
                    type = IssueType.RHYTHM_RUSHING,
                    localBpm = 128.0,
                    expectedBpm = 120.0
                )
            )
        )
        // localBpm alone (e.g. audio-only mode where expectedBpm == null) still renders BPM
        assertEquals(
            "114 BPM",
            ClinicFormatters.issueShortMetric(
                issue(
                    category = IssueCategory.RHYTHM,
                    type = IssueType.RHYTHM_DRAGGING,
                    localBpm = 114.0,
                    expectedBpm = null
                )
            )
        )
    }
}
