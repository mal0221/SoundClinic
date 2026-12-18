package com.soundclinic.score

import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.ScorePart
import com.soundclinic.model.TimeSignature
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToLong

/**
 * Pure Kotlin Standard MIDI File (SMF Format 0 & Format 1) binary parser.
 */
internal object MidiParser {

    private const val DEFAULT_US_PER_QUARTER = 500_000L // 120.0 BPM
    private const val MAX_MEASURES = 50_000
    private const val MAX_DURATION_SEC = 86_400.0
    private val DEFAULT_TIME_SIG = TimeSignature(4, 4)

    private data class TempoEvent(
        val tick: Long,
        val usPerQuarter: Long
    ) {
        val bpmRounded: Double
            get() = round((60_000_000.0 / usPerQuarter) * 100.0) / 100.0
    }

    private data class TimeSigEvent(
        val tick: Long,
        val timeSignature: TimeSignature
    )

    private data class KeySigEvent(
        val tick: Long,
        val keyFifths: Int
    )

    private data class MarkerEvent(
        val tick: Long,
        val text: String
    )

    private data class RawMidiNote(
        val trackIndex: Int,
        val channel: Int,
        val pitch: Int,
        val startTick: Long,
        val endTick: Long,
        val lyric: String?
    )

    private data class ParsedTrack(
        val index: Int,
        var name: String?,
        var primaryChannel: Int?,
        var program: Int,
        val channelsUsed: MutableSet<Int>,
        val notes: MutableList<RawMidiNote>,
        var endTick: Long
    )

    private data class TempoSegment(
        val startTick: Long,
        val startSec: Double,
        val secPerTick: Double
    )

    private data class MeasureTickSpan(
        val number: Int,
        val startTick: Long,
        val endTick: Long,
        val info: MeasureInfo
    )

