package com.soundclinic.score

import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.MeasureLayoutBox
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.ScorePart
import com.soundclinic.model.TimeSignature
import org.w3c.dom.Document
import org.w3c.dom.Element
import kotlin.math.roundToInt

/**
 * MusicXML (`.mxl`, `.xml`, `.musicxml`) parser producing [ScoreDocument] with
 * exact variable-meter/tempo timing and explicit page/system measure layout boxes.
 */
internal object MusicXmlParser {

    private const val DEFAULT_TEMPO_BPM = 120.0
    private const val DEFAULT_PAGE_WIDTH = 1200.0
    private const val DEFAULT_PAGE_HEIGHT = 1700.0
    private const val MIN_PAGE_DIMENSION_TENTHS = 10.0
    private val DEFAULT_TIME_SIG = TimeSignature(4, 4)

    private data class PageLayoutConfig(
        val pageWidth: Double,
        val pageHeight: Double,
        val leftMargin: Double,
        val rightMargin: Double,
        val topMargin: Double,
        val bottomMargin: Double,
        val isExplicit: Boolean
    )

    private data class TempoPoint(
        val beatOffset: Double,
        val bpm: Double
    )

    private data class MeasureTimingModel(
        val number: Int,
        val startSec: Double,
        val durationSec: Double,
        val timeSignature: TimeSignature,
        val tempoBpm: Double,
        val keyFifths: Int,
        val rehearsalMark: String?,
        val pageIndex: Int,
        val systemIndex: Int,
        val widthTenths: Double?,
        val systemLeftMargin: Double?,
        val systemRightMargin: Double?,
        val topSystemDistance: Double?,
        val systemDistance: Double?,
        val tempoPoints: List<TempoPoint>
    ) {
        fun beatToSecOffset(beatOffset: Double): Double {
            if (!beatOffset.isFinite()) {
                throw ScoreParseException("Non-finite beat offset in MusicXML measure $number")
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
                        throw ScoreParseException("MusicXML timing overflow in measure $number")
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
        val xmlBytes = extractXmlBytes(bytes, normalizedFileName)
        val doc = ScoreIoSecurity.parseXmlSecurely(xmlBytes)
        val root = doc.documentElement
            ?: throw ScoreParseException("MusicXML document has no root element")
        if (root.nodeName != "score-partwise") {
            throw ScoreParseException(
                "Unsupported MusicXML root element '<${root.nodeName}>'; expected '<score-partwise>'"
            )
        }

        val title = resolveTitle(root, normalizedFileName)
        val composer = resolveComposer(root)
        val pageConfig = parsePageLayout(root)
        val partMetaList = parsePartList(root)
        val partMetaById = partMetaList.associateBy { it.id }.toMutableMap()

        val partElements = ScoreIoSecurity.childElementsByTag(root, "part")
        if (partElements.isEmpty()) {
            throw ScoreParseException("MusicXML document contains no <part> elements")
        }

        // Ensure every <part> element has metadata even if <part-list> omitted it
        for ((idx, partEl) in partElements.withIndex()) {
            val partId = partEl.getAttribute("id").trim().ifEmpty { "P${idx + 1}" }
            if (partId !in partMetaById) {
                val fallback = MutablePartMeta(
                    id = partId,
                    name = partId,
                    shortName = partId,
                    midiChannel = idx % 16
                )
                partMetaList.add(fallback)
                partMetaById[partId] = fallback
            }
        }

        // Build global measure timeline from first part (with fallback tempo/rehearsal scan across parts)
        val primaryMeasures = ScoreIoSecurity.childElementsByTag(partElements.first(), "measure")
        if (primaryMeasures.isEmpty()) {
            throw ScoreParseException("MusicXML document contains no <measure> elements")
        }

        val (timingModels, sawExplicitLayoutHint) = buildMeasureTimeline(primaryMeasures)
        val hasExplicitLayout = pageConfig.isExplicit || sawExplicitLayoutHint

        // Extract notes and clef metadata for all parts
        val allNotes = ArrayList<NoteEvent>(primaryMeasures.size * partElements.size * 4)
        for ((partIdx, partEl) in partElements.withIndex()) {
            val partId = partEl.getAttribute("id").trim().ifEmpty { "P${partIdx + 1}" }
            val meta = partMetaById.getValue(partId)
            parsePartNotes(partEl, meta, timingModels, allNotes)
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
                rehearsalMark = tm.rehearsalMark,
                pageIndex = tm.pageIndex,
                systemIndex = tm.systemIndex,
                widthTenths = tm.widthTenths
            )
        }

        val totalDurationSec = ScoreIoSecurity.requireValidTimeSec(
            measures.lastOrNull()?.let { it.startSec + it.durationSec } ?: 0.0,
            "totalDurationSec"
        )
        val pageLayouts = if (hasExplicitLayout) {
            buildExplicitPageLayouts(timingModels, pageConfig)
        } else {
            emptyList()
        }

        val parts = partMetaList.map { m ->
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
            format = ScoreFormat.MUSIC_XML,
            parts = parts,
            measures = measures,
            notes = allNotes,
            pageLayouts = pageLayouts,
            totalDurationSec = totalDurationSec,
            hasExplicitPageLayout = hasExplicitLayout,
            sourceFileName = normalizedFileName
        )
    }

    private fun extractXmlBytes(bytes: ByteArray, fileName: String): ByteArray {
        val isMxl = fileName.lowercase().endsWith(".mxl") || ScoreIoSecurity.isZipMagic(bytes)
        if (!isMxl) return bytes

        // First read META-INF/container.xml and candidate XML entries safely in one pass
        val entries = ScoreIoSecurity.extractZipEntries(bytes) { path ->
            val lower = path.lowercase()
            lower == "meta-inf/container.xml" || lower.endsWith(".xml") || lower.endsWith(".musicxml")
        }
        if (entries.isEmpty()) {
            throw ScoreParseException("MXL archive '$fileName' contains no XML score entries")
        }

        val containerKey = entries.keys.firstOrNull { it.equals("META-INF/container.xml", ignoreCase = true) }
        if (containerKey != null) {
            val containerDoc = ScoreIoSecurity.parseXmlSecurely(entries.getValue(containerKey))
            val rootPath = extractContainerRootfilePath(containerDoc)
            if (rootPath != null) {
                val safeRootPath = ScoreIoSecurity.normalizeAndValidateZipPath(rootPath)
                val exactMatch = entries[safeRootPath]
                    ?: entries.entries.firstOrNull { it.key.equals(safeRootPath, ignoreCase = true) }?.value
                if (exactMatch != null) return exactMatch
            }
        }

        // Fallback: first .xml / .musicxml entry outside META-INF/
        val fallback = entries.entries.firstOrNull { (path, _) ->
            val lower = path.lowercase()
            !lower.startsWith("meta-inf/") && (lower.endsWith(".xml") || lower.endsWith(".musicxml"))
        }?.value

        return fallback
            ?: throw ScoreParseException("MXL archive '$fileName' contains no MusicXML rootfile")
    }

    private fun extractContainerRootfilePath(doc: Document): String? {
        val rootfiles = doc.getElementsByTagName("rootfile")
        for (i in 0 until rootfiles.length) {
            val el = rootfiles.item(i) as? Element ?: continue
            val fullPath = el.getAttribute("full-path").trim()
            if (fullPath.isNotEmpty()) {
                val mediaType = el.getAttribute("media-type").trim()
                if (mediaType.isEmpty() || mediaType.contains("musicxml", ignoreCase = true) || mediaType.contains("xml", ignoreCase = true)) {
                    return fullPath
                }
            }
        }
        return null
    }

    private fun resolveTitle(root: Element, normalizedFileName: String): String {
        val workTitle = ScoreIoSecurity.firstChildByTag(root, "work")
            ?.let { ScoreIoSecurity.firstChildText(it, "work-title") }
        if (!ScoreIoSecurity.isPlaceholderTitle(workTitle)) {
            return workTitle!!.trim()
        }

        val movementTitle = ScoreIoSecurity.firstChildText(root, "movement-title")
        if (!ScoreIoSecurity.isPlaceholderTitle(movementTitle)) {
            return movementTitle!!.trim()
        }

        val creditTitle = extractCreditText(root, "title")
        if (!ScoreIoSecurity.isPlaceholderTitle(creditTitle)) {
            return creditTitle!!.trim()
        }

        val stem = ScoreIoSecurity.fileNameStem(normalizedFileName)
        return stem.ifBlank { "Untitled Score" }
    }

    private fun resolveComposer(root: Element): String {
        val identification = ScoreIoSecurity.firstChildByTag(root, "identification")
        val creatorComposer = identification?.let { idEl ->
            ScoreIoSecurity.childElementsByTag(idEl, "creator")
                .firstOrNull { it.getAttribute("type").equals("composer", ignoreCase = true) }
                ?.textContent?.trim()
        }
        if (!ScoreIoSecurity.isPlaceholderComposer(creatorComposer)) {
            return creatorComposer!!.trim()
        }

        val creditComposer = extractCreditText(root, "composer")
        if (!creditComposer.isNullOrBlank()) {
            return creditComposer.trim()
        }

        return creatorComposer?.trim().orEmpty()
    }

    private fun extractCreditText(root: Element, creditType: String): String? {
        val credits = ScoreIoSecurity.childElementsByTag(root, "credit")
        for (credit in credits) {
            val types = ScoreIoSecurity.childElementsByTag(credit, "credit-type")
            if (types.any { it.textContent.trim().equals(creditType, ignoreCase = true) }) {
                val words = ScoreIoSecurity.childElementsByTag(credit, "credit-words")
                    .map { it.textContent.trim() }
                    .filter { it.isNotEmpty() }
                if (words.isNotEmpty()) {
                    return words.joinToString(" ")
                }
            }
        }
        return null
    }

    private fun parsePageLayout(root: Element): PageLayoutConfig {
        val defaults = ScoreIoSecurity.firstChildByTag(root, "defaults")
        val pageLayout = defaults?.let { ScoreIoSecurity.firstChildByTag(it, "page-layout") }
            ?: return PageLayoutConfig(
                pageWidth = DEFAULT_PAGE_WIDTH,
                pageHeight = DEFAULT_PAGE_HEIGHT,
                leftMargin = 80.0,
                rightMargin = 80.0,
                topMargin = 80.0,
                bottomMargin = 80.0,
                isExplicit = false
            )

        val pageWidth = ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(pageLayout, "page-width"))
            ?.takeIf { it >= MIN_PAGE_DIMENSION_TENTHS && it <= ScoreIoSecurity.MAX_LAYOUT_TENTHS } ?: DEFAULT_PAGE_WIDTH
        val pageHeight = ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(pageLayout, "page-height"))
            ?.takeIf { it >= MIN_PAGE_DIMENSION_TENTHS && it <= ScoreIoSecurity.MAX_LAYOUT_TENTHS } ?: DEFAULT_PAGE_HEIGHT

