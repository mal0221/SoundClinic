package com.soundclinic.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Decoupled UI sample representing the recorded waveform envelope and dominant pitch contour
 * aligned onto score time (`scoreSec`).
 */
data class PianoRollContourPoint(
    val scoreSec: Double,
    val rms: Float,              // 0f..1f normalized waveform envelope
    val dominantMidi: Float?,    // null if silent/unvoiced
    val confidence: Float        // 0f..1f
)

/**
 * Pre-indexed contour point with its nearest active expected MIDI pitch, deviation flag,
 * and containing measure number computed once in `O((N + M) log N)` off the draw loop.
 */
data class PrecomputedContourSample(
    val point: PianoRollContourPoint,
    val expectedMidi: Float?,
    val isDeviating: Boolean,
    val measureNumber: Int?
)

/**
 * Horizontal span of a single measure on the Piano-Roll grid.
 */
data class PianoRollMeasureSpan(
    val measureNumber: Int,
    val startX: Float,
    val width: Float,
    val startSec: Double,
    val durationSec: Double,
    val beatsPerMeasure: Double,
    val numerator: Int,
    val denominator: Int
) {
    val endX: Float
        get() = startX + width
}

/**
 * Immutable, framework-free layout geometry for [PianoRollCanvas].
 */
data class PianoRollLayout(
    val headerHeightPx: Float,
    val semitoneRowHeightPx: Float,
    val waveformBandHeightPx: Float,
    val minMidi: Int,
    val maxMidi: Int,
    val measureSpans: List<PianoRollMeasureSpan>,
    val totalWidthPx: Float,
    val totalDurationSec: Double
) {
    val semitoneCount: Int
        get() = (maxMidi - minMidi + 1).coerceAtLeast(1)

    val pitchGridTopPx: Float
        get() = headerHeightPx

    val pitchGridBottomPx: Float
        get() = pitchGridTopPx + semitoneCount * semitoneRowHeightPx

    val waveformTopPx: Float
        get() = pitchGridBottomPx

    val totalHeightPx: Float
        get() = waveformTopPx + waveformBandHeightPx

    private val spansByNumber: Map<Int, PianoRollMeasureSpan> =
        measureSpans.associateBy { it.measureNumber }

    fun spanForMeasure(measureNumber: Int): PianoRollMeasureSpan? = spansByNumber[measureNumber]
}

/**
 * Pure deterministic geometry, sweep-line contour pre-indexing, binary-search viewport slicing,
 * pitch-deviation classification, hit-testing, and auto-scroll calculations for [PianoRollCanvas].
 * Kept free of Android framework types for JVM unit tests.
 */
object PianoRollGeometry {

    const val MIN_ZOOM = 0.75f
    const val MAX_ZOOM = 2.5f
    const val DEFAULT_MIN_MIDI = 48
    const val DEFAULT_MAX_MIDI = 72
    const val ABSOLUTE_MIN_MIDI = 21
    const val ABSOLUTE_MAX_MIDI = 108
    const val MIN_CONTOUR_CONFIDENCE = 0.12f

    private val BLACK_KEY_PITCH_CLASSES = booleanArrayOf(
        false, true, false, true, false, false, true, false, true, false, true, false
    )

    fun isBlackKey(midi: Int): Boolean {
        val pc = ((midi % 12) + 12) % 12
        return BLACK_KEY_PITCH_CLASSES[pc]
    }

    /**
     * Labels C and F (e.g. `C3`, `F3`, `C4`, `F4`, `C5`) across the piano rail so labels
     * stay readable with generous vertical spacing.
     */
    fun shouldLabelPianoKey(midi: Int): Boolean {
        if (midi !in 0..127) return false
        val pc = midi % 12
        return pc == 0 || pc == 5
    }

    /**
     * Computes the padded MIDI pitch range covering all score notes, voiced contour points,
     * and issue pitch anchors. Falls back to `C3..C5` (`48..72`) when empty.
     */
    fun computeMidiRange(
        score: ScoreDocument,
        contourPoints: List<PianoRollContourPoint> = emptyList(),
        issues: List<ClinicIssue> = emptyList(),
        paddingSemitones: Int = 2
    ): IntRange {
        val safePad = paddingSemitones.coerceIn(0, 12)
        var lo = Int.MAX_VALUE
        var hi = Int.MIN_VALUE

        for (note in score.notes) {
            if (note.midiPitch in ABSOLUTE_MIN_MIDI..ABSOLUTE_MAX_MIDI) {
                if (note.midiPitch < lo) lo = note.midiPitch
                if (note.midiPitch > hi) hi = note.midiPitch
            }
        }
        for (pt in contourPoints) {
            val midi = pt.dominantMidi
            if (midi != null && midi.isFinite()) {
                val rounded = midi.roundToInt()
                if (rounded in ABSOLUTE_MIN_MIDI..ABSOLUTE_MAX_MIDI) {
                    if (rounded < lo) lo = rounded
                    if (rounded > hi) hi = rounded
                }
            }
        }
        for (issue in issues) {
            for (p in issue.expectedMidiPitches) {
                if (p in ABSOLUTE_MIN_MIDI..ABSOLUTE_MAX_MIDI) {
                    if (p < lo) lo = p
                    if (p > hi) hi = p
                }
            }
            val obs = issue.observedMidiPitch
            if (obs != null && obs in ABSOLUTE_MIN_MIDI..ABSOLUTE_MAX_MIDI) {
                if (obs < lo) lo = obs
                if (obs > hi) hi = obs
            }
        }

        if (lo > hi) {
            return DEFAULT_MIN_MIDI..DEFAULT_MAX_MIDI
        }

        val paddedLo = (lo - safePad).coerceIn(ABSOLUTE_MIN_MIDI, ABSOLUTE_MAX_MIDI)
        val paddedHi = (hi + safePad).coerceIn(paddedLo, ABSOLUTE_MAX_MIDI)
        return paddedLo..paddedHi
    }

