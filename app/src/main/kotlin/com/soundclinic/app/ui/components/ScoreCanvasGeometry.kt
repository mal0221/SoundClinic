package com.soundclinic.app.ui.components

import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.ScoreDocument
import kotlin.math.abs

/**
 * Horizontal pixel span of a single measure on the interactive score canvas.
 */
data class MeasureSpan(
    val measureNumber: Int,
    val startX: Float,
    val width: Float,
    val beatsPerMeasure: Double,
    val startSec: Double,
    val durationSec: Double
) {
    val endX: Float
        get() = startX + width
}

/**
 * Vertical layout geometry of a single 5-line part staff.
 */
data class StaffBand(
    val partId: String,
    val partName: String,
    val shortName: String,
    val partIndex: Int,
    val topY: Float,
    val lineSpacing: Float,
    val clef: String,
    val octaveShift: Int
) {
    val bottomLineY: Float
        get() = topY + lineSpacing * 4f

    val centerY: Float
        get() = topY + lineSpacing * 2f
}

/**
 * Complete precomputed geometry for the interactive vector sheet music canvas.
 * Kept free of Android framework classes so it is deterministically unit-testable on the JVM.
 */
data class ScoreCanvasLayout(
    val headerHeight: Float,
    val staffHeight: Float,
    val staffGap: Float,
    val staffLineSpacing: Float,
    val measureSpans: List<MeasureSpan>,
    val staffBands: List<StaffBand>,
    val totalWidth: Float,
    val totalHeight: Float
) {
    private val spansByNumber: Map<Int, MeasureSpan> =
        measureSpans.associateBy { it.measureNumber }

    private val bandsByPartId: Map<String, StaffBand> =
        staffBands.associateBy { it.partId }

    fun spanForMeasure(measureNumber: Int): MeasureSpan? = spansByNumber[measureNumber]

    fun bandForPart(partId: String): StaffBand? = bandsByPartId[partId]
}

/**
 * Pure coordinate mapper and hit-testing engine for [InteractiveScoreCanvas].
 */
object ScoreCanvasGeometry {

    private val DIATONIC_IN_OCTAVE = intArrayOf(0, 0, 1, 1, 2, 3, 3, 4, 4, 5, 5, 6)
    private val IS_SHARP_PITCH_CLASS = booleanArrayOf(
        false, true, false, true, false, false, true, false, true, false, true, false
    )

    fun computeLayout(
        score: ScoreDocument,
        zoom: Float = 1f,
        baseBeatWidthPx: Float = 48f,
        headerHeightPx: Float = 56f,
        staffLineSpacingPx: Float = 9f,
        staffGapPx: Float = 44f,
        leftPaddingPx: Float = 16f,
        rightPaddingPx: Float = 36f,
        bottomPaddingPx: Float = 32f
    ): ScoreCanvasLayout {
        val safeZoom = if (zoom.isFinite()) zoom else 1f
        val clampedZoom = safeZoom.coerceIn(0.5f, 3.0f)
        val beatWidth = baseBeatWidthPx * clampedZoom
        val minMeasureWidth = 56f * clampedZoom

        var cursorX = leftPaddingPx
        val spans = ArrayList<MeasureSpan>(score.measures.size)
        for (measure in score.measures) {
            val beats = measure.timeSignature.beatsPerMeasure.coerceAtLeast(0.5)
            val width = (beats.toFloat() * beatWidth).coerceAtLeast(minMeasureWidth)
            spans.add(
                MeasureSpan(
                    measureNumber = measure.number,
                    startX = cursorX,
                    width = width,
                    beatsPerMeasure = beats,
                    startSec = measure.startSec,
                    durationSec = measure.durationSec
                )
            )
            cursorX += width
        }

        val staffHeight = staffLineSpacingPx * 4f
        val bands = ArrayList<StaffBand>(score.parts.size)
        var cursorY = headerHeightPx + 18f
        score.parts.forEachIndexed { index, part ->
            bands.add(
                StaffBand(
                    partId = part.id,
                    partName = part.name,
                    shortName = part.shortName.ifBlank { part.name.take(5) },
                    partIndex = index,
                    topY = cursorY,
                    lineSpacing = staffLineSpacingPx,
                    clef = part.clef,
                    octaveShift = part.octaveShift
                )
            )
            cursorY += staffHeight + staffGapPx
        }

        val totalWidth = (cursorX + rightPaddingPx).coerceAtLeast(240f)
        val totalHeight = if (bands.isEmpty()) {
            headerHeightPx + 120f
        } else {
            bands.last().bottomLineY + bottomPaddingPx + 24f
        }

        return ScoreCanvasLayout(
            headerHeight = headerHeightPx,
            staffHeight = staffHeight,
            staffGap = staffGapPx,
            staffLineSpacing = staffLineSpacingPx,
            measureSpans = spans,
            staffBands = bands,
            totalWidth = totalWidth,
            totalHeight = totalHeight
        )
    }

    /**
     * Maps a `(measureNumber, beatInMeasure)` coordinate to an X pixel position on the canvas.
     */
    fun measureX(
        layout: ScoreCanvasLayout,
        measureNumber: Int,
        beatInMeasure: Double = 0.0
    ): Float? {
        val span = layout.spanForMeasure(measureNumber) ?: return null
        val safeBeat = if (beatInMeasure.isFinite()) beatInMeasure else 0.0
        val fraction = if (span.beatsPerMeasure.isFinite() && span.beatsPerMeasure > 0.0) {
            (safeBeat / span.beatsPerMeasure).coerceIn(0.0, 0.999)
        } else {
            0.0
        }
        return span.startX + (span.width * fraction.toFloat())
    }

