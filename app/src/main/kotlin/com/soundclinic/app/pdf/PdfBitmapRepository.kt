package com.soundclinic.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Grayscale luminance image extracted from a rendered PDF score page for downstream
 * staff/system/measure layout detection without introducing a `:core:score` dependency.
 */
data class GrayscalePageData(
    val pageIndex: Int,
    val width: Int,
    val height: Int,
    val luma: ByteArray
) {
    init {
        require(pageIndex >= 0) { "GrayscalePageData.pageIndex must be >= 0, was $pageIndex" }
        require(width > 0) { "GrayscalePageData.width must be > 0, was $width" }
        require(height > 0) { "GrayscalePageData.height must be > 0, was $height" }
        require(luma.size == width * height) {
            "GrayscalePageData.luma size (${luma.size}) must equal width * height (${width * height})"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GrayscalePageData) return false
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
 * Thread-safe ([Mutex]-guarded) wrapper around Android [PdfRenderer] with a bounded [LruCache]
 * of rendered page bitmaps and grayscale luminance extraction for PDF-only layout detection.
 */
class PdfBitmapRepository(
    maxCachedPages: Int = DEFAULT_MAX_CACHED_PAGES
) {
    init {
        require(maxCachedPages >= 1) { "maxCachedPages must be >= 1, was $maxCachedPages" }
    }

    private val mutex = Mutex()
    private val bitmapCache = LruCache<String, Bitmap>(maxCachedPages)
    private val cachedPageCount = AtomicInteger(0)

    private var fileDescriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null

    /** Total pages in the currently open PDF, or `0` if no document is open. */
    val pageCount: Int
        get() = cachedPageCount.get()

    /**
     * Opens a PDF document from an Android [Uri] and returns its page count.
     * Any previously opened PDF document is closed safely first.
     */
    suspend fun open(context: Context, uri: Uri): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            closeLocked()
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IllegalArgumentException("Unable to open PDF URI: $uri")
            openFromDescriptorLocked(pfd)
        }
    }

    /**
     * Opens a local PDF [File] and returns its page count.
     * Any previously opened PDF document is closed safely first.
     */
    suspend fun openFile(file: File): Int = withContext(Dispatchers.IO) {
        require(file.exists() && file.isFile) {
            "PDF file does not exist or is not a file: ${file.absolutePath}"
        }
        mutex.withLock {
            closeLocked()
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            openFromDescriptorLocked(pfd)
        }
    }

    /**
     * Renders [pageIndex] at [targetWidthPx] onto an opaque white background using
     * [PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY], returning a cached [Bitmap] when available.
     */
    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap = withContext(Dispatchers.IO) {
        require(targetWidthPx > 0) { "targetWidthPx must be > 0, was $targetWidthPx" }

        mutex.withLock {
            val activeRenderer = requireRendererLocked()
            require(pageIndex in 0 until activeRenderer.pageCount) {
                "pageIndex ($pageIndex) out of bounds for pageCount (${activeRenderer.pageCount})"
            }

            val cacheKey = "$pageIndex@$targetWidthPx"
            bitmapCache.get(cacheKey)?.let { cached ->
                if (!cached.isRecycled) return@withLock cached
            }

            val rendered = renderPageBitmapLocked(activeRenderer, pageIndex, targetWidthPx)
            bitmapCache.put(cacheKey, rendered)
            rendered
        }
    }

    /**
     * Extracts 8-bit grayscale luminance (`0..255` unsigned bytes) for [pageIndex] at
     * [targetWidthPx] without evicting display bitmaps from the page cache.
     */
    suspend fun extractGrayscaleLuma(
        pageIndex: Int,
        targetWidthPx: Int = DEFAULT_LUMA_WIDTH_PX
    ): GrayscalePageData = withContext(Dispatchers.IO) {
        require(targetWidthPx > 0) { "targetWidthPx must be > 0, was $targetWidthPx" }

        mutex.withLock {
            val activeRenderer = requireRendererLocked()
            require(pageIndex in 0 until activeRenderer.pageCount) {
                "pageIndex ($pageIndex) out of bounds for pageCount (${activeRenderer.pageCount})"
            }

            val tempBitmap = renderPageBitmapLocked(activeRenderer, pageIndex, targetWidthPx)
            try {
                val width = tempBitmap.width
                val height = tempBitmap.height
                val pixelCount = width * height
                val argb = IntArray(pixelCount)
                tempBitmap.getPixels(argb, 0, width, 0, 0, width, height)

                val luma = ByteArray(pixelCount)
                for (i in 0 until pixelCount) {
                    val px = argb[i]
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    // ITU-R BT.601 fixed-point luma approximation: 0.299R + 0.587G + 0.114B
                    luma[i] = ((77 * r + 150 * g + 29 * b) ushr 8).toByte()
                }
                GrayscalePageData(
                    pageIndex = pageIndex,
                    width = width,
                    height = height,
                    luma = luma
                )
            } finally {
                // Local temporary bitmap never escapes to UI, so immediate recycling is safe.
                tempBitmap.recycle()
            }
        }
    }

    /**
     * Closes the active [PdfRenderer] and [ParcelFileDescriptor] and clears cached bitmaps.
     * Runs under [NonCancellable] so native handles are never leaked when invoked from a
     * cancelling coroutine's `finally` block.
     */
    suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            closeLocked()
        }
    }

    /**
     * Non-suspending cleanup helper suitable for `ViewModel.onCleared()`.
     */
    fun closeBlocking() {
        runBlocking(Dispatchers.IO) {
            close()
        }
    }

    /** Returns a [Closeable] view that delegates to [closeBlocking]. */
    fun asCloseable(): Closeable = Closeable { closeBlocking() }

    private fun openFromDescriptorLocked(pfd: ParcelFileDescriptor): Int {
        return try {
            val newRenderer = PdfRenderer(pfd)
            fileDescriptor = pfd
            renderer = newRenderer
            val count = newRenderer.pageCount
            cachedPageCount.set(count)
            count
        } catch (e: Exception) {
            runCatching { pfd.close() }
            throw e
        }
    }

    private fun renderPageBitmapLocked(
        activeRenderer: PdfRenderer,
        pageIndex: Int,
        targetWidthPx: Int
    ): Bitmap {
        activeRenderer.openPage(pageIndex).use { page ->
            val aspectRatio = if (page.width > 0) {
                page.height.toDouble() / page.width.toDouble()
            } else {
                1.0
            }
            val targetHeightPx = (targetWidthPx.toDouble() * aspectRatio)
                .roundToInt()
                .coerceAtLeast(1)

            val bitmap = Bitmap.createBitmap(targetWidthPx, targetHeightPx, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bitmap
        }
    }

    private fun requireRendererLocked(): PdfRenderer =
        renderer ?: throw IllegalStateException("PdfBitmapRepository is not open")

    private fun closeLocked() {
        bitmapCache.evictAll()
        cachedPageCount.set(0)
        val activeRenderer = renderer
        val activePfd = fileDescriptor
        renderer = null
        fileDescriptor = null
        runCatching { activeRenderer?.close() }
        runCatching { activePfd?.close() }
    }

    companion object {
        const val DEFAULT_MAX_CACHED_PAGES: Int = 4
        const val DEFAULT_LUMA_WIDTH_PX: Int = 600
    }
}
