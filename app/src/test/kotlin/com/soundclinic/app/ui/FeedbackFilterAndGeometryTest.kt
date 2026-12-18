package com.soundclinic.app.ui

import com.soundclinic.app.ui.components.PdfOverlayGeometry
import com.soundclinic.app.ui.components.PdfViewportTransform
import com.soundclinic.app.ui.components.PixelRect
import com.soundclinic.app.ui.components.RehearsalSectionTarget
import com.soundclinic.app.ui.components.ScoreCanvasGeometry
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.state.FeedbackFilterState
import com.soundclinic.app.ui.state.extractAttributedPartNames
import com.soundclinic.app.ui.state.filterIssues
import com.soundclinic.app.ui.state.selectPreferredIssueForMeasure
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.MeasureLayoutBox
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

class FeedbackFilterAndGeometryTest {

    private fun sampleIssue(
        id: String,
        category: IssueCategory = IssueCategory.HARMONY,
        type: IssueType = IssueType.HARMONY_FLAT,
        severity: IssueSeverity = IssueSeverity.WARNING,
        measureNumber: Int = 1,
        beatInMeasure: Double = 0.0,
        attributedParts: List<String> = emptyList(),
        deviationCents: Double? = -24.0,
        deviationMs: Double? = null
    ): ClinicIssue = ClinicIssue(
        id = id,
        category = category,
        type = type,
        severity = severity,
        measureNumber = measureNumber,
        beatInMeasure = beatInMeasure,
        scoreStartSec = (measureNumber - 1) * 2.0,
        scoreEndSec = (measureNumber - 1) * 2.0 + 1.0,
        audioStartSec = (measureNumber - 1) * 2.0,
        audioEndSec = (measureNumber - 1) * 2.0 + 1.0,
        deviationCents = deviationCents,
        deviationMs = deviationMs,
        attributedParts = attributedParts,
        attributionConfidence = if (attributedParts.isEmpty()) {
            AttributionConfidence.ENSEMBLE
        } else {
            AttributionConfidence.HIGH
        },
        titleJa = "テスト指摘 $id",
        detailJa = "詳細",
        adviceJa = "助言"
    )

    private fun sampleScoreWithVariableMeter(): ScoreDocument {
        val parts = listOf(
            ScorePart(id = "P1", name = "Lead", shortName = "Lead", clef = "G", octaveShift = 0),
            ScorePart(id = "P2", name = "Tenor", shortName = "Ten", clef = "G8vb", octaveShift = -1),
            ScorePart(id = "P3", name = "Bass", shortName = "Bass", clef = "F", octaveShift = 0),
            ScorePart(id = "P4", name = "Alto", shortName = "Alt", clef = "C", octaveShift = 0)
        )
        val measures = listOf(
            MeasureInfo(
                number = 51,
                startSec = 0.0,
                durationSec = 2.0,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = 120.0
            ),
            MeasureInfo(
                number = 52,
                startSec = 2.0,
                durationSec = 1.0,
                timeSignature = TimeSignature(2, 4),
                tempoBpm = 120.0,
                rehearsalMark = "2A"
            ),
            MeasureInfo(
                number = 53,
                startSec = 3.0,
                durationSec = 2.0,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = 120.0
            )
        )
        return ScoreDocument(
            title = "Test A Cappella",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = emptyList(),
            totalDurationSec = 5.0
        )
    }