        val marginsEl = ScoreIoSecurity.childElementsByTag(pageLayout, "page-margins").firstOrNull()
        val leftMargin = (marginsEl?.let { ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(it, "left-margin")) } ?: 80.0)
            .coerceIn(0.0, pageWidth)
        val rightMargin = (marginsEl?.let { ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(it, "right-margin")) } ?: 80.0)
            .coerceIn(0.0, pageWidth)
        val topMargin = (marginsEl?.let { ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(it, "top-margin")) } ?: 80.0)
            .coerceIn(0.0, pageHeight)
        val bottomMargin = (marginsEl?.let { ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(it, "bottom-margin")) } ?: 80.0)
            .coerceIn(0.0, pageHeight)

        return PageLayoutConfig(
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            leftMargin = leftMargin,
            rightMargin = rightMargin,
            topMargin = topMargin,
            bottomMargin = bottomMargin,
            isExplicit = true
        )
    }

    private fun parsePartList(root: Element): MutableList<MutablePartMeta> {
        val result = ArrayList<MutablePartMeta>()
        val partList = ScoreIoSecurity.firstChildByTag(root, "part-list") ?: return result
        val scoreParts = ScoreIoSecurity.childElementsByTag(partList, "score-part")
        for ((idx, sp) in scoreParts.withIndex()) {
            val id = sp.getAttribute("id").trim().ifEmpty { "P${idx + 1}" }
            val rawName = ScoreIoSecurity.firstChildText(sp, "part-name")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: id
            val shortName = ScoreIoSecurity.firstChildText(sp, "part-abbreviation")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: rawName

            val midiInst = ScoreIoSecurity.firstChildByTag(sp, "midi-instrument")
            val rawChannel = midiInst?.let { ScoreIoSecurity.firstChildText(it, "midi-channel")?.toIntOrNull() }
            val midiChannel = if (rawChannel != null) (rawChannel - 1).coerceIn(0, 15) else (idx % 16)
            val rawProgram = midiInst?.let { ScoreIoSecurity.firstChildText(it, "midi-program")?.toIntOrNull() }
            val midiProgram = if (rawProgram != null) (rawProgram - 1).coerceIn(0, 127) else 0
            val isPercussion = midiChannel == 9

            result.add(
                MutablePartMeta(
                    id = id,
                    name = rawName,
                    shortName = shortName,
                    midiChannel = midiChannel,
                    midiProgram = midiProgram,
                    isPercussion = isPercussion
                )
            )
        }
        return result
    }

    private fun buildMeasureTimeline(
        measureElements: List<Element>
    ): Pair<List<MeasureTimingModel>, Boolean> {
        val models = ArrayList<MeasureTimingModel>(measureElements.size)

        var currentDivisions = 1.0
        var currentTimeSig = DEFAULT_TIME_SIG
        var currentKeyFifths = 0
        var currentTempo = DEFAULT_TEMPO_BPM
        var cumulativeSec = 0.0

        var currentPageIndex = 0
        var currentSystemIndex = 0
        var sawLayoutHint = false

        for ((idx, mEl) in measureElements.withIndex()) {
            val measureNumber = idx + 1
            val widthTenths = ScoreIoSecurity.parseFiniteDouble(mEl.getAttribute("width"))
                ?.takeIf { it > 0.0 && it <= ScoreIoSecurity.MAX_LAYOUT_TENTHS }
            if (widthTenths != null) sawLayoutHint = true

            var systemLeftMargin: Double? = null
            var systemRightMargin: Double? = null
            var topSystemDistance: Double? = null
            var systemDistance: Double? = null
            var rehearsalMark: String? = null
            var cursorDivs = 0.0
            var lastNoteStartDivs = 0.0
            val measureTempoPoints = ArrayList<TempoPoint>()

            for (child in ScoreIoSecurity.childElements(mEl)) {
                when (child.nodeName) {
                    "print" -> {
                        val newPage = child.getAttribute("new-page").equals("yes", ignoreCase = true)
                        val newSystem = child.getAttribute("new-system").equals("yes", ignoreCase = true)
                        if (newPage && idx > 0) {
                            currentPageIndex += 1
                            currentSystemIndex = 0
                            sawLayoutHint = true
                        } else if (newSystem && idx > 0) {
                            currentSystemIndex += 1
                            sawLayoutHint = true
                        }
                        val sysLayout = ScoreIoSecurity.firstChildByTag(child, "system-layout")
                        if (sysLayout != null) {
                            sawLayoutHint = true
                            val sysMargins = ScoreIoSecurity.firstChildByTag(sysLayout, "system-margins")
                            if (sysMargins != null) {
                                systemLeftMargin = ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(sysMargins, "left-margin"))
                                    ?.takeIf { it >= 0.0 && it <= ScoreIoSecurity.MAX_LAYOUT_TENTHS }
                                systemRightMargin = ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(sysMargins, "right-margin"))
                                    ?.takeIf { it >= 0.0 && it <= ScoreIoSecurity.MAX_LAYOUT_TENTHS }
                            }
                            topSystemDistance = ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(sysLayout, "top-system-distance"))
                                ?.takeIf { it >= 0.0 && it <= ScoreIoSecurity.MAX_LAYOUT_TENTHS }
                            systemDistance = ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(sysLayout, "system-distance"))
                                ?.takeIf { it >= 0.0 && it <= ScoreIoSecurity.MAX_LAYOUT_TENTHS }
                        }
                    }

                    "attributes" -> {
                        ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(child, "divisions"))
                            ?.let { divVal ->
                                if (divVal < ScoreIoSecurity.MIN_DIVISIONS || divVal > ScoreIoSecurity.MAX_DIVISIONS) {
                                    throw ScoreParseException("MusicXML <divisions> value out of bounds: $divVal")
                                }
                                currentDivisions = divVal
                            }

                        ScoreIoSecurity.firstChildByTag(child, "key")
                            ?.let { ScoreIoSecurity.firstChildText(it, "fifths")?.toIntOrNull() }
                            ?.let { currentKeyFifths = it.coerceIn(-7, 7) }

                        ScoreIoSecurity.firstChildByTag(child, "time")?.let { timeEl ->
                            val beats = ScoreIoSecurity.firstChildText(timeEl, "beats")?.toIntOrNull()
                            val beatType = ScoreIoSecurity.firstChildText(timeEl, "beat-type")?.toIntOrNull()
                            if (beats != null && beats > 0 && beatType != null && isPowerOfTwo(beatType)) {
                                currentTimeSig = TimeSignature(beats, beatType)
                            }
                        }
                    }

                    "direction" -> {
                        // Check rehearsal mark & metronome inside <direction-type>
                        for (dt in ScoreIoSecurity.childElementsByTag(child, "direction-type")) {
                            ScoreIoSecurity.firstChildText(dt, "rehearsal")?.let { mark ->
                                if (rehearsalMark == null) rehearsalMark = mark
                            }
                            ScoreIoSecurity.firstChildByTag(dt, "metronome")?.let { metEl ->
                                val bpm = parseMetronomeBpm(metEl)
                                if (bpm != null && bpm in ScoreIoSecurity.MIN_TEMPO_BPM..ScoreIoSecurity.MAX_TEMPO_BPM) {
                                    val beatOffset = ScoreIoSecurity.requireValidBeat(
                                        cursorDivs / currentDivisions,
                                        "tempo beatOffset"
                                    )
                                    measureTempoPoints.add(TempoPoint(beatOffset, bpm))
                                }
                            }
                        }
                        // <sound tempo="..."> overrides/confirms quarter-note BPM
                        ScoreIoSecurity.firstChildByTag(child, "sound")?.let { soundEl ->
                            val tempoAttr = ScoreIoSecurity.parseFiniteDouble(soundEl.getAttribute("tempo"))
                            if (tempoAttr != null && tempoAttr in ScoreIoSecurity.MIN_TEMPO_BPM..ScoreIoSecurity.MAX_TEMPO_BPM) {
                                val beatOffset = ScoreIoSecurity.requireValidBeat(
                                    cursorDivs / currentDivisions,
                                    "tempo beatOffset"
                                )
                                // Replace same-beat metronome if present so <sound tempo> is authoritative
                                measureTempoPoints.removeAll { kotlin.math.abs(it.beatOffset - beatOffset) < 1e-6 }
                                measureTempoPoints.add(TempoPoint(beatOffset, tempoAttr))
                            }
                        }
                    }

                    "sound" -> {
                        val tempoAttr = ScoreIoSecurity.parseFiniteDouble(child.getAttribute("tempo"))
                        if (tempoAttr != null && tempoAttr in ScoreIoSecurity.MIN_TEMPO_BPM..ScoreIoSecurity.MAX_TEMPO_BPM) {
                            val beatOffset = ScoreIoSecurity.requireValidBeat(
                                cursorDivs / currentDivisions,
                                "tempo beatOffset"
                            )
                            measureTempoPoints.removeAll { kotlin.math.abs(it.beatOffset - beatOffset) < 1e-6 }
                            measureTempoPoints.add(TempoPoint(beatOffset, tempoAttr))
                        }
                    }

                    "note" -> {
                        val isGrace = ScoreIoSecurity.firstChildByTag(child, "grace") != null
                        val isChord = ScoreIoSecurity.firstChildByTag(child, "chord") != null
                        val dur = (ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(child, "duration")) ?: 0.0)
                            .coerceAtLeast(0.0)
                        if (!isGrace && !isChord) {
                            lastNoteStartDivs = cursorDivs
                            cursorDivs = advanceCursorDivs(cursorDivs, dur, currentDivisions)
                        } else if (!isGrace && isChord) {
                            // Chord shares start time with previous note; cursor unchanged
                            @Suppress("UNUSED_VARIABLE")
                            val ignored = lastNoteStartDivs
                        }
                    }

                    "backup" -> {
                        val dur = (ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(child, "duration")) ?: 0.0)
                            .coerceAtLeast(0.0)
                        cursorDivs = (cursorDivs - dur).coerceAtLeast(0.0)
                    }

                    "forward" -> {
                        val dur = (ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(child, "duration")) ?: 0.0)
                            .coerceAtLeast(0.0)
                        cursorDivs = advanceCursorDivs(cursorDivs, dur, currentDivisions)
                    }
                }
            }

            // Build sorted tempo map for this measure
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
            val measureBeats = currentTimeSig.beatsPerMeasure
            val model = MeasureTimingModel(
                number = measureNumber,
                startSec = cumulativeSec,
                durationSec = 1.0, // replaced below using exact beat integration
                timeSignature = currentTimeSig,
                tempoBpm = measureStartTempo,
                keyFifths = currentKeyFifths,
                rehearsalMark = rehearsalMark,
                pageIndex = currentPageIndex,
                systemIndex = currentSystemIndex,
                widthTenths = widthTenths,
                systemLeftMargin = systemLeftMargin,
                systemRightMargin = systemRightMargin,
                topSystemDistance = topSystemDistance,
                systemDistance = systemDistance,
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

        return models to sawLayoutHint
    }

    private fun parsePartNotes(
        partEl: Element,
        meta: MutablePartMeta,
        timingModels: List<MeasureTimingModel>,
        outNotes: MutableList<NoteEvent>
    ) {
        val measureElements = ScoreIoSecurity.childElementsByTag(partEl, "measure")
        var currentDivisions = 1.0
        var clefCaptured = false

        for ((idx, mEl) in measureElements.withIndex()) {
            if (idx >= timingModels.size) break
            val tm = timingModels[idx]
            var cursorDivs = 0.0
            var lastNoteStartDivs = 0.0

            for (child in ScoreIoSecurity.childElements(mEl)) {
                when (child.nodeName) {
                    "attributes" -> {
                        ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(child, "divisions"))
                            ?.let { divVal ->
                                if (divVal < ScoreIoSecurity.MIN_DIVISIONS || divVal > ScoreIoSecurity.MAX_DIVISIONS) {
                                    throw ScoreParseException("MusicXML <divisions> value out of bounds: $divVal")
                                }
                                currentDivisions = divVal
                            }

                        if (!clefCaptured) {
                            ScoreIoSecurity.firstChildByTag(child, "clef")?.let { clefEl ->
                                val sign = ScoreIoSecurity.firstChildText(clefEl, "sign")
                                if (sign != null) {
                                    meta.clef = sign
                                    if (sign.equals("percussion", ignoreCase = true)) {
                                        meta.isPercussion = true
                                    }
                                    clefCaptured = true
                                }
                                ScoreIoSecurity.firstChildText(clefEl, "clef-octave-change")?.toIntOrNull()
                                    ?.let { meta.octaveShift = it }
                            }
                        }
                    }

                    "backup" -> {
                        val dur = (ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(child, "duration")) ?: 0.0)
                            .coerceAtLeast(0.0)
                        cursorDivs = (cursorDivs - dur).coerceAtLeast(0.0)
                    }

                    "forward" -> {
                        val dur = (ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(child, "duration")) ?: 0.0)
                            .coerceAtLeast(0.0)
                        cursorDivs = advanceCursorDivs(cursorDivs, dur, currentDivisions)
                    }

                    "note" -> {
                        val isGrace = ScoreIoSecurity.firstChildByTag(child, "grace") != null
                        val isChord = ScoreIoSecurity.firstChildByTag(child, "chord") != null
                        val isRest = ScoreIoSecurity.firstChildByTag(child, "rest") != null
                        val durDivs = (ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(child, "duration")) ?: 0.0)
                            .coerceAtLeast(0.0)

                        val noteStartDivs = when {
                            isGrace -> cursorDivs
                            isChord -> lastNoteStartDivs
                            else -> {
                                lastNoteStartDivs = cursorDivs
                                val start = cursorDivs
                                cursorDivs = advanceCursorDivs(cursorDivs, durDivs, currentDivisions)
                                start
                            }
                        }

                        if (isRest) continue

                        val pitchEl = ScoreIoSecurity.firstChildByTag(child, "pitch")
                        if (pitchEl == null) {
                            if (ScoreIoSecurity.firstChildByTag(child, "unpitched") != null) {
                                meta.isPercussion = true
                            }
                            continue
                        }

                        val midiPitch = parsePitchToMidi(pitchEl) ?: continue
                        val startBeat = ScoreIoSecurity.requireValidBeat(
                            (noteStartDivs / currentDivisions).coerceAtLeast(0.0),
                            "note startBeat"
                        )
                        val durBeats = if (isGrace) {
                            0.0
                        } else {
                            ScoreIoSecurity.requireValidBeat(
                                (durDivs / currentDivisions).coerceAtLeast(0.0),
                                "note durBeats"
                            )
                        }

                        val startOffsetSec = tm.beatToSecOffset(startBeat)
                        val endOffsetSec = tm.beatToSecOffset(startBeat + durBeats)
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

                        val ties = ScoreIoSecurity.childElementsByTag(child, "tie")
                        val isTieContinuation = ties.any { it.getAttribute("type").equals("stop", ignoreCase = true) }

                        val lyric = ScoreIoSecurity.childElementsByTag(child, "lyric")
                            .firstNotNullOfOrNull { ScoreIoSecurity.firstChildText(it, "text") }

                        outNotes.add(
                            NoteEvent(
                                partId = meta.id,
                                measureNumber = tm.number,
                                beatInMeasure = startBeat,
                                startSec = noteStartSec,
                                durationSec = noteDurSec,
                                midiPitch = midiPitch,
                                isTieContinuation = isTieContinuation,
                                lyric = lyric,
                                isGrace = isGrace
                            )
                        )
                    }
                }
            }
        }
    }

    private fun buildExplicitPageLayouts(
        models: List<MeasureTimingModel>,
        pageConfig: PageLayoutConfig
    ): List<MeasureLayoutBox> {
        val boxes = ArrayList<MeasureLayoutBox>(models.size)
        val byPage = models.groupBy { it.pageIndex }

        val pageWidth = pageConfig.pageWidth
            .takeIf { it.isFinite() && it >= MIN_PAGE_DIMENSION_TENTHS } ?: DEFAULT_PAGE_WIDTH
        val pageHeight = pageConfig.pageHeight
            .takeIf { it.isFinite() && it >= MIN_PAGE_DIMENSION_TENTHS } ?: DEFAULT_PAGE_HEIGHT
        val usableTop = pageConfig.topMargin.coerceIn(0.0, pageHeight * 0.45)
        val usableBottom = (pageHeight - pageConfig.bottomMargin)
            .coerceIn(minOf(usableTop + 1.0, pageHeight), pageHeight)
        val usableHeight = (usableBottom - usableTop).coerceAtLeast(1.0)

        for ((pageIdx, pageMeasures) in byPage.entries.sortedBy { it.key }) {
            val bySystem = pageMeasures.groupBy { it.systemIndex }.toSortedMap()
            val systemCount = bySystem.size.coerceAtLeast(1)

            // Compute vertical bounds per system using MusicXML top-system-distance / system-distance hints when available
            val firstSystem = bySystem.values.first()
            val topDist = firstSystem.firstNotNullOfOrNull { it.topSystemDistance }
                ?.coerceIn(0.0, usableHeight * 0.35) ?: 0.0
            val contentTop = (usableTop + topDist).coerceAtMost(usableBottom - systemCount.toDouble())
            val contentHeight = (usableBottom - contentTop).coerceAtLeast(systemCount.toDouble())

            val interSystemGaps = bySystem.values.drop(1).map { sysMeasures ->
                sysMeasures.firstNotNullOfOrNull { it.systemDistance }?.coerceIn(0.0, contentHeight * 0.25)
                    ?: (contentHeight * 0.04)
            }
            val totalGap = interSystemGaps.sum().coerceAtMost(contentHeight * 0.45)
            val systemBandHeight = ((contentHeight - totalGap) / systemCount).coerceAtLeast(1.0)

            var yCursor = contentTop
            var sysOrdinal = 0
            for ((sysIdx, sysMeasures) in bySystem) {
                if (sysOrdinal > 0) {
                    val gapScale = if (interSystemGaps.sum() > 0.0) totalGap / interSystemGaps.sum() else 1.0
                    yCursor += interSystemGaps[sysOrdinal - 1] * gapScale
                }
                val topNorm = (yCursor / pageHeight).toFloat().coerceIn(0f, 0.99f)
                val bottomNorm = ((yCursor + systemBandHeight) / pageHeight).toFloat()
                    .coerceIn(topNorm + 0.005f, 1f)
                yCursor += systemBandHeight
                sysOrdinal += 1

                val sysLeftMargin = sysMeasures.firstNotNullOfOrNull { it.systemLeftMargin } ?: 0.0
                val sysRightMargin = sysMeasures.firstNotNullOfOrNull { it.systemRightMargin } ?: 0.0
                val leftStart = (pageConfig.leftMargin + sysLeftMargin).coerceIn(0.0, pageWidth * 0.8)
                val rightEnd = (pageWidth - pageConfig.rightMargin - sysRightMargin)
                    .coerceIn(minOf(leftStart + 1.0, pageWidth), pageWidth)
                val availableWidth = (rightEnd - leftStart).coerceAtLeast(1.0)

                val rawWidths = sysMeasures.map { it.widthTenths ?: (availableWidth / sysMeasures.size) }
                val sumWidths = rawWidths.sum().coerceAtLeast(1.0)
                // Preserve exact MusicXML tenths positions if they fit, otherwise proportionally scale into system width
                val scale = if (sumWidths > availableWidth) availableWidth / sumWidths else 1.0

                var xCursor = leftStart
                for ((mIdx, tm) in sysMeasures.withIndex()) {
                    val w = rawWidths[mIdx] * scale
                    val leftNorm = (xCursor / pageWidth).toFloat().coerceIn(0f, 0.995f)
                    val rightNorm = ((xCursor + w) / pageWidth).toFloat().coerceIn(leftNorm + 0.002f, 1f)
                    xCursor += w

                    boxes.add(
                        MeasureLayoutBox(
                            measureNumber = tm.number,
                            pageIndex = pageIdx,
                            systemIndex = sysIdx,
                            leftNorm = leftNorm,
                            topNorm = topNorm,
                            rightNorm = rightNorm,
                            bottomNorm = bottomNorm
                        )
                    )
                }
            }
        }

        boxes.sortBy { it.measureNumber }
        return boxes
    }

    private fun parseMetronomeBpm(metEl: Element): Double? {
        val perMinute = ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(metEl, "per-minute"))
            ?.takeIf { it > 0.0 && it <= ScoreIoSecurity.MAX_TEMPO_BPM * 8.0 } ?: return null
        val beatUnit = ScoreIoSecurity.firstChildText(metEl, "beat-unit")?.lowercase() ?: "quarter"
        val dotCount = ScoreIoSecurity.childElementsByTag(metEl, "beat-unit-dot").size
        val baseQuarterMultiple = when (beatUnit) {
            "whole" -> 4.0
            "half" -> 2.0
            "quarter" -> 1.0
            "eighth" -> 0.5
            "16th" -> 0.25
            "32nd" -> 0.125
            else -> 1.0
        }
        val dotFactor = when (dotCount) {
            0 -> 1.0
            1 -> 1.5
            2 -> 1.75
            else -> 2.0 - 1.0 / (1 shl dotCount.coerceAtMost(10))
        }
        return (perMinute * baseQuarterMultiple * dotFactor)
            .takeIf { it.isFinite() && it in ScoreIoSecurity.MIN_TEMPO_BPM..ScoreIoSecurity.MAX_TEMPO_BPM }
    }

    private fun advanceCursorDivs(cursorDivs: Double, deltaDivs: Double, currentDivisions: Double): Double {
        if (!deltaDivs.isFinite() || deltaDivs < 0.0) {
            throw ScoreParseException("Invalid MusicXML duration value: $deltaDivs")
        }
        val next = cursorDivs + deltaDivs
        val nextBeats = next / currentDivisions
        if (!next.isFinite() || !nextBeats.isFinite() || nextBeats > ScoreIoSecurity.MAX_BEAT_VALUE) {
            throw ScoreParseException("MusicXML measure duration/cursor overflow: $nextBeats beats")
        }
        return next
    }

    private fun parsePitchToMidi(pitchEl: Element): Int? {
        val step = ScoreIoSecurity.firstChildText(pitchEl, "step")?.uppercase() ?: return null
        val octave = ScoreIoSecurity.firstChildText(pitchEl, "octave")?.toIntOrNull() ?: return null
        val alter = ScoreIoSecurity.parseFiniteDouble(ScoreIoSecurity.firstChildText(pitchEl, "alter"))
            ?.coerceIn(-12.0, 12.0)?.roundToInt() ?: 0
        val semitone = when (step) {
            "C" -> 0
            "D" -> 2
            "E" -> 4
            "F" -> 5
            "G" -> 7
            "A" -> 9
            "B" -> 11
            else -> return null
        }
        return ((octave + 1) * 12 + semitone + alter).coerceIn(0, 127)
    }

    private fun isPowerOfTwo(v: Int): Boolean = v > 0 && (v and (v - 1)) == 0
}
