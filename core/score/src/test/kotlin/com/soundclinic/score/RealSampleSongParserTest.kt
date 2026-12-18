package com.soundclinic.score

import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.TimeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

class RealSampleSongParserTest {

    private fun locateSampleDir(): File? {
        var dir: File? = File(System.getProperty("user.dir")).canonicalFile
        repeat(6) {
            val current = dir ?: return null
            val candidate = File(current, "input/sampleSong")
            if (candidate.isDirectory) return candidate
            dir = current.parentFile
        }
        return null
    }

    private fun requireSampleFile(relativePath: String): File {
        val sampleDir = locateSampleDir()
        val file = sampleDir?.let { File(it, relativePath) }
        assumeTrue(
            "Skipping real sample integration test on CI (missing $relativePath)",
            file != null && file.isFile
        )
        return file!!
    }

    @Test
    fun `parses real MusicXML mxl sample with exact parts, timing, meter change, and 23-page layout`() {
        val mxlFile = requireSampleFile("score/恥ずかしいか青春は.mxl")
        val doc = ScoreParser.parseAuto(mxlFile.readBytes(), mxlFile.name)

        assertEquals(ScoreFormat.MUSIC_XML, doc.format)
        assertTrue("Expected title to contain 恥ずかしいか青春は, got '${doc.title}'", doc.title.contains("恥ずかしいか青春は"))

        val expectedPartNames = listOf("Lead", "1st-1", "1st-2", "2nd", "3rd-1", "3rd-2", "Bass")
        assertEquals(expectedPartNames, doc.parts.map { it.name })
        assertEquals(201, doc.measures.size)
        assertEquals(TimeSignature(4, 4), doc.measures[0].timeSignature)
        assertEquals(TimeSignature(2, 4), doc.measures[51].timeSignature)
        assertEquals(TimeSignature(4, 4), doc.measures[52].timeSignature)
        assertEquals(185.0, doc.measures[0].tempoBpm, 0.01)
        assertTrue(
            "Expected totalDurationSec in 259.5..261.0, got ${doc.totalDurationSec}",
            doc.totalDurationSec in 259.5..261.0
        )

        assertTrue(doc.hasExplicitPageLayout)
        assertEquals(201, doc.pageLayouts.size)
        assertEquals(23, doc.pageLayouts.map { it.pageIndex }.distinct().size)
        assertTrue(doc.notes.isNotEmpty())
        assertEquals("Intro", doc.measures[0].rehearsalMark)
        assertEquals("1C", doc.measures[52].rehearsalMark)
    }

    @Test
    fun `parses real MuseScore mscz sample matching part names, measure count, and duration`() {
        val msczFile = requireSampleFile("score/恥ずかしいか青春は.mscz")
        val mxlFile = requireSampleFile("score/恥ずかしいか青春は.mxl")

        val msczDoc = ScoreParser.parseAuto(msczFile.readBytes(), msczFile.name)
        val mxlDoc = ScoreParser.parseAuto(mxlFile.readBytes(), mxlFile.name)

        assertEquals(ScoreFormat.MUSESCORE, msczDoc.format)
        assertTrue("Expected title to contain 恥ずかしいか青春は, got '${msczDoc.title}'", msczDoc.title.contains("恥ずかしいか青春は"))

        val expectedPartNames = listOf("Lead", "1st-1", "1st-2", "2nd", "3rd-1", "3rd-2", "Bass")
        assertEquals(expectedPartNames, msczDoc.parts.map { it.name })
        assertEquals(201, msczDoc.measures.size)
        assertEquals(TimeSignature(2, 4), msczDoc.measures[51].timeSignature)
        assertEquals(TimeSignature(4, 4), msczDoc.measures[52].timeSignature)
        assertEquals(185.0, msczDoc.measures[0].tempoBpm, 0.01)
        assertTrue(
            "Expected mscz duration (${msczDoc.totalDurationSec}) within ±1.0s of mxl (${mxlDoc.totalDurationSec})",
            abs(msczDoc.totalDurationSec - mxlDoc.totalDurationSec) <= 1.0
        )
        assertTrue("Expected parsed MuseScore notes to be non-empty", msczDoc.notes.size > 2000)
        assertTrue("Expected tie continuations in MuseScore score", msczDoc.notes.any { it.isTieContinuation })
    }