    fun parse(bytes: ByteArray, normalizedFileName: String): ScoreDocument {
        if (bytes.size < 14) {
            throw ScoreParseException("MIDI file '$normalizedFileName' is too short (${bytes.size} bytes)")
        }
        val reader = ByteReader(bytes)
        val headerTag = reader.readAscii(4)
        if (headerTag != "MThd") {
            throw ScoreParseException("Invalid MIDI header tag '$headerTag' (expected 'MThd')")
        }
        val headerLength = reader.readUInt32()
        if (headerLength < 6L || headerLength > bytes.size) {
            throw ScoreParseException("Invalid MIDI header length: $headerLength")
        }

        val format = reader.readUInt16()
        if (format !in 0..2) {
            throw ScoreParseException("Unsupported MIDI format: $format")
        }
        val numTracks = reader.readUInt16()
        if (numTracks <= 0) {
            throw ScoreParseException("MIDI file declares 0 tracks")
        }
        val rawDivision = reader.readUInt16()
        if (headerLength > 6L) {
            reader.skip((headerLength - 6L).toInt())
        }

        val ticksPerQuarter: Double
        val isSmpte: Boolean
        val smpteSecPerTick: Double
        if ((rawDivision and 0x8000) == 0) {
            if (rawDivision == 0) {
                throw ScoreParseException("MIDI division (ticks per quarter note) cannot be 0")
            }
            ticksPerQuarter = rawDivision.toDouble()
            isSmpte = false
            smpteSecPerTick = 0.0
        } else {
            val negFps = (rawDivision ushr 8).toByte().toInt() // signed negative FPS (-24, -25, -29, -30)
            val fps = (-negFps).coerceAtLeast(1).toDouble()
            val ticksPerFrame = (rawDivision and 0xFF).coerceAtLeast(1).toDouble()
            ticksPerQuarter = 480.0
            isSmpte = true
            smpteSecPerTick = 1.0 / (fps * ticksPerFrame)
        }

        val tempoEvents = ArrayList<TempoEvent>()
        val timeSigEvents = ArrayList<TimeSigEvent>()
        val keySigEvents = ArrayList<KeySigEvent>()
        val markerEvents = ArrayList<MarkerEvent>()
        val parsedTracks = ArrayList<ParsedTrack>(numTracks)

        for (trackIdx in 0 until numTracks) {
            if (reader.remaining() < 8) {
                throw ScoreParseException(
                    "Truncated MIDI file: expected track $trackIdx/$numTracks header, only ${reader.remaining()} bytes left"
                )
            }
            val chunkTag = reader.readAscii(4)
            val chunkLen = reader.readUInt32()
            if (chunkLen < 0L || chunkLen > reader.remaining().toLong()) {
                throw ScoreParseException(
                    "Truncated MIDI chunk '$chunkTag' at track $trackIdx: declares $chunkLen bytes, only ${reader.remaining()} remaining"
                )
            }
            val chunkEnd = reader.position + chunkLen.toInt()
            if (chunkTag != "MTrk") {
                reader.position = chunkEnd
                continue
            }

            val track = parseTrack(
                reader = reader,
                trackIndex = trackIdx,
                chunkEnd = chunkEnd,
                tempoEvents = tempoEvents,
                timeSigEvents = timeSigEvents,
                keySigEvents = keySigEvents,
                markerEvents = markerEvents
            )
            parsedTracks.add(track)
            reader.position = chunkEnd
        }

        if (parsedTracks.isEmpty()) {
            throw ScoreParseException("MIDI file '$normalizedFileName' contains no MTrk chunks")
        }

        // Build global tempo map
        val tempoMap = buildTempoMap(tempoEvents, ticksPerQuarter, isSmpte, smpteSecPerTick)

        // Build parts & assign note partIds (splitting Format 0 by channel if multi-channel)
        val (parts, partNotesByTrackChannel) = buildParts(format, parsedTracks)

        val allRawNotes = parsedTracks.flatMap { it.notes }
        val maxNoteEndTick = allRawNotes.maxOfOrNull { it.endTick } ?: 0L
        val maxTrackEndTick = parsedTracks.maxOfOrNull { it.endTick } ?: 0L
        val totalEndTick = max(maxNoteEndTick, maxTrackEndTick)

        val measureSpans = buildMeasures(
            totalEndTick = totalEndTick,
            maxNoteEndTick = maxNoteEndTick,
            ticksPerQuarter = ticksPerQuarter,
            tempoEvents = tempoEvents,
            timeSigEvents = timeSigEvents,
            keySigEvents = keySigEvents,
            markerEvents = markerEvents,
            tempoMap = tempoMap
        )

        val noteEvents = ArrayList<NoteEvent>(allRawNotes.size)
        for (raw in allRawNotes) {
            val partId = partNotesByTrackChannel(raw.trackIndex, raw.channel) ?: continue
            val span = findMeasureSpan(measureSpans, raw.startTick)
            val beatInMeasure = ((raw.startTick - span.startTick).toDouble() / ticksPerQuarter).coerceAtLeast(0.0)
            val startSec = tickToSec(raw.startTick, tempoMap).coerceAtLeast(0.0)
            val endSec = tickToSec(raw.endTick, tempoMap).coerceAtLeast(startSec)
            val durSec = (endSec - startSec).coerceAtLeast(0.0)

            noteEvents.add(
                NoteEvent(
                    partId = partId,
                    measureNumber = span.number,
                    beatInMeasure = beatInMeasure,
                    startSec = startSec,
                    durationSec = durSec,
                    midiPitch = raw.pitch.coerceIn(0, 127),
                    isTieContinuation = false,
                    lyric = raw.lyric,
                    isGrace = false
                )
            )
        }
        noteEvents.sortWith(compareBy<NoteEvent> { it.startSec }.thenBy { it.partId }.thenBy { it.midiPitch })

        val measures = measureSpans.map { it.info }
        val totalDurationSec = measures.lastOrNull()?.let { it.startSec + it.durationSec } ?: 0.0
        val title = ScoreIoSecurity.fileNameStem(normalizedFileName).ifBlank { "Untitled MIDI" }

        return ScoreDocument(
            title = title,
            composer = "",
            format = ScoreFormat.MIDI,
            parts = parts,
            measures = measures,
            notes = noteEvents,
            pageLayouts = emptyList(),
            totalDurationSec = totalDurationSec,
            hasExplicitPageLayout = false,
            sourceFileName = normalizedFileName
        )
    }

