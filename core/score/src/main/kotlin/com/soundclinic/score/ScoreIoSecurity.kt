package com.soundclinic.score

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Shared ZIP and XML security utilities for score parsers.
 *
 * Enforces:
 * - Uncompressed ZIP entry cap (<= 32 MB) with streaming byte counting (zip-bomb safe).
 * - Path traversal rejection on ZIP entry names and container rootfile paths.
 * - XXE / external DTD / entity-expansion blocking while permitting MusicXML DOCTYPE headers.
 */
internal object ScoreIoSecurity {
    const val MAX_UNCOMPRESSED_ENTRY_BYTES: Long = 32L * 1024L * 1024L
    private const val MAX_TOTAL_EXTRACTED_BYTES: Long = 64L * 1024L * 1024L
    private const val BUFFER_SIZE = 8192

    private val ENTITY_DECL_REGEX = Regex("<!ENTITY\\b", RegexOption.IGNORE_CASE)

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

        try {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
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
     * - Allows DOCTYPE declarations (required for MusicXML `<!DOCTYPE score-partwise ...>`).
     * - Rejects any `<!ENTITY` declarations (blocks XXE & billion-laughs attacks).
     * - Disables external general entities, external parameter entities, and external DTD loading.
     */
    fun parseXmlSecurely(xmlBytes: ByteArray): Document {
        if (xmlBytes.isEmpty()) {
            throw ScoreParseException("XML content is empty")
        }
        if (xmlBytes.size.toLong() > MAX_UNCOMPRESSED_ENTRY_BYTES) {
            throw ScoreParseException("XML content exceeds maximum allowed size ($MAX_UNCOMPRESSED_ENTRY_BYTES bytes)")
        }

        // Fast defense-in-depth scan against inline entity declarations (XXE / Billion Laughs)
        val headerPreviewLen = minOf(xmlBytes.size, 65536)
        val preview = String(xmlBytes, 0, headerPreviewLen, Charsets.UTF_8)
        if (ENTITY_DECL_REGEX.containsMatchIn(preview)) {
            throw ScoreParseException("XML entity declarations are disallowed for security reasons")
        }

        try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                isXIncludeAware = false
                isExpandEntityReferences = false
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", false)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
                runCatching { setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
                runCatching { setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
            }

            val builder = factory.newDocumentBuilder()
            builder.setEntityResolver(EntityResolver { _, _ -> InputSource(StringReader("")) })
            builder.setErrorHandler(null)

            val doc = builder.parse(ByteArrayInputStream(xmlBytes))
            doc.documentElement?.normalize()
            return doc
        } catch (e: ScoreParseException) {
            throw e
        } catch (e: Exception) {
            throw ScoreParseException("Malformed XML score document: ${e.message}", e)
        }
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
