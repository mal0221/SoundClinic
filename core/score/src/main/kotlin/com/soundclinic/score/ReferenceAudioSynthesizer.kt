package com.soundclinic.score

import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScoreDocument
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure Kotlin vocal-formant additive synthesizer for rendering short reference audio
 * snippets directly from a [ScoreDocument].
 */
object ReferenceAudioSynthesizer {

    private const val TARGET_PEAK_AMPLITUDE = 0.85
    private const val ATTACK_SEC = 0.012
    private const val RELEASE_SEC = 0.020
    private const val MAX_SNIPPET_DURATION_SEC = 600.0
    private const val MAX_SNIPPET_SAMPLES = 60_000_000L
    private val HARMONIC_WEIGHTS = doubleArrayOf(1.0, 0.50, 0.25, 0.12, 0.06)

    /**
     * Synthesizes a mono floating-point PCM snippet for the score window `[startSec, endSec]`.
     *
     * Features:
     * - Warm vocal-formant additive harmonics (1..5) with Nyquist anti-aliasing guard.
     * - Smooth 12ms attack / 20ms release envelope per note.
     * - Strictly DC-free, peak-normalized to `<= 0.85f`, and guaranteed finite samples.
     * - Optional [soloPartIds] filtering (empty set synthesizes all non-percussion parts).
     */
    fun synthesizeSnippet(
        score: ScoreDocument,
        startSec: Double,
        endSec: Double,
        sampleRate: Int = 22050,
        soloPartIds: Set<String> = emptySet()
    ): FloatArray {
        require(startSec.isFinite()) { "startSec must be finite, was $startSec" }
        require(endSec.isFinite()) { "endSec must be finite, was $endSec" }
        require(sampleRate > 0) { "sampleRate must be > 0, was $sampleRate" }

        if (endSec <= startSec) {
            return FloatArray(0)
        }

        val durationSec = endSec - startSec
        require(durationSec.isFinite() && durationSec <= MAX_SNIPPET_DURATION_SEC) {
            "Snippet duration (${durationSec}s) exceeds maximum allowed (${MAX_SNIPPET_DURATION_SEC}s)"
        }
        val rawSamples = durationSec * sampleRate
        require(rawSamples.isFinite() && rawSamples <= MAX_SNIPPET_SAMPLES) {
            "Requested snippet sample count ($rawSamples) exceeds maximum allowed ($MAX_SNIPPET_SAMPLES)"
        }
        val totalSamples = rawSamples.roundToInt()
        if (totalSamples <= 0) {
            return FloatArray(0)
        }

        val percussionPartIds = score.parts.filter { it.isPercussion }.map { it.id }.toSet()
        val notesInWindow = score.notes.filter { note ->
            !note.isGrace &&
                note.durationSec > 0.0 &&
                note.partId !in percussionPartIds &&
                (soloPartIds.isEmpty() || note.partId in soloPartIds) &&
                note.startSec < endSec &&
                (note.startSec + note.durationSec) > startSec
        }

        if (notesInWindow.isEmpty()) {
            return FloatArray(totalSamples)
        }

        val mix = DoubleArray(totalSamples)
        val nyquistLimitHz = sampleRate * 0.45
        val twoPiOverSr = 2.0 * PI / sampleRate
        val attackSamplesBase = (ATTACK_SEC * sampleRate).coerceAtLeast(1.0)
        val releaseSamplesBase = (RELEASE_SEC * sampleRate).coerceAtLeast(1.0)

        for (note in notesInWindow) {
            val f0 = MusicTheoryUtil.midiToFreqHz(note.midiPitch.toDouble())
            if (f0 >= nyquistLimitHz) continue

            val noteStart = note.startSec
            val noteEnd = note.startSec + note.durationSec
            val clippedStart = max(noteStart, startSec)
            val clippedEnd = min(noteEnd, endSec)

            val idxStart = ((clippedStart - startSec) * sampleRate).roundToInt().coerceIn(0, totalSamples - 1)
            val idxEnd = ((clippedEnd - startSec) * sampleRate).roundToInt().coerceIn(idxStart, totalSamples)
            if (idxEnd <= idxStart) continue

            val fullNoteSamples = ((noteEnd - noteStart) * sampleRate).coerceAtLeast(1.0)
            val attackSamples = min(attackSamplesBase, fullNoteSamples * 0.4)
            val releaseSamples = min(releaseSamplesBase, fullNoteSamples * 0.4)

            // Precompute active harmonics below Nyquist
            var activeHarmonicCount = 0
            for (h in HARMONIC_WEIGHTS.indices) {
                if (f0 * (h + 1) < nyquistLimitHz) {
                    activeHarmonicCount = h + 1
                } else {
                    break
                }
            }
            if (activeHarmonicCount == 0) continue

            for (i in idxStart until idxEnd) {
                val tGlobal = startSec + i.toDouble() / sampleRate
                val elapsedSamples = (tGlobal - noteStart) * sampleRate
                val remainingSamples = (noteEnd - tGlobal) * sampleRate

                val attackEnv = if (elapsedSamples < attackSamples) {
                    (elapsedSamples / attackSamples).coerceIn(0.0, 1.0)
                } else {
                    1.0
                }
                val releaseEnv = if (remainingSamples < releaseSamples) {
                    (remainingSamples / releaseSamples).coerceIn(0.0, 1.0)
                } else {
                    1.0
                }
                val env = attackEnv * releaseEnv
                if (env <= 0.0) continue

                val basePhase = twoPiOverSr * f0 * elapsedSamples
                var sample = 0.0
                for (h in 0 until activeHarmonicCount) {
                    sample += HARMONIC_WEIGHTS[h] * sin(basePhase * (h + 1))
                }
                mix[i] += sample * env
            }
        }

        // Remove DC offset
        var sum = 0.0
        for (v in mix) sum += v
        val mean = sum / totalSamples
        var peakAbs = 0.0
        for (i in 0 until totalSamples) {
            val centered = mix[i] - mean
            mix[i] = centered
            val a = abs(centered)
            if (a > peakAbs) peakAbs = a
        }

        val out = FloatArray(totalSamples)
        if (peakAbs <= 1e-12) {
            return out
        }

        val scale = TARGET_PEAK_AMPLITUDE / peakAbs
        for (i in 0 until totalSamples) {
            val v = (mix[i] * scale).toFloat()
            out[i] = if (v.isFinite()) v.coerceIn(-0.85f, 0.85f) else 0f
        }
        return out
    }
}
