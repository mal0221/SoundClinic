package com.soundclinic.dsp

import com.soundclinic.model.AnalysisConfig
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ChordSlice
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreReferenceTimeline
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Aggregated harmony diagnosis output from [HarmonyDeviationDetector].
 */
data class HarmonyDetectionResult(
    val issues: List<ClinicIssue>,
    val measurePitchDriftCents: Map<Int, Double>,
    val overallPitchDriftCents: Double?
)

/**
 * Diagnoses choral intonation errors, choir pitch drift, missing chord tones, and wrong tones
 * using fine-cent pitch salience and direct harmonic-branch energy summaries.
 */
class HarmonyDeviationDetector {

    fun detect(
        score: ScoreDocument,
        timeline: ScoreReferenceTimeline,
        alignment: AlignmentResult,
        salience: PitchSalienceResult,
        config: AnalysisConfig
    ): HarmonyDetectionResult {
        if (salience.numFrames == 0 || timeline.chordSlices.isEmpty()) {
            return HarmonyDetectionResult(emptyList(), emptyMap(), null)
        }

        val partNameById = score.parts.associate { it.id to it.name }
        val measureByNumber = score.measures.associateBy { it.number }

        var peakRms = 0f
        for (r in salience.frameRms) {
            if (r > peakRms) peakRms = r
        }
        if (peakRms < 1e-4f) {
            return HarmonyDetectionResult(emptyList(), emptyMap(), null)
        }
        val activeRmsThresh = max(1e-4f, min(0.015f, peakRms * 0.08f))

        val measureDevs = LinkedHashMap<Int, ArrayList<Double>>()
        val sliceCandidates = ArrayList<ClinicIssue>()

        val avgSalience = FloatArray(PitchSalienceExtractor.NUM_CENT_BINS)
        val avgDirect = FloatArray(PitchSalienceExtractor.NUM_SEMITONES)
        val sumSalience = DoubleArray(PitchSalienceExtractor.NUM_CENT_BINS)
        val sumDirect = DoubleArray(PitchSalienceExtractor.NUM_SEMITONES)

        for (slice in timeline.chordSlices) {
            val expected = slice.expectedPitches
            if (expected.isEmpty()) continue

            val audioStart = alignment.scoreToAudioSec(slice.startSec)
            val audioEnd = alignment.scoreToAudioSec(slice.endSec)
            val audioDur = audioEnd - audioStart
            if (audioDur < MIN_SLICE_DURATION_SEC || (slice.endSec - slice.startSec) < 0.100) {
                continue
            }

            val trimStart = audioStart + EDGE_TRIM_SEC
            val trimEnd = audioEnd - EDGE_TRIM_SEC
            if (trimEnd <= trimStart) continue

            val fStart = ceil(trimStart / salience.hopSec).toInt()
                .coerceIn(0, salience.numFrames - 1)
            val fEnd = floor(trimEnd / salience.hopSec).toInt()
                .coerceIn(fStart, salience.numFrames - 1)

            sumSalience.fill(0.0)
            sumDirect.fill(0.0)
            val activeFrames = ArrayList<Int>(fEnd - fStart + 1)
            for (f in fStart..fEnd) {
                if (salience.frameRms[f] >= activeRmsThresh) {
                    activeFrames.add(f)
                    val salBase = f * PitchSalienceExtractor.NUM_CENT_BINS
                    for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
                        val sVal = salience.salience[salBase + b]
                        if (sVal.isFinite()) sumSalience[b] += sVal.toDouble()
                    }
                    val dirBase = f * PitchSalienceExtractor.NUM_SEMITONES
                    for (s in 0 until PitchSalienceExtractor.NUM_SEMITONES) {
                        val dVal = salience.directSemitoneEnergy[dirBase + s]
                        if (dVal.isFinite()) sumDirect[s] += dVal.toDouble()
                    }
                }
            }
            val activeCount = activeFrames.size
            if (activeCount == 0) continue

            val invCount = 1.0 / activeCount.toDouble()
            var globalMaxSal = 0f
            for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
                val raw = (sumSalience[b] * invCount).toFloat()
                val v = if (raw.isFinite()) raw else 0f
                avgSalience[b] = v
                if (v > globalMaxSal) globalMaxSal = v
            }
            var globalMaxDirect = 0f
            for (s in 0 until PitchSalienceExtractor.NUM_SEMITONES) {
                val raw = (sumDirect[s] * invCount).toFloat()
                val v = if (raw.isFinite()) raw else 0f
                avgDirect[s] = v
                if (v > globalMaxDirect) globalMaxDirect = v
            }
            if (globalMaxSal <= 1e-5f || globalMaxDirect <= 1e-6f) continue

