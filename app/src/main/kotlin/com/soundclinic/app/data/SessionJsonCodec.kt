package com.soundclinic.app.data

import com.soundclinic.model.AnalysisMode
import com.soundclinic.model.AnalysisReport
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.BeatAlignmentPoint
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MeasureDiagnostic
import com.soundclinic.model.MeasureLayoutBox

/**
 * Lightweight metadata index entry for a persisted practice rehearsal session.
 */
data class SessionSummary(
    val id: String,
    val savedAtEpochMs: Long,
    val scoreTitle: String,
    val audioFileName: String,
    val mode: AnalysisMode,
    val healthScore: Int,
    val harmonyCount: Int,
    val rhythmCount: Int,
    val criticalCount: Int,
    val overallPitchDriftCents: Double?,
    val averageBpm: Double?,
    val expectedBpm: Double?,
    val totalMeasures: Int
) {
    /** Total number of harmony and rhythm issues recorded in this take. */
    val totalIssues: Int
        get() = harmonyCount + rhythmCount
}

/**
 * Typed exception raised when persisted session JSON cannot be encoded or decoded safely.
 */
class SessionStorageException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

/**
 * Zero-dependency pure Kotlin RFC 8259 JSON encoder and recursive-descent parser
 * for [SessionSummary] and full [AnalysisReport] persistence.
 * Runs identically on Android and JVM unit tests without Android stub dependencies.
 */
object SessionJsonCodec {

    const val MAX_JSON_DEPTH: Int = 32
    private const val SCHEMA_VERSION: Int = 1

    // -------------------------------------------------------------------------
    // Public Encoding / Decoding API
    // -------------------------------------------------------------------------

    fun encodeSummary(summary: SessionSummary): String {
        val sb = StringBuilder(256)
        writeSummary(sb, summary)
        return sb.toString()
    }

    fun decodeSummary(json: String): SessionSummary {
        val root = parseJson(json)
        val obj = root as? JsonObject
            ?: throw SessionStorageException("Expected JSON object for SessionSummary")
        return readSummary(obj)
    }

    fun encodeSummaries(summaries: List<SessionSummary>): String {
        val sb = StringBuilder(summaries.size * 220 + 48)
        sb.append("{\"schemaVersion\":").append(SCHEMA_VERSION).append(",\"sessions\":[")
        summaries.forEachIndexed { index, summary ->
            if (index > 0) sb.append(',')
            writeSummary(sb, summary)
        }
        sb.append("]}")
        return sb.toString()
    }

    fun decodeSummaries(json: String): List<SessionSummary> {
        val root = parseJson(json)
        val arr = when (root) {
            is JsonObject -> root.requireArray("sessions")
            is JsonArray -> root
            else -> throw SessionStorageException("Expected JSON object or array for session index")
        }
        return arr.elements.map { elem ->
            val obj = elem as? JsonObject
                ?: throw SessionStorageException("Expected JSON object element in sessions array")
            readSummary(obj)
        }
    }

    fun decodeSummariesOrNull(json: String): List<SessionSummary>? =
        try {
            decodeSummaries(json)
        } catch (_: SessionStorageException) {
            null
        }

    fun encodeReport(report: AnalysisReport): String {
        val sb = StringBuilder(4096)
        writeReport(sb, report)
        return sb.toString()
    }

    fun decodeReport(json: String): AnalysisReport {
        val root = parseJson(json)
        val obj = root as? JsonObject
            ?: throw SessionStorageException("Expected JSON object for AnalysisReport")
        return readReport(obj)
    }

    fun decodeReportOrNull(json: String): AnalysisReport? =
        try {
            decodeReport(json)
        } catch (_: SessionStorageException) {
            null
        }

    // -------------------------------------------------------------------------
    // Domain Serialization
    // -------------------------------------------------------------------------

