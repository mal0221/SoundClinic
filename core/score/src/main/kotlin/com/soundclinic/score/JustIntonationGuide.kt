package com.soundclinic.score

import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScorePart
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Per-part chord voicing assignment and 5-limit / barbershop Just Intonation target offset
 * relative to 12-tone Equal Temperament (root = `0.0¢`).
 */
data class PartVoicingGuide(
    val partId: String,
    val partName: String,
    val midiPitch: Int,
    val noteName: String,
    val intervalLabelJa: String,
    val justIntonationOffsetCents: Double,
    val roleHintJa: String
)

/**
 * Dominant chord voicing and actionable Japanese Just Intonation coaching guide for a measure.
 */
data class MeasureChordGuide(
    val measureNumber: Int,
    val chordSymbol: String,
    val rootMidi: Int,
    val rootNoteName: String,
    val keyFifths: Int,
    val parts: List<PartVoicingGuide>,
    val tuningTipJa: String
)

/**
 * Pure deterministic music-theory engine for a cappella chord voicing analysis and
 * 5-limit / barbershop Just Intonation coaching.
 */
object JustIntonationGuide {

    private const val EPSILON_SEC = 1e-6
    private const val MIN_MEANINGFUL_SLICE_SEC = 0.05

    private data class ClippedSpan(
        val partId: String,
        val startSec: Double,
        val endSec: Double,
        val midiPitch: Int,
        val originalDurationSec: Double
    )

    private data class VoicingSlice(
        val startSec: Double,
        val endSec: Double,
        val partPitches: Map<String, Int>
    ) {
        val durationSec: Double get() = endSec - startSec
        val distinctPitchClasses: Int get() = partPitches.values.map { it % 12 }.toSet().size
    }

    private enum class ChordQuality(
        val symbolSuffix: String,
        val tones: Set<Int>,
        val priorityBonus: Int,
        val isDominantSeventh: Boolean = false
    ) {
        DOM7("7", setOf(0, 4, 7, 10), priorityBonus = 3, isDominantSeventh = true),
        MAJ7("Maj7", setOf(0, 4, 7, 11), priorityBonus = 3),
        MIN7("m7", setOf(0, 3, 7, 10), priorityBonus = 3),
        MAJ("", setOf(0, 4, 7), priorityBonus = 2),
        MIN("m", setOf(0, 3, 7), priorityBonus = 2),
        SUS4("sus4", setOf(0, 5, 7), priorityBonus = 1),
        DIM("dim", setOf(0, 3, 6), priorityBonus = 1),
        FIFTH("5", setOf(0, 7), priorityBonus = 0),
        UNISON(" (Unison)", setOf(0), priorityBonus = 0)
    }

    private data class DetectedChord(
        val rootPitchClass: Int,
        val quality: ChordQuality,
        val chordSymbol: String
    )

    private data class IntervalSpec(
        val labelJa: String,
        val offsetCents: Double,
        val roleHintJa: String
    )

