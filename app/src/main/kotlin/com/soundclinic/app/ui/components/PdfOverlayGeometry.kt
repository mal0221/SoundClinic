package com.soundclinic.app.ui.components

import com.soundclinic.model.MeasureLayoutBox

/**
 * Pure JVM-testable pixel rectangle used for PDF page rendering and hit-testing.
 */
data class PixelRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float
        get() = (right - left).coerceAtLeast(0f)

    val height: Float
        get() = (bottom - top).coerceAtLeast(0f)

    fun contains(x: Float, y: Float): Boolean =
        x >= left && x <= right && y >= top && y <= bottom
}

/**
 * Pure normalized-coordinate mapper and hit-tester for [PdfOverlayViewer].
 */
object PdfOverlayGeometry {

    /**
     * Computes the aspect-fitted display rectangle of a bitmap inside a viewport container.
     */
    fun computeImageDisplayRect(
        containerWidth: Float,
        containerHeight: Float,
        bitmapWidth: Int,
        bitmapHeight: Int
    ): PixelRect {
        if (!containerWidth.isFinite() || !containerHeight.isFinite() ||
            containerWidth <= 0f || containerHeight <= 0f ||
            bitmapWidth <= 0 || bitmapHeight <= 0
        ) {
            return PixelRect(0f, 0f, 0f, 0f)
        }
        val bitmapAspect = bitmapWidth.toFloat() / bitmapHeight.toFloat()
        val containerAspect = containerWidth / containerHeight
        return if (bitmapAspect > containerAspect) {
            val drawWidth = containerWidth
            val drawHeight = drawWidth / bitmapAspect
            val top = (containerHeight - drawHeight) * 0.5f
            PixelRect(0f, top, drawWidth, top + drawHeight)
        } else {
            val drawHeight = containerHeight
            val drawWidth = drawHeight * bitmapAspect
            val left = (containerWidth - drawWidth) * 0.5f
            PixelRect(left, 0f, left + drawWidth, drawHeight)
        }
    }

    /**
     * Maps a normalized [MeasureLayoutBox] (`0f..1f`) onto pixel coordinates inside [imageRect].
     */
    fun toPixelRect(box: MeasureLayoutBox, imageRect: PixelRect): PixelRect =
        PixelRect(
            left = imageRect.left + box.leftNorm * imageRect.width,
            top = imageRect.top + box.topNorm * imageRect.height,
            right = imageRect.left + box.rightNorm * imageRect.width,
            bottom = imageRect.top + box.bottomNorm * imageRect.height
        )

    /**
     * Returns the [MeasureLayoutBox] on the current page containing tap `(tapX, tapY)`,
     * or `null` if no measure box was hit. If overlapping boxes exist, prefers the smallest area.
     */
    fun hitTestBox(
        boxes: List<MeasureLayoutBox>,
        tapX: Float,
        tapY: Float,
        imageRect: PixelRect
    ): MeasureLayoutBox? {
        if (boxes.isEmpty() || imageRect.width <= 0f || imageRect.height <= 0f) return null
        if (!imageRect.contains(tapX, tapY)) return null

        var matched: MeasureLayoutBox? = null
        var smallestArea = Float.MAX_VALUE
        for (box in boxes) {
            val rect = toPixelRect(box, imageRect)
            if (rect.contains(tapX, tapY)) {
                val area = rect.width * rect.height
                if (area < smallestArea) {
                    smallestArea = area
                    matched = box
                }
            }
        }
        return matched
    }
}
