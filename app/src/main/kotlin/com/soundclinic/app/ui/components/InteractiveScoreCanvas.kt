package com.soundclinic.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.state.PlaybackUiState
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.app.ui.theme.tabular
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueCategory
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.NoteEvent
import com.soundclinic.model.ScoreDocument
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Signature Swiss-style interactive vector sheet music canvas.
 *
 * Renders multi-part 5-line staves, pitch-accurate noteheads, ledger lines, duration bars,
 * lyrics, rehearsal marks, time signature changes, and diagnostic overlays directly from
 * [ScoreDocument] + filtered [issues]. Features a 1px Swiss Red vertical playhead and
 * proofreader loupe callout locked to the selected measure or issue.
 */
@Composable
fun InteractiveScoreCanvas(
    score: ScoreDocument,
    issues: List<ClinicIssue>,
    selectedMeasureNumber: Int?,
    selectedIssueId: String?,
    playback: PlaybackUiState,
    onSelectMeasure: (Int) -> Unit,
    onSelectIssue: (ClinicIssue) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    var zoom by remember { mutableFloatStateOf(1.0f) }
    var viewportWidthPx by remember { mutableStateOf(0) }
    val horizontalScroll = rememberScrollState()
    val verticalScroll = rememberScrollState()

    val layout = remember(score, zoom, density) {
        with(density) {
            ScoreCanvasGeometry.computeLayout(
                score = score,
                zoom = zoom,
                baseBeatWidthPx = 46.dp.toPx(),
                headerHeightPx = 66.dp.toPx(),
                staffLineSpacingPx = 8.5.dp.toPx(),
                staffGapPx = 42.dp.toPx(),
                leftPaddingPx = 14.dp.toPx(),
                rightPaddingPx = 44.dp.toPx(),
                bottomPaddingPx = 32.dp.toPx()
            )
        }
    }

    val measuresByNumber = remember(score) { score.measures.associateBy { it.number } }
    val notesByMeasure = remember(score) { score.notes.groupBy { it.measureNumber } }
    val issuesByMeasure = remember(issues) { issues.groupBy { it.measureNumber } }
    val topRailTags = remember(issues) { ScoreCanvasGeometry.buildTopRailTags(issues) }
    val selectedIssue = remember(issues, selectedIssueId) {
        issues.firstOrNull { it.id == selectedIssueId }
    }
    val rehearsalSections = remember(score) {
        ScoreCanvasGeometry.extractRehearsalSections(score)
    }
    val activeSectionMeasure = remember(rehearsalSections, selectedMeasureNumber) {
        ScoreCanvasGeometry.activeRehearsalSectionMeasure(rehearsalSections, selectedMeasureNumber)
    }
    var sectionJumpNonce by remember { mutableIntStateOf(0) }
    var sectionJumpMeasure by remember { mutableStateOf<Int?>(null) }
    val scrollScope = rememberCoroutineScope()
    var lastAutoScrollTarget by remember { mutableStateOf<Int?>(null) }

    // Smoothly bring newly selected measure or explicit section jump into view
    LaunchedEffect(selectedMeasureNumber, sectionJumpNonce, zoom) {
        val pendingJump = sectionJumpMeasure.also { sectionJumpMeasure = null }
        val explicitTarget = if (sectionJumpNonce > 0) pendingJump else null
        val targetMeasure = explicitTarget ?: selectedMeasureNumber ?: return@LaunchedEffect
        val targetX = ScoreCanvasGeometry.measureX(layout, targetMeasure, 0.0) ?: return@LaunchedEffect
        if (viewportWidthPx > 0) {
            val isExplicitJump = explicitTarget != null
            val leadMargin = if (isExplicitJump) viewportWidthPx * 0.08f else viewportWidthPx * 0.25f
            val desiredScroll = (targetX - leadMargin)
                .roundToInt()
                .coerceIn(0, horizontalScroll.maxValue)
            if (isExplicitJump || abs(horizontalScroll.value - desiredScroll) > viewportWidthPx * 0.15f) {
                horizontalScroll.animateScrollTo(desiredScroll)
            }
        }
    }

    // Smoothly auto-follow active playhead when it approaches the right edge or wraps to loop start
    val activePlayheadSec = playback.currentScorePlayheadSec ?: playback.currentSec
    LaunchedEffect(playback.isPlaying, activePlayheadSec) {
        if (!playback.isPlaying) {
            lastAutoScrollTarget = null
            return@LaunchedEffect
        }
        if (viewportWidthPx <= 0) return@LaunchedEffect
        val playX = ScoreCanvasGeometry.playheadX(layout, activePlayheadSec) ?: return@LaunchedEffect
        val leftVisible = horizontalScroll.value.toFloat()
        val rightVisible = leftVisible + viewportWidthPx
        val rightEdgeMargin = maxOf(80f, viewportWidthPx * 0.22f)
        val needsFollow = playX < leftVisible + 32f || playX > rightVisible - rightEdgeMargin
        if (needsFollow) {
            val desired = (playX - viewportWidthPx * 0.18f)
                .roundToInt()
                .coerceIn(0, horizontalScroll.maxValue)
            val prevTarget = lastAutoScrollTarget
            if (abs(desired - horizontalScroll.value) > 12 &&
                (prevTarget == null || abs(desired - prevTarget) > 36)
            ) {
                lastAutoScrollTarget = desired
                scrollScope.launch {
                    horizontalScroll.animateScrollTo(desired)
                }
            }
        } else {
            lastAutoScrollTarget = null
        }
    }

    val canvasWidthDp = with(density) { layout.totalWidth.toDp() }
    val canvasHeightDp = with(density) { layout.totalHeight.toDp() }
    val partRailWidth = 64.dp

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(SwissColors.White)
    ) {
        RehearsalSectionJumpBar(
            sections = rehearsalSections,
            activeSectionMeasure = activeSectionMeasure,
            onSelectSection = { section ->
                sectionJumpMeasure = section.measureNumber
                sectionJumpNonce++
                onSelectMeasure(section.measureNumber)
            }
        )

        // Compact Swiss zoom & legend control bar
        ScoreCanvasToolbar(
            zoom = zoom,
            measureCount = score.measures.size,
            issueCount = issues.size,
            onZoomChange = { next -> zoom = next.coerceIn(0.75f, 2.0f) }
        )
        SwissHairlineDivider()

        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            // Fixed left part-abbreviation rail synced vertically with the score staves
            Box(
                modifier = Modifier
                    .width(partRailWidth)
                    .fillMaxHeight()
                    .background(SwissColors.NeutralSurface)
                    .verticalScroll(verticalScroll)
            ) {
                Box(
                    modifier = Modifier
                        .width(partRailWidth)
                        .height(canvasHeightDp)
                ) {
                    layout.staffBands.forEach { band ->
                        val topDp = with(density) { band.topY.toDp() }
                        val heightDp = with(density) { (band.lineSpacing * 4f + 22f).toDp() }
                        Column(
                            modifier = Modifier
                                .padding(top = topDp)
                                .height(heightDp)
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = band.shortName,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = SwissColors.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = clefDisplayLabel(band.clef, band.octaveShift),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = SwissColors.InkMuted,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // 1dp vertical hairline separating fixed rail and scrollable canvas
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(SwissColors.Hairline)
            )

            // Horizontally and vertically scrollable vector score canvas
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .onSizeChanged { viewportWidthPx = it.width }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, gestureZoom, _ ->
                            if (abs(gestureZoom - 1f) > 0.01f) {
                                zoom = (zoom * gestureZoom).coerceIn(0.75f, 2.0f)
                            }
                        }
                    }
                    .horizontalScroll(horizontalScroll)
                    .verticalScroll(verticalScroll)
            ) {
                Canvas(
                    modifier = Modifier
                        .width(canvasWidthDp)
                        .height(canvasHeightDp)
                        .background(SwissColors.White)
                        .pointerInput(layout, issues) {
                            detectTapGestures { offset ->
                                val hitIssue = ScoreCanvasGeometry.hitTestIssue(
                                    layout = layout,
                                    issues = issues,
                                    x = offset.x,
                                    y = offset.y,
                                    hitRadiusPx = 28.dp.toPx()
                                )
                                if (hitIssue != null) {
                                    onSelectIssue(hitIssue)
                                } else {
                                    val measure = ScoreCanvasGeometry.hitTestMeasure(layout, offset.x)
                                    if (measure != null) {
                                        onSelectMeasure(measure)
                                    }
                                }
                            }
                        }
                ) {
                    val visLeft = (horizontalScroll.value - 180f).coerceAtLeast(0f)
                    val visRight = horizontalScroll.value + (if (viewportWidthPx > 0) viewportWidthPx else size.width.toInt()) + 220f

                    drawScoreContent(
                        layout = layout,
                        measuresByNumber = measuresByNumber,
                        notesByMeasure = notesByMeasure,
                        issuesByMeasure = issuesByMeasure,
                        topRailTags = topRailTags,
                        selectedMeasureNumber = selectedMeasureNumber,
                        selectedIssue = selectedIssue,
                        playback = playback,
                        visibleLeftPx = visLeft,
                        visibleRightPx = visRight,
                        textMeasurer = textMeasurer
                    )
                }
            }
        }
    }
}

