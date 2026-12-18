package com.soundclinic.dsp

import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.MusicTheoryUtil
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Deterministic mono downmixer and resampler targeting 16 kHz floating-point PCM.
 *
 * Uses a 31-tap Hann-windowed Sinc FIR anti-aliasing low-pass filter (`fc = 7200 Hz`)
 * when downsampling, a zero-interpolation 3:1 decimation fast path for 48 kHz sources,
 * and linear resampling for arbitrary sample rates (`8000..96000 Hz`).
 */
object AudioResampler {

    const val TARGET_SAMPLE_RATE = 16000
    const val LOWPASS_CUTOFF_HZ = 7200.0
    const val FIR_TAP_COUNT = 31

    private const val FIR_HALF = FIR_TAP_COUNT / 2
    private val KERNEL_48K: FloatArray = buildLowpassKernel(48000)

    /**
     * Converts interleaved multi-channel PCM into a sanitized 16 kHz mono [AudioBuffer].
     * Non-finite input samples (`NaN`, `Infinity`) are replaced with `0f`.
     */
    fun toMono16kHz(
        pcm: FloatArray,
        sourceSampleRate: Int,
        channels: Int,
        sourceFileName: String = ""
    ): AudioBuffer {
        require(sourceSampleRate > 0) { "sourceSampleRate must be > 0, was $sourceSampleRate" }
        require(channels >= 1) { "channels must be >= 1, was $channels" }

        val normalizedName = MusicTheoryUtil.normalizeFileName(sourceFileName)
        val frameCount = pcm.size / channels
        if (frameCount == 0) {
            return AudioBuffer(FloatArray(0), TARGET_SAMPLE_RATE, normalizedName)
        }

        val mono = downmixAndSanitize(pcm, frameCount, channels)
        if (sourceSampleRate == TARGET_SAMPLE_RATE) {
            return AudioBuffer(mono, TARGET_SAMPLE_RATE, normalizedName)
        }

        val outLen = ((frameCount.toDouble() * TARGET_SAMPLE_RATE) / sourceSampleRate)
            .roundToInt()
            .coerceAtLeast(1)

        val resampled = when {
            sourceSampleRate == 48000 -> decimate48kTo16k(mono, frameCount, outLen)
            sourceSampleRate > TARGET_SAMPLE_RATE -> {
                val kernel = buildLowpassKernel(sourceSampleRate)
                val filtered = applyCenteredFir(mono, kernel)
                linearResample(filtered, sourceSampleRate, outLen)
            }
            else -> linearResample(mono, sourceSampleRate, outLen)
        }

        return AudioBuffer(resampled, TARGET_SAMPLE_RATE, normalizedName)
    }

    private fun downmixAndSanitize(pcm: FloatArray, frameCount: Int, channels: Int): FloatArray {
        val mono = FloatArray(frameCount)
        if (channels == 1) {
            for (i in 0 until frameCount) {
                val s = pcm[i]
                mono[i] = if (s.isFinite()) s else 0f
            }
        } else {
            val invChannels = 1.0 / channels.toDouble()
            var idx = 0
            for (i in 0 until frameCount) {
                var sum = 0.0
                for (c in 0 until channels) {
                    val s = pcm[idx++]
                    if (s.isFinite()) {
                        sum += s.toDouble()
                    }
                }
                mono[i] = toFiniteFloat(sum * invChannels)
            }
        }
        return mono
    }

    private fun decimate48kTo16k(mono: FloatArray, frameCount: Int, outLen: Int): FloatArray {
        val out = FloatArray(outLen)
        val kernel = KERNEL_48K
        for (outIdx in 0 until outLen) {
            val center = outIdx * 3
            if (center >= frameCount) break
            var acc = 0.0
            if (center >= FIR_HALF && center + FIR_HALF < frameCount) {
                val base = center - FIR_HALF
                for (k in 0 until FIR_TAP_COUNT) {
                    acc += kernel[k].toDouble() * mono[base + k].toDouble()
                }
            } else {
                val start = center - FIR_HALF
                for (k in 0 until FIR_TAP_COUNT) {
                    val src = start + k
                    if (src in 0 until frameCount) {
                        acc += kernel[k].toDouble() * mono[src].toDouble()
                    }
                }
            }
            out[outIdx] = toFiniteFloat(acc)
        }
        return out
    }

    private fun applyCenteredFir(mono: FloatArray, kernel: FloatArray): FloatArray {
        val n = mono.size
        val out = FloatArray(n)
        val interiorStart = FIR_HALF.coerceAtMost(n)
        val interiorEnd = (n - FIR_HALF).coerceAtLeast(interiorStart)

        for (i in 0 until interiorStart) {
            out[i] = convolveAtBoundary(mono, kernel, i)
        }
        for (i in interiorStart until interiorEnd) {
            var acc = 0.0
            val base = i - FIR_HALF
            for (k in 0 until FIR_TAP_COUNT) {
                acc += kernel[k].toDouble() * mono[base + k].toDouble()
            }
            out[i] = toFiniteFloat(acc)
        }
        for (i in interiorEnd until n) {
            out[i] = convolveAtBoundary(mono, kernel, i)
        }
        return out
    }

    private fun convolveAtBoundary(mono: FloatArray, kernel: FloatArray, center: Int): Float {
        var acc = 0.0
        val n = mono.size
        val start = center - FIR_HALF
        for (k in 0 until FIR_TAP_COUNT) {
            val src = start + k
            if (src in 0 until n) {
                acc += kernel[k].toDouble() * mono[src].toDouble()
            }
        }
        return toFiniteFloat(acc)
    }

    private fun linearResample(src: FloatArray, sourceSampleRate: Int, outLen: Int): FloatArray {
        val out = FloatArray(outLen)
        val step = sourceSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
        val lastIdx = src.size - 1
        for (i in 0 until outLen) {
            val pos = i * step
            val i0 = floor(pos).toInt().coerceIn(0, lastIdx)
            val i1 = (i0 + 1).coerceAtMost(lastIdx)
            val frac = pos - i0.toDouble()
            val v0 = src[i0].toDouble()
            val v1 = src[i1].toDouble()
            out[i] = toFiniteFloat(v0 + (v1 - v0) * frac)
        }
        return out
    }

    private fun toFiniteFloat(value: Double): Float {
        if (!value.isFinite()) return 0f
        val f = value.toFloat()
        return when {
            f.isFinite() -> f
            value > 0.0 -> Float.MAX_VALUE
            value < 0.0 -> -Float.MAX_VALUE
            else -> 0f
        }
    }

    internal fun buildLowpassKernel(sampleRate: Int): FloatArray {
        val ft = LOWPASS_CUTOFF_HZ / sampleRate.toDouble()
        val raw = DoubleArray(FIR_TAP_COUNT)
        var sum = 0.0
        for (n in 0 until FIR_TAP_COUNT) {
            val k = n - FIR_HALF
            val sinc = if (k == 0) {
                2.0 * ft
            } else {
                sin(2.0 * PI * ft * k) / (PI * k)
            }
            // Symmetric Hann window with nonzero outer taps via (n + 1) / (N + 1)
            val win = 0.5 * (1.0 - cos(2.0 * PI * (n + 1) / (FIR_TAP_COUNT + 1)))
            val h = sinc * win
            raw[n] = h
            sum += h
        }
        val kernel = FloatArray(FIR_TAP_COUNT)
        val invSum = if (sum != 0.0) 1.0 / sum else 1.0
        for (n in 0 until FIR_TAP_COUNT) {
            kernel[n] = (raw[n] * invSum).toFloat()
        }
        return kernel
    }
}