    fun computeLayout(
        score: ScoreDocument,
        contourPoints: List<PianoRollContourPoint> = emptyList(),
        issues: List<ClinicIssue> = emptyList(),
        zoomLevel: Float = 1.0f,
        baseBeatWidthPx: Float = 52f,
        headerHeightPx: Float = 26f,
        semitoneRowHeightPx: Float = 14f,
        waveformBandHeightPx: Float = 44f,
        leftPaddingPx: Float = 8f,
        rightPaddingPx: Float = 36f
    ): PianoRollLayout {
        val safeZoom = (if (zoomLevel.isFinite()) zoomLevel else 1.0f).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val safeBeatWidth = (if (baseBeatWidthPx.isFinite() && baseBeatWidthPx > 0f) baseBeatWidthPx else 52f) * safeZoom
        val safeHeader = if (headerHeightPx.isFinite() && headerHeightPx > 0f) headerHeightPx else 26f
        val safeRowHeight = if (semitoneRowHeightPx.isFinite() && semitoneRowHeightPx > 0f) semitoneRowHeightPx else 14f
        val safeWaveHeight = if (waveformBandHeightPx.isFinite() && waveformBandHeightPx >= 0f) waveformBandHeightPx else 44f
        val safeLeft = if (leftPaddingPx.isFinite() && leftPaddingPx >= 0f) leftPaddingPx else 8f
        val safeRight = if (rightPaddingPx.isFinite() && rightPaddingPx >= 0f) rightPaddingPx else 36f

        val minMeasureWidth = 56f * safeZoom
        var cursorX = safeLeft
        val sortedMeasures = score.measures.sortedBy { it.startSec }
        val spans = ArrayList<PianoRollMeasureSpan>(sortedMeasures.size)
        for (measure in sortedMeasures) {
            val beats = measure.timeSignature.beatsPerMeasure.coerceAtLeast(0.5)
            val width = (beats.toFloat() * safeBeatWidth).coerceAtLeast(minMeasureWidth)
            spans.add(
                PianoRollMeasureSpan(
                    measureNumber = measure.number,
                    startX = cursorX,
                    width = width,
                    startSec = measure.startSec,
                    durationSec = measure.durationSec,
                    beatsPerMeasure = beats,
                    numerator = measure.timeSignature.numerator,
                    denominator = measure.timeSignature.denominator
                )
            )
            cursorX += width
        }

        val midiRange = computeMidiRange(score, contourPoints, issues)
        val totalWidth = (cursorX + safeRight).coerceAtLeast(320f)
        val lastSpanEndSec = spans.lastOrNull()?.let { it.startSec + it.durationSec } ?: 0.0
        val totalSec = maxOf(
            if (score.totalDurationSec.isFinite() && score.totalDurationSec >= 0.0) score.totalDurationSec else 0.0,
            lastSpanEndSec
        )

        return PianoRollLayout(
            headerHeightPx = safeHeader,
            semitoneRowHeightPx = safeRowHeight,
            waveformBandHeightPx = safeWaveHeight,
            minMidi = midiRange.first,
            maxMidi = midiRange.last,
            measureSpans = spans,
            totalWidthPx = totalWidth,
            totalDurationSec = totalSec
        )
    }

    /**
     * Precomputes `(expectedMidi, isDeviating, measureNumber)` for every finite contour point
     * using a sweep-line min-heap over `score.notes` in `O((N + M) log N + M log M)` time,
     * eliminating per-frame `O(N * M)` scans during Compose drawing.
     */
    fun precomputeContourSamples(
        score: ScoreDocument,
        contourPoints: List<PianoRollContourPoint>,
        toleranceCents: Float = 20f
    ): List<PrecomputedContourSample> {
        if (contourPoints.isEmpty()) return emptyList()
        val safeTol = (if (toleranceCents.isFinite()) toleranceCents else 20f).coerceAtLeast(0f)

        val sortedPoints = contourPoints
            .filter { it.scoreSec.isFinite() }
            .sortedBy { it.scoreSec }
        if (sortedPoints.isEmpty()) return emptyList()

        val sortedNotes = score.notes.sortedBy { it.startSec }
        val sortedMeasures = score.measures.sortedBy { it.startSec }

        val activeNotes = PriorityQueue<NoteEvent>(compareBy { it.startSec + it.durationSec })
        var noteIdx = 0
        var measureIdx = 0
        val result = ArrayList<PrecomputedContourSample>(sortedPoints.size)

        for (pt in sortedPoints) {
            val sec = pt.scoreSec

            // Advance active note sweep-line
            while (noteIdx < sortedNotes.size && sortedNotes[noteIdx].startSec <= sec) {
                val n = sortedNotes[noteIdx]
                if (n.startSec + n.durationSec >= sec) {
                    activeNotes.add(n)
                }
                noteIdx++
            }
            while (activeNotes.isNotEmpty() && (activeNotes.peek()!!.startSec + activeNotes.peek()!!.durationSec) < sec) {
                activeNotes.poll()
            }

            // Advance measure pointer in O(1) amortized
            while (measureIdx + 1 < sortedMeasures.size &&
                sec >= sortedMeasures[measureIdx].startSec + sortedMeasures[measureIdx].durationSec
            ) {
                measureIdx++
            }
            val measureNumber = sortedMeasures.getOrNull(measureIdx)?.let { m ->
                if (sec in m.startSec..(m.startSec + m.durationSec)) m.number else null
            }

            val dom = pt.dominantMidi
            val isVoiced = dom != null && dom.isFinite() &&
                pt.confidence.isFinite() && pt.confidence >= MIN_CONTOUR_CONFIDENCE

            var expectedMidi: Float? = null
            var isDeviating = false
            if (isVoiced && activeNotes.isNotEmpty()) {
                var bestMidi = 0f
                var bestDist = Float.MAX_VALUE
                for (note in activeNotes) {
                    val dist = abs(dom!! - note.midiPitch.toFloat())
                    if (dist < bestDist) {
                        bestDist = dist
                        bestMidi = note.midiPitch.toFloat()
                    }
                }
                if (bestDist < Float.MAX_VALUE) {
                    expectedMidi = bestMidi
                    isDeviating = (bestDist * 100f) > safeTol
                }
            }

            result.add(
                PrecomputedContourSample(
                    point = pt,
                    expectedMidi = expectedMidi,
                    isDeviating = isDeviating,
                    measureNumber = measureNumber
                )
            )
        }
        return result
    }

    /**
     * Maps a score timestamp in seconds onto horizontal canvas X coordinate in `O(log K)`
     * using binary search over [PianoRollLayout.measureSpans].
     */
    fun scoreSecToX(layout: PianoRollLayout, scoreSec: Double): Float? {
        if (!scoreSec.isFinite() || layout.measureSpans.isEmpty()) return null
        val spans = layout.measureSpans
        val first = spans.first()
        if (scoreSec <= first.startSec) return first.startX
        val last = spans.last()
        if (scoreSec >= last.startSec + last.durationSec) return last.endX

        var lo = 0
        var hi = spans.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (spans[mid].startSec <= scoreSec) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }
        val span = spans[lo]
        val frac = if (span.durationSec > 0.0) {
            ((scoreSec - span.startSec) / span.durationSec).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        return span.startX + (span.width * frac.toFloat())
    }