    @Test
    fun filterIssues_filtersByCategorySeverityPartAndSortsDeterministically() {
        val issues = listOf(
            sampleIssue(
                id = "i-warn-late",
                category = IssueCategory.RHYTHM,
                type = IssueType.RHYTHM_LATE_ONSET,
                severity = IssueSeverity.WARNING,
                measureNumber = 52,
                beatInMeasure = 1.0,
                attributedParts = listOf("Bass"),
                deviationCents = null,
                deviationMs = 68.0
            ),
            sampleIssue(
                id = "i-crit-flat",
                category = IssueCategory.HARMONY,
                type = IssueType.HARMONY_FLAT,
                severity = IssueSeverity.CRITICAL,
                measureNumber = 52,
                beatInMeasure = 1.0,
                attributedParts = listOf("Lead", "Tenor"),
                deviationCents = -38.0
            ),
            sampleIssue(
                id = "i-early-m51",
                category = IssueCategory.HARMONY,
                type = IssueType.HARMONY_SHARP,
                severity = IssueSeverity.WARNING,
                measureNumber = 51,
                beatInMeasure = 2.0,
                attributedParts = listOf("Tenor"),
                deviationCents = 25.0
            )
        )

        // All issues sorted by (measureNumber, beatInMeasure, CRITICAL before WARNING, id)
        val sortedAll = filterIssues(issues, FeedbackFilterState())
        assertEquals(listOf("i-early-m51", "i-crit-flat", "i-warn-late"), sortedAll.map { it.id })

        // Category filter
        val harmonyOnly = filterIssues(issues, categoryFilter = IssueCategory.HARMONY)
        assertEquals(listOf("i-early-m51", "i-crit-flat"), harmonyOnly.map { it.id })

        val rhythmOnly = filterIssues(issues, categoryFilter = IssueCategory.RHYTHM)
        assertEquals(listOf("i-warn-late"), rhythmOnly.map { it.id })

        // Severity filter
        val criticalOnly = filterIssues(issues, severityFilter = IssueSeverity.CRITICAL)
        assertEquals(listOf("i-crit-flat"), criticalOnly.map { it.id })

        // Part filter (case-insensitive & trimmed)
        val tenorIssues = filterIssues(issues, partFilter = "  tenor ")
        assertEquals(listOf("i-early-m51", "i-crit-flat"), tenorIssues.map { it.id })

        // Combined filter
        val critTenor = filterIssues(
            issues,
            FeedbackFilterState(
                categoryFilter = IssueCategory.HARMONY,
                severityFilter = IssueSeverity.CRITICAL,
                partFilter = "Tenor"
            )
        )
        assertEquals(listOf("i-crit-flat"), critTenor.map { it.id })

        // Distinct part names preserve insertion order
        assertEquals(listOf("Bass", "Lead", "Tenor"), extractAttributedPartNames(issues))
    }

    @Test
    fun filterIssues_unresolvedOnlyAndResolvedIssueToggleBehavior() {
        val issues = listOf(
            sampleIssue(
                id = "i-1",
                category = IssueCategory.HARMONY,
                severity = IssueSeverity.CRITICAL,
                measureNumber = 1,
                attributedParts = listOf("Lead")
            ),
            sampleIssue(
                id = "i-2",
                category = IssueCategory.RHYTHM,
                severity = IssueSeverity.WARNING,
                measureNumber = 2,
                attributedParts = listOf("Bass"),
                deviationCents = null,
                deviationMs = 60.0
            ),
            sampleIssue(
                id = "i-3",
                category = IssueCategory.HARMONY,
                severity = IssueSeverity.WARNING,
                measureNumber = 3,
                attributedParts = listOf("Tenor")
            )
        )

        // Default FeedbackFilterState is inactive and backward-compatible default resolvedIssueIds = emptySet()
        val defaultFilter = FeedbackFilterState()
        assertFalse(defaultFilter.isActive)
        assertEquals(listOf("i-1", "i-2", "i-3"), filterIssues(issues, defaultFilter).map { it.id })

        // Enabling unresolvedOnly activates filterState
        val unresolvedFilter = FeedbackFilterState(unresolvedOnly = true)
        assertTrue(unresolvedFilter.isActive)
        // With no resolved IDs, all issues remain visible
        assertEquals(listOf("i-1", "i-2", "i-3"), filterIssues(issues, unresolvedFilter).map { it.id })

        // Toggle i-1 and i-3 as resolved
        var resolved = emptySet<String>()
        resolved = if ("i-1" in resolved) resolved - "i-1" else resolved + "i-1"
        resolved = if ("i-3" in resolved) resolved - "i-3" else resolved + "i-3"

        // With unresolvedOnly = false, resolved issues still appear
        assertEquals(
            listOf("i-1", "i-2", "i-3"),
            filterIssues(issues, defaultFilter, resolvedIssueIds = resolved).map { it.id }
        )

        // With unresolvedOnly = true, resolved issues are filtered out
        assertEquals(
            listOf("i-2"),
            filterIssues(issues, unresolvedFilter, resolvedIssueIds = resolved).map { it.id }
        )

        // Combining unresolvedOnly with category filter yields empty when matching harmony issues are resolved
        val unresolvedHarmony = FeedbackFilterState(
            categoryFilter = IssueCategory.HARMONY,
            unresolvedOnly = true
        )
        assertTrue(filterIssues(issues, unresolvedHarmony, resolvedIssueIds = resolved).isEmpty())

        // Toggling i-1 back to unresolved makes it reappear cleanly
        resolved = if ("i-1" in resolved) resolved - "i-1" else resolved + "i-1"
        assertEquals(
            listOf("i-1"),
            filterIssues(issues, unresolvedHarmony, resolvedIssueIds = resolved).map { it.id }
        )
        assertEquals(
            listOf("i-1", "i-2"),
            filterIssues(issues, unresolvedFilter, resolvedIssueIds = resolved).map { it.id }
        )
    }

