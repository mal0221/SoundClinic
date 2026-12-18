package com.soundclinic.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueSeverity

/**
 * Aggregated issue counts for a contiguous measure range `[startMeasure..endMeasure]`
 * displayed as a single vertical density tick on [SongMinimapScrubber].
 */
data class MinimapBucket(
    val startMeasure: Int,
    val endMeasure: Int,
    val criticalCount: Int,
    val warningCount: Int
)

/**
 * Pure deterministic geometry and bucketing logic for [SongMinimapScrubber].
 * Free of Android framework types so it is directly JVM unit-testable.
 */
object SongMinimapGeometry {

    const val DEFAULT_MAX_BUCKETS: Int = 96

    /**
     * Partitions measures `1..totalMeasures` into at most [maxBuckets] contiguous buckets
     * and counts [IssueSeverity.CRITICAL] and [IssueSeverity.WARNING] issues inside each bucket.
     */
    fun buildBuckets(
        totalMeasures: Int,
        issues: List<ClinicIssue>,
        maxBuckets: Int = DEFAULT_MAX_BUCKETS
    ): List<MinimapBucket> {
        if (totalMeasures <= 0 || maxBuckets <= 0) return emptyList()

        val criticalPerMeasure = IntArray(totalMeasures + 1)
        val warningPerMeasure = IntArray(totalMeasures + 1)
        for (issue in issues) {
            val m = issue.measureNumber
            if (m in 1..totalMeasures) {
                when (issue.severity) {
                    IssueSeverity.CRITICAL -> criticalPerMeasure[m]++
                    IssueSeverity.WARNING -> warningPerMeasure[m]++
                }
            }
        }

        val bucketCount = minOf(totalMeasures, maxBuckets)
        val buckets = ArrayList<MinimapBucket>(bucketCount)
        for (i in 0 until bucketCount) {
            val startMeasure = ((i.toLong() * totalMeasures) / bucketCount).toInt() + 1
            val endMeasure = (((i + 1).toLong() * totalMeasures) / bucketCount).toInt()
                .coerceAtLeast(startMeasure)
                .coerceAtMost(totalMeasures)

            var critical = 0
            var warning = 0
            for (m in startMeasure..endMeasure) {
                critical += criticalPerMeasure[m]
                warning += warningPerMeasure[m]
            }
            buckets.add(
                MinimapBucket(
                    startMeasure = startMeasure,
                    endMeasure = endMeasure,
                    criticalCount = critical,
                    warningCount = warning
                )
            )
        }
        return buckets
    }

    /**
     * Converts a horizontal tap/drag coordinate [tapX] inside a minimap of width [widthPx]
     * into a 1-based measure number in `1..totalMeasures`.
     * Returns `null` when [totalMeasures] <= 0 or [widthPx] / [tapX] are invalid.
     */
    fun tapXToMeasure(
        tapX: Float,
        widthPx: Float,
        totalMeasures: Int
    ): Int? {
        if (totalMeasures <= 0) return null
        if (!widthPx.isFinite() || widthPx <= 0f) return null
        if (!tapX.isFinite()) return null
        if (totalMeasures == 1) return 1

        val fraction = (tapX / widthPx).coerceIn(0f, 1f)
        val zeroBased = (fraction * totalMeasures).toInt().coerceIn(0, totalMeasures - 1)
        return zeroBased + 1
    }

    /**
     * Maps a 1-based [measureNumber] to the center normalized X fraction `[0f, 1f]` of its slot.
     */
    fun measureToFraction(measureNumber: Int, totalMeasures: Int): Float {
        if (totalMeasures <= 1) return 0.5f
        val clamped = measureNumber.coerceIn(1, totalMeasures)
        return ((clamped - 0.5f) / totalMeasures.toFloat()).coerceIn(0f, 1f)
    }
}

/**
 * Crisp 36dp Swiss Global Song Issue-Density Minimap Scrubber.
 * Visualizes issue density (Swiss Red = CRITICAL, Ink = WARNING), rehearsal sections,
 * active A-B loop span, selected measure, and live playback playhead across the entire song.
 * Tap or horizontally drag anywhere to jump instantaneously to any measure.
 */
