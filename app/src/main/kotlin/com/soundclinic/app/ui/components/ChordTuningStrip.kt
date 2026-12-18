package com.soundclinic.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.app.ui.theme.tabular
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.IssueType
import com.soundclinic.score.MeasureChordGuide
import kotlin.math.abs

/**
 * Pure presentation model for a single part row inside [ChordTuningStrip].
 */
data class PartTuningRowState(
    val partId: String,
    val partName: String,
    val midiPitch: Int,
    val noteName: String,
    val intervalLabelJa: String,
    val justIntonationOffsetCents: Double,
    val roleHintJa: String,
    val idealPositionNorm: Float,
    val observedDeviationCents: Double?,
    val observedPositionNorm: Float?,
    val isDeviated: Boolean,
    val isObservedClamped: Boolean,
    val issueSeverity: IssueSeverity?
)

/**
 * Pure deterministic logic mapping a [MeasureChordGuide] and per-measure [ClinicIssue] list
 * onto normalized `-50¢..+50¢` tuning bar coordinates for [ChordTuningStrip].
 */
object ChordTuningStripLogic {

    /** Symmetric display range (`-50¢ .. 0¢ .. +50¢`) of the horizontal tuning bar. */
    const val MAX_DISPLAY_CENTS: Double = 50.0

    /** Tolerance window around the ideal Just Intonation target (in cents). */
    const val JI_TOLERANCE_CENTS: Double = 12.0

    /**
     * Normalizes a cent offset into `[0f, 1f]` where `0f = -50¢`, `0.5f = 0¢`, `1f = +50¢`.
     * Non-finite inputs (`NaN`, `Infinity`) safely default to center (`0.5f`).
     */
    fun normalizeCentsToBar(cents: Double): Float {
        if (!cents.isFinite()) return 0.5f
        val clamped = cents.coerceIn(-MAX_DISPLAY_CENTS, MAX_DISPLAY_CENTS)
        return ((clamped + MAX_DISPLAY_CENTS) / (2.0 * MAX_DISPLAY_CENTS)).toFloat()
    }

    /**
     * Maps each part in [guide] to a [PartTuningRowState], pairing its ideal Just Intonation
     * cent target with any observed `HARMONY_FLAT` / `HARMONY_SHARP` deviation attributed
     * to that part in [measureIssues].
     */
    fun mapObservedDeviations(
        guide: MeasureChordGuide,
        measureIssues: List<ClinicIssue>
    ): List<PartTuningRowState> {
        val pitchIssues = measureIssues.filter { issue ->
            (issue.type == IssueType.HARMONY_FLAT || issue.type == IssueType.HARMONY_SHARP) &&
                issue.deviationCents?.isFinite() == true &&
                issue.attributedParts.isNotEmpty()
        }

        return guide.parts.map { part ->
            val safeIdealCents = part.justIntonationOffsetCents.takeIf { it.isFinite() } ?: 0.0
            val idealNorm = normalizeCentsToBar(safeIdealCents)

            val matchedIssue = pitchIssues
                .filter { issue ->
                    issue.attributedParts.any { attributed ->
                        attributed.equals(part.partName, ignoreCase = true) ||
                            attributed.equals(part.partId, ignoreCase = true)
                    }
                }
                .maxWithOrNull(
                    compareBy<ClinicIssue> { if (it.severity == IssueSeverity.CRITICAL) 1 else 0 }
                        .thenBy { abs(it.deviationCents ?: 0.0) }
                )

            val observedCents = matchedIssue?.deviationCents?.takeIf { it.isFinite() }
            val observedNorm = observedCents?.let { normalizeCentsToBar(it) }
            val isObservedClamped = observedCents != null && abs(observedCents) > MAX_DISPLAY_CENTS
            val isDeviated = if (observedCents != null) {
                abs(observedCents - safeIdealCents) > JI_TOLERANCE_CENTS
            } else {
                false
            }

            PartTuningRowState(
                partId = part.partId,
                partName = part.partName,
                midiPitch = part.midiPitch,
                noteName = part.noteName,
                intervalLabelJa = part.intervalLabelJa,
                justIntonationOffsetCents = safeIdealCents,
                roleHintJa = part.roleHintJa,
                idealPositionNorm = idealNorm,
                observedDeviationCents = observedCents,
                observedPositionNorm = observedNorm,
                isDeviated = isDeviated,
                isObservedClamped = isObservedClamped,
                issueSeverity = matchedIssue?.severity
            )
        }
    }
}

