package com.soundclinic.dsp

import com.soundclinic.model.BeatAlignmentPoint
import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreReferenceTimeline
import com.soundclinic.model.ScoreTimelineFrame
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Single score onset matched against the 2-measure linear beat grid `t_grid` and 10 ms SuperFlux ODF.
 */
data class SnappedOnset(
    val scoreOnsetSec: Double,
    val gridAudioSec: Double,
    val snappedAudioSec: Double?,
    val deviationMs: Double?,
    val measureNumber: Int,
    val beatInMeasure: Double,
    val peakStrength: Float
)

/**
 * Output of [SubsequenceDtwAligner], providing score-to-audio mapping, beat alignment curve,
 * per-measure local BPM, and snapped beat onset diagnostics.
 */
class AlignmentResult(
    val alignmentCurve: List<BeatAlignmentPoint>,
    val alignmentConfidence: Float,
    val measureLocalBpm: Map<Int, Double>,
    val snappedOnsets: List<SnappedOnset>,
    private val scoreTimes: DoubleArray,
    private val audioTimes: DoubleArray,
    private val gridTimes: DoubleArray
) {
    /** Maps a score timestamp in seconds to aligned performance audio seconds via linear interpolation. */
    fun scoreToAudioSec(scoreSec: Double): Double =
        interpolateTime(scoreTimes, audioTimes, scoreSec)

    /** Maps a score timestamp in seconds to the 2-measure moving linear beat grid `t_grid`. */
    fun gridScoreToAudioSec(scoreSec: Double): Double =
        interpolateTime(scoreTimes, gridTimes, scoreSec)

    companion object {
        private fun interpolateTime(xs: DoubleArray, ys: DoubleArray, targetX: Double): Double {
            if (xs.isEmpty()) return targetX.coerceAtLeast(0.0)
            if (xs.size == 1) return (ys[0] + (targetX - xs[0])).coerceAtLeast(0.0)

            if (targetX <= xs[0]) {
                val dx = xs[1] - xs[0]
                val slope = if (dx > 1e-9) (ys[1] - ys[0]) / dx else 1.0
                return (ys[0] + (targetX - xs[0]) * slope).coerceAtLeast(0.0)
            }
            val last = xs.size - 1
            if (targetX >= xs[last]) {
                val dx = xs[last] - xs[last - 1]
                val slope = if (dx > 1e-9) (ys[last] - ys[last - 1]) / dx else 1.0
                return (ys[last] + (targetX - xs[last]) * slope).coerceAtLeast(0.0)
            }

            var lo = 0
            var hi = last
            while (lo + 1 < hi) {
                val mid = (lo + hi) ushr 1
                if (xs[mid] <= targetX) lo = mid else hi = mid
            }
            val span = xs[hi] - xs[lo]
            if (span <= 1e-9) return ys[lo]
            val frac = (targetX - xs[lo]) / span
            return (ys[lo] + frac * (ys[hi] - ys[lo])).coerceAtLeast(0.0)
        }
    }
}

/**
 * Memory-efficient rest-aware Subsequence DTW aligner mapping a [ScoreReferenceTimeline]
 * onto extracted audio salience and SuperFlux onset features.
 *
 * Uses rolling `FloatArray` DP rows and a compact `ByteArray(M * N)` backpointer table with an
 * automatic hop-scaling OOM guard for arbitrarily long recordings (> 20 minutes).
 */
class SubsequenceDtwAligner {

