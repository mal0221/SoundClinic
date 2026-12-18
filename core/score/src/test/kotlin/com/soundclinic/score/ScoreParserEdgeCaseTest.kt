package com.soundclinic.score

import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.TimeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.Normalizer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException

class ScoreParserEdgeCaseTest {

    private fun expectParseFailure(block: () -> Unit) {
        try {
            block()
            fail("Expected ScoreParseException to be thrown")
        } catch (_: ScoreParseException) {
            // expected
        }
    }

    @Test
    fun `rejects empty bytes, corrupt bytes, and unsupported extensions`() {
        expectParseFailure { ScoreParser.parseAuto(ByteArray(0), "empty.mxl") }
        expectParseFailure { ScoreParser.parseAuto("not a score".toByteArray(), "song.pdf") }
        expectParseFailure { ScoreParser.parseMusicXml("garbage bytes".toByteArray(), "corrupt.xml") }
        expectParseFailure { ScoreParser.parseMuseScore("garbage bytes".toByteArray(), "corrupt.mscx") }
        expectParseFailure { ScoreParser.parseMidi("NOT_MIDI_HEADER".toByteArray(), "corrupt.mid") }
    }

    @Test
    fun `rejects truncated MIDI files cleanly`() {
        // Valid MThd header claiming 1 track, followed by truncated MTrk
        val truncated = byteArrayOf(
            'M'.code.toByte(), 'T'.code.toByte(), 'h'.code.toByte(), 'd'.code.toByte(),
            0, 0, 0, 6,
            0, 1, 0, 1, 0x01, 0xE0.toByte(),
            'M'.code.toByte(), 'T'.code.toByte(), 'r'.code.toByte(), 'k'.code.toByte(),
            0, 0, 0, 50, // declares 50 bytes, provides only 3
            0, 0x90.toByte(), 60
        )
        expectParseFailure { ScoreParser.parseMidi(truncated, "truncated.mid") }
    }

    @Test
    fun `blocks XXE entity declaration attacks in MusicXML and MuseScore XML`() {
        val xxeXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE score-partwise [
              <!ENTITY xxe SYSTEM "file:///etc/passwd">
            ]>
            <score-partwise version="4.0">
              <work><work-title>&xxe;</work-title></work>
              <part-list><score-part id="P1"><part-name>Lead</part-name></score-part></part-list>
              <part id="P1"><measure number="1"><attributes><divisions>1</divisions></attributes></measure></part>
            </score-partwise>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        expectParseFailure { ScoreParser.parseMusicXml(xxeXml, "xxe.xml") }
    }

