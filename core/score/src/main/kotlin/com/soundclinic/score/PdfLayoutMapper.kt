package com.soundclinic.score

import com.soundclinic.model.MeasureLayoutBox
import com.soundclinic.model.ScoreDocument
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure JVM grayscale image container representing a rendered score page.
 *
 * [luma] stores unsigned 8-bit luminance values (`0..255` via `byte.toInt() and 0xFF`)
 * in row-major order (`y * width + x`).
 */
data class GrayscalePage(
    val pageIndex: Int,
    val width: Int,
    val height: Int,
    val luma: ByteArray
) {
    init {
        require(pageIndex >= 0) { "GrayscalePage.pageIndex must be >= 0, was $pageIndex" }
        require(width > 0) { "GrayscalePage.width must be > 0, was $width" }
        require(height > 0) { "GrayscalePage.height must be > 0, was $height" }
        require(width.toLong() * height.toLong() == luma.size.toLong()) {
            "GrayscalePage.luma size (${luma.size}) must equal width * height (${width.toLong() * height.toLong()})"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GrayscalePage) return false
        return pageIndex == other.pageIndex &&
            width == other.width &&
            height == other.height &&
            luma.contentEquals(other.luma)
    }

    override fun hashCode(): Int {
        var result = pageIndex
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + luma.contentHashCode()
        return result
    }
}

/**
 * Maps score measures onto normalized page bounding boxes (`0f..1f`), either directly
 * from MusicXML layout metadata or by analyzing rendered grayscale PDF pages.
 */
object PdfLayoutMapper {

    private const val DARK_LUMA_THRESHOLD = 160
    private const val STAFF_LINE_MIN_WIDTH_RATIO = 0.25
    private const val BARLINE_MIN_HEIGHT_RATIO = 0.65
    private const val DEFAULT_MEASURES_PER_SYSTEM = 4
    private const val DEFAULT_SYSTEMS_PER_PAGE = 4

    private data class StaffBand(
        val topY: Int,
        val bottomY: Int,
        val leftX: Int,
        val rightX: Int,
        val lineSpacing: Double
    )

    private data class DetectedSystem(
        val pageIndex: Int,
        val systemIndex: Int,
        val pageWidth: Int,
        val pageHeight: Int,
        val topY: Int,
        val bottomY: Int,
        val leftX: Int,
        val rightX: Int,
        val internalBarlines: List<Int>
    )

    /**
     * Returns explicit [ScoreDocument.pageLayouts] when available; otherwise generates
     * a clean proportional multi-page grid layout for all measures in [score].
     */
    fun mapFromMusicXml(score: ScoreDocument): List<MeasureLayoutBox> {
        if (score.hasExplicitPageLayout && score.pageLayouts.isNotEmpty()) {
            return score.pageLayouts
        }
        val measures = score.measures
        if (measures.isEmpty()) return emptyList()

        val marginX = 0.06f
        val marginY = 0.06f
        val usableW = 1f - 2f * marginX
        val usableH = 1f - 2f * marginY
        val systemGap = 0.03f
        val systemHeight = (usableH - systemGap * (DEFAULT_SYSTEMS_PER_PAGE - 1)) / DEFAULT_SYSTEMS_PER_PAGE
        val measuresPerPage = DEFAULT_MEASURES_PER_SYSTEM * DEFAULT_SYSTEMS_PER_PAGE

        val boxes = ArrayList<MeasureLayoutBox>(measures.size)
        for ((idx, m) in measures.withIndex()) {
            val pageIdx = idx / measuresPerPage
            val idxInPage = idx % measuresPerPage
            val sysIdx = idxInPage / DEFAULT_MEASURES_PER_SYSTEM
            val idxInSys = idxInPage % DEFAULT_MEASURES_PER_SYSTEM

            val sysStartIdx = pageIdx * measuresPerPage + sysIdx * DEFAULT_MEASURES_PER_SYSTEM
            val countInThisSystem = min(DEFAULT_MEASURES_PER_SYSTEM, measures.size - sysStartIdx)
            val measureW = usableW / countInThisSystem.coerceAtLeast(1)

            val left = (marginX + idxInSys * measureW).coerceIn(0f, 0.99f)
            val right = (left + measureW).coerceIn(left + 0.005f, 1f)
            val top = (marginY + sysIdx * (systemHeight + systemGap)).coerceIn(0f, 0.99f)
            val bottom = (top + systemHeight).coerceIn(top + 0.005f, 1f)

            boxes.add(
                MeasureLayoutBox(
                    measureNumber = m.number,
                    pageIndex = pageIdx,
                    systemIndex = sysIdx,
                    leftNorm = left,
                    topNorm = top,
                    rightNorm = right,
                    bottomNorm = bottom
                )
            )
        }
        return boxes
    }

