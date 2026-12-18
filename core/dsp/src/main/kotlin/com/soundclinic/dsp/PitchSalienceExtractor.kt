package com.soundclinic.dsp

import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.MusicTheoryUtil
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
 * Multi-frame fine-cent pitch salience representation produced by [PitchSalienceExtractor].
 *
 * All arrays are flat row-major for cache locality and compact memory footprint
 * (<= 25 MB for a 300-second track at 40 fps).
 */
class PitchSalienceResult(
    val numFrames: Int,
    val hopSec: Double,
    val salience: FloatArray,
    val directSemitoneEnergy: FloatArray,
    val directPeakOffsetCents: ByteArray,
    val frameRms: FloatArray
) {
    /** Returns the salience value at [frameIdx] and fine-cent bin [centBin] (`0..479`). */
    fun salienceAt(frameIdx: Int, centBin: Int): Float =
        salience[frameIdx * PitchSalienceExtractor.NUM_CENT_BINS + centBin]

    /** Returns direct harmonic-branch energy for [midiPitch] (`36..83`) at [frameIdx]. */
    fun directEnergyAt(frameIdx: Int, midiPitch: Int): Float {
        val semitone = midiPitch - PitchSalienceExtractor.BASE_MIDI
        if (semitone !in 0 until PitchSalienceExtractor.NUM_SEMITONES) return 0f
        return directSemitoneEnergy[frameIdx * PitchSalienceExtractor.NUM_SEMITONES + semitone]
    }

    /**
     * Returns direct fundamental (`h=1`) cent deviation in `-50..+50` for [midiPitch] (`36..83`)
     * at [frameIdx], or `null` if no clear isolated `h=1` spectral peak fell inside `midiPitch +- 50c`.
     */
    fun directCentOffsetAt(frameIdx: Int, midiPitch: Int): Int? {
        val semitone = midiPitch - PitchSalienceExtractor.BASE_MIDI
        if (semitone !in 0 until PitchSalienceExtractor.NUM_SEMITONES) return null
        val v = directPeakOffsetCents[frameIdx * PitchSalienceExtractor.NUM_SEMITONES + semitone]
        return if (v == PitchSalienceExtractor.NO_DIRECT_PEAK) null else v.toInt()
    }
}

/**
 * Extracts 480-bin fine-cent pitch salience (`C2..C6`, 10 cents/bin) and direct fundamental
 * semitone energy summaries from 16 kHz mono PCM using `N = 4096`, `hop = 400` (25 ms, 40 fps).
 *
 * Pipeline per frame:
 * 1. Centered 4096-pt periodic Hann STFT
 * 2. Harmonic-branch [StreamingHpss] (`L_t = 17, L_f = 17`, `55..4180 Hz`)
 * 3. 1/3-octave spectral whitening via prefix sums
 * 4. Log-magnitude parabolic peak interpolation
 * 5. 5-harmonic subharmonic voting (`0.85^(h-1)`) with Gaussian kernel (`sigma = 1.2 bins, +-3 bins`)
 */
class PitchSalienceExtractor {

    private val fft = RealFft(FFT_SIZE)
    private val window = RealFft.periodicHannWindow(FFT_SIZE)

    private val numSpectrumBins = (FFT_SIZE ushr 1) + 1
    private val binHz = SAMPLE_RATE.toDouble() / FFT_SIZE.toDouble()

    private val hpss = StreamingHpss.forPitchBranch(FFT_SIZE, SAMPLE_RATE)
    private val minBin = hpss.minBin
    private val maxBin = hpss.maxBin

    private val whiteLoBin = IntArray(numSpectrumBins)
    private val whiteHiBin = IntArray(numSpectrumBins)
    private val semiBinLo = IntArray(NUM_SEMITONES)
    private val semiBinHi = IntArray(NUM_SEMITONES)

