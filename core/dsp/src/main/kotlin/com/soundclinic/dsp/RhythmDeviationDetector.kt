package com.soundclinic.dsp

import com.soundclinic.model.AnalysisConfig
import com.soundclinic.model.AttributionConfidence
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.TimeSignature
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Diagnoses tempo rushing/dragging, early/late note onsets, and ensemble attack spread
 * from aligned beat curves and 10 ms SuperFlux onset detection curves.
 */
class RhythmDeviationDetector {

    fun detect(
        score: ScoreDocument,
        alignment: AlignmentResult,
        onsetResult: OnsetDetectionResult,
        salience: PitchSalienceResult,
        config: AnalysisConfig
    ): List<ClinicIssue> {
        if (score.measures.isEmpty()) return emptyList()

        val partNameById = score.parts.associate { it.id to it.name }
        val measureByNumber = score.measures.associateBy { it.number }

        val tempoIssues = detectTempoDrift(
            measures = score.measures,
            alignment = alignment,
            salience = salience,
            config = config
        )

        val measureSimilarity = HashMap<Int, Float>()
        if (alignment.alignmentCurve.isNotEmpty()) {
            val sumByMeasure = HashMap<Int, Double>()
            val countByMeasure = HashMap<Int, Int>()
            for (pt in alignment.alignmentCurve) {
                sumByMeasure[pt.measureNumber] = (sumByMeasure[pt.measureNumber] ?: 0.0) + pt.similarity
                countByMeasure[pt.measureNumber] = (countByMeasure[pt.measureNumber] ?: 0) + 1
            }
            for ((mNum, sum) in sumByMeasure) {
                val count = countByMeasure.getValue(mNum)
                if (count > 0) {
                    measureSimilarity[mNum] = (sum / count.toDouble()).toFloat()
                }
            }
        }

        val attackingGroups = groupSimultaneousAttacks(score.notes)
        val onsetAndSpreadIssues = detectOnsetAndSpreadIssues(
            measures = score.measures,
            measureByNumber = measureByNumber,
            measureSimilarity = measureSimilarity,
            snappedOnsets = alignment.snappedOnsets,
            attackingGroups = attackingGroups,
            onsetResult = onsetResult,
            partNameById = partNameById,
            config = config
        )

        return (tempoIssues + onsetAndSpreadIssues).sortedWith(
            compareBy<ClinicIssue> { it.measureNumber }.thenBy { it.beatInMeasure }.thenBy { it.id }
        )
    }

