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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt

class HarmonyBeatAttributionAndContourTest {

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

    private fun renderTone(
        out: FloatArray,
        sampleRate: Int,
        startSec: Double,
        durationSec: Double,
        midiFloat: Double,
        amplitude: Double = 0.16
    ) {
        if (durationSec <= 0.02) return
        val startIdx = (startSec * sampleRate).toInt().coerceAtLeast(0)
        val count = (durationSec * sampleRate).toInt()
        val f0 = MusicTheoryUtil.midiToFreqHz(midiFloat)
        val harmonics = doubleArrayOf(1.0, 0.60, 0.35, 0.20, 0.12)
        val scale = amplitude / harmonics.sum()
        val fade = (0.010 * sampleRate).toInt().coerceAtLeast(1)
        for (i in 0 until count) {
            val idx = startIdx + i
            if (idx >= out.size) break
            val env = when {
                i < fade -> i.toDouble() / fade
                i > count - fade -> (count - i).toDouble() / fade
                else -> 1.0
            }
            val t = i / sampleRate.toDouble()
            var sum = 0.0
            for (h in harmonics.indices) {
                sum += harmonics[h] * sin(2.0 * PI * f0 * (h + 1) * t)
            }
            out[idx] += (scale * env * sum).toFloat()
        }
    }

    private fun buildIdentityAlignment(
        measures: List<MeasureInfo>,
        totalSec: Double
    ): AlignmentResult {
        val n = ceil(totalSec / 0.1).toInt().coerceAtLeast(2)
        val times = DoubleArray(n + 1) { it * 0.1 }
        return AlignmentResult(
            alignmentCurve = emptyList(),
            alignmentConfidence = 0.95f,
            measureLocalBpm = measures.associate { it.number to it.tempoBpm },
            snappedOnsets = emptyList(),
            scoreTimes = times,
            audioTimes = times,
            gridTimes = times
        )
    }

    private fun buildSimpleScore(
        measures: List<MeasureInfo>,
        partNames: List<String>,
        sliceSpecs: List<Triple<MeasureInfo, Double, Pair<Double, IntArray>>>,
        pitchAssigner: (Int, IntArray) -> Map<Int, List<String>>
    ): Pair<ScoreDocument, ScoreReferenceTimeline> {
        val parts = partNames.mapIndexed { idx, name ->
            ScorePart(id = "P${idx + 1}", name = name, shortName = name.take(1), midiChannel = idx)
        }
        val notes = ArrayList<NoteEvent>()
        val slices = ArrayList<ChordSlice>()
        val onsets = ArrayList<Double>()

        for ((m, relStartSec, durAndPitches) in sliceSpecs) {
            val (durSec, pitches) = durAndPitches
            val absStart = m.startSec + relStartSec
            val beatInM = relStartSec / (m.durationSec / m.timeSignature.beatsPerMeasure)
            onsets.add(absStart)
            val assign = pitchAssigner(m.number, pitches)
            val idMap = LinkedHashMap<Int, List<String>>()
            for ((pitch, pNames) in assign) {
                val pIds = pNames.map { pn -> parts.first { it.name == pn }.id }
                idMap[pitch] = pIds
                for (pid in pIds) {
                    notes.add(NoteEvent(pid, m.number, beatInM, absStart, durSec, pitch))
                }
            }
            slices.add(
                ChordSlice(
                    startSec = absStart,
                    endSec = absStart + durSec,
                    measureNumber = m.number,
                    beatInMeasure = beatInM,
                    expectedPitches = pitches.distinct().sorted().toIntArray(),
                    partByPitch = idMap
                )
            )
        }

        val totalDur = measures.sumOf { it.durationSec }
        val hop = 0.10
        val numFrames = ceil(totalDur / hop).toInt()
        val frames = (0 until numFrames).map { f ->
            val t = f * hop
            val slice = slices.firstOrNull { t >= it.startSec - 1e-6 && t < it.endSec - 1e-6 }
            val measure = if (slice != null) {
                measures.first { it.number == slice.measureNumber }
            } else {
                measures.firstOrNull { t >= it.startSec - 1e-6 && t < (it.startSec + it.durationSec) - 1e-6 } ?: measures.last()
            }
            ScoreTimelineFrame(
                timeSec = t,
                measureNumber = measure.number,
                beatInMeasure = ((t - measure.startSec) / (measure.durationSec / measure.timeSignature.beatsPerMeasure)).coerceAtLeast(0.0),
                chroma = if (slice != null) buildChroma(slice.expectedPitches) else FloatArray(12),
                activeMidiPitches = slice?.expectedPitches ?: IntArray(0),
                isAllRest = slice == null
            )
        }

        val score = ScoreDocument(
            title = "Harmony Beat Attribution Test",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = notes,
            totalDurationSec = totalDur
        )
        val timeline = ScoreReferenceTimeline(
            hopSec = hop,
            frames = frames,
            chordSlices = slices,
            onsetTimesSec = onsets.toDoubleArray(),
            measureOnsetTimesSec = measures.associate { it.number to it.startSec }
        )
        return score to timeline
    }