@Composable
private fun ScoreCanvasToolbar(
    zoom: Float,
    measureCount: Int,
    issueCount: Int,
    onZoomChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SwissColors.NeutralSurface)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "${measureCount}小節",
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = SwissColors.Ink
            )
            Text(
                text = "指摘 ${issueCount}件",
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = if (issueCount > 0) SwissColors.SwissRed else SwissColors.InkSecondary
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .border(1.dp, SwissColors.Hairline)
                    .background(SwissColors.White)
                    .clickable { onZoomChange(zoom - 0.25f) }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                MinusIcon(color = SwissColors.Ink, size = 11.dp)
            }
            Text(
                text = "${(zoom * 100f).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = SwissColors.Ink,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
            Box(
                modifier = Modifier
                    .border(1.dp, SwissColors.Hairline)
                    .background(SwissColors.White)
                    .clickable { onZoomChange(zoom + 0.25f) }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                PlusIcon(color = SwissColors.Ink, size = 11.dp)
            }
        }
    }
}

private fun DrawScope.drawScoreContent(
    layout: ScoreCanvasLayout,
    measuresByNumber: Map<Int, MeasureInfo>,
    notesByMeasure: Map<Int, List<NoteEvent>>,
    issuesByMeasure: Map<Int, List<ClinicIssue>>,
    topRailTags: Map<Int, MeasureTopRailTag>,
    selectedMeasureNumber: Int?,
    selectedIssue: ClinicIssue?,
    playback: PlaybackUiState,
    visibleLeftPx: Float,
    visibleRightPx: Float,
    textMeasurer: TextMeasurer
) {
    val headerBottomY = layout.headerHeight
    val stavesBottomY = layout.staffBands.lastOrNull()?.bottomLineY ?: (headerBottomY + 80f)
    val strokeHairline = 1.dp.toPx()

    // 1. Header separator rule
    drawLine(
        color = SwissColors.Hairline,
        start = Offset(visibleLeftPx, headerBottomY),
        end = Offset(visibleRightPx.coerceAtMost(size.width), headerBottomY),
        strokeWidth = strokeHairline
    )

    // 1.5 Active A–B loop span subtle shading + crisp top hairline bracket `[m.A — m.B]`
    val loopLo = playback.loopStartMeasure
    val loopHi = playback.loopEndMeasure
    if (loopLo != null && loopHi != null) {
        val normLo = minOf(loopLo, loopHi)
        val normHi = maxOf(loopLo, loopHi)
        val startSpan = layout.spanForMeasure(normLo)
        val endSpan = layout.spanForMeasure(normHi)
        if (startSpan != null && endSpan != null &&
            endSpan.endX >= visibleLeftPx && startSpan.startX <= visibleRightPx
        ) {
            val shadeLeft = startSpan.startX.coerceAtLeast(visibleLeftPx)
            val shadeRight = endSpan.endX.coerceAtMost(visibleRightPx)
            if (shadeRight > shadeLeft) {
                drawRect(
                    color = SwissColors.Ink.copy(alpha = 0.045f),
                    topLeft = Offset(shadeLeft, headerBottomY),
                    size = Size(shadeRight - shadeLeft, stavesBottomY - headerBottomY + 18.dp.toPx())
                )
            }

            val bracketColor = if (playback.isPlaying) SwissColors.SwissRed else SwissColors.Ink
            val bracketY = 1.5.dp.toPx()
            val tickHeight = 6.dp.toPx()
            val lineLeft = startSpan.startX.coerceAtLeast(visibleLeftPx)
            val lineRight = endSpan.endX.coerceAtMost(visibleRightPx)
            if (lineRight > lineLeft) {
                drawLine(
                    color = bracketColor,
                    start = Offset(lineLeft, bracketY),
                    end = Offset(lineRight, bracketY),
                    strokeWidth = 1.5.dp.toPx()
                )
            }
            if (startSpan.startX in visibleLeftPx..visibleRightPx) {
                drawLine(
                    color = bracketColor,
                    start = Offset(startSpan.startX, bracketY),
                    end = Offset(startSpan.startX, bracketY + tickHeight),
                    strokeWidth = 1.5.dp.toPx()
                )
            }
            if (endSpan.endX in visibleLeftPx..visibleRightPx) {
                drawLine(
                    color = bracketColor,
                    start = Offset(endSpan.endX, bracketY),
                    end = Offset(endSpan.endX, bracketY + tickHeight),
                    strokeWidth = 1.5.dp.toPx()
                )
            }

            val bracketLabel = "[${ClinicFormatters.formatMeasureIndex(normLo)} — ${ClinicFormatters.formatMeasureIndex(normHi)}]"
            val bracketTextStyle = TextStyle(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Bold,
                fontSize = 8.5.sp,
                color = SwissColors.White,
                fontFeatureSettings = "tnum"
            )
            val measuredBracket = textMeasurer.measure(bracketLabel, bracketTextStyle)
            val bPadX = 4.dp.toPx()
            val bPadY = 1.dp.toPx()
            val bW = measuredBracket.size.width + bPadX * 2
            val bH = measuredBracket.size.height + bPadY * 2
            if (endSpan.endX - startSpan.startX >= bW + 4.dp.toPx()) {
                val maxLabelX = (endSpan.endX - bW - 2.dp.toPx()).coerceAtLeast(startSpan.startX + 2.dp.toPx())
                val labelX = (startSpan.startX + 2.dp.toPx())
                    .coerceAtLeast(visibleLeftPx + 4.dp.toPx())
                    .coerceAtMost(maxLabelX)
                drawRect(
                    color = bracketColor,
                    topLeft = Offset(labelX, bracketY),
                    size = Size(bW, bH)
                )
                drawText(
                    textLayoutResult = measuredBracket,
                    topLeft = Offset(labelX + bPadX, bracketY + bPadY)
                )
            }
        }
    }

    // 2. Visible measure spans: selection tint, issue overlays, barlines, numbers, rehearsal & meter
    val visibleSpans = layout.measureSpans.filter { span ->
        span.endX >= visibleLeftPx && span.startX <= visibleRightPx
    }

    var previousTimeSig: String? = null
    // Find time signature right before first visible span so we only draw meter changes
    val firstVisibleIndex = visibleSpans.firstOrNull()?.let { firstSpan ->
        layout.measureSpans.indexOfFirst { it.measureNumber == firstSpan.measureNumber }
    } ?: -1
    if (firstVisibleIndex > 0) {
        val prevMeasure = measuresByNumber[layout.measureSpans[firstVisibleIndex - 1].measureNumber]
        if (prevMeasure != null) {
            previousTimeSig = "${prevMeasure.timeSignature.numerator}/${prevMeasure.timeSignature.denominator}"
        }
    }

    val measureNumStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        color = SwissColors.InkSecondary,
        fontFeatureSettings = "tnum"
    )
    val rehearsalStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 10.sp,
        color = SwissColors.White
    )
    val meterStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 10.sp,
        color = SwissColors.Ink,
        fontFeatureSettings = "tnum"
    )
    val lyricStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 9.5.sp,
        color = SwissColors.InkSecondary
    )
    val accidentalStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 9.sp,
        color = SwissColors.Ink
    )

    for (span in visibleSpans) {
        val measureInfo = measuresByNumber[span.measureNumber]
        val isSelected = span.measureNumber == selectedMeasureNumber
        val measureIssues = issuesByMeasure[span.measureNumber].orEmpty()

        // Subtle neutral highlight on selected measure column
        if (isSelected) {
            drawRect(
                color = SwissColors.NeutralSurface,
                topLeft = Offset(span.startX, headerBottomY),
                size = Size(span.width, stavesBottomY - headerBottomY + 18.dp.toPx())
            )
        }

        // Issue background overlay strips inside measure (part-targeted or ensemble-wide)
        for (issue in measureIssues) {
            drawIssueOverlayColumn(
                layout = layout,
                span = span,
                issue = issue,
                stavesBottomY = stavesBottomY
            )
        }

        // Single consolidated top-rail issue badge per measure in dedicated Row 2 (never collides)
        topRailTags[span.measureNumber]?.let { tag ->
            drawConsolidatedMeasureTag(
                span = span,
                tag = tag,
                headerBottomY = headerBottomY,
                textMeasurer = textMeasurer
            )
        }

        // Vertical barline at measure start
        drawLine(
            color = if (isSelected) SwissColors.Ink else SwissColors.Hairline,
            start = Offset(span.startX, headerBottomY),
            end = Offset(span.startX, stavesBottomY),
            strokeWidth = if (isSelected) 1.5.dp.toPx() else strokeHairline
        )

        // Final double barline on last measure
        if (span.measureNumber == layout.measureSpans.lastOrNull()?.measureNumber) {
            drawLine(
                color = SwissColors.Ink,
                start = Offset(span.endX - 3.dp.toPx(), headerBottomY),
                end = Offset(span.endX - 3.dp.toPx(), stavesBottomY),
                strokeWidth = strokeHairline
            )
            drawLine(
                color = SwissColors.Ink,
                start = Offset(span.endX, headerBottomY),
                end = Offset(span.endX, stavesBottomY),
                strokeWidth = 2.5.dp.toPx()
            )
        }

        // Row 3: Measure number (m.001) right above header bottom hairline
        val numText = ClinicFormatters.formatMeasureIndex(span.measureNumber)
        val numLayout = textMeasurer.measure(numText, measureNumStyle)
        drawText(
            textLayoutResult = numLayout,
            topLeft = Offset(span.startX + 4.dp.toPx(), headerBottomY - numLayout.size.height - 3.dp.toPx())
        )

        // Row 1: Dedicated rehearsal mark row (Intro, 1A, ...) cleanly above the tag row
        val rehearsal = measureInfo?.rehearsalMark?.trim()?.takeIf { it.isNotEmpty() }
        if (rehearsal != null) {
            val rehLayout = textMeasurer.measure(rehearsal, rehearsalStyle)
            val padX = 5.dp.toPx()
            val padY = 1.5.dp.toPx()
            val badgeX = span.startX + 4.dp.toPx()
            val badgeY = 4.dp.toPx()
            drawRect(
                color = SwissColors.Ink,
                topLeft = Offset(badgeX, badgeY),
                size = Size(rehLayout.size.width + padX * 2, rehLayout.size.height + padY * 2)
            )
            drawText(
                textLayoutResult = rehLayout,
                topLeft = Offset(badgeX + padX, badgeY + padY)
            )
        }

        // Time signature marker on first measure or meter change (e.g. 2/4 at m.52)
        if (measureInfo != null) {
            val meterStr = "${measureInfo.timeSignature.numerator}/${measureInfo.timeSignature.denominator}"
            if (meterStr != previousTimeSig) {
                val meterLayout = textMeasurer.measure(meterStr, meterStyle)
                val xOffset = span.startX + numLayout.size.width + 10.dp.toPx()
                if (xOffset + meterLayout.size.width < span.endX - 2.dp.toPx()) {
                    drawText(
                        textLayoutResult = meterLayout,
                        topLeft = Offset(xOffset, headerBottomY - meterLayout.size.height - 4.dp.toPx())
                    )
                }
                previousTimeSig = meterStr
            }
        }
    }

    // 3. Draw 5-line staves across visible width for every part
    val staffStartX = visibleLeftPx.coerceAtLeast(layout.measureSpans.firstOrNull()?.startX ?: 0f)
    val staffEndX = visibleRightPx.coerceAtMost(layout.measureSpans.lastOrNull()?.endX ?: size.width)
    if (staffEndX > staffStartX) {
        for (band in layout.staffBands) {
            for (lineIndex in 0..4) {
                val y = band.topY + lineIndex * band.lineSpacing
                drawLine(
                    color = SwissColors.Hairline,
                    start = Offset(staffStartX, y),
                    end = Offset(staffEndX, y),
                    strokeWidth = 0.9.dp.toPx()
                )
            }
        }
    }

    // 4. Draw notes, duration bars, ledger lines, stems, and lyrics inside visible measures
    val noteRadiusY = layout.staffLineSpacing * 0.42f
    val noteRadiusX = noteRadiusY * 1.28f
    val stemHeight = layout.staffLineSpacing * 2.6f

    for (span in visibleSpans) {
        val measureInfo = measuresByNumber[span.measureNumber]
        val preferFlats = (measureInfo?.keyFifths ?: 0) < 0
        val measureNotes = notesByMeasure[span.measureNumber].orEmpty()
        val measureIssues = issuesByMeasure[span.measureNumber].orEmpty()
        for (note in measureNotes) {
            val band = layout.bandForPart(note.partId) ?: continue
            val noteX = ScoreCanvasGeometry.measureX(layout, note.measureNumber, note.beatInMeasure)
                ?: continue
            val noteY = ScoreCanvasGeometry.pitchToStaffY(note.midiPitch, band, preferFlats = preferFlats)

            // Check if this note overlaps a harmony issue attributed to this part
            val isIssueHighlighted = measureIssues.any { issue ->
                issue.category == IssueCategory.HARMONY &&
                    abs(issue.beatInMeasure - note.beatInMeasure) <= 0.75 &&
                    (issue.attributedParts.isEmpty() || issue.attributedParts.any {
                        it.equals(band.partName, ignoreCase = true) ||
                            it.equals(band.shortName, ignoreCase = true) ||
                            it.equals(band.partId, ignoreCase = true)
                    })
            }

            val noteColor = when {
                isIssueHighlighted -> SwissColors.SwissRed
                note.isTieContinuation -> SwissColors.InkMuted
                else -> SwissColors.Ink
            }

            // Ledger lines above top staff line or below bottom staff line
            drawLedgerLines(
                band = band,
                noteX = noteX,
                noteY = noteY,
                halfWidth = noteRadiusX * 1.65f,
                strokeWidth = 0.9.dp.toPx()
            )

            // Horizontal duration bar proportional to note duration
            val durationFrac = if (span.durationSec > 0.0) {
                (note.durationSec / span.durationSec).coerceIn(0.05, 1.0)
            } else {
                0.15
            }
            val barLength = (span.width * durationFrac.toFloat() - noteRadiusX * 1.2f)
                .coerceAtLeast(4.dp.toPx())
                .coerceAtMost(span.endX - noteX - 2.dp.toPx())
            if (barLength > 2f) {
                drawRect(
                    color = if (isIssueHighlighted) SwissColors.SwissRedTint else SwissColors.Hairline.copy(alpha = 0.65f),
                    topLeft = Offset(noteX, noteY - noteRadiusY * 0.45f),
                    size = Size(barLength, noteRadiusY * 0.9f)
                )
            }

            // Accidental glyph (# or ♭) if black-key pitch
            val accidentalGlyph = ScoreCanvasGeometry.accidentalSymbol(note.midiPitch, preferFlats)
            if (accidentalGlyph != null && !note.isTieContinuation) {
                val accLayout = textMeasurer.measure(accidentalGlyph, accidentalStyle)
                drawText(
                    textLayoutResult = accLayout,
                    topLeft = Offset(
                        noteX - noteRadiusX - accLayout.size.width - 1.dp.toPx(),
                        noteY - accLayout.size.height * 0.55f
                    )
                )
            }

            // Oval notehead
            drawOval(
                color = noteColor,
                topLeft = Offset(noteX - noteRadiusX, noteY - noteRadiusY),
                size = Size(noteRadiusX * 2f, noteRadiusY * 2f)
            )

            // Crisp vertical stem (up if below middle line, down if on or above)
            if (!note.isGrace) {
                val stemUp = noteY > band.centerY
                val stemX = if (stemUp) noteX + noteRadiusX * 0.85f else noteX - noteRadiusX * 0.85f
                val stemEndY = if (stemUp) noteY - stemHeight else noteY + stemHeight
                drawLine(
                    color = noteColor,
                    start = Offset(stemX, noteY),
                    end = Offset(stemX, stemEndY),
                    strokeWidth = 1.1.dp.toPx()
                )
            }

            // Lyric below staff
            val lyric = note.lyric?.trim()?.takeIf { it.isNotEmpty() }
            if (lyric != null) {
                val lyricLayout = textMeasurer.measure(lyric, lyricStyle)
                drawText(
                    textLayoutResult = lyricLayout,
                    topLeft = Offset(
                        x = (noteX - 2.dp.toPx()).coerceAtLeast(span.startX + 2.dp.toPx()),
                        y = band.bottomLineY + 7.dp.toPx()
                    )
                )
            }
        }
    }

    // 5. Signature differentiator: 1px Swiss Red vertical playhead + proofreader loupe callout
    val liveScoreSec = playback.currentScorePlayheadSec ?: playback.currentSec
    val focusX = when {
        playback.isPlaying -> ScoreCanvasGeometry.playheadX(layout, liveScoreSec)
        selectedIssue != null -> ScoreCanvasGeometry.measureX(
            layout,
            selectedIssue.measureNumber,
            selectedIssue.beatInMeasure
        )
        selectedMeasureNumber != null -> ScoreCanvasGeometry.measureX(layout, selectedMeasureNumber, 0.0)
        else -> null
    }
    val playheadMeasure = if (playback.isPlaying) {
        playback.currentPlayingMeasure ?: selectedIssue?.measureNumber ?: selectedMeasureNumber
    } else {
        selectedIssue?.measureNumber ?: selectedMeasureNumber
    }

    if (focusX != null && focusX in visibleLeftPx..visibleRightPx) {
        drawPlayheadAndLoupe(
            x = focusX,
            headerBottomY = headerBottomY,
            stavesBottomY = stavesBottomY,
            selectedMeasureNumber = playheadMeasure,
            selectedIssue = if (playback.isPlaying) null else selectedIssue,
            textMeasurer = textMeasurer
        )
    }
}