    private fun writeSummary(sb: StringBuilder, s: SessionSummary) {
        sb.append('{')
        sb.append("\"id\":"); writeString(sb, s.id)
        sb.append(",\"savedAtEpochMs\":").append(s.savedAtEpochMs)
        sb.append(",\"scoreTitle\":"); writeString(sb, s.scoreTitle)
        sb.append(",\"audioFileName\":"); writeString(sb, s.audioFileName)
        sb.append(",\"mode\":"); writeString(sb, s.mode.name)
        sb.append(",\"healthScore\":").append(s.healthScore)
        sb.append(",\"harmonyCount\":").append(s.harmonyCount)
        sb.append(",\"rhythmCount\":").append(s.rhythmCount)
        sb.append(",\"criticalCount\":").append(s.criticalCount)
        sb.append(",\"overallPitchDriftCents\":"); writeNullableDouble(sb, s.overallPitchDriftCents)
        sb.append(",\"averageBpm\":"); writeNullableDouble(sb, s.averageBpm)
        sb.append(",\"expectedBpm\":"); writeNullableDouble(sb, s.expectedBpm)
        sb.append(",\"totalMeasures\":").append(s.totalMeasures)
        sb.append('}')
    }

    private fun writeReport(sb: StringBuilder, r: AnalysisReport) {
        sb.append('{')
        sb.append("\"schemaVersion\":").append(SCHEMA_VERSION)
        sb.append(",\"id\":"); writeString(sb, r.id)
        sb.append(",\"mode\":"); writeString(sb, r.mode.name)
        sb.append(",\"scoreTitle\":"); writeString(sb, r.scoreTitle)
        sb.append(",\"audioFileName\":"); writeString(sb, r.audioFileName)
        sb.append(",\"analysisDurationMs\":").append(r.analysisDurationMs)
        sb.append(",\"alignmentConfidence\":"); writeRequiredFloat(sb, r.alignmentConfidence, "alignmentConfidence")
        sb.append(",\"overallPitchDriftCents\":"); writeNullableDouble(sb, r.overallPitchDriftCents)
        sb.append(",\"averageBpm\":"); writeNullableDouble(sb, r.averageBpm)
        sb.append(",\"expectedBpm\":"); writeNullableDouble(sb, r.expectedBpm)
        sb.append(",\"totalMeasures\":").append(r.totalMeasures)

        sb.append(",\"issues\":[")
        r.issues.forEachIndexed { idx, issue ->
            if (idx > 0) sb.append(',')
            writeIssue(sb, issue)
        }
        sb.append(']')

        sb.append(",\"measureDiagnostics\":[")
        r.measureDiagnostics.forEachIndexed { idx, diag ->
            if (idx > 0) sb.append(',')
            writeMeasureDiagnostic(sb, diag)
        }
        sb.append(']')

        sb.append(",\"alignmentCurve\":[")
        r.alignmentCurve.forEachIndexed { idx, point ->
            if (idx > 0) sb.append(',')
            writeBeatAlignmentPoint(sb, point)
        }
        sb.append(']')

        sb.append(",\"pageLayouts\":[")
        r.pageLayouts.forEachIndexed { idx, box ->
            if (idx > 0) sb.append(',')
            writeMeasureLayoutBox(sb, box)
        }
        sb.append(']')

        sb.append(",\"warnings\":"); writeStringList(sb, r.warnings)
        sb.append('}')
    }