    @Test
    fun `beat 2 and beat 4 chord faults are detected on true beats even when beat 1 also has multiple faults`() {
        val sr = 16000
        val bpm = 60.0 // 1 beat = 1.0 s, 4/4 measure = 4.0 s
        val measureDur = 4.0
        val partNames = listOf("Bass", "Tenor", "Alto", "Soprano")
        val measures = listOf(
            MeasureInfo(1, 0.0, measureDur, TimeSignature(4, 4), bpm),
            MeasureInfo(2, measureDur, measureDur, TimeSignature(4, 4), bpm)
        )

        // Measure 1 has 4 distinct 1-beat chord slices (Beat 1, Beat 2, Beat 3, Beat 4)
        val sliceSpecs = listOf(
            Triple(measures[0], 0.0, 1.0 to intArrayOf(48, 55, 60, 64)), // Beat 1 (0.0)
            Triple(measures[0], 1.0, 1.0 to intArrayOf(41, 48, 57, 65)), // Beat 2 (1.0)
            Triple(measures[0], 2.0, 1.0 to intArrayOf(43, 50, 59, 62)), // Beat 3 (2.0) - clean
            Triple(measures[0], 3.0, 1.0 to intArrayOf(48, 55, 60, 64)), // Beat 4 (3.0)
            Triple(measures[1], 0.0, measureDur to intArrayOf(48, 55, 60, 64))
        )

        val (score, timeline) = buildSimpleScore(measures, partNames, sliceSpecs) { _, pitches ->
            mapOf(
                pitches[0] to listOf("Bass"),
                pitches[1] to listOf("Tenor"),
                pitches[2] to listOf("Alto"),
                pitches[3] to listOf("Soprano")
            )
        }

        val pcm = FloatArray((8.5 * sr).toInt())
        val m1Slices = timeline.chordSlices.filter { it.measureNumber == 1 }
        // Beat 1: TWO faults — Soprano wrong tone (+2st) AND Bass flat (-32c)
        for ((idx, p) in m1Slices[0].expectedPitches.withIndex()) {
            val midi = when (idx) {
                0 -> p - 0.32
                3 -> p + 2.0
                else -> p.toDouble()
            }
            renderTone(pcm, sr, 0.02, 0.94, midi)
        }
        // Beat 2: Alto sharp (+34c)
        for ((idx, p) in m1Slices[1].expectedPitches.withIndex()) {
            val midi = if (idx == 2) p + 0.34 else p.toDouble()
            renderTone(pcm, sr, 1.02, 0.94, midi)
        }
        // Beat 3: Clean
        for (p in m1Slices[2].expectedPitches) {
            renderTone(pcm, sr, 2.02, 0.94, p.toDouble())
        }
        // Beat 4: Soprano wrong tone (+2st)
        for ((idx, p) in m1Slices[3].expectedPitches.withIndex()) {
            val midi = if (idx == 3) p + 2.0 else p.toDouble()
            renderTone(pcm, sr, 3.02, 0.94, midi)
        }
        // Measure 2: Clean
        for (p in timeline.chordSlices.last().expectedPitches) {
            renderTone(pcm, sr, 4.02, 3.92, p.toDouble())
        }

        val salience = PitchSalienceExtractor().extract(AudioBuffer(pcm, sr, "multi_beat.wav"))
        val alignment = buildIdentityAlignment(measures, 8.0)
        val result = HarmonyDeviationDetector().detect(score, timeline, alignment, salience, AnalysisConfig())

        val m1Issues = result.issues.filter { it.measureNumber == 1 && it.type != IssueType.HARMONY_CHORD_DRIFT }
        assertTrue("Expected Beat 1 issue near 0.0, got $m1Issues", m1Issues.any { abs(it.beatInMeasure - 0.0) < 0.2 })
        val beat2Issues = m1Issues.filter { abs(it.beatInMeasure - 1.0) < 0.2 }
        assertTrue("Beat 2 fault must be reported on Beat 2 (not Beat 1 or suppressed); m1Issues=$m1Issues", beat2Issues.isNotEmpty())
        assertTrue("Expected 2/4拍目 in Beat 2 detailJa, got ${beat2Issues.map { it.detailJa }}", beat2Issues.any { it.detailJa.contains("2/4拍目") })

        val beat4Issues = m1Issues.filter { abs(it.beatInMeasure - 3.0) < 0.2 }
        assertTrue("Beat 4 fault must be reported on Beat 4 (not Beat 1 or suppressed); m1Issues=$m1Issues", beat4Issues.isNotEmpty())
        assertTrue("Expected 4/4拍目 in Beat 4 detailJa, got ${beat4Issues.map { it.detailJa }}", beat4Issues.any { it.detailJa.contains("4/4拍目") })
        assertTrue("All beatInMeasure must be strictly inside [0, 4.0)", result.issues.all { it.beatInMeasure in 0.0..<4.0 })
    }