            val inRangeExpected = expected.filter {
                it in PitchSalienceExtractor.BASE_MIDI until (PitchSalienceExtractor.BASE_MIDI + PitchSalienceExtractor.NUM_SEMITONES)
            }
            if (inRangeExpected.isEmpty()) continue

            val salAtExpected = HashMap<Int, Float>(inRangeExpected.size)
            val dirAtExpected = HashMap<Int, Float>(inRangeExpected.size)
            var maxExpectedSal = 0f
            var maxExpectedDir = 0f
            for (p in inRangeExpected) {
                val expBin = (p - PitchSalienceExtractor.BASE_MIDI) * 10
                val lo = (expBin - 4).coerceAtLeast(0)
                val hi = (expBin + 4).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 1)
                var pk = 0f
                for (b in lo..hi) {
                    if (avgSalience[b] > pk) pk = avgSalience[b]
                }
                salAtExpected[p] = pk
                if (pk > maxExpectedSal) maxExpectedSal = pk

                val d = avgDirect[p - PitchSalienceExtractor.BASE_MIDI]
                dirAtExpected[p] = d
                if (d > maxExpectedDir) maxExpectedDir = d
            }

            val refSal = max(maxExpectedSal, globalMaxSal * 0.5f)
            val refDir = max(maxExpectedDir, globalMaxDirect * 0.5f)

            // 1. Detect wrong tones first so displaced expected notes aren't double-reported as missing
            val explainedByWrongTone = HashSet<Int>()
            val maxChordPeak = max(globalMaxSal, maxExpectedSal)
            val wrongThreshold = 0.42f * maxChordPeak

            for (b in 1 until (PitchSalienceExtractor.NUM_CENT_BINS - 1)) {
                val val0 = avgSalience[b]
                if (val0 <= wrongThreshold || val0 <= avgSalience[b - 1] || val0 < avgSalience[b + 1]) {
                    continue
                }

                val refinedBin = refinePeakBin(avgSalience, b)
                val obsMidiFloat = PitchSalienceExtractor.BASE_MIDI + refinedBin / 10.0
                val obsCents = obsMidiFloat * 100.0
                val obsMidiInt = obsMidiFloat.roundToInt()
                    .coerceIn(PitchSalienceExtractor.BASE_MIDI, PitchSalienceExtractor.BASE_MIDI + PitchSalienceExtractor.NUM_SEMITONES - 1)

                if (!isFarFromExpectedAndOvertones(obsCents, expected)) continue

                // Suppress octave-below / subharmonic ghosts via direct harmonic-branch fundamental check
                val floorSemi = floor(obsMidiFloat).toInt()
                    .coerceIn(PitchSalienceExtractor.BASE_MIDI, PitchSalienceExtractor.BASE_MIDI + PitchSalienceExtractor.NUM_SEMITONES - 1)
                val ceilSemi = ceil(obsMidiFloat).toInt()
                    .coerceIn(PitchSalienceExtractor.BASE_MIDI, PitchSalienceExtractor.BASE_MIDI + PitchSalienceExtractor.NUM_SEMITONES - 1)
                val obsDirect = max(
                    avgDirect[floorSemi - PitchSalienceExtractor.BASE_MIDI],
                    avgDirect[ceilSemi - PitchSalienceExtractor.BASE_MIDI]
                )
                if (obsDirect < 0.20f * refDir) continue

                val attribution = attributeWrongTone(
                    obsMidiFloat = obsMidiFloat,
                    inRangeExpected = inRangeExpected,
                    salAtExpected = salAtExpected,
                    dirAtExpected = dirAtExpected,
                    refSal = refSal,
                    refDir = refDir,
                    slice = slice,
                    partNameById = partNameById
                )
                attribution.displacedPitch?.let { explainedByWrongTone.add(it) }

                val expNoteStr = attribution.displacedPitch?.let { MusicTheoryUtil.midiToNoteName(it) }
                    ?: expected.joinToString("/") { MusicTheoryUtil.midiToNoteName(it) }
                val obsNoteStr = MusicTheoryUtil.midiToNoteName(obsMidiInt)
                val partLabel = formatPartLabel(attribution.parts)

                sliceCandidates.add(
                    ClinicIssue(
                        id = buildSliceIssueId(
                            prefix = "wrong",
                            measureNumber = slice.measureNumber,
                            beatInMeasure = slice.beatInMeasure,
                            pitch = obsMidiInt,
                            parts = attribution.parts
                        ),
                        category = IssueCategory.HARMONY,
                        type = IssueType.HARMONY_WRONG_TONE,
                        severity = IssueSeverity.CRITICAL,
                        measureNumber = slice.measureNumber,
                        beatInMeasure = slice.beatInMeasure,
                        scoreStartSec = slice.startSec,
                        scoreEndSec = slice.endSec,
                        audioStartSec = audioStart,
                        audioEndSec = audioEnd,
                        expectedMidiPitches = attribution.displacedPitch?.let { intArrayOf(it) } ?: expected,
                        observedMidiPitch = obsMidiInt,
                        attributedParts = attribution.parts,
                        attributionConfidence = attribution.confidence,
                        titleJa = "${partLabel}の誤音（$obsNoteStr → 楽譜は$expNoteStr）",
                        detailJa = "第${slice.measureNumber}小節 ${formatBeat(slice.beatInMeasure)}拍目で、" +
                            "楽譜の音高（$expNoteStr）に対して${obsNoteStr}付近の音が強く発音されています。",
                        adviceJa = "${partLabel}の直前の音からの音程進行を確認し、${expNoteStr}へ正確に着地する音取り練習を行ってください。"
                    )
                )
            }

            // 2. Missing chord tones (>= 180 ms, chord has >= 2 expected pitches)
            if (audioDur >= MIN_MISSING_DURATION_SEC && inRangeExpected.size >= 2) {
                val chordMedSal = medianOfValues(inRangeExpected.map { salAtExpected[it] ?: 0f })
                val chordMedDir = medianOfValues(inRangeExpected.map { dirAtExpected[it] ?: 0f })
                if (chordMedSal > 0.05f && chordMedDir > 1e-5f) {
                    for (p in inRangeExpected) {
                        if (p in explainedByWrongTone) continue
                        val sVal = salAtExpected[p] ?: 0f
                        val dVal = dirAtExpected[p] ?: 0f
                        val hasSubharmonicCrosstalk = inRangeExpected.any { q ->
                            (q > p && (q - p == 12 || q - p == 19 || q - p == 24) &&
                                (salAtExpected[q] ?: 0f) >= 0.35f * chordMedSal) ||
                                (q < p && (p - q == 7) &&
                                    (salAtExpected[q] ?: 0f) >= 0.35f * chordMedSal)
                        }
                        val hasLowerHarmonicSource = inRangeExpected.any { q ->
                            q < p && (p - q == 12 || p - q == 19 || p - q == 24)
                        }
                        val isMissing = if (hasSubharmonicCrosstalk && !hasLowerHarmonicSource) {
                            // Upper octaves and fifth-below 3rd-harmonic/2 inflate salience[p]; trust direct fundamental
                            sVal < 0.65f * chordMedSal && dVal < 0.15f * chordMedDir
                        } else {
                            sVal < 0.18f * chordMedSal && dVal < 0.15f * chordMedDir
                        }
                        if (isMissing) {
                            val parts = resolveParts(slice.partByPitch[p].orEmpty(), partNameById)
                            val conf = voiceConfidence(parts, p, inRangeExpected)
                            val partLabel = formatPartLabel(parts)
                            val noteName = MusicTheoryUtil.midiToNoteName(p)
                            sliceCandidates.add(
                                ClinicIssue(
                                    id = buildSliceIssueId(
                                        prefix = "missing",
                                        measureNumber = slice.measureNumber,
                                        beatInMeasure = slice.beatInMeasure,
                                        pitch = p,
                                        parts = parts
                                    ),
                                    category = IssueCategory.HARMONY,
                                    type = IssueType.HARMONY_MISSING_TONE,
                                    severity = IssueSeverity.WARNING,
                                    measureNumber = slice.measureNumber,
                                    beatInMeasure = slice.beatInMeasure,
                                    scoreStartSec = slice.startSec,
                                    scoreEndSec = slice.endSec,
                                    audioStartSec = audioStart,
                                    audioEndSec = audioEnd,
                                    expectedMidiPitches = intArrayOf(p),
                                    attributedParts = parts,
                                    attributionConfidence = conf,
                                    titleJa = "${partLabel}の音欠け・声量不足（$noteName）",
                                    detailJa = "第${slice.measureNumber}小節 ${formatBeat(slice.beatInMeasure)}拍目で、" +
                                        "和音構成音${noteName}（${partLabel}）の響きが周囲のパートに対して大きく不足しています。",
                                    adviceJa = "${partLabel}は他の声部に埋もれないよう、子音と母音のアタックを明確にして${noteName}を響かせてください。"
                                )
                            )
                        }
                    }
                }
            }

            // 3. Intonation (HARMONY_FLAT / HARMONY_SHARP) & measure pitch drift accumulation
            val bassPitch = expected.minOrNull() ?: inRangeExpected.first()
            for (p in inRangeExpected) {
                if (p in explainedByWrongTone) continue
                val sVal = salAtExpected[p] ?: 0f
                val dVal = dirAtExpected[p] ?: 0f
                if (sVal < 0.18f * refSal && dVal < 0.15f * refDir) continue

                val hasUpperSubSource = inRangeExpected.any { q ->
                    q > p && (q - p == 12 || q - p == 19 || q - p == 24)
                }
                val hasLowerHarmSource = inRangeExpected.any { q ->
                    q < p && (p - q == 12 || p - q == 19 || p - q == 24)
                }

                val devCents: Double = if (hasUpperSubSource && !hasLowerHarmSource) {
                    val directOffsets = activeFrames.mapNotNull { salience.directCentOffsetAt(it, p) }
                    if (directOffsets.size >= max(2, activeCount / 2)) {
                        val sorted = directOffsets.sorted()
                        sorted[sorted.size / 2].toDouble()
                    } else {
                        computeSalienceDevCents(avgSalience, p, inRangeExpected, refSal) ?: continue
                    }
                } else {
                    computeSalienceDevCents(avgSalience, p, inRangeExpected, refSal) ?: continue
                }

                if (abs(devCents) <= 65.0) {
                    measureDevs.getOrPut(slice.measureNumber) { ArrayList() }.add(devCents)
                }

                if (abs(devCents) > 48.0) continue

                val intervalAboveBass = (p - bassPitch) % 12
                val jiTolerance = if (
                    config.justIntonationTolerance &&
                    p > bassPitch &&
                    intervalAboveBass in JI_SENSITIVE_INTERVALS
                ) {
                    5.0
                } else {
                    0.0
                }
                val warnThresh = config.harmonyWarnCents + jiTolerance
                val critThresh = config.harmonyCritCents + jiTolerance

                if (abs(devCents) >= warnThresh) {
                    val severity = if (abs(devCents) >= critThresh) {
                        IssueSeverity.CRITICAL
                    } else {
                        IssueSeverity.WARNING
                    }
                    val type = if (devCents < 0.0) IssueType.HARMONY_FLAT else IssueType.HARMONY_SHARP
                    val parts = resolveParts(slice.partByPitch[p].orEmpty(), partNameById)
                    val conf = voiceConfidence(parts, p, inRangeExpected)
                    val partLabel = formatPartLabel(parts)
                    val noteName = MusicTheoryUtil.midiToNoteName(p)
                    val absCents = abs(devCents).roundToInt()
                    val signedStr = if (devCents < 0) "-${absCents}¢" else "+${absCents}¢"
                    val dirWord = if (devCents < 0) "低め" else "高め"
                    val advice = if (devCents < 0) {
                        "${partLabel}は息の支えを保ち、母音のポジションを少し上あご側へ集めて${absCents}セントほど高めに意識してください。"
                    } else {
                        "${partLabel}は喉や顎の力みを抜き、下パートの倍音に溶け込むように音程をわずかに落ち着かせてください。"
                    }

                    sliceCandidates.add(
                        ClinicIssue(
                            id = buildSliceIssueId(
                                prefix = "int",
                                measureNumber = slice.measureNumber,
                                beatInMeasure = slice.beatInMeasure,
                                pitch = p,
                                parts = parts,
                                extra = type.name
                            ),
                            category = IssueCategory.HARMONY,
                            type = type,
                            severity = severity,
                            measureNumber = slice.measureNumber,
                            beatInMeasure = slice.beatInMeasure,
                            scoreStartSec = slice.startSec,
                            scoreEndSec = slice.endSec,
                            audioStartSec = audioStart,
                            audioEndSec = audioEnd,
                            deviationCents = devCents,
                            expectedMidiPitches = intArrayOf(p),
                            observedMidiPitch = p,
                            attributedParts = parts,
                            attributionConfidence = conf,
                            titleJa = "${partLabel}の音程が${dirWord}（$signedStr）",
                            detailJa = "第${slice.measureNumber}小節 ${formatBeat(slice.beatInMeasure)}拍目付近で、" +
                                "${partLabel}が基準音${noteName}より約${absCents}セント${dirWord}に発音されています。",
                            adviceJa = advice
                        )
                    )
                }
            }
        }

        // Compute per-measure median pitch drift, 4-measure smoothed drift, and overall drift
        val rawDriftByMeasure = LinkedHashMap<Int, Double>()
        for ((mNum, list) in measureDevs) {
            if (list.isNotEmpty()) {
                val sorted = list.sorted()
                rawDriftByMeasure[mNum] = sorted[sorted.size / 2]
            }
        }

        val activeMeasureNums = score.measures
            .map { it.number }
            .filter { rawDriftByMeasure.containsKey(it) }

        val smoothedDriftByMeasure = LinkedHashMap<Int, Double>(activeMeasureNums.size)
        for (i in activeMeasureNums.indices) {
            val lo = (i - 1).coerceAtLeast(0)
            val hi = (i + 2).coerceAtMost(activeMeasureNums.size - 1)
            var sum = 0.0
            for (j in lo..hi) {
                sum += rawDriftByMeasure[activeMeasureNums[j]] ?: 0.0
            }
            smoothedDriftByMeasure[activeMeasureNums[i]] = sum / (hi - lo + 1).toDouble()
        }

        val overallPitchDriftCents = if (activeMeasureNums.isNotEmpty()) {
            val activeRaw = activeMeasureNums.map { rawDriftByMeasure.getValue(it) }
            val k = max(1, ceil(0.15 * activeRaw.size).toInt())
            val firstMean = activeRaw.take(k).average()
            val lastMean = activeRaw.takeLast(k).average()
            lastMean - firstMean
        } else {
            null
        }

        val driftIssues = detectChoirPitchDriftIssues(
            activeMeasureNums = activeMeasureNums,
            smoothedDriftByMeasure = smoothedDriftByMeasure,
            measureByNumber = measureByNumber,
            alignment = alignment
        )

        val coalesced = coalesceSliceIssues(sliceCandidates)
        val allIssues = (driftIssues + coalesced).sortedWith(
            compareBy<ClinicIssue> { it.measureNumber }.thenBy { it.beatInMeasure }.thenBy { it.id }
        )

        return HarmonyDetectionResult(
            issues = allIssues,
            measurePitchDriftCents = rawDriftByMeasure,
            overallPitchDriftCents = overallPitchDriftCents
        )
    }

    private fun detectChoirPitchDriftIssues(
        activeMeasureNums: List<Int>,
        smoothedDriftByMeasure: Map<Int, Double>,
        measureByNumber: Map<Int, com.soundclinic.model.MeasureInfo>,
        alignment: AlignmentResult
    ): List<ClinicIssue> {
        if (activeMeasureNums.size < 2) return emptyList()
        val issues = ArrayList<ClinicIssue>()

        var runStartIdx = -1
        var runDir = 0 // -1 flat, +1 sharp

        fun flushRun(endIdx: Int) {
            if (runStartIdx < 0) return
            val len = endIdx - runStartIdx + 1
            if (len >= 2) {
                val mStart = activeMeasureNums[runStartIdx]
                val mEnd = activeMeasureNums[endIdx]
                var sumDrift = 0.0
                var maxAbs = 0.0
                for (k in runStartIdx..endIdx) {
                    val d = smoothedDriftByMeasure[activeMeasureNums[k]] ?: 0.0
                    sumDrift += d
                    if (abs(d) > maxAbs) maxAbs = abs(d)
                }
                val meanDrift = sumDrift / len.toDouble()
                val severity = if (maxAbs >= DRIFT_CRIT_CENTS) {
                    IssueSeverity.CRITICAL
                } else {
                    IssueSeverity.WARNING
                }
                val startInfo = measureByNumber[mStart]
                val endInfo = measureByNumber[mEnd]
                val sStart = startInfo?.startSec ?: 0.0
                val sEnd = (endInfo?.let { it.startSec + it.durationSec } ?: sStart).coerceAtLeast(sStart)
                val aStart = alignment.scoreToAudioSec(sStart)
                val aEnd = alignment.scoreToAudioSec(sEnd).coerceAtLeast(aStart)
                val absRound = abs(meanDrift).roundToInt()
                val signedStr = if (meanDrift < 0) "-${absRound}¢" else "+${absRound}¢"
                val dirJa = if (meanDrift < 0) "低下" else "上ずり"

                issues.add(
                    ClinicIssue(
                        id = "drift_${mStart}_${mEnd}",
                        category = IssueCategory.HARMONY,
                        type = IssueType.HARMONY_CHORD_DRIFT,
                        severity = severity,
                        measureNumber = mStart,
                        beatInMeasure = 0.0,
                        scoreStartSec = sStart,
                        scoreEndSec = sEnd,
                        audioStartSec = aStart,
                        audioEndSec = aEnd,
                        deviationCents = meanDrift,
                        attributedParts = emptyList(),
                        attributionConfidence = AttributionConfidence.ENSEMBLE,
                        titleJa = "アンサンブル全体のピッチドリフト（$signedStr）",
                        detailJa = "第${mStart}〜${mEnd}小節にかけて、合唱全体の平均ピッチが${dirJa}方向へ約${absRound}セントずれています。",
                        adviceJa = "フレーズの息継ぎ後に低音パートの基準音を全員で再共有し、母音の響きの高さを揃えてピッチを安定させてください。"
                    )
                )
            }
            runStartIdx = -1
            runDir = 0
        }

        for (i in activeMeasureNums.indices) {
            val drift = smoothedDriftByMeasure[activeMeasureNums[i]] ?: 0.0
            val dir = when {
                drift <= -DRIFT_WARN_CENTS -> -1
                drift >= DRIFT_WARN_CENTS -> 1
                else -> 0
            }
            if (dir == 0) {
                flushRun(i - 1)
            } else if (runStartIdx < 0) {
                runStartIdx = i
                runDir = dir
            } else if (dir != runDir || activeMeasureNums[i] != activeMeasureNums[i - 1] + 1) {
                flushRun(i - 1)
                runStartIdx = i
                runDir = dir
            }
        }
        flushRun(activeMeasureNums.size - 1)

        return issues
    }

    private fun coalesceSliceIssues(candidates: List<ClinicIssue>): List<ClinicIssue> {
        if (candidates.size <= 1) return candidates
        val grouped = LinkedHashMap<String, MutableList<ClinicIssue>>()
        for (c in candidates) {
            val partKey = c.attributedParts.joinToString(",")
            val pitchKey = if (c.type == IssueType.HARMONY_WRONG_TONE) {
                c.observedMidiPitch?.toString() ?: ""
            } else {
                c.expectedMidiPitches.firstOrNull()?.toString() ?: ""
            }
            val key = "${c.measureNumber}|${c.type.name}|$partKey|$pitchKey"
            grouped.getOrPut(key) { ArrayList() }.add(c)
        }

        val result = ArrayList<ClinicIssue>(grouped.size)
        val usedIds = HashSet<String>(grouped.size)
        for ((_, list) in grouped) {
            val chosen = if (list.size == 1) {
                list[0]
            } else {
                val first = list.minBy { it.scoreStartSec }
                val worst = list.maxBy {
                    val sevScore = if (it.severity == IssueSeverity.CRITICAL) 1000.0 else 0.0
                    sevScore + abs(it.deviationCents ?: 0.0)
                }
                worst.copy(
                    id = first.id,
                    beatInMeasure = first.beatInMeasure,
                    scoreStartSec = list.minOf { it.scoreStartSec },
                    scoreEndSec = list.maxOf { it.scoreEndSec },
                    audioStartSec = list.minOf { it.audioStartSec },
                    audioEndSec = list.maxOf { it.audioEndSec }
                )
            }
            val uniqueId = if (usedIds.add(chosen.id)) {
                chosen.id
            } else {
                var suffix = 2
                var candidate = "${chosen.id}_$suffix"
                while (!usedIds.add(candidate)) {
                    suffix++
                    candidate = "${chosen.id}_$suffix"
                }
                candidate
            }
            result.add(if (uniqueId == chosen.id) chosen else chosen.copy(id = uniqueId))
        }
        return result
    }

    private class WrongToneAttribution(
        val displacedPitch: Int?,
        val parts: List<String>,
        val confidence: AttributionConfidence
    )

    private fun attributeWrongTone(
        obsMidiFloat: Double,
        inRangeExpected: List<Int>,
        salAtExpected: Map<Int, Float>,
        dirAtExpected: Map<Int, Float>,
        refSal: Float,
        refDir: Float,
        slice: ChordSlice,
        partNameById: Map<String, String>
    ): WrongToneAttribution {
        // Look for an expected voice whose pitch is missing/depleted near the observed wrong pitch
        val depleted = inRangeExpected.filter { p ->
            (salAtExpected[p] ?: 0f) < 0.42f * refSal || (dirAtExpected[p] ?: 0f) < 0.35f * refDir
        }
        if (depleted.isNotEmpty()) {
            val bestPitch = depleted.minBy { abs(it.toDouble() - obsMidiFloat) }
            val parts = resolveParts(slice.partByPitch[bestPitch].orEmpty(), partNameById)
            val conf = if (depleted.size == 1 && parts.size == 1) {
                AttributionConfidence.HIGH
            } else if (parts.isNotEmpty()) {
                AttributionConfidence.MEDIUM
            } else {
                AttributionConfidence.LOW
            }
            return WrongToneAttribution(bestPitch, parts, conf)
        }

        val nearestPitch = inRangeExpected.minByOrNull { abs(it.toDouble() - obsMidiFloat) }
        if (nearestPitch != null && abs(nearestPitch.toDouble() - obsMidiFloat) <= 5.0) {
            val parts = resolveParts(slice.partByPitch[nearestPitch].orEmpty(), partNameById)
            val conf = if (parts.size == 1) AttributionConfidence.MEDIUM else AttributionConfidence.LOW
            return WrongToneAttribution(nearestPitch, parts, conf)
        }

        return WrongToneAttribution(null, emptyList(), AttributionConfidence.ENSEMBLE)
    }

    private fun isFarFromExpectedAndOvertones(obsCents: Double, expectedPitches: IntArray): Boolean {
        for (p in expectedPitches) {
            val baseCents = p * 100.0
            if (abs(obsCents - baseCents) < WRONG_TONE_MIN_DIST_CENTS) return false
            for (overtoneOffset in OVERTONE_CENTS) {
                if (abs(obsCents - (baseCents + overtoneOffset)) < WRONG_TONE_MIN_DIST_CENTS) {
                    return false
                }
            }
        }
        return true
    }

    private fun computeSalienceDevCents(
        avgSalience: FloatArray,
        pitch: Int,
        inRangeExpected: List<Int>,
        refSal: Float
    ): Double? {
        val expBin = (pitch - PitchSalienceExtractor.BASE_MIDI) * 10
        val neighborHalfBins = inRangeExpected
            .filter { it != pitch }
            .minOfOrNull { abs(it - pitch) * 5 - 1 }
            ?.coerceAtLeast(3)
            ?: 6
        val radius = min(6, neighborHalfBins)

        val peakBin = findBestPeakBin(avgSalience, expBin, radius) ?: return null
        if (avgSalience[peakBin] < 0.15f * refSal) return null
        val refinedBin = refinePeakBin(avgSalience, peakBin)
        return (refinedBin - expBin) * 10.0
    }

    private fun findBestPeakBin(salience: FloatArray, centerBin: Int, radius: Int): Int? {
        val lo = (centerBin - radius).coerceAtLeast(1)
        val hi = (centerBin + radius).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 2)
        if (lo > hi) return null

        var bestLocal = -1
        var bestLocalVal = -1f
        for (b in lo..hi) {
            val v = salience[b]
            if (v >= salience[b - 1] && v >= salience[b + 1] && v > bestLocalVal) {
                bestLocalVal = v
                bestLocal = b
            }
        }
        if (bestLocal >= 0) return bestLocal

        // Fallback to raw maximum only if it is well inside the search window (not a neighbor tail)
        var maxB = lo
        for (b in (lo + 1)..hi) {
            if (salience[b] > salience[maxB]) maxB = b
        }
        return if (maxB in (lo + 1) until hi) maxB else null
    }

    private fun refinePeakBin(arr: FloatArray, bin: Int): Double {
        if (bin <= 0 || bin >= arr.size - 1) return bin.toDouble()
        val sM = arr[bin - 1].toDouble()
        val s0 = arr[bin].toDouble()
        val sP = arr[bin + 1].toDouble()
        val denom = sM - 2.0 * s0 + sP
        val delta = if (denom < -1e-12) (0.5 * (sM - sP) / denom).coerceIn(-0.5, 0.5) else 0.0
        return bin + delta
    }

    private fun resolveParts(raw: List<String>, partNameById: Map<String, String>): List<String> =
        raw.map { partNameById[it] ?: it }.distinct()

    private fun voiceConfidence(
        parts: List<String>,
        pitch: Int,
        expectedPitches: List<Int>
    ): AttributionConfidence {
        if (parts.isEmpty()) return AttributionConfidence.ENSEMBLE
        if (parts.size > 1) return AttributionConfidence.MEDIUM
        val hasCloseNeighbor = expectedPitches.any { it != pitch && abs(it - pitch) <= 1 }
        return if (hasCloseNeighbor) AttributionConfidence.MEDIUM else AttributionConfidence.HIGH
    }

    private fun buildSliceIssueId(
        prefix: String,
        measureNumber: Int,
        beatInMeasure: Double,
        pitch: Int,
        parts: List<String>,
        extra: String? = null
    ): String {
        val beatToken = (beatInMeasure * 100.0).roundToInt().coerceAtLeast(0)
        val partToken = if (parts.isEmpty()) {
            "ensemble"
        } else {
            val slug = parts.joinToString("-") { p ->
                p.trim().replace(Regex("[^\\p{L}\\p{N}]+"), "_").trim('_').ifEmpty { "p" }
            }
            val hash = parts.joinToString("\u0000").hashCode().toUInt().toString(16)
            "${slug}_$hash"
        }
        return if (extra != null) {
            "${prefix}_${measureNumber}_b${beatToken}_${pitch}_${extra}_${partToken}"
        } else {
            "${prefix}_${measureNumber}_b${beatToken}_${pitch}_${partToken}"
        }
    }

    private fun formatPartLabel(parts: List<String>): String =
        if (parts.isEmpty()) "該当パート" else parts.joinToString("・")

    private fun formatBeat(beat: Double): String {
        val rounded = (beat + 1.0)
        return if (abs(rounded - rounded.roundToInt()) < 0.1) {
            rounded.roundToInt().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
    }

    private fun medianOfValues(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }

    companion object {
        private const val MIN_SLICE_DURATION_SEC = 0.150
        private const val MIN_MISSING_DURATION_SEC = 0.180
        private const val EDGE_TRIM_SEC = 0.015
        private const val WRONG_TONE_MIN_DIST_CENTS = 55.0

        private const val DRIFT_WARN_CENTS = 15.0
        private const val DRIFT_CRIT_CENTS = 25.0

        // Minor 3rd (3), Major 3rd (4), Minor 7th (10), Major 7th (11) above bass
        private val JI_SENSITIVE_INTERVALS = intArrayOf(3, 4, 10, 11)

        // Harmonic overtone cent offsets for h = 2..5
        private val OVERTONE_CENTS = doubleArrayOf(
            1200.0 * log2(2.0),
            1200.0 * log2(3.0),
            1200.0 * log2(4.0),
            1200.0 * log2(5.0)
        )
    }
}
