package com.soundclinic.dsp

import com.soundclinic.model.AnalysisConfig
import com.soundclinic.model.AnalysisMode
import com.soundclinic.model.AnalysisProgress
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AnalysisStage
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.AudioVisualContour
import com.soundclinic.model.BeatAlignmentPoint
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MeasureDiagnostic
import com.soundclinic.model.MeasureLayoutBox
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreReferenceTimeline
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Public facade for SoundClinic's DSP analysis pipeline supporting both score-guided
 * ([analyzeWithScore]) and truthful audio-only ([analyzeAudioOnly]) diagnostics.
 *
 * Thread-safe and re-entrant: per-run extractor and detector instances are isolated per invocation.
 */
class SoundClinicAnalyzer {

    /**
     * Runs full score-guided harmony & rhythm analysis against [score] and [timeline].
     */
    fun analyzeWithScore(
        audio16k: AudioBuffer,
        score: ScoreDocument,
        timeline: ScoreReferenceTimeline,
        config: AnalysisConfig = AnalysisConfig(),
        onProgress: (AnalysisProgress) -> Unit = {}
    ): AnalysisReport {
        val startNs = System.nanoTime()
        val normalizedAudio = ensure16kMono(audio16k)
        val warnings = ArrayList<String>()

        val expectedBpm = if (score.measures.isNotEmpty()) {
            score.measures.map { it.tempoBpm }.average()
        } else {
            null
        }

        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.FEATURE_EXTRACTION,
                stageProgress = 0.0f,
                overallProgress = 0.05f,
                messageJa = "音響特徴量（ピッチ・アタック）を抽出しています..."
            )
        )

        if (normalizedAudio.samples.isEmpty() || isAudioSilent(normalizedAudio.samples)) {
            warnings.add("音声信号が検出されませんでした（無音または極小音量です）。入力音声を確認してください。")
            onProgress(
                AnalysisProgress(
                    stage = AnalysisStage.DIAGNOSIS,
                    stageProgress = 1.0f,
                    overallProgress = 1.0f,
                    messageJa = "無音のため解析を完了しました。"
                )
            )
            val emptyDiagnostics = score.measures.map { MeasureDiagnostic(measureNumber = it.number) }
            return AnalysisReport(
                id = UUID.randomUUID().toString(),
                mode = AnalysisMode.SCORE_GUIDED,
                scoreTitle = score.title.ifBlank { "無題のスコア" },
                audioFileName = normalizedAudio.sourceFileName,
                analysisDurationMs = elapsedMs(startNs),
                alignmentConfidence = 0f,
                overallPitchDriftCents = null,
                averageBpm = null,
                expectedBpm = expectedBpm,
                totalMeasures = score.measures.size,
                issues = emptyList(),
                measureDiagnostics = emptyDiagnostics,
                alignmentCurve = emptyList(),
                pageLayouts = score.pageLayouts,
                warnings = warnings
            )
        }

        val (salience, onsetResult) = extractSalienceAndOnsetParallel(normalizedAudio)
        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.FEATURE_EXTRACTION,
                stageProgress = 0.6f,
                overallProgress = 0.30f,
                messageJa = "アタック（オンセット）特徴を抽出しています..."
            )
        )
        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.FEATURE_EXTRACTION,
                stageProgress = 1.0f,
                overallProgress = 0.45f,
                messageJa = "音響特徴量の抽出が完了しました。"
            )
        )

        if (score.measures.isEmpty() || timeline.frames.isEmpty()) {
            warnings.add("楽譜タイムラインが空のため、スコア参照アライメントを実行できませんでした。")
            onProgress(
                AnalysisProgress(
                    stage = AnalysisStage.DIAGNOSIS,
                    stageProgress = 1.0f,
                    overallProgress = 1.0f,
                    messageJa = "解析を完了しました。"
                )
            )
            val emptyDiagnostics = score.measures.map { MeasureDiagnostic(measureNumber = it.number) }
            return AnalysisReport(
                id = UUID.randomUUID().toString(),
                mode = AnalysisMode.SCORE_GUIDED,
                scoreTitle = score.title.ifBlank { "無題のスコア" },
                audioFileName = normalizedAudio.sourceFileName,
                analysisDurationMs = elapsedMs(startNs),
                alignmentConfidence = 0f,
                overallPitchDriftCents = null,
                averageBpm = null,
                expectedBpm = expectedBpm,
                totalMeasures = score.measures.size,
                issues = emptyList(),
                measureDiagnostics = emptyDiagnostics,
                alignmentCurve = emptyList(),
                pageLayouts = score.pageLayouts,
                warnings = warnings
            )
        }

        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.TIME_ALIGNMENT,
                stageProgress = 0.0f,
                overallProgress = 0.50f,
                messageJa = "楽譜と演奏音声を時間同期（DTW）しています..."
            )
        )

        val aligner = SubsequenceDtwAligner()
        val alignment = aligner.align(salience, onsetResult, score, timeline)

        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.TIME_ALIGNMENT,
                stageProgress = 1.0f,
                overallProgress = 0.75f,
                messageJa = "時間同期が完了しました。"
            )
        )

        if (alignment.alignmentConfidence < LOW_ALIGNMENT_CONFIDENCE) {
            val pct = (alignment.alignmentConfidence * 100f).roundToInt()
            warnings.add(
                "楽譜と演奏音声のアライメント信頼度が低下しています（信頼度: ${pct}%）。" +
                    "録音範囲・パート編成・繰り返し記号をご確認ください。"
            )
        }

        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.DIAGNOSIS,
                stageProgress = 0.0f,
                overallProgress = 0.80f,
                messageJa = "ハーモニーとリズムを診断しています..."
            )
        )

        val harmonyResult: HarmonyDetectionResult
        val rhythmIssues: List<ClinicIssue>
        if (alignment.alignmentConfidence < VERY_LOW_ALIGNMENT_CONFIDENCE) {
            harmonyResult = HarmonyDetectionResult(emptyList(), emptyMap(), null)
            rhythmIssues = emptyList()
            warnings.add("アライメント一致度が極端に低いため、音程・リズムの詳細判定を保留しました。")
        } else {
            val harmonyDetector = HarmonyDeviationDetector()
            harmonyResult = harmonyDetector.detect(score, timeline, alignment, salience, config)

            val rhythmDetector = RhythmDeviationDetector()
            rhythmIssues = rhythmDetector.detect(score, alignment, onsetResult, salience, config)
        }

        val allIssues = (harmonyResult.issues + rhythmIssues).sortedWith(
            compareBy<ClinicIssue> { it.measureNumber }.thenBy { it.beatInMeasure }.thenBy { it.id }
        )

        val measureDiagnostics = score.measures.map { measure ->
            val mStart = measure.startSec
            val mEnd = measure.startSec + measure.durationSec
            val matching = allIssues.filter { issue ->
                issue.measureNumber == measure.number ||
                    (issue.scoreEndSec > mStart + 1e-4 && issue.scoreStartSec < mEnd - 1e-4)
            }
            val worstSeverity = when {
                matching.any { it.severity == IssueSeverity.CRITICAL } -> IssueSeverity.CRITICAL
                matching.isNotEmpty() -> IssueSeverity.WARNING
                else -> null
            }
            MeasureDiagnostic(
                measureNumber = measure.number,
                pitchDriftCents = harmonyResult.measurePitchDriftCents[measure.number],
                localBpm = alignment.measureLocalBpm[measure.number],
                issueIds = matching.map { it.id },
                worstSeverity = worstSeverity
            )
        }

        val avgBpm = computeRobustAverageBpm(
            score = score,
            measureLocalBpm = alignment.measureLocalBpm,
            salience = salience,
            alignment = alignment
        )

        val totalScoreSec = max(
            score.totalDurationSec,
            score.measures.maxOfOrNull { it.startSec + it.durationSec } ?: 0.0
        )
        val visualContour = extractVisualContour(
            salience = salience,
            totalScoreSec = totalScoreSec,
            scoreToAudioSec = alignment::scoreToAudioSec
        )

        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.DIAGNOSIS,
                stageProgress = 1.0f,
                overallProgress = 1.0f,
                messageJa = "診断が完了しました。"
            )
        )

        return AnalysisReport(
            id = UUID.randomUUID().toString(),
            mode = AnalysisMode.SCORE_GUIDED,
            scoreTitle = score.title.ifBlank { "無題のスコア" },
            audioFileName = normalizedAudio.sourceFileName,
            analysisDurationMs = elapsedMs(startNs),
            alignmentConfidence = alignment.alignmentConfidence,
            overallPitchDriftCents = harmonyResult.overallPitchDriftCents,
            averageBpm = avgBpm,
            expectedBpm = expectedBpm,
            totalMeasures = score.measures.size,
            issues = allIssues,
            measureDiagnostics = measureDiagnostics,
            alignmentCurve = alignment.alignmentCurve,
            pageLayouts = score.pageLayouts,
            warnings = warnings,
            visualContour = visualContour
        )
    }

    /**
     * Runs truthful audio-only harmony & rhythm diagnostics without fabricating score-dependent
     * wrong-tone errors or part attributions.
     */
    fun analyzeAudioOnly(
        audio16k: AudioBuffer,
        pageLayouts: List<MeasureLayoutBox> = emptyList(),
        estimatedMeasureCount: Int? = null,
        userBpmHint: Double? = null,
        config: AnalysisConfig = AnalysisConfig(),
        onProgress: (AnalysisProgress) -> Unit = {}
    ): AnalysisReport {
        val startNs = System.nanoTime()
        val normalizedAudio = ensure16kMono(audio16k)
        val mode = if (pageLayouts.isNotEmpty()) AnalysisMode.AUDIO_ONLY_WITH_PDF else AnalysisMode.AUDIO_ONLY
        val scoreTitle = if (pageLayouts.isNotEmpty()) "PDF楽譜（オーディオ解析）" else "オーディオ単独解析"
        val sanitizedBpmHint = userBpmHint?.takeIf { it.isFinite() && it > 0.0 }?.coerceIn(30.0, 240.0)

        val warnings = ArrayList<String>()
        warnings.add("スコア情報（MusicXML/MIDI）がないためオーディオ単独解析モードで診断しています（誤音・パート別の特定は行いません）。")

        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.FEATURE_EXTRACTION,
                stageProgress = 0.0f,
                overallProgress = 0.05f,
                messageJa = "音響特徴量（ピッチ・ビート）を抽出しています..."
            )
        )

        val fallbackMeasureCount = estimatedMeasureCount?.coerceAtLeast(1)
            ?: pageLayouts.maxOfOrNull { it.measureNumber }
            ?: 0

        if (normalizedAudio.samples.isEmpty() || isAudioSilent(normalizedAudio.samples)) {
            warnings.add("音声信号が検出されませんでした（無音または極小音量です）。入力音声を確認してください。")
            onProgress(
                AnalysisProgress(
                    stage = AnalysisStage.DIAGNOSIS,
                    stageProgress = 1.0f,
                    overallProgress = 1.0f,
                    messageJa = "無音のため解析を完了しました。"
                )
            )
            val emptyDiags = if (fallbackMeasureCount > 0) {
                (1..fallbackMeasureCount).map { MeasureDiagnostic(measureNumber = it) }
            } else {
                emptyList()
            }
            return AnalysisReport(
                id = UUID.randomUUID().toString(),
                mode = mode,
                scoreTitle = scoreTitle,
                audioFileName = normalizedAudio.sourceFileName,
                analysisDurationMs = elapsedMs(startNs),
                alignmentConfidence = 0f,
                overallPitchDriftCents = null,
                averageBpm = null,
                expectedBpm = sanitizedBpmHint,
                totalMeasures = fallbackMeasureCount,
                issues = emptyList(),
                measureDiagnostics = emptyDiags,
                alignmentCurve = emptyList(),
                pageLayouts = pageLayouts,
                warnings = warnings
            )
        }

        val (salience, onsetResult) = extractSalienceAndOnsetParallel(normalizedAudio)
        val onsetDetector = PercussiveOnsetDetector()
        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.FEATURE_EXTRACTION,
                stageProgress = 0.6f,
                overallProgress = 0.30f,
                messageJa = "オンセット特徴を抽出しています..."
            )
        )
        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.FEATURE_EXTRACTION,
                stageProgress = 1.0f,
                overallProgress = 0.45f,
                messageJa = "特徴抽出が完了しました。"
            )
        )

        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.TIME_ALIGNMENT,
                stageProgress = 0.0f,
                overallProgress = 0.50f,
                messageJa = "DPビートトラッキングで拍節を推定しています..."
            )
        )

        val beats = onsetDetector.trackBeats(onsetResult.odf, onsetResult.hopSec, sanitizedBpmHint)
        val ibis = ArrayList<Double>()
        for (i in 1 until beats.size) {
            val dt = beats[i] - beats[i - 1]
            if (dt in 0.25..1.60) ibis.add(dt)
        }
        val medianBpm = if (ibis.isNotEmpty()) {
            val sorted = ibis.sorted()
            (60.0 / sorted[sorted.size / 2]).coerceIn(30.0, 240.0)
        } else {
            sanitizedBpmHint
        }
        val referenceBpm = sanitizedBpmHint ?: medianBpm

        // Identify vocal activity span
        var peakRms = 0f
        for (r in salience.frameRms) if (r > peakRms) peakRms = r
        val activeThresh = max(1e-4f, min(0.015f, peakRms * 0.08f))
        var firstActiveFrame = -1
        var lastActiveFrame = -1
        for (f in 0 until salience.numFrames) {
            if (salience.frameRms[f] >= activeThresh) {
                if (firstActiveFrame < 0) firstActiveFrame = f
                lastActiveFrame = f
            }
        }
        val activeStartSec = if (firstActiveFrame >= 0) firstActiveFrame * salience.hopSec else 0.0
        val activeEndSec = if (lastActiveFrame >= 0) {
            (lastActiveFrame + 1) * salience.hopSec
        } else {
            normalizedAudio.durationSec
        }
        val activeDurSec = (activeEndSec - activeStartSec).coerceAtLeast(0.1)

        val totalMeasures = estimatedMeasureCount?.coerceAtLeast(1)
            ?: pageLayouts.maxOfOrNull { it.measureNumber }
            ?: max(1, max((beats.size + 3) / 4, ceil(activeDurSec / 2.0).toInt()))

        val measureDur = activeDurSec / totalMeasures.toDouble()
        val measureLocalBpm = LinkedHashMap<Int, Double>(totalMeasures)
        for (m in 1..totalMeasures) {
            val mStart = activeStartSec + (m - 1) * measureDur
            val mEnd = activeStartSec + m * measureDur
            val localIbis = ArrayList<Double>()
            for (i in 1 until beats.size) {
                val mid = 0.5 * (beats[i - 1] + beats[i])
                if (mid in (mStart - 0.3)..(mEnd + 0.3)) {
                    val dt = beats[i] - beats[i - 1]
                    if (dt in 0.25..1.60) localIbis.add(dt)
                }
            }
            val bpm = if (localIbis.isNotEmpty()) {
                val sorted = localIbis.sorted()
                (60.0 / sorted[sorted.size / 2]).coerceIn(30.0, 240.0)
            } else {
                medianBpm
            }
            if (bpm != null) measureLocalBpm[m] = bpm
        }

        val beatCurve = beats.map { tBeat ->
            val rel = ((tBeat - activeStartSec) / measureDur).coerceIn(0.0, totalMeasures.toDouble() - 1e-6)
            val mNum = (rel.toInt() + 1).coerceIn(1, totalMeasures)
            val beatInM = ((rel - (mNum - 1)) * 4.0).coerceAtLeast(0.0)
            val lBpm = measureLocalBpm[mNum] ?: referenceBpm ?: 100.0
            BeatAlignmentPoint(
                scoreSec = tBeat,
                audioSec = tBeat,
                measureNumber = mNum,
                beatInMeasure = beatInM,
                localBpm = lBpm,
                similarity = if (beats.size >= 4) 0.72f else 0.45f
            )
        }

        val audioConfidence = when {
            beats.size >= 4 && activeDurSec >= 1.5 -> 0.72f
            activeDurSec >= 0.5 -> 0.48f
            else -> 0.20f
        }

        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.DIAGNOSIS,
                stageProgress = 0.0f,
                overallProgress = 0.80f,
                messageJa = "テンポ推移・ピッチドリフト・ユニゾンばらつきを診断しています..."
            )
        )

        val issues = ArrayList<ClinicIssue>()

        // 1. Tempo rushing/dragging across virtual measures
        if (referenceBpm != null && totalMeasures >= 2) {
            issues.addAll(
                detectAudioOnlyTempoDrift(
                    totalMeasures = totalMeasures,
                    activeStartSec = activeStartSec,
                    measureDur = measureDur,
                    measureLocalBpm = measureLocalBpm,
                    referenceBpm = referenceBpm,
                    config = config
                )
            )
        }

        // 2. Ensemble attack spread on tracked beats / detected onset peaks
        val rhythmDetector = RhythmDeviationDetector()
        val attackTimes = if (beats.size >= 4) beats else onsetResult.onsetTimesSec
        issues.addAll(
            detectAudioOnlyAttackSpread(
                attackTimes = attackTimes,
                odf = onsetResult.odf,
                hopSec = onsetResult.hopSec,
                activeStartSec = activeStartSec,
                measureDur = measureDur,
                totalMeasures = totalMeasures,
                rhythmDetector = rhythmDetector,
                config = config
            )
        )

        // 3. Pitch drift (HARMONY_CHORD_DRIFT) & semitone-cluster tuning spread (HARMONY_UNISON_SPREAD)
        val pitchStats = analyzeAudioOnlyPitch(
            salience = salience,
            activeThresh = activeThresh,
            activeStartSec = activeStartSec,
            measureDur = measureDur,
            totalMeasures = totalMeasures
        )
        issues.addAll(pitchStats.issues)

        val sortedIssues = issues.sortedWith(
            compareBy<ClinicIssue> { it.measureNumber }.thenBy { it.beatInMeasure }.thenBy { it.id }
        )

        val measureDiagnostics = (1..totalMeasures).map { m ->
            val mStart = activeStartSec + (m - 1) * measureDur
            val mEnd = activeStartSec + m * measureDur
            val matching = sortedIssues.filter { issue ->
                issue.measureNumber == m ||
                    (issue.audioEndSec > mStart + 1e-4 && issue.audioStartSec < mEnd - 1e-4)
            }
            val worstSeverity = when {
                matching.any { it.severity == IssueSeverity.CRITICAL } -> IssueSeverity.CRITICAL
                matching.isNotEmpty() -> IssueSeverity.WARNING
                else -> null
            }
            MeasureDiagnostic(
                measureNumber = m,
                pitchDriftCents = pitchStats.measureDriftCents[m],
                localBpm = measureLocalBpm[m],
                issueIds = matching.map { it.id },
                worstSeverity = worstSeverity
            )
        }

        val visualContour = extractVisualContour(
            salience = salience,
            totalScoreSec = normalizedAudio.durationSec,
            scoreToAudioSec = { it }
        )

        onProgress(
            AnalysisProgress(
                stage = AnalysisStage.DIAGNOSIS,
                stageProgress = 1.0f,
                overallProgress = 1.0f,
                messageJa = "オーディオ単独解析が完了しました。"
            )
        )

        return AnalysisReport(
            id = UUID.randomUUID().toString(),
            mode = mode,
            scoreTitle = scoreTitle,
            audioFileName = normalizedAudio.sourceFileName,
            analysisDurationMs = elapsedMs(startNs),
            alignmentConfidence = audioConfidence,
            overallPitchDriftCents = pitchStats.overallDriftCents,
            averageBpm = medianBpm,
            expectedBpm = sanitizedBpmHint,
            totalMeasures = totalMeasures,
            issues = sortedIssues,
            measureDiagnostics = measureDiagnostics,
            alignmentCurve = beatCurve,
            pageLayouts = pageLayouts,
            warnings = warnings,
            visualContour = visualContour
        )
    }

    private fun detectAudioOnlyTempoDrift(
        totalMeasures: Int,
        activeStartSec: Double,
        measureDur: Double,
        measureLocalBpm: Map<Int, Double>,
        referenceBpm: Double,
        config: AnalysisConfig
    ): List<ClinicIssue> {
        val issues = ArrayList<ClinicIssue>()
        var runStart = -1
        var runDir = 0

        fun flushRun(endM: Int) {
            if (runStart < 0) return
            val len = endM - runStart + 1
            if (len >= 2) {
                var sumBpm = 0.0
                var maxAbsPct = 0.0
                for (m in runStart..endM) {
                    val b = measureLocalBpm[m] ?: referenceBpm
                    val pct = (b - referenceBpm) / referenceBpm * 100.0
                    sumBpm += b
                    if (abs(pct) > maxAbsPct) maxAbsPct = abs(pct)
                }
                val meanBpm = sumBpm / len.toDouble()
                val meanPct = (meanBpm - referenceBpm) / referenceBpm * 100.0
                val severity = if (maxAbsPct >= config.tempoDriftCritPct) {
                    IssueSeverity.CRITICAL
                } else {
                    IssueSeverity.WARNING
                }
                val type = if (runDir > 0) IssueType.RHYTHM_RUSHING else IssueType.RHYTHM_DRAGGING
                val aStart = (activeStartSec + (runStart - 1) * measureDur).coerceAtLeast(0.0)
                val aEnd = (activeStartSec + endM * measureDur).coerceAtLeast(aStart)
                val absPctInt = abs(meanPct).roundToInt()
                val refStr = String.format(Locale.US, "%.1f", referenceBpm)
                val localStr = String.format(Locale.US, "%.1f", meanBpm)

                issues.add(
                    ClinicIssue(
                        id = "ao_tempo_${runStart}_${endM}_${type.name}",
                        category = IssueCategory.RHYTHM,
                        type = type,
                        severity = severity,
                        measureNumber = runStart,
                        beatInMeasure = 0.0,
                        scoreStartSec = aStart,
                        scoreEndSec = aEnd,
                        audioStartSec = aStart,
                        audioEndSec = aEnd,
                        localBpm = meanBpm,
                        expectedBpm = referenceBpm,
                        attributedParts = emptyList(),
                        attributionConfidence = AttributionConfidence.ENSEMBLE,
                        titleJa = if (runDir > 0) "テンポ走り（+${absPctInt}%）" else "テンポモタり（-${absPctInt}%）",
                        detailJa = "推定第${runStart}〜${endM}小節全体で基準テンポ♩=${refStr}に対し実測♩=${localStr}" +
                            "（約${absPctInt}%${if (runDir > 0) "速い" else "遅い"}）と検出されました。",
                        adviceJa = "ブレスと裏拍のカウントを揃え、基準テンポ♩=${refStr}を一定に保つ意識で歌い通してください。"
                    )
                )
            }
            runStart = -1
            runDir = 0
        }

        for (m in 1..totalMeasures) {
            val local = measureLocalBpm[m]
            if (local == null) {
                flushRun(m - 1)
                continue
            }
            val pct = (local - referenceBpm) / referenceBpm * 100.0
            val dir = when {
                pct >= config.tempoDriftWarnPct -> 1
                pct <= -config.tempoDriftWarnPct -> -1
                else -> 0
            }
            if (dir == 0) {
                flushRun(m - 1)
            } else if (runStart < 0) {
                runStart = m
                runDir = dir
            } else if (dir != runDir) {
                flushRun(m - 1)
                runStart = m
                runDir = dir
            }
        }
        flushRun(totalMeasures)
        return issues
    }

    private fun detectAudioOnlyAttackSpread(
        attackTimes: DoubleArray,
        odf: FloatArray,
        hopSec: Double,
        activeStartSec: Double,
        measureDur: Double,
        totalMeasures: Int,
        rhythmDetector: RhythmDeviationDetector,
        config: AnalysisConfig
    ): List<ClinicIssue> {
        if (attackTimes.isEmpty() || odf.size < 5) return emptyList()
        var maxOdf = 0f
        for (v in odf) if (v > maxOdf) maxOdf = v
        val minPeak = max(0.35f, maxOdf * 0.08f)

        val perMeasureWorst = LinkedHashMap<Int, ClinicIssue>()
        for (i in attackTimes.indices) {
            val t = attackTimes[i]
            val prevBound = if (i > 0) 0.5 * (attackTimes[i - 1] + t) else 0.0
            val nextBound = if (i + 1 < attackTimes.size) 0.5 * (t + attackTimes[i + 1]) else Double.POSITIVE_INFINITY
            val wStart = max(prevBound, t - RhythmDeviationDetector.SPREAD_HALF_WINDOW_SEC)
            val wEnd = min(nextBound, t + RhythmDeviationDetector.SPREAD_HALF_WINDOW_SEC)
            val spreadMs = rhythmDetector.measureOdfSpreadMs(odf, hopSec, wStart, wEnd, minPeak) ?: continue
            if (spreadMs >= config.spreadWarnMs) {
                val rel = ((t - activeStartSec) / measureDur).coerceIn(0.0, totalMeasures.toDouble() - 1e-6)
                val mNum = (rel.toInt() + 1).coerceIn(1, totalMeasures)
                val beatInM = ((rel - (mNum - 1)) * 4.0).coerceAtLeast(0.0)
                val severity = if (spreadMs >= config.spreadCritMs) {
                    IssueSeverity.CRITICAL
                } else {
                    IssueSeverity.WARNING
                }
                val spreadInt = spreadMs.roundToInt()
                val halfSpan = (spreadMs * 0.5) / 1000.0
                val issue = ClinicIssue(
                    id = "ao_spread_$mNum",
                    category = IssueCategory.RHYTHM,
                    type = IssueType.RHYTHM_ENSEMBLE_SPREAD,
                    severity = severity,
                    measureNumber = mNum,
                    beatInMeasure = beatInM,
                    scoreStartSec = t,
                    scoreEndSec = t,
                    audioStartSec = (t - halfSpan).coerceAtLeast(0.0),
                    audioEndSec = t + halfSpan,
                    deviationMs = spreadMs,
                    attributedParts = emptyList(),
                    attributionConfidence = AttributionConfidence.ENSEMBLE,
                    titleJa = "アタックの縦ずれ・ばらつき（約${spreadInt}ms）",
                    detailJa = "推定第${mNum}小節（${String.format(Locale.US, "%.1f", t)}秒付近）の立ち上がりで、" +
                        "発声の揃いに約${spreadInt}msの幅が観測されました。",
                    adviceJa = "ブレスの吸い終わりと子音の発音をアイコンタクトで揃え、全員が同じ瞬間に母音へ入れるよう練習してください。"
                )
                val prev = perMeasureWorst[mNum]
                if (prev == null || (issue.deviationMs ?: 0.0) > (prev.deviationMs ?: 0.0)) {
                    perMeasureWorst[mNum] = issue
                }
            }
        }
        return perMeasureWorst.values.toList()
    }

    private class AudioOnlyPitchStats(
        val issues: List<ClinicIssue>,
        val measureDriftCents: Map<Int, Double>,
        val overallDriftCents: Double?
    )

    private fun analyzeAudioOnlyPitch(
        salience: PitchSalienceResult,
        activeThresh: Float,
        activeStartSec: Double,
        measureDur: Double,
        totalMeasures: Int
    ): AudioOnlyPitchStats {
        if (salience.numFrames == 0 || totalMeasures == 0) {
            return AudioOnlyPitchStats(emptyList(), emptyMap(), null)
        }

        val rawCircularCents = LinkedHashMap<Int, Double>()
        val spreadIssues = ArrayList<ClinicIssue>()

        for (m in 1..totalMeasures) {
            val mStart = activeStartSec + (m - 1) * measureDur
            val mEnd = activeStartSec + m * measureDur
            val fStart = (mStart / salience.hopSec).toInt().coerceIn(0, salience.numFrames - 1)
            val fEnd = (mEnd / salience.hopSec).toInt().coerceIn(fStart, salience.numFrames - 1)

            var sumCos = 0.0
            var sumSin = 0.0
            var totalWeight = 0.0

            val frameSpreads = ArrayList<Double>()
            var spreadActiveFrames = 0

            for (f in fStart..fEnd) {
                if (salience.frameRms[f] < activeThresh) continue
                val base = f * PitchSalienceExtractor.NUM_CENT_BINS
                var frameMax = 0f
                for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
                    val v = salience.salience[base + b]
                    if (v > frameMax) frameMax = v
                }
                if (frameMax <= 1e-5f) continue

                val peakThresh = 0.35f * frameMax
                var frameHadSpread = false
                for (b in 1 until (PitchSalienceExtractor.NUM_CENT_BINS - 1)) {
                    val v = salience.salience[base + b]
                    if (v >= peakThresh && v >= salience.salience[base + b - 1] && v >= salience.salience[base + b + 1]) {
                        val refined = refineCentBin(salience.salience, base, b)
                        val theta = 2.0 * PI * ((refined % 10.0) / 10.0)
                        sumCos += v * cos(theta)
                        sumSin += v * sin(theta)
                        totalWeight += v

                        // Semitone-cluster tuning spread (2 * sigma_cents inside +-45c around peak)
                        val spread = measureClusterSpreadCents(salience.salience, base, b)
                        if (spread != null) {
                            frameSpreads.add(spread)
                            frameHadSpread = true
                        }
                    }
                }
                if (frameHadSpread) {
                    spreadActiveFrames++
                }
            }

            if (totalWeight > 1e-5) {
                var cents = atan2(sumSin, sumCos) * (100.0 / (2.0 * PI))
                if (cents > 50.0) cents -= 100.0
                if (cents < -50.0) cents += 100.0
                rawCircularCents[m] = cents
            }

            // Require sustained unison spread across >= 6 active frames (~150ms)
            if (spreadActiveFrames >= 6 && frameSpreads.isNotEmpty()) {
                val sortedSpreads = frameSpreads.sorted()
                val medianSpread = sortedSpreads[sortedSpreads.size / 2]
                if (medianSpread > UNISON_SPREAD_WARN_CENTS) {
                    val severity = if (medianSpread > UNISON_SPREAD_CRIT_CENTS) {
                        IssueSeverity.CRITICAL
                    } else {
                        IssueSeverity.WARNING
                    }
                    val spreadInt = medianSpread.roundToInt()
                    spreadIssues.add(
                        ClinicIssue(
                            id = "ao_unison_$m",
                            category = IssueCategory.HARMONY,
                            type = IssueType.HARMONY_UNISON_SPREAD,
                            severity = severity,
                            measureNumber = m,
                            beatInMeasure = 0.0,
                            scoreStartSec = mStart,
                            scoreEndSec = mEnd,
                            audioStartSec = mStart,
                            audioEndSec = mEnd,
                            deviationCents = medianSpread,
                            attributedParts = emptyList(),
                            attributionConfidence = AttributionConfidence.ENSEMBLE,
                            titleJa = "同一音高帯のピッチばらつき（幅約${spreadInt}¢）",
                            detailJa = "推定第${m}小節（${String.format(Locale.US, "%.1f", mStart)}秒付近）で、" +
                                "同一音高帯域内の音程の広がりが約${spreadInt}セントに達し、響きが揺れています。",
                            adviceJa = "母音の響きを揃え、ノンビブラートでのロングトーン合わせを行って中心音高を一致させてください。"
                        )
                    )
                }
            }
        }

        val activeMeasures = (1..totalMeasures).filter { rawCircularCents.containsKey(it) }
        if (activeMeasures.isEmpty()) {
            return AudioOnlyPitchStats(spreadIssues, emptyMap(), null)
        }

        // Unwrap circular semitone phase across consecutive active measures
        val unwrapped = LinkedHashMap<Int, Double>(activeMeasures.size)
        var prevVal = rawCircularCents.getValue(activeMeasures[0])
        unwrapped[activeMeasures[0]] = prevVal
        for (i in 1 until activeMeasures.size) {
            val m = activeMeasures[i]
            val cur = rawCircularCents.getValue(m)
            var diff = cur - (prevVal % 100.0)
            while (diff > 50.0) diff -= 100.0
            while (diff < -50.0) diff += 100.0
            val next = prevVal + diff
            unwrapped[m] = next
            prevVal = next
        }

        val kCount = max(1, ceil(0.15 * activeMeasures.size).toInt())
        val firstBaseline = activeMeasures.take(kCount).map { unwrapped.getValue(it) }.average()
        val lastMean = activeMeasures.takeLast(kCount).map { unwrapped.getValue(it) }.average()
        val overallDrift = lastMean - firstBaseline

        val driftFromStart = LinkedHashMap<Int, Double>(activeMeasures.size)
        for (m in activeMeasures) {
            driftFromStart[m] = unwrapped.getValue(m) - firstBaseline
        }

        val smoothedDrift = LinkedHashMap<Int, Double>(activeMeasures.size)
        for (i in activeMeasures.indices) {
            val lo = (i - 1).coerceAtLeast(0)
            val hi = (i + 2).coerceAtMost(activeMeasures.size - 1)
            var sum = 0.0
            for (j in lo..hi) {
                sum += driftFromStart.getValue(activeMeasures[j])
            }
            smoothedDrift[activeMeasures[i]] = sum / (hi - lo + 1).toDouble()
        }

        val driftIssues = ArrayList<ClinicIssue>()
        var runStartIdx = -1
        var runDir = 0

        fun flushDriftRun(endIdx: Int) {
            if (runStartIdx < 0) return
            val len = endIdx - runStartIdx + 1
            if (len >= 2) {
                val mStart = activeMeasures[runStartIdx]
                val mEnd = activeMeasures[endIdx]
                var sum = 0.0
                var maxAbs = 0.0
                for (j in runStartIdx..endIdx) {
                    val d = smoothedDrift.getValue(activeMeasures[j])
                    sum += d
                    if (abs(d) > maxAbs) maxAbs = abs(d)
                }
                val meanDrift = sum / len.toDouble()
                val severity = if (maxAbs >= 25.0) IssueSeverity.CRITICAL else IssueSeverity.WARNING
                val aStart = (activeStartSec + (mStart - 1) * measureDur).coerceAtLeast(0.0)
                val aEnd = (activeStartSec + mEnd * measureDur).coerceAtLeast(aStart)
                val pitchSummary = MusicTheoryUtil.formatPitchDeviationHumanJa(meanDrift)

                driftIssues.add(
                    ClinicIssue(
                        id = "ao_drift_${mStart}_${mEnd}",
                        category = IssueCategory.HARMONY,
                        type = IssueType.HARMONY_CHORD_DRIFT,
                        severity = severity,
                        measureNumber = mStart,
                        beatInMeasure = 0.0,
                        scoreStartSec = aStart,
                        scoreEndSec = aEnd,
                        audioStartSec = aStart,
                        audioEndSec = aEnd,
                        deviationCents = meanDrift,
                        attributedParts = emptyList(),
                        attributionConfidence = AttributionConfidence.ENSEMBLE,
                        titleJa = "推定第${mStart}〜${mEnd}小節全体のピッチドリフト（${pitchSummary}）",
                        detailJa = "推定第${mStart}〜${mEnd}小節全体にかけて、演奏開始時の基準ピッチから" +
                            "${pitchSummary}方向へずれています。",
                        adviceJa = "ブレス後のフレーズ頭で低音の基準音を確認し、ピッチの下降・上ずりを修正してください。"
                    )
                )
            }
            runStartIdx = -1
            runDir = 0
        }

        for (i in activeMeasures.indices) {
            val d = smoothedDrift.getValue(activeMeasures[i])
            val dir = when {
                d <= -15.0 -> -1
                d >= 15.0 -> 1
                else -> 0
            }
            if (dir == 0) {
                flushDriftRun(i - 1)
            } else if (runStartIdx < 0) {
                runStartIdx = i
                runDir = dir
            } else if (dir != runDir || activeMeasures[i] != activeMeasures[i - 1] + 1) {
                flushDriftRun(i - 1)
                runStartIdx = i
                runDir = dir
            }
        }
        flushDriftRun(activeMeasures.size - 1)

        return AudioOnlyPitchStats(
            issues = driftIssues + spreadIssues,
            measureDriftCents = driftFromStart,
            overallDriftCents = overallDrift
        )
    }

    private fun measureClusterSpreadCents(salience: FloatArray, base: Int, centerOffset: Int): Double? {
        val lo = (centerOffset - 4).coerceAtLeast(0)
        val hi = (centerOffset + 4).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 1)
        if (hi - lo < 2) return null

        val peakVal = salience[base + centerOffset]
        val floor = 0.15f * peakVal
        var sumW = 0.0
        var sumB = 0.0
        var sumB2 = 0.0
        for (b in lo..hi) {
            val v = salience[base + b]
            if (v < floor) continue
            val w = v.toDouble()
            val pos = b.toDouble()
            sumW += w
            sumB += w * pos
            sumB2 += w * pos * pos
        }
        if (sumW <= 1e-6) return null
        val mean = sumB / sumW
        val varBins = (sumB2 / sumW - mean * mean).coerceAtLeast(0.0)
        return 2.0 * sqrt(varBins) * 10.0
    }

    private fun refineCentBin(salience: FloatArray, base: Int, offset: Int): Double {
        if (offset <= 0 || offset >= PitchSalienceExtractor.NUM_CENT_BINS - 1) return offset.toDouble()
        val sM = salience[base + offset - 1].toDouble()
        val s0 = salience[base + offset].toDouble()
        val sP = salience[base + offset + 1].toDouble()
        val denom = sM - 2.0 * s0 + sP
        val delta = if (denom < -1e-12) (0.5 * (sM - sP) / denom).coerceIn(-0.5, 0.5) else 0.0
        return offset + delta
    }

    private fun ensure16kMono(audio: AudioBuffer): AudioBuffer {
        if (audio.sampleRate == AudioResampler.TARGET_SAMPLE_RATE) {
            return audio
        }
        return AudioResampler.toMono16kHz(
            pcm = audio.samples,
            sourceSampleRate = audio.sampleRate,
            channels = 1,
            sourceFileName = audio.sourceFileName
        )
    }

    private fun isAudioSilent(samples: FloatArray): Boolean {
        if (samples.isEmpty()) return true
        var sum = 0.0
        var count = 0
        for (s in samples) {
            if (s.isFinite()) {
                sum += s.toDouble()
                count++
            }
        }
        if (count == 0) return true
        val mean = sum / count.toDouble()

        var sumSq = 0.0
        var maxAbsAc = 0.0
        for (s in samples) {
            if (!s.isFinite()) continue
            val ac = s.toDouble() - mean
            val absAc = abs(ac)
            if (absAc > maxAbsAc) maxAbsAc = absAc
            sumSq += ac * ac
        }
        val acRms = sqrt(sumSq / count.toDouble())
        return maxAbsAc < 1e-4 || (acRms < 1e-5 && maxAbsAc < 1e-3)
    }

    private fun computeRobustAverageBpm(
        score: ScoreDocument,
        measureLocalBpm: Map<Int, Double>,
        salience: PitchSalienceResult,
        alignment: AlignmentResult
    ): Double? {
        if (measureLocalBpm.isEmpty()) return null

        var peakRms = 0f
        for (r in salience.frameRms) {
            if (r > peakRms) peakRms = r
        }
        val useRmsGate = peakRms >= 1e-4f && salience.numFrames > 0
        val activeThresh = max(1e-4f, min(0.015f, peakRms * 0.08f))

        val activeWithExpected = ArrayList<Pair<Double, Double>>(score.measures.size)
        val allWithExpected = ArrayList<Pair<Double, Double>>(score.measures.size)

        for (m in score.measures) {
            val bpm = measureLocalBpm[m.number] ?: continue
            if (!bpm.isFinite() || bpm <= 0.0) continue
            allWithExpected.add(bpm to m.tempoBpm)

            if (!useRmsGate) {
                activeWithExpected.add(bpm to m.tempoBpm)
            } else {
                val aStart = alignment.scoreToAudioSec(m.startSec)
                val aEnd = alignment.scoreToAudioSec(m.startSec + m.durationSec)
                val fLo = (aStart / salience.hopSec).toInt().coerceIn(0, salience.numFrames - 1)
                val fHi = (aEnd / salience.hopSec).toInt().coerceIn(fLo, salience.numFrames - 1)
                var active = false
                for (f in fLo..fHi) {
                    if (salience.frameRms[f] >= activeThresh) {
                        active = true
                        break
                    }
                }
                if (active) {
                    activeWithExpected.add(bpm to m.tempoBpm)
                }
            }
        }

        val candidates = if (activeWithExpected.isNotEmpty()) activeWithExpected else allWithExpected
        if (candidates.isEmpty()) {
            return robustMedianOrTrimmedMean(measureLocalBpm.values.filter { it.isFinite() && it > 0.0 })
        }

        val inlierBpms = candidates
            .filter { (bpm, expected) ->
                bpm in (BPM_OUTLIER_MIN_RATIO * expected)..(BPM_OUTLIER_MAX_RATIO * expected)
            }
            .map { it.first }

        val finalPool = if (inlierBpms.isNotEmpty()) inlierBpms else candidates.map { it.first }
        return robustMedianOrTrimmedMean(finalPool)
    }

    private fun extractSalienceAndOnsetParallel(
        normalizedAudio: AudioBuffer
    ): Pair<PitchSalienceResult, OnsetDetectionResult> {
        val onsetFuture = CompletableFuture.supplyAsync {
            PercussiveOnsetDetector().extract(normalizedAudio)
        }
        try {
            val salience = PitchSalienceExtractor().extract(normalizedAudio)
            val onsetResult = onsetFuture.get()
            return salience to onsetResult
        } catch (e: InterruptedException) {
            onsetFuture.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: ExecutionException) {
            onsetFuture.cancel(true)
            throw (e.cause ?: e)
        } catch (t: Throwable) {
            onsetFuture.cancel(true)
            throw t
        } finally {
            if (!onsetFuture.isDone) {
                onsetFuture.cancel(true)
            }
        }
    }

    private fun extractVisualContour(
        salience: PitchSalienceResult,
        totalScoreSec: Double,
        scoreToAudioSec: (Double) -> Double
    ): AudioVisualContour? {
        if (salience.numFrames == 0 || !totalScoreSec.isFinite() || totalScoreSec <= 0.0) {
            return null
        }
        var peakRms = 0f
        for (r in salience.frameRms) {
            if (r.isFinite() && r > peakRms) peakRms = r
        }
        if (peakRms < 1e-6f) return null

        var globalMaxSal = 0f
        for (v in salience.salience) {
            if (v.isFinite() && v > globalMaxSal) globalMaxSal = v
        }
        val activeRmsThresh = max(1e-4f, min(0.015f, peakRms * 0.08f))

        val safeTotalScoreSec = totalScoreSec.coerceAtMost(Float.MAX_VALUE.toDouble())
        val rawCountDouble = ceil(safeTotalScoreSec / CONTOUR_TARGET_HOP_SEC).coerceAtLeast(1.0)
        val numPoints = if (rawCountDouble >= MAX_CONTOUR_POINTS.toDouble()) {
            MAX_CONTOUR_POINTS
        } else {
            rawCountDouble.toInt().coerceAtLeast(1)
        }
        val effectiveHopSec = if (rawCountDouble > MAX_CONTOUR_POINTS.toDouble()) {
            safeTotalScoreSec / numPoints.toDouble()
        } else {
            CONTOUR_TARGET_HOP_SEC
        }

        val scoreSecPoints = ArrayList<Float>(numPoints)
        val rmsEnvelope = ArrayList<Float>(numPoints)
        val dominantMidiPitches = ArrayList<Float>(numPoints)
        val pitchConfidence = ArrayList<Float>(numPoints)

        val numBins = PitchSalienceExtractor.NUM_CENT_BINS
        val salThresh = max(1e-5f, globalMaxSal * 0.05f)
        val totalAudioSec = salience.numFrames * salience.hopSec

        for (i in 0 until numPoints) {
            val sSec = (i * effectiveHopSec).coerceIn(0.0, safeTotalScoreSec)
            val sNext = ((i + 1) * effectiveHopSec).coerceIn(sSec, safeTotalScoreSec)
            val aStart = scoreToAudioSec(sSec)
            val aEnd = scoreToAudioSec(sNext).coerceAtLeast(aStart)

            if (!aStart.isFinite() || !aEnd.isFinite() || aStart >= totalAudioSec || aEnd < 0.0) {
                scoreSecPoints.add(sSec.toFloat().coerceIn(0f, Float.MAX_VALUE))
                rmsEnvelope.add(0f)
                dominantMidiPitches.add(Float.NaN)
                pitchConfidence.add(0f)
                continue
            }

            val fLo = kotlin.math.floor(aStart / salience.hopSec).toInt()
                .coerceIn(0, salience.numFrames - 1)
            val fHi = kotlin.math.floor((aEnd - 1e-6).coerceAtLeast(aStart) / salience.hopSec).toInt()
                .coerceIn(fLo, salience.numFrames - 1)

            var binMaxRms = 0f
            var bestFrame = fLo
            for (f in fLo..fHi) {
                val r = salience.frameRms[f]
                if (r.isFinite() && r > binMaxRms) {
                    binMaxRms = r
                    bestFrame = f
                }
            }
            val rmsNorm = (binMaxRms / peakRms).coerceIn(0f, 1f)
            scoreSecPoints.add(sSec.toFloat())
            rmsEnvelope.add(rmsNorm)

            if (binMaxRms < activeRmsThresh || globalMaxSal <= 1e-5f) {
                dominantMidiPitches.add(Float.NaN)
                pitchConfidence.add(0f)
                continue
            }

            val base = bestFrame * numBins
            var bestBin = -1
            var peakVal = 0f
            var sumSal = 0.0
            for (b in 0 until numBins) {
                val v = salience.salience[base + b]
                if (v.isFinite() && v > 0f) {
                    sumSal += v.toDouble()
                    if (v > peakVal) {
                        peakVal = v
                        bestBin = b
                    }
                }
            }

            if (bestBin < 0 || peakVal <= salThresh || sumSal <= 1e-6) {
                dominantMidiPitches.add(Float.NaN)
                pitchConfidence.add(0f)
                continue
            }

            val meanSal = (sumSal / numBins.toDouble()).toFloat()
            val tonality = (peakVal / (peakVal + 8.0f * meanSal)).coerceIn(0f, 1f)
            if (tonality < CONTOUR_MIN_TONALITY) {
                dominantMidiPitches.add(Float.NaN)
                pitchConfidence.add(0f)
                continue
            }

            val refinedBin = refineCentBin(salience.salience, base, bestBin)
            val midi = (PitchSalienceExtractor.BASE_MIDI + refinedBin / PitchSalienceExtractor.BINS_PER_SEMITONE.toDouble())
                .toFloat()
                .coerceIn(0f, 127f)
            val levelFactor = (peakVal / (0.25f * globalMaxSal)).coerceIn(0.20f, 1f)
            val conf = (tonality * levelFactor).coerceIn(0f, 1f)

            dominantMidiPitches.add(midi)
            pitchConfidence.add(conf)
        }

        return AudioVisualContour(
            hopSec = effectiveHopSec,
            scoreSecPoints = scoreSecPoints,
            rmsEnvelope = rmsEnvelope,
            dominantMidiPitches = dominantMidiPitches,
            pitchConfidence = pitchConfidence
        )
    }

    private fun elapsedMs(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)

    companion object {
        private const val LOW_ALIGNMENT_CONFIDENCE = 0.45f
        private const val VERY_LOW_ALIGNMENT_CONFIDENCE = 0.20f
        private const val UNISON_SPREAD_WARN_CENTS = 28.0
        private const val UNISON_SPREAD_CRIT_CENTS = 42.0
        private const val BPM_OUTLIER_MIN_RATIO = 0.65
        private const val BPM_OUTLIER_MAX_RATIO = 1.50
        private const val CONTOUR_TARGET_HOP_SEC = 0.050
        private const val MAX_CONTOUR_POINTS = 6000
        private const val CONTOUR_MIN_TONALITY = 0.25f

        /**
         * Computes the median / 15%–85% trimmed central estimate for per-measure local BPM values,
         * ignoring DTW clamp outliers.
         */
        internal fun robustMedianOrTrimmedMean(bpms: List<Double>): Double? {
            val finite = bpms.filter { it.isFinite() && it > 0.0 }
            if (finite.isEmpty()) return null
            val sorted = finite.sorted()
            val n = sorted.size
            if (n < 7) {
                return if (n % 2 == 1) sorted[n / 2] else 0.5 * (sorted[n / 2 - 1] + sorted[n / 2])
            }
            // Median is invariant to up to 50% one-sided outliers; 15%–85% trimmed mean smooths discretization.
            // Combine safely: trim 15%–85% and report median if skewed, or trimmed mean within middle 70%.
            val lo = (n * 0.15).toInt().coerceIn(0, n - 1)
            val hi = ceil(n * 0.85).toInt().coerceIn(lo + 1, n)
            var sum = 0.0
            for (i in lo until hi) sum += sorted[i]
            return sum / (hi - lo).toDouble()
        }
    }
}
