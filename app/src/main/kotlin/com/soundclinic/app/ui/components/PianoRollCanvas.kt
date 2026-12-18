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
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.soundclinic.app.ui.theme.tabular
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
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
 * Pure deterministic geometry, pitch-deviation classification, hit-testing, and auto-scroll
 * calculations for [PianoRollCanvas]. Kept free of Android framework types for JVM unit tests.
 */
object PianoRollGeometry {

    const val MIN_ZOOM = 0.75f
    const val MAX_ZOOM = 2.5f
    const val DEFAULT_MIN_MIDI = 48
    const val DEFAULT_MAX_MIDI = 72
    const val ABSOLUTE_MIN_MIDI = 21
    const val ABSOLUTE_MAX_MIDI = 108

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
        val spans = ArrayList<PianoRollMeasureSpan>(score.measures.size)
        for (measure in score.measures) {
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
     * Maps a score timestamp in seconds onto horizontal canvas X coordinate.
     * Returns `null` when [scoreSec] is non-finite or the layout has no measures.
     */
    fun scoreSecToX(layout: PianoRollLayout, scoreSec: Double): Float? {
        if (!scoreSec.isFinite() || layout.measureSpans.isEmpty()) return null
        val first = layout.measureSpans.first()
        if (scoreSec <= first.startSec) return first.startX

        for (span in layout.measureSpans) {
            val spanEndSec = span.startSec + span.durationSec
            if (scoreSec <= spanEndSec) {
                val frac = if (span.durationSec > 0.0) {
                    ((scoreSec - span.startSec) / span.durationSec).coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
                return span.startX + (span.width * frac.toFloat())
            }
        }
        return layout.measureSpans.last().endX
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
     * Maps a tap X coordinate onto the containing measure number, or `null` if outside spans.
     */
    fun hitTestMeasure(layout: PianoRollLayout, x: Float): Int? {
        if (!x.isFinite() || layout.measureSpans.isEmpty()) return null
        for (span in layout.measureSpans) {
            if (x >= span.startX && x <= span.endX) {
                return span.measureNumber
            }
        }
        return null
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

    val partsById = remember(score) { score.parts.associateBy { it.id } }
    val notesByMeasure = remember(score) { score.notes.groupBy { it.measureNumber } }
    val issueMeasureSet = remember(issues) { issues.map { it.measureNumber }.toSet() }
    val sortedContour = remember(contourPoints) {
        contourPoints.filter { it.scoreSec.isFinite() }.sortedBy { it.scoreSec }
    }

    // Gently bring selected measure into view when not playing
    LaunchedEffect(selectedMeasureNumber, zoomLevel) {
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
    LaunchedEffect(isPlaying, playheadScoreSec, zoomLevel) {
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
        // Fixed left piano-key rail (48.dp) synced vertically with the pitch grid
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
                // Top-left header cell aligned to measure header band
                Box(
                    modifier = Modifier
                        .width(railWidth)
                        .height(headerHeightDp)
                        .background(SwissColors.NeutralSurface),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "音高",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = SwissColors.InkSecondary,
                        maxLines = 1
                    )
                }
                Box(
                    modifier = Modifier
                        .width(railWidth)
                        .height(1.dp)
                        .background(SwissColors.Hairline)
                )

                // Semitone piano-key rows
                Canvas(
                    modifier = Modifier
                        .width(railWidth)
                        .height(pitchGridHeightDp)
                ) {
                    drawPianoKeyRail(
                        layout = layout,
                        textMeasurer = textMeasurer
                    )
                }

                // Bottom waveform rail label cell
                Box(
                    modifier = Modifier
                        .width(railWidth)
                        .height(1.dp)
                        .background(SwissColors.Hairline)
                )
                Box(
                    modifier = Modifier
                        .width(railWidth)
                        .height(waveformHeightDp)
                        .background(SwissColors.NeutralSurface),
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
        val transformModifier = if (onZoomChange != null) {
            Modifier.pointerInput(zoomLevel, onZoomChange) {
                detectTransformGestures { _, _, gestureZoom, _ ->
                    if (gestureZoom.isFinite() && abs(gestureZoom - 1f) > 0.01f) {
                        val next = (zoomLevel * gestureZoom).coerceIn(
                            PianoRollGeometry.MIN_ZOOM,
                            PianoRollGeometry.MAX_ZOOM
                        )
                        onZoomChange(next)
                    }
                }
            }
        } else {
            Modifier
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
                                onSelectIssue(hitIssue)
                            } else {
                                val hitMeasure = PianoRollGeometry.hitTestMeasure(layout, offset.x)
                                if (hitMeasure != null) {
                                    onSelectMeasure(hitMeasure)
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
                    score = score,
                    partsById = partsById,
                    notesByMeasure = notesByMeasure,
                    issues = issues,
                    issueMeasureSet = issueMeasureSet,
                    contourPoints = sortedContour,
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
    textMeasurer: TextMeasurer
) {
    val rowH = layout.semitoneRowHeightPx
    val hairline = 1.dp.toPx()
    val blackKeyFill = Color(0xFFEBEBF0)
    val cLabelStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 9.5.sp,
        color = SwissColors.Ink,
        fontFeatureSettings = "tnum"
    )
    val fLabelStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 8.5.sp,
        color = SwissColors.InkSecondary,
        fontFeatureSettings = "tnum"
    )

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

        if (PianoRollGeometry.shouldLabelPianoKey(midi)) {
            val label = MusicTheoryUtil.midiToNoteName(midi)
            val measured = textMeasurer.measure(label, if (isC) cLabelStyle else fLabelStyle)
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
    score: ScoreDocument,
    partsById: Map<String, com.soundclinic.model.ScorePart>,
    notesByMeasure: Map<Int, List<NoteEvent>>,
    issues: List<ClinicIssue>,
    issueMeasureSet: Set<Int>,
    contourPoints: List<PianoRollContourPoint>,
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

    // 3. Measure header band, measure barlines, beat sub-grid, and selection highlight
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

    val visibleSpans = layout.measureSpans.filter { span ->
        span.endX >= visibleLeftPx && span.startX <= visibleRightPx
    }

    for (span in visibleSpans) {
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

    // 4. Reference Score Note Bars (0.dp corners, neutral fill + hairline ink outline)
    val noteTagStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 8.sp,
        color = SwissColors.InkSecondary
    )
    val partTagMinWidthPx = 26.dp.toPx()
    val noteFillDefault = Color(0xFFEFEFF2)
    val noteFillSelectedPart = Color(0xFFE2E2E8)

    for (note in score.notes) {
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
            val shortName = partsById[note.partId]?.shortName?.trim()?.takeIf { it.isNotEmpty() }
            if (shortName != null) {
                val tagLayout = textMeasurer.measure(shortName, noteTagStyle)
                if (tagLayout.size.width + 4.dp.toPx() <= barWidth &&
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

    // 5. Real Recording Waveform Envelope Ribbon along lower band
    drawLine(
        color = SwissColors.Hairline,
        start = Offset(gridLeft, layout.waveformTopPx),
        end = Offset(clampedRight, layout.waveformTopPx),
        strokeWidth = hairline
    )
    if (layout.waveformBandHeightPx > 2f) {
        val waveMidY = layout.waveformTopPx + layout.waveformBandHeightPx * 0.5f
        val maxHalfAmp = (layout.waveformBandHeightPx * 0.42f).coerceAtLeast(1f)
        // Subtle center zero-line
        drawLine(
            color = subtleRule,
            start = Offset(gridLeft, waveMidY),
            end = Offset(clampedRight, waveMidY),
            strokeWidth = hairline * 0.8f
        )

        val barStroke = 2.dp.toPx()
        for (pt in contourPoints) {
            val x = PianoRollGeometry.scoreSecToX(layout, pt.scoreSec) ?: continue
            if (x < visibleLeftPx || x > visibleRightPx) continue
            val amp = (if (pt.rms.isFinite()) pt.rms else 0f).coerceIn(0f, 1f)
            if (amp <= 0.005f) continue
            val halfH = (amp * maxHalfAmp).coerceAtLeast(1.dp.toPx())
            val measureAtX = PianoRollGeometry.hitTestMeasure(layout, x)
            val hasIssueInMeasure = measureAtX != null && measureAtX in issueMeasureSet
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

    // 6. Recorded Pitch Trace & Deviation Connectors over reference notes
    val inkStrokePx = 1.8.dp.toPx()
    val redStrokePx = 2.2.dp.toPx()
    val connectorStrokePx = 0.9.dp.toPx()

    var prevPoint: PianoRollContourPoint? = null
    var prevX = 0f
    var prevY = 0f

    for (pt in contourPoints) {
        val domMidi = pt.dominantMidi
        if (domMidi == null || !domMidi.isFinite() || (pt.confidence.isFinite() && pt.confidence < 0.12f)) {
            prevPoint = null
            continue
        }
        val x = PianoRollGeometry.scoreSecToX(layout, pt.scoreSec)
        if (x == null || x < visibleLeftPx - 24f || x > visibleRightPx + 24f) {
            prevPoint = null
            continue
        }
        val y = PianoRollGeometry.midiToY(layout, domMidi)
        val expectedMidi = PianoRollGeometry.nearestExpectedMidi(pt, score.notes)
        val isDeviating = PianoRollGeometry.isPitchDeviating(pt, score.notes, toleranceCents = 20f)

        // Subtle deviation connector to expected note when pitch drifts beyond ±20¢
        if (isDeviating && expectedMidi != null) {
            val expectedY = PianoRollGeometry.midiToY(layout, expectedMidi.toFloat())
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
    when (issue.type) {
        IssueType.HARMONY_UNISON_SPREAD -> {
            drawVerticalVectorArrow(
                center = center,
                endY = (center.y - arrowLen).coerceAtLeast(gridTopY + 3.dp.toPx()),
                headSize = arrowHead,
                strokeWidth = strokeW,
                color = accent,
                pointUp = true
            )
            drawVerticalVectorArrow(
                center = center,
                endY = (center.y + arrowLen).coerceAtMost(gridBottomY - 3.dp.toPx()),
                headSize = arrowHead,
                strokeWidth = strokeW,
                color = accent,
                pointUp = false
            )
        }
        IssueType.HARMONY_SHARP -> {
            drawVerticalVectorArrow(
                center = center,
                endY = (center.y - arrowLen).coerceAtLeast(gridTopY + 3.dp.toPx()),
                headSize = arrowHead,
                strokeWidth = strokeW,
                color = accent,
                pointUp = true
            )
        }
        IssueType.HARMONY_FLAT -> {
            drawVerticalVectorArrow(
                center = center,
                endY = (center.y + arrowLen).coerceAtMost(gridBottomY - 3.dp.toPx()),
                headSize = arrowHead,
                strokeWidth = strokeW,
                color = accent,
                pointUp = false
            )
        }
        IssueType.HARMONY_CHORD_DRIFT -> {
            val cents = issue.deviationCents ?: 0.0
            val pointUp = cents > 0.0
            val endY = if (pointUp) {
                (center.y - arrowLen).coerceAtLeast(gridTopY + 3.dp.toPx())
            } else {
                (center.y + arrowLen).coerceAtMost(gridBottomY - 3.dp.toPx())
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
    drawLine(
        color = color,
        start = center,
        end = Offset(center.x, endY),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Square
    )
    val dir = if (pointUp) 1f else -1f
    val head = Path().apply {
        moveTo(center.x - headSize * 0.8f, endY + dir * headSize)
        lineTo(center.x, endY)
        lineTo(center.x + headSize * 0.8f, endY + dir * headSize)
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
    drawLine(
        color = color,
        start = center,
        end = Offset(endX, center.y),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Square
    )
    val dir = if (pointRight) -1f else 1f
    val head = Path().apply {
        moveTo(endX + dir * headSize, center.y - headSize * 0.8f)
        lineTo(endX, center.y)
        lineTo(endX + dir * headSize, center.y + headSize * 0.8f)
    }
    drawPath(
        path = head,
        color = color,
        style = Stroke(width = strokeWidth, cap = StrokeCap.Square, join = StrokeJoin.Miter)
    )
}