    private fun writeIssue(sb: StringBuilder, i: ClinicIssue) {
        sb.append('{')
        sb.append("\"id\":"); writeString(sb, i.id)
        sb.append(",\"category\":"); writeString(sb, i.category.name)
        sb.append(",\"type\":"); writeString(sb, i.type.name)
        sb.append(",\"severity\":"); writeString(sb, i.severity.name)
        sb.append(",\"measureNumber\":").append(i.measureNumber)
        sb.append(",\"beatInMeasure\":"); writeRequiredDouble(sb, i.beatInMeasure, "beatInMeasure")
        sb.append(",\"scoreStartSec\":"); writeRequiredDouble(sb, i.scoreStartSec, "scoreStartSec")
        sb.append(",\"scoreEndSec\":"); writeRequiredDouble(sb, i.scoreEndSec, "scoreEndSec")
        sb.append(",\"audioStartSec\":"); writeRequiredDouble(sb, i.audioStartSec, "audioStartSec")
        sb.append(",\"audioEndSec\":"); writeRequiredDouble(sb, i.audioEndSec, "audioEndSec")
        sb.append(",\"deviationCents\":"); writeNullableDouble(sb, i.deviationCents)
        sb.append(",\"deviationMs\":"); writeNullableDouble(sb, i.deviationMs)
        sb.append(",\"localBpm\":"); writeNullableDouble(sb, i.localBpm)
        sb.append(",\"expectedBpm\":"); writeNullableDouble(sb, i.expectedBpm)
        sb.append(",\"expectedMidiPitches\":"); writeIntArray(sb, i.expectedMidiPitches)
        sb.append(",\"observedMidiPitch\":"); writeNullableInt(sb, i.observedMidiPitch)
        sb.append(",\"attributedParts\":"); writeStringList(sb, i.attributedParts)
        sb.append(",\"attributionConfidence\":"); writeString(sb, i.attributionConfidence.name)
        sb.append(",\"titleJa\":"); writeString(sb, i.titleJa)
        sb.append(",\"detailJa\":"); writeString(sb, i.detailJa)
        sb.append(",\"adviceJa\":"); writeString(sb, i.adviceJa)
        sb.append('}')
    }

    private fun writeMeasureDiagnostic(sb: StringBuilder, d: MeasureDiagnostic) {
        sb.append('{')
        sb.append("\"measureNumber\":").append(d.measureNumber)
        sb.append(",\"pitchDriftCents\":"); writeNullableDouble(sb, d.pitchDriftCents)
        sb.append(",\"localBpm\":"); writeNullableDouble(sb, d.localBpm)
        sb.append(",\"issueIds\":"); writeStringList(sb, d.issueIds)
        sb.append(",\"worstSeverity\":")
        if (d.worstSeverity == null) sb.append("null") else writeString(sb, d.worstSeverity!!.name)
        sb.append('}')
    }

    private fun writeBeatAlignmentPoint(sb: StringBuilder, p: BeatAlignmentPoint) {
        sb.append('{')
        sb.append("\"scoreSec\":"); writeRequiredDouble(sb, p.scoreSec, "scoreSec")
        sb.append(",\"audioSec\":"); writeRequiredDouble(sb, p.audioSec, "audioSec")
        sb.append(",\"measureNumber\":").append(p.measureNumber)
        sb.append(",\"beatInMeasure\":"); writeRequiredDouble(sb, p.beatInMeasure, "beatInMeasure")
        sb.append(",\"localBpm\":"); writeRequiredDouble(sb, p.localBpm, "localBpm")
        sb.append(",\"similarity\":"); writeRequiredFloat(sb, p.similarity, "similarity")
        sb.append('}')
    }

    private fun writeMeasureLayoutBox(sb: StringBuilder, b: MeasureLayoutBox) {
        sb.append('{')
        sb.append("\"measureNumber\":").append(b.measureNumber)
        sb.append(",\"pageIndex\":").append(b.pageIndex)
        sb.append(",\"systemIndex\":").append(b.systemIndex)
        sb.append(",\"leftNorm\":"); writeRequiredFloat(sb, b.leftNorm, "leftNorm")
        sb.append(",\"topNorm\":"); writeRequiredFloat(sb, b.topNorm, "topNorm")
        sb.append(",\"rightNorm\":"); writeRequiredFloat(sb, b.rightNorm, "rightNorm")
        sb.append(",\"bottomNorm\":"); writeRequiredFloat(sb, b.bottomNorm, "bottomNorm")
        sb.append('}')
    }

    // -------------------------------------------------------------------------
    // Domain Deserialization
    // -------------------------------------------------------------------------