    fun align(
        salienceResult: PitchSalienceResult,
        onsetResult: OnsetDetectionResult,
        score: ScoreDocument,
        timeline: ScoreReferenceTimeline
    ): AlignmentResult {
        val rawM = timeline.frames.size
        val audioDurationSec = salienceResult.numFrames * salienceResult.hopSec
        if (rawM == 0 || salienceResult.numFrames == 0 || audioDurationSec <= 0.0 ||
            !timeline.hopSec.isFinite() || timeline.hopSec <= 0.0
        ) {
            return emptyResult(score)
        }

        val rawNDouble = (audioDurationSec / timeline.hopSec).coerceAtLeast(1.0)
        if (!rawNDouble.isFinite()) {
            return emptyResult(score)
        }
        val rawNLong = if (rawNDouble >= Long.MAX_VALUE.toDouble()) Long.MAX_VALUE else ceil(rawNDouble).toLong().coerceAtLeast(1L)
        val totalCellsDouble = rawM.toDouble() * rawNDouble

        val scoreDownsampleFactor: Int
        val effectiveHopSec: Double
        val maxAllowedN: Int
        if (totalCellsDouble <= MAX_DP_CELLS.toDouble() && rawNLong <= MAX_AUDIO_POOL_FRAMES.toLong()) {
            scoreDownsampleFactor = 1
            effectiveHopSec = timeline.hopSec
            maxAllowedN = MAX_AUDIO_POOL_FRAMES
        } else {
            val factorDouble = if (totalCellsDouble > MAX_DP_CELLS.toDouble()) {
                ceil(sqrt(totalCellsDouble / MAX_DP_CELLS.toDouble())).coerceAtLeast(2.0)
            } else {
                1.0
            }
            scoreDownsampleFactor = factorDouble.coerceIn(1.0, rawM.toDouble()).toInt().coerceAtLeast(1)
            val pooledM = ((rawM.toLong() + scoreDownsampleFactor.toLong() - 1L) / scoreDownsampleFactor.toLong())
                .coerceAtLeast(1L)
            maxAllowedN = min(MAX_DP_CELLS / pooledM, MAX_AUDIO_POOL_FRAMES.toLong())
                .coerceAtLeast(1L)
                .toInt()
            val minHopForCellCap = audioDurationSec / maxAllowedN.toDouble()
            effectiveHopSec = max(timeline.hopSec * factorDouble, minHopForCellCap)
        }

        val scorePool = poolScoreFrames(timeline.frames, scoreDownsampleFactor)
        val audioPool = poolAudioChroma(salienceResult, effectiveHopSec, maxAllowedN)

        val mLen = scorePool.count
        val nLen = audioPool.count

        if (mLen == 0 || nLen < 4 || audioPool.allSilent || mLen.toLong() * nLen.toLong() > MAX_DP_CELLS) {
            return emptyResult(score)
        }

        val dtw = runSubsequenceDtw(scorePool, audioPool, mLen, nLen)
        val rawAudioSec = DoubleArray(mLen) { m ->
            interpolateAudioBlockTime(audioPool.timeSec, dtw.pathAudioIdx[m])
        }
        val smoothedAudioSec = smoothMonotonic(rawAudioSec)

        // Build 2-measure moving linear beat grid t_grid at every score frame
        val gridTimes = computeMovingBeatGrid(
            scoreTimes = scorePool.timeSec,
            audioTimes = smoothedAudioSec,
            isScoreRest = scorePool.isRest,
            measures = score.measures
        )

        val resultStub = AlignmentResult(
            alignmentCurve = emptyList(),
            alignmentConfidence = dtw.confidence,
            measureLocalBpm = emptyMap(),
            snappedOnsets = emptyList(),
            scoreTimes = scorePool.timeSec,
            audioTimes = smoothedAudioSec,
            gridTimes = gridTimes
        )

        val measureLocalBpm = computeMeasureLocalBpms(
            measures = score.measures,
            scoreTimes = scorePool.timeSec,
            audioTimes = smoothedAudioSec,
            scoreToAudio = resultStub::scoreToAudioSec
        )

        val alignmentCurve = buildBeatAlignmentPoints(
            measures = score.measures,
            scoreTimes = scorePool.timeSec,
            frameSims = dtw.frameSimilarities,
            measureLocalBpm = measureLocalBpm,
            scoreToAudio = resultStub::scoreToAudioSec
        )

        val snappedOnsets = snapScoreOnsets(
            score = score,
            timeline = timeline,
            onsetResult = onsetResult,
            gridScoreToAudio = resultStub::gridScoreToAudioSec
        )

        return AlignmentResult(
            alignmentCurve = alignmentCurve,
            alignmentConfidence = dtw.confidence,
            measureLocalBpm = measureLocalBpm,
            snappedOnsets = snappedOnsets,
            scoreTimes = scorePool.timeSec,
            audioTimes = smoothedAudioSec,
            gridTimes = gridTimes
        )
    }

    private class PooledScore(
        val count: Int,
        val timeSec: DoubleArray,
        val chromaFlat: FloatArray, // [count * 12], L2-normalized
        val isRest: BooleanArray
    )

    private class PooledAudio(
        val count: Int,
        val timeSec: DoubleArray,
        val chromaFlat: FloatArray, // [count * 12], L2-normalized
        val isActive: BooleanArray,
        val allSilent: Boolean
    )

    private class DtwOutput(
        val pathAudioIdx: DoubleArray,
        val frameSimilarities: FloatArray,
        val confidence: Float
    )

