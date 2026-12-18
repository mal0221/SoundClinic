package com.soundclinic.dsp

import com.soundclinic.model.AudioBuffer
import java.util.concurrent.ForkJoinTask
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * High-resolution onset detection output produced by [PercussiveOnsetDetector].
 */
class OnsetDetectionResult(
    val numFrames: Int,
    val hopSec: Double,
    val odf: FloatArray,
    val onsetTimesSec: DoubleArray
)

/**
 * Detects percussive/consonant/note-attack onsets at 10 ms resolution (`N = 1024, hop = 160`, 100 fps)
 * using onset-branch [StreamingHpss] (`L_t = 9, L_f = 9`, `125..8000 Hz`) and **SuperFlux**
 * maximum-filtered spectral flux (`ln(1 + 10 * mag) - max_{[k-1, k, k+1]} prev`) to suppress vocal vibrato.
 *
 * Also provides an Ellis-style dynamic programming beat tracker ([trackBeats]) for audio-only mode.
 */
class PercussiveOnsetDetector {

    private val fft = RealFft(FFT_SIZE)
    private val window = RealFft.periodicHannWindow(FFT_SIZE)
    private val windowSumInv = (1.0 / window.sum()).toFloat()

    private val numSpectrumBins = (FFT_SIZE ushr 1) + 1
    private val hpss = StreamingHpss.forOnsetBranch(FFT_SIZE, SAMPLE_RATE)
    private val minBin = hpss.minBin
    private val maxBin = hpss.maxBin

    /**
     * Extracts the 10 ms SuperFlux onset detection function (`odf`) and adaptive-threshold onset peaks.
     */
    fun extract(audio: AudioBuffer): OnsetDetectionResult = extractInternal(audio, parallel = true)

    internal fun extractInternal(audio: AudioBuffer, parallel: Boolean): OnsetDetectionResult {
        val audio16k = if (audio.sampleRate == SAMPLE_RATE) {
            audio
        } else {
            AudioResampler.toMono16kHz(audio.samples, audio.sampleRate, 1, audio.sourceFileName)
        }

        val samples = audio16k.samples
        if (samples.isEmpty()) {
            return OnsetDetectionResult(0, HOP_SEC, FloatArray(0), DoubleArray(0))
        }

        val gain = computeAutoGain(samples)
        val numFrames = (samples.size + HOP_SIZE - 1) / HOP_SIZE
        val odf = FloatArray(numFrames)

        if (gain == 0f) {
            return OnsetDetectionResult(numFrames, HOP_SEC, odf, DoubleArray(0))
        }

        val scale = windowSumInv * gain
        val cpus = Runtime.getRuntime().availableProcessors()
        val maxWorkers = if (parallel && cpus >= 2 && numFrames >= MIN_PARALLEL_FRAMES) {
            min(cpus, min(MAX_PARALLEL_WORKERS, numFrames / MIN_CHUNK_FRAMES))
        } else {
            1
        }

        if (maxWorkers <= 1) {
            extractChunk(
                samples = samples,
                numFrames = numFrames,
                emitStart = 0,
                emitEnd = numFrames,
                scale = scale,
                workerFft = fft,
                workerHpss = hpss,
                outOdf = odf
            )
        } else {
            val tasks = ArrayList<ForkJoinTask<*>>(maxWorkers)
            for (w in 0 until maxWorkers) {
                val emitStart = ((w.toLong() * numFrames) / maxWorkers).toInt()
                val emitEnd = (((w + 1).toLong() * numFrames) / maxWorkers).toInt()
                tasks.add(
                    ForkJoinTask.adapt {
                        val workerFft = if (w == 0) fft else RealFft(FFT_SIZE)
                        val workerHpss = if (w == 0) hpss else StreamingHpss.forOnsetBranch(FFT_SIZE, SAMPLE_RATE)
                        extractChunk(
                            samples = samples,
                            numFrames = numFrames,
                            emitStart = emitStart,
                            emitEnd = emitEnd,
                            scale = scale,
                            workerFft = workerFft,
                            workerHpss = workerHpss,
                            outOdf = odf
                        )
                    }
                )
            }
            ForkJoinTask.invokeAll(tasks)
        }

        val onsetTimes = detectPeaks(odf, HOP_SEC)
        return OnsetDetectionResult(
            numFrames = numFrames,
            hopSec = HOP_SEC,
            odf = odf,
            onsetTimesSec = onsetTimes
        )
    }

