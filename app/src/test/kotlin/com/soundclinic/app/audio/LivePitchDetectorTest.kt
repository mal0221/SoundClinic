package com.soundclinic.app.audio

import com.soundclinic.model.MusicTheoryUtil
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePitchDetectorTest {

    private val sampleRate = 48_000
    private val windowSize = LivePitchDetector.WINDOW_SIZE

    @Test
    fun detect_a4_440Hz_within2Cents() {
        val detector = LivePitchDetector(windowSize)
        val buffer = synthesizeVocalTone(freqHz = 440.0, sampleRate = sampleRate, length = windowSize)

        val reading = detector.detect(buffer, sampleRate)
        assertNotNull("Expected valid pitch reading for 440 Hz", reading)
        reading!!
        assertEquals(69, reading.nearestMidi)
        assertEquals(440.0, reading.freqHz, 0.5)
        assertTrue("Expected |centsOffset| <= 2.0, was ${reading.centsOffset}", abs(reading.centsOffset) <= 2.0)
        assertTrue("Expected confidence >= 0.72f, was ${reading.confidence}", reading.confidence >= 0.72f)
    }

    @Test
    fun detect_bb3_233_08Hz_within3Cents() {
        val detector = LivePitchDetector(windowSize)
        val targetHz = MusicTheoryUtil.midiToFreqHz(58.0) // B♭3 ≈ 233.0819 Hz
        val buffer = synthesizeVocalTone(freqHz = targetHz, sampleRate = sampleRate, length = windowSize)

        val reading = detector.detect(buffer, sampleRate)
        assertNotNull("Expected valid pitch reading for B♭3", reading)
        reading!!
        assertEquals(58, reading.nearestMidi)
        assertTrue("Expected |centsOffset| <= 3.0, was ${reading.centsOffset}", abs(reading.centsOffset) <= 3.0)
        assertTrue(reading.confidence >= 0.72f)
    }

    @Test
    fun detect_c3_130_81Hz_within3Cents() {
        val detector = LivePitchDetector(windowSize)
        val targetHz = MusicTheoryUtil.midiToFreqHz(48.0) // C3 ≈ 130.8128 Hz
        val buffer = synthesizeVocalTone(freqHz = targetHz, sampleRate = sampleRate, length = windowSize)

        val reading = detector.detect(buffer, sampleRate)
        assertNotNull("Expected valid pitch reading for C3", reading)
        reading!!
        assertEquals(48, reading.nearestMidi)
        assertTrue("Expected |centsOffset| <= 3.0, was ${reading.centsOffset}", abs(reading.centsOffset) <= 3.0)
        assertTrue(reading.confidence >= 0.72f)
    }

    @Test
    fun detect_detunedMinus25CentsA4_reportsAccurateNegativeOffset() {
        val detector = LivePitchDetector(windowSize)
        val detunedHz = 440.0 * 2.0.pow(-25.0 / 1200.0)
        val buffer = synthesizeVocalTone(freqHz = detunedHz, sampleRate = sampleRate, length = windowSize)

        val reading = detector.detect(buffer, sampleRate)
        assertNotNull("Expected valid pitch reading for -25c A4", reading)
        reading!!
        assertEquals(69, reading.nearestMidi)
        assertEquals(-25.0, reading.centsOffset, 2.5)
    }

    @Test
    fun detect_ringBufferShortPcm_matchesFloatDetection() {
        val detector = LivePitchDetector(windowSize)
        val targetHz = 440.0 * 2.0.pow(12.0 / 1200.0) // A4 +12¢
        val linear = synthesizeVocalTone(freqHz = targetHz, sampleRate = 44_100, length = windowSize)
        val ring = ShortArray(windowSize)
        val writeIndex = 777
        for (i in 0 until windowSize) {
            val idx = (writeIndex + i) % windowSize
            ring[idx] = (linear[i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }

        val reading = detector.detectRingBuffer(ring, writeIndex = writeIndex, sampleRate = 44_100)
        assertNotNull(reading)
        reading!!
        assertEquals(69, reading.nearestMidi)
        assertEquals(12.0, reading.centsOffset, 2.5)
    }

    @Test
    fun detect_silence_returnsNull() {
        val detector = LivePitchDetector(windowSize)
        val silence = FloatArray(windowSize)
        assertNull(detector.detect(silence, sampleRate))

        // Near-silent whisper below 0.015 RMS threshold
        val quiet = synthesizeVocalTone(freqHz = 440.0, sampleRate = sampleRate, length = windowSize, amplitude = 0.005f)
        assertNull(detector.detect(quiet, sampleRate))
    }

    @Test
    fun detect_whiteNoise_returnsNull() {
        val detector = LivePitchDetector(windowSize)
        val rng = Random(123456L)
        val noise = FloatArray(windowSize) { (rng.nextDouble() * 2.0 - 1.0).toFloat() * 0.5f }
        assertNull("White noise should be rejected as unvoiced", detector.detect(noise, sampleRate))
    }

    @Test
    fun detect_nanOrInfiniteBuffer_returnsNull() {
        val detector = LivePitchDetector(windowSize)
        val nanBuf = synthesizeVocalTone(freqHz = 440.0, sampleRate = sampleRate, length = windowSize)
        nanBuf[512] = Float.NaN
        assertNull(detector.detect(nanBuf, sampleRate))

        val infBuf = synthesizeVocalTone(freqHz = 440.0, sampleRate = sampleRate, length = windowSize)
        infBuf[1024] = Float.POSITIVE_INFINITY
        assertNull(detector.detect(infBuf, sampleRate))
    }

    @Test
    fun detect_overflowingOffsetAndLength_returnsNullSafely() {
        val detector = LivePitchDetector(windowSize)
        val floatBuf = synthesizeVocalTone(freqHz = 440.0, sampleRate = sampleRate, length = windowSize)
        val shortBuf = ShortArray(windowSize) { i ->
            (floatBuf[i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }

        assertNull(detector.detect(floatBuf, sampleRate, offset = Int.MAX_VALUE, length = LivePitchDetector.MIN_WINDOW_SIZE))
        assertNull(detector.detect(floatBuf, sampleRate, offset = 1024, length = Int.MAX_VALUE))
        assertNull(detector.detect(shortBuf, sampleRate, offset = Int.MAX_VALUE, length = LivePitchDetector.MIN_WINDOW_SIZE))
        assertNull(detector.detect(shortBuf, sampleRate, offset = 1024, length = Int.MAX_VALUE))
    }

    private fun synthesizeVocalTone(
        freqHz: Double,
        sampleRate: Int,
        length: Int,
        amplitude: Float = 0.45f
    ): FloatArray {
        val out = FloatArray(length)
        val omega = 2.0 * PI * freqHz / sampleRate.toDouble()
        for (i in 0 until length) {
            val s = sin(omega * i) + 0.35 * sin(2.0 * omega * i) + 0.15 * sin(3.0 * omega * i)
            out[i] = (s * amplitude / 1.5).toFloat()
        }
        return out
    }
}
