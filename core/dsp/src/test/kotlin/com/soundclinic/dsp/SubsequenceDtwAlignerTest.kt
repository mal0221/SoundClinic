package com.soundclinic.dsp

import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.ChordSlice
import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.ScorePart
import com.soundclinic.model.ScoreReferenceTimeline
import com.soundclinic.model.ScoreTimelineFrame
import com.soundclinic.model.TimeSignature
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class SubsequenceDtwAlignerTest {

    private fun buildChroma(pitches: IntArray): FloatArray {
        val c = FloatArray(12)
        for (p in pitches) {
            c[p % 12] += 1f
        }
        var sq = 0f
        for (v in c) sq += v * v
        if (sq > 0f) {
            val inv = 1f / sqrt(sq)
            for (i in 0 until 12) c[i] *= inv
        }
        return c
    }

    private fun renderChordInto(
        target: FloatArray,
        sampleRate: Int,
        startSec: Double,
        durationSec: Double,
        pitches: IntArray,
        amplitude: Double = 0.45
    ) {
        val startIdx = (startSec * sampleRate).toInt().coerceAtLeast(0)
        val count = (durationSec * sampleRate).toInt()
        val harmonics = doubleArrayOf(1.0, 0.5, 0.3, 0.18)
        val perVoiceAmp = amplitude / (pitches.size.coerceAtLeast(1) * harmonics.sum())
        val freqs = DoubleArray(pitches.size) { MusicTheoryUtil.midiToFreqHz(pitches[it].toDouble()) }

        for (i in 0 until count) {
            val outIdx = startIdx + i
            if (outIdx >= target.size) break
            val t = i / sampleRate.toDouble()
            val env = when {
                t < 0.015 -> t / 0.015
                t > durationSec - 0.015 -> ((durationSec - t) / 0.015).coerceAtLeast(0.0)
                else -> 1.0
            }
            var sum = 0.0
            for (f in freqs) {
                for (h in harmonics.indices) {
                    sum += harmonics[h] * sin(2.0 * PI * f * (h + 1) * t)
                }
            }
            target[outIdx] += (perVoiceAmp * env * sum).toFloat()
        }
    }

    @Test
    fun `DTW aligns 15s pre-roll chatter, 8s post-roll silence, and +7pct tempo acceleration within 150ms`() {
        val sr = 16000
        val bpm = 120.0
        val measureDur = 2.0 // 4/4 at 120 BPM
        val chordProgression = listOf(
            intArrayOf(48, 55, 60, 64), // C
            intArrayOf(53, 57, 60, 65), // F
            intArrayOf(43, 55, 59, 62), // G
            intArrayOf(45, 52, 57, 60), // Am
            intArrayOf(50, 57, 62, 65), // Dm
            intArrayOf(43, 53, 59, 62), // G7
            intArrayOf(48, 52, 55, 60), // C
            intArrayOf(48, 55, 60, 64)  // C
        )

        val partNames = listOf("Bass", "Tenor", "Alto", "Lead")
        val parts = partNames.mapIndexed { idx, name ->
            ScorePart(id = name, name = name, shortName = name.take(1), midiChannel = idx)
        }
        val measures = chordProgression.indices.map { idx ->
            MeasureInfo(
                number = idx + 1,
                startSec = idx * measureDur,
                durationSec = measureDur,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = bpm
            )
        }

        val notes = ArrayList<NoteEvent>()
        val slices = ArrayList<ChordSlice>()
        for (mIdx in chordProgression.indices) {
            val chord = chordProgression[mIdx]
            val mStart = mIdx * measureDur
            val partByPitch = LinkedHashMap<Int, List<String>>()
            for (v in chord.indices) {
                notes.add(
                    NoteEvent(
                        partId = partNames[v],
                        measureNumber = mIdx + 1,
                        beatInMeasure = 0.0,
                        startSec = mStart,
                        durationSec = measureDur,
                        midiPitch = chord[v]
                    )
                )
                partByPitch[chord[v]] = listOf(partNames[v])
            }
            slices.add(
                ChordSlice(
                    startSec = mStart,
                    endSec = mStart + measureDur,
                    measureNumber = mIdx + 1,
                    beatInMeasure = 0.0,
                    expectedPitches = chord,
                    partByPitch = partByPitch
                )
            )
        }

        val totalScoreSec = chordProgression.size * measureDur // 16.0s
        val hopSec = 0.10
        val numFrames = ceil(totalScoreSec / hopSec).toInt()
        val frames = (0 until numFrames).map { f ->
            val t = f * hopSec
            val mIdx = (t / measureDur).toInt().coerceIn(0, chordProgression.lastIndex)
            val chord = chordProgression[mIdx]
            ScoreTimelineFrame(
                timeSec = t,
                measureNumber = mIdx + 1,
                beatInMeasure = (t - mIdx * measureDur) / 0.5,
                chroma = buildChroma(chord),
                activeMidiPitches = chord,
                isAllRest = false
            )
        }
        val score = ScoreDocument(
            title = "DTW Acceleration Test",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = notes,
            totalDurationSec = totalScoreSec
        )
        val timeline = ScoreReferenceTimeline(
            hopSec = hopSec,
            frames = frames,
            chordSlices = slices,
            onsetTimesSec = measures.map { it.startSec }.toDoubleArray(),
            measureOnsetTimesSec = measures.associate { it.number to it.startSec }
        )

        // Synthesize audio: 15s pre-roll chatter/noise + 1.07x sped-up song + 8s post-roll silence
        val preRollSec = 15.0
        val accel = 1.07
        val songDurAudio = totalScoreSec / accel
        val postRollSec = 8.0
        val totalAudioSec = preRollSec + songDurAudio + postRollSec
        val pcm = FloatArray((totalAudioSec * sr).toInt())

        // Pre-roll chatter/noise (unrelated pitches + filtered noise bursts)
        val rng = Random(123)
        for (sec in 0 until 14) {
            val unrelated = intArrayOf(42 + (sec % 3), 66 + (sec % 4))
            renderChordInto(pcm, sr, sec + 0.1, 0.75, unrelated, amplitude = 0.25)
        }
        for (i in 0 until (14.5 * sr).toInt()) {
            pcm[i] += ((rng.nextFloat() * 2f - 1f) * 0.03f)
        }

        // Actual performance at +7% tempo acceleration
        for (mIdx in chordProgression.indices) {
            val aStart = preRollSec + (mIdx * measureDur) / accel
            val aDur = measureDur / accel
            renderChordInto(pcm, sr, aStart, aDur, chordProgression[mIdx], amplitude = 0.55)
        }

        val audio = AudioBuffer(pcm, sr, "preroll_accel.wav")
        val salience = PitchSalienceExtractor().extract(audio)
        val onset = PercussiveOnsetDetector().extract(audio)
        val alignment = SubsequenceDtwAligner().align(salience, onset, score, timeline)

        assertTrue(
            "Expected alignmentConfidence > 0.70f, was ${alignment.alignmentConfidence}",
            alignment.alignmentConfidence > 0.70f
        )

        // Verify timing accuracy across the interior of the song (< 150ms error)
        var maxErrSec = 0.0
        var s = 0.5
        while (s <= totalScoreSec - 0.5) {
            val expectedAudio = preRollSec + s / accel
            val actualAudio = alignment.scoreToAudioSec(s)
            val err = abs(actualAudio - expectedAudio)
            if (err > maxErrSec) maxErrSec = err
            assertTrue(
                "Timing error at scoreSec=$s too high: expected=${expectedAudio}s, actual=${actualAudio}s (err=${err}s)",
                err < 0.150
            )
            s += 0.5
        }
    }

    @Test
    fun `DTW handles internal rests cleanly with high confidence`() {
        val sr = 16000
        val bpm = 120.0
        val measureDur = 2.0
        // Measures 1, 2 active; Measure 3 rest; Measures 4, 5 active
        val chords = listOf(
            intArrayOf(48, 55, 60, 64),
            intArrayOf(53, 57, 60, 65),
            intArrayOf(),
            intArrayOf(43, 55, 59, 62),
            intArrayOf(48, 52, 55, 60)
        )
        val parts = listOf("Bass", "Tenor", "Alto", "Lead").mapIndexed { i, n ->
            ScorePart(id = n, name = n, shortName = n.take(1), midiChannel = i)
        }
        val measures = chords.indices.map { i ->
            MeasureInfo(i + 1, i * measureDur, measureDur, TimeSignature(4, 4), bpm)
        }
        val frames = ArrayList<ScoreTimelineFrame>()
        val hopSec = 0.10
        val totalDur = chords.size * measureDur
        for (f in 0 until (totalDur / hopSec).toInt()) {
            val t = f * hopSec
            val mIdx = (t / measureDur).toInt().coerceIn(0, chords.lastIndex)
            val ch = chords[mIdx]
            frames.add(
                ScoreTimelineFrame(
                    timeSec = t,
                    measureNumber = mIdx + 1,
                    beatInMeasure = (t - mIdx * measureDur) / 0.5,
                    chroma = buildChroma(ch),
                    activeMidiPitches = ch,
                    isAllRest = ch.isEmpty()
                )
            )
        }
        val score = ScoreDocument(
            title = "Rest Test",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = emptyList(),
            totalDurationSec = totalDur
        )
        val timeline = ScoreReferenceTimeline(
            hopSec = hopSec,
            frames = frames,
            chordSlices = emptyList(),
            onsetTimesSec = doubleArrayOf(0.0, 2.0, 6.0, 8.0),
            measureOnsetTimesSec = measures.associate { it.number to it.startSec }
        )

        val pcm = FloatArray((totalDur * sr).toInt())
        for (mIdx in chords.indices) {
            if (chords[mIdx].isNotEmpty()) {
                renderChordInto(pcm, sr, mIdx * measureDur, measureDur, chords[mIdx])
            }
        }
        val audio = AudioBuffer(pcm, sr)
        val sal = PitchSalienceExtractor().extract(audio)
        val onset = PercussiveOnsetDetector().extract(audio)
        val align = SubsequenceDtwAligner().align(sal, onset, score, timeline)

        assertTrue("Expected high confidence on rest-containing score, got ${align.alignmentConfidence}", align.alignmentConfidence > 0.75f)
        assertTrue(abs(align.scoreToAudioSec(7.0) - 7.0) < 0.15)
    }
}