    /**
     * Builds a [MeasureChordGuide] for [measureNumber] in [score].
     *
     * When [beatInMeasure] is provided and finite, targets the active chord voicing at that beat
     * (falling back to the nearest active voicing inside the measure if that instant is a rest).
     * When [beatInMeasure] is `null`, selects the longest-sustained multi-voice chord voicing
     * within [measureNumber].
     *
     * Returns `null` if [measureNumber] does not exist or contains no pitched sounding notes.
     */
    fun buildForMeasure(
        score: ScoreDocument,
        measureNumber: Int,
        beatInMeasure: Double? = null
    ): MeasureChordGuide? {
        val measure = score.measures.firstOrNull { it.number == measureNumber } ?: return null
        val measureStart = measure.startSec
        val measureEnd = measure.startSec + measure.durationSec
        if (measureEnd - measureStart <= EPSILON_SEC) return null

        val partById: Map<String, ScorePart> = score.parts.associateBy { it.id }
        val partOrder: Map<String, Int> = score.parts.withIndex().associate { it.value.id to it.index }

        val spans = collectMeasureSpans(score, partById, measureStart, measureEnd)
        if (spans.isEmpty()) return null

        val slices = buildMergedSlices(spans, measureStart, measureEnd)
        if (slices.isEmpty()) return null

        val finiteBeat = beatInMeasure?.takeIf { it.isFinite() }
        val selectedSlice = if (finiteBeat != null) {
            val beatsPerMeasure = measure.timeSignature.beatsPerMeasure
            val clampedBeat = finiteBeat.coerceIn(0.0, beatsPerMeasure)
            val targetSec = measureStart + (clampedBeat / beatsPerMeasure) * measure.durationSec
            selectSliceForTime(slices, targetSec)
        } else {
            selectDominantSlice(slices)
        }

        val orderedPartEntries = selectedSlice.partPitches.entries.sortedWith(
            compareBy<Map.Entry<String, Int>> { partOrder[it.key] ?: Int.MAX_VALUE }
                .thenBy { it.key }
        )
        if (orderedPartEntries.isEmpty()) return null

        val preferFlats = measure.keyFifths < 0
        val lowestMidi = orderedPartEntries.minOf { it.value }
        val bassPitchClass = lowestMidi % 12
        val pitchClasses = orderedPartEntries.map { it.value % 12 }.toSet()

        val chord = identifyChord(
            pitchClasses = pitchClasses,
            bassPitchClass = bassPitchClass,
            preferFlats = preferFlats
        )

        val rootMidi = orderedPartEntries
            .filter { it.value % 12 == chord.rootPitchClass }
            .minOfOrNull { it.value }
            ?: lowestMidi
        val rootNoteName = MusicTheoryUtil.midiToNoteName(rootMidi, preferFlats)

        val partGuides = orderedPartEntries.map { (partId, midiPitch) ->
            val partName = partById[partId]?.name ?: partId
            val noteName = MusicTheoryUtil.midiToNoteName(midiPitch, preferFlats)
            val semitones = (midiPitch - chord.rootPitchClass).mod(12)
            val spec = intervalSpec(
                semitones = semitones,
                isLowestRoot = (midiPitch == rootMidi && semitones == 0),
                isDominantSeventh = chord.quality.isDominantSeventh
            )
            PartVoicingGuide(
                partId = partId,
                partName = partName,
                midiPitch = midiPitch,
                noteName = noteName,
                intervalLabelJa = spec.labelJa,
                justIntonationOffsetCents = spec.offsetCents,
                roleHintJa = spec.roleHintJa
            )
        }

        val tuningTipJa = buildTuningTipJa(
            chord = chord,
            rootNoteName = rootNoteName,
            parts = partGuides
        )

        return MeasureChordGuide(
            measureNumber = measureNumber,
            chordSymbol = chord.chordSymbol,
            rootMidi = rootMidi,
            rootNoteName = rootNoteName,
            keyFifths = measure.keyFifths,
            parts = partGuides,
            tuningTipJa = tuningTipJa
        )
    }

    private fun collectMeasureSpans(
        score: ScoreDocument,
        partById: Map<String, ScorePart>,
        measureStart: Double,
        measureEnd: Double
    ): List<ClippedSpan> {
        val result = ArrayList<ClippedSpan>()
        for (note in score.notes) {
            if (note.isGrace || note.durationSec <= 0.0) continue
            if (partById[note.partId]?.isPercussion == true) continue
            val noteStart = note.startSec
            val noteEnd = note.startSec + note.durationSec
            if (noteEnd <= measureStart + EPSILON_SEC || noteStart >= measureEnd - EPSILON_SEC) continue
            val clippedStart = max(noteStart, measureStart)
            val clippedEnd = min(noteEnd, measureEnd)
            if (clippedEnd - clippedStart > EPSILON_SEC) {
                result.add(
                    ClippedSpan(
                        partId = note.partId,
                        startSec = clippedStart,
                        endSec = clippedEnd,
                        midiPitch = note.midiPitch,
                        originalDurationSec = note.durationSec
                    )
                )
            }
        }
        return result
    }