    private fun readSummary(obj: JsonObject): SessionSummary {
        return try {
            val id = obj.requireString("id")
            if (id.isBlank()) throw SessionStorageException("SessionSummary.id must not be blank")
            SessionSummary(
                id = id,
                savedAtEpochMs = obj.requireLong("savedAtEpochMs"),
                scoreTitle = obj.requireString("scoreTitle"),
                audioFileName = obj.requireString("audioFileName"),
                mode = parseEnum<AnalysisMode>(obj.requireString("mode"), "mode"),
                healthScore = obj.requireInt("healthScore").coerceIn(0, 100),
                harmonyCount = obj.requireInt("harmonyCount").coerceAtLeast(0),
                rhythmCount = obj.requireInt("rhythmCount").coerceAtLeast(0),
                criticalCount = obj.requireInt("criticalCount").coerceAtLeast(0),
                overallPitchDriftCents = obj.optionalDouble("overallPitchDriftCents"),
                averageBpm = obj.optionalDouble("averageBpm")?.takeIf { it > 0.0 },
                expectedBpm = obj.optionalDouble("expectedBpm")?.takeIf { it > 0.0 },
                totalMeasures = obj.requireInt("totalMeasures").coerceAtLeast(0)
            )
        } catch (e: SessionStorageException) {
            throw e
        } catch (e: Exception) {
            throw SessionStorageException("Failed to deserialize SessionSummary: ${e.message}", e)
        }
    }

    private fun readReport(obj: JsonObject): AnalysisReport {
        return try {
            val issues = obj.requireArray("issues").elements.map { elem ->
                val issueObj = elem as? JsonObject
                    ?: throw SessionStorageException("Expected JSON object in issues array")
                readIssue(issueObj)
            }
            val diagnostics = obj.requireArray("measureDiagnostics").elements.map { elem ->
                val diagObj = elem as? JsonObject
                    ?: throw SessionStorageException("Expected JSON object in measureDiagnostics array")
                readMeasureDiagnostic(diagObj)
            }
            val alignmentCurve = obj.requireArray("alignmentCurve").elements.map { elem ->
                val ptObj = elem as? JsonObject
                    ?: throw SessionStorageException("Expected JSON object in alignmentCurve array")
                readBeatAlignmentPoint(ptObj)
            }
            val pageLayouts = obj.requireArray("pageLayouts").elements.map { elem ->
                val boxObj = elem as? JsonObject
                    ?: throw SessionStorageException("Expected JSON object in pageLayouts array")
                readMeasureLayoutBox(boxObj)
            }
            val warnings = obj.optionalStringList("warnings")

            AnalysisReport(
                id = obj.requireString("id"),
                mode = parseEnum<AnalysisMode>(obj.requireString("mode"), "mode"),
                scoreTitle = obj.requireString("scoreTitle"),
                audioFileName = obj.requireString("audioFileName"),
                analysisDurationMs = obj.requireLong("analysisDurationMs"),
                alignmentConfidence = obj.requireFloat("alignmentConfidence"),
                overallPitchDriftCents = obj.optionalDouble("overallPitchDriftCents"),
                averageBpm = obj.optionalDouble("averageBpm"),
                expectedBpm = obj.optionalDouble("expectedBpm"),
                totalMeasures = obj.requireInt("totalMeasures"),
                issues = issues,
                measureDiagnostics = diagnostics,
                alignmentCurve = alignmentCurve,
                pageLayouts = pageLayouts,
                warnings = warnings
            )
        } catch (e: SessionStorageException) {
            throw e
        } catch (e: Exception) {
            throw SessionStorageException("Failed to deserialize AnalysisReport: ${e.message}", e)
        }
    }