    /**
     * Inverse mapping from canvas X coordinate to score time in seconds (`O(log K)` binary search).
     */
    fun xToScoreSec(layout: PianoRollLayout, x: Float): Double? {
        if (!x.isFinite() || layout.measureSpans.isEmpty()) return null
        val spans = layout.measureSpans
        val first = spans.first()
        if (x <= first.startX) return first.startSec
        val last = spans.last()
        if (x >= last.endX) return last.startSec + last.durationSec

        var lo = 0
        var hi = spans.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (spans[mid].startX <= x) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }
        val span = spans[lo]
        val frac = if (span.width > 0f) {
            ((x - span.startX) / span.width).coerceIn(0f, 1f).toDouble()
        } else {
            0.0
        }
        return span.startSec + span.durationSec * frac
    }

    /**
     * Returns the index range inside [PianoRollLayout.measureSpans] overlapping `[visibleLeftPx, visibleRightPx]`
     * in `O(log K)` via binary search, or [IntRange.EMPTY] if none overlap.
     */
    fun findVisibleSpanRange(
        layout: PianoRollLayout,
        visibleLeftPx: Float,
        visibleRightPx: Float
    ): IntRange {
        val spans = layout.measureSpans
        if (spans.isEmpty() || !visibleLeftPx.isFinite() || !visibleRightPx.isFinite() || visibleRightPx < visibleLeftPx) {
            return IntRange.EMPTY
        }
        if (visibleRightPx < spans.first().startX || visibleLeftPx > spans.last().endX) {
            return IntRange.EMPTY
        }

        // First span with endX >= visibleLeftPx
        var lo = 0
        var hi = spans.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (spans[mid].endX < visibleLeftPx) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        val firstIdx = lo
        if (spans[firstIdx].startX > visibleRightPx) {
            return IntRange.EMPTY
        }

        // Last span with startX <= visibleRightPx
        lo = firstIdx
        hi = spans.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (spans[mid].startX <= visibleRightPx) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }
        val lastIdx = lo
        return if (firstIdx <= lastIdx) firstIdx..lastIdx else IntRange.EMPTY
    }

    /**
     * Binary-searches the sorted [samples] list for the index range whose `point.scoreSec`
     * falls within `[minSec, maxSec]` (`O(log M)`).
     */
    fun findVisibleContourRange(
        samples: List<PrecomputedContourSample>,
        minSec: Double,
        maxSec: Double
    ): IntRange {
        if (samples.isEmpty() || !minSec.isFinite() || !maxSec.isFinite() || maxSec < minSec) {
            return IntRange.EMPTY
        }
        if (maxSec < samples.first().point.scoreSec || minSec > samples.last().point.scoreSec) {
            return IntRange.EMPTY
        }

        var lo = 0
        var hi = samples.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (samples[mid].point.scoreSec < minSec) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        val firstIdx = lo
        if (samples[firstIdx].point.scoreSec > maxSec) {
            return IntRange.EMPTY
        }

        lo = firstIdx
        hi = samples.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (samples[mid].point.scoreSec <= maxSec) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }
        val lastIdx = lo
        return if (firstIdx <= lastIdx) firstIdx..lastIdx else IntRange.EMPTY
    }

    /**
     * Maps a measure number and 0-based beat offset onto horizontal canvas X coordinate.
     */
    fun measureBeatToX(layout: PianoRollLayout, measureNumber: Int, beatInMeasure: Double): Float? {
        val span = layout.spanForMeasure(measureNumber) ?: return null
        val safeBeat = if (beatInMeasure.isFinite()) beatInMeasure.coerceAtLeast(0.0) else 0.0
        val frac = if (span.beatsPerMeasure > 0.0) {
            (safeBeat / span.beatsPerMeasure).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        return span.startX + span.width * frac.toFloat()
    }

    /**
     * Maps a fractional MIDI pitch onto the vertical center coordinate of that pitch in the grid.
     * Higher MIDI pitches have smaller Y values.
     */
    fun midiToY(layout: PianoRollLayout, midi: Float): Float {
        val safeMidi = if (midi.isFinite()) {
            midi.coerceIn(layout.minMidi.toFloat(), layout.maxMidi.toFloat())
        } else {
            (layout.minMidi + layout.maxMidi) * 0.5f
        }
        return layout.pitchGridTopPx + (layout.maxMidi - safeMidi + 0.5f) * layout.semitoneRowHeightPx
    }

    /** Top Y coordinate of the semitone row for integer [midi]. */
    fun midiRowTopY(layout: PianoRollLayout, midi: Int): Float {
        val clamped = midi.coerceIn(layout.minMidi, layout.maxMidi)
        return layout.pitchGridTopPx + (layout.maxMidi - clamped) * layout.semitoneRowHeightPx
    }

    /**
     * Finds the nearest active expected note MIDI pitch at [contourPoint.scoreSec], or `null`
     * if no score note is sounding or [contourPoint.dominantMidi] is unvoiced/non-finite.
     */
    fun nearestExpectedMidi(
        contourPoint: PianoRollContourPoint,
        expectedNotes: List<NoteEvent>
    ): Int? {
        val dom = contourPoint.dominantMidi ?: return null
        if (!dom.isFinite() || !contourPoint.scoreSec.isFinite()) return null
        var bestMidi: Int? = null
        var bestDist = Float.MAX_VALUE
        val sec = contourPoint.scoreSec
        for (note in expectedNotes) {
            val endSec = note.startSec + note.durationSec
            if (sec in note.startSec..endSec) {
                val dist = abs(dom - note.midiPitch.toFloat())
                if (dist < bestDist) {
                    bestDist = dist
                    bestMidi = note.midiPitch
                }
            }
        }
        return bestMidi
    }

    /**
     * Returns `true` when the voiced [contourPoint] deviates beyond [toleranceCents] from every
     * active reference note at that score timestamp.
     */
    fun isPitchDeviating(
        contourPoint: PianoRollContourPoint,
        expectedNotes: List<NoteEvent>,
        toleranceCents: Float = 20f
    ): Boolean {
        val dom = contourPoint.dominantMidi ?: return false
        if (!dom.isFinite() || !toleranceCents.isFinite()) return false
        if (!contourPoint.confidence.isFinite() || contourPoint.confidence < MIN_CONTOUR_CONFIDENCE) {
            return false
        }
        val expectedMidi = nearestExpectedMidi(contourPoint, expectedNotes) ?: return false
        val diffCents = abs(dom - expectedMidi.toFloat()) * 100f
        return diffCents > toleranceCents.coerceAtLeast(0f)
    }

    /**
     * Resolves a stable MIDI height for drawing and hit-testing a [ClinicIssue] marker.
     */
    fun issueAnchorMidi(
        layout: PianoRollLayout,
        issue: ClinicIssue,
        notesByMeasure: Map<Int, List<NoteEvent>>
    ): Float {
        issue.expectedMidiPitches.firstOrNull()?.let { return it.toFloat() }
        issue.observedMidiPitch?.let { return it.toFloat() }
        val measureNotes = notesByMeasure[issue.measureNumber].orEmpty()
        if (measureNotes.isNotEmpty()) {
            val nearest = measureNotes.minByOrNull { abs(it.beatInMeasure - issue.beatInMeasure) }
            if (nearest != null) return nearest.midiPitch.toFloat()
        }
        return (layout.minMidi + layout.maxMidi) * 0.5f
    }

    /**
     * Maps a tap X coordinate onto the containing measure number in `O(log K)` binary search,
     * or `null` if outside measure spans.
     */
    fun hitTestMeasure(layout: PianoRollLayout, x: Float): Int? {
        if (!x.isFinite() || layout.measureSpans.isEmpty()) return null
        val spans = layout.measureSpans
        if (x < spans.first().startX || x > spans.last().endX) return null

        var lo = 0
        var hi = spans.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (spans[mid].startX <= x) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }
        val span = spans[lo]
        return if (x >= span.startX && x <= span.endX) span.measureNumber else null
    }

    /**
     * Finds the closest visible [ClinicIssue] marker within [hitRadiusPx] of tap `(x, y)`.
     * Prefers closer distance, breaking ties by `CRITICAL` before `WARNING`, then issue ID.
     */
    fun hitTestIssue(
        layout: PianoRollLayout,
        issues: List<ClinicIssue>,
        notesByMeasure: Map<Int, List<NoteEvent>>,
        x: Float,
        y: Float,
        hitRadiusPx: Float = 30f
    ): ClinicIssue? {
        if (!x.isFinite() || !y.isFinite() || !hitRadiusPx.isFinite() || hitRadiusPx <= 0f) {
            return null
        }
        var bestIssue: ClinicIssue? = null
        var bestDistance = Float.MAX_VALUE
        for (issue in issues) {
            val ix = scoreSecToX(layout, issue.scoreStartSec)
                ?: measureBeatToX(layout, issue.measureNumber, issue.beatInMeasure)
                ?: continue
            val iy = midiToY(layout, issueAnchorMidi(layout, issue, notesByMeasure))
            val dist = hypot((x - ix).toDouble(), (y - iy).toDouble()).toFloat()
            if (dist <= hitRadiusPx) {
                val isBetter = when {
                    bestIssue == null -> true
                    dist < bestDistance - 1e-3f -> true
                    abs(dist - bestDistance) <= 1e-3f -> {
                        val currRank = if (issue.severity == IssueSeverity.CRITICAL) 0 else 1
                        val bestRank = if (bestIssue.severity == IssueSeverity.CRITICAL) 0 else 1
                        if (currRank != bestRank) currRank < bestRank else issue.id < bestIssue.id
                    }
                    else -> false
                }
                if (isBetter) {
                    bestIssue = issue
                    bestDistance = dist
                }
            }
        }
        return bestIssue
    }

    /**
     * Computes the horizontal scroll offset needed to keep [playheadX] comfortably visible
     * (~30% from the left edge) during playback, or returns `null` if no scroll adjustment is needed.
     */
    fun computeAutoScrollTargetX(
        playheadX: Float,
        currentScrollX: Float,
        viewportWidthPx: Float,
        maxScrollX: Float
    ): Int? {
        if (!playheadX.isFinite() || !currentScrollX.isFinite() ||
            !viewportWidthPx.isFinite() || !maxScrollX.isFinite()
        ) {
            return null
        }
        if (viewportWidthPx <= 0f || maxScrollX <= 0f) return null

        val leftComfort = currentScrollX + viewportWidthPx * 0.10f
        val rightComfort = currentScrollX + viewportWidthPx * 0.78f
        if (playheadX in leftComfort..rightComfort) return null

        val maxInt = maxScrollX.roundToInt().coerceAtLeast(0)
        return (playheadX - viewportWidthPx * 0.30f).roundToInt().coerceIn(0, maxInt)
    }
}

