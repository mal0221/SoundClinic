package com.soundclinic.score

import com.soundclinic.model.ChordSlice
import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreReferenceTimeline
import com.soundclinic.model.ScoreTimelineFrame
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Builds a precomputed [ScoreReferenceTimeline] (reference chroma frames, contiguous
 * [ChordSlice] segments, coalesced note onsets, and measure onset map) from a [ScoreDocument].
 */
object ScoreTimelineBuilder {

    private const val FUNDAMENTAL_WEIGHT = 1.0f
    private const val FIFTH_OVERTONE_WEIGHT = 0.25f
    private const val MAJOR_THIRD_OVERTONE_WEIGHT = 0.10f
    private const val MIN_CHORD_SLICE_SEC = 0.030
    private const val ONSET_COALESCE_WINDOW_SEC = 0.020
    private const val EPSILON_SEC = 1e-6
    private const val MAX_TIMELINE_FRAMES = 2_000_000

    private data class PitchedNoteSpan(
        val startSec: Double,
        val endSec: Double,
        val midiPitch: Int,
        val partName: String
    )

    private data class BoundaryEvent(
        val timeSec: Double,
        val isStart: Boolean,
        val spanIndex: Int
    )

    /**
     * Generates a [ScoreReferenceTimeline] sampled at [hopSec] intervals.
     */
    fun buildReferenceTimeline(
        score: ScoreDocument,
        hopSec: Double = 0.100
    ): ScoreReferenceTimeline {
        require(hopSec.isFinite() && hopSec > 0.0) {
            "hopSec must be finite and > 0.0, was $hopSec"
        }

        val partById = score.parts.associateBy { it.id }
        val measureOnsetTimes = LinkedHashMap<Int, Double>(score.measures.size)
        for (m in score.measures) {
            measureOnsetTimes[m.number] = m.startSec
        }

        // Filter pitched, sounding (non-grace, positive-duration) notes for chroma & chord slices
        val pitchedSpans = ArrayList<PitchedNoteSpan>(score.notes.size)
        for (note in score.notes) {
            if (note.isGrace || note.durationSec <= 0.0) continue
            val part = partById[note.partId]
            if (part?.isPercussion == true) continue
            val partName = part?.name ?: note.partId
            pitchedSpans.add(
                PitchedNoteSpan(
                    startSec = note.startSec,
                    endSec = note.startSec + note.durationSec,
                    midiPitch = note.midiPitch,
                    partName = partName
                )
            )
        }
        pitchedSpans.sortBy { it.startSec }

        val frames = buildFrames(score, pitchedSpans, hopSec)
        val chordSlices = buildChordSlices(score.measures, pitchedSpans)
        val onsetTimes = buildOnsetTimes(score.notes)

        return ScoreReferenceTimeline(
            hopSec = hopSec,
            frames = frames,
            chordSlices = chordSlices,
            onsetTimesSec = onsetTimes,
            measureOnsetTimesSec = measureOnsetTimes
        )
    }