    private fun detectTempoDrift(
        measures: List<MeasureInfo>,
        alignment: AlignmentResult,
        salience: PitchSalienceResult,
        config: AnalysisConfig
    ): List<ClinicIssue> {
        if (measures.size < 2 || salience.numFrames == 0) return emptyList()

        var peakRms = 0f
        for (r in salience.frameRms) if (r > peakRms) peakRms = r
        if (peakRms < 1e-4f) return emptyList()
        val activeThresh = max(1e-4f, min(0.015f, peakRms * 0.08f))

        val isMeasureActive = BooleanArray(measures.size) { idx ->
            val m = measures[idx]
            val aStart = alignment.scoreToAudioSec(m.startSec)
            val aEnd = alignment.scoreToAudioSec(m.startSec + m.durationSec)
            val fLo = (aStart / salience.hopSec).toInt().coerceIn(0, salience.numFrames - 1)
            val fHi = (aEnd / salience.hopSec).toInt().coerceIn(fLo, salience.numFrames - 1)
            var active = false
            for (f in fLo..fHi) {
                if (salience.frameRms[f] >= activeThresh) {
                    active = true
                    break
                }
            }
            active
        }

        val issues = ArrayList<ClinicIssue>()
        var runStart = -1
        var runDir = 0 // +1 rushing, -1 dragging

        fun flushRun(endIdx: Int) {
            if (runStart < 0) return
            val len = endIdx - runStart + 1
            if (len >= 2) {
                val mFirst = measures[runStart]
                val mLast = measures[endIdx]
                var sumLocal = 0.0
                var sumExpected = 0.0
                var maxAbsPct = 0.0
                for (k in runStart..endIdx) {
                    val m = measures[k]
                    val local = alignment.measureLocalBpm[m.number] ?: m.tempoBpm
                    val pct = (local - m.tempoBpm) / m.tempoBpm * 100.0
                    sumLocal += local
                    sumExpected += m.tempoBpm
                    if (abs(pct) > maxAbsPct) maxAbsPct = abs(pct)
                }
                val meanLocal = sumLocal / len.toDouble()
                val meanExpected = sumExpected / len.toDouble()
                val meanPct = (meanLocal - meanExpected) / meanExpected * 100.0
                val severity = if (maxAbsPct >= config.tempoDriftCritPct) {
                    IssueSeverity.CRITICAL
                } else {
                    IssueSeverity.WARNING
                }
                val type = if (runDir > 0) IssueType.RHYTHM_RUSHING else IssueType.RHYTHM_DRAGGING
                val aStart = alignment.scoreToAudioSec(mFirst.startSec)
                val sEnd = (mLast.startSec + mLast.durationSec).coerceAtLeast(mFirst.startSec)
                val aEnd = alignment.scoreToAudioSec(sEnd).coerceAtLeast(aStart)
                val absPctInt = abs(meanPct).roundToInt()
                val localBpmStr = String.format(Locale.US, "%.1f", meanLocal)
                val expBpmStr = String.format(Locale.US, "%.1f", meanExpected)
                val titleVerb = if (runDir > 0) "テンポ走り（+${absPctInt}%）" else "テンポモタり（-${absPctInt}%）"
                val detailVerb = if (runDir > 0) "速く走っています" else "遅くモタっています"
                val advice = if (runDir > 0) {
                    "フレーズ移行部で前のめりにならないよう、休符や伸ばし拍の裏拍（8分音符）を全員で感じてテンポ（♩=${expBpmStr}）を保ってください。"
                } else {
                    "ブレス後の立ち上がりや子音をコンパクトに入れ、重心を高く保ってテンポ（♩=${expBpmStr}）の減速を防いでください。"
                }

                issues.add(
                    ClinicIssue(
                        id = "tempo_${mFirst.number}_${mLast.number}_${type.name}",
                        category = IssueCategory.RHYTHM,
                        type = type,
                        severity = severity,
                        measureNumber = mFirst.number,
                        beatInMeasure = 0.0,
                        scoreStartSec = mFirst.startSec,
                        scoreEndSec = sEnd,
                        audioStartSec = aStart,
                        audioEndSec = aEnd,
                        localBpm = meanLocal,
                        expectedBpm = meanExpected,
                        attributedParts = emptyList(),
                        attributionConfidence = AttributionConfidence.ENSEMBLE,
                        titleJa = titleVerb,
                        detailJa = "第${mFirst.number}〜${mLast.number}小節全体にかけて、指定テンポ♩=${expBpmStr}に対し" +
                            "実測♩=${localBpmStr}と約${absPctInt}%${detailVerb}。",
                        adviceJa = advice
                    )
                )
            }
            runStart = -1
            runDir = 0
        }

        for (i in measures.indices) {
            if (!isMeasureActive[i]) {
                flushRun(i - 1)
                continue
            }
            val m = measures[i]
            val localBpm = alignment.measureLocalBpm[m.number] ?: m.tempoBpm
            val driftPct = (localBpm - m.tempoBpm) / m.tempoBpm * 100.0
            val dir = when {
                driftPct >= config.tempoDriftWarnPct -> 1
                driftPct <= -config.tempoDriftWarnPct -> -1
                else -> 0
            }
            if (dir == 0) {
                flushRun(i - 1)
            } else if (runStart < 0) {
                runStart = i
                runDir = dir
            } else if (dir != runDir || m.number != measures[i - 1].number + 1) {
                flushRun(i - 1)
                runStart = i
                runDir = dir
            }
        }
        flushRun(measures.size - 1)

        return issues
    }

