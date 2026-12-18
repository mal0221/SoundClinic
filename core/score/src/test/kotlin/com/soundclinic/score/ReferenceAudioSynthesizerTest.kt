package com.soundclinic.score

import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.ScorePart
import com.soundclinic.model.TimeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class ReferenceAudioSynthesizerTest {

    private fun buildCMajorChordScore(): ScoreDocument {
        val parts = listOf(
            ScorePart(id = "P1", name = "Soprano", shortName = "S"),
            ScorePart(id = "P2", name = "Alto", shortName = "A"),
            ScorePart(id = "P3", name = "Tenor", shortName = "T")
        )
        val measures = listOf(
            MeasureInfo(
                number = 1,
                startSec = 0.0,
                durationSec = 2.0,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = 120.0
            )
        )
        val notes = listOf(
            NoteEvent(partId = "P1", measureNumber = 1, beatInMeasure = 0.0, startSec = 0.0, durationSec = 2.0, midiPitch = 67), // G4
            NoteEvent(partId = "P2", measureNumber = 1, beatInMeasure = 0.0, startSec = 0.0, durationSec = 2.0, midiPitch = 64), // E4
            NoteEvent(partId = "P3", measureNumber = 1, beatInMeasure = 0.0, startSec = 0.0, durationSec = 2.0, midiPitch = 60)  // C4
        )
        return ScoreDocument(
            title = "C Major Chord",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = notes,
            totalDurationSec = 2.0
        )
    }

    /** Computes single-frequency DFT magnitude at [freqHz]. */
    private fun dftMagnitude(samples: FloatArray, sampleRate: Int, freqHz: Double): Double {
        var re = 0.0
        var im = 0.0
        val omega = 2.0 * PI * freqHz / sampleRate
        for (i in samples.indices) {
            val s = samples[i].toDouble()
            re += s * cos(omega * i)
            im -= s * sin(omega * i)
        }
        return sqrt(re * re + im * im) / samples.size
    }

    @Test
    fun `synthesizes C-major chord with exact length, finite DC-free peak-normalized samples, and chord frequencies`() {
        val score = buildCMajorChordScore()
        val sr = 22050
        val pcm = ReferenceAudioSynthesizer.synthesizeSnippet(score, startSec = 0.0, endSec = 1.0, sampleRate = sr)

        assertEquals(sr, pcm.size)
        assertTrue(pcm.all { it.isFinite() })

        val peak = pcm.maxOf { abs(it) }
        assertTrue("Expected audible peak <= 0.85f, got $peak", peak in 0.80f..0.8501f)

        val mean = pcm.sumOf { it.toDouble() } / pcm.size
        assertTrue("Expected DC-free output, got mean=$mean", abs(mean) < 1e-4)

        // Verify strong spectral energy at C4, E4, G4 vs an out-of-chord pitch (F#4 = 66)
        val c4Mag = dftMagnitude(pcm, sr, MusicTheoryUtil.midiToFreqHz(60.0))
        val e4Mag = dftMagnitude(pcm, sr, MusicTheoryUtil.midiToFreqHz(64.0))
        val g4Mag = dftMagnitude(pcm, sr, MusicTheoryUtil.midiToFreqHz(67.0))
        val fs4Mag = dftMagnitude(pcm, sr, MusicTheoryUtil.midiToFreqHz(66.0))

        assertTrue("Expected C4 ($c4Mag) >> F#4 ($fs4Mag)", c4Mag > fs4Mag * 10.0)
        assertTrue("Expected E4 ($e4Mag) >> F#4 ($fs4Mag)", e4Mag > fs4Mag * 10.0)
        assertTrue("Expected G4 ($g4Mag) >> F#4 ($fs4Mag)", g4Mag > fs4Mag * 10.0)
    }

    @Test
    fun `soloPartIds isolates requested part and matches exact dominant fundamental frequency`() {
        val score = buildCMajorChordScore()
        val sr = 22050
        val soloP1 = ReferenceAudioSynthesizer.synthesizeSnippet(
            score = score,
            startSec = 0.0,
            endSec = 0.5,
            sampleRate = sr,
            soloPartIds = setOf("P1") // G4 only
        )

        assertEquals(sr / 2, soloP1.size)
        val g4Mag = dftMagnitude(soloP1, sr, MusicTheoryUtil.midiToFreqHz(67.0))
        val c4Mag = dftMagnitude(soloP1, sr, MusicTheoryUtil.midiToFreqHz(60.0))
        val e4Mag = dftMagnitude(soloP1, sr, MusicTheoryUtil.midiToFreqHz(64.0))

        assertTrue("Solo P1 should dominate at G4 ($g4Mag) vs C4 ($c4Mag)", g4Mag > c4Mag * 20.0)
        assertTrue("Solo P1 should dominate at G4 ($g4Mag) vs E4 ($e4Mag)", g4Mag > e4Mag * 20.0)
    }

    @Test
    fun `handles empty window and silent region safely`() {
        val score = buildCMajorChordScore()

        val emptyWindow = ReferenceAudioSynthesizer.synthesizeSnippet(score, startSec = 1.0, endSec = 1.0)
        assertEquals(0, emptyWindow.size)

        val reversedWindow = ReferenceAudioSynthesizer.synthesizeSnippet(score, startSec = 2.0, endSec = 1.0)
        assertEquals(0, reversedWindow.size)

        val silentWindow = ReferenceAudioSynthesizer.synthesizeSnippet(score, startSec = 5.0, endSec = 5.5, sampleRate = 8000)
        assertEquals(4000, silentWindow.size)
        assertTrue(silentWindow.all { it == 0f })
    }
}
