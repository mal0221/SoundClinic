package com.soundclinic.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.random.Random

class RealFftAndResamplerTest {

    @Test
    fun `RealFft sine frequency accuracy and Parseval energy conservation`() {
        val n = 4096
        val sampleRate = 16000.0
        val targetFreq = 1000.0 // Exact bin 256.0
        val fft = RealFft(n)

        val real = FloatArray(n)
        val imag = FloatArray(n)
        var timeEnergy = 0.0
        for (i in 0 until n) {
            val s = sin(2.0 * PI * targetFreq * i / sampleRate).toFloat()
            real[i] = s
            timeEnergy += s * s
        }

        fft.fft(real, imag)

        var freqEnergy = 0.0
        var maxMag = 0.0
        var maxBin = -1
        for (k in 0 until n) {
            val magSq = real[k].toDouble() * real[k].toDouble() + imag[k].toDouble() * imag[k].toDouble()
            freqEnergy += magSq
            if (k <= n / 2 && magSq > maxMag) {
                maxMag = magSq
                maxBin = k
            }
        }

        assertEquals(256, maxBin)
        assertEquals(n * timeEnergy, freqEnergy, n * timeEnergy * 1e-4)
    }

    @Test
    fun `magnitudeSpectrum preserves one-sided Parseval energy with periodic Hann window`() {
        val n = 1024
        val fft = RealFft(n)
        val window = RealFft.periodicHannWindow(n)

        // Periodic Hann check: w[0] == 0, w[n/2] == 1, symmetric w[k] == w[n-k]
        assertEquals(0f, window[0], 1e-6f)
        assertEquals(1f, window[n / 2], 1e-6f)
        assertEquals(window[100], window[n - 100], 1e-6f)

        val frame = FloatArray(n) { i ->
            (0.6 * sin(2.0 * PI * 440.0 * i / 16000.0) +
                0.3 * cos(2.0 * PI * 1320.0 * i / 16000.0)).toFloat()
        }
        val mag = FloatArray(n / 2 + 1)
        fft.magnitudeSpectrum(frame, window, mag)

        var windowedTimeEnergy = 0.0
        for (i in 0 until n) {
            val w = frame[i].toDouble() * window[i].toDouble()
            windowedTimeEnergy += w * w
        }

        var oneSidedEnergy = mag[0].toDouble() * mag[0].toDouble() +
            mag[n / 2].toDouble() * mag[n / 2].toDouble()
        for (k in 1 until n / 2) {
            oneSidedEnergy += 2.0 * mag[k].toDouble() * mag[k].toDouble()
        }

        assertEquals(n * windowedTimeEnergy, oneSidedEnergy, n * windowedTimeEnergy * 1e-4)
    }

    @Test
    fun `AudioResampler 48kHz to 16kHz fast path preserves 440Hz and suppresses aliasing 12kHz`() {
        val srcRate = 48000
        val durationSec = 1.0
        val numFrames = (srcRate * durationSec).toInt()
        // Interleaved stereo: L has 440 Hz + 12 kHz aliaser, R has 440 Hz - 12 kHz aliaser (also test mono)
        val mono48k = FloatArray(numFrames) { i ->
            (0.8 * sin(2.0 * PI * 440.0 * i / srcRate) +
                0.5 * sin(2.0 * PI * 12000.0 * i / srcRate)).toFloat()
        }

        val resampled = AudioResampler.toMono16kHz(mono48k, srcRate, channels = 1, sourceFileName = "test.wav")
        assertEquals(16000, resampled.sampleRate)
        assertEquals(16000, resampled.samples.size)

        // Check 440 Hz amplitude preserved and 12 kHz (which would alias to 4 kHz) heavily attenuated
        val fftSize = 4096
        val fft = RealFft(fftSize)
        val window = RealFft.periodicHannWindow(fftSize)
        val mag = FloatArray(fftSize / 2 + 1)
        fft.magnitudeSpectrumFromPcm(resampled.samples, 2000, window, mag)

        val bin440 = (440.0 / (16000.0 / fftSize)).toInt()
        val bin4000 = (4000.0 / (16000.0 / fftSize)).toInt()
        val peak440 = (bin440 - 2..bin440 + 2).maxOf { mag[it] }
        val peak4000 = (bin4000 - 3..bin4000 + 3).maxOf { mag[it] }

        // Coherent gain for 0.8 amplitude 440Hz (non-bin-centered) in 4096-pt Hann FFT is ~753
        assertTrue("Expected strong 440Hz peak, was $peak440", peak440 > 700f)
        val attenuationDb = 20.0 * ln((peak4000 / peak440).toDouble().coerceAtLeast(1e-9)) / ln(10.0)
        assertTrue("Expected >30 dB alias attenuation at 12kHz, got $attenuationDb dB", attenuationDb < -30.0)
    }