private fun DrawScope.drawIssueOverlayColumn(
    layout: ScoreCanvasLayout,
    span: MeasureSpan,
    issue: ClinicIssue,
    stavesBottomY: Float
) {
    val issueX = ScoreCanvasGeometry.measureX(layout, issue.measureNumber, issue.beatInMeasure)
        ?: span.startX
    val colWidth = (span.width / span.beatsPerMeasure.toFloat().coerceAtLeast(1f))
        .coerceAtLeast(14.dp.toPx())
        .coerceAtMost(span.width)
    val clampedWidth = colWidth.coerceAtMost((span.endX - issueX).coerceAtLeast(8.dp.toPx()))
    val colTop = layout.headerHeight
    val colHeight = (stavesBottomY - colTop).coerceAtLeast(20.dp.toPx())

    val isCritical = issue.severity == IssueSeverity.CRITICAL
    val targetBands = ScoreCanvasGeometry.resolveTargetStaffBands(layout, issue)

    // 1. Ultra-subtle full-height column wash so noteheads and lyrics remain razor-sharp
    val subtleWashAlpha = if (isCritical) 0.09f else 0.06f
    drawRect(
        color = SwissColors.SwissRed.copy(alpha = subtleWashAlpha),
        topLeft = Offset(issueX, colTop),
        size = Size(clampedWidth, colHeight)
    )

    if (targetBands.isNotEmpty()) {
        // 2a. Part-targeted emphasis: focused Swiss Red highlight box + 2dp left accent bar
        // ONLY across the attributed part staves!
        val strokeAccent = 2.dp.toPx()
        val warningBorder = 1.dp.toPx()
        for (band in targetBands) {
            val padY = band.lineSpacing * 1.15f
            val bandTop = (band.topY - padY).coerceAtLeast(colTop)
            val bandBottom = (band.bottomLineY + padY).coerceAtMost(stavesBottomY + padY)
            val bandHeight = (bandBottom - bandTop).coerceAtLeast(band.lineSpacing * 4f)

            drawRect(
                color = SwissColors.SwissRed.copy(alpha = 0.18f),
                topLeft = Offset(issueX, bandTop),
                size = Size(clampedWidth, bandHeight)
            )
            drawLine(
                color = SwissColors.SwissRed,
                start = Offset(issueX, bandTop),
                end = Offset(issueX, bandTop + bandHeight),
                strokeWidth = strokeAccent
            )
            if (!isCritical) {
                drawRect(
                    color = SwissColors.SwissRed.copy(alpha = 0.65f),
                    topLeft = Offset(issueX, bandTop),
                    size = Size(clampedWidth, bandHeight),
                    style = Stroke(width = warningBorder)
                )
            }
        }
    } else {
        // 2b. Full-height strong emphasis reserved for ENSEMBLE issues
        // (HARMONY_CHORD_DRIFT, RHYTHM_RUSHING, RHYTHM_DRAGGING, RHYTHM_ENSEMBLE_SPREAD)
        if (isCritical) {
            drawRect(
                color = SwissColors.SwissRed.copy(alpha = 0.14f),
                topLeft = Offset(issueX, colTop),
                size = Size(clampedWidth, colHeight)
            )
            drawLine(
                color = SwissColors.SwissRed,
                start = Offset(issueX, colTop),
                end = Offset(issueX, colTop + colHeight),
                strokeWidth = 2.dp.toPx()
            )
        } else {
            val hatchStep = 12.dp.toPx()
            clipRect(
                left = issueX,
                top = colTop,
                right = issueX + clampedWidth,
                bottom = colTop + colHeight
            ) {
                var offset = -colHeight
                while (offset < clampedWidth + colHeight) {
                    drawLine(
                        color = SwissColors.SwissRed.copy(alpha = 0.14f),
                        start = Offset(issueX + offset, colTop),
                        end = Offset(issueX + offset + colHeight, colTop + colHeight),
                        strokeWidth = 1.dp.toPx()
                    )
                    offset += hatchStep
                }
            }
            drawRect(
                color = SwissColors.SwissRed.copy(alpha = 0.65f),
                topLeft = Offset(issueX, colTop),
                size = Size(clampedWidth, colHeight),
                style = Stroke(width = 1.25.dp.toPx())
            )
            drawLine(
                color = SwissColors.SwissRed,
                start = Offset(issueX, colTop),
                end = Offset(issueX, colTop + colHeight),
                strokeWidth = 2.dp.toPx()
            )
        }
    }

    // 3. Structural category symbol anchored cleanly on the header boundary
    if (issue.category == IssueCategory.RHYTHM) {
        val tickHalf = 4.dp.toPx()
        val chevron = Path().apply {
            moveTo(issueX, colTop + 6.dp.toPx())
            lineTo(issueX - tickHalf, colTop)
            lineTo(issueX + tickHalf, colTop)
            close()
        }
        drawPath(chevron, color = SwissColors.SwissRed)
    } else {
        val bracketH = 12.dp.toPx()
        val bracketW = 4.dp.toPx()
        val by = colTop + 4.dp.toPx()
        drawLine(SwissColors.SwissRed, Offset(issueX, by), Offset(issueX + bracketW, by), 1.5.dp.toPx())
        drawLine(SwissColors.SwissRed, Offset(issueX, by + bracketH), Offset(issueX + bracketW, by + bracketH), 1.5.dp.toPx())
    }
}