@Composable
fun SongMinimapScrubber(
    totalMeasures: Int,
    issues: List<ClinicIssue>,
    selectedMeasureNumber: Int?,
    currentPlayingMeasure: Int? = null,
    loopStartMeasure: Int? = null,
    loopEndMeasure: Int? = null,
    rehearsalSections: List<RehearsalSectionTarget> = emptyList(),
    onSelectMeasure: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (totalMeasures < 2) return

    val buckets = remember(totalMeasures, issues) {
        SongMinimapGeometry.buildBuckets(totalMeasures = totalMeasures, issues = issues)
    }
    val maxBucketTotal = remember(buckets) {
        buckets.maxOfOrNull { it.criticalCount + it.warningCount }?.coerceAtLeast(1) ?: 1
    }
    val latestOnSelectMeasure by rememberUpdatedState(onSelectMeasure)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(SwissColors.White)
            .semantics { contentDescription = "全体ミニマップ（全${totalMeasures}小節）" }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .padding(horizontal = 12.dp)
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(totalMeasures) {
                        detectTapGestures { offset ->
                            SongMinimapGeometry.tapXToMeasure(
                                tapX = offset.x,
                                widthPx = size.width.toFloat(),
                                totalMeasures = totalMeasures
                            )?.let { latestOnSelectMeasure(it) }
                        }
                    }
                    .pointerInput(totalMeasures) {
                        var lastMeasure: Int? = null
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                val measure = SongMinimapGeometry.tapXToMeasure(
                                    tapX = offset.x,
                                    widthPx = size.width.toFloat(),
                                    totalMeasures = totalMeasures
                                )
                                lastMeasure = measure
                                measure?.let { latestOnSelectMeasure(it) }
                            },
                            onDragEnd = { lastMeasure = null },
                            onDragCancel = { lastMeasure = null },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                val measure = SongMinimapGeometry.tapXToMeasure(
                                    tapX = change.position.x,
                                    widthPx = size.width.toFloat(),
                                    totalMeasures = totalMeasures
                                )
                                if (measure != null && measure != lastMeasure) {
                                    lastMeasure = measure
                                    latestOnSelectMeasure(measure)
                                }
                            }
                        )
                    }
            ) {
                if (size.width <= 0f || size.height <= 0f) return@Canvas

                val widthPx = size.width
                val heightPx = size.height
                val topInset = 5.dp.toPx()
                val baselineY = heightPx - 5.dp.toPx()
                val maxTickHeight = (baselineY - topInset).coerceAtLeast(4.dp.toPx())
                val hairlinePx = 1.dp.toPx()

                // 1. Subtle active A-B loop span highlight
                if (loopStartMeasure != null && loopEndMeasure != null) {
                    val startM = minOf(loopStartMeasure, loopEndMeasure).coerceIn(1, totalMeasures)
                    val endM = maxOf(loopStartMeasure, loopEndMeasure).coerceIn(1, totalMeasures)
                    val leftX = ((startM - 1).toFloat() / totalMeasures.toFloat()) * widthPx
                    val rightX = (endM.toFloat() / totalMeasures.toFloat()) * widthPx
                    val spanWidth = (rightX - leftX).coerceAtLeast(2.dp.toPx())
                    drawRect(
                        color = SwissColors.SwissRedTint,
                        topLeft = Offset(leftX, 0f),
                        size = Size(spanWidth, heightPx)
                    )
                    drawLine(
                        color = SwissColors.SwissRed,
                        start = Offset(leftX, 0.75.dp.toPx()),
                        end = Offset(leftX + spanWidth, 0.75.dp.toPx()),
                        strokeWidth = 1.5.dp.toPx(),
                        cap = StrokeCap.Square
                    )
                }

                // 2. Rehearsal section vertical hairlines
                val notchHeight = 3.dp.toPx()
                for (section in rehearsalSections) {
                    if (section.measureNumber in 1..totalMeasures) {
                        val sx = ((section.measureNumber - 1).toFloat() / totalMeasures.toFloat()) * widthPx
                        drawLine(
                            color = SwissColors.Hairline,
                            start = Offset(sx, topInset),
                            end = Offset(sx, baselineY),
                            strokeWidth = hairlinePx
                        )
                        drawLine(
                            color = SwissColors.InkMuted,
                            start = Offset(sx, 1.dp.toPx()),
                            end = Offset(sx, 1.dp.toPx() + notchHeight),
                            strokeWidth = hairlinePx
                        )
                    }
                }

                // 3. Horizontal baseline (#D8D8DE)
                drawLine(
                    color = SwissColors.Hairline,
                    start = Offset(0f, baselineY),
                    end = Offset(widthPx, baselineY),
                    strokeWidth = hairlinePx
                )

                // 4. Per-bucket issue density ticks (Swiss Red = CRITICAL, Ink = WARNING)
                val minTickWidth = 1.5.dp.toPx()
                val maxTickWidth = 4.dp.toPx()
                val bucketGap = 0.75.dp.toPx()
                for (bucket in buckets) {
                    val total = bucket.criticalCount + bucket.warningCount
                    if (total <= 0) continue

                    val startX = ((bucket.startMeasure - 1).toFloat() / totalMeasures.toFloat()) * widthPx
                    val endX = (bucket.endMeasure.toFloat() / totalMeasures.toFloat()) * widthPx
                    val centerX = (startX + endX) * 0.5f
                    val tickWidth = (endX - startX - bucketGap).coerceIn(minTickWidth, maxTickWidth)

                    val densityRatio = (total.toFloat() / maxBucketTotal.toFloat()).coerceIn(0.24f, 1f)
                    val totalHeight = maxTickHeight * densityRatio
                    val criticalFraction = bucket.criticalCount.toFloat() / total.toFloat()
                    val criticalHeight = totalHeight * criticalFraction
                    val warningHeight = totalHeight - criticalHeight

                    var cursorY = baselineY
                    if (warningHeight > 0.5f) {
                        drawLine(
                            color = SwissColors.Ink,
                            start = Offset(centerX, cursorY),
                            end = Offset(centerX, cursorY - warningHeight),
                            strokeWidth = tickWidth,
                            cap = StrokeCap.Butt
                        )
                        cursorY -= warningHeight
                    }
                    if (criticalHeight > 0.5f) {
                        drawLine(
                            color = SwissColors.SwissRed,
                            start = Offset(centerX, cursorY),
                            end = Offset(centerX, cursorY - criticalHeight),
                            strokeWidth = tickWidth,
                            cap = StrokeCap.Butt
                        )
                    }
                }

                // 5. Bold tick for selected measure
                if (selectedMeasureNumber != null && selectedMeasureNumber in 1..totalMeasures) {
                    val selX = SongMinimapGeometry.measureToFraction(selectedMeasureNumber, totalMeasures) * widthPx
                    drawLine(
                        color = SwissColors.Ink,
                        start = Offset(selX, 1.dp.toPx()),
                        end = Offset(selX, heightPx - 1.dp.toPx()),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Square
                    )
                    val capHalf = 3.5.dp.toPx()
                    val capPath = Path().apply {
                        moveTo(selX - capHalf, 0f)
                        lineTo(selX + capHalf, 0f)
                        lineTo(selX, 4.dp.toPx())
                        close()
                    }
                    drawPath(path = capPath, color = SwissColors.Ink)
                }

                // 6. Live playback playhead tick
                if (currentPlayingMeasure != null && currentPlayingMeasure in 1..totalMeasures) {
                    val playX = SongMinimapGeometry.measureToFraction(currentPlayingMeasure, totalMeasures) * widthPx
                    drawLine(
                        color = SwissColors.SwissRed,
                        start = Offset(playX, 2.dp.toPx()),
                        end = Offset(playX, heightPx - 1.dp.toPx()),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Square
                    )
                    drawCircle(
                        color = SwissColors.SwissRed,
                        radius = 2.8.dp.toPx(),
                        center = Offset(playX, 3.dp.toPx())
                    )
                }
            }
        }
        SwissHairlineDivider()
    }
}
