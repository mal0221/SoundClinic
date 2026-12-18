package com.soundclinic.app.audio

import com.soundclinic.model.ScoreFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFormatRegistryTest {

    @Test
    fun acceptsAllSupportedAudioExtensionsCaseInsensitively() {
        val extensions = listOf(
            "wav", "m4a", "mp3", "aac", "flac", "ogg", "opus", "3gp", "amr", "webm", "mp4"
        )
        for (ext in extensions) {
            assertTrue("Expected .$ext to be supported", AudioFormatRegistry.isSupportedAudioFile("take.$ext"))
            assertTrue(
                "Expected .${ext.uppercase()} to be supported",
                AudioFormatRegistry.isSupportedAudioFile("folder/TAKE.${ext.uppercase()}")
            )
            assertNotNull("Expected MIME type for .$ext", AudioFormatRegistry.mimeTypeForExtension(ext))
            assertNotNull(
                "Expected MIME type for filename take.$ext",
                AudioFormatRegistry.mimeTypeForFileName("take.$ext")
            )
        }
        assertTrue(AudioFormatRegistry.isWavFile("rehearsal.WAV"))
        assertFalse(AudioFormatRegistry.isWavFile("rehearsal.m4a"))
    }

    @Test
    fun acceptsAllSupportedScoreExtensionsAndDetectsFormat() {
        val expectedMappings = mapOf(
            "chorale.mxl" to ScoreFormat.MUSIC_XML,
            "chorale.XML" to ScoreFormat.MUSIC_XML,
            "chorale.musicxml" to ScoreFormat.MUSIC_XML,
            "band_score.mscz" to ScoreFormat.MUSESCORE,
            "band_score.MSCX" to ScoreFormat.MUSESCORE,
            "guide.mid" to ScoreFormat.MIDI,
            "guide.MIDI" to ScoreFormat.MIDI,
            "part_score.pdf" to ScoreFormat.PDF,
            "C:\\scores\\part_score.PDF" to ScoreFormat.PDF
        )

        for ((fileName, expectedFormat) in expectedMappings) {
            assertTrue("Expected $fileName to be supported score", AudioFormatRegistry.isSupportedScoreFile(fileName))
            assertEquals(
                "Unexpected ScoreFormat for $fileName",
                expectedFormat,
                AudioFormatRegistry.detectScoreFormat(fileName)
            )
            assertNotNull("Expected MIME type for $fileName", AudioFormatRegistry.mimeTypeForFileName(fileName))
        }
    }

    @Test
    fun handlesNfdUnicodeJapaneseFilenamesSafely() {
        val nfdAudio = "260905恥す\u3099かしいか青春は.m4a"
        assertTrue(AudioFormatRegistry.isSupportedAudioFile(nfdAudio))
        assertFalse(AudioFormatRegistry.isSupportedScoreFile(nfdAudio))
        assertEquals("m4a", AudioFormatRegistry.extractExtension(nfdAudio))
        assertEquals("audio/mp4", AudioFormatRegistry.mimeTypeForFileName(nfdAudio))

        val nfdScore = "課題曲か\u3099いよう_混声四部.MXL"
        assertTrue(AudioFormatRegistry.isSupportedScoreFile(nfdScore))
        assertFalse(AudioFormatRegistry.isSupportedAudioFile(nfdScore))
        assertEquals(ScoreFormat.MUSIC_XML, AudioFormatRegistry.detectScoreFormat(nfdScore))

        val nfdPdf = "合唱部_練習か\u3099くふ.pdf"
        assertTrue(AudioFormatRegistry.isSupportedScoreFile(nfdPdf))
        assertEquals(ScoreFormat.PDF, AudioFormatRegistry.detectScoreFormat(nfdPdf))
    }

    @Test
    fun rejectsUnsupportedAndMalformedFilenames() {
        val invalid = listOf(
            "",
            "   ",
            "noextension",
            ".wav",
            ".pdf",
            "trailing.",
            "notes.txt",
            "photo.jpg",
            "diagram.png",
            "archive.zip",
            "document.docx",
            "folder.wav/readme.txt"
        )

        for (name in invalid) {
            assertFalse("Audio should reject '$name'", AudioFormatRegistry.isSupportedAudioFile(name))
            assertFalse("Score should reject '$name'", AudioFormatRegistry.isSupportedScoreFile(name))
            assertNull("ScoreFormat should be null for '$name'", AudioFormatRegistry.detectScoreFormat(name))
        }
    }
}