/**
 * Draws at most one compact top-rail diagnostic badge per measure in dedicated Row 2
 * (below the rehearsal mark row and above the measure number row), clipped inside the
 * measure span so tags NEVER collide horizontally across adjacent measures.
 */
private fun DrawScope.drawConsolidatedMeasureTag(
    span: MeasureSpan,
    tag: MeasureTopRailTag,
    headerBottomY: Float,
    textMeasurer: TextMeasurer
) {
    val isCritical = tag.severity == IssueSeverity.CRITICAL
    val flagStyle = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 9.sp,
        color = if (isCritical) SwissColors.White else SwissColors.SwissRed,
        fontFeatureSettings = "tnum"
    )
    val flagLayout = textMeasurer.measure(tag.displayLabel, flagStyle)
    val padX = 4.dp.toPx()
    val padY = 1.5.dp.toPx()
    val flagW = flagLayout.size.width + padX * 2
    val flagH = flagLayout.size.height + padY * 2
    val flagX = span.startX + 4.dp.toPx()
    // Row 2 sits cleanly between Row 1 (rehearsal mark: 4..21dp) and Row 3 (measure num: ~48..63dp)
    val flagY = (headerBottomY - flagH - 22.dp.toPx()).coerceAtLeast(24.dp.toPx())
    val maxRight = (span.endX - 2.dp.toPx()).coerceAtLeast(flagX)
    val drawW = flagW.coerceAtMost((maxRight - flagX).coerceAtLeast(0f))
    if (drawW <= 2f) return

    clipRect(
        left = flagX,
        top = flagY,
        right = maxRight,
        bottom = flagY + flagH + 1.dp.toPx()
    ) {
        drawRect(
            color = if (isCritical) SwissColors.SwissRed else SwissColors.White,
            topLeft = Offset(flagX, flagY),
            size = Size(drawW, flagH)
        )
        if (!isCritical) {
            drawRect(
                color = SwissColors.SwissRed,
                topLeft = Offset(flagX, flagY),
                size = Size(drawW, flagH),
                style = Stroke(width = 1.25.dp.toPx())
            )
        }
        drawText(
            textLayoutResult = flagLayout,
            topLeft = Offset(flagX + padX, flagY + padY)
        )
    }
}

