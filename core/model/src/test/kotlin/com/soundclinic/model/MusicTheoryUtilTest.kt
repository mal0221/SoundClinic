package com.soundclinic.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicTheoryUtilTest {

    @Test
    fun `midiToFreqHz converts standard reference pitches accurately`() {
        assertEquals(440.0, MusicTheoryUtil.midiToFreqHz(69.0), 1e-6)
        assertEquals(261.625565, MusicTheoryUtil.midiToFreqHz(60.0), 1e-4)
        assertEquals(880.0, MusicTheoryUtil.midiToFreqHz(81.0), 1e-6)
        assertEquals(220.0, MusicTheoryUtil.midiToFreqHz(57.0), 1e-6)
    }

    @Test
    fun `freqHzToMidi is inverse of midiToFreqHz`() {
        assertEquals(69.0, MusicTheoryUtil.freqHzToMidi(440.0), 1e-6)
        assertEquals(60.0, MusicTheoryUtil.freqHzToMidi(261.6255653005986), 1e-6)
        assertEquals(72.5, MusicTheoryUtil.freqHzToMidi(MusicTheoryUtil.midiToFreqHz(72.5)), 1e-6)

        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.freqHzToMidi(0.0) }
        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.freqHzToMidi(-440.0) }
        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.freqHzToMidi(Double.NaN) }
    }

    @Test
    fun `midiToNoteName formats scientific pitch names and rejects out-of-range values`() {
        assertEquals("C-1", MusicTheoryUtil.midiToNoteName(0))
        assertEquals("C4", MusicTheoryUtil.midiToNoteName(60))
        assertEquals("A4", MusicTheoryUtil.midiToNoteName(69))
        assertEquals("A#3", MusicTheoryUtil.midiToNoteName(58))
        assertEquals("G9", MusicTheoryUtil.midiToNoteName(127))

        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.midiToNoteName(-1) }
        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.midiToNoteName(128) }
    }

    @Test
    fun `midiToNoteName uses musical flat names when preferFlats is true`() {
        assertEquals("B♭3", MusicTheoryUtil.midiToNoteName(58, preferFlats = true))
        assertEquals("E♭4", MusicTheoryUtil.midiToNoteName(63, preferFlats = true))
        assertEquals("A♭3", MusicTheoryUtil.midiToNoteName(56, preferFlats = true))
        assertEquals("D♭4", MusicTheoryUtil.midiToNoteName(61, preferFlats = true))
        assertEquals("G♭3", MusicTheoryUtil.midiToNoteName(54, preferFlats = true))
        assertEquals("C4", MusicTheoryUtil.midiToNoteName(60, preferFlats = true))
        assertEquals("F3", MusicTheoryUtil.midiToNoteName(53, preferFlats = true))

        assertEquals("A#3", MusicTheoryUtil.midiToNoteName(58, preferFlats = false))
        assertEquals("D#4", MusicTheoryUtil.midiToNoteName(63, preferFlats = false))

        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.midiToNoteName(-1, preferFlats = true) }
        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.midiToNoteName(128, preferFlats = true) }
    }

    @Test
    fun `centsBetween measures signed pitch deviation accurately`() {
        assertEquals(0.0, MusicTheoryUtil.centsBetween(440.0, 440.0), 1e-9)
        assertEquals(1200.0, MusicTheoryUtil.centsBetween(880.0, 440.0), 1e-6)
        assertEquals(-1200.0, MusicTheoryUtil.centsBetween(220.0, 440.0), 1e-6)
        assertEquals(100.0, MusicTheoryUtil.centsBetween(MusicTheoryUtil.midiToFreqHz(70.0), 440.0), 1e-6)
        assertEquals(-50.0, MusicTheoryUtil.centsBetween(MusicTheoryUtil.midiToFreqHz(68.5), 440.0), 1e-6)

        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.centsBetween(0.0, 440.0) }
        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.centsBetween(440.0, -1.0) }
    }

    @Test
    fun `normalizeFileName converts NFD Japanese filenames to NFC`() {
        val nfd = "260905恥す\u3099かしいか青春は.m4a"
        val expectedNfc = "260905恥ずかしいか青春は.m4a"

        assertNotEquals(nfd, expectedNfc)
        assertEquals(expectedNfc, MusicTheoryUtil.normalizeFileName(nfd))
        assertEquals(expectedNfc, MusicTheoryUtil.normalizeFileName(expectedNfc))
    }

    @Test
    fun `extreme finite values avoid ratio overflow and reject non-representable frequencies`() {
        assertTrue(MusicTheoryUtil.freqHzToMidi(Double.MAX_VALUE).isFinite())
        assertTrue(MusicTheoryUtil.freqHzToMidi(Double.MIN_VALUE).isFinite())
        assertTrue(MusicTheoryUtil.centsBetween(Double.MAX_VALUE, Double.MIN_VALUE).isFinite())
        assertTrue(MusicTheoryUtil.centsBetween(Double.MIN_VALUE, Double.MAX_VALUE).isFinite())

        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.midiToFreqHz(20_000.0) }
        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.midiToFreqHz(-20_000.0) }
        assertThrows(IllegalArgumentException::class.java) { MusicTheoryUtil.midiToFreqHz(Double.NaN) }
    }

    @Test
    fun `formatMusicalBeat formats 4-4, 2-4, 3-4, 6-8 and safely handles invalid inputs`() {
        val ts44 = TimeSignature(4, 4)
        assertEquals("1/4拍目", MusicTheoryUtil.formatMusicalBeat(0.0, ts44))
        assertEquals("1/4拍目", MusicTheoryUtil.formatMusicalBeat(0.09, ts44))
        assertEquals("2/4拍目", MusicTheoryUtil.formatMusicalBeat(1.0, ts44))
        assertEquals("4/4拍目", MusicTheoryUtil.formatMusicalBeat(3.0, ts44))
        assertEquals("2.5/4拍目", MusicTheoryUtil.formatMusicalBeat(1.5, ts44))
        assertEquals("14/16拍目", MusicTheoryUtil.formatMusicalBeat(3.25, ts44))
        assertEquals("2/16拍目", MusicTheoryUtil.formatMusicalBeat(0.25, ts44))
        assertEquals("16/16拍目", MusicTheoryUtil.formatMusicalBeat(3.9, ts44))

        val ts24 = TimeSignature(2, 4)
        assertEquals("1/2拍目", MusicTheoryUtil.formatMusicalBeat(0.0, ts24))
        assertEquals("2/2拍目", MusicTheoryUtil.formatMusicalBeat(1.0, ts24))
        assertEquals("1.5/2拍目", MusicTheoryUtil.formatMusicalBeat(0.5, ts24))
        assertEquals("4/8拍目", MusicTheoryUtil.formatMusicalBeat(0.75, ts24))
        assertEquals("6/8拍目", MusicTheoryUtil.formatMusicalBeat(1.25, ts24))

        val ts34 = TimeSignature(3, 4)
        assertEquals("1/3拍目", MusicTheoryUtil.formatMusicalBeat(0.0, ts34))
        assertEquals("2.5/3拍目", MusicTheoryUtil.formatMusicalBeat(1.5, ts34))
        assertEquals("3/3拍目", MusicTheoryUtil.formatMusicalBeat(2.0, ts34))
        assertEquals("10/12拍目", MusicTheoryUtil.formatMusicalBeat(2.25, ts34))

        val ts68 = TimeSignature(6, 8)
        assertEquals("1/6拍目", MusicTheoryUtil.formatMusicalBeat(0.0, ts68))
        assertEquals("4/6拍目", MusicTheoryUtil.formatMusicalBeat(1.5, ts68))
        assertEquals("6/6拍目", MusicTheoryUtil.formatMusicalBeat(2.5, ts68))
        assertEquals("5.5/6拍目", MusicTheoryUtil.formatMusicalBeat(2.25, ts68))

        val ts22 = TimeSignature(2, 2)
        assertEquals("1/2拍目", MusicTheoryUtil.formatMusicalBeat(0.0, ts22))
        assertEquals("1.5/2拍目", MusicTheoryUtil.formatMusicalBeat(1.0, ts22))
        assertEquals("2/2拍目", MusicTheoryUtil.formatMusicalBeat(2.0, ts22))

        val ts716 = TimeSignature(7, 16)
        assertEquals("1/7拍目", MusicTheoryUtil.formatMusicalBeat(0.0, ts716))
        assertEquals("5/7拍目", MusicTheoryUtil.formatMusicalBeat(1.0, ts716))

        // Extreme numerator must not overflow Int arithmetic
        val tsHuge = TimeSignature(Int.MAX_VALUE, 4)
        assertEquals("2/${Int.MAX_VALUE}拍目", MusicTheoryUtil.formatMusicalBeat(1.0, tsHuge))
        assertTrue(MusicTheoryUtil.formatMusicalBeat(1e12, tsHuge).endsWith("拍目"))

        // Safe clamping & non-finite handling
        assertEquals("--", MusicTheoryUtil.formatMusicalBeat(Double.NaN, ts44))
        assertEquals("--", MusicTheoryUtil.formatMusicalBeat(Double.POSITIVE_INFINITY, ts44))
        assertEquals("--", MusicTheoryUtil.formatMusicalBeat(Double.NEGATIVE_INFINITY, ts44))
        assertEquals("1/4拍目", MusicTheoryUtil.formatMusicalBeat(-2.5, ts44))
        assertEquals("16/16拍目", MusicTheoryUtil.formatMusicalBeat(9.0, ts44))
        assertEquals("1/4拍目", MusicTheoryUtil.formatMusicalBeat(0.0, numerator = 0, denominator = 3))
    }

    @Test
    fun `centsToSemitones and formatPitchDeviationHumanJa format flat, sharp, near-zero, mixed, and NaN`() {
        assertEquals(0.0, MusicTheoryUtil.centsToSemitones(0.0), 1e-9)
        assertEquals(-0.32, MusicTheoryUtil.centsToSemitones(-32.0), 1e-9)
        assertEquals(1.5, MusicTheoryUtil.centsToSemitones(150.0), 1e-9)

        assertEquals("低い（半音約0.3個分 ↓ / -32¢）", MusicTheoryUtil.formatPitchDeviationHumanJa(-32.0))
        assertEquals("高い（半音約0.4個分 ↑ / +35¢）", MusicTheoryUtil.formatPitchDeviationHumanJa(35.0))
        assertEquals("低い（半音約0.3個分 ↓）", MusicTheoryUtil.formatPitchDeviationHumanJa(-32.0, includeCents = false))
        assertEquals("ほぼぴったり", MusicTheoryUtil.formatPitchDeviationHumanJa(3.2))
        assertEquals("ほぼぴったり", MusicTheoryUtil.formatPitchDeviationHumanJa(-4.9))
        assertEquals("--", MusicTheoryUtil.formatPitchDeviationHumanJa(Double.NaN))
        assertEquals("--", MusicTheoryUtil.formatPitchDeviationHumanJa(Double.NEGATIVE_INFINITY))

        assertEquals(
            "高低が混在（高い声と低い声が入り乱れ） (±70¢)",
            MusicTheoryUtil.formatPitchDeviationHumanJa(70.0, isMixedHighLow = true)
        )
        assertEquals(
            "高低が混在（高い声と低い声が入り乱れ）",
            MusicTheoryUtil.formatPitchDeviationHumanJa(70.0, isMixedHighLow = true, includeCents = false)
        )
        assertEquals(
            "高低が混在（高い声と低い声が入り乱れ）",
            MusicTheoryUtil.formatPitchDeviationHumanJa(Double.NaN, isMixedHighLow = true)
        )
    }
}
