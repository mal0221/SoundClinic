package com.soundclinic.score

import com.soundclinic.model.ScoreFormat
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoreModuleTest {
    @Test
    fun `ScoreModule exposes supported score formats`() {
        assertTrue(ScoreFormat.MUSIC_XML in ScoreModule.supportedFormats)
        assertTrue(ScoreFormat.MUSESCORE in ScoreModule.supportedFormats)
        assertTrue(ScoreFormat.MIDI in ScoreModule.supportedFormats)
        assertTrue(ScoreFormat.PDF in ScoreModule.supportedFormats)
    }
}