    private fun parseTrack(
        reader: ByteReader,
        trackIndex: Int,
        chunkEnd: Int,
        tempoEvents: MutableList<TempoEvent>,
        timeSigEvents: MutableList<TimeSigEvent>,
        keySigEvents: MutableList<KeySigEvent>,
        markerEvents: MutableList<MarkerEvent>
    ): ParsedTrack {
        var tick = 0L
        var runningStatus = 0
        var trackName: String? = null
        var primaryChannel: Int? = null
        var program = 0
        val channelsUsed = LinkedHashSet<Int>()
        val notes = ArrayList<RawMidiNote>()

        // Active notes keyed by (channel << 7) | pitch -> FIFO queue of (startTick, lyric)
        val activeNotes = HashMap<Int, ArrayDeque<Pair<Long, String?>>>()
        var pendingLyricTick: Long = -1L
        var pendingLyric: String? = null

        while (reader.position < chunkEnd) {
            val delta = reader.readVlq(chunkEnd)
            if (delta < 0L || delta > Long.MAX_VALUE - tick) {
                throw ScoreParseException("MIDI tick accumulation overflow in track $trackIndex")
            }
            tick += delta

            if (reader.position >= chunkEnd) {
                throw ScoreParseException("Unexpected end of MIDI track $trackIndex after delta-time")
            }

            val peek = reader.peekUInt8()
            val status: Int
            if ((peek and 0x80) != 0) {
                status = reader.readUInt8()
                if (status < 0xF0) {
                    runningStatus = status
                }
            } else {
                if (runningStatus == 0) {
                    throw ScoreParseException(
                        "Invalid MIDI running status at track $trackIndex byte ${reader.position}"
                    )
                }
                status = runningStatus
            }

            when {
                status == 0xFF -> {
                    if (reader.position >= chunkEnd) {
                        throw ScoreParseException("Truncated MIDI meta event in track $trackIndex")
                    }
                    val metaType = reader.readUInt8()
                    val metaLen = reader.readVlq(chunkEnd).toInt()
                    if (metaLen < 0 || reader.position + metaLen > chunkEnd) {
                        throw ScoreParseException(
                            "Truncated MIDI meta event (0x${metaType.toString(16)}) payload in track $trackIndex"
                        )
                    }
                    val payload = reader.readBytes(metaLen)
                    when (metaType) {
                        0x03 -> { // Track Name
                            val text = decodeMidiText(payload)
                            if (text.isNotEmpty() && trackName == null) trackName = text
                        }

                        0x05 -> { // Lyric
                            val text = decodeMidiText(payload)
                            if (text.isNotEmpty()) {
                                pendingLyricTick = tick
                                pendingLyric = text
                            }
                        }

                        0x06 -> { // Marker / Rehearsal mark
                            val text = decodeMidiText(payload)
                            if (text.isNotEmpty()) {
                                markerEvents.add(MarkerEvent(tick, text))
                            }
                        }

                        0x2F -> { // End of track
                            break
                        }

                        0x51 -> { // Set Tempo (3 bytes)
                            if (payload.size == 3) {
                                val us = ((payload[0].toInt() and 0xFF) shl 16) or
                                    ((payload[1].toInt() and 0xFF) shl 8) or
                                    (payload[2].toInt() and 0xFF)
                                if (us > 0) {
                                    tempoEvents.add(TempoEvent(tick, us.toLong()))
                                }
                            }
                        }

                        0x58 -> { // Time Signature (4 bytes)
                            if (payload.size >= 2) {
                                val nn = (payload[0].toInt() and 0xFF).coerceAtLeast(1)
                                val ddExp = (payload[1].toInt() and 0xFF).coerceIn(0, 6)
                                val dd = 1 shl ddExp
                                timeSigEvents.add(TimeSigEvent(tick, TimeSignature(nn, dd)))
                            }
                        }

                        0x59 -> { // Key Signature (2 bytes)
                            if (payload.size >= 1) {
                                val sf = payload[0].toInt().coerceIn(-7, 7)
                                keySigEvents.add(KeySigEvent(tick, sf))
                            }
                        }
                    }
                }

                status == 0xF0 || status == 0xF7 -> {
                    val sysExLen = reader.readVlq(chunkEnd).toInt()
                    if (sysExLen < 0 || reader.position + sysExLen > chunkEnd) {
                        throw ScoreParseException("Truncated MIDI SysEx event in track $trackIndex")
                    }
                    reader.skip(sysExLen)
                }

                status in 0x80..0xEF -> {
                    val eventType = status and 0xF0
                    val channel = status and 0x0F
                    when (eventType) {
                        0x80 -> { // Note Off (2 bytes)
                            ensureRemaining(reader, chunkEnd, 2, trackIndex)
                            val pitch = reader.readUInt8() and 0x7F
                            reader.readUInt8() // velocity
                            closeActiveNote(activeNotes, trackIndex, channel, pitch, tick, notes)
                        }

                        0x90 -> { // Note On (2 bytes)
                            ensureRemaining(reader, chunkEnd, 2, trackIndex)
                            val pitch = reader.readUInt8() and 0x7F
                            val velocity = reader.readUInt8() and 0x7F
                            if (velocity > 0) {
                                channelsUsed.add(channel)
                                if (primaryChannel == null) primaryChannel = channel
                                val key = (channel shl 7) or pitch
                                val lyricForNote = if (pendingLyric != null && kotlin.math.abs(tick - pendingLyricTick) <= 4) {
                                    val l = pendingLyric
                                    pendingLyric = null
                                    l
                                } else {
                                    null
                                }
                                activeNotes.getOrPut(key) { ArrayDeque() }.addLast(tick to lyricForNote)
                            } else {
                                closeActiveNote(activeNotes, trackIndex, channel, pitch, tick, notes)
                            }
                        }

                        0xA0, 0xB0, 0xE0 -> { // Poly pressure, Control change, Pitch bend (2 bytes)
                            ensureRemaining(reader, chunkEnd, 2, trackIndex)
                            reader.skip(2)
                        }

                        0xC0 -> { // Program change (1 byte)
                            ensureRemaining(reader, chunkEnd, 1, trackIndex)
                            program = reader.readUInt8() and 0x7F
                            if (primaryChannel == null) primaryChannel = channel
                        }

                        0xD0 -> { // Channel pressure (1 byte)
                            ensureRemaining(reader, chunkEnd, 1, trackIndex)
                            reader.skip(1)
                        }
                    }
                }

                else -> {
                    throw ScoreParseException(
                        "Unsupported MIDI status byte 0x${status.toString(16)} in track $trackIndex"
                    )
                }
            }
        }

        // Gracefully close any dangling notes at track endTick
        for ((key, queue) in activeNotes) {
            val channel = key ushr 7
            val pitch = key and 0x7F
            while (queue.isNotEmpty()) {
                val (startTick, lyric) = queue.removeFirst()
                notes.add(
                    RawMidiNote(
                        trackIndex = trackIndex,
                        channel = channel,
                        pitch = pitch,
                        startTick = startTick,
                        endTick = max(startTick, tick),
                        lyric = lyric
                    )
                )
            }
        }

        return ParsedTrack(
            index = trackIndex,
            name = trackName,
            primaryChannel = primaryChannel,
            program = program,
            channelsUsed = channelsUsed,
            notes = notes,
            endTick = tick
        )
    }

