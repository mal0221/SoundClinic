package com.soundclinic.app.audio

import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScoreFormat
import java.util.Locale

/**
 * Registry of supported audio and score file formats, extensions, and MIME types
 * with Unicode NFC normalization for safe cross-platform filename inspection.
 */
object AudioFormatRegistry {
    /** Supported audio file extensions (lowercase, without leading dot). */
    val SUPPORTED_AUDIO_EXTENSIONS: Set<String> = linkedSetOf(
        "wav",
        "m4a",
        "mp3",
        "aac",
        "flac",
        "ogg",
        "opus",
        "3gp",
        "amr",
        "webm",
        "mp4"
    )

    /** Supported score file extensions (lowercase, without leading dot). */
    val SUPPORTED_SCORE_EXTENSIONS: Set<String> = linkedSetOf(
        "mxl",
        "xml",
        "musicxml",
        "mscz",
        "mscx",
        "mid",
        "midi",
        "pdf"
    )

    /** Canonical MIME type mapping for supported audio extensions. */
    val AUDIO_MIME_TYPES: Map<String, String> = mapOf(
        "wav" to "audio/wav",
        "m4a" to "audio/mp4",
        "mp3" to "audio/mpeg",
        "aac" to "audio/aac",
        "flac" to "audio/flac",
        "ogg" to "audio/ogg",
        "opus" to "audio/opus",
        "3gp" to "audio/3gpp",
        "amr" to "audio/amr",
        "webm" to "audio/webm",
        "mp4" to "audio/mp4"
    )

    /** Canonical MIME type mapping for supported score extensions. */
    val SCORE_MIME_TYPES: Map<String, String> = mapOf(
        "mxl" to "application/vnd.recordare.musicxml",
        "xml" to "application/xml",
        "musicxml" to "application/vnd.recordare.musicxml+xml",
        "mscz" to "application/x-musescore",
        "mscx" to "application/x-musescore+xml",
        "mid" to "audio/midi",
        "midi" to "audio/midi",
        "pdf" to "application/pdf"
    )

    /** MIME filter array suitable for Android SAF `OpenDocument` audio pickers. */
    val AUDIO_PICKER_MIME_TYPES: Array<String> = arrayOf(
        "audio/*",
        "video/mp4",
        "video/webm",
        "video/3gpp",
        "application/ogg"
    )

    /** MIME filter array suitable for Android SAF `OpenDocument` score pickers. */
    val SCORE_PICKER_MIME_TYPES: Array<String> = arrayOf(
        "application/pdf",
        "application/xml",
        "text/xml",
        "application/zip",
        "application/vnd.recordare.musicxml",
        "application/vnd.recordare.musicxml+xml",
        "audio/midi",
        "audio/x-midi",
        "application/octet-stream"
    )

    /**
     * Normalizes [fileName] to Unicode NFC and extracts its lowercase extension without a dot,
     * or returns `null` if no valid extension is present.
     */
    fun extractExtension(fileName: String): String? {
        val normalized = MusicTheoryUtil.normalizeFileName(fileName).trim()
        if (normalized.isEmpty()) return null

        val lastSeparator = maxOf(normalized.lastIndexOf('/'), normalized.lastIndexOf('\\'))
        val baseName = if (lastSeparator >= 0) normalized.substring(lastSeparator + 1) else normalized
        val dotIndex = baseName.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex == baseName.lastIndex) return null

        val ext = baseName.substring(dotIndex + 1).lowercase(Locale.ROOT)
        return ext.ifEmpty { null }
    }

    /** Returns true if [fileName] has a supported audio file extension (NFC-normalized, case-insensitive). */
    fun isSupportedAudioFile(fileName: String): Boolean {
        val ext = extractExtension(fileName) ?: return false
        return ext in SUPPORTED_AUDIO_EXTENSIONS
    }

    /** Returns true if [fileName] has a supported score file extension (NFC-normalized, case-insensitive). */
    fun isSupportedScoreFile(fileName: String): Boolean {
        val ext = extractExtension(fileName) ?: return false
        return ext in SUPPORTED_SCORE_EXTENSIONS
    }

    /** Returns true if [fileName] refers to a WAV file (NFC-normalized, case-insensitive). */
    fun isWavFile(fileName: String): Boolean = extractExtension(fileName) == "wav"

    /**
     * Maps [fileName] to its corresponding [ScoreFormat], or returns `null` if unsupported.
     */
    fun detectScoreFormat(fileName: String): ScoreFormat? {
        return when (extractExtension(fileName)) {
            "mxl", "xml", "musicxml" -> ScoreFormat.MUSIC_XML
            "mscz", "mscx" -> ScoreFormat.MUSESCORE
            "mid", "midi" -> ScoreFormat.MIDI
            "pdf" -> ScoreFormat.PDF
            else -> null
        }
    }

    /** Returns the canonical MIME type for a known audio or score extension, or `null`. */
    fun mimeTypeForExtension(extension: String): String? {
        val normalizedExt = MusicTheoryUtil.normalizeFileName(extension)
            .trim()
            .removePrefix(".")
            .lowercase(Locale.ROOT)
        return AUDIO_MIME_TYPES[normalizedExt] ?: SCORE_MIME_TYPES[normalizedExt]
    }

    /** Returns the canonical MIME type inferred from [fileName]'s extension, or `null`. */
    fun mimeTypeForFileName(fileName: String): String? {
        val ext = extractExtension(fileName) ?: return null
        return mimeTypeForExtension(ext)
    }
}