    private fun detectOnsetAndSpreadIssues(
        measures: List<MeasureInfo>,
        measureByNumber: Map<Int, MeasureInfo>,
        measureSimilarity: Map<Int, Float>,
        snappedOnsets: List<SnappedOnset>,
        attackingGroups: List<AttackGroup>,
        onsetResult: OnsetDetectionResult,
        partNameById: Map<String, String>,
        config: AnalysisConfig
    ): List<ClinicIssue> {
        if (snappedOnsets.isEmpty()) return emptyList()

        val odf = onsetResult.odf
        var maxOdf = 0f
        for (v in odf) if (v > maxOdf) maxOdf = v
        val minSpreadPeak = max(0.35f, maxOdf * 0.08f)
        val minOnsetPeak = max(MIN_ONSET_ABS_PEAK, maxOdf * MIN_ONSET_ODF_RATIO)

        val onsetCandidates = ArrayList<ClinicIssue>()
        val spreadCandidates = ArrayList<ClinicIssue>()

        for (idx in snappedOnsets.indices) {
            val snapped = snappedOnsets[idx]
            val mSim = measureSimilarity[snapped.measureNumber]
            if (mSim != null && mSim < MIN_MEASURE_SIMILARITY) continue

            val group = findAttackGroup(attackingGroups, snapped.scoreOnsetSec) ?: continue
            val attackingParts = group.partIds.map { partNameById[it] ?: it }.distinct()
            if (attackingParts.isEmpty()) continue

            val measure = measureByNumber[snapped.measureNumber] ?: measures.first()
            val expectedTotalParts = attackingGroups.maxOfOrNull { it.partIds.size } ?: attackingParts.size
            val safeBeat = snapped.beatInMeasure.coerceIn(
                0.0,
                (measure.timeSignature.beatsPerMeasure - 1e-4).coerceAtLeast(0.0)
            )
            val beatLabel = formatMusicalBeat(safeBeat, measure.timeSignature)

            // 1. Ensemble attack spread on multi-part simultaneous attacks
            if (attackingParts.size >= 2 && odf.size >= 5 && snapped.snappedAudioSec != null) {
                val anchor = snapped.snappedAudioSec
                val prevBound = if (idx > 0) {
                    val prevAnchor = snappedOnsets[idx - 1].snappedAudioSec
                        ?: snappedOnsets[idx - 1].gridAudioSec
                    0.5 * (prevAnchor + anchor)
                } else {
                    0.0
                }
                val nextBound = if (idx + 1 < snappedOnsets.size) {
                    val nextAnchor = snappedOnsets[idx + 1].snappedAudioSec
                        ?: snappedOnsets[idx + 1].gridAudioSec
                    0.5 * (anchor + nextAnchor)
                } else {
                    Double.POSITIVE_INFINITY
                }

                val wStart = max(prevBound, anchor - SPREAD_HALF_WINDOW_SEC)
                val wEnd = min(nextBound, anchor + SPREAD_HALF_WINDOW_SEC)
                val spreadMs = measureOdfSpreadMs(odf, onsetResult.hopSec, wStart, wEnd, minSpreadPeak)

                if (spreadMs != null && spreadMs >= config.spreadWarnMs) {
                    val severity = if (spreadMs >= config.spreadCritMs) {
                        IssueSeverity.CRITICAL
                    } else {
                        IssueSeverity.WARNING
                    }
                    val spreadInt = spreadMs.roundToInt()
                    val halfSpanSec = (spreadMs * 0.5) / 1000.0
                    spreadCandidates.add(
                        ClinicIssue(
                            id = "spread_${snapped.measureNumber}_${idx}",
                            category = IssueCategory.RHYTHM,
                            type = IssueType.RHYTHM_ENSEMBLE_SPREAD,
                            severity = severity,
                            measureNumber = snapped.measureNumber,
                            beatInMeasure = safeBeat,
                            scoreStartSec = snapped.scoreOnsetSec,
                            scoreEndSec = snapped.scoreOnsetSec,
                            audioStartSec = (anchor - halfSpanSec).coerceAtLeast(0.0),
                            audioEndSec = anchor + halfSpanSec,
                            deviationMs = spreadMs,
                            attributedParts = attackingParts,
                            attributionConfidence = AttributionConfidence.ENSEMBLE,
                            titleJa = "アタックの縦ずれ・ばらつき（約${spreadInt}ms）",
                            detailJa = "第${snapped.measureNumber}小節 ${beatLabel}の同時発音" +
                                "（${attackingParts.joinToString("・")}）で、立ち上がりが約${spreadInt}msばらついています。",
                            adviceJa = "発声前の予備ブレス（アウフタクト）の深さとタイミングを視線・呼吸で揃え、子音の発音を一点に集中させてください。"
                        )
                    )
                }
            }

            // 2. Early / Late onset relative to 2-measure linear beat grid t_grid (skip weak-ODF peaks)
            val devMs = snapped.deviationMs ?: continue
            if (snapped.peakStrength < minOnsetPeak) continue
            if (abs(devMs) >= config.rhythmWarnMs) {
                val severity = if (abs(devMs) >= config.rhythmCritMs) {
                    IssueSeverity.CRITICAL
                } else {
                    IssueSeverity.WARNING
                }
                val isEarly = devMs < 0.0
                val type = if (isEarly) IssueType.RHYTHM_EARLY_ONSET else IssueType.RHYTHM_LATE_ONSET
                val conf = when {
                    attackingParts.size == 1 -> AttributionConfidence.HIGH
                    attackingParts.size >= expectedTotalParts -> AttributionConfidence.ENSEMBLE
                    else -> AttributionConfidence.MEDIUM
                }
                val partLabel = if (conf == AttributionConfidence.ENSEMBLE) {
                    "アンサンブル"
                } else {
                    attackingParts.joinToString("・")
                }
                val absMsInt = abs(devMs).roundToInt()
                val signedStr = if (isEarly) "-${absMsInt}ms" else "+${absMsInt}ms"
                val titleVerb = if (isEarly) "早入り（$signedStr）" else "入り遅れ（$signedStr）"
                val detailVerb = if (isEarly) "早く" else "遅れて"
                val advice = if (isEarly) {
                    "${partLabel}は前の音符の長さを最後まで保ち、拍の頭を急いで取りに行かないよう休符のカウントを明確にしてください。"
                } else {
                    "${partLabel}は発声の半拍前から息を準備し、子音の立ち上がりが遅れないようビートに対して前向きに反応してください。"
                }

                val aTime = snapped.snappedAudioSec ?: snapped.gridAudioSec
                onsetCandidates.add(
                    ClinicIssue(
                        id = "onset_${snapped.measureNumber}_${idx}_${type.name}",
                        category = IssueCategory.RHYTHM,
                        type = type,
                        severity = severity,
                        measureNumber = snapped.measureNumber,
                        beatInMeasure = safeBeat,
                        scoreStartSec = snapped.scoreOnsetSec,
                        scoreEndSec = (snapped.scoreOnsetSec + measure.durationSec * 0.1).coerceAtLeast(snapped.scoreOnsetSec),
                        audioStartSec = min(aTime, snapped.gridAudioSec).coerceAtLeast(0.0),
                        audioEndSec = max(aTime, snapped.gridAudioSec).coerceAtLeast(0.0),
                        deviationMs = devMs,
                        attributedParts = if (conf == AttributionConfidence.ENSEMBLE) emptyList() else attackingParts,
                        attributionConfidence = conf,
                        titleJa = "${partLabel}の${titleVerb}",
                        detailJa = "第${snapped.measureNumber}小節 ${beatLabel}で、" +
                            "${partLabel}の入りが基準ビートより約${absMsInt}ms${detailVerb}います。",
                        adviceJa = advice
                    )
                )
            }
        }

        val coalescedOnsets = coalesceByMeasureAndType(onsetCandidates)
        val coalescedSpread = coalesceByMeasureAndType(spreadCandidates)
        return capTopOnePerMeasure(coalescedOnsets + coalescedSpread)
    }