    private fun closeActiveNote(
        activeNotes: MutableMap<Int, ArrayDeque<Pair<Long, String?>>>,
        trackIndex: Int,
        channel: Int,
        pitch: Int,
        endTick: Long,
        outNotes: MutableList<RawMidiNote>
    ) {
        val key = (channel shl 7) or pitch
        val queue = activeNotes[key] ?: return
        if (queue.isNotEmpty()) {
            val (startTick, lyric) = queue.removeFirst()
            outNotes.add(
                RawMidiNote(
                    trackIndex = trackIndex,
                    channel = channel,
                    pitch = pitch,
                    startTick = startTick,
                    endTick = max(startTick, endTick),
                    lyric = lyric
                )
            )
        }
    }

    private fun buildParts(
        format: Int,
        tracks: List<ParsedTrack>
    ): Pair<List<ScorePart>, (trackIndex: Int, channel: Int) -> String?> {
        // Format 0 with multiple channels: split into one part per active channel
        if (format == 0 && tracks.size == 1 && tracks.first().channelsUsed.size > 1) {
            val t = tracks.first()
            val sortedChannels = t.channelsUsed.sorted()
            val parts = sortedChannels.map { ch ->
                val name = if (ch == 9) "Percussion" else "Channel ${ch + 1}"
                ScorePart(
                    id = "CH${ch + 1}",
                    name = name,
                    shortName = "Ch${ch + 1}",
                    clef = if (ch == 9) "percussion" else "G",
                    midiChannel = ch.coerceIn(0, 15),
                    midiProgram = t.program.coerceIn(0, 127),
                    isPercussion = ch == 9
                )
            }
            val idByChannel = parts.associate { it.midiChannel to it.id }
            return parts to { _, ch -> idByChannel[ch] }
        }

        // Format 1 (or single-channel Format 0): keep tracks with notes, skipping pure conductor tracks
        val noteTracks = tracks.filter { it.notes.isNotEmpty() }.ifEmpty { listOf(tracks.first()) }
        val parts = ArrayList<ScorePart>(noteTracks.size)
        val idByTrackIndex = HashMap<Int, String>(noteTracks.size)

        for ((ordinal, t) in noteTracks.withIndex()) {
            val id = "T${ordinal + 1}"
            val channel = (t.primaryChannel ?: (ordinal % 16)).coerceIn(0, 15)
            val isPercussion = channel == 9
            val baseName = t.name?.takeIf { it.isNotBlank() } ?: "Track ${ordinal + 1}"
            val shortName = if (baseName.length <= 8) baseName else baseName.take(8)
            val clef = when {
                isPercussion -> "percussion"
                baseName.contains("bass", ignoreCase = true) || baseName.contains("ベース") -> "F"
                else -> "G"
            }

            parts.add(
                ScorePart(
                    id = id,
                    name = baseName,
                    shortName = shortName,
                    clef = clef,
                    midiChannel = channel,
                    midiProgram = t.program.coerceIn(0, 127),
                    isPercussion = isPercussion
                )
            )
            idByTrackIndex[t.index] = id
        }

        return parts to { trackIdx, _ -> idByTrackIndex[trackIdx] }
    }

