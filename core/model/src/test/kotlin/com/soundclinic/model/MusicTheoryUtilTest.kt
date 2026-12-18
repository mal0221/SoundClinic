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
}