    /**
     * Detects musical systems and measure bounding boxes from rendered grayscale score pages
     * using horizontal projection (for 5-line staves & system grouping) and vertical projection
     * (for system-spanning barlines).
     *
     * Cover / blank pages with 0 detected systems are skipped automatically.
     * Systems with no clearly detected internal barlines fall back cleanly to evenly spaced boxes.
     */
    fun detectFromRenderedPages(
        pages: List<GrayscalePage>,
        expectedMeasureCount: Int? = null
    ): List<MeasureLayoutBox> {
        if (pages.isEmpty()) return emptyList()

        val detectedSystems = ArrayList<DetectedSystem>()
        for (page in pages.sortedBy { it.pageIndex }) {
            val staves = detectStaves(page)
            if (staves.isEmpty()) continue

            val systems = groupStavesIntoSystems(page, staves)
            for ((sysIdx, sysStaves) in systems.withIndex()) {
                val topY = sysStaves.minOf { it.topY }
                val bottomY = sysStaves.maxOf { it.bottomY }
                val leftX = sysStaves.minOf { it.leftX }
                val rightX = sysStaves.maxOf { it.rightX }
                if (rightX <= leftX + 4 || bottomY <= topY + 4) continue

                val barlines = detectInternalBarlines(page, leftX, rightX, topY, bottomY)
                detectedSystems.add(
                    DetectedSystem(
                        pageIndex = page.pageIndex,
                        systemIndex = sysIdx,
                        pageWidth = page.width,
                        pageHeight = page.height,
                        topY = topY,
                        bottomY = bottomY,
                        leftX = leftX,
                        rightX = rightX,
                        internalBarlines = barlines
                    )
                )
            }
        }

        if (detectedSystems.isEmpty()) return emptyList()

        // Compute fallback per-system measure count for systems without clear internal barlines
        val barlinedMeasures = detectedSystems.sumOf { sys ->
            if (sys.internalBarlines.isNotEmpty()) sys.internalBarlines.size + 1 else 0
        }
        val fallbackSystemsCount = detectedSystems.count { it.internalBarlines.isEmpty() }
        val fallbackMeasuresPerSystem = if (
            expectedMeasureCount != null &&
            expectedMeasureCount > barlinedMeasures &&
            fallbackSystemsCount > 0
        ) {
            max(1, ((expectedMeasureCount - barlinedMeasures).toDouble() / fallbackSystemsCount).roundToInt())
        } else {
            DEFAULT_MEASURES_PER_SYSTEM
        }

        val boxes = ArrayList<MeasureLayoutBox>()
        var measureNumber = 1

        for (sys in detectedSystems) {
            val topNorm = (sys.topY.toFloat() / sys.pageHeight).coerceIn(0f, 0.99f)
            val bottomNorm = (sys.bottomY.toFloat() / sys.pageHeight).coerceIn(topNorm + 0.005f, 1f)

            val boundariesX: List<Int> = if (sys.internalBarlines.isNotEmpty()) {
                buildList(sys.internalBarlines.size + 2) {
                    add(sys.leftX)
                    addAll(sys.internalBarlines)
                    add(sys.rightX)
                }
            } else {
                val count = fallbackMeasuresPerSystem.coerceAtLeast(1)
                val spanW = (sys.rightX - sys.leftX).toDouble()
                (0..count).map { i -> (sys.leftX + spanW * i / count).roundToInt() }
            }

            for (i in 0 until boundariesX.size - 1) {
                val x0 = boundariesX[i]
                val x1 = boundariesX[i + 1]
                if (x1 <= x0) continue

                val leftNorm = (x0.toFloat() / sys.pageWidth).coerceIn(0f, 0.995f)
                val rightNorm = (x1.toFloat() / sys.pageWidth).coerceIn(leftNorm + 0.002f, 1f)

                boxes.add(
                    MeasureLayoutBox(
                        measureNumber = measureNumber++,
                        pageIndex = sys.pageIndex,
                        systemIndex = sys.systemIndex,
                        leftNorm = leftNorm,
                        topNorm = topNorm,
                        rightNorm = rightNorm,
                        bottomNorm = bottomNorm
                    )
                )
            }
        }

        return boxes
    }