    private fun buildTempoMap(
        rawEvents: List<TempoEvent>,
        ticksPerQuarter: Double,
        isSmpte: Boolean,
        smpteSecPerTick: Double
    ): List<TempoSegment> {
        if (isSmpte) {
            return listOf(TempoSegment(0L, 0.0, smpteSecPerTick))
        }
        val sorted = rawEvents.sortedBy { it.tick }
        // Collapse multiple tempo events at identical tick (last wins)
        val deduped = ArrayList<TempoEvent>()
        for (ev in sorted) {
            if (deduped.isNotEmpty() && deduped.last().tick == ev.tick) {
                deduped[deduped.lastIndex] = ev
            } else {
                deduped.add(ev)
            }
        }
        if (deduped.isEmpty() || deduped.first().tick > 0L) {
            deduped.add(0, TempoEvent(0L, DEFAULT_US_PER_QUARTER))
        }

        val segments = ArrayList<TempoSegment>(deduped.size)
        var currentSec = 0.0
        var prevTick = 0L
        var prevSecPerTick = (deduped.first().usPerQuarter / 1_000_000.0) / ticksPerQuarter

        for ((idx, ev) in deduped.withIndex()) {
            if (idx > 0) {
                currentSec += (ev.tick - prevTick) * prevSecPerTick
            }
            val secPerTick = (ev.usPerQuarter / 1_000_000.0) / ticksPerQuarter
            segments.add(TempoSegment(ev.tick, currentSec, secPerTick))
            prevTick = ev.tick
            prevSecPerTick = secPerTick
        }
        return segments
    }