    private fun poolScoreFrames(frames: List<ScoreTimelineFrame>, factor: Int): PooledScore {
        val mLen = (frames.size + factor - 1) / factor
        val timeSec = DoubleArray(mLen)
        val chromaFlat = FloatArray(mLen * 12)
        val isRest = BooleanArray(mLen)

        for (m in 0 until mLen) {
            val start = m * factor
            val end = (start + factor).coerceAtMost(frames.size)
            var sumTime = 0.0
            var anyActive = false
            val base = m * 12
            for (idx in start until end) {
                val f = frames[idx]
                sumTime += f.timeSec
                if (!f.isAllRest) {
                    anyActive = true
                    for (pc in 0 until 12) {
                        chromaFlat[base + pc] += f.chroma[pc]
                    }
                }
            }
            timeSec[m] = sumTime / (end - start).toDouble()
            if (anyActive && normalizeChromaInPlace(chromaFlat, base)) {
                isRest[m] = false
            } else {
                isRest[m] = true
                for (pc in 0 until 12) chromaFlat[base + pc] = 0f
            }
        }
        return PooledScore(mLen, timeSec, chromaFlat, isRest)
    }

    private fun poolAudioChroma(
        salience: PitchSalienceResult,
        targetHopSec: Double,
        maxN: Int
    ): PooledAudio {
        val totalDur = salience.numFrames * salience.hopSec
        val rawN = totalDur / targetHopSec
        val nLen = if (rawN.isFinite()) {
            rawN.roundToLong().coerceIn(1L, maxN.toLong()).toInt()
        } else {
            1
        }
        val effectiveHop = if (nLen == maxN && totalDur / targetHopSec > maxN.toDouble()) {
            totalDur / nLen.toDouble()
        } else {
            targetHopSec
        }
        val timeSec = DoubleArray(nLen)
        val chromaFlat = FloatArray(nLen * 12)
        val blockRms = FloatArray(nLen)

        var peakRms = 0f
        for (j in 0 until nLen) {
            val tStart = j * effectiveHop
            val tEnd = (j + 1) * effectiveHop
            val fStart = floor(tStart / salience.hopSec).toInt().coerceIn(0, salience.numFrames - 1)
            val fEnd = ceil(tEnd / salience.hopSec).toInt().coerceIn(fStart + 1, salience.numFrames)
            timeSec[j] = ((fStart + fEnd - 1) * 0.5) * salience.hopSec

            var maxRms = 0f
            val chromaBase = j * 12
            for (f in fStart until fEnd) {
                if (salience.frameRms[f] > maxRms) maxRms = salience.frameRms[f]
                val salBase = f * PitchSalienceExtractor.NUM_CENT_BINS
                for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
                    val semi = (b + 5) / 10
                    val pc = semi % 12
                    chromaFlat[chromaBase + pc] += salience.salience[salBase + b]
                }
            }
            blockRms[j] = maxRms
            if (maxRms > peakRms) peakRms = maxRms
        }

        if (peakRms < 1e-4f) {
            return PooledAudio(nLen, timeSec, chromaFlat, BooleanArray(nLen), allSilent = true)
        }