    private fun readIssue(obj: JsonObject): ClinicIssue = ClinicIssue(
        id = obj.requireString("id"),
        category = parseEnum<IssueCategory>(obj.requireString("category"), "category"),
        type = parseEnum<IssueType>(obj.requireString("type"), "type"),
        severity = parseEnum<IssueSeverity>(obj.requireString("severity"), "severity"),
        measureNumber = obj.requireInt("measureNumber"),
        beatInMeasure = obj.requireDouble("beatInMeasure"),
        scoreStartSec = obj.requireDouble("scoreStartSec"),
        scoreEndSec = obj.requireDouble("scoreEndSec"),
        audioStartSec = obj.requireDouble("audioStartSec"),
        audioEndSec = obj.requireDouble("audioEndSec"),
        deviationCents = obj.optionalDouble("deviationCents"),
        deviationMs = obj.optionalDouble("deviationMs"),
        localBpm = obj.optionalDouble("localBpm"),
        expectedBpm = obj.optionalDouble("expectedBpm"),
        expectedMidiPitches = obj.optionalIntArray("expectedMidiPitches"),
        observedMidiPitch = obj.optionalInt("observedMidiPitch"),
        attributedParts = obj.optionalStringList("attributedParts"),
        attributionConfidence = parseEnum<AttributionConfidence>(
            obj.requireString("attributionConfidence"),
            "attributionConfidence"
        ),
        titleJa = obj.requireString("titleJa"),
        detailJa = obj.requireString("detailJa"),
        adviceJa = obj.requireString("adviceJa")
    )

    private fun readMeasureDiagnostic(obj: JsonObject): MeasureDiagnostic = MeasureDiagnostic(
        measureNumber = obj.requireInt("measureNumber"),
        pitchDriftCents = obj.optionalDouble("pitchDriftCents"),
        localBpm = obj.optionalDouble("localBpm"),
        issueIds = obj.optionalStringList("issueIds"),
        worstSeverity = obj.optionalString("worstSeverity")?.let {
            parseEnum<IssueSeverity>(it, "worstSeverity")
        }
    )

    private fun readBeatAlignmentPoint(obj: JsonObject): BeatAlignmentPoint = BeatAlignmentPoint(
        scoreSec = obj.requireDouble("scoreSec"),
        audioSec = obj.requireDouble("audioSec"),
        measureNumber = obj.requireInt("measureNumber"),
        beatInMeasure = obj.requireDouble("beatInMeasure"),
        localBpm = obj.requireDouble("localBpm"),
        similarity = obj.requireFloat("similarity")
    )

    private fun readMeasureLayoutBox(obj: JsonObject): MeasureLayoutBox = MeasureLayoutBox(
        measureNumber = obj.requireInt("measureNumber"),
        pageIndex = obj.requireInt("pageIndex"),
        systemIndex = obj.requireInt("systemIndex"),
        leftNorm = obj.requireFloat("leftNorm"),
        topNorm = obj.requireFloat("topNorm"),
        rightNorm = obj.requireFloat("rightNorm"),
        bottomNorm = obj.requireFloat("bottomNorm")
    )

    private inline fun <reified T : Enum<T>> parseEnum(raw: String, fieldName: String): T {
        return try {
            enumValueOf<T>(raw)
        } catch (e: IllegalArgumentException) {
            throw SessionStorageException("Unknown enum value '$raw' for field '$fieldName'", e)
        }
    }

    // -------------------------------------------------------------------------
    // Primitive JSON Writers
    // -------------------------------------------------------------------------

