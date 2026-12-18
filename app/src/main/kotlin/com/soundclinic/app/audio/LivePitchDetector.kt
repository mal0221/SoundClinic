package com.soundclinic.app.audio

import com.soundclinic.model.MusicTheoryUtil
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Result of a real-time monophonic pitch detection frame.
 *
 * @property freqHz Detected fundamental frequency in Hz (`65.0..1050.0`).
 * @property nearestMidi Nearest 12-TET MIDI note number (`0..127`).
 * @property centsOffset Signed deviation in cents from [nearestMidi] (`-50.0..+50.0`).
 * @property confidence YIN periodicity confidence in `0f..1f` (`>= 0.72f` when returned).
 */
data class LivePitchReading(
    val freqHz: Double,
    val nearestMidi: Int,
    val centsOffset: Double,
    val confidence: Float
)

/**
 * Pure-Kotlin fast YIN (cumulative mean normalized difference) monophonic pitch detector
 * tuned for vocal rehearsal (`65 Hz..1050 Hz`, approx. C2..C6) with parabolic interpolation
 * for sub-3-cent precision.
 *
 * Reusable across frames with pre-allocated scratch buffers so steady-state detection on a
 * fixed window performs zero heap allocations.
 */
class LivePitchDetector(
    initialWindowSize: Int = WINDOW_SIZE
) {
    private var workBuf = DoubleArray(initialWindowSize.coerceAtLeast(MIN_WINDOW_SIZE))
    private var diffBuf = DoubleArray(workBuf.size / 2 + 2)
    private var cmndBuf = DoubleArray(workBuf.size / 2 + 2)

    /**
     * Detects fundamental pitch from normalized float PCM samples in `[offset, offset + length)`.
     * Returns `null` on silence (`RMS < 0.015f`), unvoiced noise (`confidence < 0.72f`),
     * out-of-range pitches, or non-finite samples.
     */
    fun detect(
        samples: FloatArray,
        sampleRate: Int,
        offset: Int = 0,
        length: Int = samples.size - offset
    ): LivePitchReading? {
        if (sampleRate <= 0 || offset < 0 || length < MIN_WINDOW_SIZE || length > samples.size || offset > samples.size - length) {
            return null
        }
        ensureCapacity(length)
        var sum = 0.0
        for (i in 0 until length) {
            val v = samples[offset + i]
            if (!v.isFinite()) return null
            val d = v.toDouble()
            workBuf[i] = d
            sum += d
        }
        return detectFromWorkBuffer(length, sum, sampleRate)
    }

    /**
     * Detects fundamental pitch from 16-bit signed PCM samples in `[offset, offset + length)`.
     */
    fun detect(
        samples: ShortArray,
        sampleRate: Int,
        offset: Int = 0,
        length: Int = samples.size - offset
    ): LivePitchReading? {
        if (sampleRate <= 0 || offset < 0 || length < MIN_WINDOW_SIZE || length > samples.size || offset > samples.size - length) {
            return null
        }
        ensureCapacity(length)
        var sum = 0.0
        for (i in 0 until length) {
            val d = samples[offset + i].toDouble() * SHORT_TO_UNIT
            workBuf[i] = d
            sum += d
        }
        return detectFromWorkBuffer(length, sum, sampleRate)
    }

    /**
     * Zero-allocation entry point for reading directly from a circular 16-bit PCM ring buffer
     * whose oldest sample begins at [writeIndex].
     */
    fun detectRingBuffer(
        ringBuffer: ShortArray,
        writeIndex: Int,
        sampleRate: Int
    ): LivePitchReading? {
        val length = ringBuffer.size
        if (sampleRate <= 0 || length < MIN_WINDOW_SIZE) return null
        val startIdx = ((writeIndex % length) + length) % length
        ensureCapacity(length)
        var sum = 0.0
        var src = startIdx
        for (i in 0 until length) {
            val d = ringBuffer[src].toDouble() * SHORT_TO_UNIT
            workBuf[i] = d
            sum += d
            src++
            if (src == length) src = 0
        }
        return detectFromWorkBuffer(length, sum, sampleRate)
    }

    private fun ensureCapacity(length: Int) {
        if (workBuf.size < length) {
            workBuf = DoubleArray(length)
        }
        val neededHalf = length / 2 + 2
        if (diffBuf.size < neededHalf) {
            diffBuf = DoubleArray(neededHalf)
            cmndBuf = DoubleArray(neededHalf)
        }
    }

    private fun detectFromWorkBuffer(
        length: Int,
        sampleSum: Double,
        sampleRate: Int
    ): LivePitchReading? {
        // Remove DC offset and check RMS silence gate.
        val mean = sampleSum / length.toDouble()
        var sumSquares = 0.0
        for (i in 0 until length) {
            val centered = workBuf[i] - mean
            workBuf[i] = centered
            sumSquares += centered * centered
        }
        val rms = sqrt(sumSquares / length.toDouble())
        if (!rms.isFinite() || rms < SILENCE_RMS_THRESHOLD.toDouble()) {
            return null
        }

        val integrationLen = length / 2
        val minTau = floor(sampleRate.toDouble() / MAX_FREQ_HZ).toInt().coerceAtLeast(2)
        val rawMaxTau = ceil(sampleRate.toDouble() / MIN_FREQ_HZ).toInt() + 1
        val maxTau = min(rawMaxTau, length - integrationLen - 1)
        if (maxTau <= minTau + 1) return null

        // Step 2 & 3: Difference function d(tau) and cumulative mean normalized difference d'(tau).
        diffBuf[0] = 0.0
        cmndBuf[0] = 1.0
        var runningSum = 0.0
        for (tau in 1..maxTau) {
            var diffSum = 0.0
            var j = 0
            while (j < integrationLen) {
                val delta = workBuf[j] - workBuf[j + tau]
                diffSum += delta * delta
                j++
            }
            diffBuf[tau] = diffSum
            runningSum += diffSum
            cmndBuf[tau] = if (runningSum > 1e-18) {
                diffSum * tau.toDouble() / runningSum
            } else {
                1.0
            }
        }

        // Step 4: First local minimum below the absolute YIN threshold (locks onto fundamental f0).
        val cmndThreshold = 1.0 - MIN_CONFIDENCE.toDouble()
        var bestTau = -1
        var tau = minTau
        while (tau <= maxTau) {
            if (cmndBuf[tau] < cmndThreshold) {
                while (tau + 1 <= maxTau && cmndBuf[tau + 1] < cmndBuf[tau]) {
                    tau++
                }
                bestTau = tau
                break
            }
            tau++
        }
        if (bestTau < 0) return null

        val confidence = (1.0 - cmndBuf[bestTau]).coerceIn(0.0, 1.0).toFloat()
        if (!confidence.isFinite() || confidence < MIN_CONFIDENCE) return null

        // Step 5: Parabolic interpolation on the difference function around bestTau.
        val refinedTau = if (bestTau in 2 until maxTau) {
            val s0 = diffBuf[bestTau - 1]
            val s1 = diffBuf[bestTau]
            val s2 = diffBuf[bestTau + 1]
            val denom = s0 - 2.0 * s1 + s2
            if (denom > 1e-18) {
                val shift = (0.5 * (s0 - s2) / denom).coerceIn(-1.0, 1.0)
                bestTau.toDouble() + shift
            } else {
                bestTau.toDouble()
            }
        } else {
            bestTau.toDouble()
        }

        if (!refinedTau.isFinite() || refinedTau <= 0.0) return null
        val freqHz = sampleRate.toDouble() / refinedTau
        if (!freqHz.isFinite() || freqHz < MIN_FREQ_HZ || freqHz > MAX_FREQ_HZ) return null

        val exactMidi = MusicTheoryUtil.freqHzToMidi(freqHz)
        val nearestMidi = exactMidi.roundToInt().coerceIn(0, 127)
        val centsOffset = (exactMidi - nearestMidi.toDouble()) * 100.0
        if (!centsOffset.isFinite()) return null

        return LivePitchReading(
            freqHz = freqHz,
            nearestMidi = nearestMidi,
            centsOffset = centsOffset,
            confidence = confidence
        )
    }

    companion object {
        const val WINDOW_SIZE: Int = 2048
        const val MIN_WINDOW_SIZE: Int = 256
        const val MIN_FREQ_HZ: Double = 65.0
        const val MAX_FREQ_HZ: Double = 1050.0
        const val SILENCE_RMS_THRESHOLD: Float = 0.015f
        const val MIN_CONFIDENCE: Float = 0.72f
        private const val SHORT_TO_UNIT: Double = 1.0 / 32768.0

        /** Convenience one-shot helper for tests and callers outside hot loops. */
        fun detect(samples: FloatArray, sampleRate: Int): LivePitchReading? =
            LivePitchDetector(samples.size.coerceAtLeast(WINDOW_SIZE)).detect(samples, sampleRate)
    }
}
