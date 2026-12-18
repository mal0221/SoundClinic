package com.soundclinic.dsp

import com.soundclinic.model.AnalysisConfig
import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.ChordSlice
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
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class AuditHardeningRegressionTest {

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

    private fun renderHarmonicToneInto(
        target: FloatArray,
        sampleRate: Int,
        startSec: Double,
        durationSec: Double,
        midiFloat: Double,
        amplitude: Double = 0.25
    ) {
        val startIdx = (startSec * sampleRate).toInt().coerceAtLeast(0)
        val count = (durationSec * sampleRate).toInt()
        val f0 = MusicTheoryUtil.midiToFreqHz(midiFloat)
        val harmonics = doubleArrayOf(1.0, 0.55, 0.30, 0.18)
        val scale = amplitude / harmonics.sum()
        val fade = (0.01 * sampleRate).toInt().coerceAtLeast(1)
        for (i in 0 until count) {
            val idx = startIdx + i
            if (idx >= target.size) break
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
            target[idx] += (scale * env * sum).toFloat()
        }
    }

    @Test
    fun `same-measure multi-part same-pitch harmony issues always have unique ClinicIssue IDs`() {
        val sr = 16000
        val parts = listOf(
            ScorePart(id = "P1", name = "Soprano", shortName = "S", midiChannel = 0),
            ScorePart(id = "P2", name = "Alto", shortName = "A", midiChannel = 1)
        )
        val measures = listOf(
            MeasureInfo(1, 0.0, 2.0, TimeSignature(4, 4), 120.0),
            MeasureInfo(2, 2.0, 2.0, TimeSignature(4, 4), 120.0)
        )
        // Measure 1 beat 0: Soprano sings C4 (60); Measure 1 beat 2: Alto sings C4 (60)
        val slices = listOf(
            ChordSlice(0.0, 1.0, 1, 0.0, intArrayOf(60), mapOf(60 to listOf("P1"))),
            ChordSlice(1.0, 2.0, 1, 2.0, intArrayOf(60), mapOf(60 to listOf("P2"))),
            ChordSlice(2.0, 4.0, 2, 0.0, intArrayOf(64), mapOf(64 to listOf("P1")))
        )
        val notes = listOf(
            NoteEvent("P1", 1, 0.0, 0.0, 1.0, 60),
            NoteEvent("P2", 1, 2.0, 1.0, 1.0, 60),
            NoteEvent("P1", 2, 0.0, 2.0, 2.0, 64)
        )
        val frames = (0 until 40).map { f ->
            val t = f * 0.1
            val pitch = if (t < 2.0) 60 else 64
            ScoreTimelineFrame(t, if (t < 2.0) 1 else 2, (t % 2.0) / 0.5, buildChroma(intArrayOf(pitch)), intArrayOf(pitch), false)
        }
        val score = ScoreDocument("Unique ID Test", format = ScoreFormat.MUSIC_XML, parts = parts, measures = measures, notes = notes, totalDurationSec = 4.0)
        val timeline = ScoreReferenceTimeline(0.1, frames, slices, doubleArrayOf(0.0, 1.0, 2.0), mapOf(1 to 0.0, 2 to 2.0))

        val pcm = FloatArray(4 * sr)
        // Both Soprano (beat 0) and Alto (beat 2) sing C4 flat by -32c in Measure 1
        renderHarmonicToneInto(pcm, sr, 0.02, 0.94, 60.0 - 0.32)
        renderHarmonicToneInto(pcm, sr, 1.02, 0.94, 60.0 - 0.32)
        renderHarmonicToneInto(pcm, sr, 2.02, 1.94, 64.0)

        val audio = AudioBuffer(pcm, sr, "multi_part_same_pitch.wav")
        val salience = PitchSalienceExtractor().extract(audio)
        val identityTimes = DoubleArray(40) { it * 0.1 }
        val alignment = AlignmentResult(
            alignmentCurve = emptyList(),
            alignmentConfidence = 0.95f,
            measureLocalBpm = mapOf(1 to 120.0, 2 to 120.0),
            snappedOnsets = emptyList(),
            scoreTimes = identityTimes,
            audioTimes = identityTimes,
            gridTimes = identityTimes
        )

        val result = HarmonyDeviationDetector().detect(score, timeline, alignment, salience, AnalysisConfig())
        val m1FlatIssues = result.issues.filter { it.measureNumber == 1 && it.type == IssueType.HARMONY_FLAT }
        assertEquals("Expected 2 separate flat issues (Soprano & Alto) in measure 1, got $m1FlatIssues", 2, m1FlatIssues.size)
        val uniqueIds = result.issues.map { it.id }.toSet()
        assertEquals("All ClinicIssue IDs must be unique, got ${result.issues.map { it.id }}", result.issues.size, uniqueIds.size)
    }

    @Test
    fun `AudioResampler handles 3e38f extreme finite inputs without Infinity or NaN`() {
        // Stereo 48kHz (fast path), Stereo 44.1kHz (FIR + linear), and 8kHz upsample (linear)
        for ((sr, channels) in listOf(48000 to 2, 44100 to 2, 8000 to 2)) {
            val frames = 128
            val pcm = FloatArray(frames * channels) { idx ->
                if (idx % 4 < 2) 3.0e38f else -3.0e38f
            }
            val buf = AudioResampler.toMono16kHz(pcm, sr, channels, "extreme_$sr.wav")
            assertEquals(16000, buf.sampleRate)
            assertTrue("All resampled samples must be finite for sr=$sr", buf.samples.all { it.isFinite() })
        }
    }

    @Test
    fun `RealFft, StreamingHpss, and SoundClinicAnalyzer handle 1e20f extreme amplitude safely`() {
        val sr = 16000
        val n = 4096
        val fft = RealFft(n)
        val window = RealFft.periodicHannWindow(n)
        val mag = FloatArray(n / 2 + 1)

        val hugeSine = FloatArray(sr) { i ->
            (1.0e20 * sin(2.0 * PI * 440.0 * i / sr)).toFloat()
        }
        fft.magnitudeSpectrum(hugeSine, window, mag)
        assertTrue("RealFft magnitudeSpectrum must produce only finite values at 1e20f", mag.all { it.isFinite() })
        assertTrue("Expected non-zero peak at 440Hz", mag.max() > 0f)

        val hpss = StreamingHpss.forPitchBranch(n, sr)
        val harm = FloatArray(n / 2 + 1)
        val perc = FloatArray(n / 2 + 1)
        repeat(20) {
            hpss.pushFrame(mag, harm, perc)
        }
        while (hpss.flushNext(harm, perc)) {
            assertTrue("HPSS harm output must be finite at 1e20f", harm.all { it.isFinite() })
            assertTrue("HPSS perc output must be finite at 1e20f", perc.all { it.isFinite() })
        }

        val report = SoundClinicAnalyzer().analyzeAudioOnly(
            audio16k = AudioBuffer(hugeSine, sr, "huge_1e20.wav"),
            estimatedMeasureCount = 2
        )
        assertTrue(report.alignmentConfidence.isFinite())
        assertEquals(2, report.measureDiagnostics.size)
    }

    @Test
    fun `DC-only constant 0_5f audio is detected as silent`() {
        val sr = 16000
        val dcSamples = FloatArray(sr * 2) { 0.5f }
        val audio = AudioBuffer(dcSamples, sr, "dc_only.wav")

        val audioOnlyReport = SoundClinicAnalyzer().analyzeAudioOnly(audio, estimatedMeasureCount = 2)
        assertEquals(0f, audioOnlyReport.alignmentConfidence, 1e-6f)
        assertTrue(audioOnlyReport.issues.isEmpty())
        assertTrue(audioOnlyReport.warnings.any { it.contains("無音") })

        val score = ScoreDocument(
            title = "DC Test",
            format = ScoreFormat.MUSIC_XML,
            parts = listOf(ScorePart("P1", "Lead", "L")),
            measures = listOf(MeasureInfo(1, 0.0, 2.0, TimeSignature(4, 4), 120.0)),
            notes = listOf(NoteEvent("P1", 1, 0.0, 0.0, 2.0, 60)),
            totalDurationSec = 2.0
        )
        val timeline = ScoreReferenceTimeline(
            hopSec = 0.1,
            frames = listOf(ScoreTimelineFrame(0.0, 1, 0.0, buildChroma(intArrayOf(60)), intArrayOf(60), false)),
            chordSlices = emptyList(),
            onsetTimesSec = doubleArrayOf(0.0),
            measureOnsetTimesSec = mapOf(1 to 0.0)
        )
        val scoreReport = SoundClinicAnalyzer().analyzeWithScore(audio, score, timeline)
        assertEquals(0f, scoreReport.alignmentConfidence, 1e-6f)
        assertTrue(scoreReport.issues.isEmpty())
        assertTrue(scoreReport.warnings.any { it.contains("無音") })
    }

    @Test
    fun `single-frame sine burst does not trigger HARMONY_UNISON_SPREAD`() {
        val sr = 16000
        // 2-second buffer with only a single 20ms (~320 samples, <= 1 hop frame) detuned two-voice burst
        val pcm = FloatArray(sr * 2)
        val burstStart = sr / 2
        val burstLen = 320 // 20 ms -> at most 1-2 active 25ms frames (< 6 frame gate)
        val f1 = MusicTheoryUtil.midiToFreqHz(60.0 - 0.25)
        val f2 = MusicTheoryUtil.midiToFreqHz(60.0 + 0.25)
        for (i in 0 until burstLen) {
            val t = i / sr.toDouble()
            pcm[burstStart + i] = (0.3 * sin(2.0 * PI * f1 * t) + 0.3 * sin(2.0 * PI * f2 * t)).toFloat()
        }

        val report = SoundClinicAnalyzer().analyzeAudioOnly(
            audio16k = AudioBuffer(pcm, sr, "single_frame_burst.wav"),
            estimatedMeasureCount = 1
        )
        assertFalse(
            "Single-frame burst must NOT trigger HARMONY_UNISON_SPREAD; issues=${report.issues}",
            report.issues.any { it.type == IssueType.HARMONY_UNISON_SPREAD }
        )
    }

    @Test
    fun `SubsequenceDtwAligner guards against OOM on absurdly small timeline hopSec`() {
        val sr = 16000
        val pcm = FloatArray(sr * 2) { i -> (0.4 * sin(2.0 * PI * 440.0 * i / sr)).toFloat() }
        val audio = AudioBuffer(pcm, sr, "tiny_hop.wav")
        val salience = PitchSalienceExtractor().extract(audio)
        val onset = PercussiveOnsetDetector().extract(audio)

        val parts = listOf(ScorePart("P1", "Lead", "L"))
        val measures = listOf(MeasureInfo(1, 0.0, 2.0, TimeSignature(4, 4), 120.0))
        val frames = (0 until 50).map { f ->
            ScoreTimelineFrame(
                timeSec = f * 0.04,
                measureNumber = 1,
                beatInMeasure = f * 0.08,
                chroma = buildChroma(intArrayOf(69)),
                activeMidiPitches = intArrayOf(69),
                isAllRest = false
            )
        }
        val score = ScoreDocument("Tiny Hop Test", format = ScoreFormat.MUSIC_XML, parts = parts, measures = measures, notes = emptyList(), totalDurationSec = 2.0)
        // Absurdly tiny hopSec = 1e-8 -> rawN = 2e8; must downsample safely without OOM
        val tinyHopTimeline = ScoreReferenceTimeline(
            hopSec = 1e-8,
            frames = frames,
            chordSlices = emptyList(),
            onsetTimesSec = doubleArrayOf(0.0),
            measureOnsetTimesSec = mapOf(1 to 0.0)
        )

        val alignment = SubsequenceDtwAligner().align(salience, onset, score, tinyHopTimeline)
        assertTrue(alignment.alignmentConfidence.isFinite() && alignment.alignmentConfidence in 0f..1f)
        assertTrue(alignment.alignmentCurve.all { it.similarity.isFinite() && it.similarity in 0f..1f })
    }

    @Test
    fun `empty timeline returns per-measure MeasureDiagnostics and trackBeats sanitizes NaN bpmHint`() {
        val sr = 16000
        val pcm = FloatArray(sr) { i -> (0.3 * sin(2.0 * PI * 440.0 * i / sr)).toFloat() }
        val score = ScoreDocument(
            title = "Empty Timeline",
            format = ScoreFormat.MUSIC_XML,
            parts = listOf(ScorePart("P1", "Lead", "L")),
            measures = listOf(
                MeasureInfo(1, 0.0, 2.0, TimeSignature(4, 4), 120.0),
                MeasureInfo(2, 2.0, 2.0, TimeSignature(4, 4), 120.0)
            ),
            notes = emptyList(),
            totalDurationSec = 4.0
        )
        val emptyTimeline = ScoreReferenceTimeline(0.1, emptyList(), emptyList(), DoubleArray(0), emptyMap())
        val report = SoundClinicAnalyzer().analyzeWithScore(AudioBuffer(pcm, sr, "tone.wav"), score, emptyTimeline)
        assertEquals(2, report.measureDiagnostics.size)
        assertEquals(listOf(1, 2), report.measureDiagnostics.map { it.measureNumber })

        val odf = FloatArray(200) { if (it % 50 == 0) 2.0f else 0.0f }
        val detector = PercussiveOnsetDetector()
        val beatsNan = detector.trackBeats(odf, 0.01, bpmHint = Double.NaN)
        val beatsInf = detector.trackBeats(odf, 0.01, bpmHint = Double.POSITIVE_INFINITY)
        assertTrue(beatsNan.all { it.isFinite() })
        assertTrue(beatsInf.all { it.isFinite() })
    }
}