    init {
        val thirdOctaveDown = 0.8908987181403393 // 2^(-1/6)
        val thirdOctaveUp = 1.122462048309373    // 2^(+1/6)
        for (k in minBin..maxBin) {
            val f = k * binHz
            whiteLoBin[k] = floor(f * thirdOctaveDown / binHz).toInt().coerceIn(minBin, maxBin)
            whiteHiBin[k] = ceil(f * thirdOctaveUp / binHz).toInt().coerceIn(minBin, maxBin)
        }

        for (s in 0 until NUM_SEMITONES) {
            val midi = BASE_MIDI + s
            val fCenter = MusicTheoryUtil.midiToFreqHz(midi.toDouble())
            val fLo = MusicTheoryUtil.midiToFreqHz(midi - 0.45)
            val fHi = MusicTheoryUtil.midiToFreqHz(midi + 0.45)
            var lo = (fLo / binHz).roundToInt().coerceIn(minBin, maxBin)
            var hi = (fHi / binHz).roundToInt().coerceIn(minBin, maxBin)
            if (lo > hi) {
                val mid = (fCenter / binHz).roundToInt().coerceIn(minBin, maxBin)
                lo = mid
                hi = mid
            }
            semiBinLo[s] = lo
            semiBinHi[s] = hi
        }
    }

    /**
     * Computes pitch salience and direct fundamental summaries for [audio].
     * Resamples transparently if [audio.sampleRate] differs from 16 kHz.
     */
    fun extract(audio: AudioBuffer): PitchSalienceResult = extractInternal(audio, parallel = true)