    private fun extractChunk(
        samples: FloatArray,
        numFrames: Int,
        emitStart: Int,
        emitEnd: Int,
        scale: Float,
        workerFft: RealFft,
        workerHpss: StreamingHpss,
        outOdf: FloatArray
    ) {
        workerHpss.reset()
        val rawMag = FloatArray(numSpectrumBins)
        val percMag = FloatArray(numSpectrumBins)
        val prevLogMag = FloatArray(numSpectrumBins)
        val currLogMag = FloatArray(numSpectrumBins)

        // Store normalized rawMag alongside HPSS latency (halfT = 4) so harmonic note entrances
        // from silence are preserved while vibrato/sustained tones are suppressed by SuperFlux & HPSS.
        val halfT = workerHpss.temporalKernel / 2
        val rawRingSize = halfT + 1
        val rawMagRing = Array(rawRingSize) { FloatArray(numSpectrumBins) }
        var ringWrite = 0
        var ringRead = 0
        var hasPrev = false

        val firstNeededLogFrame = if (emitStart > 0) emitStart - 1 else 0
        val pushStart = (firstNeededLogFrame - halfT).coerceAtLeast(0)
        val pushEnd = (emitEnd - 1 + halfT).coerceAtMost(numFrames - 1)
        val halfFft = FFT_SIZE ushr 1
        var emittedGlobal = pushStart

        for (t in pushStart..pushEnd) {
            workerFft.magnitudeSpectrumFromPcm(samples, t * HOP_SIZE - halfFft, window, rawMag)
            System.arraycopy(rawMag, 0, rawMagRing[ringWrite], 0, numSpectrumBins)
            ringWrite = (ringWrite + 1) % rawRingSize

            val needLogFrame = emittedGlobal in firstNeededLogFrame until emitEnd
            if (workerHpss.pushFrame(rawMag, outHarm = null, outPerc = if (needLogFrame) percMag else null)) {
                val alignedRaw = rawMagRing[ringRead]
                ringRead = (ringRead + 1) % rawRingSize
                if (needLogFrame) {
                    val odfVal = computeSuperFluxFrame(
                        rawMag = alignedRaw,
                        percMag = percMag,
                        scale = scale,
                        prevLogMag = prevLogMag,
                        currLogMag = currLogMag,
                        hasPrev = hasPrev
                    )
                    if (emittedGlobal >= emitStart) {
                        outOdf[emittedGlobal] = odfVal
                    }
                    System.arraycopy(currLogMag, minBin, prevLogMag, minBin, maxBin - minBin + 1)
                    hasPrev = true
                }
                emittedGlobal++
            }
        }

        while (emittedGlobal < emitEnd) {
            val needLogFrame = emittedGlobal >= firstNeededLogFrame
            if (!workerHpss.flushNext(outHarm = null, outPerc = if (needLogFrame) percMag else null)) {
                break
            }
            val alignedRaw = rawMagRing[ringRead]
            ringRead = (ringRead + 1) % rawRingSize
            if (needLogFrame) {
                val odfVal = computeSuperFluxFrame(
                    rawMag = alignedRaw,
                    percMag = percMag,
                    scale = scale,
                    prevLogMag = prevLogMag,
                    currLogMag = currLogMag,
                    hasPrev = hasPrev
                )
                if (emittedGlobal >= emitStart) {
                    outOdf[emittedGlobal] = odfVal
                }
                System.arraycopy(currLogMag, minBin, prevLogMag, minBin, maxBin - minBin + 1)
                hasPrev = true
            }
            emittedGlobal++
        }
    }

    private fun computeSuperFluxFrame(
        rawMag: FloatArray,
        percMag: FloatArray,
        scale: Float,
        prevLogMag: FloatArray,
        currLogMag: FloatArray,
        hasPrev: Boolean
    ): Float {
        val scaleD = scale.toDouble()
        for (k in minBin..maxBin) {
            val blended = 0.5 * (rawMag[k].toDouble() + percMag[k].toDouble()) * scaleD
            val logVal = if (blended.isFinite() && blended > 0.0) ln(1.0 + 10.0 * blended).toFloat() else 0f
            currLogMag[k] = if (logVal.isFinite()) logVal else 0f
        }
        if (!hasPrev) return 0f

        var flux = 0f
        for (k in minBin..maxBin) {
            var prevMax = prevLogMag[k]
            if (k > minBin && prevLogMag[k - 1] > prevMax) prevMax = prevLogMag[k - 1]
            if (k < maxBin && prevLogMag[k + 1] > prevMax) prevMax = prevLogMag[k + 1]
            val diff = currLogMag[k] - prevMax
            if (diff > 0f) {
                flux += diff
            }
        }
        return flux
    }

