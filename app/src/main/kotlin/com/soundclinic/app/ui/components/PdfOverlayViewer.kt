package com.soundclinic.app.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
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

        // Swiss folio pagination bar (p.01/23)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwissColors.NeutralSurface)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = ClinicFormatters.formatPageIndex(currentPage, totalPages),
                style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
                color = SwissColors.Ink
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val canPrev = totalPages > 0 && currentPage > 0
                val canNext = totalPages > 0 && currentPage < totalPages - 1

                Row(
                    modifier = Modifier
                        .border(1.dp, if (canPrev) SwissColors.Ink else SwissColors.Hairline)
                        .background(SwissColors.White)
                        .clickable(enabled = canPrev) { onSelectPage(currentPage - 1) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ChevronLeftIcon(
                        color = if (canPrev) SwissColors.Ink else SwissColors.InkMuted,
                        size = 12.dp
                    )
                    Text(
                        text = "前ページ",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (canPrev) SwissColors.Ink else SwissColors.InkMuted
                    )
                }

                Row(
                    modifier = Modifier
                        .border(1.dp, if (canNext) SwissColors.Ink else SwissColors.Hairline)
                        .background(SwissColors.White)
                        .clickable(enabled = canNext) { onSelectPage(currentPage + 1) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "次ページ",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (canNext) SwissColors.Ink else SwissColors.InkMuted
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
                            "保存された診断レポートは「推移」および「一覧」タブで詳細を確認できます。"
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
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(currentPageBoxes, imageBitmap.width, imageBitmap.height) {
                            detectTapGestures { tap ->
                                val imgRect = PdfOverlayGeometry.computeImageDisplayRect(
                                    containerWidth = size.width.toFloat(),
                                    containerHeight = size.height.toFloat(),
                                    bitmapWidth = imageBitmap.width,
                                    bitmapHeight = imageBitmap.height
                                )
                                val hitBox = PdfOverlayGeometry.hitTestBox(
                                    boxes = currentPageBoxes,
                                    tapX = tap.x,
                                    tapY = tap.y,
                                    imageRect = imgRect
                                )
                                if (hitBox != null) {
                                    onSelectMeasure(hitBox.measureNumber)
                                }
                            }
                        }
                ) {
                    val imgRect = PdfOverlayGeometry.computeImageDisplayRect(
                        containerWidth = size.width,
                        containerHeight = size.height,
                        bitmapWidth = imageBitmap.width,
                        bitmapHeight = imageBitmap.height
                    )
                    if (pageBitmap == null || pageBitmap.isRecycled || imgRect.width <= 0f || imgRect.height <= 0f) {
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
                        dstSize = IntSize(imgRect.width.roundToInt(), imgRect.height.roundToInt())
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

                    for (box in currentPageBoxes) {
                        val rect = PdfOverlayGeometry.toPixelRect(box, imgRect)
                        val boxIssues = issuesByMeasure[box.measureNumber].orEmpty()
                        val isSelected = box.measureNumber == selectedMeasureNumber

                        val hasCritical = boxIssues.any { it.severity == IssueSeverity.CRITICAL }
                        val hasWarning = boxIssues.isNotEmpty() && !hasCritical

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

                        if (isSelected) {
                            drawRect(
                                color = SwissColors.Ink,
                                topLeft = Offset(rect.left - 1.5.dp.toPx(), rect.top - 1.5.dp.toPx()),
                                size = Size(rect.width + 3.dp.toPx(), rect.height + 3.dp.toPx()),
                                style = Stroke(width = 2.dp.toPx())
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