    /**
     * Maps a score timestamp in seconds to a horizontal playhead X pixel coordinate.
     */
    fun playheadX(layout: ScoreCanvasLayout, scoreSec: Double): Float? {
        if (layout.measureSpans.isEmpty() || !scoreSec.isFinite()) return null
        val first = layout.measureSpans.first()
        if (scoreSec <= first.startSec) return first.startX

        for (span in layout.measureSpans) {
            val endSec = span.startSec + span.durationSec
            if (scoreSec <= endSec) {
                val frac = if (span.durationSec.isFinite() && span.durationSec > 0.0) {
                    ((scoreSec - span.startSec) / span.durationSec).coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
                return span.startX + span.width * frac.toFloat()
            }
        }
        return layout.measureSpans.last().endX
    }

    /**
     * Converts a MIDI note number to its diatonic step index (`C4 = 28`).
     */
    fun midiToDiatonicStep(midiPitch: Int): Int {
        val clamped = midiPitch.coerceIn(0, 127)
        val octave = (clamped / 12) - 1
        return octave * 7 + DIATONIC_IN_OCTAVE[clamped % 12]
    }

    /** Returns true when the MIDI pitch corresponds to a black-key sharp/flat accidental. */
    fun isAccidentalPitch(midiPitch: Int): Boolean =
        IS_SHARP_PITCH_CLASS[midiPitch.coerceIn(0, 127) % 12]

    /**
     * Maps a MIDI pitch onto the vertical Y coordinate of [band], honoring clef and octave shift.
     * Higher pitches yield smaller Y values.
     */
    fun pitchToStaffY(midiPitch: Int, band: StaffBand): Float {
        val bottomLineDiatonic = bottomLineDiatonicStep(band.clef, band.octaveShift)
        val noteStep = midiToDiatonicStep(midiPitch)
        val deltaSteps = noteStep - bottomLineDiatonic
        return band.bottomLineY - (deltaSteps * (band.lineSpacing * 0.5f))
    }

    /**
     * Returns the diatonic step of the bottom (5th) line of a staff for a given clef & octave shift.
     */
    fun bottomLineDiatonicStep(clef: String, octaveShift: Int = 0): Int {
        val normalized = clef.trim().uppercase()
        val baseAndImplicitShift = when {
            normalized == "G8VB" -> 30 - 7 // E3 (vocal tenor treble clef)
            normalized == "G8VA" -> 30 + 7 // E5
            normalized.startsWith("F") -> 18 // G2 (bass clef)
            normalized.startsWith("C") -> 24 // F3 (alto clef)
            else -> 30 // E4 (standard treble clef)
        }
        val explicitShift = if (normalized == "G8VB" || normalized == "G8VA") {
            0
        } else {
            octaveShift * 7
        }
        return baseAndImplicitShift + explicitShift
    }

    /**
     * Returns the measure number hit by a horizontal tap at [x], or `null` if outside all measures.
     */
    fun hitTestMeasure(layout: ScoreCanvasLayout, x: Float): Int? {
        if (!x.isFinite()) return null
        val span = layout.measureSpans.firstOrNull { x >= it.startX && x <= it.endX }
        return span?.measureNumber
    }

    /**
     * Finds the closest [ClinicIssue] near tap `(x, y)` within [hitRadiusPx].
     * Prioritizes issues inside the tapped measure and prefers CRITICAL issues on ties.
     */
    fun hitTestIssue(
        layout: ScoreCanvasLayout,
        issues: List<ClinicIssue>,
        x: Float,
        y: Float,
        hitRadiusPx: Float = 32f
    ): ClinicIssue? {
        if (issues.isEmpty() || !x.isFinite() || !y.isFinite()) return null
        val tappedMeasure = hitTestMeasure(layout, x)

        var bestIssue: ClinicIssue? = null
        var bestScore = Float.MAX_VALUE

        for (issue in issues) {
            val issueX = measureX(layout, issue.measureNumber, issue.beatInMeasure) ?: continue
            val dx = abs(x - issueX)
            val sameMeasure = tappedMeasure == issue.measureNumber
            if (dx > hitRadiusPx && !sameMeasure) continue

            // Prefer exact horizontal proximity; gently favor attributed staff proximity if y is in staff area.
            val partBandY = issue.attributedParts.firstNotNullOfOrNull { partName ->
                layout.staffBands.firstOrNull {
                    it.partName.equals(partName, ignoreCase = true) ||
                        it.shortName.equals(partName, ignoreCase = true) ||
                        it.partId.equals(partName, ignoreCase = true)
                }?.centerY
            }
            val dyPenalty = if (partBandY != null && y >= layout.headerHeight) {
                abs(y - partBandY) * 0.15f
            } else {
                0f
            }
            val severityBias = if (issue.severity == IssueSeverity.CRITICAL) 0f else 2f
            val measureBias = if (sameMeasure) 0f else 12f
            val score = dx + dyPenalty + severityBias + measureBias

            if (score < bestScore) {
                bestScore = score
                bestIssue = issue
            }
        }
        return bestIssue
    }
}
