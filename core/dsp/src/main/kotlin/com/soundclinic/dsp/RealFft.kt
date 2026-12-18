package com.soundclinic.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Pure Kotlin Cooley-Tukey Radix-2 iterative FFT with precomputed bit-reversal and twiddle tables.
 *
 * All transforms execute in-place or via preallocated scratch arrays with zero heap allocations per call.
 * Note: [magnitudeSpectrum] mutates internal scratch buffers and is not thread-safe for concurrent calls
 * on the same [RealFft] instance.
 */
class RealFft(val size: Int) {

    private val log2Size: Int
    private val bitReversed: IntArray
    private val cosTable: FloatArray
    private val sinTable: FloatArray
    private val scratchReal: FloatArray
    private val scratchImag: FloatArray

    init {
        require(size >= 2 && (size and (size - 1)) == 0) {
            "FFT size must be a power of 2 >= 2, was $size"
        }
        log2Size = Integer.numberOfTrailingZeros(size)
        bitReversed = IntArray(size)
        for (i in 0 until size) {
            var rev = 0
            var x = i
            for (b in 0 until log2Size) {
                rev = (rev shl 1) or (x and 1)
                x = x ushr 1
            }
            bitReversed[i] = rev
        }

        val half = size ushr 1
        cosTable = FloatArray(half)
        sinTable = FloatArray(half)
        val angleStep = 2.0 * PI / size.toDouble()
        for (k in 0 until half) {
            val angle = angleStep * k
            cosTable[k] = cos(angle).toFloat()
            sinTable[k] = (-sin(angle)).toFloat()
        }

        scratchReal = FloatArray(size)
        scratchImag = FloatArray(size)
    }

    /**
     * Computes the in-place forward complex DFT of ([real], [imag]) with zero heap allocations.
     */
    fun fft(real: FloatArray, imag: FloatArray) {
        require(real.size == size) { "real.size (${real.size}) must equal FFT size ($size)" }
        require(imag.size == size) { "imag.size (${imag.size}) must equal FFT size ($size)" }

        for (i in 0 until size) {
            val j = bitReversed[i]
            if (i < j) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }

        var halfLen = 1
        var step = size ushr 1
        while (halfLen < size) {
            val len = halfLen shl 1
            var start = 0
            while (start < size) {
                var twIdx = 0
                for (j in 0 until halfLen) {
                    val iEven = start + j
                    val iOdd = iEven + halfLen
                    val wr = cosTable[twIdx]
                    val wi = sinTable[twIdx]
                    val orVal = real[iOdd]
                    val oiVal = imag[iOdd]
                    val tr = wr * orVal - wi * oiVal
                    val ti = wr * oiVal + wi * orVal
                    val er = real[iEven]
                    val ei = imag[iEven]
                    real[iEven] = er + tr
                    imag[iEven] = ei + ti
                    real[iOdd] = er - tr
                    imag[iOdd] = ei - ti
                    twIdx += step
                }
                start += len
            }
            halfLen = len
            step = step ushr 1
        }
    }

    /**
     * Applies [window] to [frame] and computes one-sided magnitude spectrum (`0..size/2`) into [outMag]
     * without allocating on the heap.
     */
    fun magnitudeSpectrum(frame: FloatArray, window: FloatArray, outMag: FloatArray) {
        require(frame.size >= size) { "frame.size (${frame.size}) must be >= FFT size ($size)" }
        require(window.size == size) { "window.size (${window.size}) must equal FFT size ($size)" }
        val numBins = (size ushr 1) + 1
        require(outMag.size >= numBins) { "outMag.size (${outMag.size}) must be >= $numBins" }

        for (i in 0 until size) {
            scratchReal[i] = frame[i] * window[i]
            scratchImag[i] = 0f
        }
        fft(scratchReal, scratchImag)
        for (k in 0 until numBins) {
            val mag = hypot(scratchReal[k].toDouble(), scratchImag[k].toDouble())
            outMag[k] = if (mag.isFinite()) {
                val f = mag.toFloat()
                if (f.isFinite()) f else Float.MAX_VALUE
            } else {
                0f
            }
        }
    }

    /**
     * Computes one-sided magnitude spectrum directly from [pcm] centered or starting at [startIndex],
     * zero-padding out-of-bounds indices with zero heap allocations.
     */
    fun magnitudeSpectrumFromPcm(
        pcm: FloatArray,
        startIndex: Int,
        window: FloatArray,
        outMag: FloatArray
    ) {
        require(window.size == size) { "window.size (${window.size}) must equal FFT size ($size)" }
        val numBins = (size ushr 1) + 1
        require(outMag.size >= numBins) { "outMag.size (${outMag.size}) must be >= $numBins" }

        val pcmLen = pcm.size
        if (startIndex >= 0 && startIndex + size <= pcmLen) {
            for (i in 0 until size) {
                scratchReal[i] = pcm[startIndex + i] * window[i]
                scratchImag[i] = 0f
            }
        } else {
            for (i in 0 until size) {
                val srcIdx = startIndex + i
                val s = if (srcIdx in 0 until pcmLen) pcm[srcIdx] else 0f
                scratchReal[i] = s * window[i]
                scratchImag[i] = 0f
            }
        }
        fft(scratchReal, scratchImag)
        for (k in 0 until numBins) {
            val mag = hypot(scratchReal[k].toDouble(), scratchImag[k].toDouble())
            outMag[k] = if (mag.isFinite()) {
                val f = mag.toFloat()
                if (f.isFinite()) f else Float.MAX_VALUE
            } else {
                0f
            }
        }
    }

    companion object {
        /**
         * Generates a periodic Hann window of length [size] (`w[n] = 0.5 * (1 - cos(2*pi*n/size))`).
         */
        fun periodicHannWindow(size: Int): FloatArray {
            require(size > 0) { "Window size must be > 0, was $size" }
            val window = FloatArray(size)
            val twoPiOverN = 2.0 * PI / size.toDouble()
            for (n in 0 until size) {
                window[n] = (0.5 * (1.0 - cos(twoPiOverN * n))).toFloat()
            }
            return window
        }
    }
}
