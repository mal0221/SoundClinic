package com.soundclinic.model

/** Supported score document formats. */
enum class ScoreFormat {
    MUSIC_XML,
    MUSESCORE,
    MIDI,
    PDF
}

/** High-level clinical issue categories. */
enum class IssueCategory {
    HARMONY,
    RHYTHM
}

/** Diagnostic severity levels for surfaced clinical issues. */
enum class IssueSeverity {
    WARNING,
    CRITICAL
}

/** Specific harmony and rhythm issue classifications. */
enum class IssueType {
    HARMONY_FLAT,
    HARMONY_SHARP,
    HARMONY_CHORD_DRIFT,
    HARMONY_WRONG_TONE,
    HARMONY_MISSING_TONE,
    HARMONY_UNISON_SPREAD,
    RHYTHM_RUSHING,
    RHYTHM_DRAGGING,
    RHYTHM_EARLY_ONSET,
    RHYTHM_LATE_ONSET,
    RHYTHM_ENSEMBLE_SPREAD
}

/** Confidence level for attributing an issue to one or more specific parts. */
enum class AttributionConfidence {
    HIGH,
    MEDIUM,
    LOW,
    ENSEMBLE
}

/** Ordered pipeline stages reported during an analysis run. */
enum class AnalysisStage {
    SCORE_PARSING,
    AUDIO_DECODING,
    FEATURE_EXTRACTION,
    TIME_ALIGNMENT,
    DIAGNOSIS
}

/** Mode of analysis depending on the available score inputs. */
enum class AnalysisMode {
    SCORE_GUIDED,
    AUDIO_ONLY_WITH_PDF,
    AUDIO_ONLY
}

/** Diagnostic sensitivity preset controlling harmony, rhythm, tempo drift, and spread thresholds. */
enum class AnalysisSensitivity {
    STRICT,
    STANDARD,
    REHEARSAL
}