    private fun capTopOnePerMeasure(candidates: List<ClinicIssue>): List<ClinicIssue> {
        if (candidates.size <= 1) return candidates
        val bestByMeasure = LinkedHashMap<Int, ClinicIssue>(candidates.size)
        for (c in candidates) {
            val prev = bestByMeasure[c.measureNumber]
            if (prev == null || isHigherRhythmPriority(c, prev)) {
                bestByMeasure[c.measureNumber] = c
            }
        }
        return bestByMeasure.values.toList()
    }

    private fun isHigherRhythmPriority(candidate: ClinicIssue, incumbent: ClinicIssue): Boolean {
        val cSev = if (candidate.severity == IssueSeverity.CRITICAL) 1 else 0
        val iSev = if (incumbent.severity == IssueSeverity.CRITICAL) 1 else 0
        if (cSev != iSev) return cSev > iSev
        val cMag = abs(candidate.deviationMs ?: 0.0)
        val iMag = abs(incumbent.deviationMs ?: 0.0)
        if (cMag != iMag) return cMag > iMag
        if (candidate.beatInMeasure != incumbent.beatInMeasure) {
            return candidate.beatInMeasure < incumbent.beatInMeasure
        }
        return candidate.id < incumbent.id
    }

    /**
     * Measures `2 * sigma_ms` rising-edge width of the ODF cluster above 35% peak height within
     * `±100 ms` of the local peak, weighting post-peak decay (`f > peakFrame`) by `0.55` so room
     * reverb tails do not masquerade as staggered ensemble entrances.
     */
    internal fun measureOdfSpreadMs(
        odf: FloatArray,
        hopSec: Double,
        wStartSec: Double,
        wEndSec: Double,
        minPeak: Float
    ): Double? {
        if (!hopSec.isFinite() || hopSec <= 0.0) return 0.0
        if (odf.isEmpty() || !wStartSec.isFinite() || !wEndSec.isFinite() || wEndSec <= wStartSec) return null
        val fLo = (wStartSec / hopSec).toInt().coerceIn(0, odf.size - 1)
        val fHi = (wEndSec / hopSec).toInt().coerceIn(fLo, odf.size - 1)
        if (fHi - fLo < 2) return null

        var peakVal = 0f
        var peakFrame = fLo
        for (f in fLo..fHi) {
            val v = odf[f]
            if (v.isFinite() && v > peakVal) {
                peakVal = v
                peakFrame = f
            }
        }
        if (peakVal < minPeak) return null

        val halfWindowFrames = (SPREAD_HALF_WINDOW_SEC / hopSec).roundToInt().coerceAtLeast(1)
        val localLo = max(fLo, peakFrame - halfWindowFrames)
        val localHi = min(fHi, peakFrame + halfWindowFrames)

        val thresh = SPREAD_PEAK_THRESHOLD_RATIO * peakVal
        var firstAbove = -1
        var lastAbove = -1
        for (f in localLo..localHi) {
            val v = odf[f]
            if (v.isFinite() && v >= thresh) {
                if (firstAbove < 0) firstAbove = f
                lastAbove = f
            }
        }
        if (firstAbove < 0 || lastAbove <= firstAbove) return 0.0

        var sumW = 0.0
        var sumT = 0.0
        var sumT2 = 0.0
        for (f in firstAbove..lastAbove) {
            val rawW = odf[f].toDouble()
            if (!rawW.isFinite() || rawW <= 0.0) continue
            val w = if (f > peakFrame) rawW * POST_PEAK_DECAY_WEIGHT else rawW
            if (!w.isFinite() || w <= 0.0) continue
            val t = f.toDouble()
            sumW += w
            sumT += w * t
            sumT2 += w * t * t
        }
        if (sumW <= 1e-9) return 0.0

        val mean = sumT / sumW
        val variance = (sumT2 / sumW - mean * mean).coerceAtLeast(0.0)
        val sigmaFrames = sqrt(variance)
        return 2.0 * sigmaFrames * hopSec * 1000.0
    }

