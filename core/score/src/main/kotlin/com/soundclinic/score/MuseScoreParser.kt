package com.soundclinic.score

import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.ScorePart
import com.soundclinic.model.TimeSignature
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import kotlin.math.pow
import kotlin.math.round

/**
 * MuseScore 3 & 4 (`.mscz`, `.mscx`) parser producing [ScoreDocument].
 */
internal object MuseScoreParser {

    private const val DEFAULT_TEMPO_BPM = 120.0
    private val DEFAULT_TIME_SIG = TimeSignature(4, 4)

    private val GRACE_TAGS = setOf(
        "acciaccatura",
        "appoggiatura",
        "grace4",
        "grace8",
        "grace8after",
        "grace16",
        "grace16after",
        "grace32",
        "grace32after"
    )

    private data class TempoPoint(
        val beatOffset: Double,
        val bpm: Double
    )

    private data class MeasureTimingModel(
        val number: Int,
        val startSec: Double,
        val durationSec: Double,
        val measureBeats: Double,
        val timeSignature: TimeSignature,
        val tempoBpm: Double,
        val keyFifths: Int,
        val rehearsalMark: String?,
        val tempoPoints: List<TempoPoint>
    ) {
        fun beatToSecOffset(beatOffset: Double): Double {
            if (!beatOffset.isFinite()) {
                throw ScoreParseException("Non-finite beat offset in MuseScore measure $number")
            }
            val clampedBeat = beatOffset.coerceAtLeast(0.0)
            if (tempoPoints.size <= 1) {
                val bpm = tempoPoints.firstOrNull()?.bpm ?: tempoBpm
                return ScoreIoSecurity.requireValidTimeSec(clampedBeat * 60.0 / bpm, "measure beat offset")
            }
            var sec = 0.0
            var cursor = 0.0
            var currentBpm = tempoPoints.first().bpm
            for (tp in tempoPoints) {
                if (tp.beatOffset >= clampedBeat) break
                if (tp.beatOffset > cursor) {
                    sec += (tp.beatOffset - cursor) * 60.0 / currentBpm
                    if (!sec.isFinite() || sec > ScoreIoSecurity.MAX_SCORE_DURATION_SEC) {
                        throw ScoreParseException("MuseScore timing overflow in measure $number")
                    }
                    cursor = tp.beatOffset
                }
                currentBpm = tp.bpm
            }
            if (clampedBeat > cursor) {
                sec += (clampedBeat - cursor) * 60.0 / currentBpm
            }
            return ScoreIoSecurity.requireValidTimeSec(sec, "measure beat offset")
        }
    }

    private data class MutablePartMeta(
        val id: String,
        val name: String,
        val shortName: String,
        var clef: String = "G",
        var octaveShift: Int = 0,
        val midiChannel: Int = 0,
        val midiProgram: Int = 0,
        var isPercussion: Boolean = false
    )

