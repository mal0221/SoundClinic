package com.soundclinic.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.soundclinic.model.MusicTheoryUtil
import com.soundclinic.model.ScoreDocument
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Snapshot of [PitchPipeEngine] sounding state.
 */
data class PitchPipeState(
    val activeMidiPitches: List<Int> = emptyList(),
    val isPlaying: Boolean = false
)

/**
 * Built-in vocal-timbre pitch pipe and opening-chord sounder for a cappella rehearsal.
 *
 * Synthesizes warm DC-free additive tones (harmonics 1..4 with smooth 20 ms attack and 80 ms
 * release envelopes, peak-limited to `<= 0.80f`) and streams them on a background coroutine via
 * [AudioTrack] (`MODE_STREAM`, `ENCODING_PCM_FLOAT`). Rapid taps serialize cleanly so a new tone
 * immediately replaces the previous one without overlap or native track leaks.
 */
class PitchPipeEngine(
    externalScope: CoroutineScope? = null
) {
    private val ownsScope: Boolean = externalScope == null
    private val scope: CoroutineScope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val playbackMutex = Mutex()
    private val controlLock = Any()
    private val trackLock = Any()
    private val isReleased = AtomicBoolean(false)
    private val sessionCounter = AtomicLong(0L)

    private var activeTrack: AudioTrack? = null
    private var playbackJob: Job? = null

    private val _state = MutableStateFlow(PitchPipeState())
    val state: StateFlow<PitchPipeState> = _state.asStateFlow()

    /** Plays a single pitch-pipe note at [midiPitch] (`0..127`). */
    fun playNote(midiPitch: Int, durationSec: Double = DEFAULT_DURATION_SEC) {
        if (midiPitch !in 0..127) return
        playChord(intArrayOf(midiPitch), durationSec)
    }

    /** Plays one or more simultaneous pitches (e.g. an opening chord). */
    fun playChord(midiPitches: IntArray, durationSec: Double = DEFAULT_DURATION_SEC) {
        val validPitches = midiPitches
            .filter { it in 0..127 }
            .distinct()
            .sorted()
        if (validPitches.isEmpty()) {
            stop()
            return
        }
        val safeDuration = if (durationSec.isFinite()) {
            durationSec.coerceIn(MIN_DURATION_SEC, MAX_DURATION_SEC)
        } else {
            DEFAULT_DURATION_SEC
        }

        synchronized(controlLock) {
            if (isReleased.get()) return
            stopInternalLocked()
            val sessionId = sessionCounter.incrementAndGet()
            _state.value = PitchPipeState(
                activeMidiPitches = validPitches,
                isPlaying = true
            )

            val pitchArray = validPitches.toIntArray()
            val job = scope.launch(start = CoroutineStart.LAZY) {
                playbackMutex.withLock {
                    if (sessionCounter.get() != sessionId || isReleased.get()) return@withLock
                    streamTone(
                        sessionId = sessionId,
                        midiPitches = pitchArray,
                        durationSec = safeDuration
                    )
                }
            }
            playbackJob = job
            job.start()
        }
    }

    /** Immediately stops any sounding pitch pipe tone and resets state. */
    fun stop() {
        synchronized(controlLock) {
            stopInternalLocked()
            _state.value = PitchPipeState()
        }
    }

    /**
     * Plays a crisp [beats]-beat count-in metronome at [bpm] (`40..240`, fallback `120`),
     * invoking [onBeat] synchronously with `1..beats` at each beat.
     *
     * Cleanly cancellable via coroutine cancellation (stops and releases [AudioTrack] immediately).
     * Returns `true` if all beats completed naturally, or `false` if interrupted/released.
     */
    suspend fun playCountIn(
        bpm: Double,
        beats: Int = DEFAULT_COUNT_IN_BEATS,
        onBeat: (Int) -> Unit
    ): Boolean {
        val safeBpm = if (bpm.isFinite()) bpm.coerceIn(MIN_BPM, MAX_BPM) else DEFAULT_BPM
        val safeBeats = beats.coerceIn(MIN_COUNT_IN_BEATS, MAX_COUNT_IN_BEATS)

        val sessionId = synchronized(controlLock) {
            if (isReleased.get()) return false
            stopInternalLocked()
            _state.value = PitchPipeState()
            sessionCounter.incrementAndGet()
        }

        return withContext(Dispatchers.Default) {
            playbackMutex.withLock {
                if (isReleased.get() || sessionCounter.get() != sessionId) {
                    return@withLock false
                }
                val beatIntervalSec = 60.0 / safeBpm
                val beatIntervalNs = (beatIntervalSec * 1_000_000_000.0).roundToLong().coerceAtLeast(1_000_000L)
                val beatSamples = (beatIntervalSec * DEFAULT_SAMPLE_RATE.toDouble()).roundToInt().coerceAtLeast(1)
                val accentClick = synthesizeClick(accented = true, sampleRate = DEFAULT_SAMPLE_RATE)
                val normalClick = synthesizeClick(accented = false, sampleRate = DEFAULT_SAMPLE_RATE)
                val chunkFrames = (DEFAULT_SAMPLE_RATE * CHUNK_DURATION_MS / 1000).coerceAtLeast(128)
                val silenceChunk = FloatArray(chunkFrames)

                var audioTrack: AudioTrack? = null
                var completedNaturally = false
                var hadError = false

                try {
                    val minBufferBytes = runCatching {
                        AudioTrack.getMinBufferSize(
                            DEFAULT_SAMPLE_RATE,
                            AudioFormat.CHANNEL_OUT_MONO,
                            AudioFormat.ENCODING_PCM_FLOAT
                        )
                    }.getOrDefault(-1)

                    if (minBufferBytes > 0) {
                        val bufferBytes = maxOf(minBufferBytes, chunkFrames * FLOAT_SAMPLE_BYTES.toInt() * 3)
                        val builtTrack = runCatching {
                            AudioTrack.Builder()
                                .setAudioAttributes(
                                    AudioAttributes.Builder()
                                        .setUsage(AudioAttributes.USAGE_MEDIA)
                                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                        .build()
                                )
                                .setAudioFormat(
                                    AudioFormat.Builder()
                                        .setSampleRate(DEFAULT_SAMPLE_RATE)
                                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                        .build()
                                )
                                .setBufferSizeInBytes(bufferBytes)
                                .setTransferMode(AudioTrack.MODE_STREAM)
                                .build()
                        }.getOrNull()

                        if (builtTrack != null && builtTrack.state == AudioTrack.STATE_INITIALIZED) {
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
                            if (!registered) return@withLock false
                            builtTrack.play()
                        } else if (builtTrack != null) {
                            runCatching { builtTrack.release() }
                        }
                    }

                    val startNs = System.nanoTime()
                    for (beat in 1..safeBeats) {
                        coroutineContext.ensureActive()
                        if (isReleased.get() || sessionCounter.get() != sessionId) {
                            return@withLock false
                        }

                        val beatStartNs = startNs + (beat - 1L) * beatIntervalNs
                        val leadWaitMs = (beatStartNs - System.nanoTime()) / 1_000_000L
                        if (leadWaitMs > 0L) {
                            delay(leadWaitMs)
                        }

                        coroutineContext.ensureActive()
                        if (isReleased.get() || sessionCounter.get() != sessionId) {
                            return@withLock false
                        }
                        onBeat(beat)

                        val track = audioTrack
                        if (track != null) {
                            val click = if (beat == 1) accentClick else normalClick
                            val clickLen = min(click.size, beatSamples)
                            var offset = 0
                            while (offset < clickLen) {
                                coroutineContext.ensureActive()
                                if (isReleased.get() || sessionCounter.get() != sessionId) {
                                    return@withLock false
                                }
                                val toWrite = min(chunkFrames, clickLen - offset)
                                val written = track.write(click, offset, toWrite, AudioTrack.WRITE_BLOCKING)
                                if (written <= 0) break
                                offset += written
                            }

                            var silenceRemaining = (beatSamples - clickLen).coerceAtLeast(0)
                            while (silenceRemaining > 0) {
                                coroutineContext.ensureActive()
                                if (isReleased.get() || sessionCounter.get() != sessionId) {
                                    return@withLock false
                                }
                                val toWrite = min(silenceChunk.size, silenceRemaining)
                                val written = track.write(silenceChunk, 0, toWrite, AudioTrack.WRITE_BLOCKING)
                                if (written <= 0) break
                                silenceRemaining -= written
                            }
                        }

                        val beatEndNs = startNs + beat.toLong() * beatIntervalNs
                        val tailWaitMs = (beatEndNs - System.nanoTime()) / 1_000_000L
                        if (tailWaitMs > 0L) {
                            delay(tailWaitMs)
                        }
                    }

                    completedNaturally = !isReleased.get() && sessionCounter.get() == sessionId
                    completedNaturally
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    hadError = true
                    false
                } finally {
                    val track = audioTrack
                    if (track != null) {
                        synchronized(trackLock) {
                            if (activeTrack === track) {
                                activeTrack = null
                            }
                            if (!hadError && completedNaturally && sessionCounter.get() == sessionId && !isReleased.get()) {
                                stopTrackWithoutFlushLocked(track)
                            } else {
                                pauseAndFlushTrackLocked(track)
                            }
                            runCatching { track.release() }
                        }
                    }
                }
            }
        }
    }

    /** Permanently stops playback and releases internal coroutine resources. */
    fun release() {
        synchronized(controlLock) {
            if (!isReleased.compareAndSet(false, true)) return
            stopInternalLocked()
            if (ownsScope) {
                scope.cancel()
            }
            _state.value = PitchPipeState()
        }
    }

    private fun stopInternalLocked() {
        sessionCounter.incrementAndGet()
        playbackJob?.cancel()
        playbackJob = null
        synchronized(trackLock) {
            pauseAndFlushTrackLocked(activeTrack)
        }
    }

    private suspend fun CoroutineScope.streamTone(
        sessionId: Long,
        midiPitches: IntArray,
        durationSec: Double
    ) {
        val samples = synthesizeTone(
            midiPitches = midiPitches,
            durationSec = durationSec,
            sampleRate = DEFAULT_SAMPLE_RATE
        )
        if (samples.isEmpty() || !isActive || isReleased.get() || sessionCounter.get() != sessionId) {
            resetStateIfSessionMatches(sessionId)
            return
        }

        val chunkFrames = (DEFAULT_SAMPLE_RATE * CHUNK_DURATION_MS / 1000).coerceAtLeast(128)
        var audioTrack: AudioTrack? = null
        var writtenFrames = 0L
        var completedNaturally = false
        var hadError = false

        try {
            val minBufferBytes = AudioTrack.getMinBufferSize(
                DEFAULT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT
            )
            if (minBufferBytes <= 0) {
                return
            }

            val bufferBytes = maxOf(minBufferBytes * 2, chunkFrames * FLOAT_SAMPLE_BYTES.toInt() * 4)
            val builtTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(DEFAULT_SAMPLE_RATE)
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

            builtTrack.play()
            var offset = 0
            while (
                offset < samples.size &&
                isActive &&
                !isReleased.get() &&
                sessionCounter.get() == sessionId
            ) {
                val toWrite = min(chunkFrames, samples.size - offset)
                val written = builtTrack.write(samples, offset, toWrite, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
                writtenFrames += written.toLong()
            }

            if (offset >= samples.size && isActive && !isReleased.get() && sessionCounter.get() == sessionId) {
                completedNaturally = true
                synchronized(trackLock) {
                    if (sessionCounter.get() == sessionId && !isReleased.get()) {
                        stopTrackWithoutFlushLocked(builtTrack)
                    }
                }
                val bufferFrames = (bufferBytes.toLong() / FLOAT_SAMPLE_BYTES).coerceAtLeast(0L)
                val bufferDurationMs = (bufferFrames * 1000L) / DEFAULT_SAMPLE_RATE.toLong()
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
                    if (!hadError && completedNaturally && sessionCounter.get() == sessionId && !isReleased.get()) {
                        stopTrackWithoutFlushLocked(track)
                    } else {
                        pauseAndFlushTrackLocked(track)
                    }
                    runCatching { track.release() }
                }
            }
            resetStateIfSessionMatches(sessionId)
        }
    }

    private fun resetStateIfSessionMatches(sessionId: Long) {
        synchronized(controlLock) {
            if (sessionCounter.get() == sessionId && !isReleased.get()) {
                _state.value = PitchPipeState()
            }
        }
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

    companion object {
        const val DEFAULT_SAMPLE_RATE: Int = 22_050
        const val DEFAULT_DURATION_SEC: Double = 2.0
        const val DEFAULT_BPM: Double = 120.0
        const val MIN_BPM: Double = 40.0
        const val MAX_BPM: Double = 240.0
        const val DEFAULT_COUNT_IN_BEATS: Int = 4
        const val MIN_COUNT_IN_BEATS: Int = 1
        const val MAX_COUNT_IN_BEATS: Int = 8

        private const val MIN_DURATION_SEC: Double = 0.05
        private const val MAX_DURATION_SEC: Double = 30.0
        private const val MAX_PEAK_AMPLITUDE: Double = 0.80
        private const val UNACCENTED_CLICK_PEAK: Double = 0.60
        private const val CLICK_DURATION_SEC: Double = 0.035 // 35 ms crisp woodblock click
        private const val CLICK_ACCENT_FREQ_HZ: Double = 1200.0
        private const val CLICK_NORMAL_FREQ_HZ: Double = 880.0
        private const val CLICK_ATTACK_SEC: Double = 0.0015 // 1.5 ms anti-pop attack
        private const val CLICK_DECAY_TAU_SEC: Double = 0.008 // 8 ms exponential decay
        private const val CLICK_RELEASE_SEC: Double = 0.003 // 3 ms clean tail fade
        private const val ATTACK_SEC: Double = 0.020 // 20 ms smooth vocal attack
        private const val RELEASE_SEC: Double = 0.080 // 80 ms smooth release
        private const val CHUNK_DURATION_MS: Int = 15
        private const val DRAIN_POLL_INTERVAL_MS: Long = 15L
        private const val TAIL_DRAIN_GRACE_MS: Long = 200L
        private const val FLOAT_SAMPLE_BYTES: Long = 4L
        private const val SAME_ONSET_TOLERANCE_SEC: Double = 0.002
        private val HARMONIC_WEIGHTS: DoubleArray = doubleArrayOf(1.0, 0.45, 0.20, 0.08)

        /**
         * Pure Kotlin vocal-timbre synthesizer suitable for JVM unit testing.
         *
         * Renders harmonics 1..4 with warm roll-off, Nyquist anti-aliasing protection,
         * smooth raised-cosine 20 ms attack / 80 ms release envelopes, strict DC removal,
         * and peak normalization to `<= 0.80f`.
         */
        fun synthesizeTone(
            midiPitches: IntArray,
            durationSec: Double = DEFAULT_DURATION_SEC,
            sampleRate: Int = DEFAULT_SAMPLE_RATE
        ): FloatArray {
            require(sampleRate > 0) { "sampleRate must be > 0, was $sampleRate" }
            require(durationSec.isFinite() && durationSec >= 0.0 && durationSec <= MAX_DURATION_SEC) {
                "durationSec must be finite in [0.0, $MAX_DURATION_SEC], was $durationSec"
            }

            val totalSamples = (durationSec * sampleRate.toDouble()).roundToInt()
            if (totalSamples <= 0) return FloatArray(0)

            val validPitches = midiPitches
                .filter { it in 0..127 }
                .distinct()
                .sorted()
            if (validPitches.isEmpty()) return FloatArray(totalSamples)

            val mix = DoubleArray(totalSamples)
            val nyquistLimitHz = sampleRate * 0.45
            val twoPiOverSr = 2.0 * PI / sampleRate.toDouble()

            val attackSamples = min(ATTACK_SEC * sampleRate.toDouble(), totalSamples * 0.4).coerceAtLeast(1.0)
            val releaseSamples = min(RELEASE_SEC * sampleRate.toDouble(), totalSamples * 0.4).coerceAtLeast(1.0)

            for (midi in validPitches) {
                val f0 = MusicTheoryUtil.midiToFreqHz(midi.toDouble())
                if (!f0.isFinite() || f0 <= 0.0 || f0 >= nyquistLimitHz) continue

                var activeHarmonics = 0
                for (h in HARMONIC_WEIGHTS.indices) {
                    if (f0 * (h + 1) < nyquistLimitHz) {
                        activeHarmonics = h + 1
                    } else {
                        break
                    }
                }
                if (activeHarmonics == 0) continue

                for (i in 0 until totalSamples) {
                    val basePhase = twoPiOverSr * f0 * i.toDouble()
                    var sample = 0.0
                    for (h in 0 until activeHarmonics) {
                        sample += HARMONIC_WEIGHTS[h] * sin(basePhase * (h + 1))
                    }
                    mix[i] += sample
                }
            }

            // Apply smooth raised-cosine attack and release envelope.
            for (i in 0 until totalSamples) {
                val attackEnv = if (i < attackSamples) {
                    0.5 * (1.0 - cos(PI * i.toDouble() / attackSamples))
                } else {
                    1.0
                }
                val remaining = (totalSamples - 1 - i).toDouble()
                val releaseEnv = if (remaining < releaseSamples) {
                    0.5 * (1.0 - cos(PI * remaining / releaseSamples))
                } else {
                    1.0
                }
                mix[i] *= (attackEnv * releaseEnv)
            }

            // Strict DC removal and peak normalization <= 0.80f.
            var sum = 0.0
            for (v in mix) sum += v
            val mean = sum / totalSamples.toDouble()

            var peakAbs = 0.0
            for (i in 0 until totalSamples) {
                val centered = mix[i] - mean
                mix[i] = centered
                val a = abs(centered)
                if (a > peakAbs) peakAbs = a
            }

            val out = FloatArray(totalSamples)
            if (peakAbs <= 1e-12) return out

            val scale = MAX_PEAK_AMPLITUDE / peakAbs
            val limit = MAX_PEAK_AMPLITUDE.toFloat()
            for (i in 0 until totalSamples) {
                val scaled = (mix[i] * scale).toFloat()
                out[i] = if (scaled.isFinite()) scaled.coerceIn(-limit, limit) else 0f
            }
            return out
        }

        /**
         * Pure Kotlin crisp 35 ms metronome woodblock/sine-burst click synthesizer.
         *
         * Renders a `1200 Hz` accented beat-1 click or `880 Hz` unaccented click with exponential
         * decay, strict DC removal, finite samples, and peak amplitude `<= 0.80f`.
         */
        fun synthesizeClick(
            accented: Boolean,
            sampleRate: Int = DEFAULT_SAMPLE_RATE
        ): FloatArray {
            require(sampleRate > 0) { "sampleRate must be > 0, was $sampleRate" }

            val totalSamples = (CLICK_DURATION_SEC * sampleRate.toDouble()).roundToInt().coerceAtLeast(1)
            val mix = DoubleArray(totalSamples)
            val f0 = if (accented) CLICK_ACCENT_FREQ_HZ else CLICK_NORMAL_FREQ_HZ
            val nyquistLimitHz = sampleRate * 0.45
            val twoPi = 2.0 * PI
            val attackSamples = min(CLICK_ATTACK_SEC * sampleRate.toDouble(), totalSamples * 0.15).coerceAtLeast(1.0)
            val releaseSamples = min(CLICK_RELEASE_SEC * sampleRate.toDouble(), totalSamples * 0.2).coerceAtLeast(1.0)
            val includeOvertone = f0 * 2.0 < nyquistLimitHz

            for (i in 0 until totalSamples) {
                val t = i.toDouble() / sampleRate.toDouble()
                val attackEnv = if (i < attackSamples) {
                    0.5 * (1.0 - cos(PI * i.toDouble() / attackSamples))
                } else {
                    1.0
                }
                val remaining = (totalSamples - 1 - i).toDouble()
                val releaseEnv = if (remaining < releaseSamples) {
                    0.5 * (1.0 - cos(PI * remaining / releaseSamples))
                } else {
                    1.0
                }
                val decayEnv = exp(-t / CLICK_DECAY_TAU_SEC)
                var sample = sin(twoPi * f0 * t)
                if (includeOvertone) {
                    sample += 0.25 * sin(twoPi * (f0 * 2.0) * t)
                }
                mix[i] = sample * attackEnv * decayEnv * releaseEnv
            }

            // Strict DC removal and peak normalization <= 0.80f.
            var sum = 0.0
            for (v in mix) sum += v
            val mean = sum / totalSamples.toDouble()

            var peakAbs = 0.0
            for (i in 0 until totalSamples) {
                val centered = mix[i] - mean
                mix[i] = centered
                val a = abs(centered)
                if (a > peakAbs) peakAbs = a
            }

            val out = FloatArray(totalSamples)
            if (peakAbs <= 1e-12) return out

            val targetPeak = if (accented) MAX_PEAK_AMPLITUDE else UNACCENTED_CLICK_PEAK
            val scale = targetPeak / peakAbs
            val limit = MAX_PEAK_AMPLITUDE.toFloat()
            for (i in 0 until totalSamples) {
                val scaled = (mix[i] * scale).toFloat()
                out[i] = if (scaled.isFinite()) scaled.coerceIn(-limit, limit) else 0f
            }
            return out
        }

        /**
         * Extracts the earliest active note cluster (opening chord) within the score's first
         * non-rest beat across all non-percussion parts, deduplicated and sorted ascending.
         */
        fun extractOpeningChordPitches(score: ScoreDocument): IntArray {
            val percussionPartIds = score.parts
                .asSequence()
                .filter { it.isPercussion }
                .map { it.id }
                .toSet()

            val pitchedNotes = score.notes.filter { note ->
                !note.isGrace &&
                    note.durationSec > 0.0 &&
                    note.partId !in percussionPartIds &&
                    note.midiPitch in 0..127
            }
            if (pitchedNotes.isEmpty()) return intArrayOf()

            val earliestStartSec = pitchedNotes.minOf { it.startSec }
            val earliestMeasureNum = pitchedNotes
                .asSequence()
                .filter { it.startSec <= earliestStartSec + SAME_ONSET_TOLERANCE_SEC }
                .minOfOrNull { it.measureNumber }

            val measureTempo = score.measures
                .firstOrNull { it.number == earliestMeasureNum }
                ?.tempoBpm
                ?: score.measures.firstOrNull()?.tempoBpm
                ?: 120.0
            val beatDurationSec = (60.0 / measureTempo.coerceIn(30.0, 300.0))
            val firstBeatEndSec = earliestStartSec + beatDurationSec - 1e-4

            val clusterNotes = pitchedNotes.filter { note ->
                note.startSec >= earliestStartSec - SAME_ONSET_TOLERANCE_SEC &&
                    note.startSec < firstBeatEndSec
            }
            if (clusterNotes.isEmpty()) return intArrayOf()

            // For each part appearing in the opening beat, take its earliest onset (all simultaneous
            // chord notes in that part at that onset) so passing eighth-notes in one part don't pollute
            // the opening chord while slightly staggered part entries within beat 1 are captured.
            val pitches = LinkedHashSet<Int>()
            val notesByPart = clusterNotes.groupBy { it.partId }
            for ((_, partNotes) in notesByPart) {
                val partEarliest = partNotes.minOf { it.startSec }
                for (note in partNotes) {
                    if (note.startSec <= partEarliest + SAME_ONSET_TOLERANCE_SEC) {
                        pitches.add(note.midiPitch)
                    }
                }
            }

            return pitches.sorted().toIntArray()
        }
    }
}