    private fun coalesceByMeasureAndType(candidates: List<ClinicIssue>): List<ClinicIssue> {
        if (candidates.size <= 1) return candidates
        val grouped = LinkedHashMap<String, MutableList<ClinicIssue>>()
        for (c in candidates) {
            val key = "${c.measureNumber}|${c.type.name}"
            grouped.getOrPut(key) { ArrayList() }.add(c)
        }
        val out = ArrayList<ClinicIssue>(grouped.size)
        for ((_, list) in grouped) {
            if (list.size == 1) {
                out.add(list[0])
            } else {
                val worst = list.maxBy {
                    val sev = if (it.severity == IssueSeverity.CRITICAL) 10000.0 else 0.0
                    sev + abs(it.deviationMs ?: 0.0)
                }
                out.add(worst)
            }
        }
        return out
    }

    private class AttackGroup(
        val timeSec: Double,
        val partIds: List<String>
    )

    private fun groupSimultaneousAttacks(notes: List<NoteEvent>): List<AttackGroup> {
        val attacks = notes
            .asSequence()
            .filter { !it.isTieContinuation && !it.isGrace }
            .sortedBy { it.startSec }
            .toList()
        if (attacks.isEmpty()) return emptyList()

        val groups = ArrayList<AttackGroup>()
        var idx = 0
        while (idx < attacks.size) {
            val startT = attacks[idx].startSec
            val parts = LinkedHashSet<String>()
            var sumT = 0.0
            var count = 0
            while (idx < attacks.size && attacks[idx].startSec - startT <= 0.015) {
                parts.add(attacks[idx].partId)
                sumT += attacks[idx].startSec
                count++
                idx++
            }
            groups.add(AttackGroup(sumT / count.toDouble(), parts.toList()))
        }
        return groups
    }