    fun parse(bytes: ByteArray, normalizedFileName: String): ScoreDocument {
        val mscxBytes = extractMscxBytes(bytes, normalizedFileName)
        val doc = ScoreIoSecurity.parseXmlSecurely(mscxBytes)
        val root = doc.documentElement
            ?: throw ScoreParseException("MuseScore document has no root element")
        if (root.nodeName != "museScore") {
            throw ScoreParseException(
                "Unsupported MuseScore root element '<${root.nodeName}>'; expected '<museScore>'"
            )
        }

        val scoreEl = ScoreIoSecurity.firstChildByTag(root, "Score")
            ?: throw ScoreParseException("MuseScore document contains no <Score> element")

        val staffElements = ScoreIoSecurity.childElementsByTag(scoreEl, "Staff")
        if (staffElements.isEmpty()) {
            throw ScoreParseException("MuseScore document contains no <Staff> elements")
        }

        val title = resolveTitle(scoreEl, staffElements.first(), normalizedFileName)
        val composer = resolveComposer(scoreEl, staffElements.first())
        val (partsMeta, staffIndexToPart) = parseParts(scoreEl, staffElements.size)

        val primaryMeasures = ScoreIoSecurity.childElementsByTag(staffElements.first(), "Measure")
        if (primaryMeasures.isEmpty()) {
            throw ScoreParseException("MuseScore document contains no <Measure> elements")
        }

        val timingModels = buildMeasureTimeline(primaryMeasures)

        val allNotes = ArrayList<NoteEvent>(primaryMeasures.size * staffElements.size * 4)
        for ((staffIdx, staffEl) in staffElements.withIndex()) {
            val partMeta = staffIndexToPart[staffIdx] ?: partsMeta.getOrElse(staffIdx) { partsMeta.first() }
            parseStaffNotes(staffEl, partMeta, timingModels, allNotes)
        }

        allNotes.sortWith(compareBy<NoteEvent> { it.startSec }.thenBy { it.partId }.thenBy { it.midiPitch })

        val measures = timingModels.map { tm ->
            MeasureInfo(
                number = tm.number,
                startSec = tm.startSec,
                durationSec = tm.durationSec,
                timeSignature = tm.timeSignature,
                tempoBpm = tm.tempoBpm,
                keyFifths = tm.keyFifths,
                rehearsalMark = tm.rehearsalMark
            )
        }

        val totalDurationSec = ScoreIoSecurity.requireValidTimeSec(
            measures.lastOrNull()?.let { it.startSec + it.durationSec } ?: 0.0,
            "totalDurationSec"
        )
        val parts = partsMeta.map { m ->
            ScorePart(
                id = m.id,
                name = m.name,
                shortName = m.shortName,
                clef = m.clef,
                octaveShift = m.octaveShift,
                midiChannel = m.midiChannel,
                midiProgram = m.midiProgram,
                isPercussion = m.isPercussion
            )
        }

        return ScoreDocument(
            title = title,
            composer = composer,
            format = ScoreFormat.MUSESCORE,
            parts = parts,
            measures = measures,
            notes = allNotes,
            pageLayouts = emptyList(),
            totalDurationSec = totalDurationSec,
            hasExplicitPageLayout = false,
            sourceFileName = normalizedFileName
        )
    }

    private fun extractMscxBytes(bytes: ByteArray, fileName: String): ByteArray {
        val isMscz = fileName.lowercase().endsWith(".mscz") || ScoreIoSecurity.isZipMagic(bytes)
        if (!isMscz) return bytes

        val entries = ScoreIoSecurity.extractZipEntries(bytes) { path ->
            val lower = path.lowercase()
            lower == "meta-inf/container.xml" || lower.endsWith(".mscx")
        }
        if (entries.isEmpty()) {
            throw ScoreParseException("MSCZ archive '$fileName' contains no .mscx score entry")
        }

        val containerKey = entries.keys.firstOrNull { it.equals("META-INF/container.xml", ignoreCase = true) }
        if (containerKey != null) {
            val containerDoc = ScoreIoSecurity.parseXmlSecurely(entries.getValue(containerKey))
            val rootPath = extractMscxRootfilePath(containerDoc)
            if (rootPath != null) {
                val safePath = ScoreIoSecurity.normalizeAndValidateZipPath(rootPath)
                val match = entries[safePath]
                    ?: entries.entries.firstOrNull { it.key.equals(safePath, ignoreCase = true) }?.value
                if (match != null) return match
            }
        }

        return entries.entries.firstOrNull { (path, _) -> path.lowercase().endsWith(".mscx") }?.value
            ?: throw ScoreParseException("MSCZ archive '$fileName' contains no .mscx rootfile")
    }

    private fun extractMscxRootfilePath(doc: Document): String? {
        val rootfiles = doc.getElementsByTagName("rootfile")
        for (i in 0 until rootfiles.length) {
            val el = rootfiles.item(i) as? Element ?: continue
            val fullPath = el.getAttribute("full-path").trim()
            if (fullPath.lowercase().endsWith(".mscx")) {
                return fullPath
            }
        }
        return null
    }

