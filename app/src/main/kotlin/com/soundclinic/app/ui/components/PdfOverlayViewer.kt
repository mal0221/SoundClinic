package com.soundclinic.app.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundclinic.app.ui.state.ClinicFormatters
import com.soundclinic.app.ui.theme.SwissColors
import com.soundclinic.app.ui.theme.tabular
import com.soundclinic.model.ClinicIssue
import com.soundclinic.model.IssueSeverity
import com.soundclinic.model.MeasureLayoutBox
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Displays a rendered original PDF score page with normalized [MeasureLayoutBox] diagnostic
 * overlays aligned pixel-accurately over the bitmap, plus `p.01/23` Swiss folio controls.
 */
@Composable
fun PdfOverlayViewer(
    pageBitmap: Bitmap?,
    currentPage: Int,
    totalPages: Int,
    pageLayouts: List<MeasureLayoutBox>,
    issues: List<ClinicIssue>,
    selectedMeasureNumber: Int?,
    onSelectPage: (Int) -> Unit,
    onSelectMeasure: (Int) -> Unit,
    onPickPdf: (() -> Unit)?,
    isArchivedReport: Boolean = false,
    rehearsalSections: List<RehearsalSectionTarget> = emptyList(),
    currentPlayingMeasure: Int? = null,
    loopStartMeasure: Int? = null,
    loopEndMeasure: Int? = null,
    modifier: Modifier = Modifier
) {
    val textMeasurer = rememberTextMeasurer()
    val currentPageBoxes = remember(pageLayouts, currentPage) {
        pageLayouts.filter { it.pageIndex == currentPage }
    }
    val issuesByMeasure = remember(issues) {
        issues.groupBy { it.measureNumber }
    }
    val activeSectionMeasure = remember(rehearsalSections, selectedMeasureNumber) {
        ScoreCanvasGeometry.activeRehearsalSectionMeasure(rehearsalSections, selectedMeasureNumber)
    }
    val validBitmap = pageBitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
    val imageBitmap = remember(validBitmap) { validBitmap?.asImageBitmap() }
    var viewportTransform by remember { mutableStateOf(PdfViewportTransform()) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    val latestOnSelectMeasure by rememberUpdatedState(onSelectMeasure)

    // Subtle crisp pulse for live playback measure outline
    val playheadPulseAlpha = if (currentPlayingMeasure != null) {
        val infiniteTransition = rememberInfiniteTransition(label = "pdfPlayheadPulse")
        val animatedAlpha by infiniteTransition.animateFloat(
            initialValue = 0.65f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 550),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pdfPlayheadAlpha"
        )
        animatedAlpha
    } else {
        1.0f
    }

    LaunchedEffect(currentPage, totalPages) {
        viewportTransform = PdfViewportTransform()
    }

    fun applyStepZoom(targetZoom: Float) {
        val bmp = imageBitmap
        if (bmp == null || viewportSize.width <= 0 || viewportSize.height <= 0) {
            viewportTransform = PdfViewportTransform(
                zoom = targetZoom.coerceIn(PdfOverlayGeometry.MIN_ZOOM, PdfOverlayGeometry.MAX_ZOOM)
            )
            return
        }
        val baseRect = PdfOverlayGeometry.computeImageDisplayRect(
            containerWidth = viewportSize.width.toFloat(),
            containerHeight = viewportSize.height.toFloat(),
            bitmapWidth = bmp.width,
            bitmapHeight = bmp.height
        )
        val scaleRatio = if (viewportTransform.zoom > 0f) targetZoom / viewportTransform.zoom else 1f
        viewportTransform = PdfOverlayGeometry.clampPan(
            containerWidth = viewportSize.width.toFloat(),
            containerHeight = viewportSize.height.toFloat(),
            baseImageRect = baseRect,
            zoom = targetZoom,
            panX = viewportTransform.panX * scaleRatio,
            panY = viewportTransform.panY * scaleRatio
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(SwissColors.White)
    ) {
        if (!isArchivedReport && rehearsalSections.isNotEmpty()) {
            RehearsalSectionJumpBar(
                sections = rehearsalSections,
                activeSectionMeasure = activeSectionMeasure,
                onSelectSection = { section ->
                    onSelectMeasure(section.measureNumber)
                    val targetPage = pageLayouts
                        .firstOrNull { it.measureNumber == section.measureNumber }
                        ?.pageIndex
                        ?: pageLayouts.minByOrNull { abs(it.measureNumber - section.measureNumber) }?.pageIndex
                    if (targetPage != null && totalPages > 0) {
                        val clamped = targetPage.coerceIn(0, totalPages - 1)
                        if (clamped != currentPage) {
                            onSelectPage(clamped)
                        }
                    }
                }
            )
        }

        // Swiss folio pagination bar (p.01/23) + crisp zoom controls ([-] 100% [+])
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.NeutralSurface)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = ClinicFormatters.formatPageIndex(currentPage, totalPages),
                    style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
                    color = SwissColors.Ink,
                    maxLines = 1,
                    softWrap = false
                )

                if (imageBitmap != null && totalPages > 0) {
                    val canZoomOut = viewportTransform.zoom > PdfOverlayGeometry.MIN_ZOOM + 0.01f
                    val canZoomIn = viewportTransform.zoom < PdfOverlayGeometry.MAX_ZOOM - 0.01f
                    val isZoomed = canZoomOut
                    val zoomPctLabel = "${(viewportTransform.zoom * 100f).roundToInt()}%"

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .border(1.dp, if (canZoomOut) SwissColors.Ink else SwissColors.Hairline)
                                .background(SwissColors.White)
                                .clickable(enabled = canZoomOut) {
                                    applyStepZoom(PdfOverlayGeometry.nextZoomOut(viewportTransform.zoom))
                                }
                                .padding(horizontal = 7.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "-",
                                style = MaterialTheme.typography.labelMedium.tabular().copy(fontWeight = FontWeight.Bold),
                                color = if (canZoomOut) SwissColors.Ink else SwissColors.InkMuted,
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        Box(
                            modifier = Modifier
                                .border(1.dp, if (isZoomed) SwissColors.SwissRed else SwissColors.Hairline)
                                .background(if (isZoomed) SwissColors.SwissRedTint else SwissColors.White)
                                .clickable(enabled = isZoomed) {
                                    viewportTransform = PdfViewportTransform()
                                }
                                .padding(horizontal = 6.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = zoomPctLabel,
                                style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                                color = if (isZoomed) SwissColors.SwissRed else SwissColors.InkSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        Box(
                            modifier = Modifier
                                .border(1.dp, if (canZoomIn) SwissColors.Ink else SwissColors.Hairline)
                                .background(SwissColors.White)
                                .clickable(enabled = canZoomIn) {
                                    applyStepZoom(PdfOverlayGeometry.nextZoomIn(viewportTransform.zoom))
                                }
                                .padding(horizontal = 7.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "+",
                                style = MaterialTheme.typography.labelMedium.tabular().copy(fontWeight = FontWeight.Bold),
                                color = if (canZoomIn) SwissColors.Ink else SwissColors.InkMuted,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val canPrev = totalPages > 0 && currentPage > 0
                val canNext = totalPages > 0 && currentPage < totalPages - 1

                Row(
                    modifier = Modifier
                        .border(1.dp, if (canPrev) SwissColors.Ink else SwissColors.Hairline)
                        .background(SwissColors.White)
                        .clickable(enabled = canPrev) { onSelectPage(currentPage - 1) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    ChevronLeftIcon(
                        color = if (canPrev) SwissColors.Ink else SwissColors.InkMuted,
                        size = 12.dp
                    )
                    Text(
                        text = "前ページ",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (canPrev) SwissColors.Ink else SwissColors.InkMuted,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Row(
                    modifier = Modifier
                        .border(1.dp, if (canNext) SwissColors.Ink else SwissColors.Hairline)
                        .background(SwissColors.White)
                        .clickable(enabled = canNext) { onSelectPage(currentPage + 1) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = "次ページ",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (canNext) SwissColors.Ink else SwissColors.InkMuted,
                        maxLines = 1,
                        softWrap = false
                    )
                    ChevronRightIcon(
                        color = if (canNext) SwissColors.Ink else SwissColors.InkMuted,
                        size = 12.dp
                    )
                }
            }
        }
        SwissHairlineDivider()

        if (imageBitmap == null || totalPages <= 0) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = if (isArchivedReport) {
                            "履歴アーカイブ閲覧中のため、PDF原譜は表示できません"
                        } else {
                            "PDF原譜が読み込まれていません"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = SwissColors.Ink
                    )
                    Text(
                        text = if (isArchivedReport) {
                            "保存された診断レポートは「総評」および「一覧」タブで詳細を確認できます。"
                        } else {
                            "PDF原譜を追加すると、各小節の位置に直接診断枠を重ねて表示できます。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = SwissColors.InkSecondary
                    )
                    if (!isArchivedReport && onPickPdf != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        SwissOutlineButton(
                            text = "PDF原譜を選択",
                            onClick = onPickPdf
                        )
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(SwissColors.NeutralSurface)
                    .padding(12.dp)
                    .border(1.dp, SwissColors.Hairline)
                    .clipToBounds()
                    .onSizeChanged { newSize ->
                        viewportSize = newSize
                        if (newSize.width > 0 && newSize.height > 0 && viewportTransform.zoom > PdfOverlayGeometry.MIN_ZOOM) {
                            val baseRect = PdfOverlayGeometry.computeImageDisplayRect(
                                containerWidth = newSize.width.toFloat(),
                                containerHeight = newSize.height.toFloat(),
                                bitmapWidth = imageBitmap.width,
                                bitmapHeight = imageBitmap.height
                            )
                            viewportTransform = PdfOverlayGeometry.clampPan(
                                containerWidth = newSize.width.toFloat(),
                                containerHeight = newSize.height.toFloat(),
                                baseImageRect = baseRect,
                                zoom = viewportTransform.zoom,
                                panX = viewportTransform.panX,
                                panY = viewportTransform.panY
                            )
                        }
                    }
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(currentPage, imageBitmap.width, imageBitmap.height) {
                            detectTransformGestures { centroid, pan, zoomChange, _ ->
                                val w = size.width.toFloat()
                                val h = size.height.toFloat()
                                if (w <= 0f || h <= 0f) return@detectTransformGestures
                                if (!zoomChange.isFinite() || zoomChange <= 0f ||
                                    !pan.x.isFinite() || !pan.y.isFinite() ||
                                    !centroid.x.isFinite() || !centroid.y.isFinite()
                                ) {
                                    return@detectTransformGestures
                                }

                                val old = viewportTransform
                                val zoomChanged = abs(zoomChange - 1f) > 1e-4f
                                if (!zoomChanged && old.zoom <= PdfOverlayGeometry.MIN_ZOOM + 1e-4f) {
                                    return@detectTransformGestures
                                }

                                val baseRect = PdfOverlayGeometry.computeImageDisplayRect(
                                    containerWidth = w,
                                    containerHeight = h,
                                    bitmapWidth = imageBitmap.width,
                                    bitmapHeight = imageBitmap.height
                                )
                                val nextZoom = (old.zoom * zoomChange).coerceIn(
                                    PdfOverlayGeometry.MIN_ZOOM,
                                    PdfOverlayGeometry.MAX_ZOOM
                                )
                                val ratio = if (old.zoom > 0f) nextZoom / old.zoom else 1f
                                val dx = centroid.x - w * 0.5f
                                val dy = centroid.y - h * 0.5f
                                val rawPanX = old.panX * ratio + dx * (1f - ratio) + pan.x
                                val rawPanY = old.panY * ratio + dy * (1f - ratio) + pan.y

                                viewportTransform = PdfOverlayGeometry.clampPan(
                                    containerWidth = w,
                                    containerHeight = h,
                                    baseImageRect = baseRect,
                                    zoom = nextZoom,
                                    panX = rawPanX,
                                    panY = rawPanY
                                )
                            }
                        }
                        .pointerInput(currentPageBoxes, imageBitmap.width, imageBitmap.height) {
                            detectTapGestures { tap ->
                                val baseRect = PdfOverlayGeometry.computeImageDisplayRect(
                                    containerWidth = size.width.toFloat(),
                                    containerHeight = size.height.toFloat(),
                                    bitmapWidth = imageBitmap.width,
                                    bitmapHeight = imageBitmap.height
                                )
                                val imgRect = PdfOverlayGeometry.applyTransform(
                                    baseRect = baseRect,
                                    containerWidth = size.width.toFloat(),
                                    containerHeight = size.height.toFloat(),
                                    transform = viewportTransform
                                )
                                val hitBox = PdfOverlayGeometry.hitTestBox(
                                    boxes = currentPageBoxes,
                                    tapX = tap.x,
                                    tapY = tap.y,
                                    imageRect = imgRect
                                )
                                if (hitBox != null) {
                                    latestOnSelectMeasure(hitBox.measureNumber)
                                }
                            }
                        }
                ) {
                    val baseRect = PdfOverlayGeometry.computeImageDisplayRect(
                        containerWidth = size.width,
                        containerHeight = size.height,
                        bitmapWidth = imageBitmap.width,
                        bitmapHeight = imageBitmap.height
                    )
                    val imgRect = PdfOverlayGeometry.applyTransform(
                        baseRect = baseRect,
                        containerWidth = size.width,
                        containerHeight = size.height,
                        transform = viewportTransform
                    )
                    val drawWidthPx = imgRect.width.roundToInt()
                    val drawHeightPx = imgRect.height.roundToInt()
                    if (pageBitmap == null || pageBitmap.isRecycled || drawWidthPx <= 0 || drawHeightPx <= 0) {
                        return@Canvas
                    }

                    // Sharp crisp white page backdrop + 1dp frame
                    drawRect(
                        color = SwissColors.White,
                        topLeft = Offset(imgRect.left, imgRect.top),
                        size = Size(imgRect.width, imgRect.height)
                    )
                    drawImage(
                        image = imageBitmap,
                        dstOffset = IntOffset(imgRect.left.roundToInt(), imgRect.top.roundToInt()),
                        dstSize = IntSize(drawWidthPx, drawHeightPx)
                    )
                    drawRect(
                        color = SwissColors.Hairline,
                        topLeft = Offset(imgRect.left, imgRect.top),
                        size = Size(imgRect.width, imgRect.height),
                        style = Stroke(width = 1.dp.toPx())
                    )

                    val tagStyleCritical = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        color = SwissColors.White,
                        fontFeatureSettings = "tnum"
                    )
                    val tagStyleWarning = TextStyle(
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        color = SwissColors.SwissRed,
                        fontFeatureSettings = "tnum"
                    )
                    val dashedStroke = Stroke(
                        width = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f), 0f)
                    )

                    val normLoopRange = if (loopStartMeasure != null && loopEndMeasure != null) {
                        minOf(loopStartMeasure, loopEndMeasure)..maxOf(loopStartMeasure, loopEndMeasure)
                    } else {
                        null
                    }

                    for (box in currentPageBoxes) {
                        val rect = PdfOverlayGeometry.toPixelRect(box, imgRect)
                        val boxIssues = issuesByMeasure[box.measureNumber].orEmpty()
                        val isSelected = box.measureNumber == selectedMeasureNumber
                        val isPlayingHere = box.measureNumber == currentPlayingMeasure
                        val isInLoopSpan = normLoopRange != null && box.measureNumber in normLoopRange

                        val hasCritical = boxIssues.any { it.severity == IssueSeverity.CRITICAL }
                        val hasWarning = boxIssues.isNotEmpty() && !hasCritical

                        if (isInLoopSpan && !hasCritical && !hasWarning) {
                            drawRect(
                                color = SwissColors.Ink.copy(alpha = 0.055f),
                                topLeft = Offset(rect.left, rect.top),
                                size = Size(rect.width, rect.height)
                            )
                            drawLine(
                                color = SwissColors.Ink.copy(alpha = 0.55f),
                                start = Offset(rect.left, rect.top),
                                end = Offset(rect.right, rect.top),
                                strokeWidth = 1.5.dp.toPx()
                            )
                        }

                        if (hasCritical) {
                            drawRect(
                                color = SwissColors.SwissRedTint,
                                topLeft = Offset(rect.left, rect.top),
                                size = Size(rect.width, rect.height)
                            )
                            drawRect(
                                color = SwissColors.SwissRed,
                                topLeft = Offset(rect.left, rect.top),
                                size = Size(rect.width, rect.height),
                                style = Stroke(width = 2.dp.toPx())
                            )
                        } else if (hasWarning) {
                            clipRect(rect.left, rect.top, rect.right, rect.bottom) {
                                val step = 10.dp.toPx()
                                var offset = -rect.height
                                while (offset < rect.width + rect.height) {
                                    drawLine(
                                        color = SwissColors.SwissRed.copy(alpha = 0.2f),
                                        start = Offset(rect.left + offset, rect.top),
                                        end = Offset(rect.left + offset + rect.height, rect.bottom),
                                        strokeWidth = 1.dp.toPx()
                                    )
                                    offset += step
                                }
                            }
                            drawRect(
                                color = SwissColors.SwissRed,
                                topLeft = Offset(rect.left, rect.top),
                                size = Size(rect.width, rect.height),
                                style = dashedStroke
                            )
                        }

                        if (isSelected && !isPlayingHere) {
                            drawRect(
                                color = SwissColors.Ink,
                                topLeft = Offset(rect.left - 1.5.dp.toPx(), rect.top - 1.5.dp.toPx()),
                                size = Size(rect.width + 3.dp.toPx(), rect.height + 3.dp.toPx()),
                                style = Stroke(width = 2.dp.toPx())
                            )
                        }

                        if (isPlayingHere) {
                            drawRect(
                                color = SwissColors.SwissRed.copy(alpha = 0.14f * playheadPulseAlpha),
                                topLeft = Offset(rect.left, rect.top),
                                size = Size(rect.width, rect.height)
                            )
                            drawRect(
                                color = SwissColors.SwissRed.copy(alpha = playheadPulseAlpha),
                                topLeft = Offset(rect.left - 1.5.dp.toPx(), rect.top - 1.5.dp.toPx()),
                                size = Size(rect.width + 3.dp.toPx(), rect.height + 3.dp.toPx()),
                                style = Stroke(width = 3.dp.toPx())
                            )
                            val liveLabel = "再生 ${ClinicFormatters.formatMeasureIndex(box.measureNumber)}"
                            val liveMeasured = textMeasurer.measure(liveLabel, tagStyleCritical)
                            val padX = 4.dp.toPx()
                            val padY = 1.dp.toPx()
                            val badgeW = liveMeasured.size.width + padX * 2
                            val badgeH = liveMeasured.size.height + padY * 2
                            val maxBadgeLeft = (imgRect.right - badgeW).coerceAtLeast(imgRect.left)
                            val badgeLeft = (rect.right - badgeW).coerceIn(imgRect.left, maxBadgeLeft)
                            // Offset below measure bottom when an issue tag occupies the top edge to avoid overlap.
                            val badgeTop = if (boxIssues.isNotEmpty()) {
                                rect.bottom.coerceAtMost((imgRect.bottom - badgeH).coerceAtLeast(imgRect.top))
                            } else {
                                (rect.top - badgeH).coerceAtLeast(imgRect.top)
                            }
                            drawRect(
                                color = SwissColors.SwissRed,
                                topLeft = Offset(badgeLeft, badgeTop),
                                size = Size(badgeW, badgeH)
                            )
                            drawText(
                                textLayoutResult = liveMeasured,
                                topLeft = Offset(badgeLeft + padX, badgeTop + padY)
                            )
                        }

                        if (boxIssues.isNotEmpty()) {
                            val topIssue = boxIssues.firstOrNull { it.severity == IssueSeverity.CRITICAL }
                                ?: boxIssues.first()
                            val label = "${ClinicFormatters.formatMeasureIndex(box.measureNumber)} ${ClinicFormatters.issueShortMetric(topIssue)}"
                            val style = if (hasCritical) tagStyleCritical else tagStyleWarning
                            val measured = textMeasurer.measure(label, style)
                            val padX = 4.dp.toPx()
                            val padY = 1.dp.toPx()
                            val tagW = measured.size.width + padX * 2
                            val tagH = measured.size.height + padY * 2
                            val tagTop = (rect.top - tagH).coerceAtLeast(imgRect.top)
                            drawRect(
                                color = if (hasCritical) SwissColors.SwissRed else SwissColors.White,
                                topLeft = Offset(rect.left, tagTop),
                                size = Size(tagW, tagH)
                            )
                            if (!hasCritical) {
                                drawRect(
                                    color = SwissColors.SwissRed,
                                    topLeft = Offset(rect.left, tagTop),
                                    size = Size(tagW, tagH),
                                    style = Stroke(width = 1.2.dp.toPx())
                                )
                            }
                            drawText(
                                textLayoutResult = measured,
                                topLeft = Offset(rect.left + padX, tagTop + padY)
                            )
                        }
                    }
                }
            }
        }
    }
}