/**
 * Swiss International Typographic Style Piano-Roll visualizer displaying reference score note bars,
 * real recorded audio waveform envelope, pitch contour trace (ink within ±20¢, Swiss Red on deviation),
 * directional issue markers, and a live auto-scrolling Swiss Red playhead.
 */
@Composable
fun PianoRollCanvas(
    score: ScoreDocument,
    issues: List<ClinicIssue>,
    contourPoints: List<PianoRollContourPoint> = emptyList(),
    selectedMeasureNumber: Int? = null,
    selectedIssueId: String? = null,
    loopRange: IntRange? = null,
    playheadScoreSec: Double? = null,
    isPlaying: Boolean = false,
    zoomLevel: Float = 1.0f,
    onZoomChange: ((Float) -> Unit)? = null,
    selectedPartId: String? = null,
    onSelectMeasure: (Int) -> Unit = {},
    onSelectIssue: (ClinicIssue) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val horizontalScroll = rememberScrollState()
    val verticalScroll = rememberScrollState()
    val scrollScope = rememberCoroutineScope()

    val currentZoom by rememberUpdatedState(zoomLevel)
    val currentOnZoomChange by rememberUpdatedState(onZoomChange)
    val currentOnSelectMeasure by rememberUpdatedState(onSelectMeasure)
    val currentOnSelectIssue by rememberUpdatedState(onSelectIssue)

    var viewportWidthPx by remember { mutableIntStateOf(0) }
    var lastAutoScrollTarget by remember { mutableStateOf<Int?>(null) }

    val layout = remember(score, contourPoints, issues, zoomLevel, density) {
        with(density) {
            PianoRollGeometry.computeLayout(
                score = score,
                contourPoints = contourPoints,
                issues = issues,
                zoomLevel = zoomLevel,
                baseBeatWidthPx = 52.dp.toPx(),
                headerHeightPx = 26.dp.toPx(),
                semitoneRowHeightPx = 14.dp.toPx(),
                waveformBandHeightPx = 44.dp.toPx(),
                leftPaddingPx = 8.dp.toPx(),
                rightPaddingPx = 36.dp.toPx()
            )
        }
    }

    val notesByMeasure = remember(score) { score.notes.groupBy { it.measureNumber } }
    val issueMeasureSet = remember(issues) { issues.map { it.measureNumber }.toSet() }
    val precomputedContour = remember(score, contourPoints) {
        PianoRollGeometry.precomputeContourSamples(score, contourPoints, toleranceCents = 20f)
    }

    // Pre-measured TextLayoutResult caches so draw frames perform zero part-tag / piano-key allocations
    val noteTagStyle = remember {
        TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = 8.sp,
            color = SwissColors.InkSecondary
        )
    }
    val partTagLayouts = remember(score.parts, textMeasurer, noteTagStyle) {
        score.parts.mapNotNull { part ->
            val shortName = part.shortName.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            part.id to textMeasurer.measure(shortName, noteTagStyle)
        }.toMap()
    }
    val cKeyStyle = remember {
        TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Bold,
            fontSize = 9.5.sp,
            color = SwissColors.Ink,
            fontFeatureSettings = "tnum"
        )
    }
    val fKeyStyle = remember {
        TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontSize = 8.5.sp,
            color = SwissColors.InkSecondary,
            fontFeatureSettings = "tnum"
        )
    }
    val pianoKeyLayouts = remember(layout.minMidi, layout.maxMidi, textMeasurer, cKeyStyle, fKeyStyle) {
        buildMap<Int, TextLayoutResult> {
            for (midi in layout.minMidi..layout.maxMidi) {
                if (PianoRollGeometry.shouldLabelPianoKey(midi)) {
                    val isC = ((midi % 12) + 12) % 12 == 0
                    put(midi, textMeasurer.measure(MusicTheoryUtil.midiToNoteName(midi), if (isC) cKeyStyle else fKeyStyle))
                }
            }
        }
    }

    // Gently bring selected measure into view when not playing
    LaunchedEffect(selectedMeasureNumber, zoomLevel, viewportWidthPx, layout) {
        if (isPlaying) return@LaunchedEffect
        val targetMeasure = selectedMeasureNumber ?: return@LaunchedEffect
        if (viewportWidthPx <= 0) return@LaunchedEffect
        val span = layout.spanForMeasure(targetMeasure) ?: return@LaunchedEffect
        val maxScroll = horizontalScroll.maxValue.coerceAtLeast(0)
        val desired = (span.startX - viewportWidthPx * 0.25f).roundToInt().coerceIn(0, maxScroll)
        if (abs(horizontalScroll.value - desired) > viewportWidthPx * 0.18f) {
            horizontalScroll.animateScrollTo(desired)
        }
    }

    // Auto-scroll horizontally to keep active playhead around ~30% from the left edge
    LaunchedEffect(isPlaying, playheadScoreSec, zoomLevel, viewportWidthPx, layout) {
        if (!isPlaying) {
            lastAutoScrollTarget = null
            return@LaunchedEffect
        }
        val playSec = playheadScoreSec ?: return@LaunchedEffect
        if (viewportWidthPx <= 0) return@LaunchedEffect
        val playX = PianoRollGeometry.scoreSecToX(layout, playSec) ?: return@LaunchedEffect
        val target = PianoRollGeometry.computeAutoScrollTargetX(
            playheadX = playX,
            currentScrollX = horizontalScroll.value.toFloat(),
            viewportWidthPx = viewportWidthPx.toFloat(),
            maxScrollX = horizontalScroll.maxValue.toFloat()
        )
        if (target != null) {
            val prev = lastAutoScrollTarget
            if (abs(target - horizontalScroll.value) > 12 &&
                (prev == null || abs(target - prev) > 28)
            ) {
                lastAutoScrollTarget = target
                scrollScope.launch {
                    horizontalScroll.animateScrollTo(target)
                }
            }
        } else {
            lastAutoScrollTarget = null
        }
    }

    val railWidth = 48.dp
    val headerHeightDp = with(density) { layout.headerHeightPx.toDp() }
    val waveformHeightDp = with(density) { layout.waveformBandHeightPx.toDp() }
    val canvasWidthDp = with(density) { layout.totalWidthPx.toDp() }
    val canvasHeightDp = with(density) { layout.totalHeightPx.toDp() }
    val pitchGridHeightDp = with(density) { (layout.pitchGridBottomPx - layout.pitchGridTopPx).toDp() }

    Row(
        modifier = modifier
            .testTag("piano_roll_canvas")
            .fillMaxSize()
            .background(SwissColors.White)
            .border(1.dp, SwissColors.Hairline)
    ) {
        // Fixed left piano-key rail (48.dp) with exact pixel vertical alignment to the right canvas
        Column(
            modifier = Modifier
                .width(railWidth)
                .fillMaxHeight()
                .background(SwissColors.NeutralSurface)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(verticalScroll)
            ) {
                // Top-left header cell aligned to measure header band (hairline drawn inside bounds)
                Box(
                    modifier = Modifier
                        .width(railWidth)
                        .height(headerHeightDp)
                        .background(SwissColors.NeutralSurface)
                        .drawBehind {
                            val strokeW = 1.dp.toPx()
                            drawLine(
                                color = SwissColors.Hairline,
                                start = Offset(0f, size.height - strokeW * 0.5f),
                                end = Offset(size.width, size.height - strokeW * 0.5f),
                                strokeWidth = strokeW
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "音高",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = SwissColors.InkSecondary,
                        maxLines = 1
                    )
                }

                // Semitone piano-key rows
                Canvas(
                    modifier = Modifier
                        .width(railWidth)
                        .height(pitchGridHeightDp)
                ) {
                    drawPianoKeyRail(
                        layout = layout,
                        pianoKeyLayouts = pianoKeyLayouts
                    )
                }

                // Bottom waveform rail label cell (top hairline drawn inside bounds for 0px drift)
                Box(
                    modifier = Modifier
                        .width(railWidth)
                        .height(waveformHeightDp)
                        .background(SwissColors.NeutralSurface)
                        .drawBehind {
                            val strokeW = 1.dp.toPx()
                            drawLine(
                                color = SwissColors.Hairline,
                                start = Offset(0f, strokeW * 0.5f),
                                end = Offset(size.width, strokeW * 0.5f),
                                strokeWidth = strokeW
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "波形",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                        color = SwissColors.InkSecondary,
                        maxLines = 1
                    )
                }
            }
        }

        // 1.dp vertical hairline separating piano-key rail and scrollable grid
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(SwissColors.Hairline)
        )

        // Horizontally & vertically scrollable time-pitch-waveform canvas
        val zoomEnabled = onZoomChange != null
        val transformModifier = Modifier.pointerInput(zoomEnabled) {
            if (!zoomEnabled) return@pointerInput
            detectTransformGestures { _, _, gestureZoom, _ ->
                if (gestureZoom.isFinite() && abs(gestureZoom - 1f) > 0.01f) {
                    val next = (currentZoom * gestureZoom).coerceIn(
                        PianoRollGeometry.MIN_ZOOM,
                        PianoRollGeometry.MAX_ZOOM
                    )
                    currentOnZoomChange?.invoke(next)
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .onSizeChanged { viewportWidthPx = it.width }
                .then(transformModifier)
                .horizontalScroll(horizontalScroll)
                .verticalScroll(verticalScroll)
        ) {
            Canvas(
                modifier = Modifier
                    .width(canvasWidthDp)
                    .height(canvasHeightDp)
                    .background(SwissColors.White)
                    .pointerInput(layout, issues, notesByMeasure) {
                        detectTapGestures { offset ->
                            val hitIssue = PianoRollGeometry.hitTestIssue(
                                layout = layout,
                                issues = issues,
                                notesByMeasure = notesByMeasure,
                                x = offset.x,
                                y = offset.y,
                                hitRadiusPx = 28.dp.toPx()
                            )
                            if (hitIssue != null) {
                                currentOnSelectIssue(hitIssue)
                            } else {
                                val hitMeasure = PianoRollGeometry.hitTestMeasure(layout, offset.x)
                                if (hitMeasure != null) {
                                    currentOnSelectMeasure(hitMeasure)
                                }
                            }
                        }
                    }
            ) {
                val visLeft = (horizontalScroll.value - 160f).coerceAtLeast(0f)
                val visRight = horizontalScroll.value +
                    (if (viewportWidthPx > 0) viewportWidthPx else size.width.toInt()) + 200f

                drawPianoRollContent(
                    layout = layout,
                    partTagLayouts = partTagLayouts,
                    notesByMeasure = notesByMeasure,
                    issues = issues,
                    issueMeasureSet = issueMeasureSet,
                    precomputedContour = precomputedContour,
                    selectedMeasureNumber = selectedMeasureNumber,
                    selectedIssueId = selectedIssueId,
                    loopRange = loopRange,
                    playheadScoreSec = playheadScoreSec,
                    selectedPartId = selectedPartId,
                    visibleLeftPx = visLeft,
                    visibleRightPx = visRight,
                    textMeasurer = textMeasurer
                )
            }
        }
    }
}

private fun DrawScope.drawPianoKeyRail(
    layout: PianoRollLayout,
    pianoKeyLayouts: Map<Int, TextLayoutResult>
) {
    val rowH = layout.semitoneRowHeightPx
    val hairline = 1.dp.toPx()
    val blackKeyFill = Color(0xFFEBEBF0)

    for (midi in layout.minMidi..layout.maxMidi) {
        val topY = (layout.maxMidi - midi) * rowH
        val isBlack = PianoRollGeometry.isBlackKey(midi)
        if (isBlack) {
            drawRect(
                color = blackKeyFill,
                topLeft = Offset(0f, topY),
                size = Size(size.width, rowH)
            )
            // Compact architectural black-key block on left edge
            drawRect(
                color = SwissColors.Ink.copy(alpha = 0.28f),
                topLeft = Offset(0f, topY + rowH * 0.14f),
                size = Size(size.width * 0.24f, rowH * 0.72f)
            )
        } else {
            drawRect(
                color = SwissColors.NeutralSurface,
                topLeft = Offset(0f, topY),
                size = Size(size.width, rowH)
            )
        }

        // Crisp octave divider below every C
        val isC = ((midi % 12) + 12) % 12 == 0
        drawLine(
            color = if (isC) SwissColors.Hairline else SwissColors.Hairline.copy(alpha = 0.45f),
            start = Offset(0f, topY + rowH),
            end = Offset(size.width, topY + rowH),
            strokeWidth = if (isC) hairline else hairline * 0.6f
        )

        val measured = pianoKeyLayouts[midi]
        if (measured != null) {
            val tx = (size.width - measured.size.width - 5.dp.toPx()).coerceAtLeast(2.dp.toPx())
            val ty = topY + (rowH - measured.size.height) * 0.5f
            drawText(
                textLayoutResult = measured,
                topLeft = Offset(tx, ty)
            )
        }
    }
}

private fun DrawScope.drawPianoRollContent(
    layout: PianoRollLayout,
    partTagLayouts: Map<String, TextLayoutResult>,
    notesByMeasure: Map<Int, List<NoteEvent>>,
    issues: List<ClinicIssue>,
    issueMeasureSet: Set<Int>,
    precomputedContour: List<PrecomputedContourSample>,
    selectedMeasureNumber: Int?,
    selectedIssueId: String?,
    loopRange: IntRange?,
    playheadScoreSec: Double?,
    selectedPartId: String?,
    visibleLeftPx: Float,
    visibleRightPx: Float,
    textMeasurer: TextMeasurer
) {
    val hairline = 1.dp.toPx()
    val subtleRule = Color(0xFFEFEFF2)
    val clampedRight = visibleRightPx.coerceAtMost(size.width)
    val gridLeft = visibleLeftPx.coerceAtLeast(0f)

    // 1. Horizontal semitone bands & pitch grid lines
    for (midi in layout.minMidi..layout.maxMidi) {
        val topY = PianoRollGeometry.midiRowTopY(layout, midi)
        if (PianoRollGeometry.isBlackKey(midi)) {
            drawRect(
                color = SwissColors.NeutralSurface,
                topLeft = Offset(gridLeft, topY),
                size = Size((clampedRight - gridLeft).coerceAtLeast(0f), layout.semitoneRowHeightPx)
            )
        }
        val isC = ((midi % 12) + 12) % 12 == 0
        drawLine(
            color = if (isC) SwissColors.Hairline else subtleRule,
            start = Offset(gridLeft, topY + layout.semitoneRowHeightPx),
            end = Offset(clampedRight, topY + layout.semitoneRowHeightPx),
            strokeWidth = if (isC) hairline else hairline * 0.65f
        )
    }

    // 2. Active loop range shading + top Swiss bracket
    if (loopRange != null && !loopRange.isEmpty()) {
        val lo = minOf(loopRange.first, loopRange.last)
        val hi = maxOf(loopRange.first, loopRange.last)
        val startSpan = layout.spanForMeasure(lo)
        val endSpan = layout.spanForMeasure(hi)
        if (startSpan != null && endSpan != null &&
            endSpan.endX >= visibleLeftPx && startSpan.startX <= visibleRightPx
        ) {
            val shadeLeft = startSpan.startX.coerceAtLeast(gridLeft)
            val shadeRight = endSpan.endX.coerceAtMost(clampedRight)
            if (shadeRight > shadeLeft) {
                drawRect(
                    color = SwissColors.Ink.copy(alpha = 0.045f),
                    topLeft = Offset(shadeLeft, layout.headerHeightPx),
                    size = Size(shadeRight - shadeLeft, layout.totalHeightPx - layout.headerHeightPx)
                )
                drawLine(
                    color = SwissColors.SwissRed,
                    start = Offset(shadeLeft, 1.5.dp.toPx()),
                    end = Offset(shadeRight, 1.5.dp.toPx()),
                    strokeWidth = 2.dp.toPx()
                )
            }
        }
    }

    // 3. Measure header band, measure barlines, beat sub-grid, and selection highlight (O(log K) slice)
    drawRect(
        color = SwissColors.NeutralSurface,
        topLeft = Offset(gridLeft, 0f),
        size = Size((clampedRight - gridLeft).coerceAtLeast(0f), layout.headerHeightPx)
    )
    drawLine(
        color = SwissColors.Hairline,
        start = Offset(gridLeft, layout.headerHeightPx),
        end = Offset(clampedRight, layout.headerHeightPx),
        strokeWidth = hairline
    )

    val measureLabelStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        color = SwissColors.InkSecondary,
        fontFeatureSettings = "tnum"
    )
    val selectedMeasureLabelStyle = measureLabelStyle.copy(
        fontWeight = FontWeight.Bold,
        color = SwissColors.Ink
    )

    val visSpanRange = PianoRollGeometry.findVisibleSpanRange(layout, visibleLeftPx, visibleRightPx)
    if (!visSpanRange.isEmpty()) {
        for (idx in visSpanRange) {
            val span = layout.measureSpans[idx]
            val isSelected = span.measureNumber == selectedMeasureNumber
            if (isSelected) {
                drawRect(
                    color = SwissColors.Ink.copy(alpha = 0.04f),
                    topLeft = Offset(span.startX, layout.headerHeightPx),
                    size = Size(span.width, layout.totalHeightPx - layout.headerHeightPx)
                )
            }

            // Sub-beat hairline guides
            val beatCount = span.numerator.coerceAtLeast(1)
            for (beatIdx in 1 until beatCount) {
                val bx = span.startX + span.width * (beatIdx.toFloat() / beatCount.toFloat())
                drawLine(
                    color = subtleRule,
                    start = Offset(bx, layout.headerHeightPx),
                    end = Offset(bx, layout.totalHeightPx),
                    strokeWidth = hairline * 0.7f
                )
            }

            // Measure vertical barline
            drawLine(
                color = if (isSelected) SwissColors.Ink else SwissColors.Hairline,
                start = Offset(span.startX, 0f),
                end = Offset(span.startX, layout.totalHeightPx),
                strokeWidth = if (isSelected) 1.5.dp.toPx() else hairline
            )

            // Measure header label ("1小節", "2小節", ...)
            val label = ClinicFormatters.formatMeasureIndex(span.measureNumber)
            val measured = textMeasurer.measure(
                text = label,
                style = if (isSelected) selectedMeasureLabelStyle else measureLabelStyle
            )
            drawText(
                textLayoutResult = measured,
                topLeft = Offset(
                    x = span.startX + 4.dp.toPx(),
                    y = (layout.headerHeightPx - measured.size.height) * 0.5f
                )
            )
        }
    }

    // 4. Reference Score Note Bars (visible measures + 1 preceding measure for sustained bars)
    val partTagMinWidthPx = 26.dp.toPx()
    val noteFillDefault = Color(0xFFEFEFF2)
    val noteFillSelectedPart = Color(0xFFE2E2E8)

    if (!visSpanRange.isEmpty()) {
        val noteSpanStart = (visSpanRange.first - 1).coerceAtLeast(0)
        for (idx in noteSpanStart..visSpanRange.last) {
            val span = layout.measureSpans[idx]
            val measureNotes = notesByMeasure[span.measureNumber] ?: continue
            for (note in measureNotes) {
                val startX = PianoRollGeometry.scoreSecToX(layout, note.startSec) ?: continue
                val endSec = note.startSec + note.durationSec
                val endX = PianoRollGeometry.scoreSecToX(layout, endSec) ?: (startX + 8.dp.toPx())
                if (endX < visibleLeftPx || startX > visibleRightPx) continue

                val barWidth = (endX - startX).coerceAtLeast(3.dp.toPx())
                val topY = PianoRollGeometry.midiRowTopY(layout, note.midiPitch) + 1.dp.toPx()
                val barHeight = (layout.semitoneRowHeightPx - 2.dp.toPx()).coerceAtLeast(4.dp.toPx())

                val isFocusedPart = selectedPartId == null || note.partId == selectedPartId
                val fillColor = when {
                    selectedPartId != null && note.partId == selectedPartId -> noteFillSelectedPart
                    else -> noteFillDefault
                }
                val outlineColor = when {
                    !isFocusedPart -> SwissColors.InkMuted.copy(alpha = 0.55f)
                    note.isTieContinuation -> SwissColors.InkSecondary
                    else -> SwissColors.Ink
                }

                drawRect(
                    color = fillColor,
                    topLeft = Offset(startX, topY),
                    size = Size(barWidth, barHeight)
                )
                drawRect(
                    color = outlineColor,
                    topLeft = Offset(startX, topY),
                    size = Size(barWidth, barHeight),
                    style = Stroke(width = hairline)
                )

                if (barWidth >= partTagMinWidthPx) {
                    val tagLayout = partTagLayouts[note.partId]
                    if (tagLayout != null &&
                        tagLayout.size.width + 4.dp.toPx() <= barWidth &&
                        tagLayout.size.height <= barHeight + 2.dp.toPx()
                    ) {
                        drawText(
                            textLayoutResult = tagLayout,
                            topLeft = Offset(
                                x = startX + 3.dp.toPx(),
                                y = topY + (barHeight - tagLayout.size.height) * 0.5f
                            )
                        )
                    }
                }
            }
        }
    }

    // 5 & 6. Visible Contour Slice (O(log M) binary search) for Waveform Ribbon & Pitch Trace
    drawLine(
        color = SwissColors.Hairline,
        start = Offset(gridLeft, layout.waveformTopPx),
        end = Offset(clampedRight, layout.waveformTopPx),
        strokeWidth = hairline
    )

    val visStartSec = PianoRollGeometry.xToScoreSec(layout, (visibleLeftPx - 24f).coerceAtLeast(0f))
    val visEndSec = PianoRollGeometry.xToScoreSec(layout, visibleRightPx + 24f)
    val visibleContourRange = if (visStartSec != null && visEndSec != null) {
        PianoRollGeometry.findVisibleContourRange(precomputedContour, visStartSec, visEndSec)
    } else {
        IntRange.EMPTY
    }

    if (layout.waveformBandHeightPx > 2f) {
        val waveMidY = layout.waveformTopPx + layout.waveformBandHeightPx * 0.5f
        val maxHalfAmp = (layout.waveformBandHeightPx * 0.42f).coerceAtLeast(1f)
        drawLine(
            color = subtleRule,
            start = Offset(gridLeft, waveMidY),
            end = Offset(clampedRight, waveMidY),
            strokeWidth = hairline * 0.8f
        )

        val barStroke = 2.dp.toPx()
        if (!visibleContourRange.isEmpty()) {
            for (idx in visibleContourRange) {
                val sample = precomputedContour[idx]
                val pt = sample.point
                val x = PianoRollGeometry.scoreSecToX(layout, pt.scoreSec) ?: continue
                if (x < visibleLeftPx || x > visibleRightPx) continue
                val amp = (if (pt.rms.isFinite()) pt.rms else 0f).coerceIn(0f, 1f)
                if (amp <= 0.005f) continue
                val halfH = (amp * maxHalfAmp).coerceAtLeast(1.dp.toPx())
                val hasIssueInMeasure = sample.measureNumber != null && sample.measureNumber in issueMeasureSet
                val waveColor = if (hasIssueInMeasure) {
                    SwissColors.SwissRed.copy(alpha = 0.42f)
                } else {
                    SwissColors.Ink.copy(alpha = 0.18f)
                }
                drawLine(
                    color = waveColor,
                    start = Offset(x, waveMidY - halfH),
                    end = Offset(x, waveMidY + halfH),
                    strokeWidth = barStroke,
                    cap = StrokeCap.Butt
                )
            }
        }
    }

    // 6. Recorded Pitch Trace & Deviation Connectors over reference notes (precomputed O(1)/sample)
    val inkStrokePx = 1.8.dp.toPx()
    val redStrokePx = 2.2.dp.toPx()
    val connectorStrokePx = 0.9.dp.toPx()

    var prevPoint: PianoRollContourPoint? = null
    var prevX = 0f
    var prevY = 0f

    if (!visibleContourRange.isEmpty()) {
        for (idx in visibleContourRange) {
            val sample = precomputedContour[idx]
            val pt = sample.point
            val domMidi = pt.dominantMidi
            if (domMidi == null || !domMidi.isFinite() ||
                !pt.confidence.isFinite() || pt.confidence < PianoRollGeometry.MIN_CONTOUR_CONFIDENCE
            ) {
                prevPoint = null
                continue
            }
            val x = PianoRollGeometry.scoreSecToX(layout, pt.scoreSec)
            if (x == null || x < visibleLeftPx - 24f || x > visibleRightPx + 24f) {
                prevPoint = null
                continue
            }
            val y = PianoRollGeometry.midiToY(layout, domMidi)
            val expectedMidi = sample.expectedMidi
            val isDeviating = sample.isDeviating

            // Subtle deviation connector to expected note when pitch drifts beyond ±20¢
            if (isDeviating && expectedMidi != null) {
                val expectedY = PianoRollGeometry.midiToY(layout, expectedMidi)
                drawLine(
                    color = SwissColors.SwissRed.copy(alpha = 0.35f),
                    start = Offset(x, expectedY),
                    end = Offset(x, y),
                    strokeWidth = connectorStrokePx
                )
            }

            val last = prevPoint
            val lastMidi = last?.dominantMidi
            if (last != null && lastMidi != null &&
                (pt.scoreSec - last.scoreSec) <= 0.22 &&
                abs(domMidi - lastMidi) <= 6.0f
            ) {
                drawLine(
                    color = if (isDeviating) SwissColors.SwissRed else SwissColors.Ink,
                    start = Offset(prevX, prevY),
                    end = Offset(x, y),
                    strokeWidth = if (isDeviating) redStrokePx else inkStrokePx,
                    cap = StrokeCap.Round
                )
            } else {
                drawCircle(
                    color = if (isDeviating) SwissColors.SwissRed else SwissColors.Ink,
                    radius = if (isDeviating) 1.6.dp.toPx() else 1.2.dp.toPx(),
                    center = Offset(x, y)
                )
            }

            prevPoint = pt
            prevX = x
            prevY = y
        }
    }

    // 7. Issue Deviation Markers (Swiss Red dot + crisp Canvas directional vector arrow)
    for (issue in issues) {
        val ix = PianoRollGeometry.scoreSecToX(layout, issue.scoreStartSec)
            ?: PianoRollGeometry.measureBeatToX(layout, issue.measureNumber, issue.beatInMeasure)
            ?: continue
        if (ix < visibleLeftPx - 24f || ix > visibleRightPx + 24f) continue
        val iy = PianoRollGeometry.midiToY(
            layout,
            PianoRollGeometry.issueAnchorMidi(layout, issue, notesByMeasure)
        )
        drawIssueMarker(
            issue = issue,
            center = Offset(ix, iy),
            isSelected = issue.id == selectedIssueId,
            gridTopY = layout.pitchGridTopPx,
            gridBottomY = layout.pitchGridBottomPx
        )
    }

    // 8. Live 2.dp Swiss Red Vertical Playhead
    if (playheadScoreSec != null && playheadScoreSec.isFinite()) {
        val playX = PianoRollGeometry.scoreSecToX(layout, playheadScoreSec)
        if (playX != null && playX in visibleLeftPx..visibleRightPx) {
            drawLine(
                color = SwissColors.SwissRed,
                start = Offset(playX, 0f),
                end = Offset(playX, layout.totalHeightPx),
                strokeWidth = 2.dp.toPx()
            )
            // Crisp Swiss architectural playhead top notch
            val capHalf = 4.dp.toPx()
            val capH = 6.dp.toPx()
            val capPath = Path().apply {
                moveTo(playX - capHalf, 0f)
                lineTo(playX + capHalf, 0f)
                lineTo(playX, capH)
                close()
            }
            drawPath(capPath, color = SwissColors.SwissRed)
        }
    }
}

