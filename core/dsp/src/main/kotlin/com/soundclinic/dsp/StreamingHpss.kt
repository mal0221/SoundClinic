package com.soundclinic.dsp

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Low-memory streaming Harmonic-Percussive Source Separation (HPSS) via a sliding bin-major ring buffer.
 *
 * Maintains [temporalKernel] spectral frames over `[minBin..maxBin]`, computing temporal median `H`
 * across frames and spectral median `P` across [spectralKernel] adjacent frequency bins using
 * allocation-free selection, then applying Wiener soft masks:
 * `harmMag = mag * H^2 / (H^2 + P^2 + eps)` and `percMag = mag * P^2 / (H^2 + P^2 + eps)`.
 */
class StreamingHpss(
    val minBin: Int,
    val maxBin: Int,
    val temporalKernel: Int,
    val spectralKernel: Int
) {
    val binCount: Int = maxBin - minBin + 1

    private val halfT: Int = temporalKernel / 2
    private val halfF: Int = spectralKernel / 2

    // Bin-major ring buffer: ring[localBin * temporalKernel + slot] keeps temporal frames contiguous in memory.
    private val ring: FloatArray = FloatArray(binCount * temporalKernel)
    private val centerFrame: FloatArray = FloatArray(binCount)
    private val scratchTemporal: FloatArray = FloatArray(temporalKernel)
    private val scratchSpectral: FloatArray = FloatArray(spectralKernel)

    private var totalPushed: Int = 0
    private var nextEmitLogical: Int = 0

    init {
        require(minBin >= 0) { "minBin must be >= 0, was $minBin" }
        require(maxBin >= minBin) { "maxBin ($maxBin) must be >= minBin ($minBin)" }
        require(temporalKernel >= 1 && (temporalKernel and 1) == 1) {
            "temporalKernel must be a positive odd integer, was $temporalKernel"
        }
        require(spectralKernel >= 1 && (spectralKernel and 1) == 1) {
            "spectralKernel must be a positive odd integer, was $spectralKernel"
        }
    }

    /** Clears ring-buffer state so this instance can process a new audio stream. */
    fun reset() {
        ring.fill(0f)
        centerFrame.fill(0f)
        totalPushed = 0
        nextEmitLogical = 0
    }

    /**
     * Pushes a magnitude spectrum frame (must cover at least `0..maxBin`) into the ring buffer.
     *
     * Once the warm-up latency of `temporalKernel / 2` frames is reached, emits the separated center
     * frame into `[minBin..maxBin]` of [outHarm] and/or [outPerc] (either may be null if unneeded)
     * and returns `true`. Returns `false` during initial warm-up.
     */
    fun pushFrame(
        magSpectrum: FloatArray,
        outHarm: FloatArray? = null,
        outPerc: FloatArray? = null
    ): Boolean {
        require(magSpectrum.size > maxBin) {
            "magSpectrum.size (${magSpectrum.size}) must be > maxBin ($maxBin)"
        }
        val slot = totalPushed % temporalKernel
        var ringBase = slot
        for (b in 0 until binCount) {
            val raw = magSpectrum[minBin + b]
            ring[ringBase] = if (raw.isFinite() && raw >= 0f) raw else 0f
            ringBase += temporalKernel
        }
        totalPushed++

        if (totalPushed > halfT) {
            emitLogicalFrame(nextEmitLogical, outHarm, outPerc)
            nextEmitLogical++
            return true
        }
        return false
    }

    /**
     * Emits the next trailing buffered frame after all input frames have been pushed.
     * Returns `true` if a frame was emitted, or `false` when all pushed frames have been drained.
     */
    fun flushNext(
        outHarm: FloatArray? = null,
        outPerc: FloatArray? = null
    ): Boolean {
        if (nextEmitLogical >= totalPushed) {
            return false
        }
        emitLogicalFrame(nextEmitLogical, outHarm, outPerc)
        nextEmitLogical++
        return true
    }

    private fun emitLogicalFrame(
        centerLogical: Int,
        outHarm: FloatArray?,
        outPerc: FloatArray?
    ) {
        if (outHarm == null && outPerc == null) return
        val centerSlot = centerLogical % temporalKernel
        val winStart = (centerLogical - halfT).coerceAtLeast(0)
        val winEnd = (centerLogical + halfT).coerceAtMost(totalPushed - 1)
        val validTemporalCount = winEnd - winStart + 1

        var framePeak = 0f
        var ringIdx = centerSlot
        for (b in 0 until binCount) {
            val v = ring[ringIdx]
            centerFrame[b] = v
            if (v > framePeak) framePeak = v
            ringIdx += temporalKernel
        }

        if (framePeak <= SILENCE_EPS) {
            if (outHarm != null) {
                for (b in 0 until binCount) outHarm[minBin + b] = 0f
            }
            if (outPerc != null) {
                for (b in 0 until binCount) outPerc[minBin + b] = 0f
            }
            return
        }

        val fullTemporal = validTemporalCount == temporalKernel
        val fullStartSlot = winStart % temporalKernel

        for (b in 0 until binCount) {
            val mag = centerFrame[b]
            if (mag <= SILENCE_EPS) {
                if (outHarm != null) outHarm[minBin + b] = 0f
                if (outPerc != null) outPerc[minBin + b] = 0f
                continue
            }

            // 1. Temporal median H across frames at bin b
            val binBase = b * temporalKernel
            if (fullTemporal) {
                System.arraycopy(ring, binBase, scratchTemporal, 0, temporalKernel)
            } else {
                var s = fullStartSlot
                for (i in 0 until validTemporalCount) {
                    scratchTemporal[i] = ring[binBase + s]
                    s++
                    if (s == temporalKernel) s = 0
                }
            }
            val h = medianInPlace(scratchTemporal, validTemporalCount)

            // 2. Spectral median P across neighboring bins in center frame
            val fStart = (b - halfF).coerceAtLeast(0)
            val fEnd = (b + halfF).coerceAtMost(binCount - 1)
            val validSpectralCount = fEnd - fStart + 1
            System.arraycopy(centerFrame, fStart, scratchSpectral, 0, validSpectralCount)
            val p = medianInPlace(scratchSpectral, validSpectralCount)

            // 3. Wiener soft masks (Double precision avoids Float^2 overflow on extreme amplitudes)
            val hD = if (h.isFinite() && h >= 0f) h.toDouble() else 0.0
            val pD = if (p.isFinite() && p >= 0f) p.toDouble() else 0.0
            val h2 = hD * hD
            val p2 = pD * pD
            val denom = h2 + p2 + WIENER_EPS.toDouble()
            val invDenom = if (denom.isFinite() && denom > 0.0) 1.0 / denom else 0.0
            val magD = if (mag.isFinite() && mag >= 0f) mag.toDouble() else 0.0
            if (outHarm != null) {
                val harmMask = if (h2.isFinite()) h2 * invDenom else 0.0
                val v = (magD * harmMask).toFloat()
                outHarm[minBin + b] = if (v.isFinite()) v else 0f
            }
            if (outPerc != null) {
                val percMask = if (p2.isFinite()) p2 * invDenom else 0.0
                val v = (magD * percMask).toFloat()
                outPerc[minBin + b] = if (v.isFinite()) v else 0f
            }
        }
    }

    companion object {
        private const val WIENER_EPS = 1e-12f
        private const val SILENCE_EPS = 1e-10f

        const val PITCH_TEMPORAL_KERNEL = 17
        const val PITCH_SPECTRAL_KERNEL = 17
        const val PITCH_MIN_HZ = 55.0
        const val PITCH_MAX_HZ = 4180.0

        const val ONSET_TEMPORAL_KERNEL = 9
        const val ONSET_SPECTRAL_KERNEL = 9
        const val ONSET_MIN_HZ = 125.0
        const val ONSET_MAX_HZ = 8000.0

        /**
         * Creates the pitch-branch HPSS (`L_t = 17, L_f = 17` over `55 Hz..4180 Hz`).
         */
        fun forPitchBranch(fftSize: Int = 4096, sampleRate: Int = 16000): StreamingHpss {
            val binHz = sampleRate.toDouble() / fftSize.toDouble()
            val minBin = floor(PITCH_MIN_HZ / binHz).toInt().coerceAtLeast(1)
            val maxBin = ceil(PITCH_MAX_HZ / binHz).toInt().coerceAtMost(fftSize / 2)
            return StreamingHpss(minBin, maxBin, PITCH_TEMPORAL_KERNEL, PITCH_SPECTRAL_KERNEL)
        }

        /**
         * Creates the onset-branch HPSS (`L_t = 9, L_f = 9` over `125 Hz..8000 Hz`).
         */
        fun forOnsetBranch(fftSize: Int = 1024, sampleRate: Int = 16000): StreamingHpss {
            val binHz = sampleRate.toDouble() / fftSize.toDouble()
            val minBin = floor(ONSET_MIN_HZ / binHz).toInt().coerceAtLeast(1)
            val maxBin = ceil(ONSET_MAX_HZ / binHz).toInt().coerceAtMost(fftSize / 2)
            return StreamingHpss(minBin, maxBin, ONSET_TEMPORAL_KERNEL, ONSET_SPECTRAL_KERNEL)
        }

        /**
         * Allocation-free exact median on `arr[0 until count]`.
         * Uses branchless sorting primitives for `count == 9` and iterative QuickSelect otherwise.
         */
        internal fun medianInPlace(arr: FloatArray, count: Int): Float {
            return when (count) {
                0 -> 0f
                1 -> arr[0]
                2 -> (0.5 * (arr[0].toDouble() + arr[1].toDouble())).toFloat()
                3 -> median3(arr[0], arr[1], arr[2])
                9 -> median9(arr)
                17 -> median17(arr)
                else -> quickSelectKth(arr, count, count ushr 1)
            }
        }

        private fun median3(x0: Float, x1: Float, x2: Float): Float {
            val a = min(x0, x1)
            val b = max(x0, x1)
            return max(a, min(b, x2))
        }

        /**
         * Exact 19-compare-swap 3x3 median network (Paeth 1990) with zero loops or branches.
         */
        private fun median9(a: FloatArray): Float {
            var x0 = a[0]; var x1 = a[1]; var x2 = a[2]
            var x3 = a[3]; var x4 = a[4]; var x5 = a[5]
            var x6 = a[6]; var x7 = a[7]; var x8 = a[8]

            // Sort each 3-element row
            var t = min(x0, x1); x1 = max(x0, x1); x0 = t
            t = min(x1, x2); x2 = max(x1, x2); x1 = t
            t = min(x0, x1); x1 = max(x0, x1); x0 = t

            t = min(x3, x4); x4 = max(x3, x4); x3 = t
            t = min(x4, x5); x5 = max(x4, x5); x4 = t
            t = min(x3, x4); x4 = max(x3, x4); x3 = t

            t = min(x6, x7); x7 = max(x6, x7); x6 = t
            t = min(x7, x8); x8 = max(x7, x8); x7 = t
            t = min(x6, x7); x7 = max(x6, x7); x6 = t

            // Max of col 0, median of col 1, min of col 2
            val maxCol0 = max(x0, max(x3, x6))
            val medCol1 = median3(x1, x4, x7)
            val minCol2 = min(x2, min(x5, x8))

            return median3(maxCol0, medCol1, minCol2)
        }

        /**
         * Branchless 70-compare-swap Batcher odd-even median network for 17 elements,
         * pruned to wires affecting index 8 (verified across all 2^17 binary inputs).
         */
        private fun median17(a: FloatArray): Float {
            var x0 = a[0]; var x1 = a[1]; var x2 = a[2]; var x3 = a[3]
            var x4 = a[4]; var x5 = a[5]; var x6 = a[6]; var x7 = a[7]
            var x8 = a[8]; var x9 = a[9]; var x10 = a[10]; var x11 = a[11]
            var x12 = a[12]; var x13 = a[13]; var x14 = a[14]; var x15 = a[15]
            var x16 = a[16]

            var t: Float
            t = min(x0, x1); x1 = max(x0, x1); x0 = t; t = min(x2, x3); x3 = max(x2, x3); x2 = t
            t = min(x4, x5); x5 = max(x4, x5); x4 = t; t = min(x6, x7); x7 = max(x6, x7); x6 = t
            t = min(x8, x9); x9 = max(x8, x9); x8 = t; t = min(x10, x11); x11 = max(x10, x11); x10 = t
            t = min(x12, x13); x13 = max(x12, x13); x12 = t; t = min(x14, x15); x15 = max(x14, x15); x14 = t
            t = min(x0, x2); x2 = max(x0, x2); x0 = t; t = min(x1, x3); x3 = max(x1, x3); x1 = t
            t = min(x4, x6); x6 = max(x4, x6); x4 = t; t = min(x5, x7); x7 = max(x5, x7); x5 = t
            t = min(x8, x10); x10 = max(x8, x10); x8 = t; t = min(x9, x11); x11 = max(x9, x11); x9 = t
            t = min(x12, x14); x14 = max(x12, x14); x12 = t; t = min(x13, x15); x15 = max(x13, x15); x13 = t
            t = min(x1, x2); x2 = max(x1, x2); x1 = t; t = min(x5, x6); x6 = max(x5, x6); x5 = t
            t = min(x9, x10); x10 = max(x9, x10); x9 = t; t = min(x13, x14); x14 = max(x13, x14); x13 = t
            t = min(x0, x4); x4 = max(x0, x4); x0 = t; t = min(x1, x5); x5 = max(x1, x5); x1 = t
            t = min(x2, x6); x6 = max(x2, x6); x2 = t; t = min(x3, x7); x7 = max(x3, x7); x3 = t
            t = min(x8, x12); x12 = max(x8, x12); x8 = t; t = min(x9, x13); x13 = max(x9, x13); x9 = t
            t = min(x10, x14); x14 = max(x10, x14); x10 = t; t = min(x11, x15); x15 = max(x11, x15); x11 = t
            t = min(x2, x4); x4 = max(x2, x4); x2 = t; t = min(x3, x5); x5 = max(x3, x5); x3 = t
            t = min(x10, x12); x12 = max(x10, x12); x10 = t; t = min(x11, x13); x13 = max(x11, x13); x11 = t
            t = min(x1, x2); x2 = max(x1, x2); x1 = t; t = min(x3, x4); x4 = max(x3, x4); x3 = t
            t = min(x5, x6); x6 = max(x5, x6); x5 = t; t = min(x9, x10); x10 = max(x9, x10); x9 = t
            t = min(x11, x12); x12 = max(x11, x12); x11 = t; t = min(x13, x14); x14 = max(x13, x14); x13 = t
            t = min(x0, x8); x8 = max(x0, x8); x0 = t; t = min(x1, x9); x9 = max(x1, x9); x1 = t
            t = min(x2, x10); x10 = max(x2, x10); x2 = t; t = min(x3, x11); x11 = max(x3, x11); x3 = t
            t = min(x4, x12); x12 = max(x4, x12); x4 = t; t = min(x5, x13); x13 = max(x5, x13); x5 = t
            t = min(x6, x14); x14 = max(x6, x14); x6 = t; t = min(x7, x15); x15 = max(x7, x15); x7 = t
            t = min(x4, x8); x8 = max(x4, x8); x4 = t; t = min(x5, x9); x9 = max(x5, x9); x5 = t
            t = min(x6, x10); x10 = max(x6, x10); x6 = t; t = min(x7, x11); x11 = max(x7, x11); x7 = t
            t = min(x2, x4); x4 = max(x2, x4); x2 = t; t = min(x3, x5); x5 = max(x3, x5); x3 = t
            t = min(x6, x8); x8 = max(x6, x8); x6 = t; t = min(x7, x9); x9 = max(x7, x9); x7 = t
            t = min(x10, x12); x12 = max(x10, x12); x10 = t; t = min(x11, x13); x13 = max(x11, x13); x11 = t
            t = min(x3, x4); x4 = max(x3, x4); x3 = t; t = min(x5, x6); x6 = max(x5, x6); x5 = t
            t = min(x7, x8); x8 = max(x7, x8); x7 = t; t = min(x9, x10); x10 = max(x9, x10); x9 = t
            t = min(x11, x12); x12 = max(x11, x12); x11 = t; t = min(x0, x16); x16 = max(x0, x16); x0 = t
            t = min(x8, x16); x16 = max(x8, x16); x8 = t; t = min(x4, x8); x8 = max(x4, x8); x4 = t
            t = min(x5, x9); x9 = max(x5, x9); x5 = t; t = min(x6, x10); x10 = max(x6, x10); x6 = t
            t = min(x7, x11); x11 = max(x7, x11); x7 = t; t = min(x6, x8); x8 = max(x6, x8); x6 = t
            t = min(x7, x9); x9 = max(x7, x9); x7 = t; t = min(x7, x8); x8 = max(x7, x8); x7 = t
            return x8
        }

        private fun quickSelectKth(arr: FloatArray, count: Int, k: Int): Float {
            var lo = 0
            var hi = count - 1
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                val pivot = arr[mid]
                var i = lo
                var j = hi
                while (i <= j) {
                    while (arr[i] < pivot) i++
                    while (arr[j] > pivot) j--
                    if (i <= j) {
                        val tmp = arr[i]
                        arr[i] = arr[j]
                        arr[j] = tmp
                        i++
                        j--
                    }
                }
                if (j < k) lo = i
                if (k < i) hi = j
            }
            return arr[k]
        }
    }
}