    @Test
    fun selectPreferredIssueForMeasure_prefersFilteredAndUnresolvedBeforeFallback() {
        val issues = listOf(
            sampleIssue(
                id = "m10-harm-warn",
                category = IssueCategory.HARMONY,
                severity = IssueSeverity.WARNING,
                measureNumber = 10,
                beatInMeasure = 0.0,
                attributedParts = listOf("Lead")
            ),
            sampleIssue(
                id = "m10-rhythm-crit",
                category = IssueCategory.RHYTHM,
                type = IssueType.RHYTHM_LATE_ONSET,
                severity = IssueSeverity.CRITICAL,
                measureNumber = 10,
                beatInMeasure = 1.0,
                attributedParts = listOf("Bass"),
                deviationCents = null,
                deviationMs = 64.0
            )
        )

        // With RHYTHM filter active, selecting measure 10 prefers the rhythm issue over the earlier harmony issue.
        val rhythmSelected = selectPreferredIssueForMeasure(
            issues = issues,
            measureNumber = 10,
            filterState = FeedbackFilterState(categoryFilter = IssueCategory.RHYTHM)
        )
        assertEquals("m10-rhythm-crit", rhythmSelected?.id)

        // With unresolvedOnly active and m10-harm-warn resolved, prefers the remaining unresolved issue.
        val unresolvedSelected = selectPreferredIssueForMeasure(
            issues = issues,
            measureNumber = 10,
            filterState = FeedbackFilterState(unresolvedOnly = true),
            resolvedIssueIds = setOf("m10-harm-warn")
        )
        assertEquals("m10-rhythm-crit", unresolvedSelected?.id)

        // When no issue in measure 10 matches the active filter, falls back to the first unfiltered issue in m.10.
        val fallbackSelected = selectPreferredIssueForMeasure(
            issues = issues,
            measureNumber = 10,
            filterState = FeedbackFilterState(partFilter = "Tenor")
        )
        assertEquals("m10-harm-warn", fallbackSelected?.id)

        // Non-existent measure returns null.
        assertNull(
            selectPreferredIssueForMeasure(
                issues = issues,
                measureNumber = 99,
                filterState = FeedbackFilterState()
            )
        )
    }

