package com.soundclinic.app.audio

import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.ScorePart
import com.soundclinic.model.TimeSignature
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchPipeEngineTest {

    @Test
    fun synthesizeTone_a4_hasExactLengthFiniteSamplesDcFreeAndDominant440Hz() {
        val sampleRate = 22_050
        val durationSec = 1.0
        val samples = PitchPipeEngine.synthesizeTone(
            midiPitches = intArrayOf(69), // A4 = 440.0 Hz
            durationSec = durationSec,
            sampleRate = sampleRate
        )

        assertEquals(sampleRate, samples.size)
        assertSignalHealth(samples)

        // Smooth attack and release edges
        assertTrue("First sample should be near 0", abs(samples.first()) < 0.02f)
        assertTrue("Last sample should be near 0", abs(samples.last()) < 0.02f)

        // Measure dominant frequency in steady-state middle segment (0.15s..0.75s)
        val peakFreqHz = estimateDominantFreqHz(samples, sampleRate, 400.0, 480.0, 0.5)
        assertEquals(440.0, peakFreqHz, 1.5)
    }

    @Test
    fun synthesizeTone_bb3_matches233Hz() {
        val sampleRate = 22_050
        val expectedHz = MusicTheoryUtil.midiToFreqHz(58.0) // B♭3 ≈ 233.08 Hz
        val samples = PitchPipeEngine.synthesizeTone(
            midiPitches = intArrayOf(58),
            durationSec = 1.2,
            sampleRate = sampleRate
        )

        assertEquals((1.2 * sampleRate).toInt(), samples.size)
        assertSignalHealth(samples)

        val peakFreqHz = estimateDominantFreqHz(samples, sampleRate, 200.0, 270.0, 0.5)
        assertEquals(expectedHz, peakFreqHz, 1.5)
    }

    @Test
    fun synthesizeTone_majorTriadChord_combinesMultiplePitchesCleanly() {
        val sampleRate = 22_050
        val chord = intArrayOf(60, 64, 67) // C4, E4, G4
        val samples = PitchPipeEngine.synthesizeTone(
            midiPitches = chord,
            durationSec = 1.0,
            sampleRate = sampleRate
        )

        assertEquals(sampleRate, samples.size)
        assertSignalHealth(samples)

        val fC4 = MusicTheoryUtil.midiToFreqHz(60.0)
        val fE4 = MusicTheoryUtil.midiToFreqHz(64.0)
        val fG4 = MusicTheoryUtil.midiToFreqHz(67.0)
        val fNoise = MusicTheoryUtil.midiToFreqHz(61.0) // D♭4 not in chord

        val magC4 = dftMagnitude(samples, sampleRate, fC4)
        val magE4 = dftMagnitude(samples, sampleRate, fE4)
        val magG4 = dftMagnitude(samples, sampleRate, fG4)
        val magNoise = dftMagnitude(samples, sampleRate, fNoise)

        assertTrue("Expected strong C4 energy ($magC4 vs $magNoise)", magC4 > magNoise * 10.0)
        assertTrue("Expected strong E4 energy ($magE4 vs $magNoise)", magE4 > magNoise * 10.0)
        assertTrue("Expected strong G4 energy ($magG4 vs $magNoise)", magG4 > magNoise * 10.0)
    }

    @Test
    fun synthesizeTone_edgeCases_emptyOrZeroDuration() {
        val zeroSamples = PitchPipeEngine.synthesizeTone(intArrayOf(69), durationSec = 0.0, sampleRate = 22_050)
        assertEquals(0, zeroSamples.size)

        val emptyPitchSamples = PitchPipeEngine.synthesizeTone(intArrayOf(), durationSec = 0.5, sampleRate = 22_050)
        assertEquals(11_025, emptyPitchSamples.size)
        assertTrue(emptyPitchSamples.all { it == 0f })
    }

    @Test
    fun extractOpeningChordPitches_extractsFirstNonRestChordDeduplicatedAndSorted() {
        val parts = listOf(
            ScorePart(id = "P1", name = "Lead", shortName = "Lead"),
            ScorePart(id = "P2", name = "3rd", shortName = "3rd"),
            ScorePart(id = "P3", name = "Bass", shortName = "Bass"),
            ScorePart(id = "P4", name = "VP", shortName = "VP", isPercussion = true)
        )
        val measures = listOf(
            MeasureInfo(1, 0.0, 2.0, TimeSignature(4, 4), tempoBpm = 120.0, keyFifths = -2),
            MeasureInfo(2, 2.0, 2.0, TimeSignature(4, 4), tempoBpm = 120.0, keyFifths = -2)
        )
        // Measure 1 beat 1 is a rest (0.0..0.5); first non-rest chord enters at beat 2 (0.5s):
        // Bass B♭2 (46), 3rd F3 (53), Lead B♭3 (58), plus a duplicate B♭3 and percussion hit + grace note.
        // Lead also has a passing note C4 (60) at 0.75s (within same beat) which should NOT pollute opening chord.
        val notes = listOf(
            NoteEvent("P4", 1, 0.0, 0.0, 0.25, 36), // percussion should be ignored
            NoteEvent("P1", 1, 1.0, 0.5, 0.0, 62, isGrace = true), // grace note ignored
            NoteEvent("P1", 1, 1.0, 0.5, 0.25, 58), // B♭3
            NoteEvent("P1", 1, 1.5, 0.75, 0.25, 60), // passing C4 in same part -> excluded
            NoteEvent("P2", 1, 1.0, 0.5, 0.5, 53), // F3
            NoteEvent("P2", 1, 1.0, 0.5, 0.5, 58), // duplicate B♭3 -> deduplicated
            NoteEvent("P3", 1, 1.0, 0.5, 1.0, 46), // B♭2
            NoteEvent("P1", 2, 0.0, 2.0, 0.5, 65) // next measure -> excluded
        )
        val score = ScoreDocument(
            title = "Opening Chord Test",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = notes,
            totalDurationSec = 4.0
        )

        val opening = PitchPipeEngine.extractOpeningChordPitches(score)
        assertArrayEquals(intArrayOf(46, 53, 58), opening)
    }

    @Test
    fun extractOpeningChordPitches_returnsEmptyWhenOnlyPercussionOrNoNotes() {
        val score = ScoreDocument(
            title = "Percussion Only",
            format = ScoreFormat.MUSIC_XML,
            parts = listOf(ScorePart(id = "P1", name = "VP", shortName = "VP", isPercussion = true)),
            measures = listOf(MeasureInfo(1, 0.0, 2.0, TimeSignature(4, 4), tempoBpm = 120.0)),
            notes = listOf(NoteEvent("P1", 1, 0.0, 0.0, 0.5, 36)),
            totalDurationSec = 2.0
        )
        assertArrayEquals(intArrayOf(), PitchPipeEngine.extractOpeningChordPitches(score))
    }

    @Test
    fun synthesizeClick_accentedAndUnaccented_areFiniteDcFreeBoundedAndDecayCleanly() {
        val sampleRate = 22_050
        val accented = PitchPipeEngine.synthesizeClick(accented = true, sampleRate = sampleRate)
        val normal = PitchPipeEngine.synthesizeClick(accented = false, sampleRate = sampleRate)

        val expectedSamples = (0.035 * sampleRate).roundToInt()
        assertEquals(expectedSamples, accented.size)
        assertEquals(expectedSamples, normal.size)

        assertClickHealth(accented, expectedMinPeak = 0.75f)
        assertClickHealth(normal, expectedMinPeak = 0.55f)

        // Accented beat 1 should carry higher peak amplitude than beats 2..4.
        val accentedPeak = accented.maxOf { abs(it) }
        val normalPeak = normal.maxOf { abs(it) }
        assertTrue("Accented click peak ($accentedPeak) should exceed unaccented ($normalPeak)", accentedPeak > normalPeak)

        // Exponential decay: early half energy must significantly exceed late half energy.
        assertTrue("Accented click must decay strongly", rms(accented, 0, accented.size / 2) > rms(accented, accented.size / 2, accented.size) * 2.5)
        assertTrue("Unaccented click must decay strongly", rms(normal, 0, normal.size / 2) > rms(normal, normal.size / 2, normal.size) * 2.5)

        // Dominant frequency check: 1200 Hz accented vs 880 Hz unaccented.
        val accentHz = estimateClickFreqHz(accented, sampleRate, 700.0, 1400.0, 10.0)
        val normalHz = estimateClickFreqHz(normal, sampleRate, 700.0, 1400.0, 10.0)
        assertEquals(1200.0, accentHz, 60.0)
        assertEquals(880.0, normalHz, 60.0)
    }

    private fun assertClickHealth(samples: FloatArray, expectedMinPeak: Float) {
        var maxAbs = 0f
        var sum = 0.0
        for (s in samples) {
            assertTrue("Click sample must be finite, was $s", s.isFinite())
            val a = abs(s)
            if (a > maxAbs) maxAbs = a
            sum += s
        }
        val mean = sum / samples.size.toDouble()
        assertTrue("Click peak must be <= 0.80f, was $maxAbs", maxAbs <= 0.8001f)
        assertTrue("Click peak must be >= $expectedMinPeak, was $maxAbs", maxAbs >= expectedMinPeak)
        assertTrue("Click must be DC-free, mean was $mean", abs(mean) < 1e-4)
    }

    private fun rms(samples: FloatArray, start: Int, end: Int): Double {
        var sumSq = 0.0
        for (i in start until end) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / (end - start).coerceAtLeast(1).toDouble())
    }

    private fun estimateClickFreqHz(
        samples: FloatArray,
        sampleRate: Int,
        minHz: Double,
        maxHz: Double,
        stepHz: Double
    ): Double {
        var bestFreq = minHz
        var bestMag = -1.0
        var f = minHz
        while (f <= maxHz) {
            val omega = 2.0 * PI * f / sampleRate.toDouble()
            var re = 0.0
            var im = 0.0
            for (i in samples.indices) {
                val v = samples[i].toDouble()
                val angle = omega * i
                re += v * cos(angle)
                im -= v * sin(angle)
            }
            val mag = sqrt(re * re + im * im)
            if (mag > bestMag) {
                bestMag = mag
                bestFreq = f
            }
            f += stepHz
        }
        return bestFreq
    }

    private fun assertSignalHealth(samples: FloatArray) {
        var maxAbs = 0f
        var sum = 0.0
        for (s in samples) {
            assertTrue("Sample must be finite, was $s", s.isFinite())
            val a = abs(s)
            if (a > maxAbs) maxAbs = a
            sum += s
        }
        val mean = sum / samples.size.toDouble()
        assertTrue("Peak amplitude must be <= 0.80f, was $maxAbs", maxAbs <= 0.8001f)
        assertTrue("Signal must have audible energy, peak was $maxAbs", maxAbs >= 0.70f)
        assertTrue("Signal must be DC-free, mean was $mean", abs(mean) < 1e-4)
    }

    private fun estimateDominantFreqHz(
        samples: FloatArray,
        sampleRate: Int,
        minHz: Double,
        maxHz: Double,
        stepHz: Double
    ): Double {
        var bestFreq = minHz
        var bestMag = -1.0
        var f = minHz
        while (f <= maxHz) {
            val mag = dftMagnitude(samples, sampleRate, f)
            if (mag > bestMag) {
                bestMag = mag
                bestFreq = f
            }
            f += stepHz
        }
        return bestFreq
    }

    private fun dftMagnitude(samples: FloatArray, sampleRate: Int, freqHz: Double): Double {
        val start = (samples.size * 0.15).toInt()
        val end = (samples.size * 0.75).toInt().coerceAtLeast(start + 1)
        val omega = 2.0 * PI * freqHz / sampleRate.toDouble()
        var re = 0.0
        var im = 0.0
        for (i in start until end) {
            val v = samples[i].toDouble()
            val angle = omega * i
            re += v * cos(angle)
            im -= v * sin(angle)
        }
        return sqrt(re * re + im * im) / (end - start).toDouble()
    }
}
