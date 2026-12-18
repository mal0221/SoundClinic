package com.soundclinic.score

import com.soundclinic.model.ScoreFormat

/** Placeholder entry point for `:core:score` module (parsers implemented in PR-2). */
object ScoreModule {
    val supportedFormats: Set<ScoreFormat> = ScoreFormat.entries.toSet()
}