    private fun tickToSec(tick: Long, tempoMap: List<TempoSegment>): Double {
        if (tick <= 0L) return 0.0
        var lo = 0
        var hi = tempoMap.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (tempoMap[mid].startTick <= tick) {
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        val seg = tempoMap[hi.coerceAtLeast(0)]
        return seg.startSec + (tick - seg.startTick) * seg.secPerTick
    }

    private fun buildMeasures(
        totalEndTick: Long,
        maxNoteEndTick: Long,
        ticksPerQuarter: Double,
        tempoEvents: List<TempoEvent>,
        timeSigEvents: List<TimeSigEvent>,
        keySigEvents: List<KeySigEvent>,
        markerEvents: List<MarkerEvent>,
        tempoMap: List<TempoSegment>
    ): List<MeasureTickSpan> {
        val sortedTs = timeSigEvents.sortedBy { it.tick }.let { list ->
            val collapsed = ArrayList<TimeSigEvent>()
            for (ev in list) {
                if (collapsed.isNotEmpty() && collapsed.last().tick == ev.tick) {
                    collapsed[collapsed.lastIndex] = ev
                } else {
                    collapsed.add(ev)
                }
            }
            if (collapsed.isEmpty() || collapsed.first().tick > 0L) {
                collapsed.add(0, TimeSigEvent(0L, DEFAULT_TIME_SIG))
            }
            collapsed
        }

        val sortedTempos = tempoEvents.sortedBy { it.tick }
        val sortedKeys = keySigEvents.sortedBy { it.tick }
        val sortedMarkers = markerEvents.sortedBy { it.tick }

        val spans = ArrayList<MeasureTickSpan>()
        var cursorTick = 0L
        var measureNumber = 1
        var tsIdx = 0
        var tempoIdx = 0
        var keyIdx = 0
        var markerIdx = 0
        var currentBpm = 120.0
        var currentKey = 0

        val minResidualTicks = max(1L, (ticksPerQuarter / 8.0).roundToLong())
        val effectiveEndTick = max(totalEndTick, (DEFAULT_TIME_SIG.beatsPerMeasure * ticksPerQuarter).roundToLong())
        val totalDurationSec = tickToSec(effectiveEndTick, tempoMap)
        if (!totalDurationSec.isFinite() || totalDurationSec > MAX_DURATION_SEC) {
            throw ScoreParseException(
                "MIDI total duration (${totalDurationSec}s) exceeds maximum allowed duration (${MAX_DURATION_SEC}s)"
            )
        }

        while (cursorTick < effectiveEndTick) {
            if (measureNumber > MAX_MEASURES) {
                throw ScoreParseException(
                    "MIDI measure count exceeds maximum allowed limit ($MAX_MEASURES)"
                )
            }
            // Ignore tiny trailing end-of-track overshoot with no notes
            if (spans.isNotEmpty() && cursorTick >= maxNoteEndTick && (effectiveEndTick - cursorTick) < minResidualTicks) {
                break
            }

            while (tsIdx + 1 < sortedTs.size && sortedTs[tsIdx + 1].tick <= cursorTick) {
                tsIdx++
            }
            while (tempoIdx < sortedTempos.size && sortedTempos[tempoIdx].tick <= cursorTick) {
                currentBpm = sortedTempos[tempoIdx].bpmRounded
                tempoIdx++
            }
            while (keyIdx < sortedKeys.size && sortedKeys[keyIdx].tick <= cursorTick) {
                currentKey = sortedKeys[keyIdx].keyFifths
                keyIdx++
            }

            val ts = sortedTs[tsIdx].timeSignature
            val fullBarTicks = (ts.beatsPerMeasure * ticksPerQuarter).roundToLong().coerceAtLeast(1L)
            var nextTick = cursorTick + fullBarTicks

            // If a time signature change happens strictly inside this bar, end this bar there
            if (tsIdx + 1 < sortedTs.size) {
                val nextTsTick = sortedTs[tsIdx + 1].tick
                if (nextTsTick in (cursorTick + 1) until nextTick) {
                    nextTick = nextTsTick
                }
            }

            // Collect first rehearsal marker falling in [cursorTick, nextTick)
            var rehearsalMark: String? = null
            while (markerIdx < sortedMarkers.size && sortedMarkers[markerIdx].tick < nextTick) {
                if (sortedMarkers[markerIdx].tick >= cursorTick && rehearsalMark == null) {
                    rehearsalMark = sortedMarkers[markerIdx].text
                }
                markerIdx++
            }

            val startSec = tickToSec(cursorTick, tempoMap).coerceAtLeast(0.0)
            val endSec = tickToSec(nextTick, tempoMap).coerceAtLeast(startSec + 1e-4)

            spans.add(
                MeasureTickSpan(
                    number = measureNumber,
                    startTick = cursorTick,
                    endTick = nextTick,
                    info = MeasureInfo(
                        number = measureNumber,
                        startSec = startSec,
                        durationSec = (endSec - startSec).coerceAtLeast(1e-4),
                        timeSignature = ts,
                        tempoBpm = currentBpm.coerceAtLeast(1.0),
                        keyFifths = currentKey.coerceIn(-7, 7),
                        rehearsalMark = rehearsalMark
                    )
                )
            )

            cursorTick = nextTick
            measureNumber++
        }

        return spans
    }

    private fun findMeasureSpan(spans: List<MeasureTickSpan>, tick: Long): MeasureTickSpan {
        var lo = 0
        var hi = spans.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = spans[mid]
            when {
                tick < s.startTick -> hi = mid - 1
                tick >= s.endTick -> lo = mid + 1
                else -> return s
            }
        }
        return spans[lo.coerceIn(0, spans.lastIndex)]
    }

