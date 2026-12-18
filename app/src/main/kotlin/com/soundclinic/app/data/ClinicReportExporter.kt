package com.soundclinic.app.data

import com.soundclinic.app.ui.components.MacroFeedbackGenerator
import com.soundclinic.app.ui.components.PartHealthAggregator
import com.soundclinic.app.ui.components.RehearsalHealthScore
import com.soundclinic.app.ui.components.RehearsalScoreCalculator
import com.soundclinic.app.ui.components.SectionHotspot
import com.soundclinic.app.ui.components.SectionHotspotRanker
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScoreDocument
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * Pure Kotlin deterministic clinic report exporter generating:
 * - Crisp Japanese rehearsal Markdown sheets for messaging apps (LINE / Slack / Discord)
 * - Standalone printable Swiss-styled HTML reports with strict XSS escaping
 */
object ClinicReportExporter {

    private const val DEFAULT_PRE_MARK_SECTION = "Intro"
    private const val DEFAULT_UNMARKED_SECTION = "全体"
    private const val MAX_ISSUES_PER_REPORT = 60

    private val EXPORT_DATE_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.US)

    /**
     * Generates a crisp Japanese Markdown clinic sheet suitable for sharing in LINE / Slack / Discord.
     */
    fun toMarkdown(
        report: AnalysisReport,
        score: ScoreDocument? = null,
        healthScore: RehearsalHealthScore? = null,
        exportedAtEpochMs: Long? = null
    ): String {
        val resolvedScore = healthScore ?: RehearsalScoreCalculator.compute(report)
        val title = resolveTitle(report, score)
        val modeLabel = ClinicFormatters.analysisModeLabelJa(report.mode)
        val dateLabel = formatExportDate(exportedAtEpochMs)
        val driftText = report.overallPitchDriftCents?.let { ClinicFormatters.formatCents(it) } ?: "--"
        val bpmText = formatBpmSummary(report.averageBpm, report.expectedBpm)
        val harmonyCount = report.issues.count { it.category == IssueCategory.HARMONY }
        val rhythmCount = report.issues.count { it.category == IssueCategory.RHYTHM }
        val criticalCount = report.issues.count { it.severity == IssueSeverity.CRITICAL }
        val partRows = PartHealthAggregator.buildRows(report.issues, score?.parts.orEmpty())
        val hotspots = SectionHotspotRanker.rankTopHotspots(report, score, maxCount = 5)
        val macro = MacroFeedbackGenerator.generate(report, score)
        val keyFifthsByMeasure = buildKeyFifthsMap(score)
        val groupedIssues = groupPrioritizedIssuesBySection(report.issues, score)

        return buildString {
            appendLine("# SoundClinic 診断レポート — $title")
            appendLine()
            if (dateLabel != null) {
                appendLine("- 日時: $dateLabel")
            }
            appendLine("- 診断モード: $modeLabel")
            if (report.audioFileName.isNotBlank()) {
                appendLine("- 対象音源: ${report.audioFileName}")
            }
            appendLine("- 総合スコア: **${resolvedScore.overallScore}/100**（ランク ${resolvedScore.gradeLabel}）")
            appendLine("  - 音程 ${resolvedScore.pitchScore} / リズム ${resolvedScore.rhythmScore} / アンサンブル ${resolvedScore.ensembleScore}")
            appendLine("  - 総評: ${resolvedScore.summaryJa}")
            appendLine("- 全体ピッチ推移: $driftText")
            appendLine("- 平均 / 基準BPM: $bpmText")
            appendLine("- 検出件数: 合計 ${report.issues.size}件（和声 ${harmonyCount}件 / リズム ${rhythmCount}件 / 重大 ${criticalCount}件）")

            if (report.warnings.isNotEmpty()) {
                appendLine()
                appendLine("## 注意事項")
                for (warning in report.warnings) {
                    appendLine("- $warning")
                }
            }

            appendLine()
            appendLine("## 全体総評（マクロ診断）")
            appendLine("**${macro.headlineJa}**")
            appendLine()
            appendLine(macro.overallVerdictJa)
            if (macro.phaseProfiles.isNotEmpty()) {
                appendLine()
                appendLine("| 区分 | 小節範囲 | ピッチ傾向 | リズム傾向 | 和声 / リズム |")
                appendLine("| --- | --- | --- | --- | --- |")
                for (phase in macro.phaseProfiles) {
                    appendLine(
                        "| ${escapeMarkdownCell(phase.phaseNameJa)} | ${escapeMarkdownCell(phase.measureRangeLabel)} | ${escapeMarkdownCell(phase.pitchStatusJa)} | ${escapeMarkdownCell(phase.rhythmStatusJa)} | 和声${phase.harmonyCount} / リズム${phase.rhythmCount} |"
                    )
                }
            }
            appendLine()
            appendLine("- **ピッチ・和声の傾向（${macro.pitchInsight.tendencyBadgeJa}）**: ${macro.pitchInsight.narrativeJa}")
            if (macro.pitchInsight.hotspotZones.isNotEmpty()) {
                val zoneLine = macro.pitchInsight.hotspotZones.joinToString(" / ") {
                    "${it.labelJa}（${it.dominantPatternJa}・${it.issueCount}件）"
                }
                appendLine("  - 集中箇所: $zoneLine")
            }
            macro.pitchInsight.vulnerablePartsJa?.let { partsJa ->
                appendLine("  - 要確認パート: $partsJa")
            }
            appendLine("- **リズム・テンポの傾向（${macro.rhythmInsight.tendencyBadgeJa}）**: ${macro.rhythmInsight.narrativeJa}")
            if (macro.rhythmInsight.hotspotZones.isNotEmpty()) {
                val zoneLine = macro.rhythmInsight.hotspotZones.joinToString(" / ") {
                    "${it.labelJa}（${it.dominantPatternJa}・${it.issueCount}件）"
                }
                appendLine("  - 集中箇所: $zoneLine")
            }
            macro.rhythmInsight.vulnerablePartsJa?.let { partsJa ->
                appendLine("  - 要確認パート: $partsJa")
            }
            if (macro.strengthsJa.isNotEmpty()) {
                appendLine()
                appendLine("### 良い点")
                for (strength in macro.strengthsJa) {
                    appendLine("- $strength")
                }
            }
            if (macro.actionPlanJa.isNotEmpty()) {
                appendLine()
                appendLine("### 次の練習ポイント")
                macro.actionPlanJa.forEachIndexed { idx, step ->
                    appendLine("${idx + 1}. $step")
                }
            }

            if (hotspots.isNotEmpty()) {
                appendLine()
                appendLine("## 優先練習箇所 Top 5")
                appendLine("| 順位 | セクション | 小節範囲 | 和声 / リズム | 重大 | 主な課題 |")
                appendLine("| ---: | --- | --- | --- | ---: | --- |")
                for (hotspot in hotspots) {
                    val rankText = String.format(Locale.US, "%02d", hotspot.rank)
                    val rangeText = formatHotspotMeasureRange(hotspot)
                    appendLine(
                        "| $rankText | ${escapeMarkdownCell(hotspot.sectionLabel)} | $rangeText | 和声${hotspot.harmonyCount} / リズム${hotspot.rhythmCount} | ${hotspot.criticalCount} | ${escapeMarkdownCell(hotspot.primaryCauseJa)} |"
                    )
                }
            }

            appendLine()
            appendLine("## パート別診断サマリー")
            appendLine("| パート | 和声 | リズム | 重大 | 合計 |")
            appendLine("| --- | ---: | ---: | ---: | ---: |")
            for (row in partRows) {
                appendLine(
                    "| ${escapeMarkdownCell(row.displayLabel)} | ${row.harmonyCount} | ${row.rhythmCount} | ${row.criticalCount} | ${row.totalCount} |"
                )
            }

            appendLine()
            appendLine("## 優先指摘事項（セクション別）")
            if (groupedIssues.isEmpty()) {
                appendLine()
                appendLine("基準超過の指摘はありません。良好なアンサンブル状態です。")
            } else {
                for (section in groupedIssues) {
                    appendLine()
                    appendLine("### ${section.sectionLabel}")
                    for (issue in section.issues) {
                        val measureLabel = ClinicFormatters.formatMeasureIndex(issue.measureNumber)
                        val beatLabel = ClinicFormatters.formatBeat(issue.beatInMeasure)
                        val categoryLabel = ClinicFormatters.categoryLabelJa(issue.category)
                        val severityLabel = ClinicFormatters.severityLabelJa(issue.severity)
                        val partsLabel = formatAttributedParts(issue)
                        val metricLabel = formatConcreteMetric(issue, keyFifthsByMeasure[issue.measureNumber] ?: 0)

                        appendLine(
                            "- **[$severityLabel / $categoryLabel] $measureLabel $beatLabel**（$partsLabel）— $metricLabel: ${issue.titleJa}"
                        )
                        if (issue.detailJa.isNotBlank()) {
                            appendLine("  - 詳細: ${issue.detailJa}")
                        }
                        if (issue.adviceJa.isNotBlank()) {
                            appendLine("  - 助言: ${issue.adviceJa}")
                        }
                    }
                }
            }
        }.trimEnd() + "\n"
    }

    /**
     * Generates a standalone printable Swiss-styled HTML5 clinic report with strict XSS escaping.
     */
    fun toSwissHtml(
        report: AnalysisReport,
        score: ScoreDocument? = null,
        healthScore: RehearsalHealthScore? = null,
        exportedAtEpochMs: Long? = null
    ): String {
        val resolvedScore = healthScore ?: RehearsalScoreCalculator.compute(report)
        val title = resolveTitle(report, score)
        val modeLabel = ClinicFormatters.analysisModeLabelJa(report.mode)
        val dateLabel = formatExportDate(exportedAtEpochMs)
        val driftText = report.overallPitchDriftCents?.let { ClinicFormatters.formatCents(it) } ?: "--"
        val bpmText = formatBpmSummary(report.averageBpm, report.expectedBpm)
        val harmonyCount = report.issues.count { it.category == IssueCategory.HARMONY }
        val rhythmCount = report.issues.count { it.category == IssueCategory.RHYTHM }
        val criticalCount = report.issues.count { it.severity == IssueSeverity.CRITICAL }
        val partRows = PartHealthAggregator.buildRows(report.issues, score?.parts.orEmpty())
        val hotspots = SectionHotspotRanker.rankTopHotspots(report, score, maxCount = 5)
        val macro = MacroFeedbackGenerator.generate(report, score)
        val keyFifthsByMeasure = buildKeyFifthsMap(score)
        val groupedIssues = groupPrioritizedIssuesBySection(report.issues, score)

        return buildString {
            appendLine("<!DOCTYPE html>")
            appendLine("<html lang=\"ja\">")
            appendLine("<head>")
            appendLine("<meta charset=\"UTF-8\">")
            appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">")
            appendLine("<title>SoundClinic 診断レポート — ${escapeHtml(title)}</title>")
            appendLine("<style>")
            appendLine("  * { box-sizing: border-box; }")
            appendLine("  body { margin: 0; padding: 24px; background: #FFFFFF; color: #111111; font-family: -apple-system, BlinkMacSystemFont, \"Hiragino Kaku Gothic ProN\", \"Noto Sans JP\", \"Segoe UI\", sans-serif; line-height: 1.5; }")
            appendLine("  .sheet { max-width: 880px; margin: 0 auto; }")
            appendLine("  .tnum { font-variant-numeric: tabular-nums; }")
            appendLine("  header { border-bottom: 2px solid #111111; padding-bottom: 14px; margin-bottom: 18px; display: flex; justify-content: space-between; align-items: flex-end; gap: 16px; }")
            appendLine("  .brand { display: flex; align-items: center; gap: 10px; }")
            appendLine("  .brand-bar { width: 6px; height: 28px; background: #E4002B; display: inline-block; }")
            appendLine("  h1 { margin: 0; font-size: 22px; font-weight: 700; letter-spacing: -0.01em; }")
            appendLine("  .meta { font-size: 12px; color: #55555C; margin-top: 4px; }")
            appendLine("  .score-box { text-align: right; }")
            appendLine("  .score-num { font-size: 32px; font-weight: 700; line-height: 1; }")
            appendLine("  .score-grade { display: inline-block; background: #111111; color: #FFFFFF; padding: 2px 8px; font-size: 12px; font-weight: 700; margin-left: 6px; }")
            appendLine("  .kpi-grid { display: grid; grid-template-columns: repeat(4, 1fr); border: 1px solid #D8D8DE; margin-bottom: 18px; }")
            appendLine("  .kpi-cell { padding: 10px 12px; border-right: 1px solid #D8D8DE; }")
            appendLine("  .kpi-cell:last-child { border-right: none; }")
            appendLine("  .kpi-label { font-size: 11px; color: #55555C; text-transform: uppercase; }")
            appendLine("  .kpi-val { font-size: 16px; font-weight: 700; margin-top: 2px; }")
            appendLine("  .kpi-accent { color: #E4002B; }")
            appendLine("  .summary-note { background: #F5F5F7; border: 1px solid #D8D8DE; padding: 10px 12px; font-size: 13px; margin-bottom: 18px; }")
            appendLine("  .warnings { background: #FFF2F4; border: 1px solid #E4002B; color: #E4002B; padding: 10px 12px; font-size: 12px; margin-bottom: 18px; }")
            appendLine("  h2 { font-size: 15px; font-weight: 700; margin: 22px 0 8px 0; padding-bottom: 4px; border-bottom: 1.5px solid #111111; }")
            appendLine("  h3 { font-size: 13px; font-weight: 700; margin: 14px 0 6px 0; padding: 4px 8px; background: #F5F5F7; border-left: 3px solid #E4002B; }")
            appendLine("  table { width: 100%; border-collapse: collapse; border: 1px solid #D8D8DE; font-size: 13px; margin-bottom: 12px; }")
            appendLine("  th, td { border: 1px solid #D8D8DE; padding: 7px 10px; text-align: left; vertical-align: top; }")
            appendLine("  th { background: #F5F5F7; font-weight: 700; font-size: 12px; color: #111111; }")
            appendLine("  td.num, th.num { text-align: right; }")
            appendLine("  .badge-crit { display: inline-block; background: #E4002B; color: #FFFFFF; font-size: 11px; font-weight: 700; padding: 1px 6px; }")
            appendLine("  .badge-warn { display: inline-block; background: #FFFFFF; color: #E4002B; border: 1.5px solid #E4002B; font-size: 11px; font-weight: 700; padding: 0 5px; }")
            appendLine("  .badge-cat { display: inline-block; background: #F5F5F7; color: #111111; border: 1px solid #D8D8DE; font-size: 11px; font-weight: 600; padding: 1px 6px; margin-right: 4px; }")
            appendLine("  .advice { margin-top: 4px; font-size: 12px; color: #111111; background: #F5F5F7; border-left: 2px solid #E4002B; padding: 4px 8px; }")
            appendLine("  .detail { margin-top: 3px; font-size: 12px; color: #55555C; }")
            appendLine("  .metric { font-weight: 700; color: #E4002B; white-space: nowrap; }")
            appendLine("  .empty { border: 1px solid #D8D8DE; background: #F5F5F7; padding: 12px; font-size: 13px; color: #55555C; }")
            appendLine("  .macro-box { border: 1px solid #111111; background: #FFFFFF; padding: 12px; margin-bottom: 12px; }")
            appendLine("  .macro-headline { font-size: 14px; font-weight: 700; margin-bottom: 4px; }")
            appendLine("  .macro-verdict { font-size: 12px; color: #55555C; }")
            appendLine("  .macro-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 10px; margin-bottom: 12px; }")
            appendLine("  .macro-card { border: 1px solid #D8D8DE; padding: 10px 12px; background: #FFFFFF; font-size: 12px; }")
            appendLine("  .macro-card-head { display: flex; justify-content: space-between; align-items: center; gap: 8px; margin-bottom: 6px; font-weight: 700; }")
            appendLine("  .badge-concern { display: inline-block; background: #E4002B; color: #FFFFFF; font-size: 11px; font-weight: 700; padding: 1px 6px; }")
            appendLine("  .badge-stable { display: inline-block; background: #111111; color: #FFFFFF; font-size: 11px; font-weight: 700; padding: 1px 6px; }")
            appendLine("  .macro-list { margin: 4px 0 0 0; padding-left: 18px; font-size: 12px; }")
            appendLine("  .macro-list li { margin-bottom: 3px; }")
            appendLine("  @media print { body { padding: 0; } .sheet { max-width: none; } }")
            appendLine("</style>")
            appendLine("</head>")
            appendLine("<body>")
            appendLine("<div class=\"sheet\">")

            appendLine("<header>")
            appendLine("  <div>")
            appendLine("    <div class=\"brand\"><span class=\"brand-bar\"></span><h1>${escapeHtml(title)}</h1></div>")
            append("    <div class=\"meta tnum\">SoundClinic 診断レポート / ${escapeHtml(modeLabel)}")
            if (dateLabel != null) {
                append(" / ${escapeHtml(dateLabel)}")
            }
            if (report.audioFileName.isNotBlank()) {
                append(" / ${escapeHtml(report.audioFileName)}")
            }
            appendLine("</div>")
            appendLine("  </div>")
            appendLine("  <div class=\"score-box tnum\">")
            val scoreAccent = if (resolvedScore.overallScore < 60) " kpi-accent" else ""
            appendLine("    <div class=\"score-num$scoreAccent\">${resolvedScore.overallScore}<span style=\"font-size:15px;color:#55555C;\">/100</span><span class=\"score-grade\">${escapeHtml(resolvedScore.gradeLabel)}</span></div>")
            appendLine("    <div class=\"meta\">音程 ${resolvedScore.pitchScore} / リズム ${resolvedScore.rhythmScore} / アンサンブル ${resolvedScore.ensembleScore}</div>")
            appendLine("  </div>")
            appendLine("</header>")

            appendLine("<div class=\"kpi-grid tnum\">")
            appendLine("  <div class=\"kpi-cell\"><div class=\"kpi-label\">全体ピッチ推移</div><div class=\"kpi-val\">${escapeHtml(driftText)}</div></div>")
            appendLine("  <div class=\"kpi-cell\"><div class=\"kpi-label\">平均 / 基準BPM</div><div class=\"kpi-val\">${escapeHtml(bpmText)}</div></div>")
            val hClass = if (harmonyCount > 0) " kpi-accent" else ""
            val rClass = if (rhythmCount > 0) " kpi-accent" else ""
            appendLine("  <div class=\"kpi-cell\"><div class=\"kpi-label\">和声指摘</div><div class=\"kpi-val$hClass\">${harmonyCount}件</div></div>")
            appendLine("  <div class=\"kpi-cell\"><div class=\"kpi-label\">リズム指摘</div><div class=\"kpi-val$rClass\">${rhythmCount}件（重大 ${criticalCount}）</div></div>")
            appendLine("</div>")

            appendLine("<div class=\"summary-note\"><strong>総評:</strong> ${escapeHtml(resolvedScore.summaryJa)}</div>")

            if (report.warnings.isNotEmpty()) {
                appendLine("<div class=\"warnings\">")
                for (warning in report.warnings) {
                    appendLine("  <div>• ${escapeHtml(warning)}</div>")
                }
                appendLine("</div>")
            }

            appendLine("<h2>全体総評（マクロ診断）</h2>")
            appendLine("<div class=\"macro-box\">")
            appendLine("  <div class=\"macro-headline\">${escapeHtml(macro.headlineJa)}</div>")
            appendLine("  <div class=\"macro-verdict tnum\">${escapeHtml(macro.overallVerdictJa)}</div>")
            appendLine("</div>")
            if (macro.phaseProfiles.isNotEmpty()) {
                appendLine("<table class=\"tnum\">")
                appendLine("  <thead><tr><th style=\"width:72px;\">区分</th><th style=\"width:120px;\">小節範囲</th><th>ピッチ傾向</th><th>リズム傾向</th><th style=\"width:136px;\">和声 / リズム</th></tr></thead>")
                appendLine("  <tbody>")
                for (phase in macro.phaseProfiles) {
                    val pitchClass = if (phase.pitchHasConcern) " class=\"kpi-accent\"" else ""
                    val rhythmClass = if (phase.rhythmHasConcern) " class=\"kpi-accent\"" else ""
                    appendLine(
                        "    <tr><td><strong>${escapeHtml(phase.phaseNameJa)}</strong></td><td>${escapeHtml(phase.measureRangeLabel)}</td><td$pitchClass>${escapeHtml(phase.pitchStatusJa)}</td><td$rhythmClass>${escapeHtml(phase.rhythmStatusJa)}</td><td>和声${phase.harmonyCount} / リズム${phase.rhythmCount}</td></tr>"
                    )
                }
                appendLine("  </tbody>")
                appendLine("</table>")
            }
            appendLine("<div class=\"macro-grid\">")
            for ((catTitle, insight) in listOf("ピッチ・和声の傾向" to macro.pitchInsight, "リズム・テンポの傾向" to macro.rhythmInsight)) {
                val badgeCls = if (insight.hasConcern) "badge-concern" else "badge-stable"
                appendLine("  <div class=\"macro-card\">")
                appendLine("    <div class=\"macro-card-head\"><span>${escapeHtml(catTitle)}</span><span class=\"$badgeCls\">${escapeHtml(insight.tendencyBadgeJa)}</span></div>")
                appendLine("    <div class=\"tnum\">${escapeHtml(insight.narrativeJa)}</div>")
                if (insight.hotspotZones.isNotEmpty()) {
                    val zonesText = insight.hotspotZones.joinToString(" / ") {
                        "${it.labelJa}（${it.dominantPatternJa}・${it.issueCount}件）"
                    }
                    appendLine("    <div class=\"detail tnum\"><strong>集中箇所:</strong> ${escapeHtml(zonesText)}</div>")
                }
                insight.vulnerablePartsJa?.let { partsJa ->
                    appendLine("    <div class=\"detail tnum\"><strong>要確認パート:</strong> ${escapeHtml(partsJa)}</div>")
                }
                appendLine("  </div>")
            }
            appendLine("</div>")
            if (macro.strengthsJa.isNotEmpty() || macro.actionPlanJa.isNotEmpty()) {
                appendLine("<div class=\"macro-grid\">")
                appendLine("  <div class=\"macro-card\">")
                appendLine("    <div class=\"macro-card-head\"><span>良い点</span></div>")
                if (macro.strengthsJa.isNotEmpty()) {
                    appendLine("    <ul class=\"macro-list tnum\">")
                    for (strength in macro.strengthsJa) {
                        appendLine("      <li>${escapeHtml(strength)}</li>")
                    }
                    appendLine("    </ul>")
                } else {
                    appendLine("    <div class=\"detail\">特記事項なし</div>")
                }
                appendLine("  </div>")
                appendLine("  <div class=\"macro-card\" style=\"background:#F5F5F7;\">")
                appendLine("    <div class=\"macro-card-head\"><span class=\"kpi-accent\">次の練習ポイント</span></div>")
                if (macro.actionPlanJa.isNotEmpty()) {
                    appendLine("    <ol class=\"macro-list tnum\">")
                    for (step in macro.actionPlanJa) {
                        appendLine("      <li>${escapeHtml(step)}</li>")
                    }
                    appendLine("    </ol>")
                } else {
                    appendLine("    <div class=\"detail\">特記事項なし</div>")
                }
                appendLine("  </div>")
                appendLine("</div>")
            }

            if (hotspots.isNotEmpty()) {
                appendLine("<h2>優先練習箇所 Top 5</h2>")
                appendLine("<table class=\"tnum\">")
                appendLine("  <thead><tr><th class=\"num\" style=\"width:52px;\">順位</th><th style=\"width:96px;\">セクション</th><th style=\"width:128px;\">小節範囲</th><th style=\"width:136px;\">和声 / リズム</th><th class=\"num\" style=\"width:60px;\">重大</th><th>主な課題</th></tr></thead>")
                appendLine("  <tbody>")
                for (hotspot in hotspots) {
                    val rankText = String.format(Locale.US, "%02d", hotspot.rank)
                    val rankClass = if (hotspot.rank == 1) "num kpi-accent" else "num"
                    val critClass = if (hotspot.criticalCount > 0) "num kpi-accent" else "num"
                    val rangeText = formatHotspotMeasureRange(hotspot)
                    appendLine(
                        "    <tr><td class=\"$rankClass\"><strong>$rankText</strong></td><td><strong>${escapeHtml(hotspot.sectionLabel)}</strong></td><td>${escapeHtml(rangeText)}</td><td>和声${hotspot.harmonyCount} / リズム${hotspot.rhythmCount}</td><td class=\"$critClass\">${hotspot.criticalCount}</td><td>${escapeHtml(hotspot.primaryCauseJa)}</td></tr>"
                    )
                }
                appendLine("  </tbody>")
                appendLine("</table>")
            }

            appendLine("<h2>パート別診断サマリー</h2>")
            appendLine("<table class=\"tnum\">")
            appendLine("  <thead><tr><th>パート</th><th class=\"num\">和声</th><th class=\"num\">リズム</th><th class=\"num\">重大</th><th class=\"num\">合計</th></tr></thead>")
            appendLine("  <tbody>")
            for (row in partRows) {
                val critStyle = if (row.criticalCount > 0) " class=\"num kpi-accent\"" else " class=\"num\""
                appendLine(
                    "    <tr><td>${escapeHtml(row.displayLabel)}</td><td class=\"num\">${row.harmonyCount}</td><td class=\"num\">${row.rhythmCount}</td><td$critStyle>${row.criticalCount}</td><td class=\"num\">${row.totalCount}</td></tr>"
                )
            }
            appendLine("  </tbody>")
            appendLine("</table>")

            appendLine("<h2>優先指摘事項（セクション別）</h2>")
            if (groupedIssues.isEmpty()) {
                appendLine("<div class=\"empty\">基準超過の指摘はありません。良好なアンサンブル状態です。</div>")
            } else {
                for (section in groupedIssues) {
                    appendLine("<h3>${escapeHtml(section.sectionLabel)}</h3>")
                    appendLine("<table>")
                    appendLine("  <thead><tr><th style=\"width:92px;\">位置</th><th style=\"width:128px;\">区分 / パート</th><th style=\"width:140px;\">計測値</th><th>指摘・助言</th></tr></thead>")
                    appendLine("  <tbody>")
                    for (issue in section.issues) {
                        val measureLabel = ClinicFormatters.formatMeasureIndex(issue.measureNumber)
                        val beatLabel = ClinicFormatters.formatBeat(issue.beatInMeasure)
                        val categoryLabel = ClinicFormatters.categoryLabelJa(issue.category)
                        val severityLabel = ClinicFormatters.severityLabelJa(issue.severity)
                        val badgeClass = if (issue.severity == IssueSeverity.CRITICAL) "badge-crit" else "badge-warn"
                        val partsLabel = formatAttributedParts(issue)
                        val metricLabel = formatConcreteMetric(issue, keyFifthsByMeasure[issue.measureNumber] ?: 0)

                        appendLine("    <tr>")
                        appendLine("      <td class=\"tnum\"><strong>${escapeHtml(measureLabel)}</strong><br><span style=\"font-size:11px;color:#55555C;\">${escapeHtml(beatLabel)}</span></td>")
                        appendLine("      <td><span class=\"badge-cat\">${escapeHtml(categoryLabel)}</span><span class=\"$badgeClass\">${escapeHtml(severityLabel)}</span><div style=\"margin-top:4px;font-size:12px;\">${escapeHtml(partsLabel)}</div></td>")
                        appendLine("      <td class=\"tnum metric\">${escapeHtml(metricLabel)}</td>")
                        append("      <td><strong>${escapeHtml(issue.titleJa)}</strong>")
                        if (issue.detailJa.isNotBlank()) {
                            append("<div class=\"detail\">${escapeHtml(issue.detailJa)}</div>")
                        }
                        if (issue.adviceJa.isNotBlank()) {
                            append("<div class=\"advice\"><strong>助言:</strong> ${escapeHtml(issue.adviceJa)}</div>")
                        }
                        appendLine("</td>")
                        appendLine("    </tr>")
                    }
                    appendLine("  </tbody>")
                    appendLine("</table>")
                }
            }

            appendLine("</div>")
            appendLine("</body>")
            appendLine("</html>")
        }
    }

    /** Escapes HTML special characters (`&`, `<`, `>`, `"`, `'`) to prevent XSS injection. */
    fun escapeHtml(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** Returns a safe ASCII filename stem for saving export files into `cacheDir/exports/`. */
    fun buildSafeExportBaseName(report: AnalysisReport): String {
        val raw = report.id.ifBlank { "clinic-report" }
        val sanitized = raw.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
            .take(48)
            .ifBlank { "clinic-report" }
        return "soundclinic_$sanitized"
    }

    private data class SectionIssueGroup(
        val sectionLabel: String,
        val issues: List<ClinicIssue>
    )

    private fun resolveTitle(report: AnalysisReport, score: ScoreDocument?): String =
        report.scoreTitle.trim().takeIf { it.isNotEmpty() }
            ?: score?.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: report.audioFileName.trim().takeIf { it.isNotEmpty() }
            ?: "無題セッション"

    private fun formatExportDate(epochMs: Long?): String? {
        if (epochMs == null || epochMs <= 0L) return null
        return runCatching {
            Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(EXPORT_DATE_FORMATTER)
        }.getOrNull()
    }

    private fun formatBpmSummary(avgBpm: Double?, expBpm: Double?): String = when {
        avgBpm != null && expBpm != null ->
            "${ClinicFormatters.formatBpm(avgBpm)} / ${ClinicFormatters.formatBpm(expBpm)}"
        avgBpm != null -> ClinicFormatters.formatBpm(avgBpm)
        expBpm != null -> "-- / ${ClinicFormatters.formatBpm(expBpm)}"
        else -> "--"
    }

    private fun formatAttributedParts(issue: ClinicIssue): String =
        if (issue.attributedParts.isEmpty()) "全体" else issue.attributedParts.joinToString(" / ")

    private fun formatConcreteMetric(issue: ClinicIssue, keyFifths: Int): String {
        val preferFlats = keyFifths < 0
        val parts = ArrayList<String>(3)
        parts.add(ClinicFormatters.issueShortMetric(issue))

        if (issue.expectedMidiPitches.isNotEmpty()) {
            val expectedNames = issue.expectedMidiPitches
                .distinct()
                .sorted()
                .joinToString(" ") { MusicTheoryUtil.midiToNoteName(it, preferFlats) }
            parts.add("基準:$expectedNames")
        }
        issue.observedMidiPitch?.let { obs ->
            parts.add("実測:${MusicTheoryUtil.midiToNoteName(obs, preferFlats)}")
        }
        return parts.joinToString(" / ")
    }

    private fun buildKeyFifthsMap(score: ScoreDocument?): Map<Int, Int> {
        if (score == null || score.measures.isEmpty()) return emptyMap()
        return score.measures.associate { it.number to it.keyFifths }
    }

    private fun groupPrioritizedIssuesBySection(
        issues: List<ClinicIssue>,
        score: ScoreDocument?
    ): List<SectionIssueGroup> {
        if (issues.isEmpty()) return emptyList()

        val sortedMeasures = score?.measures?.sortedBy { it.number }.orEmpty()
        val hasAnyRehearsalMark = sortedMeasures.any { !it.rehearsalMark.isNullOrBlank() }

        val measureToSection = HashMap<Int, String>(sortedMeasures.size)
        val sectionOrder = LinkedHashMap<String, Int>()
        if (hasAnyRehearsalMark) {
            var currentSection = DEFAULT_PRE_MARK_SECTION
            for (measure in sortedMeasures) {
                val mark = measure.rehearsalMark?.trim()?.takeIf { it.isNotEmpty() }
                if (mark != null) {
                    currentSection = mark
                }
                measureToSection[measure.number] = currentSection
                sectionOrder.putIfAbsent(currentSection, sectionOrder.size)
            }
        }

        val prioritized = issues
            .sortedWith(
                compareByDescending<ClinicIssue> { it.severity == IssueSeverity.CRITICAL }
                    .thenByDescending { issueMagnitudeScore(it) }
                    .thenBy { it.measureNumber }
                    .thenBy { it.beatInMeasure }
            )
            .take(MAX_ISSUES_PER_REPORT)

        val buckets = LinkedHashMap<String, MutableList<ClinicIssue>>()
        val orderedIssues = prioritized.sortedWith(
            compareBy<ClinicIssue> {
                val label = resolveSectionLabel(it.measureNumber, measureToSection, hasAnyRehearsalMark)
                sectionOrder[label] ?: Int.MAX_VALUE
            }
                .thenByDescending { it.severity == IssueSeverity.CRITICAL }
                .thenBy { it.measureNumber }
                .thenBy { it.beatInMeasure }
        )

        for (issue in orderedIssues) {
            val sectionLabel = resolveSectionLabel(issue.measureNumber, measureToSection, hasAnyRehearsalMark)
            buckets.getOrPut(sectionLabel) { ArrayList() }.add(issue)
        }

        return buckets.entries.map { (label, list) ->
            SectionIssueGroup(sectionLabel = label, issues = list)
        }
    }

    private fun resolveSectionLabel(
        measureNumber: Int,
        measureToSection: Map<Int, String>,
        hasAnyRehearsalMark: Boolean
    ): String {
        if (!hasAnyRehearsalMark) return DEFAULT_UNMARKED_SECTION
        measureToSection[measureNumber]?.let { return it }
        // Fallback to nearest preceding measure with a known section
        var bestMeasure = Int.MIN_VALUE
        var bestLabel = DEFAULT_PRE_MARK_SECTION
        for ((m, label) in measureToSection) {
            if (m <= measureNumber && m > bestMeasure) {
                bestMeasure = m
                bestLabel = label
            }
        }
        return bestLabel
    }

    private fun issueMagnitudeScore(issue: ClinicIssue): Double {
        issue.deviationCents?.takeIf { it.isFinite() }?.let { return abs(it) }
        issue.deviationMs?.takeIf { it.isFinite() }?.let { return abs(it) }
        val local = issue.localBpm
        val exp = issue.expectedBpm
        if (local != null && exp != null && local.isFinite() && exp.isFinite() && exp > 0.0) {
            return abs(local - exp) / exp * 100.0
        }
        return 0.0
    }

    private fun formatHotspotMeasureRange(hotspot: SectionHotspot): String =
        ClinicFormatters.formatMeasureRange(hotspot.startMeasure, hotspot.endMeasure)

    private fun escapeMarkdownCell(text: String): String =
        text.replace("\\", "\\\\")
            .replace("|", "\\|")
            .replace("\n", " ")
            .replace("\r", "")
}