    private fun resolveTitle(scoreEl: Element, firstStaff: Element, normalizedFileName: String): String {
        val metaTitle = findMetaTag(scoreEl, "workTitle")
        if (!ScoreIoSecurity.isPlaceholderTitle(metaTitle)) {
            return metaTitle!!.trim()
        }

        val vboxTitle = findVBoxText(firstStaff, "title")
        if (!ScoreIoSecurity.isPlaceholderTitle(vboxTitle)) {
            return vboxTitle!!.trim()
        }

        val stem = ScoreIoSecurity.fileNameStem(normalizedFileName)
        return stem.ifBlank { "Untitled Score" }
    }

    private fun resolveComposer(scoreEl: Element, firstStaff: Element): String {
        val metaComposer = findMetaTag(scoreEl, "composer")
        if (!ScoreIoSecurity.isPlaceholderComposer(metaComposer)) {
            return metaComposer!!.trim()
        }
        val vboxComposer = findVBoxText(firstStaff, "composer")
        if (!vboxComposer.isNullOrBlank()) {
            return vboxComposer.trim()
        }
        return metaComposer?.trim().orEmpty()
    }

    private fun findMetaTag(scoreEl: Element, name: String): String? =
        ScoreIoSecurity.childElementsByTag(scoreEl, "metaTag")
            .firstOrNull { it.getAttribute("name").equals(name, ignoreCase = true) }
            ?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    private fun findVBoxText(staffEl: Element, styleName: String): String? {
        for (vbox in ScoreIoSecurity.childElementsByTag(staffEl, "VBox")) {
            for (textEl in ScoreIoSecurity.childElementsByTag(vbox, "Text")) {
                val style = ScoreIoSecurity.firstChildText(textEl, "style")
                if (style.equals(styleName, ignoreCase = true)) {
                    val textNode = ScoreIoSecurity.firstChildByTag(textEl, "text")
                    val cleaned = extractPlainText(textNode)
                    if (cleaned.isNotEmpty()) return cleaned
                }
            }
        }
        return null
    }