    private fun ensureRemaining(reader: ByteReader, chunkEnd: Int, needed: Int, trackIndex: Int) {
        if (reader.position + needed > chunkEnd) {
            throw ScoreParseException(
                "Truncated MIDI channel event in track $trackIndex (need $needed bytes)"
            )
        }
    }

    private fun decodeMidiText(bytes: ByteArray): String =
        String(bytes, Charsets.UTF_8)
            .replace("\u0000", "")
            .trim()

    private class ByteReader(private val data: ByteArray) {
        var position: Int = 0

        fun remaining(): Int = data.size - position

        fun peekUInt8(): Int {
            if (position >= data.size) throw ScoreParseException("Unexpected EOF in MIDI stream")
            return data[position].toInt() and 0xFF
        }

        fun readUInt8(): Int {
            if (position >= data.size) throw ScoreParseException("Unexpected EOF in MIDI stream")
            return data[position++].toInt() and 0xFF
        }

        fun readUInt16(): Int {
            if (position + 2 > data.size) throw ScoreParseException("Unexpected EOF reading uint16 in MIDI stream")
            val b0 = data[position++].toInt() and 0xFF
            val b1 = data[position++].toInt() and 0xFF
            return (b0 shl 8) or b1
        }

        fun readUInt32(): Long {
            if (position + 4 > data.size) throw ScoreParseException("Unexpected EOF reading uint32 in MIDI stream")
            val b0 = (data[position++].toInt() and 0xFF).toLong()
            val b1 = (data[position++].toInt() and 0xFF).toLong()
            val b2 = (data[position++].toInt() and 0xFF).toLong()
            val b3 = (data[position++].toInt() and 0xFF).toLong()
            return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }

        fun readAscii(length: Int): String {
            if (position + length > data.size) throw ScoreParseException("Unexpected EOF reading ASCII tag")
            val s = String(data, position, length, Charsets.US_ASCII)
            position += length
            return s
        }

        fun readBytes(length: Int): ByteArray {
            if (position + length > data.size) throw ScoreParseException("Unexpected EOF reading $length bytes")
            val copy = data.copyOfRange(position, position + length)
            position += length
            return copy
        }

        fun skip(length: Int) {
            if (length < 0 || position + length > data.size) {
                throw ScoreParseException("Unexpected EOF skipping $length bytes in MIDI stream")
            }
            position += length
        }

        fun readVlq(limit: Int): Long {
            var value = 0L
            for (i in 0 until 4) {
                if (position >= limit) {
                    throw ScoreParseException("Truncated VLQ in MIDI track at byte $position")
                }
                val b = data[position++].toInt() and 0xFF
                value = (value shl 7) or (b and 0x7F).toLong()
                if ((b and 0x80) == 0) {
                    return value
                }
            }
            throw ScoreParseException("MIDI VLQ exceeded 4 bytes at byte $position")
        }
    }
}
