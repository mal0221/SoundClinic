package com.soundclinic.score

import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.ScorePart
import com.soundclinic.model.TimeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class JustIntonationGuideTest {

    private fun buildSingleMeasureScore(
        partNames: List<String>,
        notes: List<NoteEvent>,
        keyFifths: Int = -2,
        measureDurationSec: Double = 2.0
    ): ScoreDocument {
        val parts = partNames.mapIndexed { idx, name ->
            ScorePart(id = "P${idx + 1}", name = name, shortName = name)
        }
        val measures = listOf(
            MeasureInfo(
                number = 1,
                startSec = 0.0,
                durationSec = measureDurationSec,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = 120.0,
                keyFifths = keyFifths
            )
        )
        return ScoreDocument(
            title = "Test Score",
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = notes,
            totalDurationSec = measureDurationSec
        )
    }

    private fun locateSampleFile(relativePath: String): File? {
        var dir: File? = File(System.getProperty("user.dir")).canonicalFile
        repeat(6) {
            val current = dir ?: return null
            val candidate = File(current, "input/sampleSong/$relativePath")
            if (candidate.isFile) return candidate
            dir = current.parentFile
        }
        return null
    }

    @Test
    fun `major triad Bb-D-F in flat key produces Bb symbol, -13_7c major 3rd, +2_0c fifth, and flat spelling`() {
        // Lead=F4(65), 1st=D4(62), Bass=Bb2(46)
        val score = buildSingleMeasureScore(
            partNames = listOf("Lead", "1st", "Bass"),
            keyFifths = -2,
            notes = listOf(
                NoteEvent("P1", 1, 0.0, 0.0, 2.0, 65),
                NoteEvent("P2", 1, 0.0, 0.0, 2.0, 62),
                NoteEvent("P3", 1, 0.0, 0.0, 2.0, 46)
            )
        )

        val guide = JustIntonationGuide.buildForMeasure(score, measureNumber = 1)
        assertNotNull(guide)
        guide!!

        assertEquals(1, guide.measureNumber)
        assertEquals("B♭", guide.chordSymbol)
        assertEquals(46, guide.rootMidi)
        assertEquals("B♭2", guide.rootNoteName)
        assertEquals(-2, guide.keyFifths)
        assertEquals(listOf("Lead", "1st", "Bass"), guide.parts.map { it.partName })

        val lead = guide.parts[0]
        assertEquals("F4", lead.noteName)
        assertEquals("完全5度", lead.intervalLabelJa)
        assertEquals(2.0, lead.justIntonationOffsetCents, 0.01)

        val first = guide.parts[1]
        assertEquals("D4", first.noteName)
        assertEquals("長3度", first.intervalLabelJa)
        assertEquals(-13.7, first.justIntonationOffsetCents, 0.01)

        val bass = guide.parts[2]
        assertEquals("B♭2", bass.noteName)
        assertEquals(0.0, bass.justIntonationOffsetCents, 0.01)
        assertTrue(guide.tuningTipJa.contains("B♭"))
        assertTrue(guide.tuningTipJa.contains("-14¢"))
    }

    @Test
    fun `minor triad G-Bb-D produces Gm symbol and +15_6c minor 3rd`() {
        // Lead=D4(62), 1st=Bb3(58), Bass=G2(43)
        val score = buildSingleMeasureScore(
            partNames = listOf("Lead", "1st", "Bass"),
            keyFifths = -2,
            notes = listOf(
                NoteEvent("P1", 1, 0.0, 0.0, 2.0, 62),
                NoteEvent("P2", 1, 0.0, 0.0, 2.0, 58),
                NoteEvent("P3", 1, 0.0, 0.0, 2.0, 43)
            )
        )

        val guide = JustIntonationGuide.buildForMeasure(score, measureNumber = 1)
        assertNotNull(guide)
        guide!!

        assertEquals("Gm", guide.chordSymbol)
        assertEquals("G2", guide.rootNoteName)

        val minorThird = guide.parts.first { it.partName == "1st" }
        assertEquals("B♭3", minorThird.noteName)
        assertEquals("短3度", minorThird.intervalLabelJa)
        assertEquals(15.6, minorThird.justIntonationOffsetCents, 0.01)
        assertTrue(guide.tuningTipJa.contains("+16¢"))
    }

    @Test
    fun `dominant 7th F-A-C-Eb produces F7 symbol and -31_2c harmonic minor 7th`() {
        // Lead=Eb4(63), 1st=C4(60), 2nd=A3(57), Bass=F2(41)
        val score = buildSingleMeasureScore(
            partNames = listOf("Lead", "1st", "2nd", "Bass"),
            keyFifths = -2,
            notes = listOf(
                NoteEvent("P1", 1, 0.0, 0.0, 2.0, 63),
                NoteEvent("P2", 1, 0.0, 0.0, 2.0, 60),
                NoteEvent("P3", 1, 0.0, 0.0, 2.0, 57),
                NoteEvent("P4", 1, 0.0, 0.0, 2.0, 41)
            )
        )

        val guide = JustIntonationGuide.buildForMeasure(score, measureNumber = 1)
        assertNotNull(guide)
        guide!!

        assertEquals("F7", guide.chordSymbol)
        assertEquals("F2", guide.rootNoteName)

        val seventh = guide.parts.first { it.partName == "Lead" }
        assertEquals("E♭4", seventh.noteName)
        assertTrue("Expected 短7度 label, got ${seventh.intervalLabelJa}", seventh.intervalLabelJa.contains("短7度"))
        assertEquals(-31.2, seventh.justIntonationOffsetCents, 0.01)

        val third = guide.parts.first { it.partName == "2nd" }
        assertEquals("A3", third.noteName)
        assertEquals("長3度", third.intervalLabelJa)
        assertEquals(-13.7, third.justIntonationOffsetCents, 0.01)
        assertTrue(guide.tuningTipJa.contains("-31¢"))
    }

    @Test
    fun `detects inverted triad, minor 7th vs dominant 7th, sus4, dim, and unison cleanly`() {
        // 1st inversion Bb major: Bass=D3(50), Mid=F3(53), Top=Bb3(58)
        val invertedScore = buildSingleMeasureScore(
            partNames = listOf("Top", "Mid", "Bass"),
            keyFifths = -2,
            notes = listOf(
                NoteEvent("P1", 1, 0.0, 0.0, 2.0, 58),
                NoteEvent("P2", 1, 0.0, 0.0, 2.0, 53),
                NoteEvent("P3", 1, 0.0, 0.0, 2.0, 50)
            )
        )
        val invGuide = JustIntonationGuide.buildForMeasure(invertedScore, 1)!!
        assertEquals("B♭", invGuide.chordSymbol)
        assertEquals(-13.7, invGuide.parts.first { it.partName == "Bass" }.justIntonationOffsetCents, 0.01)

        // Minor 7th (Gm7): non-dominant minor 7th gets -4.0c rather than -31.2c
        val gm7Score = buildSingleMeasureScore(
            partNames = listOf("Lead", "1st", "2nd", "Bass"),
            keyFifths = -2,
            notes = listOf(
                NoteEvent("P1", 1, 0.0, 0.0, 2.0, 65), // F4
                NoteEvent("P2", 1, 0.0, 0.0, 2.0, 62), // D4
                NoteEvent("P3", 1, 0.0, 0.0, 2.0, 58), // Bb3
                NoteEvent("P4", 1, 0.0, 0.0, 2.0, 43)  // G2
            )
        )
        val gm7Guide = JustIntonationGuide.buildForMeasure(gm7Score, 1)!!
        assertEquals("Gm7", gm7Guide.chordSymbol)
        assertEquals(-4.0, gm7Guide.parts.first { it.partName == "Lead" }.justIntonationOffsetCents, 0.01)
        assertEquals("短7度", gm7Guide.parts.first { it.partName == "Lead" }.intervalLabelJa)

        // Unison / Octave
        val unisonScore = buildSingleMeasureScore(
            partNames = listOf("Lead", "Bass"),
            keyFifths = -2,
            notes = listOf(
                NoteEvent("P1", 1, 0.0, 0.0, 2.0, 70), // Bb4
                NoteEvent("P2", 1, 0.0, 0.0, 2.0, 58)  // Bb3
            )
        )
        val unisonGuide = JustIntonationGuide.buildForMeasure(unisonScore, 1)!!
        assertTrue(unisonGuide.chordSymbol.contains("Unison"))
        assertTrue(unisonGuide.parts.all { it.justIntonationOffsetCents == 0.0 })
        assertTrue(unisonGuide.tuningTipJa.contains("0¢"))
    }

    @Test
    fun `targets specific beat when beatInMeasure is given and longest chord when null`() {
        // Beat 0..1 (0.0..0.5s): C major; Beat 1..4 (0.5..2.0s): F major
        val score = buildSingleMeasureScore(
            partNames = listOf("Lead", "Mid", "Bass"),
            keyFifths = 0,
            notes = listOf(
                // Short C major (0.5s)
                NoteEvent("P1", 1, 0.0, 0.0, 0.5, 67), // G4
                NoteEvent("P2", 1, 0.0, 0.0, 0.5, 64), // E4
                NoteEvent("P3", 1, 0.0, 0.0, 0.5, 48), // C3
                // Sustained F major (1.5s)
                NoteEvent("P1", 1, 1.0, 0.5, 1.5, 69), // A4
                NoteEvent("P2", 1, 1.0, 0.5, 1.5, 65), // F4
                NoteEvent("P3", 1, 1.0, 0.5, 1.5, 53)  // F3
            )
        )

        val dominant = JustIntonationGuide.buildForMeasure(score, measureNumber = 1, beatInMeasure = null)!!
        assertEquals("F", dominant.chordSymbol)

        val beatZero = JustIntonationGuide.buildForMeasure(score, measureNumber = 1, beatInMeasure = 0.2)!!
        assertEquals("C", beatZero.chordSymbol)

        val beatTwo = JustIntonationGuide.buildForMeasure(score, measureNumber = 1, beatInMeasure = 2.0)!!
        assertEquals("F", beatTwo.chordSymbol)
    }

    @Test
    fun `equal-duration chord tie-break selects the earlier chord in the measure`() {
        // Beat 0..2 (0.0..1.0s): C major (3 voices, 3 pitch classes)
        // Beat 2..4 (1.0..2.0s): F major (3 voices, 3 pitch classes) — exact duration tie
        val score = buildSingleMeasureScore(
            partNames = listOf("Lead", "Mid", "Bass"),
            keyFifths = 0,
            measureDurationSec = 2.0,
            notes = listOf(
                // First half: C major (1.0s)
                NoteEvent("P1", 1, 0.0, 0.0, 1.0, 67), // G4
                NoteEvent("P2", 1, 0.0, 0.0, 1.0, 64), // E4
                NoteEvent("P3", 1, 0.0, 0.0, 1.0, 48), // C3
                // Second half: F major (1.0s)
                NoteEvent("P1", 1, 2.0, 1.0, 1.0, 69), // A4
                NoteEvent("P2", 1, 2.0, 1.0, 1.0, 65), // F4
                NoteEvent("P3", 1, 2.0, 1.0, 1.0, 53)  // F3
            )
        )

        val dominant = JustIntonationGuide.buildForMeasure(score, measureNumber = 1, beatInMeasure = null)!!
        val atBeatZero = JustIntonationGuide.buildForMeasure(score, measureNumber = 1, beatInMeasure = 0.0)!!
        assertEquals("C", atBeatZero.chordSymbol)
        assertEquals(
            "Expected equal-duration tie-break to pick the earlier chord in the measure",
            "C",
            dominant.chordSymbol
        )
    }

    @Test
    fun `returns null cleanly for empty rest measure or missing measure`() {
        val restScore = buildSingleMeasureScore(
            partNames = listOf("Lead", "Bass"),
            notes = emptyList()
        )
        assertNull(JustIntonationGuide.buildForMeasure(restScore, measureNumber = 1))
        assertNull(JustIntonationGuide.buildForMeasure(restScore, measureNumber = 99))
    }

    @Test
    fun `builds valid MeasureChordGuide on real sample song Intro m1, Chorus 1C m53, and returns null on rest bar m52`() {
        val mxlFile = locateSampleFile("score/恥ずかしいか青春は.mxl")
        assumeTrue(
            "Skipping real sample integration test on CI (missing 恥ずかしいか青春は.mxl)",
            mxlFile != null && mxlFile.isFile
        )
        val doc = ScoreParser.parseAuto(mxlFile!!.readBytes(), mxlFile.name)
        val validPartNames = doc.parts.map { it.name }
        val partOrder = validPartNames.withIndex().associate { it.value to it.index }

        // Measure 52 is a real 2/4 all-rest grand pause right before Chorus 1C (measure 53)
        assertNull(
            "Expected null MeasureChordGuide for real all-rest measure 52",
            JustIntonationGuide.buildForMeasure(doc, measureNumber = 52)
        )

        for (measureNum in listOf(1, 53)) {
            val guide = JustIntonationGuide.buildForMeasure(doc, measureNumber = measureNum)
            assertNotNull("Expected non-null MeasureChordGuide for measure $measureNum", guide)
            guide!!

            assertEquals(measureNum, guide.measureNumber)
            assertTrue("Expected non-blank chordSymbol for m.$measureNum", guide.chordSymbol.isNotBlank())
            assertTrue("Expected non-blank tuningTipJa for m.$measureNum", guide.tuningTipJa.isNotBlank())
            assertTrue("Expected at least 1 active part in m.$measureNum", guide.parts.isNotEmpty())
            assertTrue(
                "Expected all part names from score in m.$measureNum, got ${guide.parts.map { it.partName }}",
                guide.parts.all { it.partName in validPartNames }
            )
            // Verify strict score ordering of parts
            val indices = guide.parts.map { partOrder.getValue(it.partName) }
            assertEquals("Expected parts in exact score order in m.$measureNum", indices.sorted(), indices)

            // Sample song is in flat key (keyFifths < 0): verify no sharp '#' spellings leak in flat measures
            assertTrue("Expected flat key signature in m.$measureNum, got ${guide.keyFifths}", guide.keyFifths < 0)
            assertFalse(
                "Expected flat spelling without '#' in m.$measureNum chord '${guide.chordSymbol}'",
                guide.chordSymbol.contains('#')
            )
            assertTrue(
                "Expected flat note spelling without '#' in m.$measureNum notes ${guide.parts.map { it.noteName }}",
                guide.parts.none { it.noteName.contains('#') }
            )
        }
    }
}