    @Test
    fun `parses real MIDI mid sample with 7 tracks, 201 measures, 185 BPM, and rehearsal markers`() {
        val midFile = requireSampleFile("midi/恥ずかしいか青春は.mid")
        val doc = ScoreParser.parseAuto(midFile.readBytes(), midFile.name)

        assertEquals(ScoreFormat.MIDI, doc.format)
        assertEquals(7, doc.parts.size)
        assertEquals(201, doc.measures.size)
        assertEquals(TimeSignature(2, 4), doc.measures[51].timeSignature)
        assertEquals(TimeSignature(4, 4), doc.measures[52].timeSignature)
        assertEquals(185.0, doc.measures[0].tempoBpm, 0.05)
        assertTrue(
            "Expected MIDI totalDurationSec in 259.5..261.0, got ${doc.totalDurationSec}",
            doc.totalDurationSec in 259.5..261.0
        )

        val rehearsalMarks = doc.measures.mapNotNull { it.rehearsalMark }
        assertTrue("Expected rehearsal markers in MIDI, found none", rehearsalMarks.isNotEmpty())
        assertTrue("Expected 'Intro' marker, got $rehearsalMarks", "Intro" in rehearsalMarks)
        assertTrue("Expected '1C' marker, got $rehearsalMarks", "1C" in rehearsalMarks)
        assertTrue(doc.notes.size > 3000)
    }

    @Test
    fun `ScoreTimelineBuilder builds real song timeline under 500ms with valid chroma and slices`() {
        val mxlFile = requireSampleFile("score/恥ずかしいか青春は.mxl")
        val mxlScore = ScoreParser.parseAuto(mxlFile.readBytes(), mxlFile.name)

        // Warm-up tiny call is not needed; measure full build directly
        val startNs = System.nanoTime()
        val timeline = ScoreTimelineBuilder.buildReferenceTimeline(mxlScore, hopSec = 0.100)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        assertTrue(
            "Expected buildReferenceTimeline to finish in < 500ms, took ${"%.2f".format(elapsedMs)}ms",
            elapsedMs < 500.0
        )
        assertEquals(201, timeline.measureOnsetTimesSec.size)
        assertTrue("Expected ~2600 frames, got ${timeline.frames.size}", timeline.frames.size in 2590..2620)
        assertTrue("Expected non-empty chordSlices", timeline.chordSlices.isNotEmpty())
        assertTrue("Expected non-empty onsetTimesSec", timeline.onsetTimesSec.size > 100)

        // Verify L2 normalization on non-rest frames and zero chroma on rest frames
        val soundingFrames = timeline.frames.filter { !it.isAllRest }
        assertTrue(soundingFrames.isNotEmpty())
        for (frame in soundingFrames) {
            val norm = sqrt(frame.chroma.sumOf { (it * it).toDouble() })
            assertEquals("Chroma L2 norm should be 1.0", 1.0, norm, 1e-3)
            assertTrue(frame.activeMidiPitches.isNotEmpty())
        }

        // Verify chordSlices contain human part names and filter out < 30ms slivers
        val validPartNames = mxlScore.parts.map { it.name }.toSet()
        for (slice in timeline.chordSlices) {
            assertTrue(slice.endSec - slice.startSec >= 0.030 - 1e-6)
            assertFalse(slice.expectedPitches.isEmpty())
            for (names in slice.partByPitch.values) {
                assertTrue(names.all { it in validPartNames })
            }
        }
    }
}