    @Test
    fun `same-measure same-part same-pitch faults on beat 1 and beat 3 are not collapsed by coalesceSliceIssues`() {
        val sr = 16000
        val bpm = 60.0 // 1 beat = 1.0 s
        val measureDur = 4.0
        val partNames = listOf("Soprano")
        val measures = listOf(
            MeasureInfo(1, 0.0, measureDur, TimeSignature(4, 4), bpm),
            MeasureInfo(2, measureDur, measureDur, TimeSignature(4, 4), bpm)
        )
        // Beat 1: C4; Beat 2: D4 (clean); Beat 3: C4; Beat 4: E4 (clean)
        val sliceSpecs = listOf(
            Triple(measures[0], 0.0, 1.0 to intArrayOf(60)),
            Triple(measures[0], 1.0, 1.0 to intArrayOf(62)),
            Triple(measures[0], 2.0, 1.0 to intArrayOf(60)),
            Triple(measures[0], 3.0, 1.0 to intArrayOf(64)),
            Triple(measures[1], 0.0, measureDur to intArrayOf(60))
        )
        val (score, timeline) = buildSimpleScore(measures, partNames, sliceSpecs) { _, pitches ->
            mapOf(pitches[0] to listOf("Soprano"))
        }

        val pcm = FloatArray((8.5 * sr).toInt())
        renderTone(pcm, sr, 0.02, 0.94, 60.0 - 0.34) // Beat 1: C4 flat -34c
        renderTone(pcm, sr, 1.02, 0.94, 62.0)        // Beat 2: D4 clean
        renderTone(pcm, sr, 2.02, 0.94, 60.0 - 0.36) // Beat 3: C4 flat -36c
        renderTone(pcm, sr, 3.02, 0.94, 64.0)        // Beat 4: E4 clean
        renderTone(pcm, sr, 4.02, 3.92, 60.0)        // Measure 2: clean

        val salience = PitchSalienceExtractor().extract(AudioBuffer(pcm, sr, "coalesce_sep.wav"))
        val alignment = buildIdentityAlignment(measures, 8.0)
        val result = HarmonyDeviationDetector().detect(score, timeline, alignment, salience, AnalysisConfig())

        val m1Flats = result.issues.filter { it.measureNumber == 1 && it.type == IssueType.HARMONY_FLAT }
        assertEquals("Expected 2 separate HARMONY_FLAT issues on Beat 1 and Beat 3, got $m1Flats", 2, m1Flats.size)
        assertTrue(m1Flats.any { abs(it.beatInMeasure - 0.0) < 0.2 && it.detailJa.contains("1/4拍目") })
        assertTrue(m1Flats.any { abs(it.beatInMeasure - 2.0) < 0.2 && it.detailJa.contains("3/4拍目") })
    }