    private fun findAttackGroup(groups: List<AttackGroup>, targetSec: Double): AttackGroup? {
        if (groups.isEmpty()) return null
        var lo = 0
        var hi = groups.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (groups[mid].timeSec < targetSec) lo = mid + 1 else hi = mid
        }
        var best: AttackGroup? = null
        var bestDist = 0.030
        for (k in (lo - 1)..(lo + 1)) {
            if (k in groups.indices) {
                val d = abs(groups[k].timeSec - targetSec)
                if (d <= bestDist) {
                    bestDist = d
                    best = groups[k]
                }
            }
        }
        return best
    }

    private fun formatMusicalBeat(beatInMeasure: Double, ts: TimeSignature): String {
        val beatInTs = if (ts.denominator == 4) beatInMeasure else beatInMeasure * (ts.denominator / 4.0)
        return MusicTheoryUtil.formatMusicalBeat(beatInTs, ts)
    }

    companion object {
        const val SPREAD_HALF_WINDOW_SEC = 0.100
        private const val SPREAD_PEAK_THRESHOLD_RATIO = 0.35f
        private const val POST_PEAK_DECAY_WEIGHT = 0.55
        private const val MIN_MEASURE_SIMILARITY = 0.50f
        private const val MIN_ONSET_ABS_PEAK = 0.45f
        private const val MIN_ONSET_ODF_RATIO = 0.12f
        const val SPREAD_WARN_MS = 50.0
        const val SPREAD_CRIT_MS = 80.0
    }
}