    internal fun extractInternal(audio: AudioBuffer, parallel: Boolean): PitchSalienceResult {
        val audio16k = if (audio.sampleRate == SAMPLE_RATE) {
            audio
        } else {
            AudioResampler.toMono16kHz(audio.samples, audio.sampleRate, 1, audio.sourceFileName)
        }

        val samples = audio16k.samples
        if (samples.isEmpty()) {
            return PitchSalienceResult(
                numFrames = 0,
                hopSec = HOP_SEC,
                salience = FloatArray(0),
                directSemitoneEnergy = FloatArray(0),
                directPeakOffsetCents = ByteArray(0),
                frameRms = FloatArray(0)
            )
        }

        val numFrames = (samples.size + HOP_SIZE - 1) / HOP_SIZE
        val salience = FloatArray(numFrames * NUM_CENT_BINS)
        val directEnergy = FloatArray(numFrames * NUM_SEMITONES)
        val directPeakOffsets = ByteArray(numFrames * NUM_SEMITONES) { NO_DIRECT_PEAK }
        val frameRms = FloatArray(numFrames)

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
                workerFft = fft,
                workerHpss = hpss,
                outSalience = salience,
                outDirectEnergy = directEnergy,
                outDirectOffsets = directPeakOffsets,
                outFrameRms = frameRms
            )
        } else {
            val tasks = ArrayList<ForkJoinTask<*>>(maxWorkers)
            for (w in 0 until maxWorkers) {
                val emitStart = ((w.toLong() * numFrames) / maxWorkers).toInt()
                val emitEnd = (((w + 1).toLong() * numFrames) / maxWorkers).toInt()
                tasks.add(
                    ForkJoinTask.adapt {
                        val workerFft = if (w == 0) fft else RealFft(FFT_SIZE)
                        val workerHpss = if (w == 0) hpss else StreamingHpss.forPitchBranch(FFT_SIZE, SAMPLE_RATE)
                        extractChunk(
                            samples = samples,
                            numFrames = numFrames,
                            emitStart = emitStart,
                            emitEnd = emitEnd,
                            workerFft = workerFft,
                            workerHpss = workerHpss,
                            outSalience = salience,
                            outDirectEnergy = directEnergy,
                            outDirectOffsets = directPeakOffsets,
                            outFrameRms = frameRms
                        )
                    }
                )
            }
            ForkJoinTask.invokeAll(tasks)
        }

        return PitchSalienceResult(
            numFrames = numFrames,
            hopSec = HOP_SEC,
            salience = salience,
            directSemitoneEnergy = directEnergy,
            directPeakOffsetCents = directPeakOffsets,
            frameRms = frameRms
        )
    }

    private fun extractChunk(
        samples: FloatArray,
        numFrames: Int,
        emitStart: Int,
        emitEnd: Int,
        workerFft: RealFft,
        workerHpss: StreamingHpss,
        outSalience: FloatArray,
        outDirectEnergy: FloatArray,
        outDirectOffsets: ByteArray,
        outFrameRms: FloatArray
    ) {
        workerHpss.reset()
        val rawMag = FloatArray(numSpectrumBins)
        val harmMag = FloatArray(numSpectrumBins)
        val whitened = FloatArray(numSpectrumBins)
        val prefixSum = DoubleArray(numSpectrumBins + 1)
        val bestDirectAmp = FloatArray(NUM_SEMITONES)

        val halfT = workerHpss.temporalKernel / 2
        val pushStart = (emitStart - halfT).coerceAtLeast(0)
        val pushEnd = (emitEnd - 1 + halfT).coerceAtMost(numFrames - 1)
        val halfFft = FFT_SIZE ushr 1
        val halfHop = HOP_SIZE ushr 1

        var emittedGlobal = pushStart
        for (t in pushStart..pushEnd) {
            val center = t * HOP_SIZE
            if (t in emitStart until emitEnd) {
                outFrameRms[t] = computeLocalRms(samples, center - halfHop, center + halfHop)
            }

            workerFft.magnitudeSpectrumFromPcm(samples, center - halfFft, window, rawMag)
            val needEmit = emittedGlobal in emitStart until emitEnd
            if (workerHpss.pushFrame(rawMag, outHarm = if (needEmit) harmMag else null, outPerc = null)) {
                if (needEmit) {
                    processHarmonicFrame(
                        harmMag = harmMag,
                        whitened = whitened,
                        prefixSum = prefixSum,
                        bestDirectAmp = bestDirectAmp,
                        frameIdx = emittedGlobal,
                        outSalience = outSalience,
                        outDirectEnergy = outDirectEnergy,
                        outDirectOffsets = outDirectOffsets
                    )
                }
                emittedGlobal++
            }
        }

        while (emittedGlobal < emitEnd) {
            val needEmit = emittedGlobal >= emitStart
            if (!workerHpss.flushNext(outHarm = if (needEmit) harmMag else null, outPerc = null)) {
                break
            }
            if (needEmit) {
                processHarmonicFrame(
                    harmMag = harmMag,
                    whitened = whitened,
                    prefixSum = prefixSum,
                    bestDirectAmp = bestDirectAmp,
                    frameIdx = emittedGlobal,
                    outSalience = outSalience,
                    outDirectEnergy = outDirectEnergy,
                    outDirectOffsets = outDirectOffsets
                )
            }
            emittedGlobal++
        }
    }

    private fun processHarmonicFrame(
        harmMag: FloatArray,
        whitened: FloatArray,
        prefixSum: DoubleArray,
        bestDirectAmp: FloatArray,
        frameIdx: Int,
        outSalience: FloatArray,
        outDirectEnergy: FloatArray,
        outDirectOffsets: ByteArray
    ) {
        var maxHarm = 0f
        prefixSum[minBin] = 0.0
        for (k in minBin..maxBin) {
            val v = harmMag[k]
            if (v > maxHarm) maxHarm = v
            prefixSum[k + 1] = prefixSum[k] + v.toDouble()
        }

        if (maxHarm <= 1e-8f) {
            return
        }

        // 1. Direct fundamental energy summary across MIDI 36..83
        val directBase = frameIdx * NUM_SEMITONES
        bestDirectAmp.fill(0f)
        for (s in 0 until NUM_SEMITONES) {
            var bandMax = 0f
            val lo = semiBinLo[s]
            val hi = semiBinHi[s]
            for (b in lo..hi) {
                val m = harmMag[b]
                if (m > bandMax) bandMax = m
            }
            outDirectEnergy[directBase + s] = bandMax
        }

        // 2. 1/3-octave spectral whitening with noise-floor guard
        val noiseFloor = maxHarm.toDouble() * 0.015
        for (k in minBin..maxBin) {
            val lo = whiteLoBin[k]
            val hi = whiteHiBin[k]
            val count = (hi - lo + 1).toDouble()
            val localMean = (prefixSum[hi + 1] - prefixSum[lo]) / count
            whitened[k] = (harmMag[k].toDouble() / (localMean + noiseFloor)).toFloat()
        }

        // 3. Log-magnitude parabolic peak interpolation + 5-harmonic subharmonic voting
        val peakGate = maxHarm * 0.008f
        val directGate = maxHarm * 0.04f
        val salBase = frameIdx * NUM_CENT_BINS

        for (k in (minBin + 1) until maxBin) {
            val w0 = whitened[k]
            if (w0 <= whitened[k - 1] || w0 < whitened[k + 1] || harmMag[k] <= peakGate) {
                continue
            }

            val logM = ln(max(whitened[k - 1].toDouble(), 1e-9))
            val log0 = ln(max(w0.toDouble(), 1e-9))
            val logP = ln(max(whitened[k + 1].toDouble(), 1e-9))
            val denom = logM - 2.0 * log0 + logP
            val delta = if (denom < -1e-12) {
                (0.5 * (logM - logP) / denom).coerceIn(-0.5, 0.5)
            } else {
                0.0
            }

            val fPeak = (k + delta) * binHz
            val aPeak = w0.toDouble()

            if (harmMag[k] >= directGate && fPeak in C2_MIN_PEAK_HZ..B5_MAX_PEAK_HZ) {
                val midiFloat = MusicTheoryUtil.freqHzToMidi(fPeak)
                val nearestSemi = midiFloat.roundToInt() - BASE_MIDI
                if (nearestSemi in 0 until NUM_SEMITONES && harmMag[k] > bestDirectAmp[nearestSemi]) {
                    val centsOff = ((midiFloat - (BASE_MIDI + nearestSemi)) * 100.0).roundToInt()
                        .coerceIn(-50, 50)
                    bestDirectAmp[nearestSemi] = harmMag[k]
                    outDirectOffsets[directBase + nearestSemi] = centsOff.toByte()
                }
            }

            val peakBaseBinFloat = CENTS_PER_OCTAVE_BINS * log2(fPeak / C2_FREQ_HZ)
            for (h in 0 until HARMONIC_COUNT) {
                val fCand = fPeak * INV_HARMONIC[h]
                if (fCand < MIN_CAND_HZ || fCand > MAX_CAND_HZ) continue

                val binFloat = peakBaseBinFloat - HARMONIC_BIN_SHIFTS[h]
                val centerBin = binFloat.roundToInt()
                val bStart = (centerBin - GAUSS_RADIUS_BINS).coerceAtLeast(0)
                val bEnd = (centerBin + GAUSS_RADIUS_BINS).coerceAtMost(NUM_CENT_BINS - 1)
                if (bStart > bEnd) continue

                val voteAmp = aPeak * HARMONIC_WEIGHTS[h]
                val frac = binFloat - centerBin.toDouble()
                val e0 = exp(INV_TWO_SIGMA_SQ * frac * frac)
                val stepRatio = exp(-2.0 * INV_TWO_SIGMA_SQ * frac)
                val invStepRatio = 1.0 / stepRatio
                var powR = when (bStart - centerBin) {
                    -3 -> invStepRatio * invStepRatio * invStepRatio
                    -2 -> invStepRatio * invStepRatio
                    -1 -> invStepRatio
                    0 -> 1.0
                    1 -> stepRatio
                    2 -> stepRatio * stepRatio
                    else -> stepRatio * stepRatio * stepRatio
                }
                val baseWeight = voteAmp * e0
                for (b in bStart..bEnd) {
                    val mIdx = b - centerBin + GAUSS_RADIUS_BINS
                    outSalience[salBase + b] += (baseWeight * GAUSS_M_EXP[mIdx] * powR).toFloat()
                    powR *= stepRatio
                }
            }
        }
    }

    private fun computeLocalRms(samples: FloatArray, start: Int, end: Int): Float {
        val lo = start.coerceAtLeast(0)
        val hi = end.coerceAtMost(samples.size)
        if (lo >= hi) return 0f
        var sumSq = 0.0
        for (i in lo until hi) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / (hi - lo).toDouble()).toFloat()
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val FFT_SIZE = 4096
        const val HOP_SIZE = 400
        const val HOP_SEC = HOP_SIZE.toDouble() / SAMPLE_RATE.toDouble() // 0.025 s (40 fps)

        const val BASE_MIDI = 36
        const val NUM_SEMITONES = 48
        const val BINS_PER_SEMITONE = 10
        const val NUM_CENT_BINS = NUM_SEMITONES * BINS_PER_SEMITONE // 480 bins (10 cents/bin)

        const val GAUSS_SIGMA_BINS = 1.2
        const val GAUSS_RADIUS_BINS = 3
        const val HARMONIC_COUNT = 5
        const val HARMONIC_DECAY = 0.85

        val C2_FREQ_HZ: Double = MusicTheoryUtil.midiToFreqHz(BASE_MIDI.toDouble()) // 65.40639 Hz
        const val NO_DIRECT_PEAK: Byte = Byte.MIN_VALUE
        private val C2_MIN_PEAK_HZ: Double = MusicTheoryUtil.midiToFreqHz(BASE_MIDI - 0.5)
        private val B5_MAX_PEAK_HZ: Double = MusicTheoryUtil.midiToFreqHz(BASE_MIDI + NUM_SEMITONES - 0.5)
        private const val CENTS_PER_OCTAVE_BINS = 120.0
        private const val MIN_CAND_HZ = 62.0
        private const val MIN_PARALLEL_FRAMES = 400
        private const val MIN_CHUNK_FRAMES = 128
        private const val MAX_PARALLEL_WORKERS = 8
        private const val MAX_CAND_HZ = 1085.0
        private const val INV_TWO_SIGMA_SQ = -0.5 / (GAUSS_SIGMA_BINS * GAUSS_SIGMA_BINS)

        private val HARMONIC_WEIGHTS = DoubleArray(HARMONIC_COUNT) { idx ->
            var w = 1.0
            repeat(idx) { w *= HARMONIC_DECAY }
            w
        }
        private val INV_HARMONIC = DoubleArray(HARMONIC_COUNT) { idx -> 1.0 / (idx + 1).toDouble() }
        private val HARMONIC_BIN_SHIFTS = DoubleArray(HARMONIC_COUNT) { idx ->
            CENTS_PER_OCTAVE_BINS * log2((idx + 1).toDouble())
        }
        private val GAUSS_M_EXP = DoubleArray(2 * GAUSS_RADIUS_BINS + 1) { idx ->
            val m = idx - GAUSS_RADIUS_BINS
            exp(INV_TWO_SIGMA_SQ * m * m)
        }

        /**
         * Estimates the dominant fine-cent pitch peak in Hz inside `[minMidi..maxMidi]` for a single frame.
         * Returns `null` if frame salience is negligible.
         */
        fun estimateDominantPitchHz(
            result: PitchSalienceResult,
            frameIdx: Int,
            minMidi: Int = BASE_MIDI,
            maxMidi: Int = BASE_MIDI + NUM_SEMITONES - 1
        ): Double? {
            if (frameIdx !in 0 until result.numFrames) return null
            val base = frameIdx * NUM_CENT_BINS
            val bLo = ((minMidi - BASE_MIDI) * BINS_PER_SEMITONE).coerceIn(0, NUM_CENT_BINS - 1)
            val bHi = ((maxMidi - BASE_MIDI) * BINS_PER_SEMITONE).coerceIn(0, NUM_CENT_BINS - 1)
            var bestBin = -1
            var bestVal = 0f
            for (b in bLo..bHi) {
                val v = result.salience[base + b]
                if (v > bestVal) {
                    bestVal = v
                    bestBin = b
                }
            }
            if (bestBin < 0 || bestVal <= 1e-6f) return null

            val refinedBin = if (bestBin in 1 until (NUM_CENT_BINS - 1)) {
                val sM = result.salience[base + bestBin - 1].toDouble()
                val s0 = bestVal.toDouble()
                val sP = result.salience[base + bestBin + 1].toDouble()
                val denom = sM - 2.0 * s0 + sP
                val delta = if (denom < -1e-12) (0.5 * (sM - sP) / denom).coerceIn(-0.5, 0.5) else 0.0
                bestBin + delta
            } else {
                bestBin.toDouble()
            }
            val midi = BASE_MIDI + refinedBin / BINS_PER_SEMITONE.toDouble()
            return MusicTheoryUtil.midiToFreqHz(midi)
        }
    }
}
