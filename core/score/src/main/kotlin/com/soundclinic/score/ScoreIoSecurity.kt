package com.soundclinic.score

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException

/**
 * Shared ZIP and XML security utilities for score parsers.
 *
 * Enforces:
 * - Uncompressed ZIP entry cap (<= 32 MB) with streaming byte counting (zip-bomb safe).
 * - ZIP entry count cap (<= 1024 entries).
 * - Path traversal rejection on ZIP entry names and container rootfile paths.
 * - XXE / external DTD / internal DTD subset / entity-expansion blocking while permitting MusicXML DOCTYPE headers.
 */
internal object ScoreIoSecurity {
    const val MAX_UNCOMPRESSED_ENTRY_BYTES: Long = 32L * 1024L * 1024L
    const val MAX_ZIP_ENTRIES: Int = 1024
    const val MIN_TEMPO_BPM: Double = 1.0
    const val MAX_TEMPO_BPM: Double = 1000.0
    const val MIN_DIVISIONS: Double = 1e-6
    const val MAX_DIVISIONS: Double = 1e9
    const val MIN_TUPLET_RATIO: Double = 0.01
    const val MAX_TUPLET_RATIO: Double = 100.0
    const val MAX_SCORE_DURATION_SEC: Double = 86_400.0
    const val MAX_BEAT_VALUE: Double = 1_000_000.0
    const val MAX_LAYOUT_TENTHS: Double = 1e7
    private const val MAX_TOTAL_EXTRACTED_BYTES: Long = 64L * 1024L * 1024L
    private const val BUFFER_SIZE = 8192

    private val ENTITY_DECL_REGEX = Regex("<!ENTITY\\b", RegexOption.IGNORE_CASE)
    private val INTERNAL_DTD_SUBSET_REGEX = Regex(
        "<!DOCTYPE\\b[^>]*\\[",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    fun parseFiniteDouble(raw: String?): Double? =
        raw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }

    fun requireValidTimeSec(value: Double, label: String): Double {
        if (!value.isFinite() || value < 0.0 || value > MAX_SCORE_DURATION_SEC) {
            throw ScoreParseException("Score $label out of supported range (0..$MAX_SCORE_DURATION_SEC s): $value")
        }
        return value
    }

    fun requireValidBeat(value: Double, label: String): Double {
        if (!value.isFinite() || value < 0.0 || value > MAX_BEAT_VALUE) {
            throw ScoreParseException("Score $label out of supported beat range: $value")
        }
        return value
    }

    fun isZipMagic(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte() || bytes[2] == 0x07.toByte()) &&
            (bytes[3] == 0x04.toByte() || bytes[3] == 0x06.toByte() || bytes[3] == 0x08.toByte())

    fun normalizeAndValidateZipPath(rawPath: String): String {
        val normalized = rawPath.replace('\\', '/').trim()
        if (normalized.isEmpty()) {
            throw ScoreParseException("Empty ZIP entry path")
        }
        if (normalized.startsWith("/") || normalized.contains(':')) {
            throw ScoreParseException("Unsafe absolute ZIP entry path: $rawPath")
        }
        val segments = normalized.split('/')
        if (segments.any { it == ".." }) {
            throw ScoreParseException("Path traversal detected in ZIP entry: $rawPath")
        }
        return segments.filter { it.isNotEmpty() && it != "." }.joinToString("/")
    }

    /**
     * Extracts selected entries from a ZIP archive while strictly capping uncompressed size.
     *
     * @param predicate receives the normalized safe entry path and returns true if the entry should be read.
     */
    fun extractZipEntries(
        zipBytes: ByteArray,
        predicate: (normalizedPath: String) -> Boolean
    ): Map<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        var totalRead = 0L
        var entryCount = 0