private fun DrawScope.drawPlayheadAndLoupe(
    x: Float,
    headerBottomY: Float,
    stavesBottomY: Float,
    selectedMeasureNumber: Int?,
    selectedIssue: ClinicIssue?,
    textMeasurer: TextMeasurer
) {
    // 1px-crisp Swiss Red vertical playhead line spanning entire score height
    drawLine(
        color = SwissColors.SwissRed,
        start = Offset(x, 0f),
        end = Offset(x, stavesBottomY + 18.dp.toPx()),
        strokeWidth = 1.25.dp.toPx()
    )

    // Proofreader loupe top diamond pointer
    val tipSize = 5.dp.toPx()
    val pointer = Path().apply {
        moveTo(x, headerBottomY)
        lineTo(x - tipSize, headerBottomY - tipSize)
        lineTo(x + tipSize, headerBottomY - tipSize)
        close()
    }
    drawPath(pointer, color = SwissColors.SwissRed)

    // Proofreader loupe callout box anchored cleanly to the playhead
    val calloutText = buildString {
        if (selectedMeasureNumber != null) {
            append(ClinicFormatters.formatMeasureIndex(selectedMeasureNumber))
        }
        if (selectedIssue != null) {
            append(" · ")
            append(ClinicFormatters.categoryLabelJa(selectedIssue.category))
            append(" ")
            append(ClinicFormatters.issueShortMetric(selectedIssue))
        }
    }
    if (calloutText.isNotEmpty()) {
        val style = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp,
            color = SwissColors.White,
            fontFeatureSettings = "tnum"
        )
        val measured = textMeasurer.measure(calloutText, style)
        val padX = 6.dp.toPx()
        val padY = 3.dp.toPx()
        val boxW = measured.size.width + padX * 2
        val boxH = measured.size.height + padY * 2
        val boxX = (x + 2.dp.toPx()).coerceAtMost((size.width - boxW - 4.dp.toPx()).coerceAtLeast(0f))
        val boxY = 3.dp.toPx()

        drawRect(
            color = SwissColors.Ink,
            topLeft = Offset(boxX, boxY),
            size = Size(boxW, boxH)
        )
        drawRect(
            color = SwissColors.SwissRed,
            topLeft = Offset(boxX, boxY),
            size = Size(3.dp.toPx(), boxH)
        )
        drawText(
            textLayoutResult = measured,
            topLeft = Offset(boxX + padX + 1.dp.toPx(), boxY + padY)
        )
    }
}

