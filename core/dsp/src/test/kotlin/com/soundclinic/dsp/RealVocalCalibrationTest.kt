package com.soundclinic.dsp

import com.soundclinic.model.AnalysisConfig
import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.ChordSlice
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class RealVocalCalibrationTest {

    private fun buildChroma(pitches: IntArray): FloatArray {
        val c = FloatArray(12)
        for (p in pitches) c[p % 12] += 1f
        var sq = 0f
        for (v in c) sq += v * v
        if (sq > 0f) {
            val inv = 1f / sqrt(sq)
            for (i in 0 until 12) c[i] *= inv
        }
        return c
    }

    private fun renderVocalTone(
        out: FloatArray,
        sampleRate: Int,
        startSec: Double,
        durationSec: Double,
        midiFloat: Double,
        amplitude: Double = 0.10,
        vibratoDepthCents: Double = 0.0,
        vibratoRateHz: Double = 5.5,
        scoopStartCents: Double = 0.0,
        scoopDurationSec: Double = 0.0
    ) {
        if (durationSec <= 0.02) return
        val startIdx = (startSec * sampleRate).toInt().coerceAtLeast(0)
        val len = (durationSec * sampleRate).toInt()
        val harmonics = doubleArrayOf(1.0, 0.70, 0.45, 0.25, 0.15)
        val scale = amplitude / harmonics.sum()
        val fadeSamples = (0.010 * sampleRate).toInt().coerceAtLeast(1)

        var phase = 0.0
        for (i in 0 until len) {
            val outIdx = startIdx + i
            if (outIdx >= out.size) break
            val t = i / sampleRate.toDouble()
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > len - fadeSamples -> (len - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val vibOffset = if (vibratoDepthCents != 0.0) {
                (vibratoDepthCents / 100.0) * sin(2.0 * PI * vibratoRateHz * t)
            } else {
                0.0
            }
            val scoopOffset = if (scoopDurationSec > 0.0 && t < scoopDurationSec) {
                (scoopStartCents / 100.0) * (1.0 - t / scoopDurationSec)
            } else {
                0.0
            }
            val instFreq = MusicTheoryUtil.midiToFreqHz(midiFloat + vibOffset + scoopOffset)
            phase += 2.0 * PI * instFreq / sampleRate.toDouble()
            var sum = 0.0
            for (h in harmonics.indices) {
                sum += harmonics[h] * sin((h + 1) * phase)
            }
            out[outIdx] += (scale * env * sum).toFloat()
        }
    }

    private fun applyRoomReverbAndBreath(pcm: FloatArray, sampleRate: Int, seed: Int = 7) {
        val rng = Random(seed)
        val d1 = (0.033 * sampleRate).toInt()
        val d2 = (0.067 * sampleRate).toInt()
        val dry = pcm.copyOf()
        for (i in pcm.indices) {
            var v = dry[i].toDouble()
            if (i >= d1) v += 0.16 * dry[i - d1]
            if (i >= d2) v += 0.09 * dry[i - d2]
            v += (rng.nextDouble() * 2.0 - 1.0) * 0.0025
            pcm[i] = v.toFloat()
        }
    }

    private fun buildScoreBundle(
        partNames: List<String>,
        measures: List<MeasureInfo>,
        sliceSpecs: List<Triple<MeasureInfo, Double, Pair<Double, IntArray>>>,
        partPitchAssigner: (Int, IntArray) -> Map<Int, List<String>>
    ): Pair<ScoreDocument, ScoreReferenceTimeline> {
        val parts = partNames.mapIndexed { idx, name ->
            ScorePart(id = "P${idx + 1}", name = name, shortName = name.take(2), midiChannel = idx)
        }
        val notes = ArrayList<NoteEvent>()
        val slices = ArrayList<ChordSlice>()
        val onsets = ArrayList<Double>()

        for ((measure, startOffsetSec, durAndPitches) in sliceSpecs) {
            val (durSec, pitches) = durAndPitches
            val absStart = measure.startSec + startOffsetSec
            val beatInMeasure = startOffsetSec / (measure.durationSec / measure.timeSignature.beatsPerMeasure)
            onsets.add(absStart)
            val byPitch = partPitchAssigner(measure.number, pitches)
            val idByPitch = LinkedHashMap<Int, List<String>>()
            for ((pitch, pNames) in byPitch) {
                val pIds = pNames.map { pn -> parts.first { it.name == pn }.id }
                idByPitch[pitch] = pIds
                for (pid in pIds) {
                    notes.add(
                        NoteEvent(
                            partId = pid,
                            measureNumber = measure.number,
                            beatInMeasure = beatInMeasure,
                            startSec = absStart,
                            durationSec = durSec,
                            midiPitch = pitch
                        )
                    )
                }
            }
            slices.add(
                ChordSlice(
                    startSec = absStart,
                    endSec = absStart + durSec,
                    measureNumber = measure.number,
                    beatInMeasure = beatInMeasure,
                    expectedPitches = pitches.distinct().sorted().toIntArray(),
                    partByPitch = idByPitch
                )
            )
        }

        val totalDur = measures.sumOf { it.durationSec }
        val hopSec = 0.10
        val numFrames = ceil(totalDur / hopSec).toInt()
        val frames = (0 until numFrames).map { f ->
            val t = f * hopSec
            val slice = slices.firstOrNull { t >= it.startSec - 1e-6 && t < it.endSec - 1e-6 } ?: slices.last()
            val measure = measures.first { it.number == slice.measureNumber }
            ScoreTimelineFrame(
                timeSec = t,
                measureNumber = measure.number,
                beatInMeasure = ((t - measure.startSec) / (measure.durationSec / measure.timeSignature.beatsPerMeasure)).coerceAtLeast(0.0),
                chroma = buildChroma(slice.expectedPitches),
                activeMidiPitches = slice.expectedPitches,
                isAllRest = false
            )
        }

        val score = ScoreDocument(
            title = "Real Vocal Calibration",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = notes,
            totalDurationSec = totalDur
        )
        val timeline = ScoreReferenceTimeline(
            hopSec = hopSec,
            frames = frames,
            chordSlices = slices,
            onsetTimesSec = onsets.toDoubleArray(),
            measureOnsetTimesSec = measures.associate { it.number to it.startSec }
        )
        return score to timeline
    }

    @Test
    fun `fast 185 BPM 8th-note 7-voice progression produces zero false wrong tones and missing tones`() {
        val sr = 16000
        val bpm = 185.0
        val quarterSec = 60.0 / bpm
        val eighthSec = quarterSec * 0.5 // ~162.16 ms
        val measureDur = quarterSec * 4.0 // ~1.2973 s
        val measureCount = 12
        val partNames = listOf("Lead", "1st-1", "1st-2", "2nd", "3rd-1", "3rd-2", "Bass")

        val measures = (1..measureCount).map { m ->
            MeasureInfo(
                number = m,
                startSec = (m - 1) * measureDur,
                durationSec = measureDur,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = bpm,
                keyFifths = -2 // Bb major
            )
        }

        // 7-voice chords with octave doublings and fast 8th-note + dotted-quarter/quarter motion
        val pattern = listOf(
            eighthSec * 2.0 to intArrayOf(46, 53, 58, 62, 65), // Bb major
            eighthSec * 1.0 to intArrayOf(46, 51, 58, 63, 67), // Eb/Bb 8th passing
            eighthSec * 1.0 to intArrayOf(46, 53, 58, 62, 65), // Bb 8th
            eighthSec * 1.0 to intArrayOf(48, 55, 60, 63, 67), // Cm7 8th
            eighthSec * 1.0 to intArrayOf(45, 53, 57, 60, 65), // F/A 8th
            eighthSec * 2.0 to intArrayOf(46, 53, 58, 62, 65)  // Bb quarter
        )

        val sliceSpecs = ArrayList<Triple<MeasureInfo, Double, Pair<Double, IntArray>>>()
        for (m in measures) {
            var offset = 0.0
            for ((dur, pitches) in pattern) {
                sliceSpecs.add(Triple(m, offset, dur to pitches))
                offset += dur
            }
        }

        val (score, timeline) = buildScoreBundle(partNames, measures, sliceSpecs) { _, pitches ->
            mapOf(
                pitches[0] to listOf("Bass"),
                pitches[1] to listOf("3rd-2"),
                pitches[2] to listOf("3rd-1", "2nd"),
                pitches[3] to listOf("1st-2"),
                pitches[4] to listOf("1st-1", "Lead")
            )
        }

        val pcm = FloatArray((score.totalDurationSec * sr + sr).toInt())
        for (slice in timeline.chordSlices) {
            for (p in slice.expectedPitches) {
                renderVocalTone(
                    out = pcm,
                    sampleRate = sr,
                    startSec = slice.startSec,
                    durationSec = (slice.endSec - slice.startSec) - 0.008,
                    midiFloat = p.toDouble(),
                    amplitude = 0.09
                )
            }
        }
        applyRoomReverbAndBreath(pcm, sr)

        val report = SoundClinicAnalyzer().analyzeWithScore(
            AudioBuffer(pcm, sr, "fast_185bpm_7voice.wav"),
            score,
            timeline
        )

        assertTrue("Expected high confidence > 0.70, was ${report.alignmentConfidence}", report.alignmentConfidence > 0.70f)
        val wrongTones = report.issues.filter { it.type == IssueType.HARMONY_WRONG_TONE }
        assertTrue("Expected 0 false HARMONY_WRONG_TONE on clean 185 BPM 7-voice progression, got $wrongTones", wrongTones.isEmpty())
        val missingTones = report.issues.filter { it.type == IssueType.HARMONY_MISSING_TONE }
        assertTrue("Expected 0 false HARMONY_MISSING_TONE, got $missingTones", missingTones.isEmpty())
    }

    @Test
    fun `flat key signature Bb major formats diagnostic notes with Bb and Eb instead of sharps`() {
        val sr = 16000
        val bpm = 100.0
        val measureDur = 2.4 // 4/4 at 100 BPM
        val partNames = listOf("Soprano", "Alto", "Tenor", "Bass")

        val measures = (1..4).map { m ->
            MeasureInfo(
                number = m,
                startSec = (m - 1) * measureDur,
                durationSec = measureDur,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = bpm,
                keyFifths = -2 // Bb major
            )
        }

        // Distinct chords per measure so DTW aligns measure boundaries unambiguously
        // m1: Bb [46, 53, 58, 62]
        // m2: Gm [43, 50, 58, 62] -> Alto Bb3 (58) sharp +32c
        // m3: Cm7 [48, 55, 58, 63] -> Soprano sings E4 (64) instead of Eb4 (63)
        // m4: Eb/Bb [46, 51, 55, 58] -> Tenor Eb3 (51) missing (unique pitch class Eb in chord)
        val sliceSpecs = listOf(
            Triple(measures[0], 0.0, measureDur to intArrayOf(46, 53, 58, 62)),
            Triple(measures[1], 0.0, measureDur to intArrayOf(43, 50, 58, 62)),
            Triple(measures[2], 0.0, measureDur to intArrayOf(48, 55, 58, 63)),
            Triple(measures[3], 0.0, measureDur to intArrayOf(46, 51, 55, 58))
        )

        val (score, timeline) = buildScoreBundle(partNames, measures, sliceSpecs) { _, pitches ->
            mapOf(
                pitches[0] to listOf("Bass"),
                pitches[1] to listOf("Tenor"),
                pitches[2] to listOf("Alto"),
                pitches[3] to listOf("Soprano")
            )
        }

        val pcm = FloatArray((score.totalDurationSec * sr + sr).toInt())
        for (slice in timeline.chordSlices) {
            val m = slice.measureNumber
            for (p in slice.expectedPitches) {
                if (m == 4 && p == 51) continue // Tenor missing Eb3 in m4
                val midi = when {
                    m == 2 && p == 58 -> 58.32 // Alto Bb3 sharp +32c
                    m == 3 && p == 63 -> 64.0  // Soprano sings E4 instead of Eb4
                    else -> p.toDouble()
                }
                renderVocalTone(pcm, sr, slice.startSec, measureDur - 0.06, midi, amplitude = 0.14)
            }
        }

        val report = SoundClinicAnalyzer().analyzeWithScore(
            AudioBuffer(pcm, sr, "bb_major_flats.wav"),
            score,
            timeline
        )

        val sharpBb = report.issues.firstOrNull { it.measureNumber == 2 && it.type == IssueType.HARMONY_SHARP }
        assertNotNull("Expected HARMONY_SHARP on Bb3 in measure 2, issues=${report.issues}", sharpBb)
        assertTrue("Expected B♭3 in detailJa, got ${sharpBb!!.detailJa}", sharpBb.detailJa.contains("B♭3"))
        assertFalse("Did not expect A#3 in detailJa, got ${sharpBb.detailJa}", sharpBb.detailJa.contains("A#3"))

        val wrongEb = report.issues.firstOrNull { it.measureNumber == 3 && it.type == IssueType.HARMONY_WRONG_TONE }
        assertNotNull("Expected HARMONY_WRONG_TONE in measure 3, issues=${report.issues}", wrongEb)
        assertTrue("Expected E♭4 in titleJa, got ${wrongEb!!.titleJa}", wrongEb.titleJa.contains("E♭4"))
        assertFalse("Did not expect D#4 in titleJa, got ${wrongEb.titleJa}", wrongEb.titleJa.contains("D#4"))

        val missingEb = report.issues.firstOrNull { it.measureNumber == 4 && it.type == IssueType.HARMONY_MISSING_TONE }
        assertNotNull("Expected HARMONY_MISSING_TONE in measure 4, issues=${report.issues}", missingEb)
        assertTrue("Expected E♭3 in titleJa, got ${missingEb!!.titleJa}", missingEb.titleJa.contains("E♭3"))
        assertFalse("Did not expect D#3 in titleJa, got ${missingEb.titleJa}", missingEb.titleJa.contains("D#3"))
    }

    @Test
    fun `per-measure prioritization caps harmony slice issues to top 4 beat-diverse and rhythm onset-spread issues to top 1`() {
        val sr = 16000
        val bpm = 40.0 // 1 beat = 1.5 s, 4/4 measure = 6.0 s -> 5 distinct 1.2s sustained slices inside Measure 1!
        val measureDur = 6.0
        val partNames = listOf("Bass", "Tenor", "Alto", "Soprano")
        val measures = listOf(
            MeasureInfo(1, 0.0, measureDur, TimeSignature(4, 4), bpm),
            MeasureInfo(2, measureDur, measureDur, TimeSignature(4, 4), bpm)
        )

        // 5 slices in Measure 1 (1.2s each) + 1 clean slice in Measure 2
        val sliceSpecs = listOf(
            Triple(measures[0], 0.0, 1.2 to intArrayOf(48, 55, 60, 64)),
            Triple(measures[0], 1.2, 1.2 to intArrayOf(41, 48, 57, 65)),
            Triple(measures[0], 2.4, 1.2 to intArrayOf(43, 50, 59, 62)),
            Triple(measures[0], 3.6, 1.2 to intArrayOf(45, 52, 57, 64)),
            Triple(measures[0], 4.8, 1.2 to intArrayOf(48, 55, 60, 64)),
            Triple(measures[1], 0.0, measureDur to intArrayOf(48, 55, 60, 64))
        )

        val (score, timeline) = buildScoreBundle(partNames, measures, sliceSpecs) { _, pitches ->
            mapOf(
                pitches[0] to listOf("Bass"),
                pitches[1] to listOf("Tenor"),
                pitches[2] to listOf("Alto"),
                pitches[3] to listOf("Soprano")
            )
        }

        val pcm = FloatArray((score.totalDurationSec * sr + sr).toInt())
        val m1Slices = timeline.chordSlices.filter { it.measureNumber == 1 }
        // Slice 0: wrong tone Soprano (+2st) + stagger 90ms (spread)
        m1Slices[0].expectedPitches.forEachIndexed { idx, p ->
            val st = idx * 0.030
            renderVocalTone(pcm, sr, 0.0 + st, 1.12 - st, if (idx == 3) p + 2.0 else p.toDouble(), amplitude = 0.14)
        }
        // Slice 1: missing Tenor (48) + wrong tone Soprano (+2st) -> Wait: Tenor missing in Slice 1, wrong tone in Slice 2
        for (p in m1Slices[1].expectedPitches) {
            if (p == 48) continue
            renderVocalTone(pcm, sr, 1.2, 1.12, p.toDouble(), amplitude = 0.14)
        }
        // Slice 2: wrong tone Soprano (+2st) + late onset +100ms
        for ((idx, p) in m1Slices[2].expectedPitches.withIndex()) {
            renderVocalTone(pcm, sr, 2.4 + 0.100, 1.02, if (idx == 3) p + 2.0 else p.toDouble(), amplitude = 0.14)
        }
        // Slice 3: Alto flat -30c
        for ((idx, p) in m1Slices[3].expectedPitches.withIndex()) {
            renderVocalTone(pcm, sr, 3.6, 1.12, if (idx == 2) p - 0.30 else p.toDouble(), amplitude = 0.14)
        }
        // Slice 4: Bass sharp +32c + early onset -90ms
        for ((idx, p) in m1Slices[4].expectedPitches.withIndex()) {
            renderVocalTone(pcm, sr, 4.8 - 0.090, 1.12, if (idx == 0) p + 0.32 else p.toDouble(), amplitude = 0.14)
        }
        // Measure 2: clean
        for (p in timeline.chordSlices.last().expectedPitches) {
            renderVocalTone(pcm, sr, measureDur, measureDur - 0.05, p.toDouble(), amplitude = 0.14)
        }

        val audio = AudioBuffer(pcm, sr, "cap_test.wav")
        val salience = PitchSalienceExtractor().extract(audio)
        val onset = PercussiveOnsetDetector().extract(audio)
        val identityTimes = (0..120).map { it * 0.1 }.toDoubleArray()
        val snappedOnsets = listOf(
            SnappedOnset(0.0, 0.0, 0.01, 10.0, 1, 0.0, 5.0f),
            SnappedOnset(2.4, 2.4, 2.50, 100.0, 1, 1.6, 5.0f),
            SnappedOnset(4.8, 4.8, 4.71, -90.0, 1, 3.2, 5.0f)
        )
        val alignment = AlignmentResult(
            alignmentCurve = emptyList(),
            alignmentConfidence = 0.95f,
            measureLocalBpm = mapOf(1 to 40.0, 2 to 40.0),
            snappedOnsets = snappedOnsets,
            scoreTimes = identityTimes,
            audioTimes = identityTimes,
            gridTimes = identityTimes
        )

        val harmonyResult = HarmonyDeviationDetector().detect(score, timeline, alignment, salience, AnalysisConfig())
        val m1HarmonySliceIssues = harmonyResult.issues.filter {
            it.measureNumber == 1 && it.type != IssueType.HARMONY_CHORD_DRIFT
        }
        assertEquals(
            "Expected top-4 beat-diverse cap in Measure 1, got $m1HarmonySliceIssues",
            4,
            m1HarmonySliceIssues.size
        )
        assertEquals(
            "Expected 2 CRITICAL wrong-tone issues retained among top-4 beat-diverse issues, got $m1HarmonySliceIssues",
            2,
            m1HarmonySliceIssues.count { it.severity == IssueSeverity.CRITICAL && it.type == IssueType.HARMONY_WRONG_TONE }
        )

        val rhythmIssues = RhythmDeviationDetector().detect(score, alignment, onset, salience, AnalysisConfig())
        val m1RhythmOnsetSpread = rhythmIssues.filter {
            it.measureNumber == 1 && it.type != IssueType.RHYTHM_RUSHING && it.type != IssueType.RHYTHM_DRAGGING
        }
        assertEquals(
            "Expected top-1 onset/spread cap in Measure 1, got $m1RhythmOnsetSpread",
            1,
            m1RhythmOnsetSpread.size
        )
        assertEquals(IssueType.RHYTHM_LATE_ONSET, m1RhythmOnsetSpread.first().type)
    }

    @Test
    fun `HARMONY_CHORD_DRIFT is preserved independently alongside top-4 per-measure slice cap`() {
        val sr = 16000
        val bpm = 40.0
        val measureDur = 6.0
        val partNames = listOf("Bass", "Tenor", "Alto", "Soprano")
        val measures = listOf(
            MeasureInfo(1, 0.0, measureDur, TimeSignature(4, 4), bpm),
            MeasureInfo(2, measureDur, measureDur, TimeSignature(4, 4), bpm),
            MeasureInfo(3, 2 * measureDur, measureDur, TimeSignature(4, 4), bpm)
        )
        val sliceSpecs = listOf(
            Triple(measures[0], 0.0, 2.0 to intArrayOf(48, 55, 60, 64)),
            Triple(measures[0], 2.0, 2.0 to intArrayOf(41, 48, 57, 65)),
            Triple(measures[0], 4.0, 2.0 to intArrayOf(43, 50, 59, 62)),
            Triple(measures[1], 0.0, measureDur to intArrayOf(48, 55, 60, 64)),
            Triple(measures[2], 0.0, measureDur to intArrayOf(41, 48, 57, 65))
        )
        val (score, timeline) = buildScoreBundle(partNames, measures, sliceSpecs) { _, pitches ->
            mapOf(
                pitches[0] to listOf("Bass"),
                pitches[1] to listOf("Tenor"),
                pitches[2] to listOf("Alto"),
                pitches[3] to listOf("Soprano")
            )
        }

        val pcm = FloatArray((score.totalDurationSec * sr + sr).toInt())
        // Entire choir drifts -25c across measures 1..3, plus 3 distinct wrong tones inside Measure 1
        for (slice in timeline.chordSlices) {
            val dur = (slice.endSec - slice.startSec) - 0.05
            for ((idx, p) in slice.expectedPitches.withIndex()) {
                val midi = if (slice.measureNumber == 1 && idx == 3) p + 2.0 - 0.25 else p - 0.25
                renderVocalTone(pcm, sr, slice.startSec, dur, midi, amplitude = 0.14)
            }
        }

        val audio = AudioBuffer(pcm, sr, "drift_plus_cap.wav")
        val salience = PitchSalienceExtractor().extract(audio)
        val identityTimes = (0..180).map { it * 0.1 }.toDoubleArray()
        val alignment = AlignmentResult(
            alignmentCurve = emptyList(),
            alignmentConfidence = 0.95f,
            measureLocalBpm = mapOf(1 to 40.0, 2 to 40.0, 3 to 40.0),
            snappedOnsets = emptyList(),
            scoreTimes = identityTimes,
            audioTimes = identityTimes,
            gridTimes = identityTimes
        )

        val harmonyResult = HarmonyDeviationDetector().detect(score, timeline, alignment, salience, AnalysisConfig())
        val m1Drift = harmonyResult.issues.filter { it.measureNumber == 1 && it.type == IssueType.HARMONY_CHORD_DRIFT }
        val m1Slice = harmonyResult.issues.filter { it.measureNumber == 1 && it.type != IssueType.HARMONY_CHORD_DRIFT }
        assertEquals("Expected section-level HARMONY_CHORD_DRIFT starting at measure 1", 1, m1Drift.size)
        assertEquals("Expected top-4 beat-diverse slice issues retained alongside drift in measure 1", 4, m1Slice.size)
        assertEquals(
            "Expected CRITICAL wrong-tone beats retained in measure 1",
            2,
            m1Slice.count { it.severity == IssueSeverity.CRITICAL && it.type == IssueType.HARMONY_WRONG_TONE }
        )
    }

    @Test
    fun `robust averageBpm remains within 185 plus-minus 3 BPM despite 260 BPM outlier measures`() {
        // 1. Direct trimmed/median estimator test (18 measures at 185 BPM + 2 outliers at 260 BPM)
        val rawBpms = List(18) { 185.0 } + listOf(260.0, 260.0)
        val robust = SoundClinicAnalyzer.robustMedianOrTrimmedMean(rawBpms)
        assertNotNull(robust)
        assertTrue("Expected robust BPM in 182..188, was $robust", robust!! in 182.0..188.0)

        // 2. End-to-end analyzeWithScore test with 20 measures at 185 BPM where 2 measures rush to ~260 BPM
        val sr = 16000
        val bpm = 185.0
        val measureDur = 240.0 / bpm // 1.2973 s
        val measureCount = 20
        val partNames = listOf("Bass", "Tenor", "Alto", "Lead")
        val measures = (1..measureCount).map { m ->
            MeasureInfo(m, (m - 1) * measureDur, measureDur, TimeSignature(4, 4), bpm, keyFifths = -2)
        }
        val chords = arrayOf(
            intArrayOf(46, 53, 58, 62),
            intArrayOf(43, 51, 58, 63),
            intArrayOf(48, 55, 60, 63),
            intArrayOf(45, 53, 57, 65)
        )
        val sliceSpecs = measures.map { m ->
            Triple(m, 0.0, measureDur to chords[(m.number - 1) % chords.size])
        }
        val (score, timeline) = buildScoreBundle(partNames, measures, sliceSpecs) { _, pitches ->
            mapOf(
                pitches[0] to listOf("Bass"),
                pitches[1] to listOf("Tenor"),
                pitches[2] to listOf("Alto"),
                pitches[3] to listOf("Lead")
            )
        }

        // Render audio with measures 5 and 14 warped to ~260 BPM (duration factor 185/260)
        var tAudio = 0.0
        val audioSpans = measures.map { m ->
            val localMul = if (m.number == 5 || m.number == 14) 260.0 / 185.0 else 1.0
            val dur = measureDur / localMul
            val span = tAudio to dur
            tAudio += dur
            span
        }
        val pcm = FloatArray(((tAudio + 0.5) * sr).toInt())
        for (i in measures.indices) {
            val (aStart, aDur) = audioSpans[i]
            val chord = chords[i % chords.size]
            for (p in chord) {
                renderVocalTone(pcm, sr, aStart, aDur - 0.03, p.toDouble(), amplitude = 0.14)
            }
        }

        val report = SoundClinicAnalyzer().analyzeWithScore(
            AudioBuffer(pcm, sr, "185bpm_with_outliers.wav"),
            score,
            timeline
        )
        assertNotNull(report.averageBpm)
        assertTrue(
            "Expected averageBpm within 185 ± 3 BPM, was ${report.averageBpm}",
            abs(report.averageBpm!! - 185.0) <= 3.0
        )
    }

    @Test
    fun `intonation stability gate suppresses wide vibrato and pitch scoop while keeping steady detuning`() {
        val sr = 16000
        val bpm = 120.0
        val measureDur = 2.0
        val partNames = listOf("Bass", "Tenor", "Alto", "Lead")
        val measures = (1..4).map { m ->
            MeasureInfo(m, (m - 1) * measureDur, measureDur, TimeSignature(4, 4), bpm)
        }
        val chords = arrayOf(
            intArrayOf(48, 55, 60, 64), // m1: C
            intArrayOf(41, 48, 57, 65), // m2: F
            intArrayOf(43, 50, 59, 62), // m3: G
            intArrayOf(45, 52, 57, 64)  // m4: Am7
        )
        val sliceSpecs = measures.map { m -> Triple(m, 0.0, measureDur to chords[m.number - 1]) }
        val (score, timeline) = buildScoreBundle(partNames, measures, sliceSpecs) { _, pitches ->
            mapOf(
                pitches[0] to listOf("Bass"),
                pitches[1] to listOf("Tenor"),
                pitches[2] to listOf("Alto"),
                pitches[3] to listOf("Lead")
            )
        }

        val pcm = FloatArray((score.totalDurationSec * sr + sr).toInt())
        for (m in measures) {
            val chord = chords[m.number - 1]
            for ((idx, p) in chord.withIndex()) {
                when {
                    // Measure 2: Lead (F4=65) steady +32c sharp
                    m.number == 2 && idx == 3 -> renderVocalTone(
                        pcm, sr, m.startSec, measureDur - 0.05, p + 0.32, amplitude = 0.14
                    )
                    // Measure 3: Lead (D4=62) wide pitch scoop (+65c -> 0c over 1.2s)
                    m.number == 3 && idx == 3 -> renderVocalTone(
                        pcm, sr, m.startSec, measureDur - 0.05, p.toDouble(), amplitude = 0.14,
                        scoopStartCents = 65.0, scoopDurationSec = 1.2
                    )
                    // Measure 4: Lead (E4=64) wide +-45c vibrato centered at +26c (unstable pitch across frames)
                    m.number == 4 && idx == 3 -> renderVocalTone(
                        pcm, sr, m.startSec, measureDur - 0.05, p + 0.26, amplitude = 0.14,
                        vibratoDepthCents = 45.0, vibratoRateHz = 5.5
                    )
                    else -> renderVocalTone(pcm, sr, m.startSec, measureDur - 0.05, p.toDouble(), amplitude = 0.14)
                }
            }
        }

        val report = SoundClinicAnalyzer().analyzeWithScore(
            AudioBuffer(pcm, sr, "vibrato_stability.wav"),
            score,
            timeline
        )

        val steadySharp = report.issues.filter { it.measureNumber == 2 && it.type == IssueType.HARMONY_SHARP }
        assertTrue("Expected steady +32c sharp detected in Measure 2; issues=${report.issues}", steadySharp.isNotEmpty())

        val unstableFalseIssues = report.issues.filter {
            (it.measureNumber == 3 || it.measureNumber == 4) &&
                (it.type == IssueType.HARMONY_SHARP || it.type == IssueType.HARMONY_FLAT)
        }
        assertTrue(
            "Expected wide scoop/vibrato in Measures 3-4 to be suppressed by stability gate, got $unstableFalseIssues",
            unstableFalseIssues.isEmpty()
        )
    }

    @Test
    fun `passesNeighborBleedCheck rejects silent unvoiced bleed-free frames with zero salience`() {
        val detector = HarmonyDeviationDetector()
        val numFrames = 40
        val hopSec = 0.025
        val salienceBuf = FloatArray(numFrames * PitchSalienceExtractor.NUM_CENT_BINS) // all 0f (unvoiced/silent)
        val directBuf = FloatArray(numFrames * PitchSalienceExtractor.NUM_SEMITONES) // all 0f
        val rmsBuf = FloatArray(numFrames) { 0.05f } // breath/noise RMS above threshold
        val salience = PitchSalienceResult(
            numFrames = numFrames,
            hopSec = hopSec,
            salience = salienceBuf,
            directSemitoneEnergy = directBuf,
            directPeakOffsetCents = ByteArray(numFrames * PitchSalienceExtractor.NUM_SEMITONES) {
                PitchSalienceExtractor.NO_DIRECT_PEAK
            },
            frameRms = rmsBuf
        )

        val obsMidi = 65 // F4 (present in neighbor slice 0, wrong tone candidate in slice 1)
        val obsBin = (obsMidi - PitchSalienceExtractor.BASE_MIDI) * 10
        val slices = listOf(
            ChordSlice(0.0, 0.25, 1, 0.0, intArrayOf(65), mapOf(65 to listOf("P1"))),
            ChordSlice(0.25, 1.0, 1, 1.0, intArrayOf(60), mapOf(60 to listOf("P1")))
        )
        val starts = doubleArrayOf(0.0, 0.25)
        val ends = doubleArrayOf(0.25, 1.0)
        // Active frames include bleed-free interior (t >= 0.43s -> frames 18..35)
        val activeFrames = (10..35).toList()
        val bfSal = FloatArray(PitchSalienceExtractor.NUM_CENT_BINS)
        val bfDir = FloatArray(PitchSalienceExtractor.NUM_SEMITONES)

        val unvoicedPass = detector.passesNeighborBleedCheck(
            obsCents = obsMidi * 100.0,
            obsMidiInt = obsMidi,
            obsMidiFloat = obsMidi.toDouble(),
            bin = obsBin,
            expected = intArrayOf(60),
            neighborIndices = listOf(0),
            slices = slices,
            sliceAudioStarts = starts,
            sliceAudioEnds = ends,
            activeFrames = activeFrames,
            salience = salience,
            bleedFreeAvgSalience = bfSal,
            bleedFreeAvgDirect = bfDir
        )
        assertFalse(
            "Zero-salience unvoiced bleed-free frames must never fail-open (0f >= 0f)",
            unvoicedPass
        )

        // Contrast: when bleed-free frames carry real sustained salience & direct energy, check passes
        for (f in 18..35) {
            salienceBuf[f * PitchSalienceExtractor.NUM_CENT_BINS + obsBin] = 0.8f
            directBuf[f * PitchSalienceExtractor.NUM_SEMITONES + (obsMidi - PitchSalienceExtractor.BASE_MIDI)] = 0.6f
        }
        val voicedPass = detector.passesNeighborBleedCheck(
            obsCents = obsMidi * 100.0,
            obsMidiInt = obsMidi,
            obsMidiFloat = obsMidi.toDouble(),
            bin = obsBin,
            expected = intArrayOf(60),
            neighborIndices = listOf(0),
            slices = slices,
            sliceAudioStarts = starts,
            sliceAudioEnds = ends,
            activeFrames = activeFrames,
            salience = salience,
            bleedFreeAvgSalience = bfSal,
            bleedFreeAvgDirect = bfDir
        )
        assertTrue("Sustained wrong tone in bleed-free interior should pass bleed check", voicedPass)
    }

    @Test
    fun `passesIntonationStabilityGate rejects NaN and non-finite frame deviations`() {
        val detector = HarmonyDeviationDetector()
        assertTrue(
            "Clean steady detuning should pass stability gate",
            detector.passesIntonationStabilityGate(listOf(30.0, 31.0, 29.0, 30.5, 31.0), 30.2)
        )
        assertFalse(
            "NaN element in frameDevs must be rejected",
            detector.passesIntonationStabilityGate(listOf(30.0, Double.NaN, 31.0, 29.5, 30.0), 30.0)
        )
        assertFalse(
            "Infinite element in frameDevs must be rejected",
            detector.passesIntonationStabilityGate(listOf(30.0, Double.POSITIVE_INFINITY, 31.0, 29.5), 30.0)
        )
        assertFalse(
            "Non-finite devCents must be rejected",
            detector.passesIntonationStabilityGate(listOf(30.0, 31.0, 29.0, 30.5), Double.NaN)
        )
    }

    @Test
    fun `measureOdfSpreadMs safely returns zero when hopSec is non-positive or non-finite`() {
        val detector = RhythmDeviationDetector()
        val odf = floatArrayOf(0.0f, 0.5f, 1.0f, 0.8f, 0.4f, 0.0f)

        assertEquals(0.0, detector.measureOdfSpreadMs(odf, 0.0, 0.0, 0.1, 0.2f)!!, 1e-9)
        assertEquals(0.0, detector.measureOdfSpreadMs(odf, -0.01, 0.0, 0.1, 0.2f)!!, 1e-9)
        assertEquals(0.0, detector.measureOdfSpreadMs(odf, Double.NaN, 0.0, 0.1, 0.2f)!!, 1e-9)
        assertEquals(0.0, detector.measureOdfSpreadMs(odf, Double.POSITIVE_INFINITY, 0.0, 0.1, 0.2f)!!, 1e-9)
    }

    @Test
    fun `measureOdfSpreadMs suppresses room reverb decay tails while detecting staggered multi-voice attacks`() {
        val detector = RhythmDeviationDetector()
        val hopSec = 0.010 // 10ms frames

        // 1. Tight attack at t=0.20s (frame 20) followed by a natural room reverb tail (0.32..0.20 * peak)
        val reverbOdf = FloatArray(50)
        reverbOdf[19] = 0.9f
        reverbOdf[20] = 2.5f // peak
        reverbOdf[21] = 1.4f
        reverbOdf[22] = 0.80f // 32% < 35% threshold
        for (f in 23..32) {
            reverbOdf[f] = 0.72f - (f - 23) * 0.04f // room decay tail
        }
        val reverbSpread = detector.measureOdfSpreadMs(reverbOdf, hopSec, 0.10, 0.30, 0.35f)
        assertNotNull(reverbSpread)
        assertTrue(
            "Room reverb tail must remain well below SPREAD_WARN_MS (50ms), was $reverbSpread",
            reverbSpread!! < RhythmDeviationDetector.SPREAD_WARN_MS
        )

        // 2. Non-finite ODF entries inside cluster must be safely ignored without returning NaN
        val nanOdf = reverbOdf.copyOf()
        nanOdf[21] = Float.NaN
        nanOdf[22] = Float.POSITIVE_INFINITY
        val nanSpread = detector.measureOdfSpreadMs(nanOdf, hopSec, 0.10, 0.30, 0.35f)
        assertNotNull(nanSpread)
        assertTrue("Expected finite spread with NaN/Inf frames, was $nanSpread", nanSpread!!.isFinite())

        // 3. Staggered 4-voice attack spanning ~75ms (frames 20, 22, 25, 28) still exceeds SPREAD_WARN_MS
        val staggeredOdf = FloatArray(50)
        staggeredOdf[19] = 0.6f
        staggeredOdf[20] = 2.0f
        staggeredOdf[21] = 1.1f
        staggeredOdf[22] = 1.8f
        staggeredOdf[23] = 1.0f
        staggeredOdf[24] = 1.2f
        staggeredOdf[25] = 1.7f
        staggeredOdf[26] = 0.9f
        staggeredOdf[27] = 1.4f
        staggeredOdf[28] = 1.5f
        val staggeredSpread = detector.measureOdfSpreadMs(staggeredOdf, hopSec, 0.10, 0.30, 0.35f)
        assertNotNull(staggeredSpread)
        assertTrue(
            "Staggered 75ms multi-voice attack must still exceed SPREAD_WARN_MS (50ms), was $staggeredSpread",
            staggeredSpread!! >= RhythmDeviationDetector.SPREAD_WARN_MS
        )
    }
}
