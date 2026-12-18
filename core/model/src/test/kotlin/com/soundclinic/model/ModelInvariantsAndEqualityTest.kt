package com.soundclinic.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelInvariantsAndEqualityTest {

    @Test
    fun `TimeSignature computes beatsPerMeasure for standard meters`() {
        assertEquals(4.0, TimeSignature(4, 4).beatsPerMeasure, 1e-9)
        assertEquals(2.0, TimeSignature(2, 4).beatsPerMeasure, 1e-9)
        assertEquals(3.0, TimeSignature(6, 8).beatsPerMeasure, 1e-9)
        assertEquals(3.0, TimeSignature(3, 4).beatsPerMeasure, 1e-9)
        assertEquals(6.0, TimeSignature(12, 8).beatsPerMeasure, 1e-9)
        assertEquals(4.0, TimeSignature(2, 2).beatsPerMeasure, 1e-9)
    }

    @Test
    fun `TimeSignature rejects non-positive numerator or non-power-of-two denominator`() {
        assertThrows(IllegalArgumentException::class.java) { TimeSignature(0, 4) }
        assertThrows(IllegalArgumentException::class.java) { TimeSignature(-3, 4) }
        assertThrows(IllegalArgumentException::class.java) { TimeSignature(4, 0) }
        assertThrows(IllegalArgumentException::class.java) { TimeSignature(4, -4) }
        assertThrows(IllegalArgumentException::class.java) { TimeSignature(4, 3) }
        assertThrows(IllegalArgumentException::class.java) { TimeSignature(6, 6) }
    }

    @Test
    fun `ScorePart validates id, name, midiChannel, and midiProgram`() {
        val valid = ScorePart(id = "P1", name = "Soprano", shortName = "S.", midiChannel = 15, midiProgram = 127)
        assertEquals("G", valid.clef)
        assertEquals(0, valid.octaveShift)
        assertEquals(false, valid.isPercussion)

        assertThrows(IllegalArgumentException::class.java) { ScorePart(id = "  ", name = "Soprano", shortName = "S.") }
        assertThrows(IllegalArgumentException::class.java) { ScorePart(id = "P1", name = "", shortName = "S.") }
        assertThrows(IllegalArgumentException::class.java) { ScorePart(id = "P1", name = "Soprano", shortName = "S.", midiChannel = -1) }
        assertThrows(IllegalArgumentException::class.java) { ScorePart(id = "P1", name = "Soprano", shortName = "S.", midiChannel = 16) }
        assertThrows(IllegalArgumentException::class.java) { ScorePart(id = "P1", name = "Soprano", shortName = "S.", midiProgram = -1) }
        assertThrows(IllegalArgumentException::class.java) { ScorePart(id = "P1", name = "Soprano", shortName = "S.", midiProgram = 128) }
    }

    @Test
    fun `NoteEvent validates boundaries`() {
        val low = NoteEvent(partId = "P1", measureNumber = 1, beatInMeasure = 0.0, startSec = 0.0, durationSec = 0.0, midiPitch = 0)
        val high = NoteEvent(partId = "P1", measureNumber = 99, beatInMeasure = 3.5, startSec = 120.0, durationSec = 0.5, midiPitch = 127)
        assertEquals(0, low.midiPitch)
        assertEquals(127, high.midiPitch)

        assertThrows(IllegalArgumentException::class.java) {
            NoteEvent(partId = "", measureNumber = 1, beatInMeasure = 0.0, startSec = 0.0, durationSec = 0.5, midiPitch = 60)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NoteEvent(partId = "P1", measureNumber = 0, beatInMeasure = 0.0, startSec = 0.0, durationSec = 0.5, midiPitch = 60)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NoteEvent(partId = "P1", measureNumber = 1, beatInMeasure = -0.1, startSec = 0.0, durationSec = 0.5, midiPitch = 60)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NoteEvent(partId = "P1", measureNumber = 1, beatInMeasure = 0.0, startSec = -0.01, durationSec = 0.5, midiPitch = 60)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NoteEvent(partId = "P1", measureNumber = 1, beatInMeasure = 0.0, startSec = 0.0, durationSec = -0.1, midiPitch = 60)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NoteEvent(partId = "P1", measureNumber = 1, beatInMeasure = 0.0, startSec = 0.0, durationSec = 0.5, midiPitch = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NoteEvent(partId = "P1", measureNumber = 1, beatInMeasure = 0.0, startSec = 0.0, durationSec = 0.5, midiPitch = 128)
        }
    }

    @Test
    fun `MeasureInfo validates boundaries`() {
        val ts = TimeSignature(4, 4)
        val valid = MeasureInfo(
            number = 1,
            startSec = 0.0,
            durationSec = 2.0,
            timeSignature = ts,
            tempoBpm = 120.0,
            keyFifths = -7,
            pageIndex = 0,
            systemIndex = 0,
            widthTenths = 250.0
        )
        assertEquals(1, valid.number)
        assertEquals(-7, valid.keyFifths)

        assertThrows(IllegalArgumentException::class.java) { MeasureInfo(0, 0.0, 2.0, ts, 120.0) }
        assertThrows(IllegalArgumentException::class.java) { MeasureInfo(1, -0.5, 2.0, ts, 120.0) }
        assertThrows(IllegalArgumentException::class.java) { MeasureInfo(1, 0.0, 0.0, ts, 120.0) }
        assertThrows(IllegalArgumentException::class.java) { MeasureInfo(1, 0.0, 2.0, ts, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { MeasureInfo(1, 0.0, 2.0, ts, 120.0, keyFifths = -8) }
        assertThrows(IllegalArgumentException::class.java) { MeasureInfo(1, 0.0, 2.0, ts, 120.0, keyFifths = 8) }
        assertThrows(IllegalArgumentException::class.java) { MeasureInfo(1, 0.0, 2.0, ts, 120.0, pageIndex = -1) }
        assertThrows(IllegalArgumentException::class.java) { MeasureInfo(1, 0.0, 2.0, ts, 120.0, systemIndex = -1) }
        assertThrows(IllegalArgumentException::class.java) { MeasureInfo(1, 0.0, 2.0, ts, 120.0, widthTenths = 0.0) }
    }

    @Test
    fun `MeasureLayoutBox validates normalized coordinates and ordering`() {
        val valid = MeasureLayoutBox(1, 0, 0, 0.0f, 0.0f, 1.0f, 1.0f)
        assertEquals(1, valid.measureNumber)

        assertThrows(IllegalArgumentException::class.java) { MeasureLayoutBox(0, 0, 0, 0.1f, 0.1f, 0.5f, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { MeasureLayoutBox(1, -1, 0, 0.1f, 0.1f, 0.5f, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { MeasureLayoutBox(1, 0, -1, 0.1f, 0.1f, 0.5f, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { MeasureLayoutBox(1, 0, 0, -0.1f, 0.1f, 0.5f, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { MeasureLayoutBox(1, 0, 0, 0.1f, 0.1f, 1.1f, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { MeasureLayoutBox(1, 0, 0, 0.5f, 0.1f, 0.5f, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { MeasureLayoutBox(1, 0, 0, 0.6f, 0.1f, 0.5f, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { MeasureLayoutBox(1, 0, 0, 0.1f, 0.5f, 0.5f, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { MeasureLayoutBox(1, 0, 0, 0.1f, 0.6f, 0.5f, 0.5f) }
    }

    @Test
    fun `ScoreDocument validates totalDurationSec`() {
        val doc = ScoreDocument(
            title = "Test Piece",
            format = ScoreFormat.MUSIC_XML,
            parts = emptyList(),
            measures = emptyList(),
            notes = emptyList(),
            totalDurationSec = 0.0
        )
        assertEquals(ScoreFormat.MUSIC_XML, doc.format)

        assertThrows(IllegalArgumentException::class.java) {
            ScoreDocument(
                title = "Invalid",
                format = ScoreFormat.MIDI,
                parts = emptyList(),
                measures = emptyList(),
                notes = emptyList(),
                totalDurationSec = -1.0
            )
        }
    }

    @Test
    fun `ScoreTimelineFrame validates chroma size and compares arrays by content`() {
        val a = ScoreTimelineFrame(
            timeSec = 1.0,
            measureNumber = 2,
            beatInMeasure = 0.5,
            chroma = FloatArray(12) { it / 12f },
            activeMidiPitches = intArrayOf(60, 64, 67),
            isAllRest = false
        )
        val b = ScoreTimelineFrame(
            timeSec = 1.0,
            measureNumber = 2,
            beatInMeasure = 0.5,
            chroma = FloatArray(12) { it / 12f },
            activeMidiPitches = intArrayOf(60, 64, 67),
            isAllRest = false
        )
        val c = b.copy(activeMidiPitches = intArrayOf(60, 63, 67))

        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)

        assertThrows(IllegalArgumentException::class.java) {
            ScoreTimelineFrame(0.0, 1, 0.0, FloatArray(11), intArrayOf(), true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ScoreTimelineFrame(-0.1, 1, 0.0, FloatArray(12), intArrayOf(), true)
        }
    }

    @Test
    fun `ChordSlice and ScoreReferenceTimeline validate invariants and compare arrays by content`() {
        val sliceA = ChordSlice(
            startSec = 0.0,
            endSec = 1.5,
            measureNumber = 1,
            beatInMeasure = 0.0,
            expectedPitches = intArrayOf(60, 64, 67),
            partByPitch = mapOf(60 to listOf("P1"))
        )
        val sliceB = ChordSlice(
            startSec = 0.0,
            endSec = 1.5,
            measureNumber = 1,
            beatInMeasure = 0.0,
            expectedPitches = intArrayOf(60, 64, 67),
            partByPitch = mapOf(60 to listOf("P1"))
        )
        assertEquals(sliceA, sliceB)
        assertEquals(sliceA.hashCode(), sliceB.hashCode())
        assertNotEquals(sliceA, sliceB.copy(expectedPitches = intArrayOf(60, 65, 67)))

        assertThrows(IllegalArgumentException::class.java) {
            ChordSlice(2.0, 1.5, 1, 0.0, intArrayOf(60), emptyMap())
        }

        val timelineA = ScoreReferenceTimeline(
            hopSec = 0.05,
            frames = emptyList(),
            chordSlices = listOf(sliceA),
            onsetTimesSec = doubleArrayOf(0.0, 0.5, 1.0),
            measureOnsetTimesSec = mapOf(1 to 0.0)
        )
        val timelineB = ScoreReferenceTimeline(
            hopSec = 0.05,
            frames = emptyList(),
            chordSlices = listOf(sliceB),
            onsetTimesSec = doubleArrayOf(0.0, 0.5, 1.0),
            measureOnsetTimesSec = mapOf(1 to 0.0)
        )
        assertEquals(timelineA, timelineB)
        assertEquals(timelineA.hashCode(), timelineB.hashCode())
        assertNotEquals(timelineA, timelineB.copy(onsetTimesSec = doubleArrayOf(0.0, 0.6, 1.0)))

        assertThrows(IllegalArgumentException::class.java) {
            ScoreReferenceTimeline(0.0, emptyList(), emptyList(), doubleArrayOf(), emptyMap())
        }
    }

    @Test
    fun `AudioBuffer computes durationSec, validates sampleRate, and compares samples by content`() {
        val bufA = AudioBuffer(samples = floatArrayOf(0.0f, 0.5f, -0.5f, 0.25f), sampleRate = 4, sourceFileName = "take1.wav")
        val bufB = AudioBuffer(samples = floatArrayOf(0.0f, 0.5f, -0.5f, 0.25f), sampleRate = 4, sourceFileName = "take1.wav")
        val bufC = AudioBuffer(samples = floatArrayOf(0.0f, 0.5f, -0.5f, 0.0f), sampleRate = 4, sourceFileName = "take1.wav")

        assertEquals(1.0, bufA.durationSec, 1e-9)
        assertEquals(bufA, bufB)
        assertEquals(bufA.hashCode(), bufB.hashCode())
        assertNotEquals(bufA, bufC)

        assertThrows(IllegalArgumentException::class.java) {
            AudioBuffer(samples = floatArrayOf(), sampleRate = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AudioBuffer(samples = floatArrayOf(), sampleRate = -44100)
        }
    }

    @Test
    fun `ClinicIssue validates boundaries and compares expectedMidiPitches by content`() {
        val issueA = ClinicIssue(
            id = "iss-1",
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_FLAT,
            severity = IssueSeverity.WARNING,
            measureNumber = 12,
            beatInMeasure = 2.0,
            scoreStartSec = 24.0,
            scoreEndSec = 25.0,
            audioStartSec = 24.1,
            audioEndSec = 25.1,
            deviationCents = -26.5,
            expectedMidiPitches = intArrayOf(64, 68, 71),
            observedMidiPitch = 64,
            attributedParts = listOf("Alto"),
            attributionConfidence = AttributionConfidence.HIGH,
            titleJa = "ピッチ低下",
            detailJa = "第12小節で平均-26.5セント低め",
            adviceJa = "息の支えを保ち、第3音をわずかに高めに意識してください"
        )
        val issueB = issueA.copy(expectedMidiPitches = intArrayOf(64, 68, 71))
        val issueC = issueA.copy(expectedMidiPitches = intArrayOf(64, 67, 71))

        assertEquals(issueA, issueB)
        assertEquals(issueA.hashCode(), issueB.hashCode())
        assertNotEquals(issueA, issueC)

        assertThrows(IllegalArgumentException::class.java) { issueA.copy(id = " ") }
        assertThrows(IllegalArgumentException::class.java) { issueA.copy(scoreEndSec = 23.0) }
        assertThrows(IllegalArgumentException::class.java) { issueA.copy(audioEndSec = 24.0) }
        assertThrows(IllegalArgumentException::class.java) { issueA.copy(observedMidiPitch = 128) }
    }

    @Test
    fun `AnalysisConfig validates 0 less than warn less than crit thresholds`() {
        val defaultCfg = AnalysisConfig()
        assertTrue(defaultCfg.justIntonationTolerance)
        assertEquals(22.0, defaultCfg.harmonyWarnCents, 1e-9)
        assertEquals(35.0, defaultCfg.harmonyCritCents, 1e-9)
        assertEquals(50.0, defaultCfg.spreadWarnMs, 1e-9)
        assertEquals(80.0, defaultCfg.spreadCritMs, 1e-9)

        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(harmonyWarnCents = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(harmonyWarnCents = 35.0, harmonyCritCents = 35.0) }
        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(harmonyWarnCents = 40.0, harmonyCritCents = 35.0) }
        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(rhythmWarnMs = -5.0) }
        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(rhythmWarnMs = 80.0, rhythmCritMs = 80.0) }
        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(tempoDriftWarnPct = 9.0, tempoDriftCritPct = 8.0) }
        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(spreadWarnMs = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(spreadWarnMs = -10.0) }
        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(spreadWarnMs = 80.0, spreadCritMs = 80.0) }
        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(spreadWarnMs = 95.0, spreadCritMs = 80.0) }
        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(spreadWarnMs = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { AnalysisConfig(spreadCritMs = Double.POSITIVE_INFINITY) }
    }

    @Test
    fun `AnalysisConfig fromSensitivity produces strictly ordered presets`() {
        val strict = AnalysisConfig.fromSensitivity(AnalysisSensitivity.STRICT, justIntonationTolerance = false)
        assertEquals(false, strict.justIntonationTolerance)
        assertEquals(18.0, strict.harmonyWarnCents, 1e-9)
        assertEquals(28.0, strict.harmonyCritCents, 1e-9)
        assertEquals(35.0, strict.rhythmWarnMs, 1e-9)
        assertEquals(65.0, strict.rhythmCritMs, 1e-9)
        assertEquals(3.0, strict.tempoDriftWarnPct, 1e-9)
        assertEquals(6.0, strict.tempoDriftCritPct, 1e-9)
        assertEquals(42.0, strict.spreadWarnMs, 1e-9)
        assertEquals(70.0, strict.spreadCritMs, 1e-9)

        val standard = AnalysisConfig.fromSensitivity(AnalysisSensitivity.STANDARD)
        assertEquals(AnalysisConfig(), standard)
        assertTrue(standard.justIntonationTolerance)

        val rehearsal = AnalysisConfig.fromSensitivity(AnalysisSensitivity.REHEARSAL, justIntonationTolerance = true)
        assertEquals(28.0, rehearsal.harmonyWarnCents, 1e-9)
        assertEquals(42.0, rehearsal.harmonyCritCents, 1e-9)
        assertEquals(60.0, rehearsal.rhythmWarnMs, 1e-9)
        assertEquals(100.0, rehearsal.rhythmCritMs, 1e-9)
        assertEquals(5.5, rehearsal.tempoDriftWarnPct, 1e-9)
        assertEquals(10.0, rehearsal.tempoDriftCritPct, 1e-9)
        assertEquals(75.0, rehearsal.spreadWarnMs, 1e-9)
        assertEquals(115.0, rehearsal.spreadCritMs, 1e-9)

        assertTrue(strict.harmonyWarnCents < standard.harmonyWarnCents && standard.harmonyWarnCents < rehearsal.harmonyWarnCents)
        assertTrue(strict.rhythmWarnMs < standard.rhythmWarnMs && standard.rhythmWarnMs < rehearsal.rhythmWarnMs)
        assertTrue(strict.tempoDriftWarnPct < standard.tempoDriftWarnPct && standard.tempoDriftWarnPct < rehearsal.tempoDriftWarnPct)
        assertTrue(strict.spreadWarnMs < standard.spreadWarnMs && standard.spreadWarnMs < rehearsal.spreadWarnMs)
    }

    @Test
    fun `AnalysisReport, AnalysisProgress, BeatAlignmentPoint, and MeasureDiagnostic validate invariants`() {
        val point = BeatAlignmentPoint(1.0, 1.02, 1, 2.0, 118.5, 0.92f)
        assertEquals(1, point.measureNumber)
        assertThrows(IllegalArgumentException::class.java) { BeatAlignmentPoint(-1.0, 0.0, 1, 0.0, 120.0, 0.5f) }
        assertThrows(IllegalArgumentException::class.java) { BeatAlignmentPoint(0.0, 0.0, 1, 0.0, 0.0, 0.5f) }

        val diag = MeasureDiagnostic(measureNumber = 1, pitchDriftCents = -12.0, localBpm = 119.0)
        assertEquals(1, diag.measureNumber)
        assertThrows(IllegalArgumentException::class.java) { MeasureDiagnostic(measureNumber = 0) }
        assertThrows(IllegalArgumentException::class.java) { MeasureDiagnostic(measureNumber = 1, localBpm = -10.0) }

        val report = AnalysisReport(
            id = "rep-1",
            mode = AnalysisMode.SCORE_GUIDED,
            scoreTitle = "Piece",
            audioFileName = "take.m4a",
            analysisDurationMs = 1500L,
            alignmentConfidence = 0.95f,
            overallPitchDriftCents = -4.2,
            averageBpm = 120.4,
            expectedBpm = 120.0,
            totalMeasures = 64,
            issues = emptyList(),
            measureDiagnostics = listOf(diag),
            alignmentCurve = listOf(point),
            pageLayouts = emptyList()
        )
        assertEquals(AnalysisMode.SCORE_GUIDED, report.mode)
        assertThrows(IllegalArgumentException::class.java) { report.copy(id = "") }
        assertThrows(IllegalArgumentException::class.java) { report.copy(analysisDurationMs = -1L) }
        assertThrows(IllegalArgumentException::class.java) { report.copy(alignmentConfidence = 1.01f) }
        assertThrows(IllegalArgumentException::class.java) { report.copy(totalMeasures = -1) }

        val progress = AnalysisProgress(AnalysisStage.DIAGNOSIS, 0.5f, 0.9f, "診断中")
        assertEquals(AnalysisStage.DIAGNOSIS, progress.stage)
        assertThrows(IllegalArgumentException::class.java) { AnalysisProgress(AnalysisStage.DIAGNOSIS, -0.1f, 0.5f, "x") }
        assertThrows(IllegalArgumentException::class.java) { AnalysisProgress(AnalysisStage.DIAGNOSIS, 0.5f, 1.1f, "x") }
    }

    @Test
    fun `Enums contain all expected values`() {
        assertEquals(4, ScoreFormat.entries.size)
        assertEquals(2, IssueCategory.entries.size)
        assertEquals(2, IssueSeverity.entries.size)
        assertEquals(11, IssueType.entries.size)
        assertEquals(4, AttributionConfidence.entries.size)
        assertEquals(5, AnalysisStage.entries.size)
        assertEquals(3, AnalysisMode.entries.size)
        assertEquals(3, AnalysisSensitivity.entries.size)
    }

    @Test
    fun `equals and hashCode honor signed zero contract across custom equals models`() {
        val framePos = ScoreTimelineFrame(0.0, 1, 0.0, FloatArray(12), intArrayOf(60), false)
        val frameNeg = ScoreTimelineFrame(-0.0, 1, 0.0, FloatArray(12), intArrayOf(60), false)
        assertNotEquals(framePos, frameNeg)
        assertNotEquals(framePos.hashCode(), frameNeg.hashCode())

        val frameChromaDiff = ScoreTimelineFrame(
            0.0,
            1,
            0.0,
            FloatArray(12) { if (it == 0) 1f else 0f },
            intArrayOf(60),
            false
        )
        assertNotEquals(framePos, frameChromaDiff)

        val slicePos = ChordSlice(0.0, 1.0, 1, 0.0, intArrayOf(60), emptyMap())
        val sliceNeg = ChordSlice(-0.0, 1.0, 1, 0.0, intArrayOf(60), emptyMap())
        assertNotEquals(slicePos, sliceNeg)
        assertNotEquals(slicePos.hashCode(), sliceNeg.hashCode())

        val issuePos = ClinicIssue(
            id = "iss-zero",
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_FLAT,
            severity = IssueSeverity.WARNING,
            measureNumber = 1,
            beatInMeasure = 0.0,
            scoreStartSec = 0.0,
            scoreEndSec = 1.0,
            audioStartSec = 0.0,
            audioEndSec = 1.0,
            deviationCents = 0.0,
            deviationMs = 0.0,
            titleJa = "テスト",
            detailJa = "詳細",
            adviceJa = "助言"
        )
        val issueNegBeat = issuePos.copy(beatInMeasure = -0.0)
        val issueNegCents = issuePos.copy(deviationCents = -0.0)
        assertNotEquals(issuePos, issueNegBeat)
        assertNotEquals(issuePos.hashCode(), issueNegBeat.hashCode())
        assertNotEquals(issuePos, issueNegCents)
        assertNotEquals(issuePos.hashCode(), issueNegCents.hashCode())
    }

    @Test
    fun `array and map element invariants reject NaN, Infinity, and out-of-range MIDI values`() {
        // AudioBuffer allows empty array but rejects NaN / Infinity samples
        val emptyBuf = AudioBuffer(floatArrayOf(), 44100)
        assertEquals(0.0, emptyBuf.durationSec, 1e-9)
        assertThrows(IllegalArgumentException::class.java) {
            AudioBuffer(floatArrayOf(0.0f, Float.NaN), 44100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AudioBuffer(floatArrayOf(Float.POSITIVE_INFINITY), 44100)
        }

        // ScoreTimelineFrame chroma & activeMidiPitches validation
        assertThrows(IllegalArgumentException::class.java) {
            ScoreTimelineFrame(0.0, 1, 0.0, FloatArray(12) { -0.1f }, intArrayOf(), true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ScoreTimelineFrame(0.0, 1, 0.0, FloatArray(12) { if (it == 3) Float.NaN else 0f }, intArrayOf(), true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ScoreTimelineFrame(0.0, 1, 0.0, FloatArray(12), intArrayOf(-1), false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ScoreTimelineFrame(0.0, 1, 0.0, FloatArray(12), intArrayOf(128), false)
        }

        // ChordSlice expectedPitches & partByPitch keys validation
        assertThrows(IllegalArgumentException::class.java) {
            ChordSlice(0.0, 1.0, 1, 0.0, intArrayOf(128), emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChordSlice(0.0, 1.0, 1, 0.0, intArrayOf(60), mapOf(-1 to listOf("P1")))
        }

        // ScoreReferenceTimeline onsetTimesSec & measureOnsetTimesSec validation
        assertThrows(IllegalArgumentException::class.java) {
            ScoreReferenceTimeline(0.05, emptyList(), emptyList(), doubleArrayOf(-0.1), emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            ScoreReferenceTimeline(0.05, emptyList(), emptyList(), doubleArrayOf(Double.NaN), emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            ScoreReferenceTimeline(0.05, emptyList(), emptyList(), doubleArrayOf(), mapOf(0 to 0.0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ScoreReferenceTimeline(0.05, emptyList(), emptyList(), doubleArrayOf(), mapOf(1 to Double.POSITIVE_INFINITY))
        }
    }

    @Test
    fun `ClinicIssue and AnalysisReport validate optional numeric fields and titleJa`() {
        val baseIssue = ClinicIssue(
            id = "iss-opt",
            category = IssueCategory.RHYTHM,
            type = IssueType.RHYTHM_RUSHING,
            severity = IssueSeverity.CRITICAL,
            measureNumber = 4,
            beatInMeasure = 1.0,
            scoreStartSec = 6.0,
            scoreEndSec = 7.0,
            audioStartSec = 5.9,
            audioEndSec = 6.9,
            titleJa = "テンポ走り",
            detailJa = "詳細",
            adviceJa = "助言"
        )
        assertThrows(IllegalArgumentException::class.java) { baseIssue.copy(deviationCents = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { baseIssue.copy(deviationMs = Double.POSITIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { baseIssue.copy(localBpm = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { baseIssue.copy(localBpm = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { baseIssue.copy(expectedBpm = -120.0) }
        assertThrows(IllegalArgumentException::class.java) { baseIssue.copy(expectedMidiPitches = intArrayOf(60, 128)) }
        assertThrows(IllegalArgumentException::class.java) { baseIssue.copy(titleJa = "   ") }

        val baseReport = AnalysisReport(
            id = "rep-opt",
            mode = AnalysisMode.AUDIO_ONLY,
            scoreTitle = "",
            audioFileName = "take.m4a",
            analysisDurationMs = 100L,
            alignmentConfidence = 0.5f,
            overallPitchDriftCents = null,
            averageBpm = null,
            expectedBpm = null,
            totalMeasures = 0,
            issues = emptyList(),
            measureDiagnostics = emptyList(),
            alignmentCurve = emptyList(),
            pageLayouts = emptyList()
        )
        assertThrows(IllegalArgumentException::class.java) { baseReport.copy(overallPitchDriftCents = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { baseReport.copy(overallPitchDriftCents = Double.NEGATIVE_INFINITY) }
        assertThrows(IllegalArgumentException::class.java) { baseReport.copy(averageBpm = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { baseReport.copy(averageBpm = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { baseReport.copy(expectedBpm = -60.0) }
    }

    @Test
    fun `ClinicIssue isMixedHighLow and AudioVisualContour validate invariants and defaults`() {
        val baseIssue = ClinicIssue(
            id = "iss-mixed",
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_UNISON_SPREAD,
            severity = IssueSeverity.WARNING,
            measureNumber = 1,
            beatInMeasure = 0.0,
            scoreStartSec = 0.0,
            scoreEndSec = 1.0,
            audioStartSec = 0.0,
            audioEndSec = 1.0,
            titleJa = "高低混在",
            detailJa = "詳細",
            adviceJa = "助言"
        )
        assertFalse(baseIssue.isMixedHighLow)
        val mixedIssue = baseIssue.copy(isMixedHighLow = true)
        assertTrue(mixedIssue.isMixedHighLow)
        assertNotEquals(baseIssue, mixedIssue)
        assertNotEquals(baseIssue.hashCode(), mixedIssue.hashCode())

        val contour = AudioVisualContour(
            hopSec = 0.05,
            scoreSecPoints = listOf(0.0f, 0.05f, 0.10f),
            rmsEnvelope = listOf(0.0f, 0.5f, 1.0f),
            dominantMidiPitches = listOf(Float.NaN, 60.0f, 64.2f),
            pitchConfidence = listOf(0.0f, 0.85f, 0.92f)
        )
        assertEquals(3, contour.scoreSecPoints.size)
        val contourEqual = contour.copy()
        assertEquals(contour, contourEqual)
        assertEquals(contour.hashCode(), contourEqual.hashCode())

        val reportWithNullContour = AnalysisReport(
            id = "rep-contour-null",
            mode = AnalysisMode.AUDIO_ONLY,
            scoreTitle = "Title",
            audioFileName = "a.wav",
            analysisDurationMs = 10L,
            alignmentConfidence = 0.8f,
            overallPitchDriftCents = null,
            averageBpm = 120.0,
            expectedBpm = 120.0,
            totalMeasures = 1,
            issues = emptyList(),
            measureDiagnostics = emptyList(),
            alignmentCurve = emptyList(),
            pageLayouts = emptyList()
        )
        assertNull(reportWithNullContour.visualContour)
        assertEquals(contour, reportWithNullContour.copy(visualContour = contour).visualContour)

        assertThrows(IllegalArgumentException::class.java) { contour.copy(hopSec = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { contour.copy(rmsEnvelope = listOf(0.0f, 0.5f)) }
        assertThrows(IllegalArgumentException::class.java) { contour.copy(rmsEnvelope = listOf(0.0f, 1.2f, 0.5f)) }
        assertThrows(IllegalArgumentException::class.java) { contour.copy(pitchConfidence = listOf(0.0f, -0.1f, 0.5f)) }
        assertThrows(IllegalArgumentException::class.java) {
            contour.copy(dominantMidiPitches = listOf(Float.NaN, 128.0f, 60.0f))
        }
    }
}