    @Test
    fun scoreCanvasGeometry_handlesVariableTimeSignaturesAndHitTesting() {
        val score = sampleScoreWithVariableMeter()
        val layout = ScoreCanvasGeometry.computeLayout(
            score = score,
            zoom = 1.0f,
            baseBeatWidthPx = 50f,
            headerHeightPx = 60f,
            staffLineSpacingPx = 10f,
            staffGapPx = 40f,
            leftPaddingPx = 20f
        )

        val span51 = layout.spanForMeasure(51)!!
        val span52 = layout.spanForMeasure(52)!!
        val span53 = layout.spanForMeasure(53)!!

        // 4/4 measure width = 200px, 2/4 measure width = 100px
        assertEquals(20f, span51.startX, 0.01f)
        assertEquals(200f, span51.width, 0.01f)
        assertEquals(220f, span52.startX, 0.01f)
        assertEquals(100f, span52.width, 0.01f)
        assertEquals(320f, span53.startX, 0.01f)
        assertEquals(200f, span53.width, 0.01f)

        // measureX interpolation inside 2/4 measure 52 (beat 1.0 is halfway across 100px -> 270px)
        assertEquals(270f, ScoreCanvasGeometry.measureX(layout, 52, 1.0)!!, 0.01f)
        assertNull(ScoreCanvasGeometry.measureX(layout, 999, 0.0))

        // playheadX interpolation: t=2.5s is halfway through measure 52 (2.0..3.0s) -> 270px
        assertEquals(270f, ScoreCanvasGeometry.playheadX(layout, 2.5)!!, 0.01f)

        // hitTestMeasure maps taps accurately across variable-width measures
        assertEquals(51, ScoreCanvasGeometry.hitTestMeasure(layout, 120f))
        assertEquals(52, ScoreCanvasGeometry.hitTestMeasure(layout, 265f))
        assertEquals(53, ScoreCanvasGeometry.hitTestMeasure(layout, 350f))
        assertNull(ScoreCanvasGeometry.hitTestMeasure(layout, 5f))

        // hitTestIssue selects closest issue in m.52
        val issueM52 = sampleIssue(
            id = "m52-b1",
            severity = IssueSeverity.CRITICAL,
            measureNumber = 52,
            beatInMeasure = 1.0,
            attributedParts = listOf("Lead")
        )
        val issueM53 = sampleIssue(
            id = "m53-b2",
            severity = IssueSeverity.WARNING,
            measureNumber = 53,
            beatInMeasure = 2.0,
            attributedParts = listOf("Bass")
        )
        val hit = ScoreCanvasGeometry.hitTestIssue(
            layout = layout,
            issues = listOf(issueM52, issueM53),
            x = 272f,
            y = 100f,
            hitRadiusPx = 30f
        )
        assertEquals("m52-b1", hit?.id)
    }

    @Test
    fun scoreCanvasGeometry_pitchToStaffY_matchesStandardClefLines() {
        val score = sampleScoreWithVariableMeter()
        val layout = ScoreCanvasGeometry.computeLayout(
            score = score,
            staffLineSpacingPx = 10f
        )

        val trebleBand = layout.bandForPart("P1")!! // G
        val tenorBand = layout.bandForPart("P2")!!  // G8vb
        val bassBand = layout.bandForPart("P3")!!   // F
        val altoBand = layout.bandForPart("P4")!!   // C

        // Treble clef: E4 (64) on bottom line, F5 (77) on top line
        assertEquals(trebleBand.bottomLineY, ScoreCanvasGeometry.pitchToStaffY(64, trebleBand), 0.01f)
        assertEquals(trebleBand.topY, ScoreCanvasGeometry.pitchToStaffY(77, trebleBand), 0.01f)

        // Vocal Tenor (G8vb): E3 (52) on bottom line, F4 (65) on top line
        assertEquals(tenorBand.bottomLineY, ScoreCanvasGeometry.pitchToStaffY(52, tenorBand), 0.01f)
        assertEquals(tenorBand.topY, ScoreCanvasGeometry.pitchToStaffY(65, tenorBand), 0.01f)

        // Bass clef: G2 (43) on bottom line, A3 (57) on top line
        assertEquals(bassBand.bottomLineY, ScoreCanvasGeometry.pitchToStaffY(43, bassBand), 0.01f)
        assertEquals(bassBand.topY, ScoreCanvasGeometry.pitchToStaffY(57, bassBand), 0.01f)

        // Alto clef: C4 (60) on exact middle line (centerY)
        assertEquals(altoBand.centerY, ScoreCanvasGeometry.pitchToStaffY(60, altoBand), 0.01f)

        // Higher pitch has smaller Y coordinate
        assertTrue(ScoreCanvasGeometry.pitchToStaffY(72, trebleBand) < ScoreCanvasGeometry.pitchToStaffY(60, trebleBand))

        // Accidental check
        assertFalse(ScoreCanvasGeometry.isAccidentalPitch(60)) // C4
        assertTrue(ScoreCanvasGeometry.isAccidentalPitch(61))  // C#4
        assertEquals("#", ScoreCanvasGeometry.accidentalSymbol(70, preferFlats = false))
        assertEquals("♭", ScoreCanvasGeometry.accidentalSymbol(70, preferFlats = true))
        assertNull(ScoreCanvasGeometry.accidentalSymbol(69, preferFlats = true))

        // Flat-key staff spelling: B♭4 (MIDI 70) sits on treble middle line (centerY = B4),
        // one diatonic half-step higher than sharp spelling (A#4).
        assertEquals(trebleBand.centerY, ScoreCanvasGeometry.pitchToStaffY(70, trebleBand, preferFlats = true), 0.01f)
        assertEquals(
            trebleBand.centerY + trebleBand.lineSpacing * 0.5f,
            ScoreCanvasGeometry.pitchToStaffY(70, trebleBand, preferFlats = false),
            0.01f
        )
        // E♭5 (MIDI 75) in flat key sits in top space (between F5 topY and D5 4th line)
        assertEquals(
            trebleBand.topY + trebleBand.lineSpacing * 0.5f,
            ScoreCanvasGeometry.pitchToStaffY(75, trebleBand, preferFlats = true),
            0.01f
        )
        // Natural white keys yield identical staff Y regardless of preferFlats
        assertEquals(
            ScoreCanvasGeometry.pitchToStaffY(69, trebleBand, preferFlats = false),
            ScoreCanvasGeometry.pitchToStaffY(69, trebleBand, preferFlats = true),
            0.001f
        )
    }