    private fun buildMergedSlices(
        spans: List<ClippedSpan>,
        measureStart: Double,
        measureEnd: Double
    ): List<VoicingSlice> {
        val rawBoundaries = ArrayList<Double>(spans.size * 2 + 2)
        rawBoundaries.add(measureStart)
        rawBoundaries.add(measureEnd)
        for (span in spans) {
            rawBoundaries.add(span.startSec)
            rawBoundaries.add(span.endSec)
        }
        rawBoundaries.sort()

        val boundaries = ArrayList<Double>(rawBoundaries.size)
        for (t in rawBoundaries) {
            if (boundaries.isEmpty() || t - boundaries.last() > EPSILON_SEC) {
                boundaries.add(t)
            }
        }

        val merged = ArrayList<VoicingSlice>()
        for (i in 0 until boundaries.size - 1) {
            val t0 = boundaries[i]
            val t1 = boundaries[i + 1]
            if (t1 - t0 <= EPSILON_SEC) continue
            val mid = (t0 + t1) * 0.5

            val activeByPart = LinkedHashMap<String, ClippedSpan>()
            for (span in spans) {
                if (span.startSec <= mid + EPSILON_SEC && span.endSec >= mid - EPSILON_SEC) {
                    val existing = activeByPart[span.partId]
                    if (existing == null ||
                        span.originalDurationSec > existing.originalDurationSec + EPSILON_SEC ||
                        (abs(span.originalDurationSec - existing.originalDurationSec) <= EPSILON_SEC &&
                            span.midiPitch > existing.midiPitch)
                    ) {
                        activeByPart[span.partId] = span
                    }
                }
            }
            if (activeByPart.isEmpty()) continue

            val partPitches = LinkedHashMap<String, Int>(activeByPart.size)
            for ((partId, span) in activeByPart) {
                partPitches[partId] = span.midiPitch
            }

            val prev = merged.lastOrNull()
            if (prev != null &&
                abs(prev.endSec - t0) <= EPSILON_SEC &&
                prev.partPitches == partPitches
            ) {
                merged[merged.lastIndex] = prev.copy(endSec = t1)
            } else {
                merged.add(VoicingSlice(startSec = t0, endSec = t1, partPitches = partPitches))
            }
        }
        return merged
    }

    private fun selectSliceForTime(slices: List<VoicingSlice>, targetSec: Double): VoicingSlice {
        val exact = slices.firstOrNull {
            it.startSec <= targetSec + EPSILON_SEC && it.endSec > targetSec + EPSILON_SEC
        }
        if (exact != null) return exact

        val atEndBoundary = slices.lastOrNull {
            it.startSec <= targetSec + EPSILON_SEC && it.endSec >= targetSec - EPSILON_SEC
        }
        if (atEndBoundary != null) return atEndBoundary

        return slices.minWith(
            compareBy<VoicingSlice> { slice ->
                when {
                    targetSec < slice.startSec -> slice.startSec - targetSec
                    targetSec > slice.endSec -> targetSec - slice.endSec
                    else -> 0.0
                }
            }
                .thenByDescending { it.partPitches.size }
                .thenByDescending { it.durationSec }
                .thenBy { it.startSec }
        )
    }

    private fun selectDominantSlice(slices: List<VoicingSlice>): VoicingSlice {
        val multiVoice = slices.filter { it.partPitches.size >= 2 }
        val pool = when {
            multiVoice.any { it.distinctPitchClasses >= 2 && it.durationSec >= MIN_MEANINGFUL_SLICE_SEC } ->
                multiVoice.filter { it.distinctPitchClasses >= 2 && it.durationSec >= MIN_MEANINGFUL_SLICE_SEC }
            multiVoice.isNotEmpty() -> multiVoice
            else -> slices
        }

        return pool.maxWith(
            compareBy<VoicingSlice> { it.durationSec }
                .thenBy { it.distinctPitchClasses }
                .thenBy { it.partPitches.size }
                .thenByDescending { -it.startSec }
        )
    }

