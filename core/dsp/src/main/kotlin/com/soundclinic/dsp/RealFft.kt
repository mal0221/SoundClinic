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
    private val halfSize: Int = size ushr 1
    private val halfBitReversed: IntArray
    private val halfReal: FloatArray
    private val halfImag: FloatArray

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

        val half = halfSize
        val halfLog2 = (log2Size - 1).coerceAtLeast(0)
        halfBitReversed = IntArray(half)
        for (i in 0 until half) {
            var rev = 0
            var x = i
            for (b in 0 until halfLog2) {
                rev = (rev shl 1) or (x and 1)
                x = x ushr 1
            }
            halfBitReversed[i] = rev
        }

        cosTable = FloatArray(half)
        sinTable = FloatArray(half)
        val angleStep = 2.0 * PI / size.toDouble()
        for (k in 0 until half) {
            val angle = angleStep * k
            cosTable[k] = cos(angle).toFloat()
            sinTable[k] = (-sin(angle)).toFloat()
        }

        halfReal = FloatArray(half)
        halfImag = FloatArray(half)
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
     * without allocating on the heap, using packed N/2 real-input FFT.
     */
    fun magnitudeSpectrum(frame: FloatArray, window: FloatArray, outMag: FloatArray) {
        require(frame.size >= size) { "frame.size (${frame.size}) must be >= FFT size ($size)" }
        require(window.size == size) { "window.size (${window.size}) must equal FFT size ($size)" }
        val numBins = halfSize + 1
        require(outMag.size >= numBins) { "outMag.size (${outMag.size}) must be >= $numBins" }

        val hr = halfReal
        val hi = halfImag
        var j = 0
        for (m in 0 until halfSize) {
            hr[m] = frame[j] * window[j]
            hi[m] = frame[j + 1] * window[j + 1]
            j += 2
        }
        unpackRealSpectrumToMagnitudes(outMag)
    }

    /**
     * Computes one-sided magnitude spectrum directly from [pcm] centered or starting at [startIndex],
     * zero-padding out-of-bounds indices with zero heap allocations, using packed N/2 real-input FFT.
     */
    fun magnitudeSpectrumFromPcm(
        pcm: FloatArray,
        startIndex: Int,
        window: FloatArray,
        outMag: FloatArray
    ) {
        require(window.size == size) { "window.size (${window.size}) must equal FFT size ($size)" }
        val numBins = halfSize + 1
        require(outMag.size >= numBins) { "outMag.size (${outMag.size}) must be >= $numBins" }

        val hr = halfReal
        val hi = halfImag
        val pcmLen = pcm.size
        if (startIndex >= 0 && startIndex + size <= pcmLen) {
            var p = startIndex
            var w = 0
            for (m in 0 until halfSize) {
                hr[m] = pcm[p] * window[w]
                hi[m] = pcm[p + 1] * window[w + 1]
                p += 2
                w += 2
            }
        } else {
            var w = 0
            var srcIdx = startIndex
            for (m in 0 until halfSize) {
                val s0 = if (srcIdx in 0 until pcmLen) pcm[srcIdx] else 0f
                val s1 = if (srcIdx + 1 in 0 until pcmLen) pcm[srcIdx + 1] else 0f
                hr[m] = s0 * window[w]
                hi[m] = s1 * window[w + 1]
                srcIdx += 2
                w += 2
            }
        }
        unpackRealSpectrumToMagnitudes(outMag)
    }

    private fun unpackRealSpectrumToMagnitudes(outMag: FloatArray) {
        val mSize = halfSize
        val hr = halfReal
        val hi = halfImag
        if (mSize > 1) {
            for (i in 0 until mSize) {
                val j = halfBitReversed[i]
                if (i < j) {
                    val tr = hr[i]; hr[i] = hr[j]; hr[j] = tr
                    val ti = hi[i]; hi[i] = hi[j]; hi[j] = ti
                }
            }
            var halfLen = 1
            var step = mSize
            while (halfLen < mSize) {
                val len = halfLen shl 1
                var start = 0
                while (start < mSize) {
                    var twIdx = 0
                    for (j in 0 until halfLen) {
                        val iEven = start + j
                        val iOdd = iEven + halfLen
                        val wr = cosTable[twIdx]
                        val wi = sinTable[twIdx]
                        val orVal = hr[iOdd]
                        val oiVal = hi[iOdd]
                        val tr = wr * orVal - wi * oiVal
                        val ti = wr * oiVal + wi * orVal
                        val er = hr[iEven]
                        val ei = hi[iEven]
                        hr[iEven] = er + tr
                        hi[iEven] = ei + ti
                        hr[iOdd] = er - tr
                        hi[iOdd] = ei - ti
                        twIdx += step
                    }
                    start += len
                }
                halfLen = len
                step = step ushr 1
            }
        }

        val z0r = hr[0].toDouble()
        val z0i = hi[0].toDouble()
        outMag[0] = safeMagnitude(z0r + z0i, 0.0)
        outMag[mSize] = safeMagnitude(z0r - z0i, 0.0)

        val quarter = mSize ushr 1
        for (k in 1..quarter) {
            val mirror = mSize - k
            val ar = hr[k].toDouble()
            val ai = hi[k].toDouble()
            val br = hr[mirror].toDouble()
            val bi = -hi[mirror].toDouble()
            val er = 0.5 * (ar + br)
            val ei = 0.5 * (ai + bi)
            val orVal = 0.5 * (ai - bi)
            val oiVal = -0.5 * (ar - br)
            val wr = cosTable[k].toDouble()
            val wi = sinTable[k].toDouble()
            val wrO = wr * orVal - wi * oiVal
            val wiO = wr * oiVal + wi * orVal
            outMag[k] = safeMagnitude(er + wrO, ei + wiO)
            if (k < mirror) {
                outMag[mirror] = safeMagnitude(er - wrO, ei - wiO)
            }
        }
    }

    private fun safeMagnitude(re: Double, im: Double): Float {
        if (!re.isFinite() || !im.isFinite()) return 0f
        val magSq = re * re + im * im
        val mag = if (magSq.isFinite() && (magSq > 0.0 || (re == 0.0 && im == 0.0))) {
            kotlin.math.sqrt(magSq)
        } else {
            hypot(re, im)
        }
        return if (mag.isFinite()) {
            val f = mag.toFloat()
            if (f.isFinite()) f else Float.MAX_VALUE
        } else {
            0f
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