    @Test
    fun scoreCanvasGeometry_extractsOrderedUniqueRehearsalSectionsAndActiveLookup() {
        val measures = listOf(
            MeasureInfo(10, 18.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = "1B"),
            MeasureInfo(1, 0.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = "Intro"),
            MeasureInfo(5, 8.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = " 1A "),
            MeasureInfo(6, 10.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = "   "),
            MeasureInfo(15, 28.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = "1B"), // duplicate mark ignored
            MeasureInfo(20, 38.0, 2.0, TimeSignature(4, 4), 120.0, rehearsalMark = "Outro")
        )
        val doc = ScoreDocument(
            title = "Sections",
            format = ScoreFormat.MUSIC_XML,
            parts = emptyList(),
            measures = measures,
            notes = emptyList(),
            totalDurationSec = 40.0
        )

        val sections = ScoreCanvasGeometry.extractRehearsalSections(doc)
        assertEquals(
            listOf(
                RehearsalSectionTarget(1, "Intro"),
                RehearsalSectionTarget(5, "1A"),
                RehearsalSectionTarget(10, "1B"),
                RehearsalSectionTarget(20, "Outro")
            ),
            sections
        )

        assertNull(ScoreCanvasGeometry.activeRehearsalSectionMeasure(sections, null))
        assertEquals(1, ScoreCanvasGeometry.activeRehearsalSectionMeasure(sections, 1))
        assertEquals(1, ScoreCanvasGeometry.activeRehearsalSectionMeasure(sections, 4))
        assertEquals(5, ScoreCanvasGeometry.activeRehearsalSectionMeasure(sections, 5))
        assertEquals(10, ScoreCanvasGeometry.activeRehearsalSectionMeasure(sections, 17))
        assertEquals(20, ScoreCanvasGeometry.activeRehearsalSectionMeasure(sections, 25))
    }

    @Test
    fun pdfOverlayGeometry_mapsNormalizedBoxesAndHitTestsAccurately() {
        // Portrait A4-like bitmap (800x1000) inside wide container (1000x500)
        // Expected height = 500, width = 400, centered horizontally at x = 300..700
        val imageRect = PdfOverlayGeometry.computeImageDisplayRect(
            containerWidth = 1000f,
            containerHeight = 500f,
            bitmapWidth = 800,
            bitmapHeight = 1000
        )
        assertEquals(300f, imageRect.left, 0.01f)
        assertEquals(0f, imageRect.top, 0.01f)
        assertEquals(700f, imageRect.right, 0.01f)
        assertEquals(500f, imageRect.bottom, 0.01f)

        val box1 = MeasureLayoutBox(
            measureNumber = 1,
            pageIndex = 0,
            systemIndex = 0,
            leftNorm = 0.10f,
            topNorm = 0.20f,
            rightNorm = 0.50f,
            bottomNorm = 0.40f
        )
        val box2 = MeasureLayoutBox(
            measureNumber = 2,
            pageIndex = 0,
            systemIndex = 0,
            leftNorm = 0.50f,
            topNorm = 0.20f,
            rightNorm = 0.90f,
            bottomNorm = 0.40f
        )

        val rect1 = PdfOverlayGeometry.toPixelRect(box1, imageRect)
        assertEquals(PixelRect(340f, 100f, 500f, 200f), rect1)

        // Tap inside box 1
        val hit1 = PdfOverlayGeometry.hitTestBox(listOf(box1, box2), 400f, 150f, imageRect)
        assertNotNull(hit1)
        assertEquals(1, hit1!!.measureNumber)

        // Tap inside box 2
        val hit2 = PdfOverlayGeometry.hitTestBox(listOf(box1, box2), 560f, 150f, imageRect)
        assertEquals(2, hit2?.measureNumber)

        // Tap outside page margin (letterbox left gutter)
        assertNull(PdfOverlayGeometry.hitTestBox(listOf(box1, box2), 100f, 150f, imageRect))
    }