    private fun detectStaves(page: GrayscalePage): List<StaffBand> {
        val w = page.width
        val h = page.height
        val luma = page.luma
        val minDarkPixels = ceil(w * STAFF_LINE_MIN_WIDTH_RATIO).toInt().coerceAtLeast(8)

        // 1. Horizontal projection: find rows with long horizontal dark runs
        val staffLineRows = ArrayList<Triple<Int, Int, Int>>() // (y, minX, maxX)
        for (y in 0 until h) {
            val rowOffset = y * w
            var darkCount = 0
            var firstDark = -1
            var lastDark = -1
            for (x in 0 until w) {
                if ((luma[rowOffset + x].toInt() and 0xFF) < DARK_LUMA_THRESHOLD) {
                    darkCount++
                    if (firstDark == -1) firstDark = x
                    lastDark = x
                }
            }
            if (darkCount >= minDarkPixels && lastDark - firstDark >= minDarkPixels) {
                staffLineRows.add(Triple(y, firstDark, lastDark))
            }
        }

        if (staffLineRows.size < 5) return emptyList()

        // 2. Collapse consecutive dark rows (thick 2..3px lines) into distinct line centers
        data class LineCenter(val y: Int, val leftX: Int, val rightX: Int)

        val lineCenters = ArrayList<LineCenter>()
        var runStart = 0
        while (runStart < staffLineRows.size) {
            var runEnd = runStart
            var minX = staffLineRows[runStart].second
            var maxX = staffLineRows[runStart].third
            while (runEnd + 1 < staffLineRows.size &&
                staffLineRows[runEnd + 1].first - staffLineRows[runEnd].first <= 2
            ) {
                runEnd++
                minX = min(minX, staffLineRows[runEnd].second)
                maxX = max(maxX, staffLineRows[runEnd].third)
            }
            val centerY = (staffLineRows[runStart].first + staffLineRows[runEnd].first) / 2
            lineCenters.add(LineCenter(centerY, minX, maxX))
            runStart = runEnd + 1
        }

        if (lineCenters.size < 5) return emptyList()

        // 3. Group 5 evenly-spaced lines into individual staves
        val gaps = ArrayList<Int>(lineCenters.size)
        for (i in 1 until lineCenters.size) {
            val g = lineCenters[i].y - lineCenters[i - 1].y
            if (g in 2..(h / 10).coerceAtLeast(4)) {
                gaps.add(g)
            }
        }
        if (gaps.isEmpty()) return emptyList()
        gaps.sort()
        // Typical staff-line spacing is the lower quartile / small gap mode
        val typicalSpacing = gaps[gaps.size / 4].toDouble().coerceAtLeast(2.0)
        val maxIntraStaffGap = (typicalSpacing * 2.1).coerceAtLeast(4.0)

        val staves = ArrayList<StaffBand>()
        var i = 0
        while (i < lineCenters.size) {
            var j = i
            while (j + 1 < lineCenters.size &&
                (lineCenters[j + 1].y - lineCenters[j].y) <= maxIntraStaffGap
            ) {
                j++
            }
            val count = j - i + 1
            if (count >= 4) {
                // Split into groups of 5 if multiple staves sit closely together
                var subStart = i
                while (subStart + 4 <= j) {
                    val subEnd = min(subStart + 4, j)
                    val top = lineCenters[subStart].y
                    val bottom = lineCenters[subEnd].y
                    var minX = lineCenters[subStart].leftX
                    var maxX = lineCenters[subStart].rightX
                    for (k in subStart..subEnd) {
                        minX = min(minX, lineCenters[k].leftX)
                        maxX = max(maxX, lineCenters[k].rightX)
                    }
                    val spacing = (bottom - top).toDouble() / (subEnd - subStart).coerceAtLeast(1)
                    staves.add(StaffBand(top, bottom, minX, maxX, spacing))
                    subStart += 5
                }
            }
            i = j + 1
        }

        return staves
    }

