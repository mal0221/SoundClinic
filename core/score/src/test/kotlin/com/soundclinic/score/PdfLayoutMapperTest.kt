package com.soundclinic.score

import com.soundclinic.model.MeasureInfo
import com.soundclinic.model.ScoreDocument
import com.soundclinic.model.ScoreFormat
import com.soundclinic.model.ScorePart
import com.soundclinic.model.TimeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfLayoutMapperTest {

    private fun createBlankWhitePage(pageIndex: Int, width: Int, height: Int): GrayscalePage =
        GrayscalePage(pageIndex, width, height, ByteArray(width * height) { 255.toByte() })

    private fun drawHorizontalLine(page: GrayscalePage, y: Int, xStart: Int, xEnd: Int, thickness: Int = 1) {
        for (dy in 0 until thickness) {
            val yy = y + dy
            if (yy !in 0 until page.height) continue
            for (x in xStart..xEnd) {
                if (x in 0 until page.width) {
                    page.luma[yy * page.width + x] = 20.toByte()
                }
            }
        }
    }

    private fun drawVerticalLine(page: GrayscalePage, x: Int, yStart: Int, yEnd: Int, thickness: Int = 2) {
        for (dx in 0 until thickness) {
            val xx = x + dx
            if (xx !in 0 until page.width) continue
            for (y in yStart..yEnd) {
                if (y in 0 until page.height) {
                    page.luma[y * page.width + xx] = 15.toByte()
                }
            }
        }
    }

    private fun drawSystem(
        page: GrayscalePage,
        topY: Int,
        staffCount: Int,
        staffLineSpacing: Int,
        interStaffGap: Int,
        leftX: Int,
        rightX: Int,
        internalBarlinesX: List<Int>
    ) {
        var y = topY
        var bottomY = topY
        for (s in 0 until staffCount) {
            for (line in 0 until 5) {
                drawHorizontalLine(page, y + line * staffLineSpacing, leftX, rightX, thickness = 1)
            }
            bottomY = y + 4 * staffLineSpacing
            y = bottomY + interStaffGap
        }
        // Outer left/right system barlines (bridges staves into one system!)
        drawVerticalLine(page, leftX, topY, bottomY, thickness = 2)
        drawVerticalLine(page, rightX, topY, bottomY, thickness = 2)
        for (bx in internalBarlinesX) {
            drawVerticalLine(page, bx, topY, bottomY, thickness = 2)
        }
    }

    @Test
    fun `detectFromRenderedPages skips cover page and detects exact systems and measure boxes`() {
        val width = 600
        val height = 800

        // Page 0: Title/cover page with no staves
        val coverPage = createBlankWhitePage(0, width, height)
        drawHorizontalLine(coverPage, 120, 220, 380, thickness = 3) // short decorative title underline

        // Page 1: 2 choral systems (each with 2 connected staves), 3 measures in sys 0 and 4 measures in sys 1
        val page1 = createBlankWhitePage(1, width, height)
        drawSystem(
            page = page1,
            topY = 80,
            staffCount = 2,
            staffLineSpacing = 8,
            interStaffGap = 36,
            leftX = 50,
            rightX = 550,
            internalBarlinesX = listOf(216, 383) // 3 measures
        )
        drawSystem(
            page = page1,
            topY = 420,
            staffCount = 2,
            staffLineSpacing = 8,
            interStaffGap = 36,
            leftX = 50,
            rightX = 550,
            internalBarlinesX = listOf(175, 300, 425) // 4 measures
        )

        // Page 2: 1 single-staff system with 2 measures
        val page2 = createBlankWhitePage(2, width, height)
        drawSystem(
            page = page2,
            topY = 120,
            staffCount = 1,
            staffLineSpacing = 10,
            interStaffGap = 0,
            leftX = 60,
            rightX = 540,
            internalBarlinesX = listOf(300) // 2 measures
        )

        val boxes = PdfLayoutMapper.detectFromRenderedPages(listOf(coverPage, page1, page2))

        assertEquals("Expected 3 + 4 + 2 = 9 measures", 9, boxes.size)
        assertEquals((1..9).toList(), boxes.map { it.measureNumber })

        // Cover page (index 0) must be skipped
        assertTrue(boxes.none { it.pageIndex == 0 })

        // Page 1: 2 systems (systemIndex 0 has 3 measures, systemIndex 1 has 4 measures)
        val p1Boxes = boxes.filter { it.pageIndex == 1 }
        assertEquals(7, p1Boxes.size)
        assertEquals(3, p1Boxes.count { it.systemIndex == 0 })
        assertEquals(4, p1Boxes.count { it.systemIndex == 1 })

        // Page 2: 1 system with 2 measures split near 0.5
        val p2Boxes = boxes.filter { it.pageIndex == 2 }
        assertEquals(2, p2Boxes.size)
        assertEquals(0.5f, p2Boxes[0].rightNorm, 0.02f)
        assertEquals(0.5f, p2Boxes[1].leftNorm, 0.02f)
    }

    @Test
    fun `detectFromRenderedPages falls back cleanly to evenly spaced boxes when no internal barlines exist`() {
        val page = createBlankWhitePage(0, 600, 400)
        drawSystem(
            page = page,
            topY = 100,
            staffCount = 1,
            staffLineSpacing = 10,
            interStaffGap = 0,
            leftX = 60,
            rightX = 540,
            internalBarlinesX = emptyList()
        )

        val boxes = PdfLayoutMapper.detectFromRenderedPages(listOf(page), expectedMeasureCount = 4)
        assertEquals(4, boxes.size)
        assertEquals(0.10f, boxes.first().leftNorm, 0.02f)
        assertEquals(0.90f, boxes.last().rightNorm, 0.02f)
    }

    @Test
    fun `mapFromMusicXml generates clean proportional grid when score has no explicit layout`() {
        val measures = (1..10).map { n ->
            MeasureInfo(
                number = n,
                startSec = (n - 1) * 2.0,
                durationSec = 2.0,
                timeSignature = TimeSignature(4, 4),
                tempoBpm = 120.0
            )
        }
        val doc = ScoreDocument(
            title = "Fallback Layout",
            format = ScoreFormat.MIDI,
            parts = listOf(ScorePart(id = "P1", name = "Lead", shortName = "L")),
            measures = measures,
            notes = emptyList(),
            totalDurationSec = 20.0,
            hasExplicitPageLayout = false
        )

        val boxes = PdfLayoutMapper.mapFromMusicXml(doc)
        assertEquals(10, boxes.size)
        assertEquals((1..10).toList(), boxes.map { it.measureNumber })
        assertTrue(boxes.all { it.leftNorm < it.rightNorm && it.topNorm < it.bottomNorm })
    }
}