    @Test
    fun `sustained 4-beat chord starting in tune and going flat on beat 3 reports beat 3, while uniform flat keeps beat 1`() {
        val sr = 16000
        val bpm = 60.0 // 1 beat = 1.0 s -> 4.0 s sustained ChordSlice
        val measureDur = 4.0
        val partNames = listOf("Bass", "Tenor", "Alto", "Lead")
        val measures = listOf(
            MeasureInfo(1, 0.0, measureDur, TimeSignature(4, 4), bpm),
            MeasureInfo(2, measureDur, measureDur, TimeSignature(4, 4), bpm)
        )
        val sliceSpecs = listOf(
            Triple(measures[0], 0.0, measureDur to intArrayOf(48, 55, 60, 64)),
            Triple(measures[1], 0.0, measureDur to intArrayOf(41, 48, 57, 65))
        )
        val (score, timeline) = buildSimpleScore(measures, partNames, sliceSpecs) { _, pitches ->
            mapOf(
                pitches[0] to listOf("Bass"),
                pitches[1] to listOf("Tenor"),
                pitches[2] to listOf("Alto"),
                pitches[3] to listOf("Lead")
            )
        }

        // Case A: Sustained 4-beat chord in Measure 1 where Lead starts in-tune on Beats 1..2, goes -35c flat on Beats 3..4
        val pcmLateFlat = FloatArray((8.5 * sr).toInt())
        for (p in intArrayOf(48, 55, 60)) {
            renderTone(pcmLateFlat, sr, 0.02, 3.94, p.toDouble())
        }
        renderTone(pcmLateFlat, sr, 0.02, 1.96, 64.0)        // Beats 1..2: in tune
        renderTone(pcmLateFlat, sr, 2.00, 1.96, 64.0 - 0.35) // Beats 3..4: -35c flat!
        for (p in intArrayOf(41, 48, 57, 65)) {
            renderTone(pcmLateFlat, sr, 4.02, 3.94, p.toDouble())
        }

        val salLate = PitchSalienceExtractor().extract(AudioBuffer(pcmLateFlat, sr, "sustained_beat3_flat.wav"))
        val align = buildIdentityAlignment(measures, 8.0)
        val resLate = HarmonyDeviationDetector().detect(score, timeline, align, salLate, AnalysisConfig())

        val m1LeadFlat = resLate.issues.filter {
            it.measureNumber == 1 && it.type == IssueType.HARMONY_FLAT && "Lead" in it.attributedParts
        }
        assertTrue("Expected HARMONY_FLAT for Lead in Measure 1, got ${resLate.issues}", m1LeadFlat.isNotEmpty())
        assertTrue(
            "Expected sustained chord going flat on Beat 3 to report beatInMeasure ~ 2.0 (3/4拍目), got ${m1LeadFlat.map { it.beatInMeasure to it.detailJa }}",
            m1LeadFlat.any { it.beatInMeasure in 1.8..2.6 && it.detailJa.contains("3/4拍目") }
        )

        // Case B: Sustained 4-beat chord in Measure 1 where Lead starts in-tune on Beats 1..2, sings wrong tone +2st on Beats 3..4
        val pcmLateWrong = FloatArray((8.5 * sr).toInt())
        for (p in intArrayOf(48, 55, 60)) {
            renderTone(pcmLateWrong, sr, 0.02, 3.94, p.toDouble())
        }
        renderTone(pcmLateWrong, sr, 0.02, 1.96, 64.0) // Beats 1..2: E4
        renderTone(pcmLateWrong, sr, 2.00, 1.96, 66.0) // Beats 3..4: F#4 wrong tone
        for (p in intArrayOf(41, 48, 57, 65)) {
            renderTone(pcmLateWrong, sr, 4.02, 3.94, p.toDouble())
        }
        val salWrong = PitchSalienceExtractor().extract(AudioBuffer(pcmLateWrong, sr, "sustained_beat3_wrong.wav"))
        val resWrong = HarmonyDeviationDetector().detect(score, timeline, align, salWrong, AnalysisConfig())
        val m1Wrong = resWrong.issues.filter { it.measureNumber == 1 && it.type == IssueType.HARMONY_WRONG_TONE }
        assertTrue("Expected HARMONY_WRONG_TONE on Beat 3, got ${resWrong.issues}", m1Wrong.isNotEmpty())
        assertTrue(
            "Expected wrong tone on Beats 3..4 to report beatInMeasure ~ 2.0 (3/4拍目), got ${m1Wrong.map { it.beatInMeasure to it.detailJa }}",
            m1Wrong.any { it.beatInMeasure in 1.8..2.6 && it.detailJa.contains("3/4拍目") }
        )

        // Case C: Uniform -32c flat from Beat 1..4 keeps slice start beat (0.0 = 1/4拍目)
        val pcmUniform = FloatArray((8.5 * sr).toInt())
        for (p in intArrayOf(48, 55, 60)) {
            renderTone(pcmUniform, sr, 0.02, 3.94, p.toDouble())
        }
        renderTone(pcmUniform, sr, 0.02, 3.94, 64.0 - 0.32)
        for (p in intArrayOf(41, 48, 57, 65)) {
            renderTone(pcmUniform, sr, 4.02, 3.94, p.toDouble())
        }
        val salUni = PitchSalienceExtractor().extract(AudioBuffer(pcmUniform, sr, "uniform_flat.wav"))
        val resUni = HarmonyDeviationDetector().detect(score, timeline, align, salUni, AnalysisConfig())
        val m1Uni = resUni.issues.filter {
            it.measureNumber == 1 && it.type == IssueType.HARMONY_FLAT && "Lead" in it.attributedParts
        }
        assertTrue("Expected uniform flat in Measure 1, got ${resUni.issues}", m1Uni.isNotEmpty())
        assertEquals(0.0, m1Uni.first().beatInMeasure, 0.05)
        assertTrue(m1Uni.first().detailJa.contains("1/4拍目"))
        assertTrue(m1Uni.first().detailJa.contains("半音約"))
    }

