package com.soundclinic.dsp

import com.soundclinic.model.AnalysisConfig
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ChordSlice
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreReferenceTimeline
import com.soundclinic.model.TimeSignature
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
        val sortedMeasures = score.measures.sortedBy { it.startSec }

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
        val bucketSumSalience = DoubleArray(PitchSalienceExtractor.NUM_CENT_BINS)
        val bucketSumDirect = DoubleArray(PitchSalienceExtractor.NUM_SEMITONES)
        var bucketCacheSal = Array(8) { FloatArray(PitchSalienceExtractor.NUM_CENT_BINS) }
        var bucketCacheDir = Array(8) { FloatArray(PitchSalienceExtractor.NUM_SEMITONES) }
        var bucketCacheMaxSal = FloatArray(8)
        var bucketCacheMaxDir = FloatArray(8)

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
            val maxFramesInSlice = (fEnd - fStart + 1).coerceAtLeast(1)
            val activeFrames = ArrayList<Int>(maxFramesInSlice)
            val activeFrameMaxSalList = ArrayList<Float>(maxFramesInSlice)
            for (f in fStart..fEnd) {
                if (salience.frameRms[f] >= activeRmsThresh) {
                    activeFrames.add(f)
                    val salBase = f * PitchSalienceExtractor.NUM_CENT_BINS
                    var fMax = 0f
                    for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
                        val sVal = salience.salience[salBase + b]
                        if (sVal.isFinite()) {
                            sumSalience[b] += sVal.toDouble()
                            if (sVal > fMax) fMax = sVal
                        }
                    }
                    activeFrameMaxSalList.add(fMax)
                    val dirBase = f * PitchSalienceExtractor.NUM_SEMITONES
                    for (s in 0 until PitchSalienceExtractor.NUM_SEMITONES) {
                        val dVal = salience.directSemitoneEnergy[dirBase + s]
                        if (dVal.isFinite()) sumDirect[s] += dVal.toDouble()
                    }
                }
            }
            val activeCount = activeFrames.size
            if (activeCount == 0) continue
            val activeFrameMaxSal = FloatArray(activeCount) { activeFrameMaxSalList[it] }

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

            val beatBuckets = buildSliceBeatBuckets(
                slice = slice,
                audioStart = audioStart,
                audioEnd = audioEnd,
                activeFrames = activeFrames,
                hopSec = salience.hopSec,
                sortedMeasures = sortedMeasures,
                measureByNumber = measureByNumber,
                alignment = alignment
            )
            val sliceStartLoc = resolveMeasureAndBeat(
                scoreSec = slice.startSec,
                sortedMeasures = sortedMeasures,
                fallbackMeasure = slice.measureNumber,
                fallbackBeat = slice.beatInMeasure
            )

            // Lazily cache per-bucket averages only for buckets that actually require full 480-bin inspection
            var bucketCacheInit = false
            val bucketSalReady = BooleanArray(beatBuckets.size)
            fun ensureBucketAvg(bIdx: Int) {
                if (beatBuckets.size < 2 || bucketSalReady[bIdx]) return
                val needed = beatBuckets.size
                if (!bucketCacheInit || bucketCacheSal.size < needed) {
                    bucketCacheSal = Array(needed) { FloatArray(PitchSalienceExtractor.NUM_CENT_BINS) }
                    bucketCacheDir = Array(needed) { FloatArray(PitchSalienceExtractor.NUM_SEMITONES) }
                    bucketCacheMaxSal = FloatArray(needed)
                    bucketCacheMaxDir = FloatArray(needed)
                    bucketCacheInit = true
                }
                val frames = beatBuckets[bIdx].frames
                if (frames.isEmpty()) {
                    bucketCacheMaxSal[bIdx] = 0f
                    bucketCacheMaxDir[bIdx] = 0f
                } else {
                    computeBucketAverages(
                        frames = frames,
                        salience = salience,
                        sumSalience = bucketSumSalience,
                        sumDirect = bucketSumDirect,
                        avgSalience = bucketCacheSal[bIdx],
                        avgDirect = bucketCacheDir[bIdx]
                    )
                    var bMaxSal = 0f
                    val bSal = bucketCacheSal[bIdx]
                    for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
                        if (bSal[b] > bMaxSal) bMaxSal = bSal[b]
                    }
                    var bMaxDir = 0f
                    val bDir = bucketCacheDir[bIdx]
                    for (s in 0 until PitchSalienceExtractor.NUM_SEMITONES) {
                        if (bDir[s] > bMaxDir) bMaxDir = bDir[s]
                    }
                    bucketCacheMaxSal[bIdx] = bMaxSal
                    bucketCacheMaxDir[bIdx] = bMaxDir
                }
                bucketSalReady[bIdx] = true
            }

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
            val explainedByWrongTone = HashSet<Int>()
            val explainedByWrongToneInBucket = HashMap<Int, HashSet<Int>>()
            val neighborIndices = collectNeighborSliceIndices(
                sliceIdx = sliceIdx,
                audioStart = audioStart,
                audioEnd = audioEnd,
                sliceAudioStarts = sliceAudioStarts,
                sliceAudioEnds = sliceAudioEnds
            )

            var sliceWideWrongFound = false
            if (audioDur >= MIN_WRONG_TONE_DURATION_SEC && activeCount >= MIN_WRONG_TONE_ACTIVE_FRAMES) {
                val wrongMatch = findWrongToneMatch(
                    avgSalience = avgSalience,
                    avgDirect = avgDirect,
                    globalMaxSal = globalMaxSal,
                    maxExpectedSal = maxExpectedSal,
                    refDir = refDir,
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

                if (wrongMatch != null) {
                    sliceWideWrongFound = true
                    val wrongPinpoint = pinpointWrongToneLocation(
                        obsMidiFloat = wrongMatch.obsMidiFloat,
                        obsBin = wrongMatch.bin,
                        beatBuckets = beatBuckets,
                        salience = salience,
                        sliceStartLoc = sliceStartLoc,
                        slice = slice,
                        audioStart = audioStart,
                        audioEnd = audioEnd
                    )
                    val attribution = attributeWrongTone(
                        obsMidiFloat = wrongMatch.obsMidiFloat,
                        inRangeExpected = inRangeExpected,
                        salAtExpected = salAtExpected,
                        dirAtExpected = dirAtExpected,
                        refSal = refSal,
                        refDir = refDir,
                        slice = slice,
                        partNameById = partNameById
                    )
                    attribution.displacedPitch?.let { explainedByWrongTone.add(it) }
                    sliceCandidates.add(
                        buildWrongToneIssue(
                            slice = slice,
                            loc = wrongPinpoint,
                            obsMidiInt = wrongMatch.obsMidiInt,
                            attribution = attribution,
                            expected = expected,
                            measureByNumber = measureByNumber
                        )
                    )
                }
            }

            // Sub-slice localized wrong-tone detection for sustained multi-beat slices
            // Fast mathematical pre-gate: any localized wrong tone covering >= 15% of slice at >= 0.60 peak
            // must leave >= 0.08 * maxChordPeak in slice-wide avgSalience on a non-expected bin.
            if (!sliceWideWrongFound && beatBuckets.size >= 2 &&
                hasSliceNonExpectedPeak(avgSalience, max(globalMaxSal, maxExpectedSal) * 0.08f, expected)
            ) {
                val localizedWrong = ArrayList<LocalizedWrongMatch>()
                for (bIdx in beatBuckets.indices) {
                    val bucket = beatBuckets[bIdx]
                    if (bucket.frames.size < MIN_WRONG_TONE_ACTIVE_FRAMES ||
                        (bucket.audioEndSec - bucket.audioStartSec) < MIN_WRONG_TONE_DURATION_SEC
                    ) {
                        continue
                    }
                    ensureBucketAvg(bIdx)
                    val bSal = bucketCacheSal[bIdx]
                    val bDir = bucketCacheDir[bIdx]
                    val bMaxSal = bucketCacheMaxSal[bIdx]
                    val bMaxDir = bucketCacheMaxDir[bIdx]
                    if (bMaxSal <= 1e-5f || bMaxDir <= 1e-6f) continue

                    val bSalAtExp = HashMap<Int, Float>(inRangeExpected.size)
                    val bDirAtExp = HashMap<Int, Float>(inRangeExpected.size)
                    var bMaxExpSal = 0f
                    var bMaxExpDir = 0f
                    for (p in inRangeExpected) {
                        val expBin = (p - PitchSalienceExtractor.BASE_MIDI) * 10
                        val lo = (expBin - 4).coerceAtLeast(0)
                        val hi = (expBin + 4).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 1)
                        var pk = 0f
                        for (b in lo..hi) {
                            if (bSal[b] > pk) pk = bSal[b]
                        }
                        bSalAtExp[p] = pk
                        if (pk > bMaxExpSal) bMaxExpSal = pk
                        val d = bDir[p - PitchSalienceExtractor.BASE_MIDI]
                        bDirAtExp[p] = d
                        if (d > bMaxExpDir) bMaxExpDir = d
                    }
                    val bRefSal = max(bMaxExpSal, bMaxSal * 0.5f)
                    val bRefDir = max(bMaxExpDir, bMaxDir * 0.5f)

                    val bMatch = findWrongToneMatch(
                        avgSalience = bSal,
                        avgDirect = bDir,
                        globalMaxSal = bMaxSal,
                        maxExpectedSal = bMaxExpSal,
                        refDir = bRefDir,
                        expected = expected,
                        neighborIndices = neighborIndices,
                        slices = slices,
                        sliceAudioStarts = sliceAudioStarts,
                        sliceAudioEnds = sliceAudioEnds,
                        activeFrames = bucket.frames,
                        salience = salience,
                        bleedFreeAvgSalience = bleedFreeAvgSalience,
                        bleedFreeAvgDirect = bleedFreeAvgDirect
                    ) ?: continue

                    val attribution = attributeWrongTone(
                        obsMidiFloat = bMatch.obsMidiFloat,
                        inRangeExpected = inRangeExpected,
                        salAtExpected = bSalAtExp,
                        dirAtExpected = bDirAtExp,
                        refSal = bRefSal,
                        refDir = bRefDir,
                        slice = slice,
                        partNameById = partNameById
                    )
                    attribution.displacedPitch?.let { dp ->
                        explainedByWrongToneInBucket.getOrPut(bIdx) { HashSet() }.add(dp)
                    }
                    localizedWrong.add(LocalizedWrongMatch(bIdx, bucket, bMatch, attribution))
                }

                // Merge contiguous localized wrong-tone buckets sharing the same observed pitch & displaced pitch
                var lwIdx = 0
                while (lwIdx < localizedWrong.size) {
                    val first = localizedWrong[lwIdx]
                    var endIdx = lwIdx
                    while (endIdx + 1 < localizedWrong.size) {
                        val next = localizedWrong[endIdx + 1]
                        if (next.bucketIdx == localizedWrong[endIdx].bucketIdx + 1 &&
                            next.match.obsMidiInt == first.match.obsMidiInt &&
                            next.attribution.displacedPitch == first.attribution.displacedPitch
                        ) {
                            endIdx++
                        } else {
                            break
                        }
                    }
                    val last = localizedWrong[endIdx]
                    val spanLoc = ResolvedSliceLocation(
                        measureNumber = first.bucket.measureNumber,
                        beatInMeasure = first.bucket.beatInMeasure,
                        scoreStartSec = first.bucket.scoreStartSec,
                        scoreEndSec = last.bucket.scoreEndSec,
                        audioStartSec = first.bucket.audioStartSec,
                        audioEndSec = last.bucket.audioEndSec
                    )
                    sliceCandidates.add(
                        buildWrongToneIssue(
                            slice = slice,
                            loc = spanLoc,
                            obsMidiInt = first.match.obsMidiInt,
                            attribution = first.attribution,
                            expected = expected,
                            measureByNumber = measureByNumber
                        )
                    )
                    lwIdx = endIdx + 1
                }
            }

            // 2. Missing chord tones (>= 320 ms after edge trim, chord has >= 2 expected pitches)
            val missingSliceWide = HashSet<Int>()
            if (trimDur >= MIN_MISSING_TRIMMED_DURATION_SEC && inRangeExpected.size >= 2) {
                val chordMedSal = medianOfValues(inRangeExpected.map { salAtExpected[it] ?: 0f })
                val chordMedDir = medianOfValues(inRangeExpected.map { dirAtExpected[it] ?: 0f })
                if (chordMedSal > 0.05f && chordMedDir > 1e-5f) {
                    for (p in inRangeExpected) {
                        if (p in explainedByWrongTone) continue
                        if (isMissingChordTone(p, inRangeExpected, salAtExpected, dirAtExpected, chordMedSal, chordMedDir)) {
                            missingSliceWide.add(p)
                            val missingLoc = pinpointMissingToneLocation(
                                pitch = p,
                                inRangeExpected = inRangeExpected,
                                beatBuckets = beatBuckets,
                                salience = salience,
                                sliceStartLoc = sliceStartLoc,
                                slice = slice,
                                audioStart = audioStart,
                                audioEnd = audioEnd
                            )
                            sliceCandidates.add(
                                buildMissingToneIssue(
                                    slice = slice,
                                    loc = missingLoc,
                                    pitch = p,
                                    inRangeExpected = inRangeExpected,
                                    partNameById = partNameById,
                                    measureByNumber = measureByNumber
                                )
                            )
                        }
                    }
                }
            }

            // Sub-slice missing tone detection for sustained multi-beat slices (scans only expected pitch bins)
            if (beatBuckets.size >= 2 && inRangeExpected.size >= 2 && (slice.endSec - slice.startSec) >= 0.80) {
                val missingBucketsByPitch = HashMap<Int, MutableList<Pair<Int, SliceBeatBucket>>>()
                for (bIdx in beatBuckets.indices) {
                    val bucket = beatBuckets[bIdx]
                    if (bucket.frames.size < MIN_INTONATION_ACTIVE_FRAMES ||
                        (bucket.audioEndSec - bucket.audioStartSec) < MIN_MISSING_TRIMMED_DURATION_SEC
                    ) {
                        continue
                    }
                    val bSalAtExp = HashMap<Int, Float>(inRangeExpected.size)
                    val bDirAtExp = HashMap<Int, Float>(inRangeExpected.size)
                    val invBFrames = 1.0 / bucket.frames.size.toDouble()
                    for (p in inRangeExpected) {
                        val expBin = (p - PitchSalienceExtractor.BASE_MIDI) * 10
                        val lo = (expBin - 4).coerceAtLeast(0)
                        val hi = (expBin + 4).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 1)
                        val semi = p - PitchSalienceExtractor.BASE_MIDI
                        var salSum = 0.0
                        var dirSum = 0.0
                        for (f in bucket.frames) {
                            val salBase = f * PitchSalienceExtractor.NUM_CENT_BINS
                            var pk = 0f
                            for (b in lo..hi) {
                                val v = salience.salience[salBase + b]
                                if (v > pk) pk = v
                            }
                            salSum += pk
                            val dv = salience.directSemitoneEnergy[f * PitchSalienceExtractor.NUM_SEMITONES + semi]
                            if (dv.isFinite()) dirSum += dv
                        }
                        bSalAtExp[p] = (salSum * invBFrames).toFloat()
                        bDirAtExp[p] = (dirSum * invBFrames).toFloat()
                    }
                    val bMedSal = medianOfValues(inRangeExpected.map { bSalAtExp[it] ?: 0f })
                    val bMedDir = medianOfValues(inRangeExpected.map { bDirAtExp[it] ?: 0f })
                    if (bMedSal <= 0.05f || bMedDir <= 1e-5f) continue

                    val bucketWrongExplained = explainedByWrongToneInBucket[bIdx].orEmpty()
                    for (p in inRangeExpected) {
                        if (p in missingSliceWide || p in explainedByWrongTone || p in bucketWrongExplained) continue
                        if (isMissingChordTone(p, inRangeExpected, bSalAtExp, bDirAtExp, bMedSal, bMedDir)) {
                            missingBucketsByPitch.getOrPut(p) { ArrayList() }.add(bIdx to bucket)
                        }
                    }
                }
                for ((p, bucketPairs) in missingBucketsByPitch) {
                    var idx = 0
                    while (idx < bucketPairs.size) {
                        val (firstIdx, firstBucket) = bucketPairs[idx]
                        var endIdx = idx
                        while (endIdx + 1 < bucketPairs.size && bucketPairs[endIdx + 1].first == bucketPairs[endIdx].first + 1) {
                            endIdx++
                        }
                        val lastBucket = bucketPairs[endIdx].second
                        val loc = ResolvedSliceLocation(
                            measureNumber = firstBucket.measureNumber,
                            beatInMeasure = firstBucket.beatInMeasure,
                            scoreStartSec = firstBucket.scoreStartSec,
                            scoreEndSec = lastBucket.scoreEndSec,
                            audioStartSec = firstBucket.audioStartSec,
                            audioEndSec = lastBucket.audioEndSec
                        )
                        sliceCandidates.add(
                            buildMissingToneIssue(
                                slice = slice,
                                loc = loc,
                                pitch = p,
                                inRangeExpected = inRangeExpected,
                                partNameById = partNameById,
                                measureByNumber = measureByNumber
                            )
                        )
                        idx = endIdx + 1
                    }
                }
            }

            // 3. Intonation (HARMONY_FLAT / HARMONY_SHARP), bimodal unison split, & mixed high+low chord clash
            val bassPitch = expected.minOrNull() ?: inRangeExpected.first()
            val canCheckIntonation = audioDur >= MIN_INTONATION_DURATION_SEC && activeCount >= MIN_INTONATION_ACTIVE_FRAMES
            val sliceIntonationEntries = ArrayList<SliceIntonationEntry>()
            val bimodalDetectedPitches = HashSet<Int>()

            for (p in inRangeExpected) {
                if (p in explainedByWrongTone) continue
                val sVal = salAtExpected[p] ?: 0f
                val dVal = dirAtExpected[p] ?: 0f

                // 3a. Bimodal unison / single-tone mixed high+low split check
                val neighborHalfBinsAll = expected
                    .filter { it != p }
                    .minOfOrNull { abs(it - p) * 5 - 1 }
                    ?.coerceAtLeast(3)
                    ?: 6
                val outerRadius = min(6, neighborHalfBinsAll)
                val isUnisonOrDoubled = inRangeExpected.size == 1 || (slice.partByPitch[p]?.size ?: 0) >= 2
                if (canCheckIntonation && outerRadius >= 5 && (isUnisonOrDoubled || sVal >= 0.12f * refSal) &&
                    dVal >= INTONATION_MIN_DIRECT_RATIO * maxChordDirect
                ) {
                    val expBin = (p - PitchSalienceExtractor.BASE_MIDI) * 10
                    val sliceBimodal = evalBimodalProfile(avgSalience, expBin, outerRadius, refSal)
                    val bimodalResult = if (sliceBimodal != null || isUnisonOrDoubled) {
                        detectBimodalSplitForPitch(
                            pitch = p,
                            sliceMatch = sliceBimodal,
                            refSal = refSal,
                            outerRadius = outerRadius,
                            beatBuckets = beatBuckets,
                            ensureBucketAvg = ::ensureBucketAvg,
                            bucketCacheSal = bucketCacheSal,
                            bucketCacheMaxSal = bucketCacheMaxSal,
                            sliceStartLoc = sliceStartLoc,
                            slice = slice,
                            audioStart = audioStart,
                            audioEnd = audioEnd,
                            allowLocalizedBucketScan = isUnisonOrDoubled
                        )
                    } else {
                        null
                    }
                    if (bimodalResult != null) {
                        bimodalDetectedPitches.add(p)
                        val parts = resolveParts(slice.partByPitch[p].orEmpty(), partNameById)
                        val conf = voiceConfidence(parts, p, inRangeExpected)
                        val partLabel = formatPartLabel(parts)
                        val preferFlats = (measureByNumber[bimodalResult.location.measureNumber]?.keyFifths
                            ?: measureByNumber[slice.measureNumber]?.keyFifths ?: 0) < 0
                        val noteName = MusicTheoryUtil.midiToNoteName(p, preferFlats)
                        val beatLabel = formatMusicalBeatForMeasure(
                            measureNumber = bimodalResult.location.measureNumber,
                            beatInMeasure = bimodalResult.location.beatInMeasure,
                            measureByNumber = measureByNumber
                        )
                        val spanCents = bimodalResult.sharpDevCents - bimodalResult.flatDevCents
                        val severity = if (spanCents >= MIXED_HIGH_LOW_CRIT_SPAN_CENTS) {
                            IssueSeverity.CRITICAL
                        } else {
                            IssueSeverity.WARNING
                        }
                        val sharpAbs = abs(bimodalResult.sharpDevCents).roundToInt()
                        val flatAbs = abs(bimodalResult.flatDevCents).roundToInt()
                        val pitchHuman = MusicTheoryUtil.formatPitchDeviationHumanJa(spanCents, isMixedHighLow = true)

                        sliceCandidates.add(
                            ClinicIssue(
                                id = buildSliceIssueId(
                                    prefix = "bimodal",
                                    measureNumber = bimodalResult.location.measureNumber,
                                    beatInMeasure = bimodalResult.location.beatInMeasure,
                                    pitch = p,
                                    parts = parts,
                                    extra = "MIXED"
                                ),
                                category = IssueCategory.HARMONY,
                                type = IssueType.HARMONY_UNISON_SPREAD,
                                severity = severity,
                                measureNumber = bimodalResult.location.measureNumber,
                                beatInMeasure = bimodalResult.location.beatInMeasure,
                                scoreStartSec = bimodalResult.location.scoreStartSec,
                                scoreEndSec = bimodalResult.location.scoreEndSec,
                                audioStartSec = bimodalResult.location.audioStartSec,
                                audioEndSec = bimodalResult.location.audioEndSec,
                                deviationCents = spanCents,
                                expectedMidiPitches = intArrayOf(p),
                                observedMidiPitch = p,
                                attributedParts = parts,
                                attributionConfidence = conf,
                                titleJa = "${partLabel}で高い声と低い声が入り乱れている（高低混在・${noteName}）",
                                detailJa = "第${bimodalResult.location.measureNumber}小節 ${beatLabel}付近の${noteName}（${partLabel}）で、" +
                                    "高め（+${sharpAbs}¢）と低め（-${flatAbs}¢）の両側にエネルギーが分かれており、${pitchHuman}状態です。",
                                adviceJa = "${partLabel}は同じ音高の中で高い声と低い声が入り乱れています。ノンビブラートのロングトーンで一人の基準音へ全員の響きを寄せてください。",
                                isMixedHighLow = true
                            )
                        )
                    }
                }

                if (p in bimodalDetectedPitches) continue
                if (sVal < 0.18f * refSal && dVal < 0.15f * refDir) continue
                if (dVal < 0.10f * maxChordDirect) continue

                val hasUpperSubSource = inRangeExpected.any { q ->
                    q > p && (q - p == 12 || q - p == 19 || q - p == 24)
                }
                val hasLowerHarmSource = inRangeExpected.any { q ->
                    q < p && (p - q == 12 || p - q == 19 || p - q == 24)
                }

                val useDirectOffsets = hasUpperSubSource && !hasLowerHarmSource
                val directPairs = if (useDirectOffsets) {
                    activeFrames.mapNotNull { f ->
                        salience.directCentOffsetAt(f, p)?.toDouble()?.let { f to it }
                    }
                } else {
                    emptyList()
                }
                val devCents: Double? = if (useDirectOffsets && directPairs.size >= max(2, activeCount / 2)) {
                    val sorted = directPairs.map { it.second }.sorted()
                    sorted[sorted.size / 2]
                } else {
                    computeSalienceDevCents(avgSalience, p, inRangeExpected, refSal)
                }

                if (devCents != null && abs(devCents) <= 65.0) {
                    measureDevs.getOrPut(slice.measureNumber) { ArrayList() }.add(devCents)
                }

                if (!canCheckIntonation || dVal < INTONATION_MIN_DIRECT_RATIO * maxChordDirect) continue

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

                val framePairs = if (useDirectOffsets && directPairs.size >= max(MIN_INTONATION_ACTIVE_FRAMES, activeCount / 2)) {
                    directPairs
                } else if (!useDirectOffsets) {
                    collectFrameSalienceDevPairs(salience, activeFrames, activeFrameMaxSal, p, inRangeExpected)
                } else {
                    emptyList()
                }

                var emittedForPitch = false
                if (devCents != null && abs(devCents) <= 48.0 && abs(devCents) >= warnThresh) {
                    val frameDevs = framePairs.map { it.second }
                    if (passesIntonationStabilityGate(frameDevs, devCents)) {
                        emittedForPitch = true
                        val resolvedLoc = pinpointIntonationLocation(
                            devCents = devCents,
                            warnThresh = warnThresh,
                            framePairs = framePairs,
                            beatBuckets = beatBuckets,
                            sliceStartLoc = sliceStartLoc,
                            slice = slice,
                            audioStart = audioStart,
                            audioEnd = audioEnd
                        )
                        val entry = buildIntonationEntry(
                            slice = slice,
                            loc = resolvedLoc,
                            pitch = p,
                            devCents = devCents,
                            critThresh = critThresh,
                            inRangeExpected = inRangeExpected,
                            partNameById = partNameById,
                            measureByNumber = measureByNumber
                        )
                        sliceIntonationEntries.add(entry)
                        sliceCandidates.add(entry.issue)
                    }
                }

                // Fallback for sustained multi-beat slices where an earlier clean beat masked a localized beat 2/3/4 deviation
                if (!emittedForPitch && beatBuckets.size >= 2 && framePairs.size >= MIN_LOCALIZED_RUN_FRAMES) {
                    val localized = detectLocalizedIntonationRun(
                        framePairs = framePairs,
                        beatBuckets = beatBuckets,
                        warnThresh = warnThresh,
                        hopSec = salience.hopSec,
                        salience = salience,
                        pitch = p,
                        maxChordDirect = maxChordDirect,
                        slice = slice,
                        sliceStartLoc = sliceStartLoc,
                        audioStart = audioStart,
                        audioEnd = audioEnd
                    )
                    if (localized != null) {
                        val entry = buildIntonationEntry(
                            slice = slice,
                            loc = localized.location,
                            pitch = p,
                            devCents = localized.devCents,
                            critThresh = critThresh,
                            inRangeExpected = inRangeExpected,
                            partNameById = partNameById,
                            measureByNumber = measureByNumber
                        )
                        sliceIntonationEntries.add(entry)
                        sliceCandidates.add(entry.issue)
                    }
                }
            }

            // 3b. Chord-level mixed high+low clash (at least one sharp tone >= +warn AND one flat tone <= -warn overlapping)
            if (inRangeExpected.size >= 2 && sliceIntonationEntries.size >= 2) {
                buildMixedChordClashIssue(
                    slice = slice,
                    entries = sliceIntonationEntries,
                    sliceStartLoc = sliceStartLoc,
                    sortedMeasures = sortedMeasures,
                    measureByNumber = measureByNumber
                )?.let { sliceCandidates.add(it) }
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
                val pitchSummary = MusicTheoryUtil.formatPitchDeviationHumanJa(meanDrift)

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
                        titleJa = "第${mStart}〜${mEnd}小節全体のピッチドリフト（${pitchSummary}）",
                        detailJa = "第${mStart}〜${mEnd}小節全体にかけて、合唱全体の平均ピッチが基準より${pitchSummary}状態になっています。",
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
                c.expectedMidiPitches.joinToString(",")
            }
            val key = "${c.measureNumber}|${c.type.name}|$partKey|$pitchKey|${c.isMixedHighLow}"
            grouped.getOrPut(key) { ArrayList() }.add(c)
        }

        val result = ArrayList<ClinicIssue>(candidates.size)
        val usedIds = HashSet<String>(candidates.size)
        for ((_, list) in grouped) {
            val sorted = list.sortedWith(
                compareBy<ClinicIssue> { it.beatInMeasure }.thenBy { it.scoreStartSec }.thenBy { it.id }
            )
            val clusters = ArrayList<MutableList<ClinicIssue>>()
            var clusterAnchorBeat = 0.0
            for (item in sorted) {
                val lastCluster = clusters.lastOrNull()
                if (lastCluster == null || (item.beatInMeasure - clusterAnchorBeat) > COALESCE_BEAT_CLUSTER_WINDOW) {
                    clusters.add(mutableListOf(item))
                    clusterAnchorBeat = item.beatInMeasure
                } else {
                    lastCluster.add(item)
                }
            }

            for (cluster in clusters) {
                val chosen = if (cluster.size == 1) {
                    cluster[0]
                } else {
                    val worst = cluster.maxBy {
                        val sevScore = if (it.severity == IssueSeverity.CRITICAL) 1000.0 else 0.0
                        sevScore + harmonyImpactScore(it)
                    }
                    worst.copy(
                        id = worst.id,
                        beatInMeasure = worst.beatInMeasure,
                        scoreStartSec = cluster.minOf { it.scoreStartSec },
                        scoreEndSec = cluster.maxOf { it.scoreEndSec },
                        audioStartSec = cluster.minOf { it.audioStartSec },
                        audioEndSec = cluster.maxOf { it.audioEndSec }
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
            list.sortWith(
                compareByDescending<ClinicIssue> { if (it.severity == IssueSeverity.CRITICAL) 1 else 0 }
                    .thenByDescending { harmonyImpactScore(it) }
                    .thenBy { it.beatInMeasure }
                    .thenBy { it.id }
            )
            val selected = ArrayList<ClinicIssue>(MAX_SLICE_ISSUES_PER_MEASURE)
            val bucketCounts = HashMap<Int, Int>(list.size)
            val remaining = ArrayList<ClinicIssue>(list.size)

            // Pass 1: beat diversity — take highest-impact issue from each distinct beat bucket first
            for (issue in list) {
                val bucket = beatBucketKey(issue.beatInMeasure)
                if (bucket !in bucketCounts) {
                    if (selected.size < MAX_SLICE_ISSUES_PER_MEASURE) {
                        selected.add(issue)
                        bucketCounts[bucket] = 1
                    }
                } else {
                    remaining.add(issue)
                }
            }

            // Pass 2: fill up to measure cap respecting at most MAX_ISSUES_PER_BEAT_BUCKET per beat
            if (selected.size < MAX_SLICE_ISSUES_PER_MEASURE) {
                for (issue in remaining) {
                    val bucket = beatBucketKey(issue.beatInMeasure)
                    val count = bucketCounts[bucket] ?: 0
                    if (count < MAX_ISSUES_PER_BEAT_BUCKET) {
                        selected.add(issue)
                        bucketCounts[bucket] = count + 1
                        if (selected.size >= MAX_SLICE_ISSUES_PER_MEASURE) break
                    }
                }
            }

            kept.addAll(selected)
        }
        return kept
    }

    private fun beatBucketKey(beatInMeasure: Double): Int =
        (beatInMeasure * 2.0).roundToInt()

    private fun harmonyImpactScore(issue: ClinicIssue): Double {
        val durBonus = (issue.audioEndSec - issue.audioStartSec).coerceAtLeast(0.0) * 15.0
        val confBonus = when (issue.attributionConfidence) {
            AttributionConfidence.HIGH -> 5.0
            AttributionConfidence.MEDIUM -> 2.0
            else -> 0.0
        }
        return when {
            issue.isMixedHighLow -> 75.0 + abs(issue.deviationCents ?: 0.0) * 0.5 + durBonus + confBonus
            issue.type == IssueType.HARMONY_WRONG_TONE -> 100.0 + durBonus + confBonus
            issue.type == IssueType.HARMONY_MISSING_TONE -> 45.0 + durBonus + confBonus
            issue.type == IssueType.HARMONY_FLAT || issue.type == IssueType.HARMONY_SHARP ->
                abs(issue.deviationCents ?: 0.0) + durBonus * 0.25 + confBonus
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

    private fun collectFrameSalienceDevPairs(
        salience: PitchSalienceResult,
        activeFrames: List<Int>,
        activeFrameMaxSal: FloatArray,
        pitch: Int,
        inRangeExpected: List<Int>
    ): List<Pair<Int, Double>> {
        val expBin = (pitch - PitchSalienceExtractor.BASE_MIDI) * 10
        val neighborHalfBins = inRangeExpected
            .filter { it != pitch }
            .minOfOrNull { abs(it - pitch) * 5 - 1 }
            ?.coerceAtLeast(3)
            ?: 6
        val radius = min(6, neighborHalfBins)

        val devs = ArrayList<Pair<Int, Double>>(activeFrames.size)
        for (idx in activeFrames.indices) {
            val frameMax = activeFrameMaxSal[idx]
            if (frameMax <= 1e-5f) continue
            val f = activeFrames[idx]
            val base = f * PitchSalienceExtractor.NUM_CENT_BINS

            val peakBin = findBestPeakBinAtOffset(salience.salience, base, expBin, radius) ?: continue
            if (salience.salience[base + peakBin] < 0.12f * frameMax) continue
            val refined = refinePeakBinAtOffset(salience.salience, base, peakBin)
            devs.add(f to ((refined - expBin) * 10.0))
        }
        return devs
    }

    private class SliceBeatBucket(
        val index: Int,
        val measureNumber: Int,
        val beatInMeasure: Double,
        val scoreStartSec: Double,
        val scoreEndSec: Double,
        val audioStartSec: Double,
        val audioEndSec: Double,
        val frames: MutableList<Int>
    )

    private class ResolvedSliceLocation(
        val measureNumber: Int,
        val beatInMeasure: Double,
        val scoreStartSec: Double,
        val scoreEndSec: Double,
        val audioStartSec: Double,
        val audioEndSec: Double
    )

    private class WrongToneMatch(
        val bin: Int,
        val obsMidiFloat: Double,
        val obsMidiInt: Int
    )

    private class LocalizedWrongMatch(
        val bucketIdx: Int,
        val bucket: SliceBeatBucket,
        val match: WrongToneMatch,
        val attribution: WrongToneAttribution
    )

    private class LocalizedIntonationRun(
        val devCents: Double,
        val location: ResolvedSliceLocation
    )

    private class BimodalSplitMatch(
        val flatDevCents: Double,
        val sharpDevCents: Double,
        val splitScore: Float
    )

    private class BimodalPinpointResult(
        val flatDevCents: Double,
        val sharpDevCents: Double,
        val location: ResolvedSliceLocation
    )

    private class SliceIntonationEntry(
        val pitch: Int,
        val parts: List<String>,
        val devCents: Double,
        val critThresh: Double,
        val issue: ClinicIssue
    )

    private fun resolveMeasureAndBeat(
        scoreSec: Double,
        sortedMeasures: List<MeasureInfo>,
        fallbackMeasure: Int,
        fallbackBeat: Double
    ): Pair<Int, Double> {
        if (sortedMeasures.isEmpty()) {
            return fallbackMeasure.coerceAtLeast(1) to fallbackBeat.coerceIn(0.0, 3.9999)
        }
        var lo = 0
        var hi = sortedMeasures.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (sortedMeasures[mid].startSec - 1e-6 <= scoreSec) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }
        val m = sortedMeasures[lo]
        val beatsPerMeasure = m.timeSignature.beatsPerMeasure
        val maxExclusive = (beatsPerMeasure - 1e-4).coerceAtLeast(0.0)
        val rawBeat = if (m.durationSec > 1e-9) {
            (scoreSec - m.startSec) / m.durationSec * beatsPerMeasure
        } else {
            0.0
        }
        return m.number to rawBeat.coerceIn(0.0, maxExclusive)
    }

    private fun frameScoreSec(
        frameIdx: Int,
        hopSec: Double,
        slice: ChordSlice,
        audioStart: Double,
        audioEnd: Double
    ): Double {
        val audioSpan = audioEnd - audioStart
        if (audioSpan <= 1e-6) return slice.startSec
        val tAudio = frameIdx * hopSec
        val frac = ((tAudio - audioStart) / audioSpan).coerceIn(0.0, 1.0)
        return (slice.startSec + frac * (slice.endSec - slice.startSec)).coerceIn(slice.startSec, slice.endSec)
    }

    private fun buildSliceBeatBuckets(
        slice: ChordSlice,
        audioStart: Double,
        audioEnd: Double,
        activeFrames: List<Int>,
        hopSec: Double,
        sortedMeasures: List<MeasureInfo>,
        measureByNumber: Map<Int, MeasureInfo>,
        alignment: AlignmentResult
    ): List<SliceBeatBucket> {
        val (startM, startBeat) = resolveMeasureAndBeat(
            scoreSec = slice.startSec,
            sortedMeasures = sortedMeasures,
            fallbackMeasure = slice.measureNumber,
            fallbackBeat = slice.beatInMeasure
        )
        val startMeasure = measureByNumber[startM]
        val secPerBeat = startMeasure?.let {
            if (it.timeSignature.beatsPerMeasure > 0.0) it.durationSec / it.timeSignature.beatsPerMeasure else 0.5
        }?.takeIf { it > 1e-6 } ?: 0.5
        val sliceBeatSpan = (slice.endSec - slice.startSec) / secPerBeat

        if (sliceBeatSpan < MULTI_BEAT_THRESHOLD_BEATS) {
            return listOf(
                SliceBeatBucket(
                    index = 0,
                    measureNumber = startM,
                    beatInMeasure = startBeat,
                    scoreStartSec = slice.startSec,
                    scoreEndSec = slice.endSec,
                    audioStartSec = audioStart,
                    audioEndSec = audioEnd,
                    frames = activeFrames.toMutableList()
                )
            )
        }

        val numBuckets = ceil(sliceBeatSpan - 1e-6).toInt().coerceAtLeast(1)
        val buckets = ArrayList<SliceBeatBucket>(numBuckets)
        for (b in 0 until numBuckets) {
            val sStart = (slice.startSec + b * secPerBeat).coerceIn(slice.startSec, slice.endSec)
            val sEnd = (slice.startSec + (b + 1) * secPerBeat).coerceIn(sStart, slice.endSec)
            val aStart = alignment.scoreToAudioSec(sStart).coerceIn(audioStart, audioEnd)
            val aEnd = alignment.scoreToAudioSec(sEnd).coerceIn(aStart, audioEnd)
            val (bM, bBeat) = resolveMeasureAndBeat(
                scoreSec = sStart,
                sortedMeasures = sortedMeasures,
                fallbackMeasure = startM,
                fallbackBeat = startBeat
            )
            buckets.add(
                SliceBeatBucket(
                    index = b,
                    measureNumber = bM,
                    beatInMeasure = bBeat,
                    scoreStartSec = sStart,
                    scoreEndSec = sEnd,
                    audioStartSec = aStart,
                    audioEndSec = aEnd,
                    frames = ArrayList()
                )
            )
        }

        for (f in activeFrames) {
            val sSec = frameScoreSec(f, hopSec, slice, audioStart, audioEnd)
            val bIdx = floor((sSec - slice.startSec) / secPerBeat).toInt().coerceIn(0, numBuckets - 1)
            buckets[bIdx].frames.add(f)
        }
        return buckets
    }

    private fun computeBucketAverages(
        frames: List<Int>,
        salience: PitchSalienceResult,
        sumSalience: DoubleArray,
        sumDirect: DoubleArray,
        avgSalience: FloatArray,
        avgDirect: FloatArray
    ) {
        sumSalience.fill(0.0)
        sumDirect.fill(0.0)
        for (f in frames) {
            val salBase = f * PitchSalienceExtractor.NUM_CENT_BINS
            for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
                val v = salience.salience[salBase + b]
                if (v.isFinite()) sumSalience[b] += v.toDouble()
            }
            val dirBase = f * PitchSalienceExtractor.NUM_SEMITONES
            for (s in 0 until PitchSalienceExtractor.NUM_SEMITONES) {
                val v = salience.directSemitoneEnergy[dirBase + s]
                if (v.isFinite()) sumDirect[s] += v.toDouble()
            }
        }
        val inv = 1.0 / frames.size.toDouble()
        for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
            val raw = (sumSalience[b] * inv).toFloat()
            avgSalience[b] = if (raw.isFinite()) raw else 0f
        }
        for (s in 0 until PitchSalienceExtractor.NUM_SEMITONES) {
            val raw = (sumDirect[s] * inv).toFloat()
            avgDirect[s] = if (raw.isFinite()) raw else 0f
        }
    }

    private fun findWrongToneMatch(
        avgSalience: FloatArray,
        avgDirect: FloatArray,
        globalMaxSal: Float,
        maxExpectedSal: Float,
        refDir: Float,
        expected: IntArray,
        neighborIndices: List<Int>,
        slices: List<ChordSlice>,
        sliceAudioStarts: DoubleArray,
        sliceAudioEnds: DoubleArray,
        activeFrames: List<Int>,
        salience: PitchSalienceResult,
        bleedFreeAvgSalience: FloatArray,
        bleedFreeAvgDirect: FloatArray
    ): WrongToneMatch? {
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

            val obsDirect = directEnergyNearMidi(avgDirect, obsMidiFloat)
            if (obsDirect < WRONG_TONE_DIRECT_RATIO * refDir) continue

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
        return if (bestBin >= 0) WrongToneMatch(bestBin, bestObsMidiFloat, bestObsMidiInt) else null
    }

    private fun pinpointWrongToneLocation(
        obsMidiFloat: Double,
        obsBin: Int,
        beatBuckets: List<SliceBeatBucket>,
        salience: PitchSalienceResult,
        sliceStartLoc: Pair<Int, Double>,
        slice: ChordSlice,
        audioStart: Double,
        audioEnd: Double
    ): ResolvedSliceLocation {
        val defaultLoc = ResolvedSliceLocation(
            measureNumber = sliceStartLoc.first,
            beatInMeasure = sliceStartLoc.second,
            scoreStartSec = slice.startSec,
            scoreEndSec = slice.endSec,
            audioStartSec = audioStart,
            audioEndSec = audioEnd
        )
        if (beatBuckets.size < 2) return defaultLoc

        val lo = (obsBin - 2).coerceAtLeast(0)
        val hi = (obsBin + 2).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 1)
        val obsSalByBucket = FloatArray(beatBuckets.size)
        val maxSalByBucket = FloatArray(beatBuckets.size)
        var maxObsSal = 0f

        for (bIdx in beatBuckets.indices) {
            val frames = beatBuckets[bIdx].frames
            if (frames.size < 3) continue
            var obsSum = 0.0
            var maxSum = 0.0
            for (f in frames) {
                val base = f * PitchSalienceExtractor.NUM_CENT_BINS
                var fObsPeak = 0f
                for (b in lo..hi) {
                    val v = salience.salience[base + b]
                    if (v > fObsPeak) fObsPeak = v
                }
                var fMax = 0f
                for (b in 0 until PitchSalienceExtractor.NUM_CENT_BINS) {
                    val v = salience.salience[base + b]
                    if (v > fMax) fMax = v
                }
                obsSum += fObsPeak
                maxSum += fMax
            }
            val avgObs = (obsSum / frames.size).toFloat()
            val avgMax = (maxSum / frames.size).toFloat()
            obsSalByBucket[bIdx] = avgObs
            maxSalByBucket[bIdx] = avgMax
            if (avgObs > maxObsSal) maxObsSal = avgObs
        }
        if (maxObsSal <= 1e-5f) return defaultLoc

        if (beatBuckets[0].frames.size >= 3 &&
            obsSalByBucket[0] >= 0.70f * maxObsSal &&
            obsSalByBucket[0] >= WRONG_TONE_SALIENCE_RATIO * maxSalByBucket[0]
        ) {
            return defaultLoc
        }

        val threshold = 0.85f * maxObsSal
        val bestIdx = obsSalByBucket.indices.firstOrNull {
            beatBuckets[it].frames.size >= 3 && obsSalByBucket[it] >= threshold
        } ?: obsSalByBucket.indices.maxByOrNull { obsSalByBucket[it] } ?: return defaultLoc

        val endIdx = ((bestIdx until beatBuckets.size).takeWhile {
            beatBuckets[it].frames.size >= 3 && obsSalByBucket[it] >= 0.65f * maxObsSal
        }.lastOrNull() ?: bestIdx).coerceAtLeast(bestIdx)

        val firstB = beatBuckets[bestIdx]
        val lastB = beatBuckets[endIdx]
        return ResolvedSliceLocation(
            measureNumber = firstB.measureNumber,
            beatInMeasure = firstB.beatInMeasure,
            scoreStartSec = firstB.scoreStartSec,
            scoreEndSec = lastB.scoreEndSec,
            audioStartSec = firstB.audioStartSec,
            audioEndSec = lastB.audioEndSec
        )
    }

    private fun isMissingChordTone(
        pitch: Int,
        inRangeExpected: List<Int>,
        salAtExpected: Map<Int, Float>,
        dirAtExpected: Map<Int, Float>,
        chordMedSal: Float,
        chordMedDir: Float
    ): Boolean {
        val hasStrongSamePitchClass = inRangeExpected.any { q ->
            q != pitch && (q % 12) == (pitch % 12) &&
                ((salAtExpected[q] ?: 0f) >= 0.30f * chordMedSal ||
                    (dirAtExpected[q] ?: 0f) >= 0.25f * chordMedDir)
        }
        if (hasStrongSamePitchClass) return false

        val sVal = salAtExpected[pitch] ?: 0f
        val dVal = dirAtExpected[pitch] ?: 0f
        val hasSubharmonicCrosstalk = inRangeExpected.any { q ->
            (q > pitch && (q - pitch == 7 || q - pitch == 19) && (salAtExpected[q] ?: 0f) >= 0.35f * chordMedSal) ||
                (q < pitch && (pitch - q == 7) && (salAtExpected[q] ?: 0f) >= 0.35f * chordMedSal)
        }
        val hasLowerHarmonicSource = inRangeExpected.any { q ->
            q < pitch && (pitch - q == 12 || pitch - q == 19 || pitch - q == 24)
        }
        return if (hasSubharmonicCrosstalk && !hasLowerHarmonicSource) {
            sVal < 0.50f * chordMedSal && dVal < MISSING_DIRECT_RATIO * chordMedDir
        } else {
            sVal < MISSING_SALIENCE_RATIO * chordMedSal && dVal < MISSING_DIRECT_RATIO * chordMedDir
        }
    }

    private fun pinpointMissingToneLocation(
        pitch: Int,
        inRangeExpected: List<Int>,
        beatBuckets: List<SliceBeatBucket>,
        salience: PitchSalienceResult,
        sliceStartLoc: Pair<Int, Double>,
        slice: ChordSlice,
        audioStart: Double,
        audioEnd: Double
    ): ResolvedSliceLocation {
        val defaultLoc = ResolvedSliceLocation(
            measureNumber = sliceStartLoc.first,
            beatInMeasure = sliceStartLoc.second,
            scoreStartSec = slice.startSec,
            scoreEndSec = slice.endSec,
            audioStartSec = audioStart,
            audioEndSec = audioEnd
        )
        if (beatBuckets.size < 2) return defaultLoc

        val ratios = FloatArray(beatBuckets.size) { Float.POSITIVE_INFINITY }
        val expBin = (pitch - PitchSalienceExtractor.BASE_MIDI) * 10
        val pLo = (expBin - 4).coerceAtLeast(0)
        val pHi = (expBin + 4).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 1)

        for (bIdx in beatBuckets.indices) {
            val frames = beatBuckets[bIdx].frames
            if (frames.size < 3) continue
            var pSalSum = 0.0
            val expSums = DoubleArray(inRangeExpected.size)
            for (f in frames) {
                val base = f * PitchSalienceExtractor.NUM_CENT_BINS
                var pk = 0f
                for (b in pLo..pHi) {
                    val v = salience.salience[base + b]
                    if (v > pk) pk = v
                }
                pSalSum += pk
                for (eIdx in inRangeExpected.indices) {
                    val qBin = (inRangeExpected[eIdx] - PitchSalienceExtractor.BASE_MIDI) * 10
                    val qLo = (qBin - 4).coerceAtLeast(0)
                    val qHi = (qBin + 4).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 1)
                    var qPk = 0f
                    for (b in qLo..qHi) {
                        val v = salience.salience[base + b]
                        if (v > qPk) qPk = v
                    }
                    expSums[eIdx] += qPk
                }
            }
            val medExp = medianOfValues(expSums.map { (it / frames.size).toFloat() })
            if (medExp > 1e-4f) {
                ratios[bIdx] = ((pSalSum / frames.size).toFloat() / medExp)
            }
        }

        if (beatBuckets[0].frames.size >= 3 && ratios[0] < 0.35f) {
            return defaultLoc
        }

        val bestIdx = ratios.indices.minByOrNull { ratios[it] } ?: return defaultLoc
        if (!ratios[bestIdx].isFinite()) return defaultLoc
        val chosenIdx = ratios.indices.firstOrNull { ratios[it] <= max(0.35f, ratios[bestIdx] * 1.25f) } ?: bestIdx
        val b = beatBuckets[chosenIdx]
        return ResolvedSliceLocation(
            measureNumber = b.measureNumber,
            beatInMeasure = b.beatInMeasure,
            scoreStartSec = b.scoreStartSec,
            scoreEndSec = b.scoreEndSec,
            audioStartSec = b.audioStartSec,
            audioEndSec = b.audioEndSec
        )
    }

    private fun pinpointIntonationLocation(
        devCents: Double,
        warnThresh: Double,
        framePairs: List<Pair<Int, Double>>,
        beatBuckets: List<SliceBeatBucket>,
        sliceStartLoc: Pair<Int, Double>,
        slice: ChordSlice,
        audioStart: Double,
        audioEnd: Double
    ): ResolvedSliceLocation {
        val defaultLoc = ResolvedSliceLocation(
            measureNumber = sliceStartLoc.first,
            beatInMeasure = sliceStartLoc.second,
            scoreStartSec = slice.startSec,
            scoreEndSec = slice.endSec,
            audioStartSec = audioStart,
            audioEndSec = audioEnd
        )
        if (beatBuckets.size < 2 || framePairs.isEmpty()) return defaultLoc

        val devByFrame = HashMap<Int, Double>(framePairs.size)
        for ((f, d) in framePairs) devByFrame[f] = d

        val bucketMedAbs = DoubleArray(beatBuckets.size) { Double.NaN }
        for (bIdx in beatBuckets.indices) {
            val devs = beatBuckets[bIdx].frames.mapNotNull { devByFrame[it] }
            if (devs.size < 3) continue
            val sorted = devs.sorted()
            val med = sorted[sorted.size / 2]
            if ((devCents < 0.0 && med < 0.0) || (devCents > 0.0 && med > 0.0)) {
                bucketMedAbs[bIdx] = abs(med)
            }
        }

        val maxMag = bucketMedAbs.filter { it.isFinite() }.maxOrNull() ?: return defaultLoc
        val startMag = bucketMedAbs[0]
        if (startMag.isFinite() && startMag >= warnThresh && (maxMag - startMag) <= UNIFORM_BEAT_TOLERANCE_CENTS) {
            return defaultLoc
        }

        val peakThresh = max(warnThresh, maxMag - PEAK_TIE_TOLERANCE_CENTS)
        val bestIdx = bucketMedAbs.indices.firstOrNull {
            bucketMedAbs[it].isFinite() && bucketMedAbs[it] >= peakThresh
        } ?: bucketMedAbs.indices.maxByOrNull { if (bucketMedAbs[it].isFinite()) bucketMedAbs[it] else -1.0 }
            ?: return defaultLoc

        val endIdx = ((bestIdx until beatBuckets.size).takeWhile {
            bucketMedAbs[it].isFinite() && bucketMedAbs[it] >= warnThresh * 0.85
        }.lastOrNull() ?: bestIdx).coerceAtLeast(bestIdx)

        val firstB = beatBuckets[bestIdx]
        val lastB = beatBuckets[endIdx]
        return ResolvedSliceLocation(
            measureNumber = firstB.measureNumber,
            beatInMeasure = firstB.beatInMeasure,
            scoreStartSec = firstB.scoreStartSec,
            scoreEndSec = lastB.scoreEndSec,
            audioStartSec = firstB.audioStartSec,
            audioEndSec = lastB.audioEndSec
        )
    }

    private fun detectLocalizedIntonationRun(
        framePairs: List<Pair<Int, Double>>,
        beatBuckets: List<SliceBeatBucket>,
        warnThresh: Double,
        hopSec: Double,
        salience: PitchSalienceResult,
        pitch: Int,
        maxChordDirect: Float,
        slice: ChordSlice,
        sliceStartLoc: Pair<Int, Double>,
        audioStart: Double,
        audioEnd: Double
    ): LocalizedIntonationRun? {
        val n = framePairs.size
        var bestStart = -1
        var bestEnd = -1
        var bestMed = 0.0
        var bestScore = 0.0

        for (dir in intArrayOf(-1, 1)) {
            var i = 0
            while (i < n) {
                val d = framePairs[i].second
                if ((dir < 0 && d > -warnThresh * 0.75) || (dir > 0 && d < warnThresh * 0.75)) {
                    i++
                    continue
                }
                var j = i
                while (j + 1 < n) {
                    val nextD = framePairs[j + 1].second
                    if ((dir < 0 && nextD <= -warnThresh * 0.75) || (dir > 0 && nextD >= warnThresh * 0.75)) {
                        j++
                    } else {
                        break
                    }
                }
                val runLen = j - i + 1
                if (runLen >= MIN_LOCALIZED_RUN_FRAMES) {
                    val run = framePairs.subList(i, j + 1)
                    val med = passesLocalizedStationarityGate(
                        run = run,
                        allPairs = framePairs,
                        runStartIdx = i,
                        runEndIdx = j,
                        dir = dir,
                        warnThresh = warnThresh,
                        hopSec = hopSec
                    )
                    if (med != null) {
                        var dirSum = 0.0
                        for ((f, _) in run) dirSum += salience.directEnergyAt(f, pitch)
                        val avgDir = (dirSum / runLen.toDouble()).toFloat()
                        if (avgDir >= INTONATION_MIN_DIRECT_RATIO * maxChordDirect) {
                            val score = runLen * abs(med)
                            if (score > bestScore) {
                                bestScore = score
                                bestStart = i
                                bestEnd = j
                                bestMed = med
                            }
                        }
                    }
                }
                i = j + 1
            }
        }
        if (bestStart < 0) return null

        val firstFrame = framePairs[bestStart].first
        val lastFrame = framePairs[bestEnd].first
        val firstBucket = beatBuckets.firstOrNull { firstFrame in it.frames } ?: beatBuckets.first()
        val lastBucket = beatBuckets.lastOrNull { lastFrame in it.frames } ?: firstBucket

        val loc = if (firstBucket.index == 0 && (slice.startSec == firstBucket.scoreStartSec)) {
            ResolvedSliceLocation(
                measureNumber = sliceStartLoc.first,
                beatInMeasure = sliceStartLoc.second,
                scoreStartSec = firstBucket.scoreStartSec,
                scoreEndSec = lastBucket.scoreEndSec.coerceAtLeast(firstBucket.scoreStartSec),
                audioStartSec = firstBucket.audioStartSec,
                audioEndSec = lastBucket.audioEndSec.coerceAtLeast(firstBucket.audioStartSec)
            )
        } else {
            ResolvedSliceLocation(
                measureNumber = firstBucket.measureNumber,
                beatInMeasure = firstBucket.beatInMeasure,
                scoreStartSec = firstBucket.scoreStartSec,
                scoreEndSec = lastBucket.scoreEndSec.coerceAtLeast(firstBucket.scoreStartSec),
                audioStartSec = firstBucket.audioStartSec,
                audioEndSec = lastBucket.audioEndSec.coerceAtLeast(firstBucket.audioStartSec)
            )
        }
        return LocalizedIntonationRun(bestMed, loc)
    }

    private fun passesLocalizedStationarityGate(
        run: List<Pair<Int, Double>>,
        allPairs: List<Pair<Int, Double>>,
        runStartIdx: Int,
        runEndIdx: Int,
        dir: Int,
        warnThresh: Double,
        hopSec: Double
    ): Double? {
        val devs = run.map { it.second }
        if (devs.any { !it.isFinite() }) return null
        val sorted = devs.sorted()
        val m = sorted.size
        val med = sorted[m / 2]
        if (abs(med) < warnThresh || abs(med) > 48.0) return null

        val q25 = sorted[(m * 0.25).toInt()]
        val q75 = sorted[((m - 1) * 0.75).toInt()]
        val iqr = q75 - q25
        val absDevs = sorted.map { abs(it - med) }.sorted()
        val mad = absDevs[absDevs.size / 2]
        if (iqr > MAX_LOCALIZED_IQR_CENTS || mad > MAX_LOCALIZED_MAD_CENTS) return null

        val sameSign = devs.count { (dir < 0 && it < 0.0) || (dir > 0 && it > 0.0) }
        if (sameSign < ceil(0.85 * m).toInt()) return null

        val third = (m / 3).coerceAtLeast(2)
        val firstThird = devs.subList(0, third).sorted()[third / 2]
        val lastThird = devs.subList(m - third, m).sorted()[third / 2]
        if ((dir < 0 && (firstThird > -warnThresh * 0.80 || lastThird > -warnThresh * 0.80)) ||
            (dir > 0 && (firstThird < warnThresh * 0.80 || lastThird < warnThresh * 0.80))
        ) {
            return null
        }
        if (abs(firstThird - lastThird) > MAX_LOCALIZED_DRIFT_CENTS) return null

        // OLS slope check to reject pitch scoops sliding toward 0c
        var sumT = 0.0
        var sumD = 0.0
        for ((f, d) in run) {
            sumT += f * hopSec
            sumD += d
        }
        val meanT = sumT / m.toDouble()
        val meanD = sumD / m.toDouble()
        var num = 0.0
        var den = 0.0
        for ((f, d) in run) {
            val dt = f * hopSec - meanT
            num += dt * (d - meanD)
            den += dt * dt
        }
        if (den > 1e-9) {
            val slopeCentsPerSec = num / den
            if (abs(slopeCentsPerSec) > MAX_LOCALIZED_SLOPE_CENTS_PER_SEC) return null
        }

        // Reject if immediately preceded by higher same-sign overshoot (> 48c) sliding down into 0c
        if (runStartIdx > 0) {
            val lookbackStart = (runStartIdx - 6).coerceAtLeast(0)
            val prevSlice = allPairs.subList(lookbackStart, runStartIdx)
            val hadHigherOvershoot = prevSlice.any { (_, d) ->
                ((dir > 0 && d > 48.0) || (dir < 0 && d < -48.0))
            }
            if (hadHigherOvershoot) {
                val lookaheadEnd = (runEndIdx + 6).coerceAtMost(allPairs.size - 1)
                if (lookaheadEnd > runEndIdx) {
                    val afterSlice = allPairs.subList(runEndIdx + 1, lookaheadEnd + 1)
                    val decayedTowardZero = afterSlice.any { (_, d) -> abs(d) < warnThresh * 0.5 }
                    if (decayedTowardZero) return null
                }
            }
        }
        return med
    }

    private fun detectBimodalSplitForPitch(
        pitch: Int,
        sliceMatch: BimodalSplitMatch?,
        refSal: Float,
        outerRadius: Int,
        beatBuckets: List<SliceBeatBucket>,
        ensureBucketAvg: (Int) -> Unit,
        bucketCacheSal: Array<FloatArray>,
        bucketCacheMaxSal: FloatArray,
        sliceStartLoc: Pair<Int, Double>,
        slice: ChordSlice,
        audioStart: Double,
        audioEnd: Double,
        allowLocalizedBucketScan: Boolean
    ): BimodalPinpointResult? {
        val expBin = (pitch - PitchSalienceExtractor.BASE_MIDI) * 10

        if (sliceMatch != null) {
            if (beatBuckets.size < 2) {
                return BimodalPinpointResult(
                    flatDevCents = sliceMatch.flatDevCents,
                    sharpDevCents = sliceMatch.sharpDevCents,
                    location = ResolvedSliceLocation(
                        measureNumber = sliceStartLoc.first,
                        beatInMeasure = sliceStartLoc.second,
                        scoreStartSec = slice.startSec,
                        scoreEndSec = slice.endSec,
                        audioStartSec = audioStart,
                        audioEndSec = audioEnd
                    )
                )
            }
            val bucketMatches = arrayOfNulls<BimodalSplitMatch>(beatBuckets.size)
            for (bIdx in beatBuckets.indices) {
                val bucket = beatBuckets[bIdx]
                if (bucket.frames.size < MIN_INTONATION_ACTIVE_FRAMES) continue
                ensureBucketAvg(bIdx)
                val bSal = bucketCacheSal[bIdx]
                val bMax = bucketCacheMaxSal[bIdx]
                bucketMatches[bIdx] = evalBimodalProfile(bSal, expBin, outerRadius, max(refSal * 0.5f, bMax * 0.5f))
            }
            val maxSplitScore = bucketMatches.filterNotNull().maxOfOrNull { it.splitScore } ?: 0f
            val firstMatch = bucketMatches[0]
            if (firstMatch != null && firstMatch.splitScore >= 0.70f * maxSplitScore) {
                return BimodalPinpointResult(
                    flatDevCents = sliceMatch.flatDevCents,
                    sharpDevCents = sliceMatch.sharpDevCents,
                    location = ResolvedSliceLocation(
                        measureNumber = sliceStartLoc.first,
                        beatInMeasure = sliceStartLoc.second,
                        scoreStartSec = slice.startSec,
                        scoreEndSec = slice.endSec,
                        audioStartSec = audioStart,
                        audioEndSec = audioEnd
                    )
                )
            }
            val bestIdx = bucketMatches.indices.maxByOrNull { bucketMatches[it]?.splitScore ?: -1f }
            if (bestIdx != null && bucketMatches[bestIdx] != null) {
                val b = beatBuckets[bestIdx]
                val bm = bucketMatches[bestIdx]!!
                return BimodalPinpointResult(
                    flatDevCents = bm.flatDevCents,
                    sharpDevCents = bm.sharpDevCents,
                    location = ResolvedSliceLocation(
                        measureNumber = b.measureNumber,
                        beatInMeasure = b.beatInMeasure,
                        scoreStartSec = b.scoreStartSec,
                        scoreEndSec = b.scoreEndSec,
                        audioStartSec = b.audioStartSec,
                        audioEndSec = b.audioEndSec
                    )
                )
            }
            return BimodalPinpointResult(
                flatDevCents = sliceMatch.flatDevCents,
                sharpDevCents = sliceMatch.sharpDevCents,
                location = ResolvedSliceLocation(
                    measureNumber = sliceStartLoc.first,
                    beatInMeasure = sliceStartLoc.second,
                    scoreStartSec = slice.startSec,
                    scoreEndSec = slice.endSec,
                    audioStartSec = audioStart,
                    audioEndSec = audioEnd
                )
            )
        }

        if (!allowLocalizedBucketScan || beatBuckets.size < 2) return null

        var bestIdx = -1
        var bestMatch: BimodalSplitMatch? = null
        for (bIdx in beatBuckets.indices) {
            val bucket = beatBuckets[bIdx]
            if (bucket.frames.size < MIN_INTONATION_ACTIVE_FRAMES) continue
            ensureBucketAvg(bIdx)
            val bSal = bucketCacheSal[bIdx]
            val bMax = bucketCacheMaxSal[bIdx]
            val bm = evalBimodalProfile(bSal, expBin, outerRadius, max(refSal * 0.5f, bMax * 0.5f))
                ?: continue
            if (bestMatch == null || bm.splitScore > bestMatch.splitScore) {
                bestMatch = bm
                bestIdx = bIdx
            }
        }
        val chosen = bestMatch ?: return null
        val b = beatBuckets[bestIdx]
        return BimodalPinpointResult(
            flatDevCents = chosen.flatDevCents,
            sharpDevCents = chosen.sharpDevCents,
            location = ResolvedSliceLocation(
                measureNumber = b.measureNumber,
                beatInMeasure = b.beatInMeasure,
                scoreStartSec = b.scoreStartSec,
                scoreEndSec = b.scoreEndSec,
                audioStartSec = b.audioStartSec,
                audioEndSec = b.audioEndSec
            )
        )
    }

    private fun hasSliceNonExpectedPeak(
        avgSalience: FloatArray,
        minThreshold: Float,
        expected: IntArray
    ): Boolean {
        for (b in 1 until (PitchSalienceExtractor.NUM_CENT_BINS - 1)) {
            val v = avgSalience[b]
            if (v >= minThreshold && v > avgSalience[b - 1] && v >= avgSalience[b + 1]) {
                val obsMidiFloat = PitchSalienceExtractor.BASE_MIDI + b / 10.0
                val obsMidiInt = obsMidiFloat.roundToInt()
                if (!isSuppressedByExpected(obsMidiFloat * 100.0, obsMidiInt, expected)) {
                    return true
                }
            }
        }
        return false
    }

    private fun evalBimodalProfile(
        salProfile: FloatArray,
        expBin: Int,
        outerRadius: Int,
        refSal: Float
    ): BimodalSplitMatch? {
        val flatLo = (expBin - outerRadius).coerceAtLeast(1)
        val flatHi = (expBin - 2).coerceAtLeast(flatLo)
        val sharpLo = (expBin + 2).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 2)
        val sharpHi = (expBin + outerRadius).coerceAtMost(PitchSalienceExtractor.NUM_CENT_BINS - 2)
        if (flatHi >= sharpLo) return null

        var flatBin = -1
        var flatPeak = 0f
        for (b in flatLo..flatHi) {
            val v = salProfile[b]
            if (v > flatPeak) {
                flatPeak = v
                flatBin = b
            }
        }
        var sharpBin = -1
        var sharpPeak = 0f
        for (b in sharpLo..sharpHi) {
            val v = salProfile[b]
            if (v > sharpPeak) {
                sharpPeak = v
                sharpBin = b
            }
        }
        if (flatBin < 0 || sharpBin < 0) return null

        val localMax = max(flatPeak, sharpPeak)
        val minSide = min(flatPeak, sharpPeak)
        if (localMax < 0.18f * refSal || minSide < BIMODAL_MIN_SIDE_RATIO * localMax) return null

        var valleyVal = Float.MAX_VALUE
        for (b in (flatBin + 1) until sharpBin) {
            if (salProfile[b] < valleyVal) valleyVal = salProfile[b]
        }
        if (valleyVal > BIMODAL_VALLEY_MAX_RATIO * minSide) return null

        val refinedFlat = refinePeakBinAtOffset(salProfile, 0, flatBin)
        val refinedSharp = refinePeakBinAtOffset(salProfile, 0, sharpBin)
        val flatDev = (refinedFlat - expBin) * 10.0
        val sharpDev = (refinedSharp - expBin) * 10.0
        if (flatDev > -19.0 || flatDev < -65.0 || sharpDev < 19.0 || sharpDev > 65.0) return null
        if ((sharpDev - flatDev) < 34.0) return null

        return BimodalSplitMatch(
            flatDevCents = flatDev,
            sharpDevCents = sharpDev,
            splitScore = minSide
        )
    }

    private fun buildWrongToneIssue(
        slice: ChordSlice,
        loc: ResolvedSliceLocation,
        obsMidiInt: Int,
        attribution: WrongToneAttribution,
        expected: IntArray,
        measureByNumber: Map<Int, MeasureInfo>
    ): ClinicIssue {
        val preferFlats = (measureByNumber[loc.measureNumber]?.keyFifths ?: 0) < 0
        val expNoteStr = attribution.displacedPitch?.let { MusicTheoryUtil.midiToNoteName(it, preferFlats) }
            ?: expected.joinToString("/") { MusicTheoryUtil.midiToNoteName(it, preferFlats) }
        val obsNoteStr = MusicTheoryUtil.midiToNoteName(obsMidiInt, preferFlats)
        val partLabel = formatPartLabel(attribution.parts)
        val beatLabel = formatMusicalBeatForMeasure(loc.measureNumber, loc.beatInMeasure, measureByNumber)

        return ClinicIssue(
            id = buildSliceIssueId(
                prefix = "wrong",
                measureNumber = loc.measureNumber,
                beatInMeasure = loc.beatInMeasure,
                pitch = obsMidiInt,
                parts = attribution.parts
            ),
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_WRONG_TONE,
            severity = IssueSeverity.CRITICAL,
            measureNumber = loc.measureNumber,
            beatInMeasure = loc.beatInMeasure,
            scoreStartSec = loc.scoreStartSec,
            scoreEndSec = loc.scoreEndSec,
            audioStartSec = loc.audioStartSec,
            audioEndSec = loc.audioEndSec,
            expectedMidiPitches = attribution.displacedPitch?.let { intArrayOf(it) } ?: expected,
            observedMidiPitch = obsMidiInt,
            attributedParts = attribution.parts,
            attributionConfidence = attribution.confidence,
            titleJa = "${partLabel}の誤音（$obsNoteStr → 楽譜は$expNoteStr）",
            detailJa = "第${loc.measureNumber}小節 ${beatLabel}で、楽譜の音高（$expNoteStr）に対して${obsNoteStr}付近の音が強く発音されています。",
            adviceJa = "${partLabel}の直前の音からの音程進行を確認し、${expNoteStr}へ正確に着地する音取り練習を行ってください。"
        )
    }

    private fun buildMissingToneIssue(
        slice: ChordSlice,
        loc: ResolvedSliceLocation,
        pitch: Int,
        inRangeExpected: List<Int>,
        partNameById: Map<String, String>,
        measureByNumber: Map<Int, MeasureInfo>
    ): ClinicIssue {
        val preferFlats = (measureByNumber[loc.measureNumber]?.keyFifths ?: 0) < 0
        val parts = resolveParts(slice.partByPitch[pitch].orEmpty(), partNameById)
        val conf = voiceConfidence(parts, pitch, inRangeExpected)
        val partLabel = formatPartLabel(parts)
        val noteName = MusicTheoryUtil.midiToNoteName(pitch, preferFlats)
        val beatLabel = formatMusicalBeatForMeasure(loc.measureNumber, loc.beatInMeasure, measureByNumber)

        return ClinicIssue(
            id = buildSliceIssueId(
                prefix = "missing",
                measureNumber = loc.measureNumber,
                beatInMeasure = loc.beatInMeasure,
                pitch = pitch,
                parts = parts
            ),
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_MISSING_TONE,
            severity = IssueSeverity.WARNING,
            measureNumber = loc.measureNumber,
            beatInMeasure = loc.beatInMeasure,
            scoreStartSec = loc.scoreStartSec,
            scoreEndSec = loc.scoreEndSec,
            audioStartSec = loc.audioStartSec,
            audioEndSec = loc.audioEndSec,
            expectedMidiPitches = intArrayOf(pitch),
            attributedParts = parts,
            attributionConfidence = conf,
            titleJa = "${partLabel}の音欠け・声量不足（$noteName）",
            detailJa = "第${loc.measureNumber}小節 ${beatLabel}で、和音構成音${noteName}（${partLabel}）の響きが周囲のパートに対して大きく不足しています。",
            adviceJa = "${partLabel}は他の声部に埋もれないよう、子音と母音のアタックを明確にして${noteName}を響かせてください。"
        )
    }

    private fun buildIntonationEntry(
        slice: ChordSlice,
        loc: ResolvedSliceLocation,
        pitch: Int,
        devCents: Double,
        critThresh: Double,
        inRangeExpected: List<Int>,
        partNameById: Map<String, String>,
        measureByNumber: Map<Int, MeasureInfo>
    ): SliceIntonationEntry {
        val preferFlats = (measureByNumber[loc.measureNumber]?.keyFifths ?: 0) < 0
        val severity = if (abs(devCents) >= critThresh) IssueSeverity.CRITICAL else IssueSeverity.WARNING
        val type = if (devCents < 0.0) IssueType.HARMONY_FLAT else IssueType.HARMONY_SHARP
        val parts = resolveParts(slice.partByPitch[pitch].orEmpty(), partNameById)
        val conf = voiceConfidence(parts, pitch, inRangeExpected)
        val partLabel = formatPartLabel(parts)
        val noteName = MusicTheoryUtil.midiToNoteName(pitch, preferFlats)
        val absCents = abs(devCents).roundToInt()
        val semisStr = String.format(Locale.US, "%.1f", abs(MusicTheoryUtil.centsToSemitones(devCents)).coerceAtLeast(0.1))
        val pitchHuman = MusicTheoryUtil.formatPitchDeviationHumanJa(devCents)
        val beatLabel = formatMusicalBeatForMeasure(loc.measureNumber, loc.beatInMeasure, measureByNumber)
        val advice = if (devCents < 0.0) {
            "${partLabel}は息の支えを保ち、母音のポジションを少し上あご側へ集めて半音約${semisStr}個分（約${absCents}セント）ほど高めに意識してください。"
        } else {
            "${partLabel}は喉や顎の力みを抜き、下パートの倍音に溶け込むように半音約${semisStr}個分（約${absCents}セント）ほど落ち着かせてください。"
        }

        val issue = ClinicIssue(
            id = buildSliceIssueId(
                prefix = "int",
                measureNumber = loc.measureNumber,
                beatInMeasure = loc.beatInMeasure,
                pitch = pitch,
                parts = parts,
                extra = type.name
            ),
            category = IssueCategory.HARMONY,
            type = type,
            severity = severity,
            measureNumber = loc.measureNumber,
            beatInMeasure = loc.beatInMeasure,
            scoreStartSec = loc.scoreStartSec,
            scoreEndSec = loc.scoreEndSec,
            audioStartSec = loc.audioStartSec,
            audioEndSec = loc.audioEndSec,
            deviationCents = devCents,
            expectedMidiPitches = intArrayOf(pitch),
            observedMidiPitch = pitch,
            attributedParts = parts,
            attributionConfidence = conf,
            titleJa = "${partLabel}の音程が${pitchHuman}",
            detailJa = "第${loc.measureNumber}小節 ${beatLabel}付近で、${partLabel}が基準音${noteName}より${pitchHuman}状態になっています。",
            adviceJa = advice
        )
        return SliceIntonationEntry(pitch, parts, devCents, critThresh, issue)
    }

    private fun buildMixedChordClashIssue(
        slice: ChordSlice,
        entries: List<SliceIntonationEntry>,
        sliceStartLoc: Pair<Int, Double>,
        sortedMeasures: List<MeasureInfo>,
        measureByNumber: Map<Int, MeasureInfo>
    ): ClinicIssue? {
        val sharpEntries = entries.filter { it.devCents > 0.0 }
        val flatEntries = entries.filter { it.devCents < 0.0 }
        if (sharpEntries.isEmpty() || flatEntries.isEmpty()) return null

        var bestSharp: SliceIntonationEntry? = null
        var bestFlat: SliceIntonationEntry? = null
        var bestSpan = 0.0
        var overlapScoreStart = 0.0
        var overlapScoreEnd = 0.0
        var overlapAudioStart = 0.0
        var overlapAudioEnd = 0.0

        for (s in sharpEntries) {
            for (f in flatEntries) {
                val aLo = max(s.issue.audioStartSec, f.issue.audioStartSec)
                val aHi = min(s.issue.audioEndSec, f.issue.audioEndSec)
                val sLo = max(s.issue.scoreStartSec, f.issue.scoreStartSec)
                val sHi = min(s.issue.scoreEndSec, f.issue.scoreEndSec)
                if (aHi - aLo >= 0.080 || (sLo <= sHi && s.issue.beatInMeasure == f.issue.beatInMeasure)) {
                    val span = s.devCents - f.devCents
                    if (span > bestSpan) {
                        bestSpan = span
                        bestSharp = s
                        bestFlat = f
                        overlapScoreStart = sLo.coerceAtLeast(slice.startSec)
                        overlapScoreEnd = sHi.coerceAtLeast(overlapScoreStart)
                        overlapAudioStart = aLo
                        overlapAudioEnd = aHi.coerceAtLeast(aLo)
                    }
                }
            }
        }
        val sharpTop = bestSharp ?: return null
        bestFlat ?: return null

        val usePrimaryLoc = abs(overlapScoreStart - slice.startSec) <= 0.15
        val (targetMeasure, targetBeat) = if (usePrimaryLoc) {
            sliceStartLoc
        } else {
            resolveMeasureAndBeat(
                scoreSec = overlapScoreStart,
                sortedMeasures = sortedMeasures,
                fallbackMeasure = sharpTop.issue.measureNumber,
                fallbackBeat = sharpTop.issue.beatInMeasure
            )
        }
        val combinedParts = (sharpEntries.flatMap { it.parts } + flatEntries.flatMap { it.parts }).distinct()
        val combinedPitches = (sharpEntries.map { it.pitch } + flatEntries.map { it.pitch }).distinct().sorted().toIntArray()
        val severity = if (
            sharpEntries.any { it.issue.severity == IssueSeverity.CRITICAL } ||
            flatEntries.any { it.issue.severity == IssueSeverity.CRITICAL } ||
            bestSpan >= MIXED_HIGH_LOW_CRIT_SPAN_CENTS
        ) {
            IssueSeverity.CRITICAL
        } else {
            IssueSeverity.WARNING
        }

        val sharpDesc = sharpEntries.joinToString("・") { "${formatPartLabel(it.parts)}(+${abs(it.devCents).roundToInt()}¢)" }
        val flatDesc = flatEntries.joinToString("・") { "${formatPartLabel(it.parts)}(-${abs(it.devCents).roundToInt()}¢)" }
        val beatLabel = formatMusicalBeatForMeasure(targetMeasure, targetBeat, measureByNumber)
        val pitchHuman = MusicTheoryUtil.formatPitchDeviationHumanJa(bestSpan, isMixedHighLow = true)

        return ClinicIssue(
            id = buildSliceIssueId(
                prefix = "mixed",
                measureNumber = targetMeasure,
                beatInMeasure = targetBeat,
                pitch = sharpTop.pitch,
                parts = combinedParts,
                extra = "MIXED"
            ),
            category = IssueCategory.HARMONY,
            type = IssueType.HARMONY_CHORD_DRIFT,
            severity = severity,
            measureNumber = targetMeasure,
            beatInMeasure = targetBeat,
            scoreStartSec = overlapScoreStart,
            scoreEndSec = overlapScoreEnd,
            audioStartSec = overlapAudioStart,
            audioEndSec = overlapAudioEnd,
            deviationCents = bestSpan,
            expectedMidiPitches = combinedPitches,
            attributedParts = combinedParts,
            attributionConfidence = if (combinedParts.isNotEmpty()) AttributionConfidence.MEDIUM else AttributionConfidence.ENSEMBLE,
            titleJa = "高い声と低い声が入り乱れている（高低混在 / 差約${bestSpan.roundToInt()}¢）",
            detailJa = "第${targetMeasure}小節 ${beatLabel}付近の和音で、${pitchHuman}状態です（高め: ${sharpDesc} / 低め: ${flatDesc}）。",
            adviceJa = "高い声と低い声が同時に逆方向へずれて響きが濁っています。低音パートを基準に、高いパートは力みを抜き低いパートは支えを保って縦のピッチを揃え直してください。",
            isMixedHighLow = true
        )
    }

    private fun formatMusicalBeatForMeasure(
        measureNumber: Int,
        beatInMeasure: Double,
        measureByNumber: Map<Int, MeasureInfo>
    ): String {
        val ts = measureByNumber[measureNumber]?.timeSignature ?: DEFAULT_TIME_SIGNATURE
        val beatInTs = if (ts.denominator == 4) beatInMeasure else beatInMeasure * (ts.denominator / 4.0)
        return MusicTheoryUtil.formatMusicalBeat(beatInTs, ts)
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
        private const val MIN_LOCALIZED_RUN_FRAMES = 6
        private const val MAX_LOCALIZED_IQR_CENTS = 14.0
        private const val MAX_LOCALIZED_MAD_CENTS = 12.0
        private const val MAX_LOCALIZED_DRIFT_CENTS = 12.0
        private const val MAX_LOCALIZED_SLOPE_CENTS_PER_SEC = 18.0
        private const val MULTI_BEAT_THRESHOLD_BEATS = 1.35
        private const val UNIFORM_BEAT_TOLERANCE_CENTS = 8.0
        private const val PEAK_TIE_TOLERANCE_CENTS = 5.0
        private const val COALESCE_BEAT_CLUSTER_WINDOW = 0.75
        private const val MAX_SLICE_ISSUES_PER_MEASURE = 4
        private const val MAX_ISSUES_PER_BEAT_BUCKET = 2
        private const val BIMODAL_MIN_SIDE_RATIO = 0.30f
        private const val BIMODAL_VALLEY_MAX_RATIO = 0.88f
        private const val MIXED_HIGH_LOW_CRIT_SPAN_CENTS = 65.0
        private val DEFAULT_TIME_SIGNATURE = TimeSignature(4, 4)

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
