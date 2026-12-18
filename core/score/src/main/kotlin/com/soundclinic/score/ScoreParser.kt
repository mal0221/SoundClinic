package com.soundclinic.score

import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScoreDocument

/**
 * Public entry point for parsing MusicXML (`.mxl`, `.xml`, `.musicxml`),
 * MuseScore (`.mscz`, `.mscx`), and Standard MIDI (`.mid`, `.midi`) files into [ScoreDocument].
 */
object ScoreParser {

    /**
     * Auto-detects format from [fileName] (case-insensitive after Unicode NFC normalization)
     * and dispatches to the matching parser.
     *
     * @throws ScoreParseException if the extension is unsupported or the input is malformed.
     */
    fun parseAuto(bytes: ByteArray, fileName: String): ScoreDocument {
        if (bytes.isEmpty()) {
            throw ScoreParseException("Score input is empty: '$fileName'")
        }
        val normalizedName = MusicTheoryUtil.normalizeFileName(fileName)
        val extension = normalizedName.substringAfterLast('.', "").lowercase()
        return when (extension) {
            "mxl", "xml", "musicxml" -> parseMusicXml(bytes, normalizedName)
            "mscz", "mscx" -> parseMuseScore(bytes, normalizedName)
            "mid", "midi" -> parseMidi(bytes, normalizedName)
            else -> throw ScoreParseException(
                "Unsupported score file extension '.$extension' for file '$normalizedName'"
            )
        }
    }

    /**
     * Parses a compressed MusicXML (`.mxl`) or uncompressed MusicXML (`.xml` / `.musicxml`) byte array.
     */
    fun parseMusicXml(bytes: ByteArray, fileName: String = "score.mxl"): ScoreDocument {
        if (bytes.isEmpty()) {
            throw ScoreParseException("MusicXML input is empty: '$fileName'")
        }
        val normalizedName = MusicTheoryUtil.normalizeFileName(fileName)
        return MusicXmlParser.parse(bytes, normalizedName)
    }

    /**
     * Parses a compressed MuseScore (`.mscz`) or uncompressed MuseScore XML (`.mscx`) byte array.
     * Supports MuseScore 3 and MuseScore 4 XML schemas.
     */
    fun parseMuseScore(bytes: ByteArray, fileName: String = "score.mscz"): ScoreDocument {
        if (bytes.isEmpty()) {
            throw ScoreParseException("MuseScore input is empty: '$fileName'")
        }
        val normalizedName = MusicTheoryUtil.normalizeFileName(fileName)
        return MuseScoreParser.parse(bytes, normalizedName)
    }

    /**
     * Parses a Standard MIDI File (SMF Format 0 or Format 1) byte array.
     */
    fun parseMidi(bytes: ByteArray, fileName: String = "score.mid"): ScoreDocument {
        if (bytes.isEmpty()) {
            throw ScoreParseException("MIDI input is empty: '$fileName'")
        }
        val normalizedName = MusicTheoryUtil.normalizeFileName(fileName)
        return MidiParser.parse(bytes, normalizedName)
    }
}
