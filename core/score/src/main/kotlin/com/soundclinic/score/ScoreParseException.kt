package com.soundclinic.score

/**
 * Thrown when a score file cannot be parsed due to an unsupported format,
 * malformed structure, truncated data, or security constraint violation.
 */
class ScoreParseException(
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)