    private fun parseParts(
        scoreEl: Element,
        staffCount: Int
    ): Pair<MutableList<MutablePartMeta>, Map<Int, MutablePartMeta>> {
        val partElements = ScoreIoSecurity.childElementsByTag(scoreEl, "Part")
        val parts = ArrayList<MutablePartMeta>()
        val staffToPart = HashMap<Int, MutablePartMeta>()
        var staffCursor = 0

        if (partElements.isEmpty()) {
            for (i in 0 until staffCount) {
                val meta = MutablePartMeta(
                    id = "P${i + 1}",
                    name = "Part ${i + 1}",
                    shortName = "P${i + 1}",
                    midiChannel = i % 16
                )
                parts.add(meta)
                staffToPart[i] = meta
            }
            return parts to staffToPart
        }

        for ((idx, partEl) in partElements.withIndex()) {
            val rawId = partEl.getAttribute("id").trim()
            val id = if (rawId.isNotEmpty()) "P$rawId" else "P${idx + 1}"
            val partStaves = ScoreIoSecurity.childElementsByTag(partEl, "Staff")
            val instrumentEl = ScoreIoSecurity.firstChildByTag(partEl, "Instrument")

            // CRITICAL: Prefer Staff/longName and Instrument/longName over Part/trackName
            // because MuseScore 4 stores playback synth names in <trackName>.
            val staffLongName = partStaves.firstNotNullOfOrNull {
                extractPlainText(ScoreIoSecurity.firstChildByTag(it, "longName")).takeIf { s -> s.isNotEmpty() }
            }
            val instLongName = instrumentEl?.let {
                extractPlainText(ScoreIoSecurity.firstChildByTag(it, "longName")).takeIf { s -> s.isNotEmpty() }
            }
            val partTrackName = ScoreIoSecurity.firstChildText(partEl, "trackName")
            val instTrackName = instrumentEl?.let { ScoreIoSecurity.firstChildText(it, "trackName") }

            val name = staffLongName
                ?: instLongName
                ?: partTrackName
                ?: instTrackName
                ?: "Part ${idx + 1}"

            val staffShortName = partStaves.firstNotNullOfOrNull {
                extractPlainText(ScoreIoSecurity.firstChildByTag(it, "shortName")).takeIf { s -> s.isNotEmpty() }
            }
            val instShortName = instrumentEl?.let {
                extractPlainText(ScoreIoSecurity.firstChildByTag(it, "shortName")).takeIf { s -> s.isNotEmpty() }
            }
            val shortName = staffShortName ?: instShortName ?: name

            val channelEl = instrumentEl?.let { ScoreIoSecurity.firstChildByTag(it, "Channel") }
            val midiProgram = channelEl?.let { ch ->
                ScoreIoSecurity.firstChildByTag(ch, "program")?.getAttribute("value")?.toIntOrNull()
            }?.coerceIn(0, 127) ?: 0
            val midiChannel = channelEl?.let { ch ->
                ScoreIoSecurity.firstChildText(ch, "midiChannel")?.toIntOrNull()
            }?.coerceIn(0, 15) ?: (idx % 16)

            val staffTypePercussion = partStaves.any { st ->
                ScoreIoSecurity.firstChildByTag(st, "StaffType")
                    ?.getAttribute("group").equals("percussion", ignoreCase = true)
            }
            val drumset = instrumentEl?.let { ScoreIoSecurity.firstChildText(it, "drumset") == "1" } == true
            val isPercussion = staffTypePercussion || drumset || midiChannel == 9

            val (clef, octaveShift) = resolveInitialClef(partStaves, instrumentEl)

            val meta = MutablePartMeta(
                id = id,
                name = name,
                shortName = shortName,
                clef = clef,
                octaveShift = octaveShift,
                midiChannel = midiChannel,
                midiProgram = midiProgram,
                isPercussion = isPercussion
            )
            parts.add(meta)

            val declaredStaves = partStaves.size.coerceAtLeast(1)
            for (s in 0 until declaredStaves) {
                staffToPart[staffCursor++] = meta
            }
        }

        return parts to staffToPart
    }

    private fun resolveInitialClef(
        partStaves: List<Element>,
        instrumentEl: Element?
    ): Pair<String, Int> {
        val staffDefaultClef = partStaves.firstNotNullOfOrNull {
            ScoreIoSecurity.firstChildText(it, "defaultClef")
                ?: ScoreIoSecurity.firstChildText(it, "defaultConcertClef")
        }
        if (staffDefaultClef != null) return parseMuseScoreClef(staffDefaultClef)

        val instClef = instrumentEl?.let { inst ->
            ScoreIoSecurity.childElementsByTag(inst, "clef")
                .firstOrNull { !it.hasAttribute("staff") || it.getAttribute("staff") == "1" }
                ?.textContent?.trim()?.takeIf { it.isNotEmpty() }
        }
        if (instClef != null) return parseMuseScoreClef(instClef)

        return "G" to 0
    }

    private fun parseMuseScoreClef(raw: String): Pair<String, Int> {
        val code = raw.trim().uppercase()
        return when {
            code.startsWith("G8VB") -> "G" to -1
            code.startsWith("G15MB") -> "G" to -2
            code.startsWith("G8VA") -> "G" to 1
            code.startsWith("G15MA") -> "G" to 2
            code.startsWith("F8VB") -> "F" to -1
            code.startsWith("F8VA") -> "F" to 1
            code.startsWith("F") -> "F" to 0
            code.startsWith("C") -> "C" to 0
            code.startsWith("PERC") -> "percussion" to 0
            else -> "G" to 0
        }
    }

