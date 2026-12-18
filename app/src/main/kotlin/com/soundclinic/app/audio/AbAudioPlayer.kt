package com.soundclinic.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Active A/B audio source during comparison playback. */
enum class PlaybackSource {
    RECORDING,
    REFERENCE
}

/**
 * Snapshot of [AbAudioPlayer] playback state and timeline cursor.
 */
data class PlaybackState(
    val isPlaying: Boolean = false,
    val mode: PlaybackSource = PlaybackSource.RECORDING,
    val currentPositionSec: Double = 0.0,
    val segmentStartSec: Double = 0.0,
    val segmentEndSec: Double = 0.0,
    val speed: Float = 1.0f
)

/**
 * Instant A/B comparison audio player comparing a decoded performance recording (`RECORDING`)
 * against a synthesized reference chord/score snippet (`REFERENCE`) with a click-free 5 ms
 * crossfade that preserves exact timeline position across mode switches.
 */
class AbAudioPlayer(
    externalScope: CoroutineScope? = null
) {
    private val ownsScope: Boolean = externalScope == null
    private val scope: CoroutineScope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val playbackMutex = Mutex()
    private val controlLock = Any()
    private val trackLock = Any()
    private val isReleased = AtomicBoolean(false)
    private val sessionCounter = AtomicLong(0L)
    private val targetMode = AtomicReference(PlaybackSource.RECORDING)
    private val targetSpeed = AtomicReference(DEFAULT_SPEED)
    private var activeTrack: AudioTrack? = null

    private val playbackJob = AtomicReference<Job?>(null)

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    /**
     * Starts streaming playback of `[startSec, endSec]` comparing [recordingSamples] (source A)
     * and [referenceSamples] (source B).
     *
     * Supports differing sample rates between recording and reference via linear interpolation,
     * and automatically handles [referenceSamples] supplied either as a full-song timeline or as
     * a segment-local snippet starting at `0.0`.
     */
    fun playSegment(
        recordingSamples: FloatArray,
        recordingRate: Int,
        referenceSamples: FloatArray,
        referenceRate: Int,
        startSec: Double,
        endSec: Double,
        initialMode: PlaybackSource = PlaybackSource.RECORDING,
        loop: Boolean = true,
        playbackSpeed: Float = DEFAULT_SPEED
    ) {
        require(recordingRate > 0) { "recordingRate must be > 0, was $recordingRate" }
        require(referenceRate > 0) { "referenceRate must be > 0, was $referenceRate" }
        require(startSec.isFinite() && startSec >= 0.0) { "startSec must be finite and >= 0.0" }
        require(endSec.isFinite() && endSec > startSec) { "endSec must be finite and > startSec" }

        val outputRate = recordingRate
        val safeSpeed = sanitizeSpeed(playbackSpeed)
        val segmentDurationSec = endSec - startSec
        val referenceDurationSec = referenceSamples.size.toDouble() / referenceRate.toDouble()
        val referenceStartsAtZero = referenceSamples.isNotEmpty() &&
            startSec > 0.0 &&
            (referenceDurationSec < endSec - 0.05 || referenceDurationSec <= segmentDurationSec + 0.25)

        synchronized(controlLock) {
            if (isReleased.get()) return
            stopInternalLocked()
            val sessionId = sessionCounter.incrementAndGet()
            targetMode.set(initialMode)
            targetSpeed.set(safeSpeed)

            _state.value = PlaybackState(
                isPlaying = true,
                mode = initialMode,
                currentPositionSec = startSec,
                segmentStartSec = startSec,
                segmentEndSec = endSec,
                speed = safeSpeed
            )

            val job = scope.launch(start = CoroutineStart.LAZY) {
                playbackMutex.withLock {
                    if (sessionCounter.get() != sessionId || isReleased.get()) return@withLock
                    streamSegmentLoop(
                        sessionId = sessionId,
                        recordingSamples = recordingSamples,
                        recordingRate = recordingRate,
                        referenceSamples = referenceSamples,
                        referenceRate = referenceRate,
                        outputRate = outputRate,
                        startSec = startSec,
                        endSec = endSec,
                        referenceStartsAtZero = referenceStartsAtZero,
                        initialMode = initialMode,
                        initialSpeed = safeSpeed,
                        loop = loop
                    )
                }
            }
            playbackJob.set(job)
            job.start()
        }
    }

    /**
     * Smoothly updates playback speed (`0.5f..1.5f`) in real time without stopping or clicking.
     */
    fun setSpeed(speed: Float) {
        val safeSpeed = sanitizeSpeed(speed)
        synchronized(controlLock) {
            targetSpeed.set(safeSpeed)
            _state.update { it.copy(speed = safeSpeed) }
        }
    }

    /**
     * Smoothly switches between [PlaybackSource.RECORDING] and [PlaybackSource.REFERENCE] using
     * a 5 ms zero-click crossfade while preserving the exact timeline position.
     */
    fun switchMode(mode: PlaybackSource) {
        synchronized(controlLock) {
            targetMode.set(mode)
            _state.update { it.copy(mode = mode) }
        }
    }

    /** Stops playback and releases the active [AudioTrack]. */
    fun stop() {
        synchronized(controlLock) {
            stopInternalLocked()
            _state.update { current ->
                current.copy(
                    isPlaying = false,
                    currentPositionSec = current.segmentStartSec
                )
            }
        }
    }

    /** Stops playback and permanently releases this player's internal coroutine scope. */
    fun release() {
        synchronized(controlLock) {
            if (!isReleased.compareAndSet(false, true)) return
            stopInternalLocked()
            if (ownsScope) {
                scope.cancel()
            }
            _state.update { it.copy(isPlaying = false) }
        }
    }

    private fun stopInternalLocked() {
        sessionCounter.incrementAndGet()
        val prevJob = playbackJob.getAndSet(null)
        prevJob?.cancel()
        synchronized(trackLock) {
            pauseAndFlushTrackLocked(activeTrack)
        }
    }

    private suspend fun CoroutineScope.streamSegmentLoop(
        sessionId: Long,
        recordingSamples: FloatArray,
        recordingRate: Int,
        referenceSamples: FloatArray,
        referenceRate: Int,
        outputRate: Int,
        startSec: Double,
        endSec: Double,
        referenceStartsAtZero: Boolean,
        initialMode: PlaybackSource,
        initialSpeed: Float,
        loop: Boolean
    ) {
        val chunkFrames = (outputRate * CHUNK_DURATION_MS / 1000).coerceAtLeast(128)
        var audioTrack: AudioTrack? = null
        var writtenFrames = 0L
        var completedNaturally = false
        var hadError = false

        try {
            val minBufferBytes = AudioTrack.getMinBufferSize(
                outputRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT
            )
            if (minBufferBytes <= 0) {
                return
            }

            val bufferBytes = maxOf(minBufferBytes * 2, chunkFrames * 4 * 4)
            val builtTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(outputRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (builtTrack.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { builtTrack.release() }
                return
            }

            val registered = synchronized(trackLock) {
                if (sessionCounter.get() != sessionId || isReleased.get()) {
                    runCatching { builtTrack.release() }
                    false
                } else {
                    activeTrack = builtTrack
                    audioTrack = builtTrack
                    true
                }
            }
            if (!registered) return

            val segmentDurationSec = (endSec - startSec).coerceAtLeast(1e-6)
            val mixBuffer = FloatArray(chunkFrames)
            val crossfadeStep = 1f / (outputRate * CROSSFADE_DURATION_SEC).coerceAtLeast(1f)
            val speedRampStep = 1f / (outputRate * CROSSFADE_DURATION_SEC).coerceAtLeast(1f)
            val edgeFadeSec = minOf(EDGE_FADE_DURATION_SEC.toDouble(), segmentDurationSec * 0.25)
            var currentMix = if (initialMode == PlaybackSource.REFERENCE) 1f else 0f
            var currentSpeed = initialSpeed
            var relSec = 0.0

            builtTrack.play()

            while (isActive && !isReleased.get() && sessionCounter.get() == sessionId) {
                val desiredMix = if (targetMode.get() == PlaybackSource.REFERENCE) 1f else 0f
                val desiredSpeed = targetSpeed.get()
                var framesRendered = 0
                var reachedSegmentEnd = false

                for (i in 0 until chunkFrames) {
                    currentSpeed = stepToward(currentSpeed, desiredSpeed, speedRampStep)
                    val absSec = startSec + relSec

                    val recSample = sampleAtTime(recordingSamples, recordingRate, absSec)
                    val refTimeSec = if (referenceStartsAtZero) relSec else absSec
                    val refSample = sampleAtTime(referenceSamples, referenceRate, refTimeSec)

                    // Smooth 5 ms crossfade without clicks.
                    currentMix = stepToward(currentMix, desiredMix, crossfadeStep)
                    var mixed = recSample * (1f - currentMix) + refSample * currentMix

                    // Gentle 3 ms edge ramp at segment boundaries to avoid loop/start clicks.
                    if (edgeFadeSec > 0.0) {
                        val env = when {
                            relSec < edgeFadeSec -> (relSec / edgeFadeSec).toFloat()
                            relSec > segmentDurationSec - edgeFadeSec ->
                                ((segmentDurationSec - relSec).coerceAtLeast(0.0) / edgeFadeSec).toFloat()
                            else -> 1f
                        }
                        mixed *= env
                    }

                    val finiteMixed = if (mixed.isFinite()) mixed else 0f
                    mixBuffer[i] = finiteMixed.coerceIn(-1f, 1f)
                    framesRendered = i + 1

                    val dt = currentSpeed.toDouble() / outputRate.toDouble()
                    relSec += dt
                    if (relSec >= segmentDurationSec) {
                        if (loop) {
                            relSec %= segmentDurationSec
                            if (!relSec.isFinite() || relSec < 0.0) {
                                relSec = 0.0
                            }
                        } else {
                            relSec = segmentDurationSec
                            reachedSegmentEnd = true
                            break
                        }
                    }
                }

                if (framesRendered <= 0) {
                    completedNaturally = !loop && writtenFrames > 0L
                    break
                }

                val written = builtTrack.write(mixBuffer, 0, framesRendered, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                writtenFrames += written.toLong()
                if (reachedSegmentEnd && !loop) {
                    completedNaturally = true
                }

                val currentPosSec = (startSec + relSec).coerceIn(startSec, endSec)
                synchronized(controlLock) {
                    if (sessionCounter.get() == sessionId && !isReleased.get()) {
                        _state.update {
                            it.copy(
                                isPlaying = true,
                                mode = targetMode.get(),
                                currentPositionSec = currentPosSec,
                                segmentStartSec = startSec,
                                segmentEndSec = endSec,
                                speed = targetSpeed.get()
                            )
                        }
                    }
                }

                if (completedNaturally && !loop) {
                    break
                }
            }

            if (completedNaturally && !loop && isActive && !isReleased.get() && sessionCounter.get() == sessionId) {
                // Signal end-of-stream without flushing, then wait cleanly for buffered tail audio to drain.
                synchronized(trackLock) {
                    if (sessionCounter.get() == sessionId && !isReleased.get()) {
                        stopTrackWithoutFlushLocked(builtTrack)
                    }
                }
                val bufferFrames = (bufferBytes.toLong() / FLOAT_SAMPLE_BYTES).coerceAtLeast(0L)
                val bufferDurationMs = (bufferFrames * 1000L) / outputRate.toLong()
                val maxDrainMs = bufferDurationMs + TAIL_DRAIN_GRACE_MS
                val deadlineNs = System.nanoTime() + maxDrainMs * 1_000_000L

                while (
                    isActive &&
                    !isReleased.get() &&
                    sessionCounter.get() == sessionId &&
                    System.nanoTime() < deadlineNs
                ) {
                    val drained = synchronized(trackLock) {
                        if (sessionCounter.get() != sessionId || isReleased.get()) {
                            true
                        } else {
                            // Android transitions mPlayState to PLAYSTATE_STOPPED immediately on stop()
                            // while buffered tail audio is still draining, so poll playbackHeadPosition only.
                            val headPos = runCatching { builtTrack.playbackHeadPosition.toLong() and 0xFFFF_FFFFL }
                                .getOrDefault(writtenFrames)
                            headPos >= writtenFrames
                        }
                    }
                    if (drained) break
                    delay(DRAIN_POLL_INTERVAL_MS)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            hadError = true
        } finally {
            val track = audioTrack
            if (track != null) {
                synchronized(trackLock) {
                    if (activeTrack === track) {
                        activeTrack = null
                    }
                    if (!hadError && completedNaturally && !loop && sessionCounter.get() == sessionId && !isReleased.get()) {
                        stopTrackWithoutFlushLocked(track)
                    } else {
                        pauseAndFlushTrackLocked(track)
                    }
                    runCatching { track.release() }
                }
            }
            synchronized(controlLock) {
                if (sessionCounter.get() == sessionId && !isReleased.get()) {
                    _state.update { it.copy(isPlaying = false) }
                }
            }
        }
    }

    private fun sampleAtTime(samples: FloatArray, sampleRate: Int, timeSec: Double): Float {
        if (samples.isEmpty() || !timeSec.isFinite() || timeSec < 0.0) return 0f
        val exactIndex = timeSec * sampleRate.toDouble()
        val idx0 = exactIndex.toInt()
        if (idx0 < 0 || idx0 >= samples.size) return 0f
        val raw0 = samples[idx0]
        val v0 = if (raw0.isFinite()) raw0 else 0f
        val idx1 = idx0 + 1
        if (idx1 >= samples.size) return v0
        val raw1 = samples[idx1]
        val v1 = if (raw1.isFinite()) raw1 else 0f
        val frac = (exactIndex - idx0.toDouble()).toFloat()
        val interpolated = v0 + (v1 - v0) * frac
        return if (interpolated.isFinite()) interpolated else 0f
    }

    private fun stepToward(current: Float, target: Float, step: Float): Float = when {
        current < target -> (current + step).coerceAtMost(target)
        current > target -> (current - step).coerceAtLeast(target)
        else -> target
    }

    private fun pauseAndFlushTrackLocked(track: AudioTrack?) {
        if (track == null) return
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
            }
            track.flush()
            track.stop()
        }
    }

    private fun stopTrackWithoutFlushLocked(track: AudioTrack?) {
        if (track == null) return
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.stop()
            }
        }
    }

    private fun sanitizeSpeed(speed: Float): Float =
        if (speed.isFinite()) speed.coerceIn(MIN_SPEED, MAX_SPEED) else DEFAULT_SPEED

    companion object {
        const val MIN_SPEED: Float = 0.5f
        const val MAX_SPEED: Float = 1.5f
        const val DEFAULT_SPEED: Float = 1.0f

        private const val CHUNK_DURATION_MS: Int = 15
        private const val DRAIN_POLL_INTERVAL_MS: Long = 15L
        private const val TAIL_DRAIN_GRACE_MS: Long = 250L
        private const val FLOAT_SAMPLE_BYTES: Long = 4L
        private const val CROSSFADE_DURATION_SEC: Float = 0.005f // 5 ms zero-click crossfade
        private const val EDGE_FADE_DURATION_SEC: Float = 0.003f // 3 ms segment boundary ramp
    }
}