    private fun identifyChord(
        pitchClasses: Set<Int>,
        bassPitchClass: Int,
        preferFlats: Boolean
    ): DetectedChord {
        if (pitchClasses.size <= 1) {
            val rootPc = pitchClasses.firstOrNull() ?: bassPitchClass
            val rootName = pitchClassName(rootPc, preferFlats)
            return DetectedChord(
                rootPitchClass = rootPc,
                quality = ChordQuality.UNISON,
                chordSymbol = "${rootName}${ChordQuality.UNISON.symbolSuffix}"
            )
        }

        val candidates = listOf(
            ChordQuality.DOM7,
            ChordQuality.MAJ7,
            ChordQuality.MIN7,
            ChordQuality.MAJ,
            ChordQuality.MIN,
            ChordQuality.SUS4,
            ChordQuality.DIM,
            ChordQuality.FIFTH
        )

        var bestRootPc = bassPitchClass
        var bestQuality = ChordQuality.FIFTH
        var bestScore = Int.MIN_VALUE

        for (rootPc in pitchClasses.sorted()) {
            val rel = pitchClasses.map { (it - rootPc + 12) % 12 }.toSet()
            val isBassRoot = (rootPc == bassPitchClass)

            for (quality in candidates) {
                if (!matchesEssentialTones(quality, rel, pitchClasses.size)) continue
                val matched = rel.count { it in quality.tones }
                val missing = quality.tones.count { it !in rel }
                val extra = rel.count { it !in quality.tones }

                val score = matched * 30 -
                    extra * 25 -
                    missing * 18 +
                    (if (isBassRoot) 14 else 0) +
                    quality.priorityBonus

                if (score > bestScore ||
                    (score == bestScore && isBassRoot && bestRootPc != bassPitchClass)
                ) {
                    bestScore = score
                    bestRootPc = rootPc
                    bestQuality = quality
                }
            }
        }

        val rootName = pitchClassName(bestRootPc, preferFlats)
        val symbol = if (bestScore == Int.MIN_VALUE) {
            bestRootPc = bassPitchClass
            bestQuality = ChordQuality.FIFTH
            pitchClassName(bassPitchClass, preferFlats)
        } else {
            "$rootName${bestQuality.symbolSuffix}"
        }

        return DetectedChord(
            rootPitchClass = bestRootPc,
            quality = bestQuality,
            chordSymbol = symbol
        )
    }

    private fun matchesEssentialTones(
        quality: ChordQuality,
        rel: Set<Int>,
        pitchClassCount: Int
    ): Boolean = when (quality) {
        ChordQuality.DOM7 -> 4 in rel && 10 in rel
        ChordQuality.MAJ7 -> 4 in rel && 11 in rel
        ChordQuality.MIN7 -> 3 in rel && 10 in rel
        ChordQuality.MAJ -> 4 in rel
        ChordQuality.MIN -> 3 in rel
        ChordQuality.SUS4 -> 5 in rel && 7 in rel && 4 !in rel && 3 !in rel
        ChordQuality.DIM -> 3 in rel && 6 in rel
        ChordQuality.FIFTH -> 7 in rel && pitchClassCount == 2
        ChordQuality.UNISON -> pitchClassCount == 1
    }

    private fun pitchClassName(pitchClass: Int, preferFlats: Boolean): String {
        val sampleMidi = 60 + pitchClass.mod(12)
        return MusicTheoryUtil.midiToNoteName(sampleMidi, preferFlats)
            .dropLastWhile { it.isDigit() || it == '-' }
    }

