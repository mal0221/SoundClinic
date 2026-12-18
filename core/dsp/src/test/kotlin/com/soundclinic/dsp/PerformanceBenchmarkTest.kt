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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class PerformanceBenchmarkTest {

    @Test
    fun `300s audio and 200-measure reference timeline complete under 10000 ms and salience buffer stays under 25 MB`() {
        val sr = 16000
        val totalMeasures = 200
        val measureDur = 1.5 // 200 * 1.5s = 300.0 seconds (5 minutes), 4/4 at 160 BPM
        val bpm = 160.0
        val totalSec = totalMeasures * measureDur

        val partIds = listOf("P1", "P2", "P3", "P4")
        val partNames = listOf("Bass", "Tenor", "Alto", "Lead")
        val parts = partIds.indices.map { i ->
            ScorePart(id = partIds[i], name = partNames[i], shortName = partNames[i].take(1), midiChannel = i)
        }
        val chords = arrayOf(
            intArrayOf(48, 55, 60, 64),
            intArrayOf(41, 53, 60, 65),
            intArrayOf(43, 55, 59, 62),
            intArrayOf(45, 52, 57, 64)
        )

        val measures = (1..totalMeasures).map { m ->
            MeasureInfo(
                number = m,
                startSec = (m - 1) * measureDur,
                durationSec = measureDur,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = bpm
            )
        }

        val notes = ArrayList<NoteEvent>(totalMeasures * 4)
        val slices = ArrayList<ChordSlice>(totalMeasures)
        val onsets = DoubleArray(totalMeasures)
        val measureOnsets = HashMap<Int, Double>(totalMeasures)

        for (m in 1..totalMeasures) {
            val mStart = (m - 1) * measureDur
            val chord = chords[(m - 1) % chords.size]
            onsets[m - 1] = mStart
            measureOnsets[m] = mStart
            val pMap = LinkedHashMap<Int, List<String>>()
            for (v in 0 until 4) {
                notes.add(NoteEvent(partIds[v], m, 0.0, mStart, measureDur, chord[v]))
                pMap[chord[v]] = listOf(partIds[v])
            }
            slices.add(ChordSlice(mStart, mStart + measureDur, m, 0.0, chord, pMap))
        }

        val hopSec = 0.10
        val numScoreFrames = (totalSec / hopSec).toInt()
        val chromas = chords.map { ch ->
            val arr = FloatArray(12)
            for (p in ch) arr[p % 12] += 1f
            var sq = 0f
            for (x in arr) sq += x * x
            val inv = 1f / sqrt(sq)
            for (i in 0 until 12) arr[i] *= inv
            arr
        }

        val frames = (0 until numScoreFrames).map { f ->
            val t = f * hopSec
            val mIdx = (t / measureDur).toInt().coerceIn(0, totalMeasures - 1)
            val chord = chords[mIdx % chords.size]
            ScoreTimelineFrame(
                timeSec = t,
                measureNumber = mIdx + 1,
                beatInMeasure = (t - mIdx * measureDur) / (measureDur / 4.0),
                chroma = chromas[mIdx % chromas.size],
                activeMidiPitches = chord,
                isAllRest = false
            )
        }

        val score = ScoreDocument(
            title = "5-Minute Benchmark",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = notes,
            totalDurationSec = totalSec
        )
        val timeline = ScoreReferenceTimeline(
            hopSec = hopSec,
            frames = frames,
            chordSlices = slices,
            onsetTimesSec = onsets,
            measureOnsetTimesSec = measureOnsets
        )

        // Precompute 1.5s harmonic wavetables per chord (fast synthesis for 300s test buffer)
        val samplesPerMeasure = (measureDur * sr).toInt()
        val wavetables = chords.map { ch ->
            val buf = FloatArray(samplesPerMeasure)
            val freqs = DoubleArray(ch.size) { MusicTheoryUtil.midiToFreqHz(ch[it].toDouble()) }
            val harmonics = doubleArrayOf(1.0, 0.5, 0.25)
            val amp = 0.45 / (ch.size * harmonics.sum())
            val fade = (0.015 * sr).toInt()
            for (i in 0 until samplesPerMeasure) {
                val env = when {
                    i < fade -> i.toDouble() / fade
                    i > samplesPerMeasure - fade -> (samplesPerMeasure - i).toDouble() / fade
                    else -> 1.0
                }
                val t = i / sr.toDouble()
                var s = 0.0
                for (f in freqs) {
                    for (h in harmonics.indices) {
                        s += harmonics[h] * sin(2.0 * PI * f * (h + 1) * t)
                    }
                }
                buf[i] = (amp * env * s).toFloat()
            }
            buf
        }

        val pcm = FloatArray(totalMeasures * samplesPerMeasure)
        for (m in 0 until totalMeasures) {
            System.arraycopy(wavetables[m % wavetables.size], 0, pcm, m * samplesPerMeasure, samplesPerMeasure)
        }
        val audio = AudioBuffer(pcm, sr, "benchmark_300s.wav")

        // 1. Verify salience memory budget (<= 25 MB) for 300s (12,000 frames)
        val salCheck = PitchSalienceExtractor().extract(audio)
        assertEquals(12000, salCheck.numFrames)
        val salienceBytes = salCheck.salience.size.toLong() * 4L
        val totalExtractorBytes = salienceBytes +
            salCheck.directSemitoneEnergy.size.toLong() * 4L +
            salCheck.frameRms.size.toLong() * 4L
        assertTrue(
            "Salience buffer must be <= 25 MB, was ${salienceBytes / (1024.0 * 1024.0)} MB",
            salienceBytes <= 25L * 1024L * 1024L
        )
        assertTrue(
            "Total salience result must be <= 25 MB, was ${totalExtractorBytes / (1024.0 * 1024.0)} MB",
            totalExtractorBytes <= 25L * 1024L * 1024L
        )

        // 2. Tiny 1-second JIT warmup before timing the full 300-second pipeline
        val analyzer = SoundClinicAnalyzer()
        val warmupDur = 1.0
        val warmupChord = chords[0]
        val warmupMeasure = MeasureInfo(
            number = 1,
            startSec = 0.0,
            durationSec = warmupDur,
            timeSignature = TimeSignature(4, 4),
            tempoBpm = 240.0
        )
        val warmupPartMap = LinkedHashMap<Int, List<String>>()
        val warmupNotes = ArrayList<NoteEvent>(4)
        for (v in 0 until 4) {
            warmupNotes.add(NoteEvent(partIds[v], 1, 0.0, 0.0, warmupDur, warmupChord[v]))
            warmupPartMap[warmupChord[v]] = listOf(partIds[v])
        }
        val warmupFrames = (0 until 10).map { f ->
            ScoreTimelineFrame(
                timeSec = f * hopSec,
                measureNumber = 1,
                beatInMeasure = (f * hopSec) / (warmupDur / 4.0),
                chroma = chromas[0],
                activeMidiPitches = warmupChord,
                isAllRest = false
            )
        }
        val warmupScore = ScoreDocument(
            title = "JIT Warmup",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = listOf(warmupMeasure),
            notes = warmupNotes,
            totalDurationSec = warmupDur
        )
        val warmupTimeline = ScoreReferenceTimeline(
            hopSec = hopSec,
            frames = warmupFrames,
            chordSlices = listOf(ChordSlice(0.0, warmupDur, 1, 0.0, warmupChord, warmupPartMap)),
            onsetTimesSec = doubleArrayOf(0.0),
            measureOnsetTimesSec = mapOf(1 to 0.0)
        )
        val warmupAudio = AudioBuffer(wavetables[0].copyOf(sr), sr, "warmup_1s.wav")
        analyzer.analyzeWithScore(warmupAudio, warmupScore, warmupTimeline)

        // 3. Benchmark end-to-end analyzeWithScore (< 10,000 ms)
        val startNs = System.nanoTime()
        val report = analyzer.analyzeWithScore(audio, score, timeline)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        println("300s/200-measure analyzeWithScore benchmark completed in $elapsedMs ms (confidence=${report.alignmentConfidence})")
        assertEquals(totalMeasures, report.totalMeasures)
        assertTrue("Expected alignmentConfidence > 0.70, was ${report.alignmentConfidence}", report.alignmentConfidence > 0.70f)
        assertTrue("Expected elapsedMs < 10000 ms, took $elapsedMs ms", elapsedMs < 10_000L)
    }
}
