package com.soundclinic.app.viewmodel

import com.soundclinic.dsp.AudioResampler
import com.soundclinic.dsp.SoundClinicAnalyzer
import com.soundclinic.model.AnalysisConfig
import com.soundclinic.model.AnalysisProgress
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AnalysisStage
import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.BeatAlignmentPoint
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.MeasureLayoutBox
import com.soundclinic.model.ScoreDocument
import com.soundclinic.score.GrayscalePage
import com.soundclinic.score.PdfLayoutMapper
import com.soundclinic.score.ScoreParser
import com.soundclinic.score.ScoreTimelineBuilder
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

/**
 * Raw score bytes paired with its original filename for deferred parsing inside [AnalysisCoordinator].
 */
data class ScoreBytesInput(
    val bytes: ByteArray,
    val fileName: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ScoreBytesInput) return false
        return fileName == other.fileName && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + fileName.hashCode()
        return result
    }
}

/**
 * Final output bundle produced by a completed [AnalysisCoordinator.execute] run.
 */
data class AnalysisOutcome(
    val report: AnalysisReport,
    val scoreDocument: ScoreDocument?,
    val audio16k: AudioBuffer
)

/**
 * Aligned recording and score playback bounds (in seconds) used for A/B comparison playback.
 */
data class PlaybackWindow(
    val audioStartSec: Double,
    val audioEndSec: Double,
    val scoreStartSec: Double,
    val scoreEndSec: Double
) {
    init {
        require(audioStartSec.isFinite() && audioStartSec >= 0.0) {
            "PlaybackWindow.audioStartSec must be finite and >= 0.0, was $audioStartSec"
        }
        require(audioEndSec.isFinite() && audioEndSec >= audioStartSec) {
            "PlaybackWindow.audioEndSec ($audioEndSec) must be finite and >= audioStartSec ($audioStartSec)"
        }
        require(scoreStartSec.isFinite() && scoreStartSec >= 0.0) {
            "PlaybackWindow.scoreStartSec must be finite and >= 0.0, was $scoreStartSec"
        }
        require(scoreEndSec.isFinite() && scoreEndSec >= scoreStartSec) {
            "PlaybackWindow.scoreEndSec ($scoreEndSec) must be finite and >= scoreStartSec ($scoreStartSec)"
        }
    }
}

/**
 * Pure Kotlin, JVM-testable orchestrator coordinating SoundClinic's 5-stage diagnostic pipeline:
 * 1. `SCORE_PARSING`: score document resolution + PDF measure layout mapping
 * 2. `AUDIO_DECODING`: audio decoding + 16 kHz mono resampling
 * 3. `FEATURE_EXTRACTION`: pitch salience & percussive onset extraction
 * 4. `TIME_ALIGNMENT`: subsequence DTW alignment or DP beat tracking
 * 5. `DIAGNOSIS`: harmony & rhythm issue generation and report assembly
 */