    private fun intervalSpec(
        semitones: Int,
        isLowestRoot: Boolean,
        isDominantSeventh: Boolean
    ): IntervalSpec = when (semitones.mod(12)) {
        0 -> IntervalSpec(
            labelJa = if (isLowestRoot) "根音" else "根音・オクターブ",
            offsetCents = 0.0,
            roleHintJa = if (isLowestRoot) {
                "和音の土台(ルート)。基準音(0¢)で揺れなく支える"
            } else {
                "根音・オクターブ関係。うなりゼロ(0¢)で澄ませて重ねる"
            }
        )
        1 -> IntervalSpec(
            labelJa = "短2度",
            offsetCents = 11.7,
            roleHintJa = "純正短2度(16:15)。平均律より約12¢高めで張りを保つ"
        )
        2 -> IntervalSpec(
            labelJa = "長2度",
            offsetCents = 3.9,
            roleHintJa = "純正長2度(9:8)。平均律より約4¢高めで広がりを保つ"
        )
        3 -> IntervalSpec(
            labelJa = "短3度",
            offsetCents = 15.6,
            roleHintJa = "短3度・少し高め(6:5)。平均律より約16¢高めで暗く沈まず響く"
        )
        4 -> IntervalSpec(
            labelJa = "長3度",
            offsetCents = -13.7,
            roleHintJa = "長3度・少し低め(5:4)。平均律より約14¢低めで倍音が響き合う"
        )
        5 -> IntervalSpec(
            labelJa = "完全4度",
            offsetCents = -2.0,
            roleHintJa = "純正完全4度(4:3)。平均律よりわずかに2¢低めで安定させる"
        )
        6 -> IntervalSpec(
            labelJa = "増4度/減5度",
            offsetCents = -10.0,
            roleHintJa = "三全音。約10¢低めに収めると不協和の濁りを抑えられる"
        )
        7 -> IntervalSpec(
            labelJa = "完全5度",
            offsetCents = 2.0,
            roleHintJa = "完全5度・わずかに高め(3:2)。+2¢で倍音の芯が立つ"
        )
        8 -> IntervalSpec(
            labelJa = "短6度",
            offsetCents = 13.7,
            roleHintJa = "純正短6度(8:5)。平均律より約14¢高めで響きを整える"
        )
        9 -> IntervalSpec(
            labelJa = "長6度",
            offsetCents = -15.6,
            roleHintJa = "純正長6度(5:3)。平均律より約16¢低めで柔らかく溶かす"
        )
        10 -> if (isDominantSeventh) {
            IntervalSpec(
                labelJa = "属7の短7度",
                offsetCents = -31.2,
                roleHintJa = "属7の短7度・純正7度(7:4)は-31¢と明確に低めに収めると和音がロックする"
            )
        } else {
            IntervalSpec(
                labelJa = "短7度",
                offsetCents = -4.0,
                roleHintJa = "短7度(16:9)。平均律より約4¢低めに収めると5度と自然に溶け合う"
            )
        }
        11 -> IntervalSpec(
            labelJa = "長7度",
            offsetCents = -11.7,
            roleHintJa = "長7度・やや低め(15:8)。平均律より約12¢低めで透明な響きを作る"
        )
        else -> IntervalSpec(
            labelJa = "根音・オクターブ",
            offsetCents = 0.0,
            roleHintJa = "基準音(0¢)で安定させる"
        )
    }

