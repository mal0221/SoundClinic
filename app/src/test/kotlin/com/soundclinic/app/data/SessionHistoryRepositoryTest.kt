package com.soundclinic.app.data

import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.model.AnalysisMode
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.BeatAlignmentPoint
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MeasureDiagnostic
import com.soundclinic.model.MeasureLayoutBox
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionHistoryRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildRichReport(
        id: String = "session-take-01",
        scoreTitle: String = "花は咲く（混声5部アカペラ）\"改訂版\"",
        audioFileName: String = "rehearsal_take1.m4a",
        mode: AnalysisMode = AnalysisMode.SCORE_GUIDED,
        overallPitchDriftCents: Double? = -12.5,
        averageBpm: Double? = 122.4,
        expectedBpm: Double? = 120.0,
        totalMeasures: Int = 16,
        issues: List<ClinicIssue> = listOf(
            ClinicIssue(
                id = "iss-1",
                category = IssueCategory.HARMONY,
                type = IssueType.HARMONY_FLAT,
                severity = IssueSeverity.CRITICAL,
                measureNumber = 4,
                beatInMeasure = 1.5,
                scoreStartSec = 6.75,
                scoreEndSec = 7.5,
                audioStartSec = 6.62,
                audioEndSec = 7.41,
                deviationCents = -38.25,
                deviationMs = null,
                localBpm = null,
                expectedBpm = null,
                expectedMidiPitches = intArrayOf(48, 55, 60, 64, 67),
                observedMidiPitch = 63,
                attributedParts = listOf("2nd", "3rd-1"),
                attributionConfidence = AttributionConfidence.HIGH,
                titleJa = "長3度が低め（-38¢）",
                detailJa = "基準音 E4 に対して実測が低め。\n響きが濁りやすい箇所です。",
                adviceJa = "Root (C3) を聴きながら「明るく」当て直しましょう\t\\テスト\\"
            ),
            ClinicIssue(
                id = "iss-2",
                category = IssueCategory.RHYTHM,
                type = IssueType.RHYTHM_RUSHING,
                severity = IssueSeverity.WARNING,
                measureNumber = 8,
                beatInMeasure = 0.0,
                scoreStartSec = 14.0,
                scoreEndSec = 16.0,
                audioStartSec = 13.7,
                audioEndSec = 15.6,
                deviationCents = null,
                deviationMs = -52.0,
                localBpm = 127.5,
                expectedBpm = 120.0,
                expectedMidiPitches = intArrayOf(),
                observedMidiPitch = null,
                attributedParts = emptyList(),
                attributionConfidence = AttributionConfidence.ENSEMBLE,
                titleJa = "サビ前でテンポが走り気味",
                detailJa = "基準 120 BPM に対して 127.5 BPM に加速。",
                adviceJa = "ブレスを深く取り、Bass の裏拍を感じてキープしましょう。"
            )
        ),
        measureDiagnostics: List<MeasureDiagnostic> = listOf(
            MeasureDiagnostic(
                measureNumber = 1,
                pitchDriftCents = -2.0,
                localBpm = 120.1,
                issueIds = emptyList(),
                worstSeverity = null
            ),
            MeasureDiagnostic(
                measureNumber = 4,
                pitchDriftCents = -38.25,
                localBpm = 121.0,
                issueIds = listOf("iss-1"),
                worstSeverity = IssueSeverity.CRITICAL
            ),
            MeasureDiagnostic(
                measureNumber = 8,
                pitchDriftCents = null,
                localBpm = 127.5,
                issueIds = listOf("iss-2"),
                worstSeverity = IssueSeverity.WARNING
            )
        ),
        alignmentCurve: List<BeatAlignmentPoint> = listOf(
            BeatAlignmentPoint(
                scoreSec = 0.0,
                audioSec = 0.12,
                measureNumber = 1,
                beatInMeasure = 0.0,
                localBpm = 120.0,
                similarity = 0.94f
            ),
            BeatAlignmentPoint(
                scoreSec = 6.75,
                audioSec = 6.62,
                measureNumber = 4,
                beatInMeasure = 1.5,
                localBpm = 121.0,
                similarity = 0.88f
            )
        ),
        pageLayouts: List<MeasureLayoutBox> = listOf(
            MeasureLayoutBox(
                measureNumber = 1,
                pageIndex = 0,
                systemIndex = 0,
                leftNorm = 0.08f,
                topNorm = 0.12f,
                rightNorm = 0.30f,
                bottomNorm = 0.28f
            ),
            MeasureLayoutBox(
                measureNumber = 4,
                pageIndex = 0,
                systemIndex = 1,
                leftNorm = 0.32f,
                topNorm = 0.32f,
                rightNorm = 0.56f,
                bottomNorm = 0.48f
            )
        ),
        warnings: List<String> = listOf("冒頭に2秒の無音区間を検出しました。")
    ): AnalysisReport = AnalysisReport(
        id = id,
        mode = mode,
        scoreTitle = scoreTitle,
        audioFileName = audioFileName,
        analysisDurationMs = 2485L,
        alignmentConfidence = 0.91f,
        overallPitchDriftCents = overallPitchDriftCents,
        averageBpm = averageBpm,
        expectedBpm = expectedBpm,
        totalMeasures = totalMeasures,
        issues = issues,
        measureDiagnostics = measureDiagnostics,
        alignmentCurve = alignmentCurve,
        pageLayouts = pageLayouts,
        warnings = warnings
    )

    private fun simpleSummary(
        id: String,
        savedAtEpochMs: Long,
        scoreTitle: String,
        audioFileName: String = "take.wav",
        healthScore: Int = 75,
        harmonyCount: Int = 10,
        rhythmCount: Int = 10,
        criticalCount: Int = 2,
        overallPitchDriftCents: Double? = -18.0
    ): SessionSummary = SessionSummary(
        id = id,
        savedAtEpochMs = savedAtEpochMs,
        scoreTitle = scoreTitle,
        audioFileName = audioFileName,
        mode = AnalysisMode.SCORE_GUIDED,
        healthScore = healthScore,
        harmonyCount = harmonyCount,
        rhythmCount = rhythmCount,
        criticalCount = criticalCount,
        overallPitchDriftCents = overallPitchDriftCents,
        averageBpm = 120.0,
        expectedBpm = 120.0,
        totalMeasures = 16
    )

    // -------------------------------------------------------------------------
    // 1. Full AnalysisReport Round-Trip JSON Serialization & Deserialization
    // -------------------------------------------------------------------------

    @Test
    fun fullAnalysisReportRoundTrip_preservesAllFieldsUnicodeNullsAndIntArrays() = runBlocking {
        val dir = tempFolder.newFolder("sessions_roundtrip")
        val repo = SessionHistoryRepository(sessionsDir = dir, ioDispatcher = Dispatchers.Unconfined)
        val original = buildRichReport()

        val savedSummary = repo.saveSession(
            report = original,
            healthScore = 78,
            savedAtEpochMs = 1_760_000_123_456L
        )
        assertEquals(original.id, savedSummary.id)
        assertEquals(78, savedSummary.healthScore)
        assertEquals(1, savedSummary.harmonyCount)
        assertEquals(1, savedSummary.rhythmCount)
        assertEquals(1, savedSummary.criticalCount)
        assertEquals(1_760_000_123_456L, savedSummary.savedAtEpochMs)

        val summaries = repo.listSummaries()
        assertEquals(1, summaries.size)
        assertEquals(savedSummary, summaries.first())

        val reloaded = repo.loadReport(original.id)
        assertNotNull(reloaded)
        assertEquals(original, reloaded)
        assertArrayEquals(intArrayOf(48, 55, 60, 64, 67), reloaded!!.issues[0].expectedMidiPitches)
        assertEquals(63, reloaded.issues[0].observedMidiPitch)
        assertNull(reloaded.issues[1].observedMidiPitch)
        assertNull(reloaded.issues[1].deviationCents)
        assertEquals(original.measureDiagnostics, reloaded.measureDiagnostics)
        assertEquals(original.alignmentCurve, reloaded.alignmentCurve)
        assertEquals(original.pageLayouts, reloaded.pageLayouts)
        assertEquals(original.warnings, reloaded.warnings)
    }

    @Test
    fun jsonCodec_handlesAllNullOptionalFieldsAndMaxDepthGuard() {
        val minimal = buildRichReport(
            id = "minimal-01",
            scoreTitle = "",
            audioFileName = "solo.wav",
            mode = AnalysisMode.AUDIO_ONLY,
            overallPitchDriftCents = null,
            averageBpm = null,
            expectedBpm = null,
            totalMeasures = 0,
            issues = emptyList(),
            measureDiagnostics = emptyList(),
            alignmentCurve = emptyList(),
            pageLayouts = emptyList(),
            warnings = emptyList()
        )
        val encoded = SessionJsonCodec.encodeReport(minimal)
        val decoded = SessionJsonCodec.decodeReport(encoded)
        assertEquals(minimal, decoded)
        assertNull(decoded.overallPitchDriftCents)
        assertNull(decoded.averageBpm)
        assertNull(decoded.expectedBpm)

        // Depth > 32 must be cleanly rejected
        val tooDeep = "[".repeat(SessionJsonCodec.MAX_JSON_DEPTH + 2) +
            "]".repeat(SessionJsonCodec.MAX_JSON_DEPTH + 2)
        assertNull(SessionJsonCodec.decodeReportOrNull(tooDeep))
        assertNull(SessionJsonCodec.decodeSummariesOrNull(tooDeep))
    }

    // -------------------------------------------------------------------------
    // 2. Corrupt JSON File Graceful Recovery
    // -------------------------------------------------------------------------

    @Test
    fun corruptJsonFiles_recoverGracefullyWithoutUncaughtExceptions() = runBlocking {
        val dir = tempFolder.newFolder("sessions_corrupt")
        val repo = SessionHistoryRepository(sessionsDir = dir, ioDispatcher = Dispatchers.Unconfined)

        // Write corrupt index.json and corrupt report file
        File(dir, "index.json").writeText("{broken json!!!", StandardCharsets.UTF_8)
        File(dir, "corrupt_id.json").writeText("{\"id\": \"corrupt_id\", \"mode\": \"UNKNOWN_MODE\"", StandardCharsets.UTF_8)

        // Neither call throws an uncaught exception
        assertTrue(repo.listSummaries().isEmpty())
        assertNull(repo.loadReport("corrupt_id"))
        assertNull(repo.loadReport("missing_id"))

        // Saving a valid session overwrites corrupt index.json cleanly
        val valid = buildRichReport(id = "recovered-01")
        repo.saveSession(valid, healthScore = 88, savedAtEpochMs = 2_000L)
        val list = repo.listSummaries()
        assertEquals(1, list.size)
        assertEquals("recovered-01", list.first().id)
        assertEquals(valid, repo.loadReport("recovered-01"))
    }

    // -------------------------------------------------------------------------
    // 3. Path Traversal sessionId Strictly Rejected
    // -------------------------------------------------------------------------

    @Test
    fun pathTraversalAndInvalidSessionIds_areStrictlyRejected() = runBlocking {
        val parentDir = tempFolder.newFolder("sandbox_parent")
        val sessionsDir = File(parentDir, "sessions").apply { mkdirs() }
        val repo = SessionHistoryRepository(sessionsDir = sessionsDir, ioDispatcher = Dispatchers.Unconfined)

        // Place a decoy file outside sessionsDir that a traversal attack might try to read/delete
        val outsideFile = File(parentDir, "escape.json")
        outsideFile.writeText(SessionJsonCodec.encodeReport(buildRichReport(id = "decoy")), StandardCharsets.UTF_8)

        val maliciousIds = listOf(
            "../escape",
            "..\\escape",
            "a/b",
            "a\\b",
            "..",
            ".",
            "",
            "has space",
            "has.dot",
            "x".repeat(65)
        )

        for (badId in maliciousIds) {
            assertFalse("Expected invalid sessionId: '$badId'", SessionHistoryRepository.isValidSessionId(badId))
            assertNull("loadReport must return null for '$badId'", repo.loadReport(badId))
            assertFalse("deleteSession must return false for '$badId'", repo.deleteSession(badId))

            if (badId.isNotBlank()) {
                val badReport = buildRichReport(id = badId)
                var rejected = false
                try {
                    repo.saveSession(badReport, healthScore = 80, savedAtEpochMs = 1_000L)
                } catch (_: IllegalArgumentException) {
                    rejected = true
                }
                assertTrue("saveSession must reject '$badId'", rejected)
            }
        }

        // Decoy file outside sessionsDir must remain completely untouched
        assertTrue(outsideFile.exists())
        assertTrue(repo.listSummaries().isEmpty())
    }

    // -------------------------------------------------------------------------
    // 4. LRU Pruning Beyond maxSessions + Delete Behavior
    // -------------------------------------------------------------------------

    @Test
    fun lruPruning_keepsNewestMaxSessionsAndDeletesOldestFiles() = runBlocking {
        val dir = tempFolder.newFolder("sessions_lru")
        val repo = SessionHistoryRepository(
            sessionsDir = dir,
            maxSessions = 5,
            ioDispatcher = Dispatchers.Unconfined
        )

        for (i in 1..8) {
            val report = buildRichReport(id = "take_$i", scoreTitle = "Song $i")
            repo.saveSession(
                report = report,
                healthScore = 60 + i,
                savedAtEpochMs = i * 1_000L
            )
        }

        val summaries = repo.listSummaries()
        assertEquals(5, summaries.size)
        assertEquals(
            listOf("take_8", "take_7", "take_6", "take_5", "take_4"),
            summaries.map { it.id }
        )

        // Oldest 3 JSON files must be deleted from disk
        for (i in 1..3) {
            assertFalse("take_$i.json should be pruned", File(dir, "take_$i.json").exists())
            assertNull(repo.loadReport("take_$i"))
        }

        // Newest 5 JSON files must exist and deserialize cleanly
        for (i in 4..8) {
            assertTrue("take_$i.json should exist", File(dir, "take_$i.json").exists())
            assertNotNull(repo.loadReport("take_$i"))
        }

        // Explicit deleteSession removes both index entry and JSON file
        assertTrue(repo.deleteSession("take_6"))
        assertFalse(File(dir, "take_6.json").exists())
        assertEquals(listOf("take_8", "take_7", "take_5", "take_4"), repo.listSummaries().map { it.id })
        assertFalse(repo.deleteSession("take_6"))
    }

    // -------------------------------------------------------------------------
    // 5. TakeComparisonEngine Tests (Improvement, Regression, Equal, No Prior)
    // -------------------------------------------------------------------------

    @Test
    fun takeComparisonEngine_improvementCaseComputesPositiveScoreAndReducedIssues() {
        val history = listOf(
            simpleSummary(
                id = "old-take-1",
                savedAtEpochMs = 1_000L,
                scoreTitle = "  Ave   Maria ",
                healthScore = 60,
                harmonyCount = 12,
                rhythmCount = 8,
                overallPitchDriftCents = -25.0
            ),
            simpleSummary(
                id = "prev-take-2",
                savedAtEpochMs = 2_000L,
                scoreTitle = "ave maria",
                healthScore = 70,
                harmonyCount = 10,
                rhythmCount = 6,
                overallPitchDriftCents = -18.0
            ),
            simpleSummary(
                id = "other-song",
                savedAtEpochMs = 3_000L,
                scoreTitle = "Different Song",
                healthScore = 95,
                harmonyCount = 0,
                rhythmCount = 0
            )
        )

        // Current take has 2 issues (1 harmony + 1 rhythm) vs prev 16 (10 + 6) -> -14 issues!
        // Health score 78 vs prev 70 -> +8!
        // Pitch drift |-18.0| - |-12.5| = +5.5¢ improved!
        val current = buildRichReport(
            id = "curr-take-3",
            scoreTitle = "AVE MARIA",
            overallPitchDriftCents = -12.5
        )

        val cmp = TakeComparisonEngine.compare(
            currentReport = current,
            currentHealthScore = 78,
            history = history
        )
        assertNotNull(cmp)
        assertEquals(2_000L, cmp!!.previousSavedAtMs)
        assertEquals(8, cmp.healthScoreDelta)
        assertEquals(-14, cmp.totalIssuesDelta)
        assertEquals(-9, cmp.harmonyIssuesDelta)
        assertEquals(-5, cmp.rhythmIssuesDelta)
        assertNotNull(cmp.pitchStabilityDeltaCents)
        assertEquals(5.5, cmp.pitchStabilityDeltaCents!!, 1e-6)
        assertEquals("前回比: スコア +8点・指摘 14件減少", cmp.headlineJa)
    }

    @Test
    fun takeComparisonEngine_regressionAndSameLevelAndNoPriorTakeCases() {
        val prev = simpleSummary(
            id = "prev-1",
            savedAtEpochMs = 5_000L,
            scoreTitle = "さくら",
            healthScore = 84,
            harmonyCount = 0,
            rhythmCount = 0,
            overallPitchDriftCents = -4.0
        )

        // Regression case: score 76 (-8), issues 2 (+2), pitch stability |4| - |15| = -11¢
        val regressed = buildRichReport(
            id = "curr-reg",
            scoreTitle = "さくら",
            overallPitchDriftCents = 15.0
        )
        val regCmp = TakeComparisonEngine.compare(regressed, currentHealthScore = 76, history = listOf(prev))
        assertNotNull(regCmp)
        assertEquals(-8, regCmp!!.healthScoreDelta)
        assertEquals(2, regCmp.totalIssuesDelta)
        assertEquals(-11.0, regCmp.pitchStabilityDeltaCents!!, 1e-6)
        assertEquals("前回比: スコア -8点・指摘 2件増加", regCmp.headlineJa)

        // Same level case: delta 0 score and delta 0 issues
        val same = buildRichReport(
            id = "curr-same",
            scoreTitle = "さくら",
            issues = emptyList(),
            overallPitchDriftCents = -4.0
        )
        val sameCmp = TakeComparisonEngine.compare(same, currentHealthScore = 84, history = listOf(prev))
        assertNotNull(sameCmp)
        assertEquals(0, sameCmp!!.healthScoreDelta)
        assertEquals(0, sameCmp.totalIssuesDelta)
        assertEquals("前回比: 概ね同水準", sameCmp.headlineJa)

        // No prior take: empty history, self-only history, or different song title
        assertNull(TakeComparisonEngine.compare(regressed, 80, emptyList()))
        assertNull(
            TakeComparisonEngine.compare(
                regressed,
                80,
                listOf(prev.copy(id = regressed.id))
            )
        )
        assertNull(
            TakeComparisonEngine.compare(
                regressed,
                80,
                listOf(prev.copy(scoreTitle = "別の曲"))
            )
        )

        // Archive mode: beforeEpochMs excludes newer takes
        val newerTake = prev.copy(id = "newer-2", savedAtEpochMs = 9_000L)
        assertNull(
            TakeComparisonEngine.compare(
                currentReport = regressed,
                currentHealthScore = 76,
                history = listOf(newerTake),
                beforeEpochMs = 5_000L
            )
        )
    }

    @Test
    fun formatters_sessionTimestampAndSignedDeltaFormatDeterministically() {
        // 2026-01-15T09:05:00Z -> "01/15 09:05" in UTC
        val epochMs = 1_768_467_900_000L
        assertEquals("01/15 09:05", ClinicFormatters.formatSessionTimestamp(epochMs, ZoneOffset.UTC))
        assertEquals("--/-- --:--", ClinicFormatters.formatSessionTimestamp(0L, ZoneOffset.UTC))

        assertEquals("+8点", ClinicFormatters.formatSignedDelta(8, "点"))
        assertEquals("-12件", ClinicFormatters.formatSignedDelta(-12, "件"))
        assertEquals("±0点", ClinicFormatters.formatSignedDelta(0, "点"))
    }

    // -------------------------------------------------------------------------
    // 6. Bounded JSON Read Caps & Atomic Save/Delete List Operations
    // -------------------------------------------------------------------------

    @Test
    fun oversizedReportAndIndexFiles_areRejectedSafelyWithoutOom() = runBlocking {
        val dir = tempFolder.newFolder("sessions_bounded_cap")
        val smallReportCap = 1024L
        val smallIndexCap = 512L
        val repo = SessionHistoryRepository(
            sessionsDir = dir,
            ioDispatcher = Dispatchers.Unconfined,
            maxReportFileBytes = smallReportCap,
            maxIndexFileBytes = smallIndexCap
        )

        // Write a valid small report under cap, plus an oversized report exceeding cap
        val smallReport = buildRichReport(
            id = "small_ok",
            scoreTitle = "Short",
            audioFileName = "a.wav",
            issues = emptyList(),
            measureDiagnostics = emptyList(),
            alignmentCurve = emptyList(),
            pageLayouts = emptyList(),
            warnings = emptyList()
        )
        repo.saveSession(smallReport, healthScore = 92, savedAtEpochMs = 1_000L)
        assertTrue(File(dir, "small_ok.json").length() <= smallReportCap)
        assertEquals(smallReport, repo.loadReport("small_ok"))

        // Oversized report file (> smallReportCap) must return null safely
        val oversizedReportFile = File(dir, "giant_report.json")
        oversizedReportFile.writeText(" ".repeat(smallReportCap.toInt() + 256), StandardCharsets.UTF_8)
        assertNull(repo.loadReport("giant_report"))

        // Oversized index.json (> smallIndexCap) must return emptyList() safely
        val indexFile = File(dir, "index.json")
        indexFile.writeText(" ".repeat(smallIndexCap.toInt() + 128), StandardCharsets.UTF_8)
        assertTrue(repo.listSummaries().isEmpty())

        // Saving a valid session recovers by atomically replacing the oversized index
        val recoveredList = repo.saveSessionAndList(smallReport, healthScore = 95, savedAtEpochMs = 2_000L)
        assertEquals(1, recoveredList.size)
        assertEquals("small_ok", recoveredList.first().id)
        assertEquals(95, recoveredList.first().healthScore)
    }

    @Test
    fun atomicSaveSessionAndListAndDeleteSessionAndList_maintainConsistentState() = runBlocking {
        val parentDir = tempFolder.newFolder("sessions_atomic_parent")
        val dir = File(parentDir, "sessions").apply { mkdirs() }
        val decoyOutside = File(parentDir, "decoy.json")
        decoyOutside.writeText("{}", StandardCharsets.UTF_8)

        val repo = SessionHistoryRepository(
            sessionsDir = dir,
            maxSessions = 3,
            ioDispatcher = Dispatchers.Unconfined
        )

        val list1 = repo.saveSessionAndList(buildRichReport(id = "s1"), healthScore = 70, savedAtEpochMs = 100L)
        assertEquals(listOf("s1"), list1.map { it.id })

        val list2 = repo.saveSessionAndList(buildRichReport(id = "s2"), healthScore = 75, savedAtEpochMs = 200L)
        assertEquals(listOf("s2", "s1"), list2.map { it.id })

        val list3 = repo.saveSessionAndList(buildRichReport(id = "s3"), healthScore = 80, savedAtEpochMs = 300L)
        assertEquals(listOf("s3", "s2", "s1"), list3.map { it.id })

        // Saving a 4th session prunes s1 atomically and returns the pruned list
        val list4 = repo.saveSessionAndList(buildRichReport(id = "s4"), healthScore = 85, savedAtEpochMs = 400L)
        assertEquals(listOf("s4", "s3", "s2"), list4.map { it.id })
        assertFalse(File(dir, "s1.json").exists())

        // Invalid path traversal deleteSessionAndList must not touch filesystem and returns unchanged list
        val afterInvalid = repo.deleteSessionAndList("../decoy")
        assertEquals(listOf("s4", "s3", "s2"), afterInvalid.map { it.id })
        assertTrue(decoyOutside.exists())

        // Valid deleteSessionAndList removes s3 from both index and disk and returns remaining list
        val afterDelete = repo.deleteSessionAndList("s3")
        assertEquals(listOf("s4", "s2"), afterDelete.map { it.id })
        assertFalse(File(dir, "s3.json").exists())
        assertEquals(afterDelete, repo.listSummaries())
    }

    @Test
    fun constructorRejectsNonPositiveBoundsAndMaxSessions() {
        val dir = tempFolder.newFolder("sessions_invalid_bounds")
        for (badSize in listOf(0L, -1L, -1024L)) {
            var reportRejected = false
            try {
                SessionHistoryRepository(sessionsDir = dir, maxReportFileBytes = badSize)
            } catch (_: IllegalArgumentException) {
                reportRejected = true
            }
            assertTrue("Expected maxReportFileBytes=$badSize to be rejected", reportRejected)

            var indexRejected = false
            try {
                SessionHistoryRepository(sessionsDir = dir, maxIndexFileBytes = badSize)
            } catch (_: IllegalArgumentException) {
                indexRejected = true
            }
            assertTrue("Expected maxIndexFileBytes=$badSize to be rejected", indexRejected)
        }

        for (badCount in listOf(0, -1)) {
            var sessionsRejected = false
            try {
                SessionHistoryRepository(sessionsDir = dir, maxSessions = badCount)
            } catch (_: IllegalArgumentException) {
                sessionsRejected = true
            }
            assertTrue("Expected maxSessions=$badCount to be rejected", sessionsRejected)
        }
    }
}