        try {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    entryCount++
                    if (entryCount > MAX_ZIP_ENTRIES) {
                        throw ScoreParseException(
                            "ZIP archive exceeds maximum allowed entry count ($MAX_ZIP_ENTRIES)"
                        )
                    }
                    val rawName = entry.name
                    if (!entry.isDirectory) {
                        val safeName = normalizeAndValidateZipPath(rawName)
                        if (predicate(safeName)) {
                            if (entry.size > MAX_UNCOMPRESSED_ENTRY_BYTES) {
                                throw ScoreParseException(
                                    "ZIP entry '$safeName' exceeds maximum allowed uncompressed size (${MAX_UNCOMPRESSED_ENTRY_BYTES} bytes)"
                                )
                            }
                            val entryBytes = readBounded(zis, safeName, MAX_UNCOMPRESSED_ENTRY_BYTES)
                            totalRead += entryBytes.size
                            if (totalRead > MAX_TOTAL_EXTRACTED_BYTES) {
                                throw ScoreParseException(
                                    "Total extracted ZIP content exceeds maximum allowed size (${MAX_TOTAL_EXTRACTED_BYTES} bytes)"
                                )
                            }
                            result[safeName] = entryBytes
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: ScoreParseException) {
            throw e
        } catch (e: Exception) {
            throw ScoreParseException("Failed to read ZIP archive: ${e.message}", e)
        }

        return result
    }

    private fun readBounded(zis: ZipInputStream, entryName: String, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_SIZE)
        var entryTotal = 0L
        while (true) {
            val read = zis.read(buffer)
            if (read == -1) break
            entryTotal += read
            if (entryTotal > maxBytes) {
                throw ScoreParseException(
                    "ZIP entry '$entryName' exceeds maximum allowed uncompressed size ($maxBytes bytes)"
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /**
     * Parses XML bytes securely:
     * - Enables `XMLConstants.FEATURE_SECURE_PROCESSING`.
     * - Allows external-less MusicXML `<!DOCTYPE score-partwise ...>` declarations.
     * - Decodes full payload using BOM/XML-1.0 encoding detection (UTF-8, UTF-16BE/LE, UTF-32BE/LE)
     *   plus null-stripped raw byte scan to reject any `<!ENTITY` or internal DTD subset (`<!DOCTYPE ... [`).
     * - Disables external general entities, external parameter entities, and external DTD loading.
     */
    fun parseXmlSecurely(
        xmlBytes: ByteArray,
        factoryProvider: () -> DocumentBuilderFactory = { DocumentBuilderFactory.newInstance() }
    ): Document {
        if (xmlBytes.isEmpty()) {
            throw ScoreParseException("XML content is empty")
        }
        if (xmlBytes.size.toLong() > MAX_UNCOMPRESSED_ENTRY_BYTES) {
            throw ScoreParseException("XML content exceeds maximum allowed size ($MAX_UNCOMPRESSED_ENTRY_BYTES bytes)")
        }

        // Full-document security scan across UTF-8 / UTF-16BE / UTF-16LE / UTF-32BE / UTF-32LE
        val decodedFullText = decodeXmlTextForSecurityScan(xmlBytes)
        if (ENTITY_DECL_REGEX.containsMatchIn(decodedFullText) ||
            INTERNAL_DTD_SUBSET_REGEX.containsMatchIn(decodedFullText)
        ) {
            throw ScoreParseException("XML entity declarations and internal DTD subsets are disallowed for security reasons")
        }
        // Fallback raw scan stripping null bytes (catches null-interleaved UTF-16/UTF-32 without BOM)
        if (containsRawEntityOrInternalDtd(xmlBytes)) {
            throw ScoreParseException("XML entity declarations and internal DTD subsets are disallowed for security reasons")
        }

        try {
            val factory = factoryProvider().apply {
                isNamespaceAware = false
                tryDisableXInclude()
                isExpandEntityReferences = false
                trySetFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                trySetFeature("http://apache.org/xml/features/disallow-doctype-decl", false)
                trySetFeature("http://xml.org/sax/features/external-general-entities", false)
                trySetFeature("http://xml.org/sax/features/external-parameter-entities", false)
                trySetFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
                trySetAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
                trySetAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
            }

            val builder = factory.newDocumentBuilder()
            builder.setEntityResolver(EntityResolver { _, _ -> InputSource(StringReader("")) })
            builder.setErrorHandler(null)

            val doc = builder.parse(ByteArrayInputStream(xmlBytes))
            if (!doc.doctype?.internalSubset.isNullOrBlank() || (doc.doctype?.entities?.length ?: 0) > 0) {
                throw ScoreParseException("XML internal DTD subset is not permitted.")
            }
            doc.documentElement?.normalize()
            return doc
        } catch (e: ScoreParseException) {
            throw e
        } catch (e: Exception) {
            throw ScoreParseException("Malformed XML score document: ${e.message}", e)
        }
    }

    private fun DocumentBuilderFactory.tryDisableXInclude() {
        try {
            isXIncludeAware = false
        } catch (_: UnsupportedOperationException) {
            // Android ART Harmony DocumentBuilderFactoryImpl does not implement XInclude and throws here.
        } catch (_: IllegalArgumentException) {
            // Unsupported parser configuration.
        }
    }

    private fun DocumentBuilderFactory.trySetFeature(name: String, value: Boolean) {
        try {
            setFeature(name, value)
        } catch (_: ParserConfigurationException) {
            // Feature unsupported by the active JAXP provider (e.g. Android Harmony Expat).
        } catch (_: UnsupportedOperationException) {
            // Feature setter unsupported by the active JAXP provider.
        } catch (_: IllegalArgumentException) {
            // Feature name rejected by the active JAXP provider.
        }
    }

    private fun DocumentBuilderFactory.trySetAttribute(name: String, value: Any) {
        try {
            setAttribute(name, value)
        } catch (_: UnsupportedOperationException) {
            // Attribute setter unsupported by the active JAXP provider.
        } catch (_: IllegalArgumentException) {
            // Attribute name rejected by the active JAXP provider.
        }
    }

    private fun decodeXmlTextForSecurityScan(bytes: ByteArray): String {
        val (charset, offset) = detectXmlCharset(bytes)
        return String(bytes, offset, bytes.size - offset, charset)
    }

    private fun detectXmlCharset(bytes: ByteArray): Pair<Charset, Int> {
        val n = bytes.size
        // Check BOMs first
        if (n >= 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            if (b0 == 0x00 && b1 == 0x00 && b2 == 0xFE && b3 == 0xFF) {
                return Charset.forName("UTF-32BE") to 4
            }
            if (b0 == 0xFF && b1 == 0xFE && b2 == 0x00 && b3 == 0x00) {
                return Charset.forName("UTF-32LE") to 4
            }
        }
        if (n >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            return Charsets.UTF_8 to 3
        }
        if (n >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFE && b1 == 0xFF) return Charsets.UTF_16BE to 2
            if (b0 == 0xFF && b1 == 0xFE) return Charsets.UTF_16LE to 2
        }
        // XML 1.0 Appendix F: BOM-less UTF-32 / UTF-16 autodetection from initial '<' / whitespace
        if (n >= 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            if (b0 == 0x00 && b1 == 0x00 && b2 == 0x00 && b3 != 0x00) {
                return Charset.forName("UTF-32BE") to 0
            }
            if (b0 != 0x00 && b1 == 0x00 && b2 == 0x00 && b3 == 0x00) {
                return Charset.forName("UTF-32LE") to 0
            }
            if (b0 == 0x00 && b1 != 0x00 && b2 == 0x00 && b3 != 0x00) {
                return Charsets.UTF_16BE to 0
            }
            if (b0 != 0x00 && b1 == 0x00 && b2 != 0x00 && b3 == 0x00) {
                return Charsets.UTF_16LE to 0
            }
        }
        return Charsets.UTF_8 to 0
    }

    /**
     * Scans raw bytes ignoring NUL bytes (0x00) for ASCII `<!ENTITY` sequences as defense-in-depth
     * when encoding cannot be inferred from the file header.
     */
    private fun containsRawEntityOrInternalDtd(bytes: ByteArray): Boolean {
        val target = "<!ENTITY"
        var matchIdx = 0
        for (raw in bytes) {
            val b = raw.toInt() and 0xFF
            if (b == 0) continue
            val ch = b.toChar().uppercaseChar()
            if (ch == target[matchIdx]) {
                matchIdx++
                if (matchIdx == target.length) return true
            } else {
                matchIdx = if (ch == target[0]) 1 else 0
            }
        }
        return false
    }

    fun childElements(parent: Node): List<Element> {
        val list = ArrayList<Element>()
        var node = parent.firstChild
        while (node != null) {
            if (node.nodeType == Node.ELEMENT_NODE) {
                list.add(node as Element)
            }
            node = node.nextSibling
        }
        return list
    }

    fun childElementsByTag(parent: Node, tagName: String): List<Element> {
        val list = ArrayList<Element>()
        var node = parent.firstChild
        while (node != null) {
            if (node.nodeType == Node.ELEMENT_NODE && node.nodeName == tagName) {
                list.add(node as Element)
            }
            node = node.nextSibling
        }
        return list
    }

    fun firstChildByTag(parent: Node, tagName: String): Element? {
        var node = parent.firstChild
        while (node != null) {
            if (node.nodeType == Node.ELEMENT_NODE && node.nodeName == tagName) {
                return node as Element
            }
            node = node.nextSibling
        }
        return null
    }

    fun firstChildText(parent: Node, tagName: String): String? =
        firstChildByTag(parent, tagName)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    fun fileNameStem(normalizedFileName: String): String {
        val base = normalizedFileName.substringAfterLast('/').substringAfterLast('\\')
        val dot = base.lastIndexOf('.')
        return if (dot > 0) base.substring(0, dot) else base
    }

    fun isPlaceholderTitle(title: String?): Boolean {
        if (title.isNullOrBlank()) return true
        val trimmed = title.trim()
        return trimmed == "無題のスコア" ||
            trimmed.equals("Untitled score", ignoreCase = true) ||
            trimmed.equals("Untitled", ignoreCase = true)
    }

    fun isPlaceholderComposer(composer: String?): Boolean {
        if (composer.isNullOrBlank()) return true
        val trimmed = composer.trim()
        return trimmed == "作曲者 / 編曲者" ||
            trimmed.equals("Composer / arranger", ignoreCase = true)
    }
}
