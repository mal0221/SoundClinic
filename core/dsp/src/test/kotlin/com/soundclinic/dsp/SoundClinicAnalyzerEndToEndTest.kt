package com.soundclinic.dsp

import com.soundclinic.model.AnalysisConfig
import com.soundclinic.model.AnalysisMode
import com.soundclinic.model.AnalysisProgress
import com.soundclinic.model.AnalysisSensitivity
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.ChordSlice
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.MeasureLayoutBox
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
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt

class SoundClinicAnalyzerEndToEndTest {

    private data class SatbSliceSpec(
        val measureNumber: Int,
        val beatInMeasure: Double,
        val scoreStartSec: Double,
        val scoreDurSec: Double,
        val pitches: IntArray // [Bass, Tenor, Alto, Lead]
    )

    private data class ScoreBundle(
        val score: ScoreDocument,
        val timeline: ScoreReferenceTimeline,
        val sliceSpecs: List<SatbSliceSpec>
    )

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

    private fun buildSatbScore(measureCount: Int = 16, bpm: Double = 120.0): ScoreBundle {
        val partIds = listOf("P1", "P2", "P3", "P4")
        val partNames = listOf("Bass", "Tenor", "Alto", "Lead")
        val parts = partIds.indices.map { i ->
            ScorePart(id = partIds[i], name = partNames[i], shortName = partNames[i].take(1), midiChannel = i)
        }

        val measureDur = 2.0 // 4/4 at 120 BPM
        val chordCycle = listOf(
            intArrayOf(48, 55, 60, 64), // C major (C3, G3, C4, E4)
            intArrayOf(41, 48, 57, 65), // F major (F2, C3, A3, F4)
            intArrayOf(43, 50, 59, 62), // G major (G2, D3, B3, D4)
            intArrayOf(45, 52, 57, 64)  // Am7     (A2, E3, A3, E4)
        )

        val measures = (1..measureCount).map { m ->
            MeasureInfo(
                number = m,
                startSec = (m - 1) * measureDur,
                durationSec = measureDur,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = bpm
            )
        }

        val notes = ArrayList<NoteEvent>()
        val slices = ArrayList<ChordSlice>()
        val specs = ArrayList<SatbSliceSpec>()
        val onsets = ArrayList<Double>()

        for (m in 1..measureCount) {
            val mStart = (m - 1) * measureDur
            val chordA = chordCycle[((m - 1) * 2) % chordCycle.size]
            val chordB = chordCycle[((m - 1) * 2 + 1) % chordCycle.size]

            val halfSpecs = listOf(
                Triple(0.0, 0.0, chordA),
                Triple(1.0, 2.0, chordB)
            )
            for ((offsetSec, beat, chord) in halfSpecs) {
                val sStart = mStart + offsetSec
                val sDur = 1.0
                onsets.add(sStart)
                val partMap = LinkedHashMap<Int, List<String>>()
                for (v in 0 until 4) {
                    notes.add(
                        NoteEvent(
                            partId = partIds[v],
                            measureNumber = m,
                            beatInMeasure = beat,
                            startSec = sStart,
                            durationSec = sDur,
                            midiPitch = chord[v]
                        )
                    )
                    partMap[chord[v]] = listOf(partIds[v])
                }
                slices.add(
                    ChordSlice(
                        startSec = sStart,
                        endSec = sStart + sDur,
                        measureNumber = m,
                        beatInMeasure = beat,
                        expectedPitches = chord,
                        partByPitch = partMap
                    )
                )
                specs.add(SatbSliceSpec(m, beat, sStart, sDur, chord))
            }
        }

        val totalDur = measureCount * measureDur
        val hopSec = 0.10
        val frameCount = ceil(totalDur / hopSec).toInt()
        val frames = (0 until frameCount).map { idx ->
            val t = idx * hopSec
            val spec = specs.firstOrNull { t >= it.scoreStartSec && t < it.scoreStartSec + it.scoreDurSec }
                ?: specs.last()
            ScoreTimelineFrame(
                timeSec = t,
                measureNumber = spec.measureNumber,
                beatInMeasure = spec.beatInMeasure + (t - spec.scoreStartSec) / 0.5,
                chroma = buildChroma(spec.pitches),
                activeMidiPitches = spec.pitches,
                isAllRest = false
            )
        }

        val score = ScoreDocument(
            title = "SATB Clinic Benchmark",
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
        return ScoreBundle(score, timeline, specs)
    }

    private fun renderVoiceNote(
        out: FloatArray,
        sampleRate: Int,
        startSec: Double,
        durationSec: Double,
        midiFloat: Double,
        amplitude: Double = 0.14
    ) {
        if (durationSec <= 0.03) return
        val startIdx = (startSec * sampleRate).toInt().coerceAtLeast(0)
        val len = (durationSec * sampleRate).toInt()
        val f0 = MusicTheoryUtil.midiToFreqHz(midiFloat)
        val harmonics = doubleArrayOf(1.0, 0.55, 0.32, 0.18, 0.10)
        val scale = amplitude / harmonics.sum()
        val fadeSamples = (0.012 * sampleRate).toInt().coerceAtLeast(1)

        for (i in 0 until len) {
            val outIdx = startIdx + i
            if (outIdx >= out.size) break
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > len - fadeSamples -> (len - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val t = i / sampleRate.toDouble()
            var sum = 0.0
            for (h in harmonics.indices) {
                sum += harmonics[h] * sin(2.0 * PI * f0 * (h + 1) * t)
            }
            out[outIdx] += (scale * env * sum).toFloat()
        }
    }

    @Test
    fun `analyzeWithScore detects all five ground-truth faults with zero critical false positives on clean controls`() {
        val sr = 16000
        val bundle = buildSatbScore(measureCount = 16, bpm = 120.0)
        val specs = bundle.sliceSpecs

        // Compute audio start/duration for every measure accounting for Fault C (+11% rushing in m9..11)
        val measureAudioStart = HashMap<Int, Double>()
        val measureAudioScale = HashMap<Int, Double>()
        var cursorSec = 0.0
        for (m in 1..16) {
            measureAudioStart[m] = cursorSec
            val tempoMul = if (m in 9..11) 1.11 else 1.0
            measureAudioScale[m] = tempoMul
            cursorSec += 2.0 / tempoMul
        }
        val totalAudioSec = cursorSec + 0.5
        val pcm = FloatArray((totalAudioSec * sr).toInt())

        for (spec in specs) {
            val m = spec.measureNumber
            val mStartAudio = measureAudioStart.getValue(m)
            val scale = measureAudioScale.getValue(m)
            val localOffset = (spec.scoreStartSec - (m - 1) * 2.0) / scale
            val baseStart = mStartAudio + localOffset
            val baseDur = (spec.scoreDurSec / scale) - 0.05 // 50ms breath separation between beats

            for (v in 0 until 4) {
                var pitch = spec.pitches[v].toDouble()
                var vStart = baseStart
                var vDur = baseDur

                // Fault A: Bass (v=0) flat by -30 cents in measure 4
                if (m == 4 && v == 0) {
                    pitch -= 0.30
                }
                // Fault B: Lead (v=3) wrong note (+2 semitones) in measure 6
                if (m == 6 && v == 3) {
                    pitch += 2.0
                }
                // Fault D: Late attack by +75ms in measure 13 (beat 1 & beat 3)
                if (m == 13) {
                    vStart += 0.075
                    vDur -= 0.075
                }
                // Fault E: Staggered ensemble entrance (75ms stagger: 0, 25, 50, 75ms) in measure 15 beat 1
                if (m == 15 && spec.beatInMeasure == 0.0) {
                    val stagger = v * 0.025
                    vStart += stagger
                    vDur -= stagger
                }

                renderVoiceNote(pcm, sr, vStart, vDur, pitch)
            }
        }

        val progressLog = ArrayList<AnalysisProgress>()
        val analyzer = SoundClinicAnalyzer()
        val report = analyzer.analyzeWithScore(
            audio16k = AudioBuffer(pcm, sr, "satb_faults.wav"),
            score = bundle.score,
            timeline = bundle.timeline,
            config = AnalysisConfig(),
            onProgress = { progressLog.add(it) }
        )

        assertTrue("Expected high alignmentConfidence > 0.75, was ${report.alignmentConfidence}", report.alignmentConfidence > 0.75f)
        assertTrue(progressLog.isNotEmpty())
        assertEquals(1.0f, progressLog.last().overallProgress, 1e-6f)
        assertEquals(16, report.measureDiagnostics.size)

        // Fault A: HARMONY_FLAT in measure 4 attributing Bass
        val faultA = report.issues.filter { it.measureNumber == 4 && it.type == IssueType.HARMONY_FLAT }
        assertTrue("Fault A not detected in measure 4; issues=${report.issues}", faultA.isNotEmpty())
        assertTrue("Expected Bass attribution in Fault A, got ${faultA.map { it.attributedParts }}", faultA.any { "Bass" in it.attributedParts })
        assertTrue(faultA.any { it.attributionConfidence == AttributionConfidence.HIGH })

        // Fault B: HARMONY_WRONG_TONE in measure 6
        val faultB = report.issues.filter { it.measureNumber == 6 && it.type == IssueType.HARMONY_WRONG_TONE }
        assertTrue("Fault B not detected in measure 6; issues=${report.issues}", faultB.isNotEmpty())
        assertTrue("Expected Lead attribution in Fault B, got ${faultB.map { it.attributedParts }}", faultB.any { "Lead" in it.attributedParts })

        // Fault C: RHYTHM_RUSHING around measures 9-11
        val faultC = report.issues.filter { it.type == IssueType.RHYTHM_RUSHING }
        assertTrue("Fault C (RHYTHM_RUSHING) not detected; issues=${report.issues}", faultC.isNotEmpty())
        assertTrue(
            "Expected rushing to cover measures 9..11, got ${faultC.map { it.measureNumber to it.scoreEndSec }}",
            faultC.any { it.measureNumber in 8..11 }
        )

        // Fault D: RHYTHM_LATE_ONSET in measure 13
        val faultD = report.issues.filter { it.measureNumber == 13 && it.type == IssueType.RHYTHM_LATE_ONSET }
        assertTrue("Fault D (RHYTHM_LATE_ONSET) not detected in m13; issues=${report.issues}", faultD.isNotEmpty())

        // Fault E: RHYTHM_ENSEMBLE_SPREAD in measure 15
        val faultE = report.issues.filter { it.measureNumber == 15 && it.type == IssueType.RHYTHM_ENSEMBLE_SPREAD }
        assertTrue("Fault E (RHYTHM_ENSEMBLE_SPREAD) not detected in m15; issues=${report.issues}", faultE.isNotEmpty())

        // Clean control measures: zero CRITICAL false positives!
        val cleanMeasures = setOf(1, 2, 3, 5, 7, 8, 12, 14, 16)
        val criticalFalsePositives = report.issues.filter {
            it.measureNumber in cleanMeasures && it.severity == IssueSeverity.CRITICAL
        }
        assertTrue(
            "Expected 0 CRITICAL false positives on clean control measures, found: $criticalFalsePositives",
            criticalFalsePositives.isEmpty()
        )
    }

    @Test
    fun `analyzeWithScore detects missing tone and choir pitch drift`() {
        val sr = 16000
        val bundle = buildSatbScore(measureCount = 12, bpm = 120.0)
        val pcm = FloatArray((24.5 * sr).toInt())

        for (spec in bundle.sliceSpecs) {
            val m = spec.measureNumber
            val driftOffset = if (m >= 7) -0.22 else 0.0 // Choir drifts -22 cents flat in measures 7..12
            for (v in 0 until 4) {
                // Tenor drops out (missing tone) in measure 3
                if (m == 3 && v == 1) continue
                renderVoiceNote(
                    pcm,
                    sr,
                    spec.scoreStartSec,
                    spec.scoreDurSec - 0.05,
                    spec.pitches[v].toDouble() + driftOffset
                )
            }
        }

        val report = SoundClinicAnalyzer().analyzeWithScore(
            AudioBuffer(pcm, sr, "drift_missing.wav"),
            bundle.score,
            bundle.timeline
        )

        val missing = report.issues.filter { it.measureNumber == 3 && it.type == IssueType.HARMONY_MISSING_TONE }
        assertTrue("Expected HARMONY_MISSING_TONE in m3, got ${report.issues}", missing.isNotEmpty())
        assertTrue(missing.any { "Tenor" in it.attributedParts })

        val drift = report.issues.filter { it.type == IssueType.HARMONY_CHORD_DRIFT }
        assertTrue("Expected HARMONY_CHORD_DRIFT for -22c choir drift, got ${report.issues}", drift.isNotEmpty())
        assertNotNull(report.overallPitchDriftCents)
        assertTrue("Expected negative overallPitchDriftCents, was ${report.overallPitchDriftCents}", report.overallPitchDriftCents!! < -12.0)
    }

    @Test
    fun `analyzeAudioOnly detects tempo drift, pitch drift, and unison spread without fabricating wrong tones or parts`() {
        val sr = 16000
        val totalMeasures = 12
        val beatSec = 0.5 // 120 BPM
        val pcm = FloatArray((25.0 * sr).toInt())

        var tCursor = 0.2
        for (m in 1..totalMeasures) {
            // Rush +11% in measures 7..10
            val mScale = if (m in 7..10) 1.11 else 1.0
            val mBeat = beatSec / mScale
            // Choir pitch drift -25c in measures 8..12
            val driftSemi = if (m >= 8) -0.25 else 0.0

            for (b in 0 until 4) {
                val bStart = tCursor + b * mBeat
                val bDur = mBeat - 0.04
                if (m == 3) {
                    // Unison spread: two voices singing C4 at -18c and +18c (36c > 28c spread)
                    renderVoiceNote(pcm, sr, bStart, bDur, 60.0 - 0.18, amplitude = 0.22)
                    renderVoiceNote(pcm, sr, bStart, bDur, 60.0 + 0.18, amplitude = 0.22)
                } else if (m == 5 && b == 0) {
                    // Staggered entrance (80ms stagger across 4 voices)
                    val chord = intArrayOf(48, 55, 60, 64)
                    for (v in 0 until 4) {
                        val s = v * 0.026
                        renderVoiceNote(pcm, sr, bStart + s, bDur - s, chord[v] + driftSemi, amplitude = 0.14)
                    }
                } else {
                    val chord = intArrayOf(48, 55, 60, 64)
                    for (v in 0 until 4) {
                        renderVoiceNote(pcm, sr, bStart, bDur, chord[v] + driftSemi, amplitude = 0.14)
                    }
                }
            }
            tCursor += 4 * mBeat
        }

        val dummyLayouts = listOf(
            MeasureLayoutBox(1, 0, 0, 0.1f, 0.1f, 0.4f, 0.2f),
            MeasureLayoutBox(totalMeasures, 0, 2, 0.5f, 0.6f, 0.9f, 0.8f)
        )
        val report = SoundClinicAnalyzer().analyzeAudioOnly(
            audio16k = AudioBuffer(pcm, sr, "audio_only.wav"),
            pageLayouts = dummyLayouts,
            estimatedMeasureCount = totalMeasures,
            userBpmHint = 120.0
        )

        assertEquals(AnalysisMode.AUDIO_ONLY_WITH_PDF, report.mode)
        assertEquals(totalMeasures, report.totalMeasures)

        // Truthfulness invariants: NEVER fabricate score-dependent wrong tones or part attributions
        assertFalse(
            "Audio-only must NEVER emit HARMONY_WRONG_TONE",
            report.issues.any { it.type == IssueType.HARMONY_WRONG_TONE }
        )
        assertTrue(
            "Audio-only must NEVER fabricate attributedParts",
            report.issues.all { it.attributedParts.isEmpty() }
        )

        assertTrue(
            "Expected HARMONY_UNISON_SPREAD detected; issues=${report.issues}",
            report.issues.any { it.type == IssueType.HARMONY_UNISON_SPREAD }
        )
        assertTrue(
            "Expected HARMONY_CHORD_DRIFT detected; issues=${report.issues}",
            report.issues.any { it.type == IssueType.HARMONY_CHORD_DRIFT }
        )
        assertTrue(
            "Expected RHYTHM_RUSHING or RHYTHM_ENSEMBLE_SPREAD detected; issues=${report.issues}",
            report.issues.any { it.type == IssueType.RHYTHM_RUSHING || it.type == IssueType.RHYTHM_ENSEMBLE_SPREAD }
        )
    }

    @Test
    fun `empty and silent audio produce valid reports with warnings and no crashes`() {
        val bundle = buildSatbScore(measureCount = 4, bpm = 120.0)
        val analyzer = SoundClinicAnalyzer()

        val emptyReport = analyzer.analyzeWithScore(
            AudioBuffer(FloatArray(0), 16000, "empty.wav"),
            bundle.score,
            bundle.timeline
        )
        assertEquals(0f, emptyReport.alignmentConfidence, 1e-6f)
        assertTrue(emptyReport.issues.isEmpty())
        assertTrue(emptyReport.warnings.isNotEmpty())
        assertEquals(4, emptyReport.measureDiagnostics.size)

        val silentReport = analyzer.analyzeAudioOnly(
            AudioBuffer(FloatArray(32000), 16000, "silent.wav"),
            estimatedMeasureCount = 4
        )
        assertEquals(AnalysisMode.AUDIO_ONLY, silentReport.mode)
        assertEquals(0f, silentReport.alignmentConfidence, 1e-6f)
        assertTrue(silentReport.issues.isEmpty())
        assertTrue(silentReport.warnings.isNotEmpty())
    }

    @Test
    fun `justIntonationTolerance gives +5c allowance on 3rds and sharp-dragging-early faults are detected`() {
        val sr = 16000
        val bundle = buildSatbScore(measureCount = 12, bpm = 120.0)

        // Compute measure timing with -10% dragging in measures 6..8
        val measureAudioStart = HashMap<Int, Double>()
        val measureAudioScale = HashMap<Int, Double>()
        var cursorSec = 0.0
        for (m in 1..12) {
            measureAudioStart[m] = cursorSec
            val tempoMul = if (m in 6..8) 0.90 else 1.0
            measureAudioScale[m] = tempoMul
            cursorSec += 2.0 / tempoMul
        }
        val pcm = FloatArray(((cursorSec + 0.5) * sr).toInt())

        for (spec in bundle.sliceSpecs) {
            val m = spec.measureNumber
            val mStartAudio = measureAudioStart.getValue(m)
            val scale = measureAudioScale.getValue(m)
            val localOffset = (spec.scoreStartSec - (m - 1) * 2.0) / scale
            val baseStart = mStartAudio + localOffset
            val baseDur = (spec.scoreDurSec / scale) - 0.05

            for (v in 0 until 4) {
                var pitch = spec.pitches[v].toDouble()
                var vStart = baseStart
                var vDur = baseDur

                // Measure 1 beat 1: Lead is Major 3rd (E4 = 64 over C3 = 48) flat by -25c -> tests JI +5c tolerance
                if (m == 1 && spec.beatInMeasure == 0.0 && v == 3) {
                    pitch -= 0.25
                }
                // Measure 4: Alto sharp by +30c
                if (m == 4 && v == 2) {
                    pitch += 0.30
                }
                // Measure 10 beat 3: Early onset by -75ms (isolated beat relative to surrounding grid)
                if (m == 10 && spec.beatInMeasure == 2.0) {
                    vStart -= 0.075
                    vDur += 0.025
                }

                renderVoiceNote(pcm, sr, vStart, vDur, pitch)
            }
        }

        val analyzer = SoundClinicAnalyzer()
        val audio = AudioBuffer(pcm, sr, "ji_sharp_drag_early.wav")

        val reportJiOn = analyzer.analyzeWithScore(
            audio,
            bundle.score,
            bundle.timeline,
            AnalysisConfig(justIntonationTolerance = true)
        )
        assertFalse(
            "Expected JI +5c tolerance to forgive -25c Major 3rd in m1; issues=${reportJiOn.issues}",
            reportJiOn.issues.any { it.measureNumber == 1 && it.type == IssueType.HARMONY_FLAT && "Lead" in it.attributedParts }
        )
        assertTrue(
            "Expected HARMONY_SHARP in m4; issues=${reportJiOn.issues}",
            reportJiOn.issues.any { it.measureNumber == 4 && it.type == IssueType.HARMONY_SHARP }
        )
        assertTrue(
            "Expected RHYTHM_DRAGGING in m6..8; issues=${reportJiOn.issues}",
            reportJiOn.issues.any { it.type == IssueType.RHYTHM_DRAGGING }
        )
        assertTrue(
            "Expected RHYTHM_EARLY_ONSET in m10; issues=${reportJiOn.issues}",
            reportJiOn.issues.any { it.measureNumber == 10 && it.type == IssueType.RHYTHM_EARLY_ONSET }
        )

        val reportJiOff = analyzer.analyzeWithScore(
            audio,
            bundle.score,
            bundle.timeline,
            AnalysisConfig(justIntonationTolerance = false)
        )
        assertTrue(
            "Expected -25c Major 3rd flagged when justIntonationTolerance=false; issues=${reportJiOff.issues}",
            reportJiOff.issues.any { it.measureNumber == 1 && it.type == IssueType.HARMONY_FLAT && "Lead" in it.attributedParts }
        )
    }

    @Test
    fun `mismatched audio triggers low alignment confidence warning`() {
        val sr = 16000
        val bundle = buildSatbScore(measureCount = 6, bpm = 120.0)
        // Constant F#2 drone (unrelated pitch class F# vs C/F/G/Am)
        val pcm = FloatArray(12 * sr)
        for (sec in 0 until 12) {
            renderVoiceNote(pcm, sr, sec.toDouble(), 0.95, 42.0, amplitude = 0.4)
        }
        val report = SoundClinicAnalyzer().analyzeWithScore(
            AudioBuffer(pcm, sr, "mismatch.wav"),
            bundle.score,
            bundle.timeline
        )
        assertTrue(
            "Expected low alignmentConfidence < 0.45f, was ${report.alignmentConfidence}",
            report.alignmentConfidence < 0.45f
        )
        assertTrue("Expected alignment warning when confidence < 0.45f", report.warnings.isNotEmpty())
    }

    @Test
    fun `analyzeAudioOnly honors AnalysisConfig spreadWarnMs and REHEARSAL sensitivity preset`() {
        val sr = 16000
        val totalMeasures = 8
        val beatSec = 0.5 // 120 BPM
        val pcm = FloatArray((17.0 * sr).toInt())
        val chord = intArrayOf(48, 55, 60, 64)

        var tCursor = 0.2
        for (m in 1..totalMeasures) {
            for (b in 0 until 4) {
                val bStart = tCursor + b * beatSec
                val bDur = beatSec - 0.05
                if (m == 4 && b == 0) {
                    // Moderate staggered entrance (~78ms total stagger -> ~50..68ms ODF 2*sigma spread):
                    // flagged under STANDARD (spreadWarnMs=50ms) & STRICT (42ms), forgiven under REHEARSAL (75ms)
                    for (v in 0 until 4) {
                        val s = v * 0.026
                        renderVoiceNote(pcm, sr, bStart + s, bDur - s, chord[v].toDouble(), amplitude = 0.14)
                    }
                } else {
                    for (v in 0 until 4) {
                        renderVoiceNote(pcm, sr, bStart, bDur, chord[v].toDouble(), amplitude = 0.14)
                    }
                }
            }
            tCursor += 4 * beatSec
        }

        val audio = AudioBuffer(pcm, sr, "audio_only_spread_sensitivity.wav")
        val analyzer = SoundClinicAnalyzer()

        val strictReport = analyzer.analyzeAudioOnly(
            audio16k = audio,
            estimatedMeasureCount = totalMeasures,
            userBpmHint = 120.0,
            config = AnalysisConfig.fromSensitivity(AnalysisSensitivity.STRICT)
        )
        val strictSpreads = strictReport.issues.filter { it.type == IssueType.RHYTHM_ENSEMBLE_SPREAD }
        assertTrue(
            "Expected STRICT sensitivity (spreadWarnMs=42ms) to detect RHYTHM_ENSEMBLE_SPREAD; issues=${strictReport.issues}",
            strictSpreads.isNotEmpty()
        )
        val observedSpreadMs = strictSpreads.maxOf { it.deviationMs ?: 0.0 }

        val rehearsalConfig = AnalysisConfig.fromSensitivity(AnalysisSensitivity.REHEARSAL)
        val rehearsalReport = analyzer.analyzeAudioOnly(
            audio16k = audio,
            estimatedMeasureCount = totalMeasures,
            userBpmHint = 120.0,
            config = rehearsalConfig
        )
        val rehearsalSpreads = rehearsalReport.issues.filter { it.type == IssueType.RHYTHM_ENSEMBLE_SPREAD }

        // Every emitted spread under REHEARSAL must strictly honor config.spreadWarnMs (75ms)
        assertTrue(
            "All REHEARSAL spread issues must have deviationMs >= ${rehearsalConfig.spreadWarnMs}, got $rehearsalSpreads",
            rehearsalSpreads.all { (it.deviationMs ?: 0.0) >= rehearsalConfig.spreadWarnMs }
        )
        // And an explicit high spreadWarnMs above the measured spread must suppress it cleanly
        val highSpreadConfig = AnalysisConfig(
            spreadWarnMs = observedSpreadMs + 25.0,
            spreadCritMs = observedSpreadMs + 50.0
        )
        val suppressedReport = analyzer.analyzeAudioOnly(
            audio16k = audio,
            estimatedMeasureCount = totalMeasures,
            userBpmHint = 120.0,
            config = highSpreadConfig
        )
        assertTrue(
            "Expected audio-only attack spread to honor custom config.spreadWarnMs=${highSpreadConfig.spreadWarnMs}, " +
                "but got ${suppressedReport.issues.filter { it.type == IssueType.RHYTHM_ENSEMBLE_SPREAD }}",
            suppressedReport.issues.none { it.type == IssueType.RHYTHM_ENSEMBLE_SPREAD }
        )
        if (observedSpreadMs < rehearsalConfig.spreadWarnMs) {
            assertTrue(
                "Expected REHEARSAL preset (spreadWarnMs=75ms) to suppress ${observedSpreadMs}ms spread, got $rehearsalSpreads",
                rehearsalSpreads.isEmpty()
            )
        }
    }
}
