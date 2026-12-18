package com.soundclinic.app.data

import com.soundclinic.app.ui.components.RehearsalScoreCalculator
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClinicReportExporterTest {

    @Test
    fun toMarkdown_includesJapaneseSectionsRehearsalMarksAndFlatKeyNames() {
        val score = sampleFlatKeyScore()
        val report = sampleReport()
        val health = RehearsalScoreCalculator.compute(report)

        val md = ClinicReportExporter.toMarkdown(
            report = report,
            score = score,
            healthScore = health,
            exportedAtEpochMs = 1_700_000_000_000L
        )

        assertTrue(md.contains("# SoundClinic 診断レポート — テスト楽曲"))
        assertTrue(md.contains("${health.overallScore}/100"))
        assertTrue(md.contains("楽譜照合診断"))
        assertTrue(md.contains("-14¢"))
        assertTrue(md.contains("118 BPM / 120 BPM"))
        assertTrue(md.contains("## 全体総評（マクロ診断）"))
        assertTrue(
            "Macro review should appear before hotspots",
            md.indexOf("## 全体総評（マクロ診断）") < md.indexOf("## 優先練習箇所 Top 5")
        )
        assertTrue(md.contains("## 優先練習箇所 Top 5"))
        assertTrue("Hotspots should appear before part summary", md.indexOf("## 優先練習箇所 Top 5") < md.indexOf("## パート別診断サマリー"))
        assertTrue(md.contains("| 01 | 1A | 5〜8小節 | 和声1 / リズム0 | 1 |"))
        assertTrue(md.contains("## パート別診断サマリー"))
        assertTrue(md.contains("| Lead |"))
        assertTrue(md.contains("| 3rd |"))
        assertTrue(md.contains("| Bass |"))
        assertTrue(md.contains("| 全体アンサンブル |"))
        assertTrue(md.contains("### Intro"))
        assertTrue(md.contains("### 1A"))
        assertTrue(md.contains("### 1B"))
        assertTrue("Intro should appear before 1A", md.indexOf("### Intro") < md.indexOf("### 1A"))
        assertTrue("1A should appear before 1B", md.indexOf("### 1A") < md.indexOf("### 1B"))
        // Flat key (keyFifths = -2) should format MIDI 58 as B♭3 and MIDI 63 as E♭4
        assertTrue("Expected B♭3 in Markdown:\n$md", md.contains("B♭3"))
        assertTrue("Expected E♭4 in Markdown:\n$md", md.contains("E♭4"))
        assertTrue(md.contains("助言: 息の支えを保ち長3度を意識してください"))
    }

    @Test
    fun toMarkdown_and_toSwissHtml_handleEmptyIssuesGracefully() {
        val emptyReport = AnalysisReport(
            id = "empty-1",
            mode = AnalysisMode.AUDIO_ONLY,
            scoreTitle = "無指摘テスト",
            audioFileName = "clean_take.wav",
            analysisDurationMs = 500L,
            alignmentConfidence = 0.95f,
            overallPitchDriftCents = 0.0,
            averageBpm = 120.0,
            expectedBpm = 120.0,
            totalMeasures = 8,
            issues = emptyList(),
            measureDiagnostics = listOf(MeasureDiagnostic(1, pitchDriftCents = 0.0, localBpm = 120.0)),
            alignmentCurve = emptyList(),
            pageLayouts = emptyList()
        )

        val md = ClinicReportExporter.toMarkdown(emptyReport)
        val html = ClinicReportExporter.toSwissHtml(emptyReport)

        assertTrue(md.contains("## 全体総評（マクロ診断）"))
        assertTrue(md.contains("基準超過の指摘はありません"))
        assertFalse("Empty report must not render hotspot table in Markdown", md.contains("## 優先練習箇所 Top 5"))
        assertTrue(html.contains("<h2>全体総評（マクロ診断）</h2>"))
        assertTrue(html.contains("基準超過の指摘はありません"))
        assertFalse("Empty report must not render hotspot table in HTML", html.contains("<h2>優先練習箇所 Top 5</h2>"))
        assertTrue(html.contains("<!DOCTYPE html>"))
        assertTrue(html.contains("font-variant-numeric: tabular-nums"))
    }

    @Test
    fun toSwissHtml_escapesXssPayloadsAndPreservesSwissStyling() {
        val payload = "<script>alert(\"xss\")</script> & 'quote'"
        val escaped = "&lt;script&gt;alert(&quot;xss&quot;)&lt;/script&gt; &amp; &#39;quote&#39;"

        val score = sampleFlatKeyScore(rehearsalMarkA = "1A $payload")
        val maliciousIssue = ClinicIssue(
            id = "xss-issue",
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_FLAT,
            severity = IssueSeverity.CRITICAL,
            measureNumber = 5,
            beatInMeasure = 0.0,
            scoreStartSec = 8.0,
            scoreEndSec = 10.0,
            audioStartSec = 8.0,
            audioEndSec = 10.0,
            deviationCents = -38.0,
            expectedMidiPitches = intArrayOf(58, 63),
            observedMidiPitch = 58,
            attributedParts = listOf("Lead $payload"),
            attributionConfidence = AttributionConfidence.HIGH,
            titleJa = "音程低下 $payload",
            detailJa = "詳細 $payload",
            adviceJa = "助言 $payload"
        )
        val report = sampleReport(
            title = "曲名 $payload",
            audioFileName = "rec_$payload.wav",
            issues = listOf(maliciousIssue),
            warnings = listOf("警告 $payload")
        )

        val html = ClinicReportExporter.toSwissHtml(report = report, score = score)

        assertFalse("Raw <script> tag must never appear in HTML", html.contains("<script>"))
        assertFalse("Raw </script> tag must never appear in HTML", html.contains("</script>"))
        assertTrue("Macro review section must appear in Swiss HTML", html.contains("<h2>全体総評（マクロ診断）</h2>"))
        assertTrue("Hotspot section must appear in Swiss HTML", html.contains("<h2>優先練習箇所 Top 5</h2>"))
        assertTrue(
            "Macro review section must appear before hotspots in HTML",
            html.indexOf("<h2>全体総評（マクロ診断）</h2>") < html.indexOf("<h2>優先練習箇所 Top 5</h2>")
        )
        assertTrue(
            "Hotspot section must appear before part summary in HTML",
            html.indexOf("<h2>優先練習箇所 Top 5</h2>") < html.indexOf("<h2>パート別診断サマリー</h2>")
        )
        assertTrue("Escaped XSS payload should be rendered safely", html.contains(escaped))
        assertTrue("Swiss palette tokens must be present", html.contains("#FFFFFF") && html.contains("#D8D8DE") && html.contains("#E4002B"))
        assertTrue("Flat key note names must appear in HTML", html.contains("B♭3") && html.contains("E♭4"))
    }

    @Test
    fun buildSafeExportBaseName_sanitizesPathTraversalCharacters() {
        val report = sampleReport(id = "../../evil/report name?.md")
        val baseName = ClinicReportExporter.buildSafeExportBaseName(report)
        assertFalse(baseName.contains("/"))
        assertFalse(baseName.contains("\\"))
        assertFalse(baseName.contains("?"))
        assertTrue(baseName.startsWith("soundclinic_"))
    }

    @Test
    fun toMarkdown_escapesBackslashPipeAndNewlinesInHotspotAndPartCells() {
        val trickyMark = "1A | Solo\nLine2 \\| End"
        val trickyPart = "Lead \\| 1st\r\nSub"
        val score = ScoreDocument(
            title = "Markdown Escape Test",
            format = ScoreFormat.MUSIC_XML,
            parts = listOf(ScorePart("P1", trickyPart, "Ld")),
            measures = (1..8).map { num ->
                MeasureInfo(
                    number = num,
                    startSec = (num - 1) * 2.0,
                    durationSec = 2.0,
                    timeSignature = TimeSignature(4, 4),
                    tempoBpm = 120.0,
                    rehearsalMark = if (num == 5) trickyMark else null
                )
            },
            notes = emptyList(),
            totalDurationSec = 16.0
        )
        val trickyIssue = ClinicIssue(
            id = "md-escape-1",
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_FLAT,
            severity = IssueSeverity.CRITICAL,
            measureNumber = 6,
            beatInMeasure = 0.0,
            scoreStartSec = 10.0,
            scoreEndSec = 12.0,
            audioStartSec = 10.0,
            audioEndSec = 12.0,
            deviationCents = -35.0,
            attributedParts = listOf(trickyPart),
            attributionConfidence = AttributionConfidence.HIGH,
            titleJa = "音程低下",
            detailJa = "詳細",
            adviceJa = "助言"
        )
        val report = sampleReport(issues = listOf(trickyIssue))
        val md = ClinicReportExporter.toMarkdown(report = report, score = score)

        // Backslash must be escaped BEFORE pipe so `\|` becomes `\\\|`, and newlines become spaces
        val expectedSectionCell = "1A \\| Solo Line2 \\\\\\| End"
        val expectedPartCell = "Lead \\\\\\| 1st Sub"

        val hotspotRow = md.lines().firstOrNull { it.startsWith("| 01 |") }
        assertTrue("Expected hotspot row in Markdown:\n$md", hotspotRow != null)
        assertTrue("Expected escaped section cell in hotspot row: $hotspotRow", hotspotRow!!.contains("| $expectedSectionCell |"))
        assertTrue("Expected escaped part cell in hotspot primaryCauseJa: $hotspotRow", hotspotRow.contains(expectedPartCell))
        assertFalse("Hotspot row must not contain raw CR/LF", hotspotRow.contains("\r") || hotspotRow.contains("\n"))

        val partRow = md.lines().firstOrNull { it.startsWith("| $expectedPartCell |") }
        assertTrue("Expected escaped part summary row in Markdown:\n$md", partRow != null)
    }

    private fun sampleFlatKeyScore(rehearsalMarkA: String = "1A"): ScoreDocument {
        val parts = listOf(
            ScorePart("P1", "Lead", "Lead"),
            ScorePart("P2", "3rd", "3rd"),
            ScorePart("P3", "Bass", "Bass")
        )
        val measures = (1..12).map { num ->
            val mark = when (num) {
                5 -> rehearsalMarkA
                9 -> "1B"
                else -> null
            }
            MeasureInfo(
                number = num,
                startSec = (num - 1) * 2.0,
                durationSec = 2.0,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = 120.0,
                keyFifths = -2, // B♭ major (preferFlats = true)
                rehearsalMark = mark
            )
        }
        return ScoreDocument(
            title = "テスト楽曲",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = emptyList(),
            totalDurationSec = 24.0
        )
    }

    private fun sampleReport(
        id: String = "rep-001",
        title: String = "テスト楽曲",
        audioFileName: String = "rehearsal_take1.m4a",
        issues: List<ClinicIssue> = defaultIssues(),
        warnings: List<String> = emptyList()
    ): AnalysisReport = AnalysisReport(
        id = id,
        mode = AnalysisMode.SCORE_GUIDED,
        scoreTitle = title,
        audioFileName = audioFileName,
        analysisDurationMs = 1_250L,
        alignmentConfidence = 0.88f,
        overallPitchDriftCents = -14.0,
        averageBpm = 118.0,
        expectedBpm = 120.0,
        totalMeasures = 12,
        issues = issues,
        measureDiagnostics = listOf(
            MeasureDiagnostic(2, pitchDriftCents = -10.0, localBpm = 119.0),
            MeasureDiagnostic(6, pitchDriftCents = -28.0, localBpm = 116.0),
            MeasureDiagnostic(10, pitchDriftCents = -5.0, localBpm = 124.0)
        ),
        alignmentCurve = emptyList(),
        pageLayouts = emptyList(),
        warnings = warnings
    )

    private fun defaultIssues(): List<ClinicIssue> = listOf(
        ClinicIssue(
            id = "i-intro",
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_FLAT,
            severity = IssueSeverity.WARNING,
            measureNumber = 2,
            beatInMeasure = 0.0,
            scoreStartSec = 2.0,
            scoreEndSec = 4.0,
            audioStartSec = 2.0,
            audioEndSec = 4.0,
            deviationCents = -24.0,
            expectedMidiPitches = intArrayOf(58, 63), // B♭3, E♭4
            observedMidiPitch = 58,
            attributedParts = listOf("Lead"),
            attributionConfidence = AttributionConfidence.HIGH,
            titleJa = "Lead の音程が低めです",
            detailJa = "B♭3 に対して -24¢ 低下しています。",
            adviceJa = "息の支えを保ち長3度を意識してください"
        ),
        ClinicIssue(
            id = "i-1a",
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_CHORD_DRIFT,
            severity = IssueSeverity.CRITICAL,
            measureNumber = 6,
            beatInMeasure = 2.0,
            scoreStartSec = 10.0,
            scoreEndSec = 12.0,
            audioStartSec = 10.0,
            audioEndSec = 12.0,
            deviationCents = -38.0,
            expectedMidiPitches = intArrayOf(58, 63),
            attributedParts = listOf("3rd", "Bass"),
            attributionConfidence = AttributionConfidence.MEDIUM,
            titleJa = "和音全体が下方へドリフトしています",
            detailJa = "セクション 1A の和音中心が下がっています。",
            adviceJa = "Bass の根音を基準に響きを積み直しましょう"
        ),
        ClinicIssue(
            id = "i-1b",
            category = IssueCategory.RHYTHM,
            type = IssueType.RHYTHM_RUSHING,
            severity = IssueSeverity.WARNING,
            measureNumber = 10,
            beatInMeasure = 1.0,
            scoreStartSec = 18.0,
            scoreEndSec = 20.0,
            audioStartSec = 18.0,
            audioEndSec = 20.0,
            deviationMs = -55.0,
            localBpm = 126.0,
            expectedBpm = 120.0,
            attributedParts = emptyList(),
            attributionConfidence = AttributionConfidence.ENSEMBLE,
            titleJa = "テンポが前倒しになっています",
            detailJa = "1B 突入時に走り傾向が見られます。",
            adviceJa = "拍の裏を感じて縦を揃えましょう"
        )
    )
}
