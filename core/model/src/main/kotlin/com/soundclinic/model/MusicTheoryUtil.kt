package com.soundclinic.model

import java.text.Normalizer
import kotlin.math.log2
import kotlin.math.pow

/**
 * Pure deterministic helpers for pitch conversion, cent deviation, and file name normalization.
 */
object MusicTheoryUtil {
    private const val A4_MIDI = 69.0
    private const val A4_FREQ_HZ = 440.0
    private val SHARP_NOTE_NAMES = arrayOf(
        "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"
    )
    private val FLAT_NOTE_NAMES = arrayOf(
        "C", "D♭", "D", "E♭", "E", "F", "G♭", "G", "A♭", "A", "B♭", "B"
    )

    /**
     * Converts a MIDI note number (fractional values supported) to frequency in Hz (A4 = 440 Hz).
     */
    fun midiToFreqHz(midi: Double): Double {
        require(midi.isFinite()) { "midi must be finite, was $midi" }
        val freq = A4_FREQ_HZ * 2.0.pow((midi - A4_MIDI) / 12.0)
        require(freq.isFinite() && freq > 0.0) {
            "midi ($midi) is out of representable frequency range (computed $freq)"
        }
        return freq
    }

    /**
     * Converts a positive frequency in Hz to its fractional MIDI note number (A4 = 440 Hz -> 69.0).
     */
    fun freqHzToMidi(freqHz: Double): Double {
        require(freqHz.isFinite() && freqHz > 0.0) {
            "freqHz must be finite and > 0.0, was $freqHz"
        }
        return A4_MIDI + 12.0 * (log2(freqHz) - log2(A4_FREQ_HZ))
    }

    /**
     * Formats an integer MIDI pitch in `0..127` as scientific pitch notation (e.g., `60 -> "C4"`, `58 -> "A#3"`).
     */
    fun midiToNoteName(midi: Int): String = midiToNoteName(midi, preferFlats = false)

    /**
     * Formats an integer MIDI pitch in `0..127` as scientific pitch notation, using musical flat names
     * (`D♭`, `E♭`, `G♭`, `A♭`, `B♭`) when [preferFlats] is `true`.
     */
    fun midiToNoteName(midi: Int, preferFlats: Boolean): String {
        require(midi in 0..127) { "midi must be in 0..127, was $midi" }
        val pitchClass = midi % 12
        val octave = (midi / 12) - 1
        val names = if (preferFlats) FLAT_NOTE_NAMES else SHARP_NOTE_NAMES
        return "${names[pitchClass]}$octave"
    }

    /**
     * Returns the signed pitch difference in cents between [freqHz] and [targetFreqHz].
     * Positive values mean [freqHz] is sharp relative to [targetFreqHz].
     */
    fun centsBetween(freqHz: Double, targetFreqHz: Double): Double {
        require(freqHz.isFinite() && freqHz > 0.0) {
            "freqHz must be finite and > 0.0, was $freqHz"
        }
        require(targetFreqHz.isFinite() && targetFreqHz > 0.0) {
            "targetFreqHz must be finite and > 0.0, was $targetFreqHz"
        }
        return 1200.0 * (log2(freqHz) - log2(targetFreqHz))
    }

    /**
     * Normalizes a file name to Unicode NFC so macOS NFD Japanese filenames match standard NFC strings.
     */
    fun normalizeFileName(name: String): String =
        Normalizer.normalize(name, Normalizer.Form.NFC)
}