    @Test
    fun `mixed high-low chord clash and bimodal unison split set isMixedHighLow and clear Japanese copy`() {
        val sr = 16000
        val bpm = 60.0
        val measureDur = 4.0
        val partNames = listOf("Bass", "Tenor", "Alto", "Soprano")
        val measures = listOf(
            MeasureInfo(1, 0.0, measureDur, TimeSignature(4, 4), bpm),
            MeasureInfo(2, measureDur, measureDur, TimeSignature(4, 4), bpm),
            MeasureInfo(3, 2 * measureDur, measureDur, TimeSignature(4, 4), bpm)
        )
        val sliceSpecs = listOf(
            Triple(measures[0], 0.0, measureDur to intArrayOf(48, 55, 60, 64)), // m1: 4-part chord
            Triple(measures[1], 0.0, measureDur to intArrayOf(60)),             // m2: unison C4
            Triple(measures[2], 0.0, measureDur to intArrayOf(48, 55, 60, 64))  // m3: clean control
        )
        val (score, timeline) = buildSimpleScore(measures, partNames, sliceSpecs) { mNum, pitches ->
            if (mNum == 2) {
                mapOf(60 to listOf("Soprano", "Alto"))
            } else {
                mapOf(
                    pitches[0] to listOf("Bass"),
                    pitches[1] to listOf("Tenor"),
                    pitches[2] to listOf("Alto"),
                    pitches[3] to listOf("Soprano")
                )
            }
        }

        val pcm = FloatArray((12.5 * sr).toInt())
        // Measure 1: Bass -35c flat AND Soprano +35c sharp simultaneously (mixed high+low chord clash)
        renderTone(pcm, sr, 0.02, 3.94, 48.0 - 0.35)
        renderTone(pcm, sr, 0.02, 3.94, 55.0)
        renderTone(pcm, sr, 0.02, 3.94, 60.0)
        renderTone(pcm, sr, 0.02, 3.94, 64.0 + 0.35)

        // Measure 2: Unison C4 with bimodal split (-35c and +35c simultaneously)
        renderTone(pcm, sr, 4.02, 3.94, 60.0 - 0.35, amplitude = 0.22)
        renderTone(pcm, sr, 4.02, 3.94, 60.0 + 0.35, amplitude = 0.22)

        // Measure 3: Clean chord
        for (p in intArrayOf(48, 55, 60, 64)) {
            renderTone(pcm, sr, 8.02, 3.94, p.toDouble())
        }

        val salience = PitchSalienceExtractor().extract(AudioBuffer(pcm, sr, "mixed_high_low.wav"))
        val alignment = buildIdentityAlignment(measures, 12.0)
        val result = HarmonyDeviationDetector().detect(score, timeline, alignment, salience, AnalysisConfig())

        val m1Mixed = result.issues.filter { it.measureNumber == 1 && it.isMixedHighLow }
        assertTrue("Expected mixed high+low chord issue in m1; issues=${result.issues}", m1Mixed.isNotEmpty())
        assertTrue(
            m1Mixed.any {
                (it.type == IssueType.HARMONY_CHORD_DRIFT || it.type == IssueType.HARMONY_UNISON_SPREAD) &&
                    it.detailJa.contains("高い声と低い声が入り乱れ") &&
                    it.titleJa.contains("高低混在")
            }
        )

        val m2Bimodal = result.issues.filter { it.measureNumber == 2 && it.isMixedHighLow }
        assertTrue("Expected bimodal unison mixed high+low issue in m2; issues=${result.issues}", m2Bimodal.isNotEmpty())
        assertTrue(
            m2Bimodal.any {
                it.type == IssueType.HARMONY_UNISON_SPREAD &&
                    it.detailJa.contains("高い声と低い声が入り乱れ") &&
                    it.titleJa.contains("高低混在")
            }
        )

        val m3Mixed = result.issues.filter { it.measureNumber == 3 && it.isMixedHighLow }
        assertTrue("Clean Measure 3 must have zero mixed high+low false positives, got $m3Mixed", m3Mixed.isEmpty())
    }

