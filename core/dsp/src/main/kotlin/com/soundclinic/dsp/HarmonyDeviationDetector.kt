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

        val slices = timeline.chordSlices
        val sliceAudioStarts = DoubleArray(slices.size) { alignment.scoreToAudioSec(slices[it].startSec) }
        val sliceAudioEnds = DoubleArray(slices.size) { alignment.scoreToAudioSec(slices[it].endSec) }

        val avgSalience = FloatArray(PitchSalienceExtractor.NUM_CENT_BINS)
        val avgDirect = FloatArray(PitchSalienceExtractor.NUM_SEMITONES)
        val sumSalience = DoubleArray(PitchSalienceExtractor.NUM_CENT_BINS)
        val sumDirect = DoubleArray(PitchSalienceExtractor.NUM_SEMITONES)
        val bleedFreeAvgSalience = FloatArray(PitchSalienceExtractor.NUM_CENT_BINS)
        val bleedFreeAvgDirect = FloatArray(PitchSalienceExtractor.NUM_SEMITONES)

        for (sliceIdx in slices.indices) {
            val slice = slices[sliceIdx]
            val expected = slice.expectedPitches
            if (expected.isEmpty()) continue

            val audioStart = sliceAudioStarts[sliceIdx]
            val audioEnd = sliceAudioEnds[sliceIdx]
            val audioDur = audioEnd - audioStart
            if (audioDur < MIN_SLICE_DURATION_SEC || (slice.endSec - slice.startSec) < 0.100) {
                continue
            }

            val trimStart = audioStart + EDGE_TRIM_SEC
            val trimEnd = audioEnd - EDGE_TRIM_SEC
            val trimDur = trimEnd - trimStart
            if (trimDur <= 0.0) continue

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

            val preferFlats = (measureByNumber[slice.measureNumber]?.keyFifths ?: 0) < 0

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
            val maxChordDirect = max(globalMaxDirect, maxExpectedDir)

            // 1. Detect wrong tones first so displaced expected notes aren't double-reported as missing
            //    Emit at most 1 dominant wrong-tone candidate per sustained slice (>= 220 ms & >= 7 active frames).
            val explainedByWrongTone = HashSet<Int>()
            if (audioDur >= MIN_WRONG_TONE_DURATION_SEC && activeCount >= MIN_WRONG_TONE_ACTIVE_FRAMES) {
                val neighborIndices = collectNeighborSliceIndices(
                    sliceIdx = sliceIdx,
                    audioStart = audioStart,
                    audioEnd = audioEnd,
                    sliceAudioStarts = sliceAudioStarts,
                    sliceAudioEnds = sliceAudioEnds
                )
                val maxChordPeak = max(globalMaxSal, maxExpectedSal)
                val wrongThreshold = WRONG_TONE_SALIENCE_RATIO * maxChordPeak

                var bestBin = -1
                var bestObsMidiFloat = 0.0
                var bestObsMidiInt = 0
                var bestSal = wrongThreshold

                for (b in 1 until (PitchSalienceExtractor.NUM_CENT_BINS - 1)) {
                    val val0 = avgSalience[b]
                    if (val0 < wrongThreshold || val0 <= avgSalience[b - 1] || val0 < avgSalience[b + 1]) {
                        continue
                    }

                    val refinedBin = refinePeakBin(avgSalience, b)
                    val obsMidiFloat = PitchSalienceExtractor.BASE_MIDI + refinedBin / 10.0
                    val obsCents = obsMidiFloat * 100.0
                    val obsMidiInt = obsMidiFloat.roundToInt()
                        .coerceIn(PitchSalienceExtractor.BASE_MIDI, PitchSalienceExtractor.BASE_MIDI + PitchSalienceExtractor.NUM_SEMITONES - 1)

                    if (isSuppressedByExpected(obsCents, obsMidiInt, expected)) continue

                    // Suppress octave-below / subharmonic ghosts via direct harmonic-branch fundamental check
                    val obsDirect = directEnergyNearMidi(avgDirect, obsMidiFloat)
                    if (obsDirect < WRONG_TONE_DIRECT_RATIO * refDir) continue

                    // Suppress window-straddle bleed from adjacent slices (+-180 ms) unless sustained in bleed-free interior
                    if (!passesNeighborBleedCheck(
                            obsCents = obsCents,
                            obsMidiInt = obsMidiInt,
                            obsMidiFloat = obsMidiFloat,
                            bin = b,
                            expected = expected,
                            neighborIndices = neighborIndices,
                            slices = slices,
                            sliceAudioStarts = sliceAudioStarts,
                            sliceAudioEnds = sliceAudioEnds,
                            activeFrames = activeFrames,
                            salience = salience,
                            bleedFreeAvgSalience = bleedFreeAvgSalience,
                            bleedFreeAvgDirect = bleedFreeAvgDirect
                        )
                    ) {
                        continue
                    }

                    if (val0 > bestSal) {
                        bestSal = val0
                        bestBin = b
                        bestObsMidiFloat = obsMidiFloat
                        bestObsMidiInt = obsMidiInt
                    }
                }

                if (bestBin >= 0) {
                    val attribution = attributeWrongTone(
                        obsMidiFloat = bestObsMidiFloat,
                        inRangeExpected = inRangeExpected,
                        salAtExpected = salAtExpected,
                        dirAtExpected = dirAtExpected,
                        refSal = refSal,
                        refDir = refDir,
                        slice = slice,
                        partNameById = partNameById
                    )
                    attribution.displacedPitch?.let { explainedByWrongTone.add(it) }

                    val expNoteStr = attribution.displacedPitch?.let { MusicTheoryUtil.midiToNoteName(it, preferFlats) }
                        ?: expected.joinToString("/") { MusicTheoryUtil.midiToNoteName(it, preferFlats) }
                    val obsNoteStr = MusicTheoryUtil.midiToNoteName(bestObsMidiInt, preferFlats)
                    val partLabel = formatPartLabel(attribution.parts)

                    sliceCandidates.add(
                        ClinicIssue(
                            id = buildSliceIssueId(
                                prefix = "wrong",
                                measureNumber = slice.measureNumber,
                                beatInMeasure = slice.beatInMeasure,
                                pitch = bestObsMidiInt,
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
                            observedMidiPitch = bestObsMidiInt,
                            attributedParts = attribution.parts,
                            attributionConfidence = attribution.confidence,
                            titleJa = "${partLabel}の誤音（$obsNoteStr → 楽譜は$expNoteStr）",
                            detailJa = "第${slice.measureNumber}小節 ${formatBeat(slice.beatInMeasure)}拍目で、" +
                                "楽譜の音高（$expNoteStr）に対して${obsNoteStr}付近の音が強く発音されています。",
                            adviceJa = "${partLabel}の直前の音からの音程進行を確認し、${expNoteStr}へ正確に着地する音取り練習を行ってください。"
                        )
                    )
                }
            }

            // 2. Missing chord tones (>= 320 ms after edge trim, chord has >= 2 expected pitches)
            if (trimDur >= MIN_MISSING_TRIMMED_DURATION_SEC && inRangeExpected.size >= 2) {
                val chordMedSal = medianOfValues(inRangeExpected.map { salAtExpected[it] ?: 0f })
                val chordMedDir = medianOfValues(inRangeExpected.map { dirAtExpected[it] ?: 0f })
                if (chordMedSal > 0.05f && chordMedDir > 1e-5f) {
                    for (p in inRangeExpected) {
                        if (p in explainedByWrongTone) continue
                        val hasStrongSamePitchClass = inRangeExpected.any { q ->
                            q != p && (q % 12) == (p % 12) &&
                                ((salAtExpected[q] ?: 0f) >= 0.30f * chordMedSal ||
                                    (dirAtExpected[q] ?: 0f) >= 0.25f * chordMedDir)
                        }
                        if (hasStrongSamePitchClass) continue

                        val sVal = salAtExpected[p] ?: 0f
                        val dVal = dirAtExpected[p] ?: 0f
                        val hasSubharmonicCrosstalk = inRangeExpected.any { q ->
                            (q > p && (q - p == 7 || q - p == 19) && (salAtExpected[q] ?: 0f) >= 0.35f * chordMedSal) ||
                                (q < p && (p - q == 7) && (salAtExpected[q] ?: 0f) >= 0.35f * chordMedSal)
                        }
                        val hasLowerHarmonicSource = inRangeExpected.any { q ->
                            q < p && (p - q == 12 || p - q == 19 || p - q == 24)
                        }
                        val isMissing = if (hasSubharmonicCrosstalk && !hasLowerHarmonicSource) {
                            sVal < 0.50f * chordMedSal && dVal < MISSING_DIRECT_RATIO * chordMedDir
                        } else {
                            sVal < MISSING_SALIENCE_RATIO * chordMedSal && dVal < MISSING_DIRECT_RATIO * chordMedDir
                        }
                        if (isMissing) {
                            val parts = resolveParts(slice.partByPitch[p].orEmpty(), partNameById)
                            val conf = voiceConfidence(parts, p, inRangeExpected)
                            val partLabel = formatPartLabel(parts)
                            val noteName = MusicTheoryUtil.midiToNoteName(p, preferFlats)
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
            val canCheckIntonation = audioDur >= MIN_INTONATION_DURATION_SEC && activeCount >= MIN_INTONATION_ACTIVE_FRAMES
            for (p in inRangeExpected) {
                if (p in explainedByWrongTone) continue
                val sVal = salAtExpected[p] ?: 0f
                val dVal = dirAtExpected[p] ?: 0f
                if (sVal < 0.18f * refSal && dVal < 0.15f * refDir) continue
                if (dVal < 0.10f * maxChordDirect) continue

                val hasUpperSubSource = inRangeExpected.any { q ->
                    q > p && (q - p == 12 || q - p == 19 || q - p == 24)
                }
                val hasLowerHarmSource = inRangeExpected.any { q ->
                    q < p && (p - q == 12 || p - q == 19 || p - q == 24)
                }

                val useDirectOffsets = hasUpperSubSource && !hasLowerHarmSource
                val directOffsets = if (useDirectOffsets) {
                    activeFrames.mapNotNull { salience.directCentOffsetAt(it, p)?.toDouble() }
                } else {
                    emptyList()
                }
                val devCents: Double = if (useDirectOffsets && directOffsets.size >= max(2, activeCount / 2)) {
                    val sorted = directOffsets.sorted()
                    sorted[sorted.size / 2]
                } else {
                    computeSalienceDevCents(avgSalience, p, inRangeExpected, refSal) ?: continue
                }

                if (abs(devCents) <= 65.0) {
                    measureDevs.getOrPut(slice.measureNumber) { ArrayList() }.add(devCents)
                }

                if (!canCheckIntonation || dVal < INTONATION_MIN_DIRECT_RATIO * maxChordDirect) continue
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
                    val frameDevs = if (useDirectOffsets && directOffsets.size >= max(MIN_INTONATION_ACTIVE_FRAMES, activeCount / 2)) {
                        directOffsets
                    } else if (!useDirectOffsets) {
                        collectFrameSalienceDevs(salience, activeFrames, p, inRangeExpected)
                    } else {
                        emptyList()
                    }
                    if (!passesIntonationStabilityGate(frameDevs, devCents)) continue

                    val severity = if (abs(devCents) >= critThresh) {
                        IssueSeverity.CRITICAL
                    } else {
                        IssueSeverity.WARNING
                    }
                    val type = if (devCents < 0.0) IssueType.HARMONY_FLAT else IssueType.HARMONY_SHARP
                    val parts = resolveParts(slice.partByPitch[p].orEmpty(), partNameById)
                    val conf = voiceConfidence(parts, p, inRangeExpected)
                    val partLabel = formatPartLabel(parts)
                    val noteName = MusicTheoryUtil.midiToNoteName(p, preferFlats)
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
        val prioritizedSliceIssues = capPerMeasureHarmonyIssues(coalesced)
        val allIssues = (driftIssues + prioritizedSliceIssues).sortedWith(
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

    private fun capPerMeasureHarmonyIssues(issues: List<ClinicIssue>): List<ClinicIssue> {
        if (issues.size <= 1) return issues
        val byMeasure = LinkedHashMap<Int, MutableList<ClinicIssue>>()
        for (issue in issues) {
            byMeasure.getOrPut(issue.measureNumber) { ArrayList() }.add(issue)
        }
        val kept = ArrayList<ClinicIssue>(issues.size)
        for ((_, list) in byMeasure) {
            if (list.size <= MAX_SLICE_ISSUES_PER_MEASURE) {
                kept.addAll(list)
            } else {
                list.sortWith(
                    compareByDescending<ClinicIssue> { if (it.severity == IssueSeverity.CRITICAL) 1 else 0 }
                        .thenByDescending { harmonyImpactScore(it) }
                        .thenBy { it.beatInMeasure }
                        .thenBy { it.id }
                )
                for (i in 0 until MAX_SLICE_ISSUES_PER_MEASURE) {
                    kept.add(list[i])
                }
            }
        }
        return kept
    }

    private fun harmonyImpactScore(issue: ClinicIssue): Double {
        val durBonus = (issue.audioEndSec - issue.audioStartSec).coerceAtLeast(0.0) * 15.0
        val confBonus = when (issue.attributionConfidence) {
            AttributionConfidence.HIGH -> 5.0
            AttributionConfidence.MEDIUM -> 2.0
            else -> 0.0
        }
        return when (issue.type) {
            IssueType.HARMONY_WRONG_TONE -> 100.0 + durBonus + confBonus
            IssueType.HARMONY_MISSING_TONE -> 45.0 + durBonus + confBonus
            IssueType.HARMONY_FLAT, IssueType.HARMONY_SHARP -> abs(issue.deviationCents ?: 0.0) + durBonus * 0.25 + confBonus
            else -> abs(issue.deviationCents ?: 0.0) + durBonus
        }
    }

    private fun collectNeighborSliceIndices(
        sliceIdx: Int,
        audioStart: Double,
        audioEnd: Double,
        sliceAudioStarts: DoubleArray,
        sliceAudioEnds: DoubleArray
    ): List<Int> {
        val neighbors = ArrayList<Int>(4)
        val winStart = audioStart - NEIGHBOR_BLEED_WINDOW_SEC
        val winEnd = audioEnd + NEIGHBOR_BLEED_WINDOW_SEC
        var j = sliceIdx - 1
        while (j >= 0) {
            if (sliceAudioEnds[j] < winStart) break
            if (sliceAudioStarts[j] <= winEnd) {
                neighbors.add(j)
            }
            j--
        }
        j = sliceIdx + 1
        while (j < sliceAudioStarts.size) {
            if (sliceAudioStarts[j] > winEnd) break
            if (sliceAudioEnds[j] >= winStart) {
                neighbors.add(j)
            }
            j++
        }
        return neighbors
    }

    private fun isSuppressedByExpected(
        obsCents: Double,
        obsMidiInt: Int,
        expectedPitches: IntArray
    ): Boolean {
        for (p in expectedPitches) {
            if (matchesPitchOrOctaveOrHarmonic(obsCents, obsMidiInt, p, WRONG_TONE_SUPPRESS_CENTS)) {
                return true
            }
        }
        return false
    }

    private fun matchesPitchOrOctaveOrHarmonic(
        obsCents: Double,
        obsMidiInt: Int,
        refPitch: Int,
        tolCents: Double
    ): Boolean {
        val baseCents = refPitch * 100.0
        if (abs(obsCents - baseCents) < tolCents) return true
        // Explicit octave-doubling suppression (+-12, +-24)
        val midiDiff = abs(obsMidiInt - refPitch)
        if ((obsMidiInt % 12) == (refPitch % 12) && (midiDiff == 12 || midiDiff == 24)) {
            return true
        }
        for (offset in HARMONIC_AND_SUBHARMONIC_SUPPRESS_CENTS) {
            if (abs(obsCents - (baseCents + offset)) < tolCents) {
                return true
            }
        }
        return false
    }

    private fun matchesNeighborPitch(
        obsCents: Double,
        obsMidiInt: Int,
        neighborPitch: Int
    ): Boolean {
        val baseCents = neighborPitch * 100.0
        if (abs(obsCents - baseCents) <= NEIGHBOR_BLEED_CENTS) return true
        if ((obsMidiInt % 12) == (neighborPitch % 12) &&
            abs(obsCents - (obsMidiInt * 100.0)) <= NEIGHBOR_BLEED_CENTS
        ) {
            return true
        }
        for (offset in HARMONIC_AND_SUBHARMONIC_SUPPRESS_CENTS) {
            if (abs(obsCents - (baseCents + offset)) <= NEIGHBOR_BLEED_CENTS) {
                return true
            }
        }
        return false
    }

    private fun directEnergyNearMidi(avgDirect: FloatArray, midiFloat: Double): Float {
        val floorSemi = floor(midiFloat).toInt()
            .coerceIn(PitchSalienceExtractor.BASE_MIDI, PitchSalienceExtractor.BASE_MIDI + PitchSalienceExtractor.NUM_SEMITONES - 1)
        val ceilSemi = ceil(midiFloat).toInt()
            .coerceIn(PitchSalienceExtractor.BASE_MIDI, PitchSalienceExtractor.BASE_MIDI + PitchSalienceExtractor.NUM_SEMITONES - 1)
        return max(
            avgDirect[floorSemi - PitchSalienceExtractor.BASE_MIDI],
            avgDirect[ceilSemi - PitchSalienceExtractor.BASE_MIDI]
        )
    }

    internal fun passesNeighborBleedCheck(
        obsCents: Double,
        obsMidiInt: Int,
        obsMidiFloat: Double,
        bin: Int,
        expected: IntArray,
        neighborIndices: List<Int>,
        slices: List<ChordSlice>,
        sliceAudioStarts: DoubleArray,
        sliceAudioEnds: DoubleArray,
        activeFrames: List<Int>,
        salience: PitchSalienceResult,
        bleedFreeAvgSalience: FloatArray,
        bleedFreeAvgDirect: FloatArray
    ): Boolean {
        if (neighborIndices.isEmpty()) return true
        val contaminatingNeighbors = ArrayList<Int>(neighborIndices.size)
        for (j in neighborIndices) {
            val neighborPitches = slices[j].expectedPitches
            if (neighborPitches.any { q -> matchesNeighborPitch(obsCents, obsMidiInt, q) }) {
                contaminatingNeighbors.add(j)
            }
        }
        if (contaminatingNeighbors.isEmpty()) return true

        // Keep only active frames separated by >= 180 ms from every contaminating neighbor slice
        val bleedFreeFrames = ArrayList<Int>(activeFrames.size)
        for (f in activeFrames) {
            val tF = f * salience.hopSec
            var contaminated = false
            for (j in contaminatingNeighbors) {
                if (tF >= sliceAudioStarts[j] - NEIGHBOR_BLEED_WINDOW_SEC &&
                    tF <= sliceAudioEnds[j] + NEIGHBOR_BLEED_WINDOW_SEC
                ) {
                    contaminated = true
                    break
                }
            }
            if (!contaminated) {
                bleedFreeFrames.add(f)
            }
        }
        if (bleedFreeFrames.size < MIN_WRONG_TONE_BLEED_FREE_FRAMES) {
            return false
        }

        bleedFreeAvgSalience.fill(0f)
        bleedFreeAvgDirect.fill(0f)
        val inv = 1f / bleedFreeFrames.size.toFloat()
        for (f in bleedFreeFrames) {
            val salBase = f * PitchSalienceExtractor.NUM_CENT_BINS
            for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
                val v = salience.salience[salBase + b]
                if (v.isFinite()) bleedFreeAvgSalience[b] += v * inv
            }
            val dirBase = f * PitchSalienceExtractor.NUM_SEMITONES
            for (s in 0 until PitchSalienceExtractor.NUM_SEMITONES) {
                val v = salience.directSemitoneEnergy[dirBase + s]
                if (v.isFinite()) bleedFreeAvgDirect[s] += v * inv
            }
        }

        var bfMaxSal = 0f
        for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
            if (bleedFreeAvgSalience[b] > bfMaxSal) bfMaxSal = bleedFreeAvgSalience[b]
        }
        var bfMaxDir = 0f
        for (s in 0 until PitchSalienceExtractor.NUM_SEMITONES) {
            if (bleedFreeAvgDirect[s] > bfMaxDir) bfMaxDir = bleedFreeAvgDirect[s]
        }
        var bfMaxExpectedDir = 0f
        for (p in expected) {
            val idx = p - PitchSalienceExtractor.BASE_MIDI
            if (idx in 0 until PitchSalienceExtractor.NUM_SEMITONES && bleedFreeAvgDirect[idx] > bfMaxExpectedDir) {
                bfMaxExpectedDir = bleedFreeAvgDirect[idx]
            }
        }
        val bfRefDir = max(bfMaxExpectedDir, bfMaxDir * 0.5f)
        if (bfMaxSal <= 1e-5f || bfRefDir <= 1e-6f) return false
        val bfPeakLo = (bin - 2).coerceAtLeast(0)
        val bfPeakHi = (bin + 2).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 1)
        var bfCandSal = 0f
        for (b in bfPeakLo..bfPeakHi) {
            if (bleedFreeAvgSalience[b] > bfCandSal) bfCandSal = bleedFreeAvgSalience[b]
        }
        val bfObsDir = directEnergyNearMidi(bleedFreeAvgDirect, obsMidiFloat)
        return bfCandSal >= WRONG_TONE_SALIENCE_RATIO * bfMaxSal &&
            bfObsDir >= WRONG_TONE_DIRECT_RATIO * bfRefDir
    }

    private fun collectFrameSalienceDevs(
        salience: PitchSalienceResult,
        activeFrames: List<Int>,
        pitch: Int,
        inRangeExpected: List<Int>
    ): List<Double> {
        val expBin = (pitch - PitchSalienceExtractor.BASE_MIDI) * 10
        val neighborHalfBins = inRangeExpected
            .filter { it != pitch }
            .minOfOrNull { abs(it - pitch) * 5 - 1 }
            ?.coerceAtLeast(3)
            ?: 6
        val radius = min(6, neighborHalfBins)

        val devs = ArrayList<Double>(activeFrames.size)
        for (f in activeFrames) {
            val base = f * PitchSalienceExtractor.NUM_CENT_BINS
            var frameMax = 0f
            for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
                val v = salience.salience[base + b]
                if (v > frameMax) frameMax = v
            }
            if (frameMax <= 1e-5f) continue

            val peakBin = findBestPeakBinAtOffset(salience.salience, base, expBin, radius) ?: continue
            if (salience.salience[base + peakBin] < 0.12f * frameMax) continue
            val refined = refinePeakBinAtOffset(salience.salience, base, peakBin)
            devs.add((refined - expBin) * 10.0)
        }
        return devs
    }

    internal fun passesIntonationStabilityGate(
        frameDevs: List<Double>,
        devCents: Double
    ): Boolean {
        if (!devCents.isFinite() || frameDevs.size < MIN_INTONATION_ACTIVE_FRAMES) return false
        if (frameDevs.any { !it.isFinite() }) return false
        val sorted = frameDevs.sorted()
        val n = sorted.size
        val med = sorted[n / 2]
        val q25 = sorted[(n * 0.25).toInt()]
        val q75 = sorted[((n - 1) * 0.75).toInt()]
        val iqr = q75 - q25
        val absDevs = sorted.map { abs(it - med) }.sorted()
        val mad = absDevs[absDevs.size / 2]
        val sameSignCount = frameDevs.count {
            (devCents < 0.0 && it < 0.0) || (devCents > 0.0 && it > 0.0)
        }
        val minSameSign = ceil(0.75 * n).toInt()
        return iqr <= MAX_INTONATION_IQR_CENTS &&
            mad <= MAX_INTONATION_MAD_CENTS &&
            sameSignCount >= minSameSign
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

        val peakBin = findBestPeakBinAtOffset(avgSalience, 0, expBin, radius) ?: return null
        if (avgSalience[peakBin] < 0.15f * refSal) return null
        val refinedBin = refinePeakBinAtOffset(avgSalience, 0, peakBin)
        return (refinedBin - expBin) * 10.0
    }

    private fun findBestPeakBinAtOffset(
        salience: FloatArray,
        base: Int,
        centerBin: Int,
        radius: Int
    ): Int? {
        val lo = (centerBin - radius).coerceAtLeast(1)
        val hi = (centerBin + radius).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 2)
        if (lo > hi) return null

        var bestLocal = -1
        var bestLocalVal = -1f
        for (b in lo..hi) {
            val v = salience[base + b]
            if (v >= salience[base + b - 1] && v >= salience[base + b + 1] && v > bestLocalVal) {
                bestLocalVal = v
                bestLocal = b
            }
        }
        if (bestLocal >= 0) return bestLocal

        // Fallback to raw maximum only if it is well inside the search window (not a neighbor tail)
        var maxB = lo
        for (b in (lo + 1)..hi) {
            if (salience[base + b] > salience[base + maxB]) maxB = b
        }
        return if (maxB in (lo + 1) until hi) maxB else null
    }

    private fun refinePeakBin(arr: FloatArray, bin: Int): Double =
        refinePeakBinAtOffset(arr, 0, bin)

    private fun refinePeakBinAtOffset(arr: FloatArray, base: Int, bin: Int): Double {
        if (bin <= 0 || bin >= PitchSalienceExtractor.NUM_CENT_BINS - 1) return bin.toDouble()
        val sM = arr[base + bin - 1].toDouble()
        val s0 = arr[base + bin].toDouble()
        val sP = arr[base + bin + 1].toDouble()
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
        private const val MIN_WRONG_TONE_DURATION_SEC = 0.220
        private const val MIN_WRONG_TONE_ACTIVE_FRAMES = 7
        private const val MIN_WRONG_TONE_BLEED_FREE_FRAMES = 4
        private const val MIN_INTONATION_DURATION_SEC = 0.200
        private const val MIN_INTONATION_ACTIVE_FRAMES = 4
        private const val MIN_MISSING_TRIMMED_DURATION_SEC = 0.320
        private const val EDGE_TRIM_SEC = 0.015

        private const val NEIGHBOR_BLEED_WINDOW_SEC = 0.180
        private const val NEIGHBOR_BLEED_CENTS = 60.0
        private const val WRONG_TONE_SUPPRESS_CENTS = 65.0
        private const val WRONG_TONE_SALIENCE_RATIO = 0.60f
        private const val WRONG_TONE_DIRECT_RATIO = 0.42f

        private const val MISSING_SALIENCE_RATIO = 0.10f
        private const val MISSING_DIRECT_RATIO = 0.10f

        private const val INTONATION_MIN_DIRECT_RATIO = 0.15f
        private const val MAX_INTONATION_IQR_CENTS = 20.0
        private const val MAX_INTONATION_MAD_CENTS = 20.0
        private const val MAX_SLICE_ISSUES_PER_MEASURE = 2

        private const val DRIFT_WARN_CENTS = 15.0
        private const val DRIFT_CRIT_CENTS = 25.0

        // Minor 3rd (3), Major 3rd (4), Minor 7th (10), Major 7th (11) above bass
        private val JI_SENSITIVE_INTERVALS = intArrayOf(3, 4, 10, 11)

        // Overtone (+12, +19, +24, +28, +31) and 5-harmonic subharmonic (-12, -19) cent offsets
        private val HARMONIC_AND_SUBHARMONIC_SUPPRESS_CENTS = doubleArrayOf(
            1200.0 * log2(2.0),
            1200.0 * log2(3.0),
            1900.0,
            1200.0 * log2(4.0),
            1200.0 * log2(5.0),
            2800.0,
            1200.0 * log2(6.0),
            3100.0,
            -1200.0,
            -1900.0,
            -1200.0 * log2(3.0)
        )
    }
}