private fun DrawScope.drawLedgerLines(
    band: StaffBand,
    noteX: Float,
    noteY: Float,
    halfWidth: Float,
    strokeWidth: Float
) {
    val topThreshold = band.topY - band.lineSpacing * 0.8f
    val bottomThreshold = band.bottomLineY + band.lineSpacing * 0.8f

    if (noteY <= topThreshold) {
        var y = band.topY - band.lineSpacing
        while (y >= noteY - band.lineSpacing * 0.2f) {
            drawLine(
                color = SwissColors.InkSecondary,
                start = Offset(noteX - halfWidth, y),
                end = Offset(noteX + halfWidth, y),
                strokeWidth = strokeWidth
            )
            y -= band.lineSpacing
        }
    } else if (noteY >= bottomThreshold) {
        var y = band.bottomLineY + band.lineSpacing
        while (y <= noteY + band.lineSpacing * 0.2f) {
            drawLine(
                color = SwissColors.InkSecondary,
                start = Offset(noteX - halfWidth, y),
                end = Offset(noteX + halfWidth, y),
                strokeWidth = strokeWidth
            )
            y += band.lineSpacing
        }
    }
}

private fun clefDisplayLabel(clef: String, octaveShift: Int): String {
    val normalized = clef.trim().uppercase()
    return when {
        normalized == "G8VB" || (normalized == "G" && octaveShift == -1) -> "G8vb"
        normalized == "G8VA" || (normalized == "G" && octaveShift == 1) -> "G8va"
        normalized.startsWith("F") -> "F"
        normalized.startsWith("C") -> "C"
        else -> "G"
    }
}
