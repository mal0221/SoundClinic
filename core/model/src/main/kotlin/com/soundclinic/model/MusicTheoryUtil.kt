package com.soundclinic.model

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure deterministic helpers for pitch conversion, cent deviation, musical beat formatting, and file name normalization.
 */
object MusicTheoryUtil {
    private const val A4_MIDI = 69.0
    private const val A4_FREQ_HZ = 440.0
    private const val BEAT_SNAP_TOLERANCE = 0.12 + 1e-9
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
     * Converts pitch deviation in cents to semitones (`cents / 100.0`).
     */
    fun centsToSemitones(cents: Double): Double = cents / 100.0

    /**
     * Formats 0-based [beatInMeasure] into intuitive musical fractional notation aligned with [timeSignature].
     */
    fun formatMusicalBeat(beatInMeasure: Double, timeSignature: TimeSignature): String =
        formatMusicalBeat(beatInMeasure, timeSignature.numerator, timeSignature.denominator)

    /**
     * Formats 0-based quarter-note [beatInMeasure] into intuitive musical fractional notation aligned with
     * [numerator]/[denominator]. Returns `"--"` for non-finite beats and safely clamps out-of-range inputs.
     */
    fun formatMusicalBeat(beatInMeasure: Double, numerator: Int, denominator: Int): String {
        if (!beatInMeasure.isFinite()) return "--"
        val safeNum = if (numerator > 0) numerator else 4
        val safeDen = if (denominator > 0 && (denominator and (denominator - 1)) == 0) denominator else 4
        val sixteenthsPerBeat = (16 / safeDen).coerceAtLeast(2)
        val totalSixteenths = safeNum.toLong() * sixteenthsPerBeat.toLong()
        val beatScale = safeDen / 4.0
        val maxBeatExclusive = (safeNum.toDouble() - 1e-6).coerceAtLeast(0.0)
        val maxQuarterExclusive = maxBeatExclusive / beatScale
        val clamped = (beatInMeasure.coerceIn(0.0, maxQuarterExclusive) * beatScale)
            .coerceIn(0.0, maxBeatExclusive)

        val nearestInt0 = clamped.roundToInt().coerceIn(0, safeNum - 1)
        if (abs(clamped - nearestInt0.toDouble()) <= BEAT_SNAP_TOLERANCE) {
            return "${nearestInt0 + 1}/${safeNum}拍目"
        }

        val nearestHalfBase0 = (clamped - 0.5).roundToInt().coerceIn(0, safeNum - 1)
        val nearestHalf = nearestHalfBase0 + 0.5
        if (abs(clamped - nearestHalf) <= BEAT_SNAP_TOLERANCE) {
            return "${nearestHalfBase0 + 1}.5/${safeNum}拍目"
        }

        val idx = ((clamped * sixteenthsPerBeat).roundToLong() + 1L).coerceIn(1L, totalSixteenths)
        return "${idx}/${totalSixteenths}拍目"
    }

    /**
     * Formats pitch deviation in human-readable Japanese (semitone units + direction arrow, or mixed high+low).
     */
    fun formatPitchDeviationHumanJa(
        cents: Double,
        isMixedHighLow: Boolean = false,
        includeCents: Boolean = true
    ): String {
        if (isMixedHighLow) {
            val absRound = if (cents.isFinite()) abs(cents).roundToInt() else 0
            return if (includeCents && absRound > 0) {
                "高低が混在（高い声と低い声が入り乱れ） (±${absRound}¢)"
            } else {
                "高低が混在（高い声と低い声が入り乱れ）"
            }
        }
        if (!cents.isFinite()) return "--"
        if (abs(cents) < 5.0) return "ほぼぴったり"

        val semis = (abs(cents) / 100.0).coerceAtLeast(0.1)
        val semisStr = String.format(Locale.US, "%.1f", semis)
        val dir = if (cents > 0.0) "高い" else "低い"
        val arrow = if (cents > 0.0) "↑" else "↓"
        return if (includeCents) {
            val roundedCents = abs(cents).roundToInt()
            val signed = if (cents > 0.0) "+${roundedCents}¢" else "-${roundedCents}¢"
            "${dir}（半音約${semisStr}個分 ${arrow} / ${signed}）"
        } else {
            "${dir}（半音約${semisStr}個分 ${arrow}）"
        }
    }

    /**
     * Normalizes a file name to Unicode NFC so macOS NFD Japanese filenames match standard NFC strings.
     */
    fun normalizeFileName(name: String): String =
        Normalizer.normalize(name, Normalizer.Form.NFC)
}