    @Test
    fun `drift issues explicitly state multi-measure span without suppressing beat 2+ faults and never use old terms`() {
        val sr = 16000
        val bpm = 60.0
        val measureDur = 4.0
        val partNames = listOf("Bass", "Tenor", "Alto", "Soprano")
        val measures = (1..3).map { m ->
            MeasureInfo(m, (m - 1) * measureDur, measureDur, TimeSignature(4, 4), bpm)
        }
        val sliceSpecs = listOf(
            Triple(measures[0], 0.0, 2.0 to intArrayOf(48, 55, 60, 64)),
            Triple(measures[0], 2.0, 2.0 to intArrayOf(41, 48, 57, 65)),
            Triple(measures[1], 0.0, measureDur to intArrayOf(48, 55, 60, 64)),
            Triple(measures[2], 0.0, measureDur to intArrayOf(41, 48, 57, 65))
        )
        val (score, timeline) = buildSimpleScore(measures, partNames, sliceSpecs) { _, pitches ->
            mapOf(
                pitches[0] to listOf("Bass"),
                pitches[1] to listOf("Tenor"),
                pitches[2] to listOf("Alto"),
                pitches[3] to listOf("Soprano")
            )
        }

        val pcm = FloatArray((12.5 * sr).toInt())
        for (slice in timeline.chordSlices) {
            val dur = (slice.endSec - slice.startSec) - 0.04
            for ((idx, p) in slice.expectedPitches.withIndex()) {
                // Entire choir drifts -24c flat across m1..m3, PLUS Beat 3 wrong tone (63=D#4, not an overtone of C3) in m1
                val midi = if (slice.measureNumber == 1 && slice.beatInMeasure >= 1.9 && idx == 3) {
                    p - 2.0
                } else {
                    p - 0.24
                }
                renderTone(pcm, sr, slice.startSec + 0.02, dur, midi)
            }
        }

        val report = SoundClinicAnalyzer().analyzeWithScore(
            AudioBuffer(pcm, sr, "drift_terminology.wav"),
            score,
            timeline
        )

        val drift = report.issues.filter { it.type == IssueType.HARMONY_CHORD_DRIFT && !it.isMixedHighLow }
        assertTrue("Expected HARMONY_CHORD_DRIFT, got ${report.issues}", drift.isNotEmpty())
        assertTrue(
            "Expected explicit 第X〜Y小節全体 phrasing in drift text, got ${drift.map { it.detailJa }}",
            drift.all { it.detailJa.contains("小節全体") && it.titleJa.contains("小節全体") }
        )

        // Beat 3 wrong tone in m1 must NOT be suppressed by drift!
        val m1Beat3Wrong = report.issues.filter {
            it.measureNumber == 1 && it.type == IssueType.HARMONY_WRONG_TONE && it.beatInMeasure >= 1.8
        }
        assertTrue("Expected Beat 3 wrong tone preserved alongside choir drift, got ${report.issues}", m1Beat3Wrong.isNotEmpty())

        // Terminology hygiene across ALL emitted issues
        for (issue in report.issues) {
            val combined = "${issue.titleJa} ${issue.detailJa} ${issue.adviceJa}"
            assertFalse("Unexpected '区間' in issue text: $combined", combined.contains("区間"))
            assertFalse("Unexpected 'm.0' in issue text: $combined", combined.contains(Regex("m\\.\\d+")))
        }
    }