/**
 * Standalone Swiss-styled a cappella Chord Voicing & Just Intonation Tuning Strip.
 * Displays the measure's detected chord symbol, actionable Japanese Just Intonation coaching tip,
 * and per-part `-50¢ .. 0¢ .. +50¢` tuning bars comparing ideal Just Intonation targets against
 * observed intonation deviations.
 */
@Composable
fun ChordTuningStrip(
    guide: MeasureChordGuide,
    measureIssues: List<ClinicIssue>,
    selectedPartIds: Set<String> = emptySet(),
    onTapPart: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val rows = remember(guide, measureIssues) {
        ChordTuningStripLogic.mapObservedDeviations(guide, measureIssues)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, SwissColors.Hairline)
            .background(SwissColors.White)
    ) {
        // Header strip: title + bold Swiss chord symbol badge
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.NeutralSurface)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                HarmonyBracketIcon(color = SwissColors.Ink, size = 12.dp)
                Text(
                    text = "純正律ボイシングガイド",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Root ${guide.rootNoteName}",
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = SwissColors.InkSecondary,
                    maxLines = 1
                )
                Box(
                    modifier = Modifier
                        .background(SwissColors.Ink)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = guide.chordSymbol,
                        style = MaterialTheme.typography.labelLarge.tabular().copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = SwissColors.White,
                        maxLines = 1
                    )
                }
            }
        }

        SwissHairlineDivider()

        // Actionable Japanese Just Intonation coaching tip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.White)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = "純正律",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = SwissColors.SwissRed,
                maxLines = 1
            )
            Text(
                text = guide.tuningTipJa,
                style = MaterialTheme.typography.bodySmall,
                color = SwissColors.Ink,
                modifier = Modifier.weight(1f)
            )
        }

        SwissHairlineDivider()

        // Bar legend header aligned 1:1 with the full-width tuning bar & observed column
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.NeutralSurface)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "-50",
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = SwissColors.InkMuted,
                    maxLines = 1,
                    softWrap = false
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    HollowDiamondLegendIcon(color = SwissColors.Ink, size = 8.dp)
                    Text(
                        text = "0",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = SwissColors.InkSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                    SolidDotLegendIcon(color = SwissColors.SwissRed, size = 6.dp)
                }
                Text(
                    text = "+50",
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = SwissColors.InkMuted,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Text(
                text = "実測",
                style = MaterialTheme.typography.labelSmall,
                color = SwissColors.InkMuted,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.width(46.dp)
            )
        }

        // Per-part Swiss table rows
        rows.forEach { row ->
            SwissHairlineDivider()
            PartTuningRow(
                row = row,
                isSelectedPart = row.partId in selectedPartIds,
                onClick = { onTapPart(row.partId) }
            )
        }
    }
}