    private fun buildMeasureTimeline(measureElements: List<Element>): List<MeasureTimingModel> {
        val models = ArrayList<MeasureTimingModel>(measureElements.size)
        var currentTimeSig = DEFAULT_TIME_SIG
        var currentKeyFifths = 0
        var currentTempo = DEFAULT_TEMPO_BPM
        var cumulativeSec = 0.0

        for ((idx, mEl) in measureElements.withIndex()) {
            val measureNumber = idx + 1
            val explicitLenBeats = parseFractionToBeats(mEl.getAttribute("len").trim())

            var rehearsalMark: String? = null
            val measureTempoPoints = ArrayList<TempoPoint>()
            val voices = ScoreIoSecurity.childElementsByTag(mEl, "voice")

            for ((vIdx, voiceEl) in voices.withIndex()) {
                var beatCursor = 0.0
                val tupletStack = ArrayDeque<Double>()

                for (child in ScoreIoSecurity.childElements(voiceEl)) {
                    when (child.nodeName) {
                        "TimeSig" -> {
                            val sigN = ScoreIoSecurity.firstChildText(child, "sigN")?.toIntOrNull()
                            val sigD = ScoreIoSecurity.firstChildText(child, "sigD")?.toIntOrNull()
                            if (sigN != null && sigN > 0 && sigD != null && isPowerOfTwo(sigD)) {
                                currentTimeSig = TimeSignature(sigN, sigD)
                            }
                        }

                        "KeySig" -> {
                            val key = ScoreIoSecurity.firstChildText(child, "concertKey")?.toIntOrNull()
                                ?: ScoreIoSecurity.firstChildText(child, "accidental")?.toIntOrNull()
                            if (key != null) {
                                currentKeyFifths = key.coerceIn(-7, 7)
                            }
                        }

                        "Tempo" -> {
                            val bps = ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(child, "tempo"))
                            if (bps != null && bps > 0.0) {
                                // MuseScore stores <tempo> in quarter-note beats per second
                                val rawBpm = bps * 60.0
                                val cleanBpm = round(rawBpm * 100.0) / 100.0
                                if (cleanBpm.isFinite() && cleanBpm in ScoreIoSecurity.MIN_TEMPO_BPM..ScoreIoSecurity.MAX_TEMPO_BPM) {
                                    val validCursor = ScoreIoSecurity.requireValidBeat(beatCursor, "tempo beatCursor")
                                    measureTempoPoints.removeAll { kotlin.math.abs(it.beatOffset - validCursor) < 1e-6 }
                                    measureTempoPoints.add(TempoPoint(validCursor, cleanBpm))
                                }
                            }
                        }

                        "RehearsalMark" -> {
                            if (rehearsalMark == null) {
                                val text = extractPlainText(ScoreIoSecurity.firstChildByTag(child, "text"))
                                if (text.isNotEmpty()) rehearsalMark = text
                            }
                        }

                        "Tuplet" -> {
                            tupletStack.addLast(parseTupletRatio(child))
                        }

                        "endTuplet" -> {
                            if (tupletStack.isNotEmpty()) tupletStack.removeLast()
                        }

                        "location" -> {
                            val delta = parseFractionToBeats(ScoreIoSecurity.firstChildText(child, "fractions"))
                            if (delta != null) {
                                beatCursor = ScoreIoSecurity.requireValidBeat(
                                    (beatCursor + delta).coerceAtLeast(0.0),
                                    "beatCursor"
                                )
                            }
                        }

                        "Rest" -> {
                            if (vIdx == 0) {
                                val dur = computeDurationBeats(
                                    element = child,
                                    measureBeats = explicitLenBeats ?: currentTimeSig.beatsPerMeasure,
                                    tupletRatio = currentTupletMultiplier(tupletStack)
                                )
                                beatCursor = ScoreIoSecurity.requireValidBeat(beatCursor + dur, "beatCursor")
                            }
                        }

                        "Chord" -> {
                            if (vIdx == 0 && !isGraceChord(child)) {
                                val dur = computeDurationBeats(
                                    element = child,
                                    measureBeats = explicitLenBeats ?: currentTimeSig.beatsPerMeasure,
                                    tupletRatio = currentTupletMultiplier(tupletStack)
                                )
                                beatCursor = ScoreIoSecurity.requireValidBeat(beatCursor + dur, "beatCursor")
                            }
                        }
                    }
                }
            }

            measureTempoPoints.sortBy { it.beatOffset }
            val effectiveTempoPoints = ArrayList<TempoPoint>()
            val firstAtZero = measureTempoPoints.firstOrNull { it.beatOffset <= 1e-6 }
            if (firstAtZero != null) {
                currentTempo = firstAtZero.bpm
                effectiveTempoPoints.add(TempoPoint(0.0, currentTempo))
                measureTempoPoints.filter { it.beatOffset > 1e-6 }.forEach {
                    effectiveTempoPoints.add(it)
                    currentTempo = it.bpm
                }
            } else {
                effectiveTempoPoints.add(TempoPoint(0.0, currentTempo))
                measureTempoPoints.forEach {
                    effectiveTempoPoints.add(it)
                    currentTempo = it.bpm
                }
            }

            val measureStartTempo = effectiveTempoPoints.first().bpm
            val measureBeats = ScoreIoSecurity.requireValidBeat(
                (explicitLenBeats ?: currentTimeSig.beatsPerMeasure).coerceAtLeast(0.0),
                "measureBeats"
            )
            val model = MeasureTimingModel(
                number = measureNumber,
                startSec = cumulativeSec,
                durationSec = 1.0,
                measureBeats = measureBeats,
                timeSignature = currentTimeSig,
                tempoBpm = measureStartTempo,
                keyFifths = currentKeyFifths,
                rehearsalMark = rehearsalMark,
                tempoPoints = effectiveTempoPoints
            )
            val exactDurationSec = ScoreIoSecurity.requireValidTimeSec(
                model.beatToSecOffset(measureBeats).coerceAtLeast(1e-4),
                "measure durationSec"
            )
            models.add(model.copy(durationSec = exactDurationSec))
            cumulativeSec = ScoreIoSecurity.requireValidTimeSec(
                cumulativeSec + exactDurationSec,
                "cumulative score duration"
            )
        }