class AnalysisCoordinator(
    private val analyzer: SoundClinicAnalyzer = SoundClinicAnalyzer()
) {

    /**
     * Executes the complete 5-stage diagnostic analysis pipeline, emitting monotonically
     * non-decreasing overall progress and propagating coroutine cancellation cleanly.
     */
    suspend fun execute(
        scoreDocument: ScoreDocument? = null,
        scoreBytesInput: ScoreBytesInput? = null,
        pdfPageCount: Int = 0,
        extractPdfGrayscalePages: (suspend (Int) -> List<GrayscalePage>)? = null,
        decodeAudio: suspend () -> AudioBuffer,
        config: AnalysisConfig = AnalysisConfig(),
        userBpmHint: Double? = null,
        onProgress: (AnalysisProgress) -> Unit = {}
    ): AnalysisOutcome {
        val activeJob = coroutineContext[Job]
        var lastOverall = 0.0f

        fun emitProgress(
            stage: AnalysisStage,
            stageProgress: Float,
            overallProgress: Float,
            messageJa: String
        ) {
            activeJob?.ensureActive()
            val sanitized = sanitizeProgress(
                stage = stage,
                stageProgress = stageProgress,
                overallProgress = overallProgress,
                minOverall = lastOverall,
                messageJa = messageJa
            )
            lastOverall = sanitized.overallProgress
            onProgress(sanitized)
        }

        try {
            // Stage 1: SCORE_PARSING (0.00 -> 0.15)
            coroutineContext.ensureActive()
            emitProgress(
                stage = AnalysisStage.SCORE_PARSING,
                stageProgress = 0.0f,
                overallProgress = 0.02f,
                messageJa = "楽譜・レイアウト情報を解析しています..."
            )

            val resolvedScore: ScoreDocument? = when {
                scoreDocument != null -> scoreDocument
                scoreBytesInput != null -> ScoreParser.parseAuto(
                    bytes = scoreBytesInput.bytes,
                    fileName = scoreBytesInput.fileName
                )
                else -> null
            }
            coroutineContext.ensureActive()

            val mappedLayouts: List<MeasureLayoutBox> = when {
                resolvedScore != null -> {
                    val scoreLayouts = PdfLayoutMapper.mapFromMusicXml(resolvedScore)
                    if (pdfPageCount > 0 && !resolvedScore.hasExplicitPageLayout && extractPdfGrayscalePages != null) {
                        emitProgress(
                            stage = AnalysisStage.SCORE_PARSING,
                            stageProgress = 0.55f,
                            overallProgress = 0.09f,
                            messageJa = "PDF原譜の段組み・小節レイアウトを検出しています..."
                        )
                        val renderedPages = extractPdfGrayscalePages(pdfPageCount)
                        coroutineContext.ensureActive()
                        val detected = PdfLayoutMapper.detectFromRenderedPages(
                            pages = renderedPages,
                            expectedMeasureCount = resolvedScore.measures.size.takeIf { it > 0 }
                        )
                        if (detected.isNotEmpty()) detected else scoreLayouts
                    } else {
                        scoreLayouts
                    }
                }

                pdfPageCount > 0 && extractPdfGrayscalePages != null -> {
                    emitProgress(
                        stage = AnalysisStage.SCORE_PARSING,
                        stageProgress = 0.45f,
                        overallProgress = 0.08f,
                        messageJa = "PDF原譜の段組み・小節レイアウトを検出しています..."
                    )
                    val renderedPages = extractPdfGrayscalePages(pdfPageCount)
                    coroutineContext.ensureActive()
                    PdfLayoutMapper.detectFromRenderedPages(pages = renderedPages)
                }

                else -> emptyList()
            }

            val scoreWithLayouts = resolvedScore?.copy(pageLayouts = mappedLayouts)

            emitProgress(
                stage = AnalysisStage.SCORE_PARSING,
                stageProgress = 1.0f,
                overallProgress = STAGE_SCORE_END,
                messageJa = when {
                    scoreWithLayouts != null -> "楽譜の解析が完了しました（${scoreWithLayouts.measures.size}小節）。"
                    mappedLayouts.isNotEmpty() -> "PDFレイアウト検出が完了しました（${mappedLayouts.size}小節領域）。"
                    else -> "オーディオ単独解析の準備が完了しました。"
                }
            )

            // Stage 2: AUDIO_DECODING (0.15 -> 0.30)
            coroutineContext.ensureActive()
            emitProgress(
                stage = AnalysisStage.AUDIO_DECODING,
                stageProgress = 0.0f,
                overallProgress = 0.16f,
                messageJa = "演奏音声をデコードしています..."
            )

            val decodedAudio = decodeAudio()
            coroutineContext.ensureActive()

            emitProgress(
                stage = AnalysisStage.AUDIO_DECODING,
                stageProgress = 0.7f,
                overallProgress = 0.25f,
                messageJa = "16kHzモノラルへリサンプリングしています..."
            )

            val audio16k = AudioResampler.toMono16kHz(
                pcm = decodedAudio.samples,
                sourceSampleRate = decodedAudio.sampleRate,
                channels = 1,
                sourceFileName = decodedAudio.sourceFileName
            )
            coroutineContext.ensureActive()

            emitProgress(
                stage = AnalysisStage.AUDIO_DECODING,
                stageProgress = 1.0f,
                overallProgress = STAGE_DECODE_END,
                messageJa = "音声デコードが完了しました。"
            )

            // Stages 3-5: FEATURE_EXTRACTION / TIME_ALIGNMENT / DIAGNOSIS (0.30 -> 1.00)
            val mappedAnalyzerProgress: (AnalysisProgress) -> Unit = { progress ->
                val rawOverall = if (progress.overallProgress.isFinite()) {
                    progress.overallProgress.coerceIn(0f, 1f)
                } else {
                    0f
                }
                val remappedOverall = STAGE_DECODE_END + rawOverall * (1.0f - STAGE_DECODE_END)
                emitProgress(
                    stage = progress.stage,
                    stageProgress = progress.stageProgress,
                    overallProgress = remappedOverall,
                    messageJa = progress.messageJa
                )
            }

            val finalReport = if (scoreWithLayouts != null) {
                val timeline = ScoreTimelineBuilder.buildReferenceTimeline(scoreWithLayouts)
                coroutineContext.ensureActive()
                val rawReport = analyzer.analyzeWithScore(
                    audio16k = audio16k,
                    score = scoreWithLayouts,
                    timeline = timeline,
                    config = config,
                    onProgress = mappedAnalyzerProgress
                )
                if (rawReport.pageLayouts.isEmpty() && mappedLayouts.isNotEmpty()) {
                    rawReport.copy(pageLayouts = mappedLayouts)
                } else {
                    rawReport
                }
            } else {
                analyzer.analyzeAudioOnly(
                    audio16k = audio16k,
                    pageLayouts = mappedLayouts,
                    estimatedMeasureCount = mappedLayouts.maxOfOrNull { it.measureNumber },
                    userBpmHint = userBpmHint,
                    config = config,
                    onProgress = mappedAnalyzerProgress
                )
            }

            return AnalysisOutcome(
                report = finalReport,
                scoreDocument = scoreWithLayouts,
                audio16k = audio16k
            )
        } catch (e: CancellationException) {
            throw e
        }
    }

    /**
     * Computes aligned recording and score playback windows with a ~0.4 s lead-in and
     * ~0.5 s tail padding, safely clamped to recording and score durations.
     */
    fun computePlaybackWindow(
        issue: ClinicIssue?,
        measureNumber: Int?,
        report: AnalysisReport,
        score: ScoreDocument?,
        audioDurationSec: Double? = null
    ): PlaybackWindow {
        val maxAudioDur = resolveMaxAudioDuration(report, score, audioDurationSec)
        val maxScoreDur = resolveMaxScoreDuration(report, score, maxAudioDur)

        val rawAudioRange: Pair<Double, Double>
        val rawScoreRange: Pair<Double, Double>

        when {
            issue != null -> {
                rawAudioRange = issue.audioStartSec to max(issue.audioEndSec, issue.audioStartSec + MIN_CORE_SPAN_SEC)
                rawScoreRange = issue.scoreStartSec to max(issue.scoreEndSec, issue.scoreStartSec + MIN_CORE_SPAN_SEC)
            }

            measureNumber != null -> {
                val scoreMeasure = score?.measures?.firstOrNull { it.number == measureNumber }
                if (scoreMeasure != null) {
                    val sStart = scoreMeasure.startSec
                    val sEnd = scoreMeasure.startSec + scoreMeasure.durationSec
                    rawScoreRange = sStart to sEnd
                    rawAudioRange = mapScoreRangeToAudio(
                        scoreStartSec = sStart,
                        scoreEndSec = sEnd,
                        measureNumber = measureNumber,
                        alignmentCurve = report.alignmentCurve
                    )
                } else {
                    val audioRange = estimateAudioOnlyMeasureRange(
                        measureNumber = measureNumber,
                        report = report,
                        maxAudioDur = maxAudioDur
                    )
                    rawAudioRange = audioRange
                    rawScoreRange = audioRange
                }
            }

            else -> {
                val defaultAudioEnd = if (maxAudioDur > 0.0) minOf(DEFAULT_PREVIEW_SEC, maxAudioDur) else 0.0
                val defaultScoreEnd = if (maxScoreDur > 0.0) minOf(DEFAULT_PREVIEW_SEC, maxScoreDur) else 0.0
                rawAudioRange = 0.0 to defaultAudioEnd
                rawScoreRange = 0.0 to defaultScoreEnd
            }
        }

        val (clampedAudioStart, clampedAudioEnd) = padAndClampRange(
            rawStartSec = rawAudioRange.first,
            rawEndSec = rawAudioRange.second,
            maxDurationSec = maxAudioDur
        )
        val (clampedScoreStart, clampedScoreEnd) = padAndClampRange(
            rawStartSec = rawScoreRange.first,
            rawEndSec = rawScoreRange.second,
            maxDurationSec = maxScoreDur
        )

        return PlaybackWindow(
            audioStartSec = clampedAudioStart,
            audioEndSec = clampedAudioEnd,
            scoreStartSec = clampedScoreStart,
            scoreEndSec = clampedScoreEnd
        )
    }

    /**
     * Computes exact aligned recording and score playback bounds for a custom A–B measure range
     * loop (`m.A 〜 m.B`).
     *
     * Normalizes inverted bounds (`endMeasure < startMeasure`), clamps into `1..maxMeasure`,
     * and caps the span safely to [MAX_LOOP_RANGE_MEASURES] (32 measures) to bound reference
     * synthesis memory usage.
     */
    fun computeMeasureRangeWindow(
        startMeasure: Int,
        endMeasure: Int,
        report: AnalysisReport,
        score: ScoreDocument?,
        audioDurationSec: Double? = null
    ): PlaybackWindow {
        val maxAudioDur = resolveMaxAudioDuration(report, score, audioDurationSec)
        val maxScoreDur = resolveMaxScoreDuration(report, score, maxAudioDur)
        if (maxAudioDur <= 0.0 && maxScoreDur <= 0.0) {
            return PlaybackWindow(
                audioStartSec = 0.0,
                audioEndSec = 0.0,
                scoreStartSec = 0.0,
                scoreEndSec = 0.0
            )
        }

        val sortedScoreMeasures = score?.measures.orEmpty().sortedBy { it.number }
        val maxMeasure = maxOf(
            sortedScoreMeasures.maxOfOrNull { it.number } ?: 0,
            report.totalMeasures,
            report.measureDiagnostics.maxOfOrNull { it.measureNumber } ?: 0,
            report.alignmentCurve.maxOfOrNull { it.measureNumber } ?: 0,
            1
        )

        val lo = minOf(startMeasure, endMeasure).coerceIn(1, maxMeasure)
        val rawHi = maxOf(startMeasure, endMeasure).coerceIn(1, maxMeasure)
        val hi = minOf(rawHi, lo + MAX_LOOP_RANGE_MEASURES - 1).coerceAtMost(maxMeasure)

        val rawAudioRange: Pair<Double, Double>
        val rawScoreRange: Pair<Double, Double>

        val rangeScoreMeasures = sortedScoreMeasures.filter { it.number in lo..hi }
        if (rangeScoreMeasures.isNotEmpty()) {
            val sStart = rangeScoreMeasures.first().startSec.coerceAtLeast(0.0)
            val lastMeasure = rangeScoreMeasures.last()
            val sEnd = (lastMeasure.startSec + lastMeasure.durationSec).coerceAtLeast(sStart)
            rawScoreRange = sStart to sEnd
            rawAudioRange = mapScoreRangeToAudioForMeasures(
                scoreStartSec = sStart,
                scoreEndSec = sEnd,
                startMeasure = lo,
                endMeasure = hi,
                alignmentCurve = report.alignmentCurve
            )
        } else {
            val startRange = estimateAudioOnlyMeasureRange(
                measureNumber = lo,
                report = report,
                maxAudioDur = maxAudioDur
            )
            val endRange = estimateAudioOnlyMeasureRange(
                measureNumber = hi,
                report = report,
                maxAudioDur = maxAudioDur
            )
            val audioLo = minOf(startRange.first, endRange.first).coerceAtLeast(0.0)
            val audioHi = maxOf(startRange.second, endRange.second, audioLo)
            rawAudioRange = audioLo to audioHi
            rawScoreRange = audioLo to audioHi
        }

        val (clampedAudioStart, clampedAudioEnd) = clampExactRange(
            rawStartSec = rawAudioRange.first,
            rawEndSec = rawAudioRange.second,
            maxDurationSec = maxAudioDur
        )
        val (clampedScoreStart, clampedScoreEnd) = clampExactRange(
            rawStartSec = rawScoreRange.first,
            rawEndSec = rawScoreRange.second,
            maxDurationSec = maxScoreDur
        )

        return PlaybackWindow(
            audioStartSec = clampedAudioStart,
            audioEndSec = clampedAudioEnd,
            scoreStartSec = clampedScoreStart,
            scoreEndSec = clampedScoreEnd
        )
    }

    /**
     * Maps a score timestamp [scoreSec] onto the aligned recording audio timestamp (in seconds)
     * using [report.alignmentCurve] (defensively sorted by `scoreSec`), or returns [scoreSec]
     * directly when no alignment curve is present.
     */
    fun mapScoreSecToAudioSec(
        report: AnalysisReport,
        scoreSec: Double
    ): Double {
        if (!scoreSec.isFinite() || scoreSec <= 0.0) return 0.0
        val curve = report.alignmentCurve
        if (curve.isEmpty()) return scoreSec
        val sorted = curve.sortedBy { it.scoreSec }
        return interpolateAudioTime(sorted, scoreSec).coerceAtLeast(0.0)
    }

    /**
     * Computes aligned recording and score playback bounds from [startMeasure] through the end
     * of the entire song without the 32-measure loop cap, used for full-song synchronized playback.
     *
     * When [alignEndToScore] is `true` (used for `MIX` / `REFERENCE` playback), the audio end
     * timestamp is tightly locked to the DTW-mapped end of the synthesized score span (optionally
     * capped by [maxScoreSpanSec]) so trailing recording silence/applause or long-song synthesis
     * caps never time-stretch the reference audio out of sync.
     */
    fun computeFullSongWindow(
        startMeasure: Int,
        report: AnalysisReport,
        score: ScoreDocument?,
        audioDurationSec: Double? = null,
        alignEndToScore: Boolean = false,
        maxScoreSpanSec: Double? = null
    ): PlaybackWindow {
        val maxAudioDur = resolveMaxAudioDuration(report, score, audioDurationSec)
        val maxScoreDur = resolveMaxScoreDuration(report, score, maxAudioDur)
        if (maxAudioDur <= 0.0 && maxScoreDur <= 0.0) {
            return PlaybackWindow(
                audioStartSec = 0.0,
                audioEndSec = 0.0,
                scoreStartSec = 0.0,
                scoreEndSec = 0.0
            )
        }

        val sortedScoreMeasures = score?.measures.orEmpty().sortedBy { it.number }
        val maxMeasure = maxOf(
            sortedScoreMeasures.maxOfOrNull { it.number } ?: 0,
            report.totalMeasures,
            report.measureDiagnostics.maxOfOrNull { it.measureNumber } ?: 0,
            report.alignmentCurve.maxOfOrNull { it.measureNumber } ?: 0,
            1
        )
        val lo = startMeasure.coerceIn(1, maxMeasure)

        val rawAudioRange: Pair<Double, Double>
        val rawScoreRange: Pair<Double, Double>

        if (sortedScoreMeasures.isNotEmpty()) {
            val startInfo = sortedScoreMeasures.firstOrNull { it.number >= lo } ?: sortedScoreMeasures.first()
            val lastInfo = sortedScoreMeasures.last()
            val sStart = startInfo.startSec.coerceAtLeast(0.0)
            val fullScoreEnd = maxOf(maxScoreDur, lastInfo.startSec + lastInfo.durationSec, sStart)
            val sEnd = if (maxScoreSpanSec != null && maxScoreSpanSec.isFinite() && maxScoreSpanSec > 0.0) {
                minOf(fullScoreEnd, sStart + maxScoreSpanSec)
            } else {
                fullScoreEnd
            }
            rawScoreRange = sStart to sEnd
            val mappedAudio = mapScoreRangeToAudioForMeasures(
                scoreStartSec = sStart,
                scoreEndSec = sEnd,
                startMeasure = lo,
                endMeasure = maxMeasure,
                alignmentCurve = report.alignmentCurve
            )
            val aStart = if (lo <= sortedScoreMeasures.first().number && report.alignmentCurve.isEmpty()) {
                0.0
            } else {
                mappedAudio.first.coerceAtLeast(0.0)
            }
            val aEnd = if (alignEndToScore) {
                val minEnd = (aStart + 0.1).coerceAtMost(maxAudioDur)
                mappedAudio.second.coerceIn(minEnd, maxAudioDur)
            } else {
                maxOf(mappedAudio.second, maxAudioDur, aStart)
            }
            rawAudioRange = aStart to aEnd
        } else {
            val startRange = estimateAudioOnlyMeasureRange(
                measureNumber = lo,
                report = report,
                maxAudioDur = maxAudioDur
            )
            val aStart = if (lo <= 1) 0.0 else startRange.first.coerceAtLeast(0.0)
            rawAudioRange = aStart to maxOf(maxAudioDur, aStart)
            rawScoreRange = aStart to maxOf(maxScoreDur, aStart)
        }

        val (clampedAudioStart, clampedAudioEnd) = clampExactRange(
            rawStartSec = rawAudioRange.first,
            rawEndSec = rawAudioRange.second,
            maxDurationSec = maxAudioDur
        )
        val (clampedScoreStart, clampedScoreEnd) = clampExactRange(
            rawStartSec = rawScoreRange.first,
            rawEndSec = rawScoreRange.second,
            maxDurationSec = maxScoreDur
        )

        return PlaybackWindow(
            audioStartSec = clampedAudioStart,
            audioEndSec = clampedAudioEnd,
            scoreStartSec = clampedScoreStart,
            scoreEndSec = clampedScoreEnd
        )
    }

    internal fun sanitizeProgress(
        stage: AnalysisStage,
        stageProgress: Float,
        overallProgress: Float,
        minOverall: Float,
        messageJa: String
    ): AnalysisProgress {
        val safeFloor = if (minOverall.isFinite()) minOverall.coerceIn(0f, 1f) else 0f
        val safeStage = if (stageProgress.isFinite()) stageProgress.coerceIn(0f, 1f) else 0f
        val safeOverall = if (overallProgress.isFinite()) {
            overallProgress.coerceIn(safeFloor, 1f)
        } else {
            safeFloor
        }
        return AnalysisProgress(
            stage = stage,
            stageProgress = safeStage,
            overallProgress = safeOverall,
            messageJa = messageJa
        )
    }

    internal fun padAndClampRange(
        rawStartSec: Double,
        rawEndSec: Double,
        maxDurationSec: Double
    ): Pair<Double, Double> {
        if (!maxDurationSec.isFinite() || maxDurationSec <= 0.0) {
            return 0.0 to 0.0
        }

        val finiteStart = if (rawStartSec.isFinite()) rawStartSec.coerceAtLeast(0.0) else 0.0
        val finiteEnd = if (rawEndSec.isFinite()) rawEndSec.coerceAtLeast(0.0) else finiteStart
        val safeRawStart = minOf(finiteStart, finiteEnd)
        val safeRawEnd = maxOf(finiteStart, finiteEnd)

        val paddedStart = (safeRawStart - LEAD_IN_SEC).coerceAtLeast(0.0)
        val paddedEnd = safeRawEnd + TAIL_SEC

        val clampedEnd = paddedEnd.coerceIn(0.0, maxDurationSec)
        val clampedStart = paddedStart.coerceIn(0.0, clampedEnd)

        if (clampedEnd > clampedStart) {
            return clampedStart to clampedEnd
        }

        // Guarantee a positive non-empty window when duration > 0.
        val minSpan = minOf(MIN_WINDOW_SPAN_SEC, maxDurationSec)
        val expandedStart = (clampedEnd - minSpan).coerceAtLeast(0.0)
        val expandedEnd = (expandedStart + minSpan).coerceAtMost(maxDurationSec)
        return expandedStart to expandedEnd
    }

    private fun clampExactRange(
        rawStartSec: Double,
        rawEndSec: Double,
        maxDurationSec: Double
    ): Pair<Double, Double> {
        if (!maxDurationSec.isFinite() || maxDurationSec <= 0.0) {
            return 0.0 to 0.0
        }
        val finiteStart = if (rawStartSec.isFinite()) rawStartSec.coerceAtLeast(0.0) else 0.0
        val finiteEnd = if (rawEndSec.isFinite()) rawEndSec.coerceAtLeast(0.0) else finiteStart
        val clampedEnd = maxOf(finiteStart, finiteEnd).coerceIn(0.0, maxDurationSec)
        val clampedStart = minOf(finiteStart, finiteEnd).coerceIn(0.0, clampedEnd)
        if (clampedEnd > clampedStart) {
            return clampedStart to clampedEnd
        }
        val minSpan = minOf(MIN_WINDOW_SPAN_SEC, maxDurationSec)
        val expandedStart = (clampedEnd - minSpan).coerceAtLeast(0.0)
        val expandedEnd = (expandedStart + minSpan).coerceAtMost(maxDurationSec)
        return expandedStart to expandedEnd
    }

    private fun resolveMaxAudioDuration(
        report: AnalysisReport,
        score: ScoreDocument?,
        explicitAudioDurationSec: Double?
    ): Double {
        if (explicitAudioDurationSec != null && explicitAudioDurationSec.isFinite() && explicitAudioDurationSec >= 0.0) {
            return explicitAudioDurationSec
        }
        val fromCurve = report.alignmentCurve.maxOfOrNull { it.audioSec } ?: 0.0
        val fromIssues = report.issues.maxOfOrNull { it.audioEndSec } ?: 0.0
        val fromScore = score?.totalDurationSec ?: 0.0
        return max(max(fromCurve, fromIssues), fromScore).coerceAtLeast(0.0)
    }

    private fun resolveMaxScoreDuration(
        report: AnalysisReport,
        score: ScoreDocument?,
        fallbackAudioDurationSec: Double
    ): Double {
        if (score != null && score.totalDurationSec.isFinite() && score.totalDurationSec >= 0.0) {
            return score.totalDurationSec
        }
        val fromCurve = report.alignmentCurve.maxOfOrNull { it.scoreSec } ?: 0.0
        val fromIssues = report.issues.maxOfOrNull { it.scoreEndSec } ?: 0.0
        return max(max(fromCurve, fromIssues), fallbackAudioDurationSec).coerceAtLeast(0.0)
    }

    private fun mapScoreRangeToAudio(
        scoreStartSec: Double,
        scoreEndSec: Double,
        measureNumber: Int,
        alignmentCurve: List<BeatAlignmentPoint>
    ): Pair<Double, Double> {
        val loScore = minOf(scoreStartSec, scoreEndSec).coerceAtLeast(0.0)
        val hiScore = maxOf(scoreStartSec, scoreEndSec).coerceAtLeast(loScore)
        if (alignmentCurve.isEmpty()) {
            return loScore to hiScore
        }
        val sorted = alignmentCurve.sortedBy { it.scoreSec }
        val mappedStart = interpolateAudioTime(sorted, loScore)
        val mappedEnd = interpolateAudioTime(sorted, hiScore)
        if (mappedEnd > mappedStart + 0.02) {
            return mappedStart to mappedEnd
        }

        val measurePoints = sorted.filter { it.measureNumber == measureNumber }
        if (measurePoints.isNotEmpty()) {
            val minAudio = measurePoints.minOf { it.audioSec }
            val maxAudio = measurePoints.maxOf { it.audioSec }
            val span = max(maxAudio - minAudio, hiScore - loScore)
            return minAudio to (minAudio + span)
        }

        val fallbackSpan = (hiScore - loScore).coerceAtLeast(MIN_CORE_SPAN_SEC)
        return mappedStart to (mappedStart + fallbackSpan)
    }

    private fun mapScoreRangeToAudioForMeasures(
        scoreStartSec: Double,
        scoreEndSec: Double,
        startMeasure: Int,
        endMeasure: Int,
        alignmentCurve: List<BeatAlignmentPoint>
    ): Pair<Double, Double> {
        val loScore = minOf(scoreStartSec, scoreEndSec).coerceAtLeast(0.0)
        val hiScore = maxOf(scoreStartSec, scoreEndSec).coerceAtLeast(loScore)
        if (alignmentCurve.isEmpty()) {
            return loScore to hiScore
        }
        val sorted = alignmentCurve.sortedBy { it.scoreSec }
        val mappedStart = interpolateAudioTime(sorted, loScore)
        val mappedEnd = interpolateAudioTime(sorted, hiScore)
        if (mappedEnd > mappedStart + 0.02) {
            return mappedStart to mappedEnd
        }

        val rangePoints = sorted.filter { it.measureNumber in startMeasure..endMeasure }
        if (rangePoints.isNotEmpty()) {
            val minAudio = rangePoints.minOf { it.audioSec }
            val maxAudio = rangePoints.maxOf { it.audioSec }
            val span = max(maxAudio - minAudio, hiScore - loScore)
            return minAudio to (minAudio + span)
        }

        val fallbackSpan = (hiScore - loScore).coerceAtLeast(MIN_CORE_SPAN_SEC)
        return mappedStart to (mappedStart + fallbackSpan)
    }

    private fun interpolateAudioTime(
        sortedCurve: List<BeatAlignmentPoint>,
        targetScoreSec: Double
    ): Double {
        val first = sortedCurve.first()
        if (targetScoreSec <= first.scoreSec) {
            return (first.audioSec - (first.scoreSec - targetScoreSec)).coerceAtLeast(0.0)
        }
        val last = sortedCurve.last()
        if (targetScoreSec >= last.scoreSec) {
            return (last.audioSec + (targetScoreSec - last.scoreSec)).coerceAtLeast(0.0)
        }
        for (i in 0 until sortedCurve.size - 1) {
            val a = sortedCurve[i]
            val b = sortedCurve[i + 1]
            if (targetScoreSec in a.scoreSec..b.scoreSec) {
                val denom = b.scoreSec - a.scoreSec
                if (denom <= 1e-6) return a.audioSec
                val t = (targetScoreSec - a.scoreSec) / denom
                return (a.audioSec + (b.audioSec - a.audioSec) * t).coerceAtLeast(0.0)
            }
        }
        return targetScoreSec.coerceAtLeast(0.0)
    }

    private fun estimateAudioOnlyMeasureRange(
        measureNumber: Int,
        report: AnalysisReport,
        maxAudioDur: Double
    ): Pair<Double, Double> {
        if (maxAudioDur <= 0.0) return 0.0 to 0.0

        // Prefer alignmentCurve beat spans over narrow per-issue timestamps.
        val matchingPoints = report.alignmentCurve.filter { it.measureNumber == measureNumber }
        if (matchingPoints.isNotEmpty()) {
            val start = matchingPoints.minOf { it.audioSec }
            val end = matchingPoints.maxOf { it.audioSec }
            val measureSpan = if (report.totalMeasures > 0) {
                maxAudioDur / report.totalMeasures.toDouble()
            } else {
                DEFAULT_MEASURE_FALLBACK_SEC
            }
            return start to max(end, start + measureSpan)
        }

        val matchingIssues = report.issues.filter { it.measureNumber == measureNumber }
        if (matchingIssues.isNotEmpty()) {
            val start = matchingIssues.minOf { it.audioStartSec }
            val end = matchingIssues.maxOf { it.audioEndSec }
            return start to max(end, start + MIN_CORE_SPAN_SEC)
        }

        if (report.totalMeasures > 0) {
            val clampedMeasure = measureNumber.coerceIn(1, report.totalMeasures)
            val measureSpan = maxAudioDur / report.totalMeasures.toDouble()
            val start = (clampedMeasure - 1) * measureSpan
            return start to (start + measureSpan)
        }

        return 0.0 to minOf(DEFAULT_PREVIEW_SEC, maxAudioDur)
    }

    companion object {
        const val LEAD_IN_SEC: Double = 0.4
        const val TAIL_SEC: Double = 0.5
        const val MAX_LOOP_RANGE_MEASURES: Int = 32

        private const val STAGE_SCORE_END: Float = 0.15f
        private const val STAGE_DECODE_END: Float = 0.30f
        private const val MIN_CORE_SPAN_SEC: Double = 0.2
        private const val MIN_WINDOW_SPAN_SEC: Double = 0.25
        private const val DEFAULT_MEASURE_FALLBACK_SEC: Double = 2.0
        private const val DEFAULT_PREVIEW_SEC: Double = 4.0
    }
}