    private fun computeAutoGain(samples: FloatArray): Float {
        // Measure max RMS over 25ms windows so a single transient spike doesn't bury quiet singing
        val win = 400
        var peakRms = 0.0
        var i = 0
        while (i < samples.size) {
            val end = (i + win).coerceAtMost(samples.size)
            var sumSq = 0.0
            for (j in i until end) {
                val s = samples[j].toDouble()
                sumSq += s * s
            }
            val rms = sqrt(sumSq / (end - i).toDouble())
            if (rms > peakRms) peakRms = rms
            i += win
        }
        if (peakRms < 1e-4) return 0f
        return (0.25 / peakRms).toFloat().coerceIn(0.5f, 20.0f)
    }

    /**
     * Adaptive-threshold onset peak picker returning sub-frame refined onset timestamps in seconds.
     */
    fun detectPeaks(odf: FloatArray, hopSec: Double = HOP_SEC): DoubleArray {
        val n = odf.size
        if (n < 3) return DoubleArray(0)

        var globalMax = 0f
        for (v in odf) {
            if (v > globalMax) globalMax = v
        }
        if (globalMax <= MIN_ABS_PEAK) return DoubleArray(0)

        val winRadius = 12 // +-120ms local context
        val minGapFrames = 5 // 50ms minimum IOI
        val scratch = FloatArray(winRadius * 2 + 1)
        val peaks = ArrayList<Double>(n / 20 + 8)
        var lastPeakIdx = -minGapFrames

        val globalFloor = max(MIN_ABS_PEAK, globalMax * 0.08f)

        for (i in 1 until (n - 1)) {
            val val0 = odf[i]
            if (val0 < odf[i - 1] || val0 <= odf[i + 1]) continue
            if (val0 < globalFloor) continue

            // Check strict local prominence within +-2 frames (+-20ms)
            val pLo = (i - 2).coerceAtLeast(0)
            val pHi = (i + 2).coerceAtMost(n - 1)
            var isLocalMax = true
            for (j in pLo..pHi) {
                if (j != i && odf[j] > val0) {
                    isLocalMax = false
                    break
                }
            }
            if (!isLocalMax) continue

            val wLo = (i - winRadius).coerceAtLeast(0)
            val wHi = (i + winRadius).coerceAtMost(n - 1)
            val count = wHi - wLo + 1
            var sum = 0f
            for (j in 0 until count) {
                val v = odf[wLo + j]
                scratch[j] = v
                sum += v
            }
            val localMean = sum / count.toFloat()
            val localMed = StreamingHpss.medianInPlace(scratch, count)
            val threshold = localMed + localMean * 0.55f + globalFloor

            if (val0 >= threshold && (i - lastPeakIdx) >= minGapFrames) {
                val refinedIdx = parabolicPeakOffset(odf, i)
                peaks.add(refinedIdx * hopSec)
                lastPeakIdx = i
            }
        }

        return peaks.toDoubleArray()
    }