        return models
    }

    private fun parseStaffNotes(
        staffEl: Element,
        meta: MutablePartMeta,
        timingModels: List<MeasureTimingModel>,
        outNotes: MutableList<NoteEvent>
    ) {
        val measureElements = ScoreIoSecurity.childElementsByTag(staffEl, "Measure")
        var sawInlineClef = false
        val openMs3TieIds = HashSet<String>()

        for ((idx, mEl) in measureElements.withIndex()) {
            if (idx >= timingModels.size) break
            val tm = timingModels[idx]

            for (voiceEl in ScoreIoSecurity.childElementsByTag(mEl, "voice")) {
                var beatCursor = 0.0
                val tupletStack = ArrayDeque<Double>()

                for (child in ScoreIoSecurity.childElements(voiceEl)) {
                    when (child.nodeName) {
                        "Clef" -> {
                            if (!sawInlineClef) {
                                val clefType = ScoreIoSecurity.firstChildText(child, "concertClefType")
                                    ?: ScoreIoSecurity.firstChildText(child, "transposingClefType")
                                if (clefType != null) {
                                    val (c, oct) = parseMuseScoreClef(clefType)
                                    meta.clef = c
                                    meta.octaveShift = oct
                                    if (c == "percussion") meta.isPercussion = true
                                    sawInlineClef = true
                                }
                            }
                        }

                        "Tuplet" -> tupletStack.addLast(parseTupletRatio(child))

                        "endTuplet" -> if (tupletStack.isNotEmpty()) tupletStack.removeLast()

                        "location" -> {
                            val delta = parseFractionToBeats(ScoreIoSecurity.firstChildText(child, "fractions"))
                            if (delta != null) {
                                beatCursor = ScoreIoSecurity.requireValidBeat(
                                    (beatCursor + delta).coerceAtLeast(0.0),
                                    "beatCursor"
                                )
                            }
                        }

                        "Rest" -> {
                            val durBeats = computeDurationBeats(
                                element = child,
                                measureBeats = tm.measureBeats,
                                tupletRatio = currentTupletMultiplier(tupletStack)
                            )
                            beatCursor = ScoreIoSecurity.requireValidBeat(beatCursor + durBeats, "beatCursor")
                        }

                        "Chord" -> {
                            val isGrace = isGraceChord(child)
                            val durBeats = if (isGrace) {
                                0.0
                            } else {
                                computeDurationBeats(
                                    element = child,
                                    measureBeats = tm.measureBeats,
                                    tupletRatio = currentTupletMultiplier(tupletStack)
                                )
                            }

                            val lyric = ScoreIoSecurity.childElementsByTag(child, "Lyrics")
                                .firstNotNullOfOrNull { lyrEl ->
                                    extractPlainText(ScoreIoSecurity.firstChildByTag(lyrEl, "text"))
                                        .takeIf { it.isNotEmpty() }
                                }

                            val validBeatCursor = ScoreIoSecurity.requireValidBeat(beatCursor, "note beatCursor")
                            val startOffsetSec = tm.beatToSecOffset(validBeatCursor)
                            val endOffsetSec = tm.beatToSecOffset(validBeatCursor + durBeats)
                            val noteStartSec = ScoreIoSecurity.requireValidTimeSec(
                                (tm.startSec + startOffsetSec).coerceAtLeast(0.0),
                                "note startSec"
                            )
                            val noteDurSec = if (isGrace) {
                                0.0
                            } else {
                                ScoreIoSecurity.requireValidTimeSec(
                                    (endOffsetSec - startOffsetSec).coerceAtLeast(0.0),
                                    "note durationSec"
                                )
                            }

                            for (noteEl in ScoreIoSecurity.childElementsByTag(child, "Note")) {
                                val pitch = ScoreIoSecurity.firstChildText(noteEl, "pitch")?.toIntOrNull()
                                    ?: continue
                                val clampedPitch = pitch.coerceIn(0, 127)
                                val isTieContinuation = detectTieContinuation(noteEl, openMs3TieIds)

                                outNotes.add(
                                    NoteEvent(
                                        partId = meta.id,
                                        measureNumber = tm.number,
                                        beatInMeasure = validBeatCursor,
                                        startSec = noteStartSec,
                                        durationSec = noteDurSec,
                                        midiPitch = clampedPitch,
                                        isTieContinuation = isTieContinuation,
                                        lyric = lyric,
                                        isGrace = isGrace
                                    )
                                )
                            }

                            if (!isGrace) {
                                beatCursor = ScoreIoSecurity.requireValidBeat(validBeatCursor + durBeats, "beatCursor")
                            }
                        }
                    }
                }
            }
        }
    }

    private fun detectTieContinuation(noteEl: Element, openMs3TieIds: MutableSet<String>): Boolean {
        var isContinuation = false

        // MuseScore 4 & 3.x Spanner form: <Spanner type="Tie"><prev>...</prev></Spanner>
        for (spanner in ScoreIoSecurity.childElementsByTag(noteEl, "Spanner")) {
            if (spanner.getAttribute("type").equals("Tie", ignoreCase = true)) {
                if (ScoreIoSecurity.firstChildByTag(spanner, "prev") != null) {
                    isContinuation = true
                }
            }
        }

        // Legacy MuseScore 2/3 form: <Tie id="2"/> starts a tie, <endSpanner id="2"/> terminates it
        for (tie in ScoreIoSecurity.childElementsByTag(noteEl, "Tie")) {
            val tieId = tie.getAttribute("id").trim()
            if (tieId.isNotEmpty()) {
                openMs3TieIds.add(tieId)
            }
        }
        for (endSpanner in ScoreIoSecurity.childElementsByTag(noteEl, "endSpanner")) {
            val id = endSpanner.getAttribute("id").trim()
            if (id.isNotEmpty() && openMs3TieIds.remove(id)) {
                isContinuation = true
            }
        }

        return isContinuation
    }

    private fun isGraceChord(chordEl: Element): Boolean {
        for (child in ScoreIoSecurity.childElements(chordEl)) {
            if (child.nodeName in GRACE_TAGS) return true
        }
        return false
    }

    private fun parseTupletRatio(tupletEl: Element): Double {
        val normal = ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(tupletEl, "normalNotes")) ?: 2.0
        val actual = ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(tupletEl, "actualNotes")) ?: 3.0
        if (normal <= 0.0 || actual <= 0.0) return 1.0
        val ratio = normal / actual
        if (!ratio.isFinite() || ratio !in ScoreIoSecurity.MIN_TUPLET_RATIO..ScoreIoSecurity.MAX_TUPLET_RATIO) {
            throw ScoreParseException("MuseScore tuplet ratio out of supported bounds (${ScoreIoSecurity.MIN_TUPLET_RATIO}..${ScoreIoSecurity.MAX_TUPLET_RATIO}): $ratio")
        }
        return ratio
    }

    private fun currentTupletMultiplier(stack: ArrayDeque<Double>): Double {
        var mult = 1.0
        for (ratio in stack) {
            mult *= ratio
            if (!mult.isFinite() || mult !in ScoreIoSecurity.MIN_TUPLET_RATIO..ScoreIoSecurity.MAX_TUPLET_RATIO) {
                throw ScoreParseException("Nested MuseScore tuplet multiplier out of supported bounds: $mult")
            }
        }
        return mult
    }

    private fun computeDurationBeats(
        element: Element,
        measureBeats: Double,
        tupletRatio: Double
    ): Double {
        val durationType = ScoreIoSecurity.firstChildText(element, "durationType")?.lowercase() ?: "quarter"
        if (durationType == "measure") {
            val explicitDur = parseFractionToBeats(ScoreIoSecurity.firstChildText(element, "duration"))
            return ScoreIoSecurity.requireValidBeat((explicitDur ?: measureBeats).coerceAtLeast(0.0), "durationBeats")
        }
        val baseBeats = when (durationType) {
            "long" -> 16.0
            "breve" -> 8.0
            "whole" -> 4.0
            "half" -> 2.0
            "quarter" -> 1.0
            "eighth" -> 0.5
            "16th" -> 0.25
            "32nd" -> 0.125
            "64th" -> 0.0625
            "128th" -> 0.03125
            "256th" -> 0.015625
            else -> 1.0
        }
        val dots = ScoreIoSecurity.firstChildText(element, "dots")?.toIntOrNull()?.coerceIn(0, 4) ?: 0
        val dotMultiplier = if (dots == 0) 1.0 else (2.0 - 0.5.pow(dots))
        return ScoreIoSecurity.requireValidBeat(baseBeats * dotMultiplier * tupletRatio, "durationBeats")
    }

    private fun parseFractionToBeats(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().split('/')
        if (parts.size != 2) return null
        val num = ScoreIoSecurity.parseFiniteDouble(parts[0]) ?: return null
        val den = ScoreIoSecurity.parseFiniteDouble(parts[1]) ?: return null
        if (den == 0.0) return null
        val beats = 4.0 * num / den
        if (!beats.isFinite() || kotlin.math.abs(beats) > ScoreIoSecurity.MAX_BEAT_VALUE) {
            throw ScoreParseException("MuseScore fraction beats overflow: '$raw'")
        }
        return beats
    }

    private fun extractPlainText(node: Node?): String {
        if (node == null) return ""
        val sb = StringBuilder()
        appendPlainText(node, sb)
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    private fun appendPlainText(node: Node, out: StringBuilder) {
        when (node.nodeType) {
            Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> out.append(node.nodeValue)
            Node.ELEMENT_NODE -> {
                if (node.nodeName.equals("br", ignoreCase = true)) {
                    out.append(' ')
                } else if (!node.nodeName.equals("sym", ignoreCase = true)) {
                    var child = node.firstChild
                    while (child != null) {
                        appendPlainText(child, out)
                        child = child.nextSibling
                    }
                }
            }
        }
    }

    private fun isPowerOfTwo(v: Int): Boolean = v > 0 && (v and (v - 1)) == 0
}