@Composable
private fun PartTuningRow(
    row: PartTuningRowState,
    isSelectedPart: Boolean,
    onClick: () -> Unit
) {
    val rowBg = when {
        row.isDeviated || isSelectedPart -> SwissColors.SwissRedTint
        else -> SwissColors.White
    }
    val jiFormatted = ClinicFormatters.formatCents(row.justIntonationOffsetCents)
    val observedFormatted = row.observedDeviationCents?.let { ClinicFormatters.formatCents(it) } ?: "--"
    val observedColor = when {
        row.observedDeviationCents == null -> SwissColors.InkMuted
        row.isDeviated -> SwissColors.SwissRed
        else -> SwissColors.Ink
    }

    val accessibilityLabel = buildString {
        append("${row.partName} ${row.noteName} ${row.intervalLabelJa} 純正律目標 $jiFormatted")
        if (row.observedDeviationCents != null) {
            append(" 実測 $observedFormatted")
        }
        if (isSelectedPart) {
            append(" 再生パート選択中")
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 40.dp)
            .semantics { contentDescription = accessibilityLabel }
            .background(rowBg)
            .then(
                if (isSelectedPart) {
                    Modifier.drawBehind {
                        drawRect(
                            color = SwissColors.SwissRed,
                            topLeft = Offset.Zero,
                            size = Size(2.dp.toPx(), size.height)
                        )
                    }
                } else {
                    Modifier
                }
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Tier 1: Part + Note on left (noteName unweighted so never crushed), full interval chip + JI target on right
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = row.partName,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text(
                    text = row.noteName,
                    style = MaterialTheme.typography.labelMedium.tabular().copy(fontWeight = FontWeight.SemiBold),
                    color = SwissColors.InkSecondary,
                    maxLines = 1,
                    softWrap = false
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .border(1.dp, SwissColors.Hairline)
                        .background(SwissColors.NeutralSurface)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = row.intervalLabelJa,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = SwissColors.InkSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Text(
                    text = jiFormatted,
                    style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.SemiBold),
                    color = SwissColors.Ink,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        // Tier 2: Full-width -50¢..+50¢ tuning bar + aligned observed cent readout
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TuningBarCanvas(
                idealPositionNorm = row.idealPositionNorm,
                observedPositionNorm = row.observedPositionNorm,
                isDeviated = row.isDeviated,
                modifier = Modifier
                    .weight(1f)
                    .height(20.dp)
            )

            Text(
                text = observedFormatted,
                style = MaterialTheme.typography.labelSmall.tabular().copy(
                    fontWeight = if (row.isDeviated) FontWeight.Bold else FontWeight.Medium
                ),
                color = observedColor,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.width(46.dp)
            )
        }
    }
}

@Composable
private fun TuningBarCanvas(
    idealPositionNorm: Float,
    observedPositionNorm: Float?,
    isDeviated: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val padX = 5.dp.toPx()
        val usableWidth = (size.width - padX * 2f).coerceAtLeast(1f)
        val centerY = size.height * 0.5f

        fun normToX(norm: Float): Float {
            val safeNorm = if (!norm.isFinite()) 0.5f else norm
            return padX + safeNorm.coerceIn(0f, 1f) * usableWidth
        }

        val hairlineStroke = 1.dp.toPx()
        val centerX = normToX(0.5f)
        val idealX = normToX(idealPositionNorm)

        // Horizontal baseline track
        drawLine(
            color = SwissColors.Hairline,
            start = Offset(padX, centerY),
            end = Offset(padX + usableWidth, centerY),
            strokeWidth = hairlineStroke
        )

        // Minor ticks at -50¢, -25¢, +25¢, +50¢
        val minorTickHalf = 3.dp.toPx()
        for (tickNorm in listOf(0f, 0.25f, 0.75f, 1f)) {
            val tx = normToX(tickNorm)
            drawLine(
                color = SwissColors.Hairline,
                start = Offset(tx, centerY - minorTickHalf),
                end = Offset(tx, centerY + minorTickHalf),
                strokeWidth = hairlineStroke
            )
        }

        // Center 0¢ hairline tick (Equal Temperament reference axis)
        val centerTickHalf = 6.dp.toPx()
        drawLine(
            color = SwissColors.InkMuted,
            start = Offset(centerX, centerY - centerTickHalf),
            end = Offset(centerX, centerY + centerTickHalf),
            strokeWidth = 1.2.dp.toPx()
        )

        // Error connector between ideal Just Intonation marker and observed pitch marker
        if (observedPositionNorm != null) {
            val obsX = normToX(observedPositionNorm)
            val markerColor = if (isDeviated) SwissColors.SwissRed else SwissColors.Ink
            drawLine(
                color = markerColor,
                start = Offset(idealX, centerY),
                end = Offset(obsX, centerY),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Square
            )
        }

        // Ideal Just Intonation hollow diamond marker
        val diamondRadius = 4.2.dp.toPx()
        val diamondPath = Path().apply {
            moveTo(idealX, centerY - diamondRadius)
            lineTo(idealX + diamondRadius, centerY)
            lineTo(idealX, centerY + diamondRadius)
            lineTo(idealX - diamondRadius, centerY)
            close()
        }
        drawPath(path = diamondPath, color = SwissColors.White)
        drawPath(
            path = diamondPath,
            color = SwissColors.Ink,
            style = Stroke(
                width = 1.4.dp.toPx(),
                cap = StrokeCap.Square,
                join = StrokeJoin.Miter
            )
        )

        // Observed deviation marker
        if (observedPositionNorm != null) {
            val obsX = normToX(observedPositionNorm)
            val dotColor = if (isDeviated) SwissColors.SwissRed else SwissColors.Ink
            drawCircle(
                color = dotColor,
                radius = 3.6.dp.toPx(),
                center = Offset(obsX, centerY)
            )
        }
    }
}

@Composable
private fun HollowDiamondLegendIcon(color: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val cx = this.size.width * 0.5f
        val cy = this.size.height * 0.5f
        val r = this.size.minDimension * 0.40f
        val path = Path().apply {
            moveTo(cx, cy - r)
            lineTo(cx + r, cy)
            lineTo(cx, cy + r)
            lineTo(cx - r, cy)
            close()
        }
        drawPath(path = path, color = SwissColors.White)
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 1.2.dp.toPx(), join = StrokeJoin.Miter)
        )
    }
}

@Composable
private fun SolidDotLegendIcon(color: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        drawCircle(color = color, radius = this.size.minDimension * 0.42f)
    }
}
