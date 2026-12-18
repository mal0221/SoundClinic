package com.soundclinic.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.app.ui.theme.tabular
import kotlin.math.abs

/**
 * Maps a signed pitch deviation in cents onto a normalized gauge position in `-1f..+1f`,
 * where `-1f` represents `-100¢` (`-1.0半音`) and `+1f` represents `+100¢` (`+1.0半音`).
 * Non-finite inputs (`NaN`, `Infinity`) safely return `0f`.
 */
fun computePitchGaugeNormalizedPosition(cents: Double): Float {
    if (!cents.isFinite()) return 0f
    return (cents / 100.0).coerceIn(-1.0, 1.0).toFloat()
}

/**
 * Pure helper computing the human-readable headline displayed above [PitchDeviationGauge].
 */
fun pitchGaugeHeadlineJa(
    deviationCents: Double?,
    isMixedHighLow: Boolean = false
): String = when {
    isMixedHighLow -> "高低が混在（高い声と低い声がぶつかっています）"
    deviationCents == null || !deviationCents.isFinite() -> "音程データなし"
    else -> ClinicFormatters.formatPitchHumanJa(deviationCents, isMixedHighLow = false)
}

/**
 * Swiss International Typographic Style horizontal pitch deviation gauge.
 *
 * Translates raw cent offsets into intuitive semitone language (`半音約0.3個分 ↓`) paired
 * with a `28.dp` architectural vector scale (`-1.0半音` — `ぴったり` — `+1.0半音`) and
 * dual outward Swiss Red arrows when high and low voices clash simultaneously.
 */
@Composable
fun PitchDeviationGauge(
    deviationCents: Double?,
    isMixedHighLow: Boolean = false,
    modifier: Modifier = Modifier
) {
    val finiteCents = deviationCents?.takeIf { it.isFinite() }
    val isAccent = isMixedHighLow || (finiteCents != null && abs(finiteCents) >= 20.0)
    val headline = pitchGaugeHeadlineJa(finiteCents, isMixedHighLow)
    val secondaryMetric = finiteCents?.let { "(${ClinicFormatters.formatCents(it)})" }
    val normalizedPos = finiteCents?.let(::computePitchGaugeNormalizedPosition) ?: 0f

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(SwissColors.NeutralSurface)
            .border(1.dp, SwissColors.Hairline)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        // Top row: human-readable headline + muted secondary raw cents metric
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = headline,
                style = MaterialTheme.typography.titleSmall.tabular().copy(
                    fontWeight = FontWeight.Bold
                ),
                color = if (isAccent) SwissColors.SwissRed else SwissColors.Ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (secondaryMetric != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = secondaryMetric,
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = SwissColors.InkMuted,
                    maxLines = 1
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 28.dp Swiss architectural horizontal vector gauge (-1.0半音 .. 0 .. +1.0半音)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .background(SwissColors.White)
                .border(1.dp, SwissColors.Hairline)
        ) {
            val padX = 12.dp.toPx()
            val trackLeft = padX
            val trackRight = (size.width - padX).coerceAtLeast(trackLeft + 1f)
            val centerX = (trackLeft + trackRight) * 0.5f
            val halfSpan = ((trackRight - trackLeft) * 0.5f).coerceAtLeast(1f)
            val midY = size.height * 0.5f
            val hairline = 1.dp.toPx()

            // Horizontal track baseline
            drawLine(
                color = SwissColors.Hairline,
                start = Offset(trackLeft, midY),
                end = Offset(trackRight, midY),
                strokeWidth = hairline
            )

            // Scale ticks at -1.0, -0.5, 0, +0.5, +1.0 semitones
            val tickPositions = floatArrayOf(-1.0f, -0.5f, 0.0f, 0.5f, 1.0f)
            for (pos in tickPositions) {
                val tx = centerX + pos * halfSpan
                val isCenter = pos == 0.0f
                val halfTickH = if (isCenter) size.height * 0.36f else size.height * 0.22f
                drawLine(
                    color = if (isCenter) SwissColors.Ink else SwissColors.Hairline,
                    start = Offset(tx, midY - halfTickH),
                    end = Offset(tx, midY + halfTickH),
                    strokeWidth = if (isCenter) 1.5.dp.toPx() else hairline
                )
            }

            val barHalfHeight = 3.dp.toPx()

            if (isMixedHighLow) {
                // Dual Swiss Red outward bars + crisp arrowheads communicating high+low clash
                val spreadRatio = if (finiteCents != null) {
                    (abs(finiteCents) / 100.0).coerceIn(0.32, 0.78).toFloat()
                } else {
                    0.55f
                }
                val leftTipX = centerX - spreadRatio * halfSpan
                val rightTipX = centerX + spreadRatio * halfSpan
                val arrowSize = 5.dp.toPx()
                val arrowStroke = 1.6.dp.toPx()

                drawRect(
                    color = SwissColors.SwissRed,
                    topLeft = Offset(leftTipX, midY - barHalfHeight),
                    size = Size((rightTipX - leftTipX).coerceAtLeast(1f), barHalfHeight * 2f)
                )

                // Left outward arrowhead
                val leftHead = Path().apply {
                    moveTo(leftTipX + arrowSize, midY - arrowSize * 0.85f)
                    lineTo(leftTipX - 1.dp.toPx(), midY)
                    lineTo(leftTipX + arrowSize, midY + arrowSize * 0.85f)
                }
                drawPath(
                    path = leftHead,
                    color = SwissColors.SwissRed,
                    style = Stroke(width = arrowStroke, cap = StrokeCap.Square, join = StrokeJoin.Miter)
                )

                // Right outward arrowhead
                val rightHead = Path().apply {
                    moveTo(rightTipX - arrowSize, midY - arrowSize * 0.85f)
                    lineTo(rightTipX + 1.dp.toPx(), midY)
                    lineTo(rightTipX - arrowSize, midY + arrowSize * 0.85f)
                }
                drawPath(
                    path = rightHead,
                    color = SwissColors.SwissRed,
                    style = Stroke(width = arrowStroke, cap = StrokeCap.Square, join = StrokeJoin.Miter)
                )

                // Center divider on top so center zero-mark remains legible
                drawLine(
                    color = SwissColors.White,
                    start = Offset(centerX, midY - barHalfHeight - 1.dp.toPx()),
                    end = Offset(centerX, midY + barHalfHeight + 1.dp.toPx()),
                    strokeWidth = 1.5.dp.toPx()
                )
            } else if (finiteCents != null) {
                val tipX = centerX + normalizedPos * halfSpan
                val barColor = if (isAccent) SwissColors.SwissRed else SwissColors.Ink
                val barStartX = minOf(centerX, tipX)
                val barWidth = abs(tipX - centerX)

                if (barWidth >= 1f) {
                    drawRect(
                        color = barColor,
                        topLeft = Offset(barStartX, midY - barHalfHeight),
                        size = Size(barWidth, barHalfHeight * 2f)
                    )
                }

                // Crisp solid marker dot at tip
                drawCircle(
                    color = barColor,
                    radius = 4.5.dp.toPx(),
                    center = Offset(tipX, midY)
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // Scale footer labels
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "低い ↓ (-1.0半音)",
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = SwissColors.InkSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Start,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "ぴったり",
                style = MaterialTheme.typography.labelSmall.tabular().copy(
                    fontWeight = FontWeight.SemiBold
                ),
                color = SwissColors.Ink,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = "(+1.0半音) 高い ↑",
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = SwissColors.InkSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