    private fun buildFrames(
        score: ScoreDocument,
        pitchedSpans: List<PitchedNoteSpan>,
        hopSec: Double
    ): List<ScoreTimelineFrame> {
        if (score.totalDurationSec <= 0.0 || score.measures.isEmpty()) {
            return emptyList()
        }

        val measures = score.measures
        val rawFrameCount = floor(score.totalDurationSec / hopSec) + 1.0
        require(rawFrameCount.isFinite() && rawFrameCount <= MAX_TIMELINE_FRAMES) {
            "Timeline frame count ($rawFrameCount) exceeds safe maximum ($MAX_TIMELINE_FRAMES); increase hopSec"
        }
        val frameCount = rawFrameCount.toInt()
        val frames = ArrayList<ScoreTimelineFrame>(frameCount)

        // Sweep-line active span indices (spans are sorted by startSec)
        val activeIndices = ArrayList<Int>(16)
        var nextSpanIdx = 0
        var measureIdx = 0

        for (i in 0 until frameCount) {
            val t = (i * hopSec).coerceAtMost(score.totalDurationSec)

            // Advance measure pointer monotonically
            while (measureIdx + 1 < measures.size &&
                t >= measures[measureIdx + 1].startSec - EPSILON_SEC
            ) {
                measureIdx++
            }
            val measure = measures[measureIdx]
            val beatInMeasure = if (measure.durationSec > 0.0) {
                ((t - measure.startSec) / measure.durationSec * measure.timeSignature.beatsPerMeasure)
                    .coerceAtLeast(0.0)
            } else {
                0.0
            }

            // Activate newly started spans
            while (nextSpanIdx < pitchedSpans.size && pitchedSpans[nextSpanIdx].startSec <= t + EPSILON_SEC) {
                if (pitchedSpans[nextSpanIdx].endSec > t + EPSILON_SEC) {
                    activeIndices.add(nextSpanIdx)
                }
                nextSpanIdx++
            }

            // Expire ended spans in-place
            var writePos = 0
            for (readPos in 0 until activeIndices.size) {
                val spanIdx = activeIndices[readPos]
                if (pitchedSpans[spanIdx].endSec > t + EPSILON_SEC) {
                    activeIndices[writePos++] = spanIdx
                }
            }
            while (activeIndices.size > writePos) {
                activeIndices.removeAt(activeIndices.lastIndex)
            }

            if (activeIndices.isEmpty()) {
                frames.add(
                    ScoreTimelineFrame(
                        timeSec = t,
                        measureNumber = measure.number,
                        beatInMeasure = beatInMeasure,
                        chroma = FloatArray(12),
                        activeMidiPitches = IntArray(0),
                        isAllRest = true
                    )
                )
            } else {
                val chroma = FloatArray(12)
                val pitchCount = activeIndices.size
                val rawPitches = IntArray(pitchCount)
                for (k in 0 until pitchCount) {
                    val p = pitchedSpans[activeIndices[k]].midiPitch
                    rawPitches[k] = p
                    val pc = p % 12
                    chroma[pc] += FUNDAMENTAL_WEIGHT
                    chroma[(pc + 7) % 12] += FIFTH_OVERTONE_WEIGHT
                    chroma[(pc + 4) % 12] += MAJOR_THIRD_OVERTONE_WEIGHT
                }
                l2NormalizeInPlace(chroma)

                rawPitches.sort()
                val distinctPitches = deduplicateSorted(rawPitches)

                frames.add(
                    ScoreTimelineFrame(
                        timeSec = t,
                        measureNumber = measure.number,
                        beatInMeasure = beatInMeasure,
                        chroma = chroma,
                        activeMidiPitches = distinctPitches,
                        isAllRest = false
                    )
                )
            }
        }

        return frames
    }