        val silenceThresh = max(1e-4f, min(0.015f, peakRms * 0.08f))
        val isActive = BooleanArray(nLen)
        var anyActive = false
        for (j in 0 until nLen) {
            val base = j * 12
            if (blockRms[j] >= silenceThresh && normalizeChromaInPlace(chromaFlat, base)) {
                isActive[j] = true
                anyActive = true
            } else {
                isActive[j] = false
                for (pc in 0 until 12) chromaFlat[base + pc] = 0f
            }
        }
        return PooledAudio(nLen, timeSec, chromaFlat, isActive, allSilent = !anyActive)
    }

    private fun interpolateAudioBlockTime(audioTimes: DoubleArray, idxFloat: Double): Double {
        if (audioTimes.isEmpty()) return 0.0
        if (audioTimes.size == 1) return audioTimes[0]
        val clamped = idxFloat.coerceIn(0.0, (audioTimes.size - 1).toDouble())
        val lo = floor(clamped).toInt()
        val hi = (lo + 1).coerceAtMost(audioTimes.size - 1)
        val frac = clamped - lo
        return audioTimes[lo] + frac * (audioTimes[hi] - audioTimes[lo])
    }

    private fun runSubsequenceDtw(
        score: PooledScore,
        audio: PooledAudio,
        mLen: Int,
        nLen: Int
    ): DtwOutput {
        // Guard impossible path length when score > 3x audio
        if (mLen > nLen * 3) {
            val linear = DoubleArray(mLen) { m ->
                if (mLen > 1) m.toDouble() * (nLen - 1) / (mLen - 1) else 0.0
            }
            val sims = FloatArray(mLen) { m ->
                val j = linear[m].roundToInt().coerceIn(0, nLen - 1)
                (1f - localCost(score, audio, m, j)).coerceIn(0f, 1f)
            }
            return DtwOutput(linear, sims, averageActiveSim(score, sims))
        }

        val dpRows = Array(4) { FloatArray(nLen) { INF_COST } }
        val costRows = Array(3) { FloatArray(nLen) }
        val backPtr = ByteArray(mLen * nLen) { -1 }

        // Row m = 0: free start D(0, j) = d(0, j)
        val cost0 = costRows[0]
        val dp0 = dpRows[0]
        for (j in 0 until nLen) {
            val d = localCost(score, audio, 0, j)
            cost0[j] = d
            dp0[j] = d
            backPtr[j] = BP_START
        }

        for (m in 1 until mLen) {
            val cCurr = costRows[m % 3]
            val cPrev1 = costRows[(m - 1) % 3]
            val cPrev2 = if (m >= 2) costRows[(m - 2) % 3] else null

            val dpCurr = dpRows[m % 4]
            val dpPrev1 = dpRows[(m - 1) % 4]
            val dpPrev2 = if (m >= 2) dpRows[(m - 2) % 4] else null
            val dpPrev3 = if (m >= 3) dpRows[(m - 3) % 4] else null

            dpCurr.fill(INF_COST)
            val rowOffset = m * nLen

            for (j in 0 until nLen) {
                cCurr[j] = localCost(score, audio, m, j)
            }

            for (j in 1 until nLen) {
                val d00 = cCurr[j]

                // (1, 1): warp 0.0
                var bestCost = dpPrev1[j - 1] + d00
                var bestStep: Byte = STEP_1_1

                // (1, 2): warp 0.02
                if (j >= 2) {
                    val cand = dpPrev1[j - 2] + 0.5f * (cCurr[j - 1] + d00) + PENALTY_2X
                    if (cand < bestCost) {
                        bestCost = cand
                        bestStep = STEP_1_2
                    }
                }

                // (2, 1): warp 0.02
                if (dpPrev2 != null && cPrev1[j] < INF_COST) {
                    val cand = dpPrev2[j - 1] + cPrev1[j] + d00 + PENALTY_2X
                    if (cand < bestCost) {
                        bestCost = cand
                        bestStep = STEP_2_1
                    }
                }

                // (1, 3): warp 0.04
                if (j >= 3) {
                    val cand = dpPrev1[j - 3] + THIRD * (cCurr[j - 2] + cCurr[j - 1] + d00) + PENALTY_3X
                    if (cand < bestCost) {
                        bestCost = cand
                        bestStep = STEP_1_3
                    }
                }

                // (3, 1): warp 0.04
                if (dpPrev3 != null && cPrev2 != null) {
                    val cand = dpPrev3[j - 1] + cPrev2[j] + cPrev1[j] + d00 + PENALTY_3X
                    if (cand < bestCost) {
                        bestCost = cand
                        bestStep = STEP_3_1
                    }
                }

                dpCurr[j] = bestCost
                backPtr[rowOffset + j] = bestStep
            }
        }

        // Free end: argmin_j D(M - 1, j)
        val lastRow = dpRows[(mLen - 1) % 4]
        var bestEndJ = -1
        var bestEndCost = INF_COST * 0.5f
        for (j in 0 until nLen) {
            if (lastRow[j] < bestEndCost) {
                bestEndCost = lastRow[j]
                bestEndJ = j
            }
        }

        if (bestEndJ < 0) {
            val linear = DoubleArray(mLen) { m ->
                if (mLen > 1) m.toDouble() * (nLen - 1) / (mLen - 1) else 0.0
            }
            val sims = FloatArray(mLen) { m ->
                val j = linear[m].roundToInt().coerceIn(0, nLen - 1)
                (1f - localCost(score, audio, m, j)).coerceIn(0f, 1f)
            }
            return DtwOutput(linear, sims, averageActiveSim(score, sims))
        }

        val pathAudioIdx = DoubleArray(mLen)
        val sims = FloatArray(mLen)

        var curM = mLen - 1
        var curJ = bestEndJ
        while (curM >= 0) {
            pathAudioIdx[curM] = curJ.toDouble()
            sims[curM] = (1f - localCost(score, audio, curM, curJ)).coerceIn(0f, 1f)

            val step = backPtr[curM * nLen + curJ]
            if (curM == 0 || step == BP_START) break

            when (step) {
                STEP_1_1 -> {
                    curM -= 1
                    curJ -= 1
                }
                STEP_1_2 -> {
                    curM -= 1
                    curJ -= 2
                }
                STEP_2_1 -> {
                    val midJ = (curJ - 0.5).coerceAtLeast(0.0)
                    pathAudioIdx[curM - 1] = midJ
                    sims[curM - 1] = (1f - localCost(score, audio, curM - 1, curJ)).coerceIn(0f, 1f)
                    curM -= 2
                    curJ -= 1
                }
                STEP_1_3 -> {
                    curM -= 1
                    curJ -= 3
                }
                STEP_3_1 -> {
                    pathAudioIdx[curM - 1] = (curJ - THIRD.toDouble()).coerceAtLeast(0.0)
                    sims[curM - 1] = (1f - localCost(score, audio, curM - 1, curJ)).coerceIn(0f, 1f)
                    pathAudioIdx[curM - 2] = (curJ - 2.0 * THIRD.toDouble()).coerceAtLeast(0.0)
                    sims[curM - 2] = (1f - localCost(score, audio, curM - 2, curJ)).coerceIn(0f, 1f)
                    curM -= 3
                    curJ -= 1
                }
                else -> {
                    curM -= 1
                    curJ = (curJ - 1).coerceAtLeast(0)
                }
            }
        }

        return DtwOutput(pathAudioIdx, sims, averageActiveSim(score, sims))
    }

    private fun localCost(score: PooledScore, audio: PooledAudio, m: Int, j: Int): Float {
        val sRest = score.isRest[m]
        val aActive = audio.isActive[j]
        return when {
            sRest && !aActive -> COST_REST_SILENCE
            sRest && aActive -> COST_REST_SOUND
            !sRest && !aActive -> COST_ACTIVE_SILENCE
            else -> {
                val sBase = m * 12
                val aBase = j * 12
                var dot = 0.0
                for (pc in 0 until 12) {
                    dot += score.chromaFlat[sBase + pc].toDouble() * audio.chromaFlat[aBase + pc].toDouble()
                }
                if (dot.isFinite()) (1.0 - dot).toFloat().coerceIn(0f, 1f) else 1f
            }
        }
    }

    private fun averageActiveSim(score: PooledScore, sims: FloatArray): Float {
        var sum = 0.0
        var count = 0
        for (m in sims.indices) {
            if (!score.isRest[m] && sims[m].isFinite()) {
                sum += sims[m].coerceIn(0f, 1f)
                count++
            }
        }
        if (count == 0) {
            for (s in sims) {
                if (s.isFinite()) sum += s.coerceIn(0f, 1f)
            }
            count = sims.size.coerceAtLeast(1)
        }
        val avg = sum / count.toDouble()
        return if (avg.isFinite()) avg.toFloat().coerceIn(0f, 1f) else 0f
    }

    private fun smoothMonotonic(values: DoubleArray): DoubleArray {
        val n = values.size
        if (n <= 2) return values.copyOf()
        val smoothed = DoubleArray(n)
        smoothed[0] = values[0]
        smoothed[n - 1] = values[n - 1]
        for (i in 1 until (n - 1)) {
            val vM2 = values[(i - 2).coerceAtLeast(0)]
            val vM1 = values[i - 1]
            val v0 = values[i]
            val vP1 = values[i + 1]
            val vP2 = values[(i + 2).coerceAtMost(n - 1)]
            smoothed[i] = 0.1 * vM2 + 0.2 * vM1 + 0.4 * v0 + 0.2 * vP1 + 0.1 * vP2
        }
        for (i in 1 until n) {
            if (smoothed[i] < smoothed[i - 1]) {
                smoothed[i] = smoothed[i - 1]
            }
        }
        return smoothed
    }

    private fun computeMovingBeatGrid(
        scoreTimes: DoubleArray,
        audioTimes: DoubleArray,
        isScoreRest: BooleanArray,
        measures: List<MeasureInfo>
    ): DoubleArray {
        val n = scoreTimes.size
        val grid = DoubleArray(n)
        if (n == 0) return grid

        val defaultMeasureDur = if (measures.isNotEmpty()) {
            measures.sumOf { it.durationSec } / measures.size.toDouble()
        } else {
            2.0
        }
        val minTime = scoreTimes[0]
        val maxTime = scoreTimes[n - 1]

        var loIdx = 0
        var hiIdx = 0
        var mCursor = 0

        for (i in 0 until n) {
            val s = scoreTimes[i]
            while (mCursor + 1 < measures.size &&
                measures[mCursor].startSec + measures[mCursor].durationSec <= s
            ) {
                mCursor++
            }
            val localMeasureDur = if (measures.isNotEmpty()) {
                measures[mCursor].durationSec
            } else {
                defaultMeasureDur
            }
            val halfWin = localMeasureDur.coerceAtLeast(0.8) // 2-measure window = +-1 measure
            var wStart = s - halfWin
            var wEnd = s + halfWin
            if (wStart < minTime) {
                wEnd = (wEnd + (minTime - wStart)).coerceAtMost(maxTime)
                wStart = minTime
            } else if (wEnd > maxTime) {
                wStart = (wStart - (wEnd - maxTime)).coerceAtLeast(minTime)
                wEnd = maxTime
            }

            while (loIdx < n && scoreTimes[loIdx] < wStart) loIdx++
            if (hiIdx < loIdx) hiIdx = loIdx
            while (hiIdx + 1 < n && scoreTimes[hiIdx + 1] <= wEnd) hiIdx++

            val fit = fitOlsLine(scoreTimes, audioTimes, isScoreRest, loIdx, hiIdx, preferActive = true)
            grid[i] = if (fit != null) {
                (fit.first + fit.second * s).coerceAtLeast(0.0)
            } else {
                audioTimes[i]
            }
        }
        return grid
    }

    private fun computeMeasureLocalBpms(
        measures: List<MeasureInfo>,
        scoreTimes: DoubleArray,
        audioTimes: DoubleArray,
        scoreToAudio: (Double) -> Double
    ): Map<Int, Double> {
        if (measures.isEmpty() || scoreTimes.isEmpty()) return emptyMap()
        val result = LinkedHashMap<Int, Double>(measures.size)
        val noRest = BooleanArray(scoreTimes.size)
        var cursor = 0

        for (measure in measures) {
            val mStart = measure.startSec
            val mEnd = measure.startSec + measure.durationSec
            // Expand short measures (< 2.6 s, e.g. fast 185 BPM bars) so OLS spans >= ~26 frames across bar boundaries
            val pad = if (measure.durationSec < MIN_BPM_WINDOW_SEC) {
                0.5 * (MIN_BPM_WINDOW_SEC - measure.durationSec)
            } else {
                0.0
            }
            val wStart = (mStart - pad).coerceAtLeast(scoreTimes.first())
            val wEnd = (mEnd + pad).coerceAtMost(scoreTimes.last())

            while (cursor < scoreTimes.size && scoreTimes[cursor] < wStart) cursor++
            var endIdx = cursor
            while (endIdx + 1 < scoreTimes.size && scoreTimes[endIdx + 1] <= wEnd) endIdx++

            val fit = fitOlsLine(scoreTimes, audioTimes, noRest, cursor, endIdx, preferActive = false)
            val slope = fit?.second ?: run {
                val da = scoreToAudio(mEnd) - scoreToAudio(mStart)
                if (da > 1e-4) da / measure.durationSec else 1.0
            }

            // localBpm normalized by measure.timeSignature.beatsPerMeasure:
            // expected measure duration is (60 / tempoBpm) * beatsPerMeasure;
            // audio measure duration = slope * score duration => localBpm = tempoBpm / slope.
            val invSlope = if (slope > 0.1) 1.0 / slope else 1.0
            val bpmFromScoreSpan = (60.0 * measure.timeSignature.beatsPerMeasure) /
                (measure.durationSec * slope.coerceAtLeast(0.1))
            val expectedNormalized = measure.tempoBpm * invSlope
            // Both match when measure.durationSec == beatsPerMeasure * 60 / tempoBpm; blend guards pickup bars
            val rawBpm = if (kotlin.math.abs(bpmFromScoreSpan - expectedNormalized) < 1.0) {
                bpmFromScoreSpan
            } else {
                expectedNormalized
            }
            result[measure.number] = rawBpm.coerceIn(20.0, 300.0)
        }
        return result
    }

    private fun buildBeatAlignmentPoints(
        measures: List<MeasureInfo>,
        scoreTimes: DoubleArray,
        frameSims: FloatArray,
        measureLocalBpm: Map<Int, Double>,
        scoreToAudio: (Double) -> Double
    ): List<BeatAlignmentPoint> {
        if (measures.isEmpty()) return emptyList()
        val points = ArrayList<BeatAlignmentPoint>(measures.size * 4)
        var simCursor = 0

        for (measure in measures) {
            val beats = measure.timeSignature.beatsPerMeasure
            val numBeatPoints = ceil(beats).toInt().coerceAtLeast(1)
            val secPerBeat = measure.durationSec / beats
            val localBpm = measureLocalBpm[measure.number] ?: measure.tempoBpm

            for (bIdx in 0 until numBeatPoints) {
                val beatOffset = bIdx.toDouble()
                val sTime = (measure.startSec + beatOffset * secPerBeat)
                    .coerceAtMost(measure.startSec + measure.durationSec)
                val aTime = scoreToAudio(sTime)

                while (simCursor + 1 < scoreTimes.size && scoreTimes[simCursor] < sTime) {
                    simCursor++
                }
                val sim = if (frameSims.isNotEmpty()) {
                    val raw = frameSims[simCursor.coerceIn(0, frameSims.size - 1)]
                    if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
                } else {
                    0f
                }

                points.add(
                    BeatAlignmentPoint(
                        scoreSec = sTime,
                        audioSec = aTime,
                        measureNumber = measure.number,
                        beatInMeasure = beatOffset,
                        localBpm = localBpm,
                        similarity = sim
                    )
                )
            }
        }
        return points
    }

    private fun snapScoreOnsets(
        score: ScoreDocument,
        timeline: ScoreReferenceTimeline,
        onsetResult: OnsetDetectionResult,
        gridScoreToAudio: (Double) -> Double
    ): List<SnappedOnset> {
        val odf = onsetResult.odf
        if (odf.size < 3 || score.measures.isEmpty()) return emptyList()

        val scoreOnsets = if (timeline.onsetTimesSec.isNotEmpty()) {
            timeline.onsetTimesSec
        } else {
            deriveOnsetTimesFromNotes(score)
        }
        if (scoreOnsets.isEmpty()) return emptyList()

        var maxOdf = 0f
        for (v in odf) if (v > maxOdf) maxOdf = v
        if (maxOdf <= 1e-4f) return emptyList()
        val minOnsetStrength = max(0.35f, maxOdf * 0.08f)

        val hopSec = onsetResult.hopSec
        val searchRadiusFrames = (ONSET_SNAP_WINDOW_SEC / hopSec).roundToInt()

        val rawMatches = ArrayList<RawOnsetMatch>(scoreOnsets.size)
        val rawDiffs = ArrayList<Double>(scoreOnsets.size)
        var mIdx = 0

        for (sOnset in scoreOnsets) {
            while (mIdx + 1 < score.measures.size &&
                score.measures[mIdx].startSec + score.measures[mIdx].durationSec <= sOnset + 1e-6
            ) {
                mIdx++
            }
            val measure = score.measures[mIdx]
            val beatInMeasure = ((sOnset - measure.startSec) /
                (measure.durationSec / measure.timeSignature.beatsPerMeasure)).coerceAtLeast(0.0)

            val tGrid = gridScoreToAudio(sOnset)
            val centerFrame = (tGrid / hopSec).roundToInt()
            val fLo = (centerFrame - searchRadiusFrames).coerceAtLeast(1)
            val fHi = (centerFrame + searchRadiusFrames).coerceAtMost(odf.size - 2)

            var bestFrame = -1
            var bestVal = minOnsetStrength
            if (fLo <= fHi) {
                for (f in fLo..fHi) {
                    val v = odf[f]
                    if (v >= odf[f - 1] && v >= odf[f + 1] && v > bestVal) {
                        bestVal = v
                        bestFrame = f
                    }
                }
            }

            if (bestFrame >= 0) {
                val refined = PercussiveOnsetDetector.parabolicPeakOffset(odf, bestFrame)
                val tSnapped = (refined * hopSec).coerceAtLeast(0.0)
                val rawDiff = tSnapped - tGrid
                rawDiffs.add(rawDiff)
                rawMatches.add(
                    RawOnsetMatch(
                        scoreOnsetSec = sOnset,
                        gridAudioSec = tGrid,
                        snappedAudioSec = tSnapped,
                        rawDiffSec = rawDiff,
                        measureNumber = measure.number,
                        beatInMeasure = beatInMeasure,
                        peakStrength = bestVal
                    )
                )
            } else {
                rawMatches.add(
                    RawOnsetMatch(
                        scoreOnsetSec = sOnset,
                        gridAudioSec = tGrid,
                        snappedAudioSec = null,
                        rawDiffSec = null,
                        measureNumber = measure.number,
                        beatInMeasure = beatInMeasure,
                        peakStrength = 0f
                    )
                )
            }
        }

        // Compensate systematic STFT-vs-DTW grid offset across matched beats
        val systematicLeadSec = if (rawDiffs.size >= 4) {
            val sorted = rawDiffs.sorted()
            val med = sorted[sorted.size / 2]
            med.coerceIn(-0.045, 0.045)
        } else {
            -0.012
        }

        return rawMatches.map { m ->
            val devMs = m.rawDiffSec?.let { (it - systematicLeadSec) * 1000.0 }
            SnappedOnset(
                scoreOnsetSec = m.scoreOnsetSec,
                gridAudioSec = m.gridAudioSec,
                snappedAudioSec = m.snappedAudioSec,
                deviationMs = devMs,
                measureNumber = m.measureNumber,
                beatInMeasure = m.beatInMeasure,
                peakStrength = m.peakStrength
            )
        }
    }

    private class RawOnsetMatch(
        val scoreOnsetSec: Double,
        val gridAudioSec: Double,
        val snappedAudioSec: Double?,
        val rawDiffSec: Double?,
        val measureNumber: Int,
        val beatInMeasure: Double,
        val peakStrength: Float
    )

    private fun deriveOnsetTimesFromNotes(score: ScoreDocument): DoubleArray {
        val sorted = score.notes
            .asSequence()
            .filter { !it.isTieContinuation && !it.isGrace }
            .map { it.startSec }
            .sorted()
            .toList()
        if (sorted.isEmpty()) return DoubleArray(0)
        val dedup = ArrayList<Double>(sorted.size)
        var last = -1.0
        for (t in sorted) {
            if (last < 0.0 || t - last >= 0.020) {
                dedup.add(t)
                last = t
            }
        }
        return dedup.toDoubleArray()
    }

    /**
     * Fits `y = intercept + slope * x` over `xs[lo..hi]`. Returns `(intercept, slope)` or `null` if degenerate.
     */
    private fun fitOlsLine(
        xs: DoubleArray,
        ys: DoubleArray,
        isRest: BooleanArray,
        lo: Int,
        hi: Int,
        preferActive: Boolean
    ): Pair<Double, Double>? {
        if (lo > hi || lo < 0 || hi >= xs.size) return null

        var count = 0
        var sumX = 0.0
        var sumY = 0.0
        if (preferActive) {
            for (i in lo..hi) {
                if (!isRest[i]) {
                    sumX += xs[i]
                    sumY += ys[i]
                    count++
                }
            }
        }
        val useAll = !preferActive || count < 6
        if (useAll) {
            count = 0
            sumX = 0.0
            sumY = 0.0
            for (i in lo..hi) {
                sumX += xs[i]
                sumY += ys[i]
                count++
            }
        }
        if (count < 2) return null

        val meanX = sumX / count
        val meanY = sumY / count
        var num = 0.0
        var den = 0.0
        for (i in lo..hi) {
            if (useAll || !isRest[i]) {
                val dx = xs[i] - meanX
                num += dx * (ys[i] - meanY)
                den += dx * dx
            }
        }
        if (den <= 1e-9) return null
        val slope = (num / den).coerceIn(0.25, 4.0)
        val intercept = meanY - slope * meanX
        return intercept to slope
    }

    private fun normalizeChromaInPlace(arr: FloatArray, base: Int): Boolean {
        var sq = 0.0
        for (pc in 0 until 12) {
            val v = arr[base + pc]
            if (!v.isFinite()) {
                arr[base + pc] = 0f
            } else {
                sq += v.toDouble() * v.toDouble()
            }
        }
        if (!sq.isFinite() || sq <= 1e-12) return false
        val inv = 1.0 / sqrt(sq)
        for (pc in 0 until 12) {
            val scaled = (arr[base + pc].toDouble() * inv).toFloat()
            arr[base + pc] = if (scaled.isFinite()) scaled else 0f
        }
        return true
    }

    private fun emptyResult(score: ScoreDocument): AlignmentResult {
        val bpms = score.measures.associate { it.number to it.tempoBpm }
        return AlignmentResult(
            alignmentCurve = emptyList(),
            alignmentConfidence = 0f,
            measureLocalBpm = bpms,
            snappedOnsets = emptyList(),
            scoreTimes = DoubleArray(0),
            audioTimes = DoubleArray(0),
            gridTimes = DoubleArray(0)
        )
    }

    companion object {
        const val ONSET_SNAP_WINDOW_SEC = 0.140
        private const val MAX_DP_CELLS = 30_000_000L
        private const val MAX_AUDIO_POOL_FRAMES = 500_000

        private const val INF_COST = 1e9f
        private const val PENALTY_2X = 0.02f
        private const val PENALTY_3X = 0.04f
        private const val THIRD = 1f / 3f
        private const val MIN_BPM_WINDOW_SEC = 2.6

        private const val COST_REST_SILENCE = 0.05f
        private const val COST_REST_SOUND = 0.85f
        private const val COST_ACTIVE_SILENCE = 0.90f

        private const val BP_START: Byte = -1
        private const val STEP_1_1: Byte = 0
        private const val STEP_1_2: Byte = 1
        private const val STEP_2_1: Byte = 2
        private const val STEP_1_3: Byte = 3
        private const val STEP_3_1: Byte = 4
    }
}
