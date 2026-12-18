package com.soundclinic.dsp

import com.soundclinic.model.AudioBuffer
import org.junit.Assert.assertArrayEquals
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
    fun `packed real-input magnitudeSpectrum and magnitudeSpectrumFromPcm match full complex FFT`() {
        val rng = Random(2026)
        for (n in listOf(2, 4, 8, 64, 1024, 4096)) {
            val fft = RealFft(n)
            val window = RealFft.periodicHannWindow(n)
            val frame = FloatArray(n) { rng.nextFloat() * 2f - 1f }
            val real = FloatArray(n) { i -> frame[i] * window[i] }
            val imag = FloatArray(n)
            fft.fft(real, imag)

            val packedMag = FloatArray(n / 2 + 1)
            fft.magnitudeSpectrum(frame, window, packedMag)
            for (k in 0..n / 2) {
                val expected = kotlin.math.hypot(real[k].toDouble(), imag[k].toDouble()).toFloat()
                assertEquals("Size $n bin $k mismatch", expected, packedMag[k], 1e-2f)
                assertTrue(abs(expected - packedMag[k]) <= 1e-3f + 1e-5f * expected)
            }

            // Test magnitudeSpectrumFromPcm with negative startIndex (zero-padding) and in-bounds offset
            val pcm = FloatArray(n + 17) { rng.nextFloat() * 2f - 1f }
            for (startIdx in listOf(-n / 3, 0, 7, pcm.size - n / 2)) {
                val pcmMag = FloatArray(n / 2 + 1)
                fft.magnitudeSpectrumFromPcm(pcm, startIdx, window, pcmMag)
                val refRe = FloatArray(n) { i ->
                    val sIdx = startIdx + i
                    val s = if (sIdx in pcm.indices) pcm[sIdx] else 0f
                    s * window[i]
                }
                val refIm = FloatArray(n)
                fft.fft(refRe, refIm)
                for (k in 0..n / 2) {
                    val expected = kotlin.math.hypot(refRe[k].toDouble(), refIm[k].toDouble()).toFloat()
                    assertTrue(
                        "FromPcm size=$n start=$startIdx bin=$k expected=$expected got=${pcmMag[k]}",
                        abs(expected - pcmMag[k]) <= 1e-3f + 1e-5f * expected
                    )
                }
            }
        }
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
    fun `StreamingHpss median17 satisfies Zero-One principle across all 131072 binary inputs`() {
        val buf = FloatArray(17)
        for (mask in 0 until (1 shl 17)) {
            var ones = 0
            for (bit in 0 until 17) {
                val v = ((mask ushr bit) and 1).toFloat()
                buf[bit] = v
                ones += ((mask ushr bit) and 1)
            }
            val expected = if (ones >= 9) 1.0f else 0.0f
            val actual = StreamingHpss.medianInPlace(buf, 17)
            assertEquals("Zero-One mismatch at mask=$mask", expected, actual, 0f)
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

    @Test
    fun `Parallel chunked PitchSalienceExtractor and PercussiveOnsetDetector match sequential bit-for-bit`() {
        val sr = 16000
        val durSec = 12
        val pcm = FloatArray(sr * durSec) { i ->
            val t = i.toDouble() / sr
            val freq = if ((i / 16000) % 2 == 0) 261.63 else 392.00
            val transient = if (i % 16000 < 200) 0.4 * ((i % 2) * 2 - 1) else 0.0
            (0.45 * sin(2.0 * PI * freq * t) + 0.2 * sin(4.0 * PI * freq * t) + transient).toFloat()
        }
        val audio = AudioBuffer(pcm, sr, "parallel_equiv.wav")

        val pitchSeq = PitchSalienceExtractor().extractInternal(audio, parallel = false)
        val pitchPar = PitchSalienceExtractor().extractInternal(audio, parallel = true)
        assertEquals(pitchSeq.numFrames, pitchPar.numFrames)
        assertArrayEquals(pitchSeq.frameRms, pitchPar.frameRms, 0f)
        assertArrayEquals(pitchSeq.salience, pitchPar.salience, 0f)
        assertArrayEquals(pitchSeq.directSemitoneEnergy, pitchPar.directSemitoneEnergy, 0f)
        assertArrayEquals(pitchSeq.directPeakOffsetCents, pitchPar.directPeakOffsetCents)

        val onsetSeq = PercussiveOnsetDetector().extractInternal(audio, parallel = false)
        val onsetPar = PercussiveOnsetDetector().extractInternal(audio, parallel = true)
        assertEquals(onsetSeq.numFrames, onsetPar.numFrames)
        assertArrayEquals(onsetSeq.odf, onsetPar.odf, 0f)
        assertArrayEquals(onsetSeq.onsetTimesSec, onsetPar.onsetTimesSec, 0.0)
    }
}