    private fun buildChordSlices(
        measures: List<MeasureInfo>,
        pitchedSpans: List<PitchedNoteSpan>
    ): List<ChordSlice> {
        if (pitchedSpans.isEmpty() || measures.isEmpty()) return emptyList()

        val events = ArrayList<BoundaryEvent>(pitchedSpans.size * 2)
        for ((idx, span) in pitchedSpans.withIndex()) {
            events.add(BoundaryEvent(span.startSec, isStart = true, spanIndex = idx))
            events.add(BoundaryEvent(span.endSec, isStart = false, spanIndex = idx))
        }
        // Sort by time; process ends before starts at identical timestamps to avoid zero-length phantom overlaps
        events.sortWith(compareBy<BoundaryEvent> { it.timeSec }.thenBy { if (it.isStart) 1 else 0 })

        val activeSet = LinkedHashSet<Int>()
        val mergedSlices = ArrayList<ChordSlice>()
        var measureIdx = 0

        var evIdx = 0
        while (evIdx < events.size) {
            val currentTime = events[evIdx].timeSec
            // Apply all events at currentTime (within epsilon)
            while (evIdx < events.size && events[evIdx].timeSec - currentTime <= EPSILON_SEC) {
                val ev = events[evIdx]
                if (ev.isStart) {
                    activeSet.add(ev.spanIndex)
                } else {
                    activeSet.remove(ev.spanIndex)
                }
                evIdx++
            }

            if (evIdx >= events.size || activeSet.isEmpty()) continue
            val nextTime = events[evIdx].timeSec
            if (nextTime - currentTime <= EPSILON_SEC) continue

            // Build expected pitches and partByPitch map
            val pitchToParts = HashMap<Int, LinkedHashSet<String>>()
            for (spanIdx in activeSet) {
                val span = pitchedSpans[spanIdx]
                pitchToParts.getOrPut(span.midiPitch) { LinkedHashSet() }.add(span.partName)
            }
            val sortedPitches = pitchToParts.keys.sorted().toIntArray()
            val partByPitch = LinkedHashMap<Int, List<String>>(sortedPitches.size)
            for (p in sortedPitches) {
                partByPitch[p] = pitchToParts.getValue(p).toList()
            }

            // Merge with previous slice if contiguous and active pitch set is identical
            val prev = mergedSlices.lastOrNull()
            if (prev != null &&
                kotlin.math.abs(prev.endSec - currentTime) <= EPSILON_SEC &&
                prev.expectedPitches.contentEquals(sortedPitches)
            ) {
                // Merge part names per pitch if any additional part took over the same pitch
                val mergedParts = LinkedHashMap<Int, List<String>>(sortedPitches.size)
                for (p in sortedPitches) {
                    val combined = LinkedHashSet<String>()
                    prev.partByPitch[p]?.let { combined.addAll(it) }
                    partByPitch[p]?.let { combined.addAll(it) }
                    mergedParts[p] = combined.toList()
                }
                mergedSlices[mergedSlices.lastIndex] = prev.copy(
                    endSec = nextTime,
                    partByPitch = mergedParts
                )
            } else {
                while (measureIdx + 1 < measures.size &&
                    currentTime >= measures[measureIdx + 1].startSec - EPSILON_SEC
                ) {
                    measureIdx++
                }
                val m = measures[measureIdx]
                val beat = if (m.durationSec > 0.0) {
                    ((currentTime - m.startSec) / m.durationSec * m.timeSignature.beatsPerMeasure)
                        .coerceAtLeast(0.0)
                } else {
                    0.0
                }
                mergedSlices.add(
                    ChordSlice(
                        startSec = currentTime,
                        endSec = nextTime,
                        measureNumber = m.number,
                        beatInMeasure = beat,
                        expectedPitches = sortedPitches,
                        partByPitch = partByPitch
                    )
                )
            }
        }

        // Filter out tiny < 30ms grace/transition slivers
        return mergedSlices.filter { (it.endSec - it.startSec) >= MIN_CHORD_SLICE_SEC }
    }

    private fun buildOnsetTimes(notes: List<NoteEvent>): DoubleArray {
        val rawOnsets = ArrayList<Double>(notes.size)
        for (note in notes) {
            if (note.isTieContinuation || note.isGrace) continue
            rawOnsets.add(note.startSec)
        }
        if (rawOnsets.isEmpty()) return DoubleArray(0)
        rawOnsets.sort()

        val coalesced = ArrayList<Double>(rawOnsets.size)
        var lastKept = Double.NEGATIVE_INFINITY
        for (t in rawOnsets) {
            if (t - lastKept >= ONSET_COALESCE_WINDOW_SEC) {
                coalesced.add(t)
                lastKept = t
            }
        }
        return coalesced.toDoubleArray()
    }

    private fun l2NormalizeInPlace(vec: FloatArray) {
        var sumSq = 0.0
        for (v in vec) {
            sumSq += v * v
        }
        if (sumSq > 0.0) {
            val invNorm = (1.0 / sqrt(sumSq)).toFloat()
            for (i in vec.indices) {
                vec[i] *= invNorm
            }
        }
    }

    private fun deduplicateSorted(sorted: IntArray): IntArray {
        if (sorted.size <= 1) return sorted
        var uniqueCount = 1
        for (i in 1 until sorted.size) {
            if (sorted[i] != sorted[i - 1]) {
                uniqueCount++
            }
        }
        if (uniqueCount == sorted.size) return sorted
        val out = IntArray(uniqueCount)
        out[0] = sorted[0]
        var pos = 1
        for (i in 1 until sorted.size) {
            if (sorted[i] != sorted[i - 1]) {
                out[pos++] = sorted[i]
            }
        }
        return out
    }
}