    private fun writeString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (i in value.indices) {
            val ch = value[i]
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    val code = ch.code
                    if (code < 0x20) {
                        sb.append("\\u")
                        sb.append(HEX_DIGITS[(code shr 12) and 0xF])
                        sb.append(HEX_DIGITS[(code shr 8) and 0xF])
                        sb.append(HEX_DIGITS[(code shr 4) and 0xF])
                        sb.append(HEX_DIGITS[code and 0xF])
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private fun writeRequiredDouble(sb: StringBuilder, value: Double, fieldName: String) {
        if (!value.isFinite()) {
            throw SessionStorageException("Non-finite Double value for '$fieldName': $value")
        }
        sb.append(value)
    }

    private fun writeNullableDouble(sb: StringBuilder, value: Double?) {
        if (value == null || !value.isFinite()) {
            sb.append("null")
        } else {
            sb.append(value)
        }
    }

    private fun writeRequiredFloat(sb: StringBuilder, value: Float, fieldName: String) {
        if (!value.isFinite()) {
            throw SessionStorageException("Non-finite Float value for '$fieldName': $value")
        }
        sb.append(value)
    }

    private fun writeNullableInt(sb: StringBuilder, value: Int?) {
        if (value == null) sb.append("null") else sb.append(value)
    }

    private fun writeIntArray(sb: StringBuilder, values: IntArray) {
        sb.append('[')
        for (i in values.indices) {
            if (i > 0) sb.append(',')
            sb.append(values[i])
        }
        sb.append(']')
    }

    private fun writeStringList(sb: StringBuilder, values: List<String>) {
        sb.append('[')
        values.forEachIndexed { idx, s ->
            if (idx > 0) sb.append(',')
            writeString(sb, s)
        }
        sb.append(']')
    }

    private const val HEX_DIGITS = "0123456789abcdef"

    // -------------------------------------------------------------------------
    // Recursive-Descent JSON AST & Parser
    // -------------------------------------------------------------------------

    internal sealed interface JsonValue

    internal data object JsonNull : JsonValue
    internal data class JsonBool(val value: Boolean) : JsonValue
    internal data class JsonString(val value: String) : JsonValue
    internal data class JsonNumber(val raw: String) : JsonValue {
        fun toLongOrThrow(fieldName: String): Long =
            raw.toLongOrNull() ?: throw SessionStorageException("Expected integer Long for '$fieldName', was '$raw'")

        fun toIntOrThrow(fieldName: String): Int {
            val l = toLongOrThrow(fieldName)
            if (l < Int.MIN_VALUE || l > Int.MAX_VALUE) {
                throw SessionStorageException("Integer overflow for '$fieldName': $raw")
            }
            return l.toInt()
        }

        fun toDoubleOrThrow(fieldName: String): Double {
            val d = raw.toDoubleOrNull()
                ?: throw SessionStorageException("Expected finite number for '$fieldName', was '$raw'")
            if (!d.isFinite()) {
                throw SessionStorageException("Non-finite number for '$fieldName': '$raw'")
            }
            return d
        }

        fun toFloatOrThrow(fieldName: String): Float {
            val f = raw.toFloatOrNull()
                ?: throw SessionStorageException("Expected finite float for '$fieldName', was '$raw'")
            if (!f.isFinite()) {
                throw SessionStorageException("Non-finite float for '$fieldName': '$raw'")
            }
            return f
        }
    }

    internal data class JsonArray(val elements: List<JsonValue>) : JsonValue
    internal data class JsonObject(val fields: Map<String, JsonValue>) : JsonValue {
        fun requireString(key: String): String =
            (fields[key] as? JsonString)?.value
                ?: throw SessionStorageException("Missing or non-string field '$key'")

        fun optionalString(key: String): String? = when (val v = fields[key]) {
            null, JsonNull -> null
            is JsonString -> v.value
            else -> throw SessionStorageException("Expected string or null for field '$key'")
        }

        fun requireLong(key: String): Long =
            (fields[key] as? JsonNumber)?.toLongOrThrow(key)
                ?: throw SessionStorageException("Missing or non-number field '$key'")

        fun requireInt(key: String): Int =
            (fields[key] as? JsonNumber)?.toIntOrThrow(key)
                ?: throw SessionStorageException("Missing or non-number field '$key'")

        fun optionalInt(key: String): Int? = when (val v = fields[key]) {
            null, JsonNull -> null
            is JsonNumber -> v.toIntOrThrow(key)
            else -> throw SessionStorageException("Expected int or null for field '$key'")
        }

        fun requireDouble(key: String): Double =
            (fields[key] as? JsonNumber)?.toDoubleOrThrow(key)
                ?: throw SessionStorageException("Missing or non-number field '$key'")

        fun optionalDouble(key: String): Double? = when (val v = fields[key]) {
            null, JsonNull -> null
            is JsonNumber -> v.toDoubleOrThrow(key)
            else -> throw SessionStorageException("Expected number or null for field '$key'")
        }

        fun requireFloat(key: String): Float =
            (fields[key] as? JsonNumber)?.toFloatOrThrow(key)
                ?: throw SessionStorageException("Missing or non-number field '$key'")

        fun requireArray(key: String): JsonArray =
            fields[key] as? JsonArray
                ?: throw SessionStorageException("Missing or non-array field '$key'")

        fun optionalStringList(key: String): List<String> = when (val v = fields[key]) {
            null, JsonNull -> emptyList()
            is JsonArray -> v.elements.map { elem ->
                (elem as? JsonString)?.value
                    ?: throw SessionStorageException("Expected string element in '$key'")
            }
            else -> throw SessionStorageException("Expected string array for field '$key'")
        }

        fun optionalIntArray(key: String): IntArray = when (val v = fields[key]) {
            null, JsonNull -> intArrayOf()
            is JsonArray -> IntArray(v.elements.size) { idx ->
                val elem = v.elements[idx] as? JsonNumber
                    ?: throw SessionStorageException("Expected int element in '$key'")
                elem.toIntOrThrow(key)
            }
            else -> throw SessionStorageException("Expected int array for field '$key'")
        }
    }

    internal fun parseJson(input: String, maxDepth: Int = MAX_JSON_DEPTH): JsonValue {
        return RecursiveDescentParser(input, maxDepth).parseRoot()
    }

    private class RecursiveDescentParser(
        private val input: String,
        private val maxDepth: Int
    ) {
        private var pos: Int = 0
        private val len: Int = input.length

        fun parseRoot(): JsonValue {
            skipWhitespace()
            if (pos >= len) {
                throw SessionStorageException("Empty JSON input")
            }
            val value = parseValue(depth = 0)
            skipWhitespace()
            if (pos < len) {
                throw SessionStorageException("Unexpected trailing character '${input[pos]}' at index $pos")
            }
            return value
        }

        private fun parseValue(depth: Int): JsonValue {
            if (depth > maxDepth) {
                throw SessionStorageException("JSON nesting depth exceeded maximum ($maxDepth)")
            }
            skipWhitespace()
            if (pos >= len) {
                throw SessionStorageException("Unexpected end of JSON input at index $pos")
            }
            return when (val ch = input[pos]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> JsonString(parseString())
                't' -> parseLiteral("true", JsonBool(true))
                'f' -> parseLiteral("false", JsonBool(false))
                'n' -> parseLiteral("null", JsonNull)
                '-', in '0'..'9' -> parseNumber()
                else -> throw SessionStorageException("Unexpected character '$ch' at index $pos")
            }
        }

        private fun parseObject(nextDepth: Int): JsonObject {
            if (nextDepth > maxDepth) {
                throw SessionStorageException("JSON nesting depth exceeded maximum ($maxDepth)")
            }
            pos++ // consume '{'
            skipWhitespace()
            val fields = LinkedHashMap<String, JsonValue>()
            if (pos < len && input[pos] == '}') {
                pos++
                return JsonObject(fields)
            }
            while (true) {
                skipWhitespace()
                if (pos >= len || input[pos] != '"') {
                    throw SessionStorageException("Expected string key in object at index $pos")
                }
                val key = parseString()
                skipWhitespace()
                if (pos >= len || input[pos] != ':') {
                    throw SessionStorageException("Expected ':' after key '$key' at index $pos")
                }
                pos++ // consume ':'
                val value = parseValue(nextDepth)
                fields[key] = value
                skipWhitespace()
                if (pos >= len) {
                    throw SessionStorageException("Unterminated JSON object at index $pos")
                }
                when (input[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonObject(fields)
                    }
                    else -> throw SessionStorageException("Expected ',' or '}' in object at index $pos")
                }
            }
        }

        private fun parseArray(nextDepth: Int): JsonArray {
            if (nextDepth > maxDepth) {
                throw SessionStorageException("JSON nesting depth exceeded maximum ($maxDepth)")
            }
            pos++ // consume '['
            skipWhitespace()
            val elements = ArrayList<JsonValue>()
            if (pos < len && input[pos] == ']') {
                pos++
                return JsonArray(elements)
            }
            while (true) {
                elements.add(parseValue(nextDepth))
                skipWhitespace()
                if (pos >= len) {
                    throw SessionStorageException("Unterminated JSON array at index $pos")
                }
                when (input[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonArray(elements)
                    }
                    else -> throw SessionStorageException("Expected ',' or ']' in array at index $pos")
                }
            }
        }

        private fun parseString(): String {
            pos++ // consume opening '"'
            val sb = StringBuilder()
            while (pos < len) {
                val ch = input[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (pos >= len) {
                            throw SessionStorageException("Unterminated escape sequence at end of input")
                        }
                        when (val esc = input[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> sb.append(parseUnicodeEscape())
                            else -> throw SessionStorageException("Invalid escape '\\$esc' at index ${pos - 1}")
                        }
                    }
                    ch.code < 0x20 -> {
                        throw SessionStorageException("Unescaped control character U+${ch.code.toString(16)} at index ${pos - 1}")
                    }
                    else -> sb.append(ch)
                }
            }
            throw SessionStorageException("Unterminated JSON string")
        }

        private fun parseUnicodeEscape(): Char {
            if (pos + 4 > len) {
                throw SessionStorageException("Incomplete \\uXXXX unicode escape at index $pos")
            }
            var codeUnit = 0
            for (i in 0 until 4) {
                val ch = input[pos++]
                val digit = when (ch) {
                    in '0'..'9' -> ch - '0'
                    in 'a'..'f' -> ch - 'a' + 10
                    in 'A'..'F' -> ch - 'A' + 10
                    else -> throw SessionStorageException("Invalid hex digit '$ch' in unicode escape at index ${pos - 1}")
                }
                codeUnit = (codeUnit shl 4) or digit
            }
            return codeUnit.toChar()
        }

        private fun parseNumber(): JsonNumber {
            val start = pos
            if (pos < len && input[pos] == '-') pos++
            if (pos >= len) {
                throw SessionStorageException("Invalid number at index $start")
            }
            if (input[pos] == '0') {
                pos++
            } else if (input[pos] in '1'..'9') {
                while (pos < len && input[pos] in '0'..'9') pos++
            } else {
                throw SessionStorageException("Invalid number digit '${input[pos]}' at index $pos")
            }
            if (pos < len && input[pos] == '.') {
                pos++
                if (pos >= len || input[pos] !in '0'..'9') {
                    throw SessionStorageException("Expected fractional digit at index $pos")
                }
                while (pos < len && input[pos] in '0'..'9') pos++
            }
            if (pos < len && (input[pos] == 'e' || input[pos] == 'E')) {
                pos++
                if (pos < len && (input[pos] == '+' || input[pos] == '-')) pos++
                if (pos >= len || input[pos] !in '0'..'9') {
                    throw SessionStorageException("Expected exponent digit at index $pos")
                }
                while (pos < len && input[pos] in '0'..'9') pos++
            }
            val raw = input.substring(start, pos)
            val asDouble = raw.toDoubleOrNull()
            if (asDouble == null || !asDouble.isFinite()) {
                throw SessionStorageException("Non-finite or unparseable number '$raw' at index $start")
            }
            return JsonNumber(raw)
        }

        private fun parseLiteral(expected: String, result: JsonValue): JsonValue {
            if (pos + expected.length > len || !input.regionMatches(pos, expected, 0, expected.length)) {
                throw SessionStorageException("Expected '$expected' at index $pos")
            }
            pos += expected.length
            return result
        }

        private fun skipWhitespace() {
            while (pos < len) {
                when (input[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }
    }
}