    private fun buildTuningTipJa(
        chord: DetectedChord,
        rootNoteName: String,
        parts: List<PartVoicingGuide>
    ): String {
        fun noteForInterval(semitones: Int): String? =
            parts.firstOrNull { (it.midiPitch - chord.rootPitchClass).mod(12) == semitones }?.noteName

        return when (chord.quality) {
            ChordQuality.UNISON ->
                "ユニゾン/オクターブ($rootNoteName): 基準音に完全一致(0¢)でうなりのない澄んだ響きを作ります"

            ChordQuality.DOM7 -> {
                val third = noteForInterval(4)
                val seventh = noteForInterval(10)
                val details = buildList {
                    if (third != null) add("長3度($third)を-14¢")
                    if (seventh != null) add("属7の短7度($seventh)を-31¢")
                }.joinToString("、")
                if (details.isNotEmpty()) {
                    "${chord.chordSymbol}属7和音: ${details}低めに収めるとバーバーショップ倍音がロックします"
                } else {
                    "${chord.chordSymbol}属7和音: 3度を-14¢、属7の短7度を-31¢低めに収めると倍音がロックします"
                }
            }

            ChordQuality.MAJ -> {
                val third = noteForInterval(4)
                val fifth = noteForInterval(7)
                when {
                    third != null && fifth != null ->
                        "${chord.chordSymbol}メジャー和音: 長3度($third)を-14¢ほど低めに、完全5度($fifth)を+2¢高めに収めると倍音が響き合います"
                    third != null ->
                        "${chord.chordSymbol}メジャー和音: 3度($third)を-14¢ほど低めに収めると倍音が響き合います"
                    else ->
                        "${chord.chordSymbol}メジャー和音: 根音($rootNoteName)を0¢の軸にし、長3度を-14¢低めに整えます"
                }
            }

            ChordQuality.MAJ7 -> {
                val third = noteForInterval(4)
                val seventh = noteForInterval(11)
                val details = buildList {
                    if (third != null) add("長3度($third)を-14¢")
                    if (seventh != null) add("長7度($seventh)を-12¢")
                }.joinToString("、")
                "${chord.chordSymbol}メジャー7th和音: ${details}低めに収めると澄んだ倍音になります"
            }

            ChordQuality.MIN -> {
                val third = noteForInterval(3)
                if (third != null) {
                    "${chord.chordSymbol}マイナー和音: 短3度($third)を+16¢ほど高めに保つと和音が暗く沈まず響き合います"
                } else {
                    "${chord.chordSymbol}マイナー和音: 短3度を+16¢ほど高めに保つと澄んだ響きになります"
                }
            }

            ChordQuality.MIN7 -> {
                val third = noteForInterval(3)
                val seventh = noteForInterval(10)
                val details = buildList {
                    if (third != null) add("短3度($third)を+16¢高め")
                    if (seventh != null) add("短7度($seventh)を-4¢低め")
                }.joinToString("、")
                "${chord.chordSymbol}マイナー7th和音: ${details}に整えると5度と美しく溶け合います"
            }

            ChordQuality.SUS4 -> {
                val fourth = noteForInterval(5)
                val fifth = noteForInterval(7)
                val noteHint = fourth?.let { "完全4度($it)" } ?: "完全4度"
                val fifthHint = fifth?.let { "完全5度($it)" } ?: "完全5度"
                "${chord.chordSymbol}和音: ${noteHint}を-2¢、${fifthHint}を+2¢に保ち、解決への緊張感を揃えます"
            }

            ChordQuality.DIM -> {
                val third = noteForInterval(3)
                val tritone = noteForInterval(6)
                val details = buildList {
                    if (third != null) add("短3度($third)を+16¢")
                    if (tritone != null) add("減5度($tritone)を-10¢")
                }.joinToString("、")
                "${chord.chordSymbol}減和音: ${details}に整えると濁りを抑えて輪郭が立ちます"
            }

            ChordQuality.FIFTH -> {
                val fifth = noteForInterval(7)
                if (fifth != null) {
                    "${chord.chordSymbol}和音: 根音($rootNoteName)を0¢で支え、完全5度($fifth)を+2¢わずかに高めにすると倍音が澄みます"
                } else {
                    val primary = parts.firstOrNull { it.justIntonationOffsetCents != 0.0 }
                    if (primary != null) {
                        val rounded = primary.justIntonationOffsetCents.roundToInt()
                        val sign = if (rounded > 0) "+$rounded" else "$rounded"
                        "${chord.chordSymbol}和音: 根音($rootNoteName)を0¢の軸にし、${primary.intervalLabelJa}(${primary.noteName})を${sign}¢へ合わせます"
                    } else {
                        "${chord.chordSymbol}和音: 根音($rootNoteName)を0¢に揃えて響きの芯を作ります"
                    }
                }
            }
        }
    }
}
