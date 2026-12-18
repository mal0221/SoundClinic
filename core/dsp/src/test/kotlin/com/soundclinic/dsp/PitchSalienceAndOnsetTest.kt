package com.soundclinic.dsp

import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.MusicTheoryUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PitchSalienceAndOnsetTest {

    private fun synthesizeHarmonicTone(
        freqHz: Double,
        durationSec: Double,
        sampleRate: Int = 16000,
        amplitude: Double = 0.5
    ): FloatArray {
        val n = (durationSec * sampleRate).toInt()
        val samples = FloatArray(n)
        val harmonics = doubleArrayOf(1.0, 0.55, 0.35, 0.22, 0.14)
        val norm = amplitude / harmonics.sum()
        for (i in 0 until n) {
            val t = i / sampleRate.toDouble()
            val env = when {
                t < 0.015 -> t / 0.015
                t > durationSec - 0.015 -> ((durationSec - t) / 0.015).coerceAtLeast(0.0)
                else -> 1.0
            }
            var sum = 0.0
            for (h in harmonics.indices) {
                sum += harmonics[h] * sin(2.0 * PI * freqHz * (h + 1) * t)
            }
            samples[i] = (norm * env * sum).toFloat()
        }
        return samples
    }

    @Test
    fun `PitchSalienceExtractor detects -25c and +30c detuning within plus-minus 4 cents`() {
        val extractor = PitchSalienceExtractor()

        // Case 1: A4 (MIDI 69, 440 Hz) detuned -25 cents
        val flatFreq = MusicTheoryUtil.midiToFreqHz(69.0 - 0.25)
        val flatPcm = synthesizeHarmonicTone(flatFreq, durationSec = 1.0)
        val flatResult = extractor.extract(AudioBuffer(flatPcm, 16000))
        val midFrameFlat = flatResult.numFrames / 2
        val estFlatHz = PitchSalienceExtractor.estimateDominantPitchHz(flatResult, midFrameFlat)
        assertNotNull(estFlatHz)
        val errFlatCents = MusicTheoryUtil.centsBetween(estFlatHz!!, flatFreq)
        assertTrue("Expected error within +-4c for -25c tone, got $errFlatCents c", abs(errFlatCents) <= 4.0)

        // Case 2: C3 (MIDI 48) detuned +30 cents
        val sharpFreq = MusicTheoryUtil.midiToFreqHz(48.0 + 0.30)
        val sharpPcm = synthesizeHarmonicTone(sharpFreq, durationSec = 1.0)
        val sharpResult = extractor.extract(AudioBuffer(sharpPcm, 16000))
        val midFrameSharp = sharpResult.numFrames / 2
        val estSharpHz = PitchSalienceExtractor.estimateDominantPitchHz(sharpResult, midFrameSharp)
        assertNotNull(estSharpHz)
        val errSharpCents = MusicTheoryUtil.centsBetween(estSharpHz!!, sharpFreq)
        assertTrue("Expected error within +-4c for +30c tone, got $errSharpCents c", abs(errSharpCents) <= 4.0)
    }

    @Test
    fun `PitchSalienceResult direct energy distinguishes true C4 from octave-below ghost C3`() {
        val extractor = PitchSalienceExtractor()
        val c4Freq = MusicTheoryUtil.midiToFreqHz(60.0)
        val pcm = synthesizeHarmonicTone(c4Freq, durationSec = 0.8)
        val res = extractor.extract(AudioBuffer(pcm, 16000))
        val f = res.numFrames / 2

        val c4Direct = res.directEnergyAt(f, 60)
        val c3Direct = res.directEnergyAt(f, 48)
        assertTrue("Expected strong direct energy at C4 ($c4Direct)", c4Direct > 10f)
        assertTrue("Expected near-zero direct energy at ghost C3 ($c3Direct vs $c4Direct)", c3Direct < c4Direct * 0.05f)
    }

    @Test
    fun `SuperFlux suppresses vocal vibrato false onset peaks while detecting real note attacks`() {
        val sr = 16000
        val durationSec = 3.0
        val n = (durationSec * sr).toInt()
        val samples = FloatArray(n)
        val baseFreq = 261.6256 // C4
        val vibRateHz = 5.5
        val vibDepthSemitones = 0.45 // +-45 cents
        val harmonics = doubleArrayOf(1.0, 0.5, 0.3, 0.18, 0.1)
        val norm = 0.5 / harmonics.sum()

        var phase = 0.0
        for (i in 0 until n) {
            val t = i / sr.toDouble()
            // Smooth 150ms fade-in, then continuous +-45c vibrato @ 5.5 Hz
            val env = if (t < 0.15) t / 0.15 else 1.0
            val instFreq = baseFreq * Math.pow(2.0, (vibDepthSemitones / 12.0) * sin(2.0 * PI * vibRateHz * t))
            phase += 2.0 * PI * instFreq / sr
            var sum = 0.0
            for (h in harmonics.indices) {
                sum += harmonics[h] * sin((h + 1) * phase)
            }
            samples[i] = (norm * env * sum).toFloat()
        }

        val detector = PercussiveOnsetDetector()
        val vibRes = detector.extract(AudioBuffer(samples, sr))
        val spuriousDuringVibrato = vibRes.onsetTimesSec.count { it > 0.25 }
        assertEquals(
            "Expected 0 false onset peaks during sustained +-45c @ 5.5Hz vibrato, got ${vibRes.onsetTimesSec.toList()}",
            0,
            spuriousDuringVibrato
        )

        // Now test 4 clear note attacks at 0.5s, 1.0s, 1.5s, 2.0s (120 BPM)
        val clickTrack = FloatArray(3 * sr)
        val attackTimes = doubleArrayOf(0.5, 1.0, 1.5, 2.0)
        for ((idx, at) in attackTimes.withIndex()) {
            val f = MusicTheoryUtil.midiToFreqHz(60.0 + idx * 2)
            val note = synthesizeHarmonicTone(f, 0.42, sr, amplitude = 0.6)
            val startSample = (at * sr).toInt()
            for (k in note.indices) {
                if (startSample + k < clickTrack.size) {
                    clickTrack[startSample + k] += note[k]
                }
            }
        }
        val attackRes = detector.extract(AudioBuffer(clickTrack, sr))
        assertTrue("Expected at least 4 detected peaks, got ${attackRes.onsetTimesSec.size}", attackRes.onsetTimesSec.size >= 4)
        for (expectedAt in attackTimes) {
            val nearest = attackRes.onsetTimesSec.minOf { abs(it - expectedAt) }
            assertTrue("Expected onset near $expectedAt s, nearest was ${nearest}s away", nearest < 0.035)
        }

        // DP Beat Tracker check on 120 BPM pulses
        val beats = detector.trackBeats(attackRes.odf, attackRes.hopSec, bpmHint = 120.0)
        assertTrue("Expected tracked beats >= 4, got ${beats.size}", beats.size >= 4)
    }
}
