package com.soundclinic.model

/**
 * Metadata for an individual part/instrument within a score.
 */
data class ScorePart(
    val id: String,
    val name: String,
    val shortName: String,
    val clef: String = "G",
    val octaveShift: Int = 0,
    val midiChannel: Int = 0,
    val midiProgram: Int = 0,
    val isPercussion: Boolean = false
) {
    init {
        require(id.isNotBlank()) { "ScorePart.id must not be blank" }
        require(name.isNotBlank()) { "ScorePart.name must not be blank" }
        require(midiChannel in 0..15) { "ScorePart.midiChannel must be in 0..15, was $midiChannel" }
        require(midiProgram in 0..127) { "ScorePart.midiProgram must be in 0..127, was $midiProgram" }
    }
}

/**
 * Musical time signature with positive numerator and power-of-two denominator.
 */
data class TimeSignature(
    val numerator: Int,
    val denominator: Int
) {
    init {
        require(numerator > 0) { "TimeSignature.numerator must be > 0, was $numerator" }
        require(denominator > 0 && (denominator and (denominator - 1)) == 0) {
            "TimeSignature.denominator must be a positive power of 2, was $denominator"
        }
    }

    /** Quarter-note beats contained in a single measure. */
    val beatsPerMeasure: Double
        get() = numerator * 4.0 / denominator
}

/**
 * A single note event resolved onto score time in seconds.
 */
data class NoteEvent(
    val partId: String,
    val measureNumber: Int,
    val beatInMeasure: Double,
    val startSec: Double,
    val durationSec: Double,
    val midiPitch: Int,
    val isTieContinuation: Boolean = false,
    val lyric: String? = null,
    val isGrace: Boolean = false
) {
    init {
        require(partId.isNotBlank()) { "NoteEvent.partId must not be blank" }
        require(measureNumber >= 1) { "NoteEvent.measureNumber must be >= 1, was $measureNumber" }
        require(beatInMeasure.isFinite() && beatInMeasure >= 0.0) {
            "NoteEvent.beatInMeasure must be finite and >= 0.0, was $beatInMeasure"
        }
        require(startSec.isFinite() && startSec >= 0.0) {
            "NoteEvent.startSec must be finite and >= 0.0, was $startSec"
        }
        require(durationSec.isFinite() && durationSec >= 0.0) {
            "NoteEvent.durationSec must be finite and >= 0.0, was $durationSec"
        }
        require(midiPitch in 0..127) { "NoteEvent.midiPitch must be in 0..127, was $midiPitch" }
    }
}

/**
 * Timing, meter, tempo, key, and layout metadata for a single measure.
 */
data class MeasureInfo(
    val number: Int,
    val startSec: Double,
    val durationSec: Double,
    val timeSignature: TimeSignature,
    val tempoBpm: Double,
    val keyFifths: Int = 0,
    val rehearsalMark: String? = null,
    val pageIndex: Int = 0,
    val systemIndex: Int = 0,
    val widthTenths: Double? = null
) {
    init {
        require(number >= 1) { "MeasureInfo.number must be >= 1, was $number" }
        require(startSec.isFinite() && startSec >= 0.0) {
            "MeasureInfo.startSec must be finite and >= 0.0, was $startSec"
        }
        require(durationSec.isFinite() && durationSec > 0.0) {
            "MeasureInfo.durationSec must be finite and > 0.0, was $durationSec"
        }
        require(tempoBpm.isFinite() && tempoBpm > 0.0) {
            "MeasureInfo.tempoBpm must be finite and > 0.0, was $tempoBpm"
        }
        require(keyFifths in -7..7) { "MeasureInfo.keyFifths must be in -7..7, was $keyFifths" }
        require(pageIndex >= 0) { "MeasureInfo.pageIndex must be >= 0, was $pageIndex" }
        require(systemIndex >= 0) { "MeasureInfo.systemIndex must be >= 0, was $systemIndex" }
        if (widthTenths != null) {
            require(widthTenths.isFinite() && widthTenths > 0.0) {
                "MeasureInfo.widthTenths must be finite and > 0.0, was $widthTenths"
            }
        }
    }
}

/**
 * Normalized bounding box of a measure on a rendered score page (`0f..1f` coordinates).
 */
data class MeasureLayoutBox(
    val measureNumber: Int,
    val pageIndex: Int,
    val systemIndex: Int,
    val leftNorm: Float,
    val topNorm: Float,
    val rightNorm: Float,
    val bottomNorm: Float
) {
    init {
        require(measureNumber >= 1) { "MeasureLayoutBox.measureNumber must be >= 1, was $measureNumber" }
        require(pageIndex >= 0) { "MeasureLayoutBox.pageIndex must be >= 0, was $pageIndex" }
        require(systemIndex >= 0) { "MeasureLayoutBox.systemIndex must be >= 0, was $systemIndex" }
        require(leftNorm.isFinite() && leftNorm in 0f..1f) {
            "MeasureLayoutBox.leftNorm must be in 0f..1f, was $leftNorm"
        }
        require(rightNorm.isFinite() && rightNorm in 0f..1f) {
            "MeasureLayoutBox.rightNorm must be in 0f..1f, was $rightNorm"
        }
        require(topNorm.isFinite() && topNorm in 0f..1f) {
            "MeasureLayoutBox.topNorm must be in 0f..1f, was $topNorm"
        }
        require(bottomNorm.isFinite() && bottomNorm in 0f..1f) {
            "MeasureLayoutBox.bottomNorm must be in 0f..1f, was $bottomNorm"
        }
        require(leftNorm < rightNorm) {
            "MeasureLayoutBox.leftNorm ($leftNorm) must be < rightNorm ($rightNorm)"
        }
        require(topNorm < bottomNorm) {
            "MeasureLayoutBox.topNorm ($topNorm) must be < bottomNorm ($bottomNorm)"
        }
    }
}

/**
 * Parsed score document containing parts, measures, notes, and optional page layout boxes.
 */
data class ScoreDocument(
    val title: String,
    val composer: String = "",
    val format: ScoreFormat,
    val parts: List<ScorePart>,
    val measures: List<MeasureInfo>,
    val notes: List<NoteEvent>,
    val pageLayouts: List<MeasureLayoutBox> = emptyList(),
    val totalDurationSec: Double,
    val hasExplicitPageLayout: Boolean = false,
    val sourceFileName: String = ""
) {
    init {
        require(totalDurationSec.isFinite() && totalDurationSec >= 0.0) {
            "ScoreDocument.totalDurationSec must be finite and >= 0.0, was $totalDurationSec"
        }
    }
}