    /**
     * Groups individual 5-line staves into vertical systems.
     * Adjacent staves are merged into the same system when a vertical barline/bracket
     * bridges the inter-staff gap continuously.
     */
    private fun groupStavesIntoSystems(
        page: GrayscalePage,
        staves: List<StaffBand>
    ): List<List<StaffBand>> {
        if (staves.size <= 1) return listOf(staves)

        val systems = ArrayList<MutableList<StaffBand>>()
        var current = mutableListOf(staves.first())
        systems.add(current)

        for (i in 1 until staves.size) {
            val prev = staves[i - 1]
            val next = staves[i]
            val gapTop = prev.bottomY + 1
            val gapBottom = next.topY - 1

            val bridged = if (gapBottom <= gapTop) {
                true
            } else {
                hasVerticalBridge(
                    page = page,
                    xStart = max(0, min(prev.leftX, next.leftX) - 6),
                    xEnd = min(page.width - 1, max(prev.rightX, next.rightX) + 6),
                    yStart = gapTop,
                    yEnd = gapBottom
                )
            }

            if (bridged) {
                current.add(next)
            } else {
                current = mutableListOf(next)
                systems.add(current)
            }
        }
        return systems
    }

    private fun hasVerticalBridge(
        page: GrayscalePage,
        xStart: Int,
        xEnd: Int,
        yStart: Int,
        yEnd: Int
    ): Boolean {
        val gapHeight = yEnd - yStart + 1
        if (gapHeight <= 1) return true
        val requiredDark = ceil(gapHeight * 0.75).toInt().coerceAtLeast(1)
        val w = page.width
        val luma = page.luma

        for (x in xStart..xEnd) {
            var dark = 0
            for (y in yStart..yEnd) {
                if ((luma[y * w + x].toInt() and 0xFF) < DARK_LUMA_THRESHOLD) {
                    dark++
                }
            }
            if (dark >= requiredDark) return true
        }
        return false
    }

    /**
     * Projects dark pixels vertically inside a system band to find system-spanning
     * internal barlines.
     */
    private fun detectInternalBarlines(
        page: GrayscalePage,
        leftX: Int,
        rightX: Int,
        topY: Int,
        bottomY: Int
    ): List<Int> {
        val sysHeight = (bottomY - topY + 1).coerceAtLeast(1)
        val sysWidth = (rightX - leftX + 1).coerceAtLeast(1)
        val requiredRows = ceil(sysHeight * BARLINE_MIN_HEIGHT_RATIO).toInt().coerceAtLeast(3)
        val w = page.width
        val luma = page.luma

        val edgeMargin = max(4, (sysWidth * 0.03).roundToInt())
        val scanStart = (leftX + edgeMargin).coerceAtMost(rightX)
        val scanEnd = (rightX - edgeMargin).coerceAtLeast(scanStart)

        val candidateCols = ArrayList<Int>()
        for (x in scanStart..scanEnd) {
            var darkRows = 0
            for (y in topY..bottomY) {
                if ((luma[y * w + x].toInt() and 0xFF) < DARK_LUMA_THRESHOLD) {
                    darkRows++
                }
            }
            if (darkRows >= requiredRows) {
                candidateCols.add(x)
            }
        }
        if (candidateCols.isEmpty()) return emptyList()

        // Cluster adjacent dark columns (double barlines or 2..3px thick lines)
        val minMeasureGap = max(8, (sysWidth * 0.04).roundToInt())
        val barlines = ArrayList<Int>()
        var i = 0
        while (i < candidateCols.size) {
            var j = i
            while (j + 1 < candidateCols.size && candidateCols[j + 1] - candidateCols[j] <= 4) {
                j++
            }
            val center = (candidateCols[i] + candidateCols[j]) / 2
            if (barlines.isEmpty() || center - barlines.last() >= minMeasureGap) {
                barlines.add(center)
            }
            i = j + 1
        }
        return barlines
    }
}