    @Test
    fun formatters_produceExpectedSwissTabularStrings() {
        assertEquals("52小節", ClinicFormatters.formatMeasureIndex(52))
        assertEquals("52小節", ClinicFormatters.formatMeasureRange(52, 52))
        assertEquals("52〜56小節", ClinicFormatters.formatMeasureRange(52, 56))
        assertEquals("p.01/23", ClinicFormatters.formatPageIndex(0, 23))
        assertEquals("-24¢", ClinicFormatters.formatCents(-24.2))
        assertEquals("+68ms", ClinicFormatters.formatMs(68.0))
        assertEquals("185 BPM", ClinicFormatters.formatBpm(185.0))
        assertEquals("01:05.4", ClinicFormatters.formatDurationSec(65.4))
        assertEquals("64%", ClinicFormatters.formatPercent(0.64f))
    }

    @Test
    fun formatters_handleNonFiniteValuesWithoutThrowing() {
        for (nonFinite in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertEquals("--", ClinicFormatters.formatBeat(nonFinite))
            assertEquals("--", ClinicFormatters.formatCents(nonFinite))
            assertEquals("--", ClinicFormatters.formatMs(nonFinite))
            assertEquals("-- BPM", ClinicFormatters.formatBpm(nonFinite))
            assertEquals("--:--.-", ClinicFormatters.formatDurationSec(nonFinite))
        }
        assertEquals("-- BPM", ClinicFormatters.formatBpm(0.0))
        assertEquals("-- BPM", ClinicFormatters.formatBpm(-120.0))

        for (nonFiniteFloat in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals("-- dB", ClinicFormatters.formatDb(nonFiniteFloat))
            assertEquals("--%", ClinicFormatters.formatPercent(nonFiniteFloat))
        }
    }

    @Test
    fun scoreCanvasGeometry_handlesEmptyScoreAndNonFiniteInputsSafely() {
        val emptyScore = ScoreDocument(
            title = "Empty",
            format = ScoreFormat.MIDI,
            parts = emptyList(),
            measures = emptyList(),
            notes = emptyList(),
            totalDurationSec = 0.0
        )

        val emptyLayout = ScoreCanvasGeometry.computeLayout(emptyScore, zoom = Float.NaN)
        assertTrue(emptyLayout.totalWidth.isFinite() && emptyLayout.totalWidth > 0f)
        assertTrue(emptyLayout.totalHeight.isFinite() && emptyLayout.totalHeight > 0f)
        assertNull(ScoreCanvasGeometry.measureX(emptyLayout, 1, 0.0))
        assertNull(ScoreCanvasGeometry.playheadX(emptyLayout, 0.0))
        assertNull(ScoreCanvasGeometry.hitTestMeasure(emptyLayout, 100f))
        assertNull(ScoreCanvasGeometry.hitTestIssue(emptyLayout, emptyList(), Float.NaN, Float.NaN))

        val layout = ScoreCanvasGeometry.computeLayout(sampleScoreWithVariableMeter(), zoom = Float.POSITIVE_INFINITY)
        val span52 = layout.spanForMeasure(52)!!
        assertEquals(span52.startX, ScoreCanvasGeometry.measureX(layout, 52, Double.NaN)!!, 0.01f)
        assertNull(ScoreCanvasGeometry.playheadX(layout, Double.NaN))
    }