    @Test
    fun `SoundClinicAnalyzer populates compact AudioVisualContour accurately for score-guided, audio-only, and silent audio`() {
        val sr = 16000
        val bpm = 120.0
        val measureDur = 2.0
        val partNames = listOf("Soprano")
        val measures = listOf(
            MeasureInfo(1, 0.0, measureDur, TimeSignature(4, 4), bpm),
            MeasureInfo(2, measureDur, measureDur, TimeSignature(4, 4), bpm),
            MeasureInfo(3, 2 * measureDur, measureDur, TimeSignature(4, 4), bpm)
        )
        // m1: C4 (60), m2: rest/silence, m3: A4 (69)
        val sliceSpecs = listOf(
            Triple(measures[0], 0.0, measureDur to intArrayOf(60)),
            Triple(measures[2], 0.0, measureDur to intArrayOf(69))
        )
        val (score, timeline) = buildSimpleScore(measures, partNames, sliceSpecs) { _, pitches ->
            mapOf(pitches[0] to listOf("Soprano"))
        }

        val pcm = FloatArray((6.0 * sr).toInt())
        renderTone(pcm, sr, 0.05, 1.90, 60.0, amplitude = 0.25) // m1: C4 = MIDI 60
        // m2 (2.0..4.0s): complete silence
        renderTone(pcm, sr, 4.05, 1.90, 69.0, amplitude = 0.25) // m3: A4 = MIDI 69

        val analyzer = SoundClinicAnalyzer()
        val scoreReport = analyzer.analyzeWithScore(
            AudioBuffer(pcm, sr, "contour_score.wav"),
            score,
            timeline
        )
        val contour = scoreReport.visualContour
        assertNotNull("Expected visualContour populated in score-guided report", contour)
        contour!!
        assertTrue(contour.hopSec > 0.0 && contour.hopSec <= 0.06)
        assertEquals(contour.scoreSecPoints.size, contour.rmsEnvelope.size)
        assertEquals(contour.scoreSecPoints.size, contour.dominantMidiPitches.size)
        assertEquals(contour.scoreSecPoints.size, contour.pitchConfidence.size)
        assertTrue("Expected ~120 contour points for 6s at 20Hz, was ${contour.scoreSecPoints.size}", contour.scoreSecPoints.size in 100..130)
        assertTrue(contour.rmsEnvelope.all { it in 0f..1f })
        assertTrue(contour.pitchConfidence.all { it in 0f..1f })

        // Check active m1 points (~0.5..1.5s) track MIDI 60 accurately
        val m1Pitches = contour.scoreSecPoints.indices
            .filter { contour.scoreSecPoints[it] in 0.4f..1.6f }
            .map { contour.dominantMidiPitches[it] }
            .filter { !it.isNaN() }
        assertTrue("Expected active MIDI pitches in m1, got empty", m1Pitches.isNotEmpty())
        assertTrue("Expected MIDI ~60.0 in m1, got $m1Pitches", m1Pitches.all { abs(it - 60f) <= 0.35f })

        // Check silent m2 interior (~2.5..3.5s) reports NaN pitch & low RMS
        val m2Indices = contour.scoreSecPoints.indices.filter { contour.scoreSecPoints[it] in 2.5f..3.5f }
        assertTrue(m2Indices.isNotEmpty())
        assertTrue("Expected NaN dominantMidiPitches during silent m2", m2Indices.all { contour.dominantMidiPitches[it].isNaN() })
        assertTrue("Expected 0f pitchConfidence during silent m2", m2Indices.all { contour.pitchConfidence[it] == 0f })

        // Check active m3 points (~4.5..5.5s) track MIDI 69 accurately
        val m3Pitches = contour.scoreSecPoints.indices
            .filter { contour.scoreSecPoints[it] in 4.4f..5.6f }
            .map { contour.dominantMidiPitches[it] }
            .filter { !it.isNaN() }
        assertTrue("Expected active MIDI pitches in m3, got empty", m3Pitches.isNotEmpty())
        assertTrue("Expected MIDI ~69.0 in m3, got $m3Pitches", m3Pitches.all { abs(it - 69f) <= 0.35f })

        // Check audio-only also populates visualContour without '区間' in issue text
        val aoReport = analyzer.analyzeAudioOnly(
            AudioBuffer(pcm, sr, "contour_ao.wav"),
            estimatedMeasureCount = 3,
            userBpmHint = 120.0
        )
        assertNotNull("Expected visualContour in audio-only report", aoReport.visualContour)
        assertEquals(aoReport.visualContour!!.scoreSecPoints.size, aoReport.visualContour!!.dominantMidiPitches.size)
        for (issue in aoReport.issues) {
            assertFalse("${issue.detailJa}", issue.detailJa.contains("区間"))
        }

        // Silent audio returns null visualContour
        val silentReport = analyzer.analyzeWithScore(
            AudioBuffer(FloatArray(sr), sr, "silent.wav"),
            score,
            timeline
        )
        assertNull(silentReport.visualContour)
    }