    /**
     * Ellis-style Dynamic Programming Beat Tracker for audio-only mode.
     *
     * Estimates the dominant inter-beat period via tempo-prior-weighted autocorrelation of [odf],
     * then finds the globally optimal beat sequence under a log-period Gaussian transition penalty.
     */
    fun trackBeats(
        odf: FloatArray,
        hopSec: Double = HOP_SEC,
        bpmHint: Double? = null
    ): DoubleArray {
        val tLen = odf.size
        if (tLen < 20 || hopSec <= 0.0) return DoubleArray(0)

        var maxVal = 0f
        var mean = 0.0
        for (v in odf) {
            if (v > maxVal) maxVal = v
            mean += v.toDouble()
        }
        if (maxVal <= MIN_ABS_PEAK) return DoubleArray(0)
        mean /= tLen.toDouble()

        val clampedHint = bpmHint?.takeIf { it.isFinite() && it > 0.0 }?.coerceIn(40.0, 240.0)
        val centerBpm = clampedHint ?: 110.0
        val sigmaOct = if (clampedHint != null) 0.25 else 0.90

        val minBpm = if (clampedHint != null) (clampedHint * 0.65).coerceAtLeast(40.0) else 45.0
        val maxBpm = if (clampedHint != null) (clampedHint * 1.45).coerceAtMost(240.0) else 210.0
        val tauMin = floor(60.0 / (maxBpm * hopSec)).toInt().coerceAtLeast(8)
        val tauMax = ceil(60.0 / (minBpm * hopSec)).toInt().coerceAtMost(tLen - 2)
        if (tauMin > tauMax) return DoubleArray(0)

        var bestTau = (60.0 / (centerBpm * hopSec)).roundToInt().coerceIn(tauMin, tauMax)
        var bestAcfScore = 0.0
        for (tau in tauMin..tauMax) {
            val count = tLen - tau
            var corr = 0.0
            for (i in 0 until count) {
                corr += (odf[i] - mean) * (odf[i + tau] - mean)
            }
            corr /= count.toDouble()
            if (corr <= 0.0) continue

            val bpm = 60.0 / (tau * hopSec)
            val octDiff = log2(bpm / centerBpm) / sigmaOct
            val prior = exp(-0.5 * octDiff * octDiff)
            val weighted = corr * prior
            if (weighted > bestAcfScore) {
                bestAcfScore = weighted
                bestTau = tau
            }
        }

        // Smooth ODF gently with [0.25, 0.5, 0.25] and normalize by std for stable DP scaling
        val normOdf = FloatArray(tLen)
        var sqSum = 0.0
        for (t in 0 until tLen) {
            val left = if (t > 0) odf[t - 1] else odf[t]
            val right = if (t + 1 < tLen) odf[t + 1] else odf[t]
            val sm = 0.25f * left + 0.5f * odf[t] + 0.25f * right
            normOdf[t] = sm
            sqSum += sm.toDouble() * sm.toDouble()
        }
        val rms = sqrt(sqSum / tLen.toDouble()).toFloat().coerceAtLeast(1e-4f)
        for (t in 0 until tLen) {
            normOdf[t] /= rms
        }

        val minLag = (0.5 * bestTau).roundToInt().coerceAtLeast(1)
        val maxLag = (2.0 * bestTau).roundToInt().coerceAtMost(tLen - 1)
        val alpha = 180.0
        val logTau0 = ln(bestTau.toDouble())

        val dp = DoubleArray(tLen)
        val back = IntArray(tLen) { -1 }

        for (t in 0 until tLen) {
            val local = normOdf[t].toDouble()
            var bestScore = local
            var bestPrev = -1
            if (t >= minLag) {
                val pStart = (t - maxLag).coerceAtLeast(0)
                val pEnd = t - minLag
                for (p in pStart..pEnd) {
                    val err = ln((t - p).toDouble()) - logTau0
                    val cand = dp[p] - alpha * err * err + local
                    if (cand > bestScore) {
                        bestScore = cand
                        bestPrev = p
                    }
                }
            }
            dp[t] = bestScore
            back[t] = bestPrev
        }

        val tailStart = (tLen - maxLag).coerceAtLeast(0)
        var bestEnd = tailStart
        var bestEndScore = dp[tailStart]
        for (t in (tailStart + 1) until tLen) {
            if (dp[t] > bestEndScore) {
                bestEndScore = dp[t]
                bestEnd = t
            }
        }

        val reversedIndices = ArrayList<Int>(tLen / bestTau + 4)
        var cur = bestEnd
        while (cur >= 0) {
            reversedIndices.add(cur)
            cur = back[cur]
        }

        val beatTimes = DoubleArray(reversedIndices.size)
        for (i in reversedIndices.indices) {
            val idx = reversedIndices[reversedIndices.size - 1 - i]
            beatTimes[i] = idx * hopSec
        }
        return beatTimes
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val FFT_SIZE = 1024
        const val HOP_SIZE = 160
        const val HOP_SEC = HOP_SIZE.toDouble() / SAMPLE_RATE.toDouble() // 0.010 s (100 fps)

        private const val MIN_ABS_PEAK = 0.45f
        private const val MIN_PARALLEL_FRAMES = 800
        private const val MIN_CHUNK_FRAMES = 256
        private const val MAX_PARALLEL_WORKERS = 4

        /** Refines integer peak index using 3-point parabolic interpolation. */
        internal fun parabolicPeakOffset(arr: FloatArray, idx: Int): Double {
            if (idx <= 0 || idx >= arr.size - 1) return idx.toDouble()
            val yM = arr[idx - 1].toDouble()
            val y0 = arr[idx].toDouble()
            val yP = arr[idx + 1].toDouble()
            val denom = yM - 2.0 * y0 + yP
            val delta = if (denom < -1e-12) (0.5 * (yM - yP) / denom).coerceIn(-0.5, 0.5) else 0.0
            return idx + delta
        }
    }
}
