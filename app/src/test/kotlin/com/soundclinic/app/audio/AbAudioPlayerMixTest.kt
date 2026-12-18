package com.soundclinic.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AbAudioPlayerMixTest {

    @Test
    fun targetGainsForPlaybackSource_returnsExpectedThreeWayRatios() {
        val (recRec, recRef) = targetGainsForPlaybackSource(PlaybackSource.RECORDING)
        assertEquals(1.0f, recRec, 1e-6f)
        assertEquals(0.0f, recRef, 1e-6f)

        val (mixRec, mixRef) = targetGainsForPlaybackSource(PlaybackSource.MIX)
        assertEquals(0.62f, mixRec, 1e-6f)
        assertEquals(0.38f, mixRef, 1e-6f)
        assertEquals(1.0f, mixRec + mixRef, 1e-6f)

        val (refRec, refRef) = targetGainsForPlaybackSource(PlaybackSource.REFERENCE)
        assertEquals(0.0f, refRec, 1e-6f)
        assertEquals(1.0f, refRef, 1e-6f)
    }

    @Test
    fun mixPlaybackSamples_appliesRecordingMixAndReferenceGainsAccurately() {
        val rec = 0.8f
        val ref = -0.5f

        val (recGainA, refGainA) = targetGainsForPlaybackSource(PlaybackSource.RECORDING)
        assertEquals(
            0.8f,
            mixPlaybackSamples(rec, ref, recGainA, refGainA),
            1e-6f
        )

        val (recGainM, refGainM) = targetGainsForPlaybackSource(PlaybackSource.MIX)
        val expectedMix = 0.8f * 0.62f + (-0.5f) * 0.38f
        assertEquals(
            expectedMix,
            mixPlaybackSamples(rec, ref, recGainM, refGainM),
            1e-6f
        )

        val (recGainB, refGainB) = targetGainsForPlaybackSource(PlaybackSource.REFERENCE)
        assertEquals(
            -0.5f,
            mixPlaybackSamples(rec, ref, recGainB, refGainB),
            1e-6f
        )
    }

    @Test
    fun mixPlaybackSamples_clampsClippingToUnitRange() {
        val hotPositive = mixPlaybackSamples(
            rec = 1.8f,
            ref = 1.6f,
            targetRecGain = 0.62f,
            targetRefGain = 0.38f
        )
        assertEquals(1.0f, hotPositive, 1e-6f)

        val hotNegative = mixPlaybackSamples(
            rec = -2.2f,
            ref = -1.5f,
            targetRecGain = 0.62f,
            targetRefGain = 0.38f
        )
        assertEquals(-1.0f, hotNegative, 1e-6f)

        // Full-scale in-phase recording + reference under MIX (0.62 + 0.38 = 1.0) never exceeds 1.0f.
        val fullScaleMix = mixPlaybackSamples(
            rec = 1.0f,
            ref = 1.0f,
            targetRecGain = AbAudioPlayer.MIX_REC_GAIN,
            targetRefGain = AbAudioPlayer.MIX_REF_GAIN
        )
        assertEquals(1.0f, fullScaleMix, 1e-6f)
    }

    @Test
    fun mixPlaybackSamples_sanitizesNanAndInfinitySafely() {
        // Non-finite recording sample falls back to 0f while keeping finite reference contribution.
        val nanRec = mixPlaybackSamples(
            rec = Float.NaN,
            ref = 0.5f,
            targetRecGain = 0.62f,
            targetRefGain = 0.38f
        )
        assertTrue(nanRec.isFinite())
        assertEquals(0.19f, nanRec, 1e-6f)

        // Non-finite reference sample falls back to 0f while keeping finite recording contribution.
        val infRef = mixPlaybackSamples(
            rec = 0.5f,
            ref = Float.POSITIVE_INFINITY,
            targetRecGain = 0.62f,
            targetRefGain = 0.38f
        )
        assertTrue(infRef.isFinite())
        assertEquals(0.31f, infRef, 1e-6f)

        // Negative infinity on both samples yields clean silence (0f).
        val bothInf = mixPlaybackSamples(
            rec = Float.NEGATIVE_INFINITY,
            ref = Float.POSITIVE_INFINITY,
            targetRecGain = 0.62f,
            targetRefGain = 0.38f
        )
        assertTrue(bothInf.isFinite())
        assertEquals(0.0f, bothInf, 1e-6f)

        // Non-finite gains sanitize to 0f.
        val nanGains = mixPlaybackSamples(
            rec = 0.7f,
            ref = 0.7f,
            targetRecGain = Float.NaN,
            targetRefGain = Float.POSITIVE_INFINITY
        )
        assertTrue(nanGains.isFinite())
        assertEquals(0.0f, nanGains, 1e-6f)
    }

    @Test
    fun mixPlaybackSamples_crossfadeRampBetweenModesRemainsContinuousAndBounded() {
        val steps = 80 // ~5 ms at 16 kHz
        val recSample = 0.9f
        val refSample = -0.7f
        var prev = mixPlaybackSamples(recSample, refSample, 1.0f, 0.0f)

        for (step in 1..steps) {
            val t = step.toFloat() / steps.toFloat()
            val recGain = 1.0f + (AbAudioPlayer.MIX_REC_GAIN - 1.0f) * t
            val refGain = 0.0f + (AbAudioPlayer.MIX_REF_GAIN - 0.0f) * t
            val sample = mixPlaybackSamples(recSample, refSample, recGain, refGain)
            assertTrue("Crossfade sample must remain finite", sample.isFinite())
            assertTrue("Crossfade sample must stay within [-1, 1]", sample in -1f..1f)
            assertTrue("Crossfade transition must not jump abruptly", kotlin.math.abs(sample - prev) < 0.05f)
            prev = sample
        }
        assertEquals(
            mixPlaybackSamples(recSample, refSample, AbAudioPlayer.MIX_REC_GAIN, AbAudioPlayer.MIX_REF_GAIN),
            prev,
            1e-5f
        )
    }

    @Test
    fun targetGainsForPlaybackSource_fallsBackToRecordingWhenReferenceIsEmpty() {
        for (mode in PlaybackSource.values()) {
            val (recGain, refGain) = targetGainsForPlaybackSource(mode = mode, hasReference = false)
            assertEquals("Mode $mode without reference must force recGain=1.0f", 1.0f, recGain, 1e-6f)
            assertEquals("Mode $mode without reference must force refGain=0.0f", 0.0f, refGain, 1e-6f)
            assertEquals(
                0.75f,
                mixPlaybackSamples(rec = 0.75f, ref = 0.0f, targetRecGain = recGain, targetRefGain = refGain),
                1e-6f
            )
        }
    }
}