    @Test
    fun pdfOverlayGeometry_handlesZeroAndNonFiniteViewportSafely() {
        val zeroRect = PdfOverlayGeometry.computeImageDisplayRect(0f, 500f, 800, 1000)
        assertEquals(PixelRect(0f, 0f, 0f, 0f), zeroRect)

        val nanRect = PdfOverlayGeometry.computeImageDisplayRect(Float.NaN, Float.POSITIVE_INFINITY, 800, 1000)
        assertEquals(PixelRect(0f, 0f, 0f, 0f), nanRect)

        val box = MeasureLayoutBox(
            measureNumber = 1,
            pageIndex = 0,
            systemIndex = 0,
            leftNorm = 0.1f,
            topNorm = 0.1f,
            rightNorm = 0.5f,
            bottomNorm = 0.5f
        )
        assertNull(PdfOverlayGeometry.hitTestBox(listOf(box), 0f, 0f, zeroRect))
        assertNull(PdfOverlayGeometry.hitTestBox(listOf(box), Float.NaN, 10f, nanRect))
    }

    @Test
    fun pdfOverlayGeometry_clampPanAndApplyTransform_scaleAndClampAccurately() {
        // Portrait A4-like bitmap (800x1000) inside wide container (1000x500):
        // baseRect = [300..700, 0..500], width = 400, height = 500
        val baseRect = PdfOverlayGeometry.computeImageDisplayRect(
            containerWidth = 1000f,
            containerHeight = 500f,
            bitmapWidth = 800,
            bitmapHeight = 1000
        )

        // At 1.0x zoom (or below 1.0x), pan resets strictly to (0, 0) and rect is identity
        val t1 = PdfOverlayGeometry.clampPan(1000f, 500f, baseRect, zoom = 0.5f, panX = 120f, panY = -80f)
        assertEquals(PdfViewportTransform(zoom = 1.0f, panX = 0f, panY = 0f), t1)
        val rect1 = PdfOverlayGeometry.applyTransform(baseRect, 1000f, 500f, t1)
        assertEquals(baseRect, rect1)

        // At 2.0x zoom: scaledWidth = 800 <= 1000 (maxPanX = 0), scaledHeight = 1000 > 500 (maxPanY = 250)
        val t2 = PdfOverlayGeometry.clampPan(1000f, 500f, baseRect, zoom = 2.0f, panX = 150f, panY = 400f)
        assertEquals(2.0f, t2.zoom, 1e-4f)
        assertEquals(0f, t2.panX, 1e-4f)
        assertEquals(250f, t2.panY, 1e-4f)
        val rect2 = PdfOverlayGeometry.applyTransform(baseRect, 1000f, 500f, t2)
        // Center (500, 250), scaled half-size (400, 500), pan (0, +250) => [100..900, 0..1000]
        assertEquals(100f, rect2.left, 0.01f)
        assertEquals(0f, rect2.top, 0.01f)
        assertEquals(900f, rect2.right, 0.01f)
        assertEquals(1000f, rect2.bottom, 0.01f)

        // At 3.0x zoom (clamped from 5.0x): scaledWidth = 1200 (maxPanX = 100), scaledHeight = 1500 (maxPanY = 500)
        val t3 = PdfOverlayGeometry.clampPan(1000f, 500f, baseRect, zoom = 5.0f, panX = -500f, panY = -800f)
        assertEquals(3.0f, t3.zoom, 1e-4f)
        assertEquals(-100f, t3.panX, 1e-4f)
        assertEquals(-500f, t3.panY, 1e-4f)
        val rect3 = PdfOverlayGeometry.applyTransform(baseRect, 1000f, 500f, t3)
        // Center (500, 250), scaled half-size (600, 750), pan (-100, -500) => [-200..1000, -1000..500]
        assertEquals(-200f, rect3.left, 0.01f)
        assertEquals(-1000f, rect3.top, 0.01f)
        assertEquals(1000f, rect3.right, 0.01f)
        assertEquals(500f, rect3.bottom, 0.01f)

        // Zoom step progression
        assertEquals(1.5f, PdfOverlayGeometry.nextZoomIn(1.0f), 1e-4f)
        assertEquals(2.0f, PdfOverlayGeometry.nextZoomIn(1.73f), 1e-4f)
        assertEquals(3.0f, PdfOverlayGeometry.nextZoomIn(3.0f), 1e-4f)
        assertEquals(1.5f, PdfOverlayGeometry.nextZoomOut(1.73f), 1e-4f)
        assertEquals(1.0f, PdfOverlayGeometry.nextZoomOut(1.0f), 1e-4f)
    }

