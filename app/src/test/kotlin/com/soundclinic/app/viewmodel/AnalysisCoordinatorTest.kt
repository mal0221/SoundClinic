package com.soundclinic.app.viewmodel

import com.soundclinic.model.AnalysisMode
import com.soundclinic.model.AnalysisProgress
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AnalysisStage
import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.BeatAlignmentPoint
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.ScorePart
import com.soundclinic.model.TimeSignature
import com.soundclinic.score.GrayscalePage
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AnalysisCoordinatorTest {

    private val coordinator = AnalysisCoordinator()

    @Test
    fun scoreGuidedPipeline_emitsAllFiveStagesMonotonically_andProducesValidReport() = runBlocking {
        val score = buildSyntheticQuartetScore()
        val syntheticAudio48k = synthesizePerformanceAudio(
            score = score,
            sampleRate = 48_000,
            // Deliberately drop measure 2 by -42 cents so harmony diagnosis produces real issues.
            measureDetuneCents = mapOf(2 to -42.0)
        )

        val progressEvents = ArrayList<AnalysisProgress>()
        val outcome = coordinator.execute(
            scoreDocument = score,
            decodeAudio = { syntheticAudio48k },
            onProgress = { progressEvents.add(it) }
        )

        // All 5 stages must be visited in order with monotonically non-decreasing overallProgress.
        val distinctStages = progressEvents.map { it.stage }.distinct()
        assertEquals(
            listOf(
                AnalysisStage.SCORE_PARSING,
                AnalysisStage.AUDIO_DECODING,
                AnalysisStage.FEATURE_EXTRACTION,
                AnalysisStage.TIME_ALIGNMENT,
                AnalysisStage.DIAGNOSIS
            ),
            distinctStages
        )
        assertTrue("Expected at least 5 progress updates", progressEvents.size >= 5)
        for (i in 1 until progressEvents.size) {
            assertTrue(
                "overallProgress must be monotonically non-decreasing: " +
                    "${progressEvents[i - 1].overallProgress} -> ${progressEvents[i].overallProgress}",
                progressEvents[i].overallProgress >= progressEvents[i - 1].overallProgress
            )
            assertTrue(
                "stage ordinal must be monotonically non-decreasing",
                progressEvents[i].stage.ordinal >= progressEvents[i - 1].stage.ordinal
            )
        }
        assertEquals(1.0f, progressEvents.last().overallProgress, 1e-4f)

        // Audio must be resampled to 16 kHz mono and retained for A/B playback.
        assertEquals(16_000, outcome.audio16k.sampleRate)
        assertTrue(outcome.audio16k.durationSec > 7.5)

        // Report must reflect SCORE_GUIDED mode with measure diagnostics and mapped layouts.
        val report = outcome.report
        assertEquals(AnalysisMode.SCORE_GUIDED, report.mode)
        assertEquals(score.measures.size, report.totalMeasures)
        assertEquals(score.measures.size, report.measureDiagnostics.size)
        assertTrue("Expected non-empty page layouts from score", report.pageLayouts.isNotEmpty())
        assertNotNull(outcome.scoreDocument)
        assertTrue(
            "Expected alignment confidence > 0.5 for aligned synthetic audio, was ${report.alignmentConfidence}",
            report.alignmentConfidence > 0.5f
        )
        assertTrue(
            "Expected at least one diagnostic issue for -42c detuned measure 2",
            report.issues.isNotEmpty()
        )
    }

    @Test
    fun audioOnlyWithPdfPipeline_detectsRenderedLayouts_andNeverFabricatesWrongNotes() = runBlocking {
        val scoreForAudio = buildSyntheticQuartetScore()
        val audio16k = synthesizePerformanceAudio(
            score = scoreForAudio,
            sampleRate = 16_000,
            measureDetuneCents = emptyMap()
        )
        val syntheticPdfPage = buildSyntheticScorePage(width = 400, height = 560)
        var extractCallCount = 0

        val outcome = coordinator.execute(
            scoreDocument = null,
            pdfPageCount = 1,
            extractPdfGrayscalePages = { pageCount ->
                extractCallCount++
                assertEquals(1, pageCount)
                listOf(syntheticPdfPage)
            },
            decodeAudio = { audio16k },
            userBpmHint = 120.0
        )

        assertEquals(1, extractCallCount)
        assertNull(outcome.scoreDocument)
        val report = outcome.report
        assertEquals(AnalysisMode.AUDIO_ONLY_WITH_PDF, report.mode)
        assertTrue("Expected detected PDF measure layout boxes", report.pageLayouts.isNotEmpty())
        assertTrue(
            "Audio-only with PDF must never fabricate HARMONY_WRONG_TONE",
            report.issues.none { it.type == IssueType.HARMONY_WRONG_TONE }
        )
        assertTrue(
            "Audio-only with PDF must never fabricate HARMONY_MISSING_TONE",
            report.issues.none { it.type == IssueType.HARMONY_MISSING_TONE }
        )
        assertTrue(
            "Audio-only with PDF must never fabricate per-part attributions",
            report.issues.all { it.attributedParts.isEmpty() }
        )
    }

    @Test
    fun audioOnlyPipeline_runsCleanlyWithoutScoreOrPdf() = runBlocking {
        val scoreForAudio = buildSyntheticQuartetScore()
        val audio = synthesizePerformanceAudio(
            score = scoreForAudio,
            sampleRate = 22_050,
            measureDetuneCents = emptyMap()
        )

        val progressEvents = ArrayList<AnalysisProgress>()
        val outcome = coordinator.execute(
            scoreDocument = null,
            pdfPageCount = 0,
            decodeAudio = { audio },
            userBpmHint = 120.0,
            onProgress = { progressEvents.add(it) }
        )

        assertNull(outcome.scoreDocument)
        assertEquals(16_000, outcome.audio16k.sampleRate)
        assertEquals(AnalysisMode.AUDIO_ONLY, outcome.report.mode)
        assertTrue(outcome.report.pageLayouts.isEmpty())
        assertTrue(outcome.report.totalMeasures >= 1)
        assertTrue(outcome.report.issues.none { it.type == IssueType.HARMONY_WRONG_TONE })
        assertEquals(1.0f, progressEvents.last().overallProgress, 1e-4f)
    }

    @Test
    fun cancellationDuringPipeline_rethrowsCancellationException() = runBlocking {
        var caughtCancellation = false

        val job = async {
            try {
                coordinator.execute(
                    scoreDocument = buildSyntheticQuartetScore(),
                    decodeAudio = {
                        delay(5_000)
                        AudioBuffer(FloatArray(16_000), 16_000, "never.wav")
                    }
                )
                fail("Expected CancellationException to be thrown")
            } catch (e: CancellationException) {
                caughtCancellation = true
                throw e
            }
        }

        delay(50)
        job.cancelAndJoin()

        assertTrue("CancellationException must propagate cleanly without being swallowed", caughtCancellation)
    }

    @Test
    fun computePlaybackWindow_appliesPaddingAndClampsBoundariesSafely() {
        val score = buildSyntheticQuartetScore() // 4 measures x 2.0s = 8.0s total
        val report = AnalysisReport(
            id = "rep-1",
            mode = AnalysisMode.SCORE_GUIDED,
            scoreTitle = score.title,
            audioFileName = "rehearsal.m4a",
            analysisDurationMs = 120L,
            alignmentConfidence = 0.92f,
            overallPitchDriftCents = -4.0,
            averageBpm = 120.0,
            expectedBpm = 120.0,
            totalMeasures = 4,
            issues = emptyList(),
            measureDiagnostics = emptyList(),
            alignmentCurve = listOf(
                BeatAlignmentPoint(0.0, 0.5, 1, 0.0, 120.0, 0.95f),
                BeatAlignmentPoint(2.0, 2.5, 2, 0.0, 120.0, 0.95f),
                BeatAlignmentPoint(4.0, 4.5, 3, 0.0, 120.0, 0.95f),
                BeatAlignmentPoint(6.0, 6.5, 4, 0.0, 120.0, 0.95f),
                BeatAlignmentPoint(8.0, 8.5, 4, 4.0, 120.0, 0.95f)
            ),
            pageLayouts = emptyList()
        )

        // 1. Mid-song issue: receives exact 0.4s lead-in and 0.5s tail padding.
        val midIssue = ClinicIssue(
            id = "mid",
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_FLAT,
            severity = IssueSeverity.WARNING,
            measureNumber = 2,
            beatInMeasure = 1.0,
            scoreStartSec = 2.5,
            scoreEndSec = 3.5,
            audioStartSec = 3.0,
            audioEndSec = 4.0,
            deviationCents = -28.0,
            titleJa = "音程低下",
            detailJa = "詳細",
            adviceJa = "助言"
        )
        val midWindow = coordinator.computePlaybackWindow(
            issue = midIssue,
            measureNumber = 2,
            report = report,
            score = score,
            audioDurationSec = 9.0
        )
        assertEquals(2.6, midWindow.audioStartSec, 1e-6)
        assertEquals(4.5, midWindow.audioEndSec, 1e-6)
        assertEquals(2.1, midWindow.scoreStartSec, 1e-6)
        assertEquals(4.0, midWindow.scoreEndSec, 1e-6)

        // 2. Issue near start (0.1s): lead-in clamped cleanly to >= 0.0.
        val startIssue = midIssue.copy(
            id = "start",
            measureNumber = 1,
            scoreStartSec = 0.1,
            scoreEndSec = 0.6,
            audioStartSec = 0.1,
            audioEndSec = 0.6
        )
        val startWindow = coordinator.computePlaybackWindow(
            issue = startIssue,
            measureNumber = 1,
            report = report,
            score = score,
            audioDurationSec = 9.0
        )
        assertEquals(0.0, startWindow.audioStartSec, 1e-6)
        assertEquals(1.1, startWindow.audioEndSec, 1e-6)
        assertEquals(0.0, startWindow.scoreStartSec, 1e-6)
        assertEquals(1.1, startWindow.scoreEndSec, 1e-6)

        // 3. Issue near end: tail clamped cleanly to <= recording / score duration.
        val endIssue = midIssue.copy(
            id = "end",
            measureNumber = 4,
            scoreStartSec = 7.4,
            scoreEndSec = 7.9,
            audioStartSec = 8.3,
            audioEndSec = 8.9
        )
        val endWindow = coordinator.computePlaybackWindow(
            issue = endIssue,
            measureNumber = 4,
            report = report,
            score = score,
            audioDurationSec = 9.0
        )
        assertEquals(7.9, endWindow.audioStartSec, 1e-6)
        assertEquals(9.0, endWindow.audioEndSec, 1e-6)
        assertEquals(7.0, endWindow.scoreStartSec, 1e-6)
        assertEquals(8.0, endWindow.scoreEndSec, 1e-6)

        // 4. Measure-only selection (issue == null): interpolates through alignmentCurve (+0.5s offset).
        val measureWindow = coordinator.computePlaybackWindow(
            issue = null,
            measureNumber = 3,
            report = report,
            score = score,
            audioDurationSec = 9.0
        )
        // Measure 3 score is [4.0, 6.0], aligned audio is [4.5, 6.5]; padded -> audio [4.1, 7.0], score [3.6, 6.5].
        assertEquals(4.1, measureWindow.audioStartSec, 1e-6)
        assertEquals(7.0, measureWindow.audioEndSec, 1e-6)
        assertEquals(3.6, measureWindow.scoreStartSec, 1e-6)
        assertEquals(6.5, measureWindow.scoreEndSec, 1e-6)
    }

    @Test
    fun computePlaybackWindow_handlesZeroDurationAndMalformedInputsSafely() {
        val emptyScore = ScoreDocument(
            title = "Empty",
            format = ScoreFormat.MUSIC_XML,
            parts = emptyList(),
            measures = emptyList(),
            notes = emptyList(),
            totalDurationSec = 0.0
        )
        val report = AnalysisReport(
            id = "rep-zero",
            mode = AnalysisMode.SCORE_GUIDED,
            scoreTitle = "Empty",
            audioFileName = "empty.wav",
            analysisDurationMs = 1L,
            alignmentConfidence = 0f,
            overallPitchDriftCents = null,
            averageBpm = null,
            expectedBpm = null,
            totalMeasures = 0,
            issues = emptyList(),
            measureDiagnostics = emptyList(),
            alignmentCurve = emptyList(),
            pageLayouts = emptyList()
        )
        val dummyIssue = ClinicIssue(
            id = "zero-issue",
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_FLAT,
            severity = IssueSeverity.WARNING,
            measureNumber = 1,
            beatInMeasure = 0.0,
            scoreStartSec = 1.0,
            scoreEndSec = 2.0,
            audioStartSec = 1.0,
            audioEndSec = 2.0,
            titleJa = "音程低下",
            detailJa = "",
            adviceJa = ""
        )

        // Explicit audioDurationSec == 0.0 and 0-duration score must clamp strictly to 0.0..0.0.
        val zeroWindow = coordinator.computePlaybackWindow(
            issue = dummyIssue,
            measureNumber = 1,
            report = report,
            score = emptyScore,
            audioDurationSec = 0.0
        )
        assertEquals(0.0, zeroWindow.audioStartSec, 1e-9)
        assertEquals(0.0, zeroWindow.audioEndSec, 1e-9)
        assertEquals(0.0, zeroWindow.scoreStartSec, 1e-9)
        assertEquals(0.0, zeroWindow.scoreEndSec, 1e-9)

        // Inverted bounds (start > end) and NaN bounds in padAndClampRange must normalize safely.
        val inverted = coordinator.padAndClampRange(rawStartSec = 5.0, rawEndSec = 3.0, maxDurationSec = 10.0)
        assertEquals(2.6, inverted.first, 1e-6)
        assertEquals(5.5, inverted.second, 1e-6)

        val nanRange = coordinator.padAndClampRange(rawStartSec = Double.NaN, rawEndSec = Double.POSITIVE_INFINITY, maxDurationSec = 10.0)
        assertEquals(0.0, nanRange.first, 1e-6)
        assertTrue(nanRange.second > 0.0 && nanRange.second <= 10.0)

        val zeroMax = coordinator.padAndClampRange(rawStartSec = 1.0, rawEndSec = 2.0, maxDurationSec = 0.0)
        assertEquals(0.0, zeroMax.first, 1e-9)
        assertEquals(0.0, zeroMax.second, 1e-9)
    }

    @Test
    fun sanitizeProgress_handlesNanAndInfinityWithoutViolatingInvariants() {
        val p1 = coordinator.sanitizeProgress(
            stage = AnalysisStage.FEATURE_EXTRACTION,
            stageProgress = Float.NaN,
            overallProgress = Float.NaN,
            minOverall = 0.35f,
            messageJa = "特徴抽出中"
        )
        assertEquals(0.0f, p1.stageProgress, 1e-6f)
        assertEquals(0.35f, p1.overallProgress, 1e-6f)

        val p2 = coordinator.sanitizeProgress(
            stage = AnalysisStage.DIAGNOSIS,
            stageProgress = Float.POSITIVE_INFINITY,
            overallProgress = Float.NEGATIVE_INFINITY,
            minOverall = 0.80f,
            messageJa = "診断中"
        )
        assertEquals(0.0f, p2.stageProgress, 1e-6f)
        assertEquals(0.80f, p2.overallProgress, 1e-6f)
    }

    @Test
    fun emptyScoreAndSilentAudio_completesGracefullyWithWarningsAndZeroIssues() = runBlocking {
        val emptyScore = ScoreDocument(
            title = "Empty Score",
            format = ScoreFormat.MUSIC_XML,
            parts = emptyList(),
            measures = emptyList(),
            notes = emptyList(),
            totalDurationSec = 0.0
        )
        val silentAudio = AudioBuffer(
            samples = FloatArray(16_000), // 1.0s digital silence
            sampleRate = 16_000,
            sourceFileName = "silence.wav"
        )

        val progressEvents = ArrayList<AnalysisProgress>()
        val outcome = coordinator.execute(
            scoreDocument = emptyScore,
            decodeAudio = { silentAudio },
            onProgress = { progressEvents.add(it) }
        )

        assertEquals(AnalysisMode.SCORE_GUIDED, outcome.report.mode)
        assertTrue("Expected empty issues for silent audio", outcome.report.issues.isEmpty())
        assertTrue("Expected warning explaining silent/empty input", outcome.report.warnings.isNotEmpty())
        assertEquals(1.0f, progressEvents.last().overallProgress, 1e-4f)
    }

    @Test
    fun computeMeasureRangeWindow_mapsNormalAndReversedRangesWithAlignmentCurve() {
        val score = buildSyntheticQuartetScore() // 4 measures x 2.0s = 8.0s total
        val report = AnalysisReport(
            id = "rep-range",
            mode = AnalysisMode.SCORE_GUIDED,
            scoreTitle = score.title,
            audioFileName = "rehearsal.m4a",
            analysisDurationMs = 100L,
            alignmentConfidence = 0.94f,
            overallPitchDriftCents = -2.0,
            averageBpm = 120.0,
            expectedBpm = 120.0,
            totalMeasures = 4,
            issues = emptyList(),
            measureDiagnostics = emptyList(),
            alignmentCurve = listOf(
                BeatAlignmentPoint(0.0, 0.5, 1, 0.0, 120.0, 0.95f),
                BeatAlignmentPoint(2.0, 2.5, 2, 0.0, 120.0, 0.95f),
                BeatAlignmentPoint(4.0, 4.5, 3, 0.0, 120.0, 0.95f),
                BeatAlignmentPoint(6.0, 6.5, 4, 0.0, 120.0, 0.95f),
                BeatAlignmentPoint(8.0, 8.5, 4, 4.0, 120.0, 0.95f)
            ),
            pageLayouts = emptyList()
        )

        // 1. Normal 4-measure range (m.1..m.4): score [0.0, 8.0], aligned audio [0.5, 8.5].
        val fullRange = coordinator.computeMeasureRangeWindow(
            startMeasure = 1,
            endMeasure = 4,
            report = report,
            score = score,
            audioDurationSec = 9.0
        )
        assertEquals(0.0, fullRange.scoreStartSec, 1e-6)
        assertEquals(8.0, fullRange.scoreEndSec, 1e-6)
        assertEquals(0.5, fullRange.audioStartSec, 1e-6)
        assertEquals(8.5, fullRange.audioEndSec, 1e-6)

        // 2. Reversed range (end < start: m.3..m.2) normalizes cleanly to m.2..m.3.
        val reversed = coordinator.computeMeasureRangeWindow(
            startMeasure = 3,
            endMeasure = 2,
            report = report,
            score = score,
            audioDurationSec = 9.0
        )
        assertEquals(2.0, reversed.scoreStartSec, 1e-6)
        assertEquals(6.0, reversed.scoreEndSec, 1e-6)
        assertEquals(2.5, reversed.audioStartSec, 1e-6)
        assertEquals(6.5, reversed.audioEndSec, 1e-6)
    }

    @Test
    fun computeMeasureRangeWindow_capsSpanAt32MeasuresAndHandlesZeroDurationSafely() {
        val timeSig = TimeSignature(4, 4)
        val totalMeasures = 201
        val measures = (1..totalMeasures).map { num ->
            MeasureInfo(
                number = num,
                startSec = (num - 1) * 2.0,
                durationSec = 2.0,
                timeSignature = timeSig,
                tempoBpm = 120.0
            )
        }
        val longScore = ScoreDocument(
            title = "Long Choral Piece",
            format = ScoreFormat.MUSIC_XML,
            parts = listOf(ScorePart(id = "P1", name = "Soprano", shortName = "Sop")),
            measures = measures,
            notes = emptyList(),
            totalDurationSec = totalMeasures * 2.0
        )
        val alignmentCurve = listOf(
            BeatAlignmentPoint(0.0, 1.0, 1, 0.0, 120.0, 0.9f),
            BeatAlignmentPoint(totalMeasures * 2.0, totalMeasures * 2.0 + 1.0, totalMeasures, 4.0, 120.0, 0.9f)
        )
        val report = AnalysisReport(
            id = "rep-long",
            mode = AnalysisMode.SCORE_GUIDED,
            scoreTitle = longScore.title,
            audioFileName = "long.m4a",
            analysisDurationMs = 200L,
            alignmentConfidence = 0.9f,
            overallPitchDriftCents = 0.0,
            averageBpm = 120.0,
            expectedBpm = 120.0,
            totalMeasures = totalMeasures,
            issues = emptyList(),
            measureDiagnostics = emptyList(),
            alignmentCurve = alignmentCurve,
            pageLayouts = emptyList()
        )

        // Requesting m.1..m.201 must cap safely to 32 measures (m.1..m.32 = 64.0s).
        val capped = coordinator.computeMeasureRangeWindow(
            startMeasure = 1,
            endMeasure = 201,
            report = report,
            score = longScore,
            audioDurationSec = 410.0
        )
        assertEquals(0.0, capped.scoreStartSec, 1e-6)
        assertEquals(AnalysisCoordinator.MAX_LOOP_RANGE_MEASURES * 2.0, capped.scoreEndSec, 1e-6)
        assertEquals(1.0, capped.audioStartSec, 1e-6)
        assertEquals(AnalysisCoordinator.MAX_LOOP_RANGE_MEASURES * 2.0 + 1.0, capped.audioEndSec, 1e-6)

        // Full-song RECORDING playback from measure 10 spans through all 201 measures to full audioDurationSec (410s)
        val fullSongRec = coordinator.computeFullSongWindow(
            startMeasure = 10,
            report = report,
            score = longScore,
            audioDurationSec = 410.0,
            alignEndToScore = false
        )
        assertEquals(18.0, fullSongRec.scoreStartSec, 1e-6)
        assertEquals(totalMeasures * 2.0, fullSongRec.scoreEndSec, 1e-6)
        assertEquals(19.0, fullSongRec.audioStartSec, 1e-6)
        assertEquals(410.0, fullSongRec.audioEndSec, 1e-6)

        // Full-song MIX / REFERENCE with 360s reference synthesis cap must lock audioEndSec to the
        // exact DTW-mapped audio end (379.0s = 19.0s + 360.0s), NOT 410.0s, preventing time-stretch drift!
        val fullSongMixCapped = coordinator.computeFullSongWindow(
            startMeasure = 10,
            report = report,
            score = longScore,
            audioDurationSec = 410.0,
            alignEndToScore = true,
            maxScoreSpanSec = 360.0
        )
        assertEquals(18.0, fullSongMixCapped.scoreStartSec, 1e-6)
        assertEquals(378.0, fullSongMixCapped.scoreEndSec, 1e-6)
        assertEquals(19.0, fullSongMixCapped.audioStartSec, 1e-6)
        assertEquals(379.0, fullSongMixCapped.audioEndSec, 1e-6)

        // Full-song MIX / REFERENCE with +23s trailing applause on recording must stop audioEndSec
        // strictly at the DTW-mapped score end (121.0s), NOT at 144.0s!
        val shortMeasures = (1..60).map { num ->
            MeasureInfo(num, (num - 1) * 2.0, 2.0, timeSig, 120.0)
        }
        val shortScore = longScore.copy(measures = shortMeasures, totalDurationSec = 120.0)
        val shortCurve = listOf(
            BeatAlignmentPoint(120.0, 121.0, 60, 4.0, 120.0, 0.9f), // deliberately unsorted order
            BeatAlignmentPoint(0.0, 1.0, 1, 0.0, 120.0, 0.9f)
        )
        val shortReport = report.copy(totalMeasures = 60, alignmentCurve = shortCurve)
        val mixWithTrailingApplause = coordinator.computeFullSongWindow(
            startMeasure = 1,
            report = shortReport,
            score = shortScore,
            audioDurationSec = 144.0, // +23s applause after score end (121.0s)
            alignEndToScore = true,
            maxScoreSpanSec = 360.0
        )
        assertEquals(0.0, mixWithTrailingApplause.scoreStartSec, 1e-6)
        assertEquals(120.0, mixWithTrailingApplause.scoreEndSec, 1e-6)
        assertEquals(1.0, mixWithTrailingApplause.audioStartSec, 1e-6)
        assertEquals(121.0, mixWithTrailingApplause.audioEndSec, 1e-6)
        assertEquals(121.0, coordinator.mapScoreSecToAudioSec(shortReport, 120.0), 1e-6)

        // 0-duration audio must clamp cleanly to 0.0..0.0 without throwing.
        val zeroAudio = coordinator.computeMeasureRangeWindow(
            startMeasure = 1,
            endMeasure = 4,
            report = report,
            score = longScore,
            audioDurationSec = 0.0
        )
        assertEquals(0.0, zeroAudio.audioStartSec, 1e-9)
        assertEquals(0.0, zeroAudio.audioEndSec, 1e-9)
    }

    // -------------------------------------------------------------------------
    // Synthetic Test Fixtures
    // -------------------------------------------------------------------------

    private fun buildSyntheticQuartetScore(): ScoreDocument {
        val parts = listOf(
            ScorePart(id = "P1", name = "Soprano", shortName = "Sop"),
            ScorePart(id = "P2", name = "Alto", shortName = "Alt"),
            ScorePart(id = "P3", name = "Tenor", shortName = "Ten"),
            ScorePart(id = "P4", name = "Bass", shortName = "Bas", clef = "F")
        )
        val timeSig = TimeSignature(4, 4)
        val measures = (1..4).map { num ->
            MeasureInfo(
                number = num,
                startSec = (num - 1) * 2.0,
                durationSec = 2.0,
                timeSignature = timeSig,
                tempoBpm = 120.0
            )
        }
        // 4-measure diatonic progression: C major -> F major -> G major -> C major
        val chords = listOf(
            intArrayOf(72, 67, 64, 48), // C5, G4, E4, C3
            intArrayOf(72, 69, 65, 53), // C5, A4, F4, F3
            intArrayOf(71, 67, 62, 55), // B4, G4, D4, G3
            intArrayOf(72, 67, 64, 48)  // C5, G4, E4, C3
        )
        val notes = ArrayList<NoteEvent>()
        for ((mIdx, chord) in chords.withIndex()) {
            val mNum = mIdx + 1
            val startSec = mIdx * 2.0
            for (pIdx in parts.indices) {
                notes.add(
                    NoteEvent(
                        partId = parts[pIdx].id,
                        measureNumber = mNum,
                        beatInMeasure = 0.0,
                        startSec = startSec,
                        durationSec = 1.92,
                        midiPitch = chord[pIdx]
                    )
                )
            }
        }
        return ScoreDocument(
            title = "Synthetic Quartet Test",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = notes,
            totalDurationSec = 8.0,
            sourceFileName = "quartet.mxl"
        )
    }

    private fun synthesizePerformanceAudio(
        score: ScoreDocument,
        sampleRate: Int,
        measureDetuneCents: Map<Int, Double>
    ): AudioBuffer {
        val totalSamples = (score.totalDurationSec * sampleRate).toInt()
        val samples = FloatArray(totalSamples)
        val twoPiOverSr = 2.0 * PI / sampleRate.toDouble()

        for (note in score.notes) {
            val centsShift = measureDetuneCents[note.measureNumber] ?: 0.0
            val f0 = MusicTheoryUtil.midiToFreqHz(note.midiPitch.toDouble() + centsShift / 100.0)
            val startIdx = (note.startSec * sampleRate).toInt().coerceIn(0, totalSamples - 1)
            val endIdx = ((note.startSec + note.durationSec) * sampleRate).toInt().coerceIn(startIdx, totalSamples)
            val noteLen = (endIdx - startIdx).coerceAtLeast(1)
            val fadeSamples = (0.015 * sampleRate).toInt().coerceAtMost(noteLen / 4).coerceAtLeast(1)

            for (i in startIdx until endIdx) {
                val rel = i - startIdx
                val env = when {
                    rel < fadeSamples -> rel.toDouble() / fadeSamples
                    rel > noteLen - fadeSamples -> (noteLen - rel).coerceAtLeast(0).toDouble() / fadeSamples
                    else -> 1.0
                }
                val phase = twoPiOverSr * f0 * rel
                val sig = sin(phase) + 0.45 * sin(2.0 * phase) + 0.20 * sin(3.0 * phase)
                samples[i] += (0.14 * env * sig).toFloat()
            }
        }

        return AudioBuffer(
            samples = samples,
            sampleRate = sampleRate,
            sourceFileName = "synthetic_quartet.wav"
        )
    }

    /**
     * Generates a clean synthetic grayscale page containing two 5-line systems with
     * vertical barlines dividing each system into 4 measures.
     */
    private fun buildSyntheticScorePage(width: Int, height: Int): GrayscalePage {
        val luma = ByteArray(width * height) { 0xFF.toByte() } // White background
        val leftX = 32
        val rightX = width - 32
        val systemTops = listOf(90, 290)
        val lineSpacing = 10

        for (topY in systemTops) {
            val bottomY = topY + 4 * lineSpacing
            // Draw 5 horizontal staff lines
            for (line in 0 until 5) {
                val y = topY + line * lineSpacing
                for (x in leftX..rightX) {
                    luma[y * width + x] = 20.toByte()
                }
            }
            // Draw left/right edges + 3 internal barlines (4 measures per system)
            val barCount = 4
            for (b in 0..barCount) {
                val bx = leftX + ((rightX - leftX) * b) / barCount
                for (y in topY..bottomY) {
                    luma[y * width + bx] = 10.toByte()
                }
            }
        }

        return GrayscalePage(
            pageIndex = 0,
            width = width,
            height = height,
            luma = luma
        )
    }
}