private fun DrawScope.drawIssueMarker(
    issue: ClinicIssue,
    center: Offset,
    isSelected: Boolean,
    gridTopY: Float,
    gridBottomY: Float
) {
    val accent = SwissColors.SwissRed
    val dotRadius = if (issue.severity == IssueSeverity.CRITICAL) 4.5.dp.toPx() else 3.5.dp.toPx()
    val arrowLen = 13.dp.toPx()
    val arrowHead = 4.dp.toPx()
    val strokeW = 1.6.dp.toPx()
    val edgePad = 3.dp.toPx()

    if (isSelected) {
        drawCircle(
            color = accent.copy(alpha = 0.16f),
            radius = dotRadius * 2.2f,
            center = center
        )
        drawCircle(
            color = accent,
            radius = dotRadius * 1.6f,
            center = center,
            style = Stroke(width = 1.2.dp.toPx())
        )
    }

    // Vector arrow indicating sharp (up), flat (down), mixed (up+down), early (left), late (right)
    if (issue.isMixedHighLow) {
        drawVerticalVectorArrow(
            center = center,
            endY = (center.y - arrowLen).coerceAtLeast(gridTopY + edgePad),
            headSize = arrowHead,
            strokeWidth = strokeW,
            color = accent,
            pointUp = true
        )
        drawVerticalVectorArrow(
            center = center,
            endY = (center.y + arrowLen).coerceAtMost(gridBottomY - edgePad),
            headSize = arrowHead,
            strokeWidth = strokeW,
            color = accent,
            pointUp = false
        )
    } else when (issue.type) {
        IssueType.HARMONY_UNISON_SPREAD -> {
            drawVerticalVectorArrow(
                center = center,
                endY = (center.y - arrowLen).coerceAtLeast(gridTopY + edgePad),
                headSize = arrowHead,
                strokeWidth = strokeW,
                color = accent,
                pointUp = true
            )
            drawVerticalVectorArrow(
                center = center,
                endY = (center.y + arrowLen).coerceAtMost(gridBottomY - edgePad),
                headSize = arrowHead,
                strokeWidth = strokeW,
                color = accent,
                pointUp = false
            )
        }
        IssueType.HARMONY_SHARP -> {
            drawVerticalVectorArrow(
                center = center,
                endY = (center.y - arrowLen).coerceAtLeast(gridTopY + edgePad),
                headSize = arrowHead,
                strokeWidth = strokeW,
                color = accent,
                pointUp = true
            )
        }
        IssueType.HARMONY_FLAT -> {
            drawVerticalVectorArrow(
                center = center,
                endY = (center.y + arrowLen).coerceAtMost(gridBottomY - edgePad),
                headSize = arrowHead,
                strokeWidth = strokeW,
                color = accent,
                pointUp = false
            )
        }
        IssueType.HARMONY_CHORD_DRIFT -> {
            val cents = issue.deviationCents?.takeIf { it.isFinite() && abs(it) >= 5.0 }
            if (cents != null) {
                val pointUp = cents > 0.0
                val endY = if (pointUp) {
                    (center.y - arrowLen).coerceAtLeast(gridTopY + edgePad)
                } else {
                    (center.y + arrowLen).coerceAtMost(gridBottomY - edgePad)
                }
                drawVerticalVectorArrow(
                    center = center,
                    endY = endY,
                    headSize = arrowHead,
                    strokeWidth = strokeW,
                    color = accent,
                    pointUp = pointUp
                )
            }
        }
        IssueType.RHYTHM_EARLY_ONSET, IssueType.RHYTHM_RUSHING -> {
            drawHorizontalVectorArrow(
                center = center,
                endX = (center.x - arrowLen).coerceAtLeast(2.dp.toPx()),
                headSize = arrowHead,
                strokeWidth = strokeW,
                color = accent,
                pointRight = false
            )
        }
        IssueType.RHYTHM_LATE_ONSET, IssueType.RHYTHM_DRAGGING -> {
            drawHorizontalVectorArrow(
                center = center,
                endX = (center.x + arrowLen).coerceAtMost(size.width - 2.dp.toPx()),
                headSize = arrowHead,
                strokeWidth = strokeW,
                color = accent,
                pointRight = true
            )
        }
        IssueType.RHYTHM_ENSEMBLE_SPREAD -> {
            drawHorizontalVectorArrow(
                center = center,
                endX = (center.x - arrowLen * 0.8f).coerceAtLeast(2.dp.toPx()),
                headSize = arrowHead * 0.85f,
                strokeWidth = strokeW,
                color = accent,
                pointRight = false
            )
            drawHorizontalVectorArrow(
                center = center,
                endX = (center.x + arrowLen * 0.8f).coerceAtMost(size.width - 2.dp.toPx()),
                headSize = arrowHead * 0.85f,
                strokeWidth = strokeW,
                color = accent,
                pointRight = true
            )
        }
        else -> {
            // HARMONY_WRONG_TONE / HARMONY_MISSING_TONE: crisp dot callout without directional arrow
        }
    }

    if (issue.severity == IssueSeverity.CRITICAL) {
        drawCircle(color = accent, radius = dotRadius, center = center)
    } else {
        drawCircle(color = SwissColors.White, radius = dotRadius, center = center)
        drawCircle(
            color = accent,
            radius = dotRadius,
            center = center,
            style = Stroke(width = 1.6.dp.toPx())
        )
    }
}