    @Test
    fun pdfOverlayGeometry_hitTestsZoomedAndPannedMeasureBoxAccurately() {
        // Square bitmap (1000x1000) in square container (400x400): baseRect = [0..400, 0..400]
        val baseRect = PdfOverlayGeometry.computeImageDisplayRect(400f, 400f, 1000, 1000)
        val box1 = MeasureLayoutBox(
            measureNumber = 12,
            pageIndex = 0,
            systemIndex = 0,
            leftNorm = 0.10f,
            topNorm = 0.10f,
            rightNorm = 0.30f,
            bottomNorm = 0.25f
        )
        val box2 = MeasureLayoutBox(
            measureNumber = 13,
            pageIndex = 0,
            systemIndex = 0,
            leftNorm = 0.30f,
            topNorm = 0.10f,
            rightNorm = 0.50f,
            bottomNorm = 0.25f
        )

        // Zoom 2.5x: scaled size = 1000x1000, maxPan = 300px on both axes.
        // Pan (+200, +150): transformed rect = [200 - 500 + 200 .. 200 + 500 + 200] = [-100..900] in X,
        // and [200 - 500 + 150 .. 200 + 500 + 150] = [-150..850] in Y.
        val transform = PdfOverlayGeometry.clampPan(
            containerWidth = 400f,
            containerHeight = 400f,
            baseImageRect = baseRect,
            zoom = 2.5f,
            panX = 200f,
            panY = 150f
        )
        val transformedRect = PdfOverlayGeometry.applyTransform(baseRect, 400f, 400f, transform)
        assertEquals(-100f, transformedRect.left, 0.01f)
        assertEquals(-150f, transformedRect.top, 0.01f)
        assertEquals(900f, transformedRect.right, 0.01f)
        assertEquals(850f, transformedRect.bottom, 0.01f)

        // box1 mapped into transformedRect: X in [0..200], Y in [-50..100]
        // box2 mapped into transformedRect: X in [200..400], Y in [-50..100]
        val hit1 = PdfOverlayGeometry.hitTestBox(listOf(box1, box2), 100f, 50f, transformedRect)
        assertEquals(12, hit1?.measureNumber)

        val hit2 = PdfOverlayGeometry.hitTestBox(listOf(box1, box2), 300f, 50f, transformedRect)
        assertEquals(13, hit2?.measureNumber)

        // Tap below both transformed boxes misses
        assertNull(PdfOverlayGeometry.hitTestBox(listOf(box1, box2), 100f, 160f, transformedRect))
    }

    @Test
    fun pdfOverlayGeometry_handlesNonFiniteTransformInputsSafely() {
        val baseRect = PdfOverlayGeometry.computeImageDisplayRect(400f, 400f, 1000, 1000)

        val clampedNan = PdfOverlayGeometry.clampPan(
            containerWidth = 400f,
            containerHeight = 400f,
            baseImageRect = baseRect,
            zoom = Float.NaN,
            panX = Float.POSITIVE_INFINITY,
            panY = Float.NEGATIVE_INFINITY
        )
        assertEquals(PdfViewportTransform(zoom = 1.0f, panX = 0f, panY = 0f), clampedNan)

        val clampedNanPan = PdfOverlayGeometry.clampPan(
            containerWidth = 400f,
            containerHeight = 400f,
            baseImageRect = baseRect,
            zoom = 2.0f,
            panX = Float.NaN,
            panY = Float.NaN
        )
        assertEquals(PdfViewportTransform(zoom = 2.0f, panX = 0f, panY = 0f), clampedNanPan)

        val transformed = PdfOverlayGeometry.applyTransform(
            baseRect = baseRect,
            containerWidth = 400f,
            containerHeight = 400f,
            transform = PdfViewportTransform(Float.NaN, Float.NaN, Float.POSITIVE_INFINITY)
        )
        assertEquals(baseRect, transformed)

        val zeroTransformed = PdfOverlayGeometry.applyTransform(
            baseRect = baseRect,
            containerWidth = Float.NaN,
            containerHeight = 400f,
            transform = PdfViewportTransform(2.0f, 10f, 10f)
        )
        assertEquals(PixelRect(0f, 0f, 0f, 0f), zeroTransformed)
    }
}
