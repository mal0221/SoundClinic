package com.soundclinic.model

/**
 * Single frame of a score-derived reference chroma and active pitch timeline.
 */
data class ScoreTimelineFrame(
    val timeSec: Double,
    val measureNumber: Int,
    val beatInMeasure: Double,
    val chroma: FloatArray,
    val activeMidiPitches: IntArray,
    val isAllRest: Boolean
) {
    init {
        require(timeSec.isFinite() && timeSec >= 0.0) {
            "ScoreTimelineFrame.timeSec must be finite and >= 0.0, was $timeSec"
        }
        require(measureNumber >= 1) {
            "ScoreTimelineFrame.measureNumber must be >= 1, was $measureNumber"
        }
        require(beatInMeasure.isFinite() && beatInMeasure >= 0.0) {
            "ScoreTimelineFrame.beatInMeasure must be finite and >= 0.0, was $beatInMeasure"
        }
        require(chroma.size == 12) {
            "ScoreTimelineFrame.chroma must have length 12, was ${chroma.size}"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ScoreTimelineFrame) return false
        return timeSec == other.timeSec &&
            measureNumber == other.measureNumber &&
            beatInMeasure == other.beatInMeasure &&
            chroma.contentEquals(other.chroma) &&
            activeMidiPitches.contentEquals(other.activeMidiPitches) &&
            isAllRest == other.isAllRest
    }

    override fun hashCode(): Int {
        var result = timeSec.hashCode()
        result = 31 * result + measureNumber
        result = 31 * result + beatInMeasure.hashCode()
        result = 31 * result + chroma.contentHashCode()
        result = 31 * result + activeMidiPitches.contentHashCode()
        result = 31 * result + isAllRest.hashCode()
        return result
    }
}

/**
 * Contiguous slice of constant expected harmony in a score.
 */
data class ChordSlice(
    val startSec: Double,
    val endSec: Double,
    val measureNumber: Int,
    val beatInMeasure: Double,
    val expectedPitches: IntArray,
    val partByPitch: Map<Int, List<String>>
) {
    init {
        require(startSec.isFinite() && startSec >= 0.0) {
            "ChordSlice.startSec must be finite and >= 0.0, was $startSec"
        }
        require(endSec.isFinite() && endSec >= startSec) {
            "ChordSlice.endSec ($endSec) must be finite and >= startSec ($startSec)"
        }
        require(measureNumber >= 1) {
            "ChordSlice.measureNumber must be >= 1, was $measureNumber"
        }
        require(beatInMeasure.isFinite() && beatInMeasure >= 0.0) {
            "ChordSlice.beatInMeasure must be finite and >= 0.0, was $beatInMeasure"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChordSlice) return false
        return startSec == other.startSec &&
            endSec == other.endSec &&
            measureNumber == other.measureNumber &&
            beatInMeasure == other.beatInMeasure &&
            expectedPitches.contentEquals(other.expectedPitches) &&
            partByPitch == other.partByPitch
    }

    override fun hashCode(): Int {
        var result = startSec.hashCode()
        result = 31 * result + endSec.hashCode()
        result = 31 * result + measureNumber
        result = 31 * result + beatInMeasure.hashCode()
        result = 31 * result + expectedPitches.contentHashCode()
        result = 31 * result + partByPitch.hashCode()
        return result
    }
}

/**
 * Precomputed reference timeline derived from a [ScoreDocument] for DSP alignment and diagnosis.
 */
data class ScoreReferenceTimeline(
    val hopSec: Double,
    val frames: List<ScoreTimelineFrame>,
    val chordSlices: List<ChordSlice>,
    val onsetTimesSec: DoubleArray,
    val measureOnsetTimesSec: Map<Int, Double>
) {
    init {
        require(hopSec.isFinite() && hopSec > 0.0) {
            "ScoreReferenceTimeline.hopSec must be finite and > 0.0, was $hopSec"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ScoreReferenceTimeline) return false
        return hopSec == other.hopSec &&
            frames == other.frames &&
            chordSlices == other.chordSlices &&
            onsetTimesSec.contentEquals(other.onsetTimesSec) &&
            measureOnsetTimesSec == other.measureOnsetTimesSec
    }

    override fun hashCode(): Int {
        var result = hopSec.hashCode()
        result = 31 * result + frames.hashCode()
        result = 31 * result + chordSlices.hashCode()
        result = 31 * result + onsetTimesSec.contentHashCode()
        result = 31 * result + measureOnsetTimesSec.hashCode()
        return result
    }
}

/**
 * Decoded mono floating-point PCM audio buffer.
 */
data class AudioBuffer(
    val samples: FloatArray,
    val sampleRate: Int,
    val sourceFileName: String = ""
) {
    init {
        require(sampleRate > 0) { "AudioBuffer.sampleRate must be > 0, was $sampleRate" }
    }

    /** Total audio duration in seconds. */
    val durationSec: Double
        get() = samples.size.toDouble() / sampleRate

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioBuffer) return false
        return samples.contentEquals(other.samples) &&
            sampleRate == other.sampleRate &&
            sourceFileName == other.sourceFileName
    }

    override fun hashCode(): Int {
        var result = samples.contentHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + sourceFileName.hashCode()
        return result
    }
}

/**
 * Mapping between a score timestamp and the aligned performance audio timestamp.
 */
data class BeatAlignmentPoint(
    val scoreSec: Double,
    val audioSec: Double,
    val measureNumber: Int,
    val beatInMeasure: Double,
    val localBpm: Double,
    val similarity: Float
) {
    init {
        require(scoreSec.isFinite() && scoreSec >= 0.0) {
            "BeatAlignmentPoint.scoreSec must be finite and >= 0.0, was $scoreSec"
        }
        require(audioSec.isFinite() && audioSec >= 0.0) {
            "BeatAlignmentPoint.audioSec must be finite and >= 0.0, was $audioSec"
        }
        require(measureNumber >= 1) {
            "BeatAlignmentPoint.measureNumber must be >= 1, was $measureNumber"
        }
        require(beatInMeasure.isFinite() && beatInMeasure >= 0.0) {
            "BeatAlignmentPoint.beatInMeasure must be finite and >= 0.0, was $beatInMeasure"
        }
        require(localBpm.isFinite() && localBpm > 0.0) {
            "BeatAlignmentPoint.localBpm must be finite and > 0.0, was $localBpm"
        }
        require(similarity.isFinite()) {
            "BeatAlignmentPoint.similarity must be finite, was $similarity"
        }
    }
}