private fun DrawScope.drawVerticalVectorArrow(
    center: Offset,
    endY: Float,
    headSize: Float,
    strokeWidth: Float,
    color: Color,
    pointUp: Boolean
) {
    // Guard against shaft inversion when marker sits near top/bottom pitch boundary
    val signedDelta = if (pointUp) center.y - endY else endY - center.y
    if (signedDelta < 3.dp.toPx()) return

    val safeHead = minOf(headSize, signedDelta * 0.65f)
    drawLine(
        color = color,
        start = center,
        end = Offset(center.x, endY),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Square
    )
    val dir = if (pointUp) 1f else -1f
    val head = Path().apply {
        moveTo(center.x - safeHead * 0.8f, endY + dir * safeHead)
        lineTo(center.x, endY)
        lineTo(center.x + safeHead * 0.8f, endY + dir * safeHead)
    }
    drawPath(
        path = head,
        color = color,
        style = Stroke(width = strokeWidth, cap = StrokeCap.Square, join = StrokeJoin.Miter)
    )
}

private fun DrawScope.drawHorizontalVectorArrow(
    center: Offset,
    endX: Float,
    headSize: Float,
    strokeWidth: Float,
    color: Color,
    pointRight: Boolean
) {
    // Guard against shaft inversion when marker sits near left/right horizontal boundary
    val signedDelta = if (pointRight) endX - center.x else center.x - endX
    if (signedDelta < 3.dp.toPx()) return

    val safeHead = minOf(headSize, signedDelta * 0.65f)
    drawLine(
        color = color,
        start = center,
        end = Offset(endX, center.y),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Square
    )
    val dir = if (pointRight) -1f else 1f
    val head = Path().apply {
        moveTo(endX + dir * safeHead, center.y - safeHead * 0.8f)
        lineTo(endX, center.y)
        lineTo(endX + dir * safeHead, center.y + safeHead * 0.8f)
    }
    drawPath(
        path = head,
        color = color,
        style = Stroke(width = strokeWidth, cap = StrokeCap.Square, join = StrokeJoin.Miter)
    )
}