    @Test
    fun `two-bucket slice followed by four-bucket and ten-bucket unison slices does not shrink or overflow bucket cache`() {
        val sr = 16000
        val bpm = 60.0 // 1 beat = 1.0 s
        val partNames = listOf("Soprano", "Alto")
        val measures = listOf(
            MeasureInfo(1, 0.0, 2.0, TimeSignature(2, 4), bpm),   // 2 buckets
            MeasureInfo(2, 2.0, 4.0, TimeSignature(4, 4), bpm),   // 4 buckets (> 2)
            MeasureInfo(3, 6.0, 5.0, TimeSignature(10, 4), 120.0) // 10 buckets (> initial 8)
        )
        val sliceSpecs = listOf(
            Triple(measures[0], 0.0, 2.0 to intArrayOf(60)), // 2-bucket unison -> populates bucketCache
            Triple(measures[1], 0.0, 4.0 to intArrayOf(64)), // 4-bucket doubled unison -> triggers detectBimodalSplitForPitch directly
            Triple(measures[2], 0.0, 5.0 to intArrayOf(67))  // 10-bucket unison -> verifies cache growth past initial 8
        )
        val (score, timeline) = buildSimpleScore(measures, partNames, sliceSpecs) { _, pitches ->
            mapOf(pitches[0] to listOf("Soprano", "Alto"))
        }

        val pcm = FloatArray((11.5 * sr).toInt())
        renderTone(pcm, sr, 0.02, 1.94, 60.0)
        renderTone(pcm, sr, 2.02, 3.94, 64.0)
        renderTone(pcm, sr, 6.02, 4.94, 67.0)

        val salience = PitchSalienceExtractor().extract(AudioBuffer(pcm, sr, "bucket_cache_growth.wav"))
        val alignment = buildIdentityAlignment(measures, 11.0)
        val result = HarmonyDeviationDetector().detect(score, timeline, alignment, salience, AnalysisConfig())

        assertNotNull(result)
        assertTrue(
            "Clean unison slices across 2, 4, and 10 beat buckets should not produce spurious unison spread issues: ${result.issues}",
            result.issues.none { it.type == IssueType.HARMONY_UNISON_SPREAD }
        )
    }
}