    @Test
    fun `AudioResampler 44100Hz general path downmixes stereo and sanitizes non-finite samples`() {
        val srcRate = 44100
        val frames = srcRate // 1 second
        val stereo = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val valL = sin(2.0 * PI * 330.0 * i / srcRate).toFloat()
            val valR = sin(2.0 * PI * 330.0 * i / srcRate).toFloat()
            stereo[i * 2] = valL
            stereo[i * 2 + 1] = valR
        }
        // Inject NaN, +Inf, -Inf
        stereo[100] = Float.NaN
        stereo[500] = Float.POSITIVE_INFINITY
        stereo[1001] = Float.NEGATIVE_INFINITY

        val buf = AudioResampler.toMono16kHz(stereo, srcRate, channels = 2, sourceFileName = "가나다.wav")
        assertEquals(16000, buf.sampleRate)
        assertEquals(16000, buf.samples.size)
        assertTrue(buf.samples.all { it.isFinite() })

        // Check dominant frequency around 330 Hz
        val fft = RealFft(4096)
        val mag = FloatArray(2049)
        fft.magnitudeSpectrumFromPcm(buf.samples, 2000, RealFft.periodicHannWindow(4096), mag)
        var maxBin = 1
        for (k in 2 until mag.size) {
            if (mag[k] > mag[maxBin]) maxBin = k
        }
        val detectedHz = maxBin * (16000.0 / 4096.0)
        assertTrue("Expected ~330Hz, got $detectedHz Hz", abs(detectedHz - 330.0) < 6.0)

        // Empty PCM check
        val empty = AudioResampler.toMono16kHz(FloatArray(0), 48000, 2)
        assertEquals(0, empty.samples.size)
        assertEquals(16000, empty.sampleRate)
    }

    @Test
    fun `StreamingHpss medianInPlace matches exact sorted median across permutations`() {
        val rng = Random(42)
        for (count in listOf(1, 2, 3, 5, 9, 13, 17)) {
            repeat(200) {
                val arr = FloatArray(count) { rng.nextFloat() * 100f }
                val expected = arr.sortedArray()[count / 2]
                val copy = arr.copyOf()
                val actual = StreamingHpss.medianInPlace(copy, count)
                if (count == 2) {
                    assertEquals(0.5f * (arr[0] + arr[1]), actual, 1e-5f)
                } else {
                    assertEquals("Mismatch for count=$count", expected, actual, 1e-6f)
                }
            }
        }
    }

    @Test
    fun `AudioResampler handles arbitrary rates from 8kHz to 96kHz accurately`() {
        val rates = intArrayOf(8000, 16000, 22050, 96000)
        for (sr in rates) {
            val n = sr // 1.0s
            val pcm = FloatArray(n) { i -> sin(2.0 * PI * 440.0 * i / sr).toFloat() }
            val buf = AudioResampler.toMono16kHz(pcm, sr, channels = 1)
            assertEquals(16000, buf.sampleRate)
            assertEquals(16000, buf.samples.size)

            val fft = RealFft(4096)
            val mag = FloatArray(2049)
            fft.magnitudeSpectrumFromPcm(buf.samples, 2000, RealFft.periodicHannWindow(4096), mag)
            var peakBin = 1
            for (k in 2 until mag.size) {
                if (mag[k] > mag[peakBin]) peakBin = k
            }
            val detectedHz = peakBin * (16000.0 / 4096.0)
            assertTrue("Expected ~440Hz for sr=$sr, got $detectedHz Hz", abs(detectedHz - 440.0) < 6.0)
        }
    }
}