    @Test
    fun `blocks zip bomb entries exceeding 32MB uncompressed limit`() {
        // Compress 33MB of zeros into a tiny ~33KB ZIP entry
        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("score.xml"))
                val chunk = ByteArray(1024 * 1024) { ' '.code.toByte() }
                repeat(33) { zos.write(chunk) }
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        assertTrue("Sanity: compressed zip bomb should be small", zipBytes.size < 200_000)
        expectParseFailure { ScoreParser.parseMusicXml(zipBytes, "bomb.mxl") }
    }

    @Test
    fun `blocks path traversal entries in ZIP archives`() {
        val evilZip = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("../evil.xml"))
                zos.write("<score-partwise/>".toByteArray())
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        expectParseFailure { ScoreParser.parseMusicXml(evilZip, "traversal.mxl") }
    }

    @Test
    fun `parses plain MusicXML with NFD Japanese filename, ties, chords, grace notes, backup, and tempo change`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE score-partwise PUBLIC "-//Recordare//DTD MusicXML 4.0 Partwise//EN" "http://www.musicxml.org/dtds/partwise.dtd">
            <score-partwise version="4.0">
              <work><work-title>無題のスコア</work-title></work>
              <part-list>
                <score-part id="P1">
                  <part-name>Soprano</part-name>
                  <part-abbreviation>S.</part-abbreviation>
                  <midi-instrument id="P1-I1"><midi-channel>1</midi-channel><midi-program>53</midi-program></midi-instrument>
                </score-part>
              </part-list>
              <part id="P1">
                <measure number="1">
                  <attributes>
                    <divisions>2</divisions>
                    <key><fifths>1</fifths></key>
                    <time><beats>4</beats><beat-type>4</beat-type></time>
                    <clef><sign>G</sign><line>2</line><clef-octave-change>-1</clef-octave-change></clef>
                  </attributes>
                  <direction><sound tempo="120"/></direction>
                  <note><grace/><pitch><step>B</step><octave>3</octave></pitch></note>
                  <note>
                    <pitch><step>C</step><octave>4</octave></pitch>
                    <duration>4</duration>
                    <tie type="start"/>
                    <lyric><text>Ah</text></lyric>
                  </note>
                  <note>
                    <chord/>
                    <pitch><step>E</step><octave>4</octave></pitch>
                    <duration>4</duration>
                  </note>
                  <note>
                    <pitch><step>C</step><octave>4</octave></pitch>
                    <duration>4</duration>
                    <tie type="stop"/>
                  </note>
                  <backup><duration>8</duration></backup>
                  <forward><duration>4</duration></forward>
                  <note>
                    <pitch><step>G</step><octave>4</octave></pitch>
                    <duration>4</duration>
                  </note>
                </measure>
                <measure number="2">
                  <attributes><time><beats>3</beats><beat-type>4</beat-type></time></attributes>
                  <direction><sound tempo="60"/></direction>
                  <note>
                    <pitch><step>F</step><alter>1</alter><octave>4</octave></pitch>
                    <duration>6</duration>
                  </note>
                </measure>
              </part>
            </score-partwise>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val nfdName = Normalizer.normalize("恥ずかしいか青春は.XML", Normalizer.Form.NFD)
        val doc = ScoreParser.parseAuto(xml, nfdName)

        assertEquals(ScoreFormat.MUSIC_XML, doc.format)
        assertEquals("恥ずかしいか青春は", doc.title)
        assertEquals("恥ずかしいか青春は.XML", doc.sourceFileName)
        assertEquals(1, doc.parts.size)
        assertEquals(-1, doc.parts[0].octaveShift)
        assertEquals(0, doc.parts[0].midiChannel)
        assertEquals(52, doc.parts[0].midiProgram)
        assertEquals(2, doc.measures.size)
        assertEquals(2.0, doc.measures[0].durationSec, 1e-6) // 4 beats at 120 BPM = 2s
        assertEquals(3.0, doc.measures[1].durationSec, 1e-6) // 3 beats at 60 BPM = 3s
        assertEquals(5.0, doc.totalDurationSec, 1e-6)

        val grace = doc.notes.first { it.isGrace }
        assertEquals(59, grace.midiPitch)
        assertEquals(0.0, grace.durationSec, 1e-9)

        // Chord E4 shares startSec=0.0 with C4
        val c4Start = doc.notes.first { it.midiPitch == 60 && !it.isTieContinuation }
        val e4Chord = doc.notes.first { it.midiPitch == 64 }
        assertEquals(0.0, c4Start.startSec, 1e-6)
        assertEquals(0.0, e4Chord.startSec, 1e-6)
        assertEquals("Ah", c4Start.lyric)

        // Tied C4 continuation starts at 1.0s
        val c4Tie = doc.notes.first { it.midiPitch == 60 && it.isTieContinuation }
        assertEquals(1.0, c4Tie.startSec, 1e-6)
        assertTrue(c4Tie.isTieContinuation)

        // Backup + forward places G4 at beat 2 (1.0s)
        val g4 = doc.notes.first { it.midiPitch == 67 }
        assertEquals(1.0, g4.startSec, 1e-6)

        // Measure 2 F#4 starts at 2.0s and lasts 3.0s
        val fs4 = doc.notes.first { it.midiPitch == 66 }
        assertEquals(2.0, fs4.startSec, 1e-6)
        assertEquals(3.0, fs4.durationSec, 1e-6)
        assertEquals(TimeSignature(3, 4), doc.measures[1].timeSignature)
    }

    @Test
    fun `parses plain MuseScore mscx with tuplets, dotted notes, and ties`() {
        val mscx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <museScore version="4.70">
              <Score>
                <metaTag name="workTitle">Tuplet Test</metaTag>
                <Part id="1">
                  <Staff/>
                  <trackName>Electric Piano</trackName>
                  <Instrument>
                    <longName>Lead Vocal</longName>
                    <shortName>Lead</shortName>
                    <Channel><program value="52"/></Channel>
                  </Instrument>
                </Part>
                <Staff id="1">
                  <Measure>
                    <voice>
                      <TimeSig><sigN>4</sigN><sigD>4</sigD></TimeSig>
                      <Tempo><tempo>2.0</tempo></Tempo>
                      <Tuplet><normalNotes>2</normalNotes><actualNotes>3</actualNotes></Tuplet>
                      <Chord><durationType>eighth</durationType><Note><pitch>60</pitch></Note></Chord>
                      <Chord><durationType>eighth</durationType><Note><pitch>62</pitch></Note></Chord>
                      <Chord><durationType>eighth</durationType><Note><pitch>64</pitch></Note></Chord>
                      <endTuplet/>
                      <Chord>
                        <dots>1</dots>
                        <durationType>half</durationType>
                        <Note>
                          <Spanner type="Tie"><Tie/><next><location><measures>1</measures></location></next></Spanner>
                          <pitch>67</pitch>
                        </Note>
                      </Chord>
                    </voice>
                  </Measure>
                  <Measure>
                    <voice>
                      <Chord>
                        <durationType>whole</durationType>
                        <Note>
                          <Spanner type="Tie"><prev><location><measures>-1</measures></location></prev></Spanner>
                          <pitch>67</pitch>
                        </Note>
                      </Chord>
                    </voice>
                  </Measure>
                </Staff>
              </Score>
            </museScore>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val doc = ScoreParser.parseAuto(mscx, "tuplet.mscx")
        assertEquals(ScoreFormat.MUSESCORE, doc.format)
        assertEquals("Lead Vocal", doc.parts[0].name) // Prefer Instrument/longName over trackName!
        assertEquals(120.0, doc.measures[0].tempoBpm, 1e-6)
        assertEquals(4.0, doc.totalDurationSec, 1e-6)

        // Triplet eighths at 120 BPM = 1/3 beat = 1/6 sec each
        val tripletNotes = doc.notes.take(3)
        assertEquals(0.0, tripletNotes[0].startSec, 1e-4)
        assertEquals(1.0 / 6.0, tripletNotes[0].durationSec, 1e-4)
        assertEquals(1.0 / 6.0, tripletNotes[1].startSec, 1e-4)
        assertEquals(2.0 / 6.0, tripletNotes[2].startSec, 1e-4)

        // Dotted half starts at beat 1 (0.5s) and lasts 3 beats (1.5s)
        val g4First = doc.notes[3]
        assertEquals(0.5, g4First.startSec, 1e-4)
        assertEquals(1.5, g4First.durationSec, 1e-4)
        assertFalse(g4First.isTieContinuation)

        // Tied whole note in measure 2
        val g4Tied = doc.notes[4]
        assertEquals(2.0, g4Tied.startSec, 1e-4)
        assertEquals(2.0, g4Tied.durationSec, 1e-4)
        assertTrue(g4Tied.isTieContinuation)
    }

    @Test
    fun `parses Format 0 multi-channel MIDI including percussion channel 9 and running status`() {
        val track = ByteArrayOutputStream().apply {
            // Set tempo = 120 BPM (500000 = 0x07A120)
            write(byteArrayOf(0x00, 0xFF.toByte(), 0x51, 0x03, 0x07, 0xA1.toByte(), 0x20))
            // Marker "A"
            write(byteArrayOf(0x00, 0xFF.toByte(), 0x06, 0x01, 'A'.code.toByte()))
            // Channel 0 NoteOn C4 at tick 0, NoteOn E4 via running status at tick 0
            write(byteArrayOf(0x00, 0x90.toByte(), 60, 100))
            write(byteArrayOf(0x00, 64, 100)) // running status 0x90
            // Channel 9 percussion hit at tick 0
            write(byteArrayOf(0x00, 0x99.toByte(), 36, 110))
            // NoteOff all at tick 480 (VLQ 0x83 0x60)
            write(byteArrayOf(0x83.toByte(), 0x60, 0x80.toByte(), 60, 0))
            write(byteArrayOf(0x00, 64, 0)) // running status 0x80
            write(byteArrayOf(0x00, 0x89.toByte(), 36, 0))
            // End of track
            write(byteArrayOf(0x00, 0xFF.toByte(), 0x2F, 0x00))
        }.toByteArray()

        val midi = ByteArrayOutputStream().apply {
            write("MThd".toByteArray())
            write(byteArrayOf(0, 0, 0, 6, 0, 0, 0, 1, 0x01, 0xE0.toByte())) // Format 0, 1 track, 480 TPQ
            write("MTrk".toByteArray())
            write(
                byteArrayOf(
                    ((track.size ushr 24) and 0xFF).toByte(),
                    ((track.size ushr 16) and 0xFF).toByte(),
                    ((track.size ushr 8) and 0xFF).toByte(),
                    (track.size and 0xFF).toByte()
                )
            )
            write(track)
        }.toByteArray()

        val doc = ScoreParser.parseAuto(midi, "format0.MIDI")
        assertEquals(ScoreFormat.MIDI, doc.format)
        assertEquals(2, doc.parts.size)
        assertFalse(doc.parts[0].isPercussion)
        assertTrue(doc.parts[1].isPercussion)
        assertEquals(9, doc.parts[1].midiChannel)
        assertEquals("A", doc.measures[0].rehearsalMark)
        assertEquals(3, doc.notes.size)
        assertEquals(0.5, doc.notes[0].durationSec, 1e-4)
    }

    @Test
    fun `blocks UTF-16BE XXE entity declarations with and without BOM`() {
        val xxePayload = """
            <?xml version="1.0" encoding="UTF-16BE"?>
            <!DOCTYPE score-partwise [
              <!ENTITY xxe SYSTEM "file:///etc/passwd">
            ]>
            <score-partwise version="4.0">
              <part-list><score-part id="P1"><part-name>Lead</part-name></score-part></part-list>
              <part id="P1"><measure number="1"/></part>
            </score-partwise>
        """.trimIndent()

        val withoutBom = xxePayload.toByteArray(Charsets.UTF_16BE)
        val withBom = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + withoutBom

        expectParseFailure { ScoreParser.parseMusicXml(withBom, "xxe_utf16be_bom.xml") }
        expectParseFailure { ScoreParser.parseMusicXml(withoutBom, "xxe_utf16be_nobom.xml") }
    }

    @Test
    fun `blocks XXE entity declaration hidden after 70KB XML comment`() {
        val paddingComment = "<!-- " + "A".repeat(70 * 1024) + " -->"
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            $paddingComment
            <!DOCTYPE score-partwise [
              <!ENTITY bomb "boom">
            ]>
            <score-partwise version="4.0">
              <part-list><score-part id="P1"><part-name>Lead</part-name></score-part></part-list>
              <part id="P1"><measure number="1"/></part>
            </score-partwise>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        expectParseFailure { ScoreParser.parseMusicXml(xml, "comment_padded_xxe.xml") }
    }

    @Test
    fun `rejects tiny malicious MIDI with huge VLQ and div=1 without OOM or hang`() {
        // VLQ encoding of 200000 (0x30D40) = 0x8C, 0x9A, 0x40
        val track = byteArrayOf(
            0x00, 0xFF.toByte(), 0x58, 0x04, 0x01, 0x06, 0x18, 0x08, // TimeSig 1/64
            0x00, 0xFF.toByte(), 0x51, 0x03, 0x00, 0x03, 0xE8.toByte(), // Fast tempo (1000 us/quarter) so duration < 24h
            0x8C.toByte(), 0x9A.toByte(), 0x40, 0xFF.toByte(), 0x2F, 0x00 // VLQ=200000 -> 200,000 measures (> 50,000 cap)
        )
        val midi = ByteArrayOutputStream().apply {
            write("MThd".toByteArray())
            write(byteArrayOf(0, 0, 0, 6, 0, 1, 0, 1, 0x00, 0x01)) // Format 1, 1 track, div=1
            write("MTrk".toByteArray())
            write(byteArrayOf(0, 0, 0, track.size.toByte()))
            write(track)
        }.toByteArray()

        assertTrue("Sanity: malicious MIDI is tiny (< 60 bytes)", midi.size < 60)
        expectParseFailure { ScoreParser.parseMidi(midi, "huge_vlq.mid") }
    }

    @Test
    fun `handles NaN and Infinity numeric fields in MusicXML and MuseScore safely without IllegalArgumentException`() {
        val mxlWithNaN = """
            <?xml version="1.0" encoding="UTF-8"?>
            <score-partwise version="4.0">
              <part-list><score-part id="P1"><part-name>Lead</part-name></score-part></part-list>
              <part id="P1">
                <measure number="1" width="NaN">
                  <attributes>
                    <divisions>NaN</divisions>
                    <time><beats>4</beats><beat-type>4</beat-type></time>
                  </attributes>
                  <direction><sound tempo="Infinity"/></direction>
                  <note>
                    <pitch><step>C</step><alter>NaN</alter><octave>4</octave></pitch>
                    <duration>NaN</duration>
                  </note>
                </measure>
              </part>
            </score-partwise>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val xmlDoc = ScoreParser.parseMusicXml(mxlWithNaN, "nan_values.xml")
        assertEquals(1, xmlDoc.measures.size)
        assertEquals(120.0, xmlDoc.measures[0].tempoBpm, 1e-6)
        assertTrue(xmlDoc.totalDurationSec.isFinite() && xmlDoc.totalDurationSec > 0.0)
        assertEquals(1, xmlDoc.notes.size)
        assertEquals(0.0, xmlDoc.notes[0].durationSec, 1e-9)

        val mscxWithNaN = """
            <?xml version="1.0" encoding="UTF-8"?>
            <museScore version="4.70">
              <Score>
                <Part id="1"><Staff/><Instrument><longName>Lead</longName></Instrument></Part>
                <Staff id="1">
                  <Measure len="Infinity/4">
                    <voice>
                      <Tempo><tempo>NaN</tempo></Tempo>
                      <Tuplet><normalNotes>NaN</normalNotes><actualNotes>Infinity</actualNotes></Tuplet>
                      <Chord><durationType>quarter</durationType><Note><pitch>60</pitch></Note></Chord>
                      <endTuplet/>
                    </voice>
                  </Measure>
                </Staff>
              </Score>
            </museScore>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val mscxDoc = ScoreParser.parseMuseScore(mscxWithNaN, "nan_values.mscx")
        assertEquals(1, mscxDoc.measures.size)
        assertEquals(120.0, mscxDoc.measures[0].tempoBpm, 1e-6)
        assertTrue(mscxDoc.totalDurationSec.isFinite() && mscxDoc.totalDurationSec > 0.0)
        assertEquals(1, mscxDoc.notes.size)
    }

    @Test
    fun `blocks ZIP archives exceeding 1024 entries`() {
        val manyEntriesZip = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                for (i in 0 until 1030) {
                    zos.putNextEntry(ZipEntry("e$i.txt"))
                    zos.closeEntry()
                }
            }
            baos.toByteArray()
        }
        expectParseFailure { ScoreParser.parseMusicXml(manyEntriesZip, "too_many_entries.mxl") }
    }

    @Test
    fun `rejects internal DTD subset hidden behind quoted greater-than in DOCTYPE`() {
        // Quoted '>' in PUBLIC identifier bypasses naive '<!DOCTYPE[^>]*[' regex; post-parse doctype check must block it.
        val bypassedDtdXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE score-partwise PUBLIC "bypass>" "http://example.com/fake.dtd" [
              <!ELEMENT dummy EMPTY>
            ]>
            <score-partwise version="4.0">
              <part-list><score-part id="P1"><part-name>Lead</part-name></score-part></part-list>
              <part id="P1"><measure number="1"><attributes><divisions>1</divisions></attributes></measure></part>
            </score-partwise>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        expectParseFailure { ScoreParser.parseMusicXml(bypassedDtdXml, "quoted_gt_dtd.xml") }
    }

    @Test
    fun `handles extreme finite numeric values in MusicXML without leaking IllegalArgumentException`() {
        // 1. Subnormal 1e-310 tempo -> clean fallback to default 120 BPM (never divides by 1e-310 -> Infinity)
        val tinyTempoXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <score-partwise version="4.0">
              <part-list><score-part id="P1"><part-name>Lead</part-name></score-part></part-list>
              <part id="P1">
                <measure number="1">
                  <attributes><divisions>1</divisions><time><beats>4</beats><beat-type>4</beat-type></time></attributes>
                  <direction><sound tempo="1e-310"/></direction>
                  <note><pitch><step>C</step><octave>4</octave></pitch><duration>4</duration></note>
                </measure>
              </part>
            </score-partwise>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val tempoDoc = ScoreParser.parseMusicXml(tinyTempoXml, "tiny_tempo.xml")
        assertEquals(120.0, tempoDoc.measures[0].tempoBpm, 1e-6)
        assertTrue(tempoDoc.totalDurationSec.isFinite() && tempoDoc.totalDurationSec <= 86_400.0)

        // 2. Extreme 1e308 duration -> ScoreParseException (never IllegalArgumentException)
        val hugeDurationXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <score-partwise version="4.0">
              <part-list><score-part id="P1"><part-name>Lead</part-name></score-part></part-list>
              <part id="P1">
                <measure number="1">
                  <attributes><divisions>1</divisions><time><beats>4</beats><beat-type>4</beat-type></time></attributes>
                  <note><pitch><step>C</step><octave>4</octave></pitch><duration>1e308</duration></note>
                </measure>
              </part>
            </score-partwise>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        expectParseFailure { ScoreParser.parseMusicXml(hugeDurationXml, "huge_duration.xml") }

        // 3. Extreme tiny divisions 1e-300 -> ScoreParseException
        val tinyDivisionsXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <score-partwise version="4.0">
              <part-list><score-part id="P1"><part-name>Lead</part-name></score-part></part-list>
              <part id="P1">
                <measure number="1">
                  <attributes><divisions>1e-300</divisions><time><beats>4</beats><beat-type>4</beat-type></time></attributes>
                  <note><pitch><step>C</step><octave>4</octave></pitch><duration>1</duration></note>
                </measure>
              </part>
            </score-partwise>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        expectParseFailure { ScoreParser.parseMusicXml(tinyDivisionsXml, "tiny_divisions.xml") }
    }

    @Test
    fun `handles extreme finite tempo and nested 1e200 tuplets in MuseScore without IllegalArgumentException`() {
        // 1. Subnormal 1e-310 tempo -> clean fallback to default 120 BPM
        val tinyTempoMscx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <museScore version="4.70">
              <Score>
                <Part id="1"><Staff/><Instrument><longName>Lead</longName></Instrument></Part>
                <Staff id="1">
                  <Measure>
                    <voice>
                      <Tempo><tempo>1e-310</tempo></Tempo>
                      <Chord><durationType>quarter</durationType><Note><pitch>60</pitch></Note></Chord>
                    </voice>
                  </Measure>
                </Staff>
              </Score>
            </museScore>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val tempoDoc = ScoreParser.parseMuseScore(tinyTempoMscx, "tiny_tempo.mscx")
        assertEquals(120.0, tempoDoc.measures[0].tempoBpm, 1e-6)
        assertTrue(tempoDoc.totalDurationSec.isFinite() && tempoDoc.totalDurationSec <= 86_400.0)

        // 2. Nested 1e200 tuplet -> ScoreParseException (never Infinity / IllegalArgumentException)
        val nestedExtremeTupletMscx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <museScore version="4.70">
              <Score>
                <Part id="1"><Staff/><Instrument><longName>Lead</longName></Instrument></Part>
                <Staff id="1">
                  <Measure>
                    <voice>
                      <Tuplet><normalNotes>1e200</normalNotes><actualNotes>1</actualNotes></Tuplet>
                      <Tuplet><normalNotes>1e200</normalNotes><actualNotes>1</actualNotes></Tuplet>
                      <Chord><durationType>quarter</durationType><Note><pitch>60</pitch></Note></Chord>
                      <endTuplet/>
                      <endTuplet/>
                    </voice>
                  </Measure>
                </Staff>
              </Score>
            </museScore>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        expectParseFailure { ScoreParser.parseMuseScore(nestedExtremeTupletMscx, "extreme_tuplet.mscx") }

        // 3. Deeply nested individually-valid tuplets (10x * 10x * 10x = 1000x > 100.0 cap) -> ScoreParseException
        val stackedValidTupletsMscx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <museScore version="4.70">
              <Score>
                <Part id="1"><Staff/><Instrument><longName>Lead</longName></Instrument></Part>
                <Staff id="1">
                  <Measure>
                    <voice>
                      <Tuplet><normalNotes>10</normalNotes><actualNotes>1</actualNotes></Tuplet>
                      <Tuplet><normalNotes>10</normalNotes><actualNotes>1</actualNotes></Tuplet>
                      <Tuplet><normalNotes>10</normalNotes><actualNotes>1</actualNotes></Tuplet>
                      <Chord><durationType>quarter</durationType><Note><pitch>60</pitch></Note></Chord>
                      <endTuplet/><endTuplet/><endTuplet/>
                    </voice>
                  </Measure>
                </Staff>
              </Score>
            </museScore>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        expectParseFailure { ScoreParser.parseMuseScore(stackedValidTupletsMscx, "stacked_tuplets.mscx") }
    }

    @Test
    fun `handles tiny MusicXML page-width and page-height without coerceIn IllegalArgumentException`() {
        val tinyPageXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <score-partwise version="4.0">
              <defaults>
                <page-layout>
                  <page-height>1.5</page-height>
                  <page-width>2</page-width>
                  <page-margins type="both">
                    <left-margin>50</left-margin>
                    <right-margin>50</right-margin>
                    <top-margin>50</top-margin>
                    <bottom-margin>50</bottom-margin>
                  </page-margins>
                </page-layout>
              </defaults>
              <part-list><score-part id="P1"><part-name>Lead</part-name></score-part></part-list>
              <part id="P1">
                <measure number="1" width="1.2">
                  <print>
                    <system-layout>
                      <system-margins><left-margin>10</left-margin><right-margin>10</right-margin></system-margins>
                      <top-system-distance>5</top-system-distance>
                    </system-layout>
                  </print>
                  <attributes><divisions>1</divisions><time><beats>4</beats><beat-type>4</beat-type></time></attributes>
                  <note><pitch><step>C</step><octave>4</octave></pitch><duration>4</duration></note>
                </measure>
                <measure number="2" width="1.2">
                  <print new-system="yes">
                    <system-layout><system-distance>5</system-distance></system-layout>
                  </print>
                  <note><pitch><step>E</step><octave>4</octave></pitch><duration>4</duration></note>
                </measure>
              </part>
            </score-partwise>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val doc = ScoreParser.parseMusicXml(tinyPageXml, "tiny_page_dimensions.xml")
        assertTrue(doc.hasExplicitPageLayout)
        assertEquals(2, doc.pageLayouts.size)
        for (box in doc.pageLayouts) {
            assertTrue(box.leftNorm in 0f..1f && box.rightNorm in 0f..1f && box.rightNorm > box.leftNorm)
            assertTrue(box.topNorm in 0f..1f && box.bottomNorm in 0f..1f && box.bottomNorm > box.topNorm)
        }
    }

    @Test
    fun `parseXmlSecurely survives Android ART Harmony UnsupportedOperationException and still blocks XXE and parses real samples`() {
        val harmonyFactory = {
            val delegate = DocumentBuilderFactory.newInstance()
            object : DocumentBuilderFactory() {
                override fun setXIncludeAware(state: Boolean) {
                    throw UnsupportedOperationException(
                        "This parser does not support specification \"Unknown\" version \"0.0\""
                    )
                }

                override fun setFeature(name: String?, value: Boolean) {
                    throw ParserConfigurationException("Feature not supported on Android Harmony: $name")
                }

                override fun getFeature(name: String?): Boolean = false

                override fun setAttribute(name: String?, value: Any?) {
                    throw IllegalArgumentException("Attribute not supported on Android Harmony: $name")
                }

                override fun getAttribute(name: String?): Any? = null

                override fun newDocumentBuilder(): DocumentBuilder {
                    delegate.isNamespaceAware = isNamespaceAware
                    delegate.isExpandEntityReferences = isExpandEntityReferences
                    return delegate.newDocumentBuilder()
                }
            }
        }

        // 1. Valid XML with MusicXML DOCTYPE parses cleanly even when Harmony rejects XInclude/features/attributes
        val validXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE score-partwise PUBLIC "-//Recordare//DTD MusicXML 4.0 Partwise//EN" "http://www.musicxml.org/dtds/partwise.dtd">
            <score-partwise version="4.0"><part-list/><part id="P1"><measure number="1"/></part></score-partwise>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val parsed = ScoreIoSecurity.parseXmlSecurely(validXml, harmonyFactory)
        assertEquals("score-partwise", parsed.documentElement.nodeName)

        // 2. XXE entity declaration & internal DTD subset are STILL strictly blocked
        val xxeXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE score-partwise [
              <!ENTITY xxe SYSTEM "file:///etc/passwd">
            ]>
            <score-partwise version="4.0"><work><work-title>&xxe;</work-title></work></score-partwise>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        expectParseFailure { ScoreIoSecurity.parseXmlSecurely(xxeXml, harmonyFactory) }

        val internalSubsetXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE score-partwise PUBLIC "bypass>" "http://example.com/fake.dtd" [
              <!ELEMENT dummy EMPTY>
            ]>
            <score-partwise version="4.0"/>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        expectParseFailure { ScoreIoSecurity.parseXmlSecurely(internalSubsetXml, harmonyFactory) }

        // 3. Real sample song .mxl & .mscz parse cleanly when sampleSong assets are present
        val sampleDir = locateSampleDir()
        val mxlFile = sampleDir?.let { File(it, "score/恥ずかしいか青春は.mxl") }
        val msczFile = sampleDir?.let { File(it, "score/恥ずかしいか青春は.mscz") }
        assumeTrue(
            "Skipping real sample verification (sampleSong files not present)",
            mxlFile != null && mxlFile.isFile && msczFile != null && msczFile.isFile
        )

        val mxlDoc = ScoreParser.parseAuto(mxlFile!!.readBytes(), mxlFile.name)
        assertEquals(ScoreFormat.MUSIC_XML, mxlDoc.format)
        assertEquals(7, mxlDoc.parts.size)
        assertEquals(201, mxlDoc.measures.size)

        val msczDoc = ScoreParser.parseAuto(msczFile!!.readBytes(), msczFile.name)
        assertEquals(ScoreFormat.MUSESCORE, msczDoc.format)
        assertEquals(7, msczDoc.parts.size)
        assertEquals(201, msczDoc.measures.size)
    }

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
}
