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
 * Immutable zoom & pan transform state for [PdfOverlayViewer].
 * Valid zoom range is `1.0f..3.0f` with finite viewport-clamped pan offsets.
 */
data class PdfViewportTransform(
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f
)

/**
 * Pure normalized-coordinate mapper, zoom/pan transformer, and hit-tester for [PdfOverlayViewer].
 */
object PdfOverlayGeometry {

    const val MIN_ZOOM: Float = 1.0f
    const val MAX_ZOOM: Float = 3.0f
    val ZOOM_STEPS: List<Float> = listOf(1.0f, 1.5f, 2.0f, 2.5f, 3.0f)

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
     * Clamps [zoom] to `[MIN_ZOOM..MAX_ZOOM]` and clamps `[panX, panY]` so the zoomed PDF
     * stays cleanly bounded inside the container. At `zoom == 1.0f` (or non-finite inputs),
     * pan resets deterministically to `(0f, 0f)`.
     */
    fun clampPan(
        containerWidth: Float,
        containerHeight: Float,
        baseImageRect: PixelRect,
        zoom: Float,
        panX: Float,
        panY: Float
    ): PdfViewportTransform {
        val safeZoom = if (zoom.isFinite()) zoom.coerceIn(MIN_ZOOM, MAX_ZOOM) else MIN_ZOOM
        if (safeZoom <= MIN_ZOOM + 1e-4f) {
            return PdfViewportTransform(zoom = MIN_ZOOM, panX = 0f, panY = 0f)
        }
        if (!containerWidth.isFinite() || !containerHeight.isFinite() ||
            containerWidth <= 0f || containerHeight <= 0f ||
            !baseImageRect.left.isFinite() || !baseImageRect.top.isFinite() ||
            !baseImageRect.right.isFinite() || !baseImageRect.bottom.isFinite()
        ) {
            return PdfViewportTransform(zoom = safeZoom, panX = 0f, panY = 0f)
        }

        val safePanX = if (panX.isFinite()) panX else 0f
        val safePanY = if (panY.isFinite()) panY else 0f
        val maxPanX = ((baseImageRect.width * safeZoom - containerWidth) * 0.5f).coerceAtLeast(0f)
        val maxPanY = ((baseImageRect.height * safeZoom - containerHeight) * 0.5f).coerceAtLeast(0f)

        return PdfViewportTransform(
            zoom = safeZoom,
            panX = safePanX.coerceIn(-maxPanX, maxPanX),
            panY = safePanY.coerceIn(-maxPanY, maxPanY)
        )
    }

    /**
     * Applies [transform] (zoom around viewport center + clamped pan offset) to [baseRect],
     * returning the exact transformed pixel display rectangle for rendering and hit-testing.
     */
    fun applyTransform(
        baseRect: PixelRect,
        containerWidth: Float,
        containerHeight: Float,
        transform: PdfViewportTransform
    ): PixelRect {
        if (!containerWidth.isFinite() || !containerHeight.isFinite() ||
            containerWidth <= 0f || containerHeight <= 0f ||
            !baseRect.left.isFinite() || !baseRect.top.isFinite() ||
            !baseRect.right.isFinite() || !baseRect.bottom.isFinite() ||
            baseRect.width <= 0f || baseRect.height <= 0f
        ) {
            return PixelRect(0f, 0f, 0f, 0f)
        }
        val clamped = clampPan(
            containerWidth = containerWidth,
            containerHeight = containerHeight,
            baseImageRect = baseRect,
            zoom = transform.zoom,
            panX = transform.panX,
            panY = transform.panY
        )
        val cx = containerWidth * 0.5f
        val cy = containerHeight * 0.5f
        val z = clamped.zoom
        return PixelRect(
            left = cx + (baseRect.left - cx) * z + clamped.panX,
            top = cy + (baseRect.top - cy) * z + clamped.panY,
            right = cx + (baseRect.right - cx) * z + clamped.panX,
            bottom = cy + (baseRect.bottom - cy) * z + clamped.panY
        )
    }

    /** Returns the next zoom step higher than [currentZoom] from [ZOOM_STEPS]. */
    fun nextZoomIn(currentZoom: Float): Float {
        val safe = if (currentZoom.isFinite()) currentZoom.coerceIn(MIN_ZOOM, MAX_ZOOM) else MIN_ZOOM
        return ZOOM_STEPS.firstOrNull { it > safe + 0.01f } ?: MAX_ZOOM
    }

    /** Returns the next zoom step lower than [currentZoom] from [ZOOM_STEPS]. */
    fun nextZoomOut(currentZoom: Float): Float {
        val safe = if (currentZoom.isFinite()) currentZoom.coerceIn(MIN_ZOOM, MAX_ZOOM) else MIN_ZOOM
        return ZOOM_STEPS.lastOrNull { it < safe - 0.01f } ?: MIN_ZOOM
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
        if (boxes.isEmpty() || !tapX.isFinite() || !tapY.isFinite() ||
            imageRect.width <= 0f || imageRect.height <= 0f
        ) {
            return null
        }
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
