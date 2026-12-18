package com.soundclinic.app.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.RandomAccessFile
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Live telemetry and output snapshot emitted by [InAppAudioRecorder].
 */
data class RecorderState(
    val isRecording: Boolean = false,
    val elapsedMs: Long = 0L,
    val currentDb: Float = MIN_DB,
    val waveformPeaks: List<Float> = List(WAVEFORM_BAR_COUNT) { 0f },
    val outputFile: File? = null,
    val errorMessage: String? = null,
    val detectedMidiPitch: Int? = null,
    val detectedCentsOffset: Double? = null,
    val detectedFreqHz: Double? = null
) {
    companion object {
        const val WAVEFORM_BAR_COUNT: Int = 64
        const val MIN_DB: Float = -60f
    }
}

/**
 * Streaming in-app WAV recorder backed by Android [AudioRecord].
 *
 * Captures 16-bit mono PCM (preferring `UNPROCESSED` at 48 kHz with automatic fallback to `MIC`
 * and 44.1 kHz) and streams directly to a cache `.wav` file, rewriting the RIFF header cleanly
 * on [stop] so long rehearsals consume minimal heap.
 *
 * Callers must hold `android.permission.RECORD_AUDIO` before invoking [start].
 */
class InAppAudioRecorder(
    externalScope: CoroutineScope? = null
) {
    private val ownsScope: Boolean = externalScope == null
    private val scope: CoroutineScope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateMutex = Mutex()
    private val isReleased = AtomicBoolean(false)
    private val keepRecording = AtomicBoolean(false)
    private val recordedDataBytes = AtomicLong(0L)
    private val activeAudioRecord = AtomicReference<AudioRecord?>(null)
    private val recordingJob = AtomicReference<Job?>(null)

    private var activeOutputFile: File? = null

    private val _state = MutableStateFlow(RecorderState())
    val state: StateFlow<RecorderState> = _state.asStateFlow()

    /**
     * Starts streaming microphone audio into a new `.wav` file inside [outputDir].
     *
     * Calls while already recording or after [release] are safely ignored.
     */
    suspend fun start(outputDir: File) {
        stateMutex.withLock {
            if (isReleased.get()) {
                _state.value = _state.value.copy(
                    isRecording = false,
                    errorMessage = "Recorder has already been released"
                )
                return
            }
            if (recordingJob.get()?.isActive == true) {
                return
            }

            if (!outputDir.exists() && !outputDir.mkdirs()) {
                _state.value = RecorderState(
                    isRecording = false,
                    errorMessage = "Failed to create recording directory: ${outputDir.absolutePath}"
                )
                return
            }

            val setup = try {
                createAudioRecord()
            } catch (e: SecurityException) {
                _state.value = RecorderState(
                    isRecording = false,
                    errorMessage = "Microphone permission is required: ${e.message ?: "RECORD_AUDIO denied"}"
                )
                return
            } catch (e: Exception) {
                _state.value = RecorderState(
                    isRecording = false,
                    errorMessage = "Failed to initialize microphone: ${e.message ?: e.javaClass.simpleName}"
                )
                return
            }

            if (setup == null) {
                _state.value = RecorderState(
                    isRecording = false,
                    errorMessage = "No supported AudioRecord configuration available on this device"
                )
                return
            }

            // Re-check release flag after AudioRecord allocation so an interleaved release()
            // never leaks the native AudioRecord.
            if (isReleased.get()) {
                runCatching { setup.audioRecord.release() }
                return
            }

            val targetFile = File(outputDir, "soundclinic_rec_${System.currentTimeMillis()}.wav")
            activeOutputFile = targetFile
            recordedDataBytes.set(0L)
            activeAudioRecord.set(setup.audioRecord)
            keepRecording.set(true)

            _state.value = RecorderState(
                isRecording = true,
                elapsedMs = 0L,
                currentDb = RecorderState.MIN_DB,
                waveformPeaks = List(RecorderState.WAVEFORM_BAR_COUNT) { 0f },
                outputFile = null,
                errorMessage = null
            )

            // Single-owner handoff for AudioRecord.release(): either recordLoop's finally block
            // releases it once entered, or invokeOnCompletion releases it if cancelled before start.
            val loopEntered = AtomicBoolean(false)
            val job = scope.launch(start = CoroutineStart.LAZY) {
                if (!loopEntered.compareAndSet(false, true)) return@launch
                recordLoop(
                    audioRecord = setup.audioRecord,
                    sampleRate = setup.sampleRate,
                    readChunkShorts = setup.readChunkShorts,
                    outputFile = targetFile
                )
            }
            job.invokeOnCompletion {
                if (loopEntered.compareAndSet(false, true)) {
                    activeAudioRecord.compareAndSet(setup.audioRecord, null)
                    stopAudioRecordSafely(setup.audioRecord)
                    runCatching { setup.audioRecord.release() }
                }
            }
            recordingJob.set(job)

            if (isReleased.get()) {
                keepRecording.set(false)
                recordingJob.compareAndSet(job, null)
                job.cancel()
                activeOutputFile = null
                _state.update {
            it.copy(
                isRecording = false,
                detectedMidiPitch = null,
                detectedCentsOffset = null,
                detectedFreqHz = null
            )
        }
                return
            }
            job.start()
        }
    }

    /**
     * Stops the active recording, finalizes the WAV RIFF header, and returns the completed file.
     * Returns `null` if no recording was active, no PCM audio was captured, or finalization failed.
     */
    suspend fun stop(): File? = stateMutex.withLock {
        val job = recordingJob.get() ?: return@withLock _state.value.outputFile
        keepRecording.set(false)
        stopAudioRecordSafely(activeAudioRecord.get())
        job.join()
        recordingJob.compareAndSet(job, null)
        val candidateFile = activeOutputFile
        activeOutputFile = null
        val hasAudio = recordedDataBytes.get() > 0L
        val completed = if (
            hasAudio &&
            candidateFile != null &&
            candidateFile.exists() &&
            candidateFile.length() > WavCodec.WAV_HEADER_SIZE
        ) {
            candidateFile
        } else {
            if (candidateFile != null && candidateFile.exists()) {
                runCatching { candidateFile.delete() }
            }
            null
        }
        _state.update {
            it.copy(
                isRecording = false,
                outputFile = completed,
                detectedMidiPitch = null,
                detectedCentsOffset = null,
                detectedFreqHz = null
            )
        }
        completed
    }

    /**
     * Aborts the active recording and deletes any partial output WAV file.
     */
    suspend fun cancel() = stateMutex.withLock {
        val job = recordingJob.get()
        val partialFile = activeOutputFile
        keepRecording.set(false)
        stopAudioRecordSafely(activeAudioRecord.get())
        job?.join()
        if (job != null) {
            recordingJob.compareAndSet(job, null)
        }
        activeOutputFile = null
        recordedDataBytes.set(0L)
        if (partialFile != null && partialFile.exists()) {
            runCatching { partialFile.delete() }
        }
        _state.value = RecorderState()
    }

    /**
     * Releases all coroutine resources and signals any active [AudioRecord] to stop cleanly.
     * Native `AudioRecord.release()` remains single-owned by `recordLoop`'s `finally` block
     * (or completion handler if never started) so it never races with a blocking `read()`.
     */
    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        keepRecording.set(false)
        stopAudioRecordSafely(activeAudioRecord.get())
        recordingJob.getAndSet(null)?.cancel()
        if (ownsScope) {
            scope.cancel()
        }
        _state.update {
            it.copy(
                isRecording = false,
                detectedMidiPitch = null,
                detectedCentsOffset = null,
                detectedFreqHz = null
            )
        }
    }

    private fun recordLoop(
        audioRecord: AudioRecord,
        sampleRate: Int,
        readChunkShorts: Int,
        outputFile: File
    ) {
        var raf: RandomAccessFile? = null
        var totalDataBytes = 0L
        var totalSamples = 0L
        val shortBuffer = ShortArray(readChunkShorts)
        val byteBuffer = ByteArray(readChunkShorts * 2)
        val rollingPeaks = ArrayDeque<Float>(RecorderState.WAVEFORM_BAR_COUNT).apply {
            repeat(RecorderState.WAVEFORM_BAR_COUNT) { addLast(0f) }
        }
        val uiEmitIntervalSamples = (sampleRate / METER_UPDATES_PER_SEC).coerceAtLeast(1)
        var samplesSinceEmit = 0L
        var windowSumSquares = 0.0
        var windowPeak = 0f
        var windowSampleCount = 0

        val pitchDetector = LivePitchDetector(LivePitchDetector.WINDOW_SIZE)
        val pitchRingBuffer = ShortArray(LivePitchDetector.WINDOW_SIZE)
        var pitchRingWritePos = 0
        var pitchRingFilled = 0
        var waveformTicksSincePitch = 0
        var lastDetectedMidi: Int? = null
        var lastDetectedCents: Double? = null
        var lastDetectedFreq: Double? = null

        try {
            raf = RandomAccessFile(outputFile, "rw")
            raf.setLength(0L)
            WavCodec.writeWavHeader(
                out = raf,
                sampleRate = sampleRate,
                channels = 1,
                bitsPerSample = 16,
                dataSizeBytes = 0L
            )

            audioRecord.startRecording()
            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("AudioRecord failed to enter RECORDSTATE_RECORDING")
            }

            while (keepRecording.get() && !isReleased.get()) {
                val readCount = audioRecord.read(shortBuffer, 0, shortBuffer.size)
                if (readCount > 0) {
                    var bytePos = 0
                    for (i in 0 until readCount) {
                        val s = shortBuffer[i].toInt()
                        byteBuffer[bytePos] = (s and 0xFF).toByte()
                        byteBuffer[bytePos + 1] = ((s ushr 8) and 0xFF).toByte()
                        bytePos += 2

                        val norm = s / 32768.0
                        windowSumSquares += norm * norm
                        val absNorm = abs(norm).toFloat()
                        if (absNorm > windowPeak) windowPeak = absNorm

                        pitchRingBuffer[pitchRingWritePos] = shortBuffer[i]
                        pitchRingWritePos++
                        if (pitchRingWritePos == pitchRingBuffer.size) pitchRingWritePos = 0
                        if (pitchRingFilled < pitchRingBuffer.size) pitchRingFilled++
                    }
                    val bytesWritten = readCount.toLong() * 2L
                    raf.write(byteBuffer, 0, readCount * 2)
                    totalDataBytes += bytesWritten
                    recordedDataBytes.addAndGet(bytesWritten)
                    totalSamples += readCount.toLong()
                    samplesSinceEmit += readCount.toLong()
                    windowSampleCount += readCount

                    if (samplesSinceEmit >= uiEmitIntervalSamples && windowSampleCount > 0) {
                        val rms = sqrt(windowSumSquares / windowSampleCount.toDouble()).toFloat()
                        val db = if (rms > 1e-6f) {
                            (20.0 * log10(rms.toDouble())).toFloat().coerceIn(RecorderState.MIN_DB, 0f)
                        } else {
                            RecorderState.MIN_DB
                        }
                        if (rollingPeaks.size >= RecorderState.WAVEFORM_BAR_COUNT) {
                            rollingPeaks.removeFirst()
                        }
                        rollingPeaks.addLast(windowPeak.coerceIn(0f, 1f))

                        waveformTicksSincePitch++
                        if (rms < LivePitchDetector.SILENCE_RMS_THRESHOLD) {
                            lastDetectedMidi = null
                            lastDetectedCents = null
                            lastDetectedFreq = null
                            waveformTicksSincePitch = 0
                        } else if (
                            waveformTicksSincePitch >= PITCH_UPDATE_TICK_STRIDE &&
                            pitchRingFilled >= pitchRingBuffer.size
                        ) {
                            val reading = pitchDetector.detectRingBuffer(
                                ringBuffer = pitchRingBuffer,
                                writeIndex = pitchRingWritePos,
                                sampleRate = sampleRate
                            )
                            lastDetectedMidi = reading?.nearestMidi
                            lastDetectedCents = reading?.centsOffset
                            lastDetectedFreq = reading?.freqHz
                            waveformTicksSincePitch = 0
                        }

                        val elapsedMs = (totalSamples * 1000L) / sampleRate.toLong()
                        _state.value = RecorderState(
                            isRecording = true,
                            elapsedMs = elapsedMs,
                            currentDb = db,
                            waveformPeaks = ArrayList(rollingPeaks),
                            outputFile = null,
                            errorMessage = null,
                            detectedMidiPitch = lastDetectedMidi,
                            detectedCentsOffset = lastDetectedCents,
                            detectedFreqHz = lastDetectedFreq
                        )

                        samplesSinceEmit = 0L
                        windowSumSquares = 0.0
                        windowPeak = 0f
                        windowSampleCount = 0
                    }
                } else if (readCount < 0) {
                    if (!keepRecording.get()) break
                    throw IllegalStateException("AudioRecord.read failed with error code $readCount")
                }
            }

            if (totalDataBytes > 0L) {
                // Finalize WAV RIFF header with actual PCM payload length.
                WavCodec.writeWavHeader(
                    out = raf,
                    sampleRate = sampleRate,
                    channels = 1,
                    bitsPerSample = 16,
                    dataSizeBytes = totalDataBytes
                )
                runCatching { raf.fd.sync() }
            }
        } catch (e: CancellationException) {
            // Re-throw structured cancellation after finally cleanup.
            throw e
        } catch (e: Exception) {
            if (keepRecording.get()) {
                _state.update {
                    it.copy(
                        isRecording = false,
                        errorMessage = e.message ?: "Recording failed (${e.javaClass.simpleName})",
                        detectedMidiPitch = null,
                        detectedCentsOffset = null,
                        detectedFreqHz = null
                    )
                }
            }
            if (raf != null && totalDataBytes > 0L) {
                runCatching {
                    WavCodec.writeWavHeader(
                        out = raf,
                        sampleRate = sampleRate,
                        channels = 1,
                        bitsPerSample = 16,
                        dataSizeBytes = totalDataBytes
                    )
                }
            }
        } finally {
            keepRecording.set(false)
            runCatching { raf?.close() }
            if (totalDataBytes == 0L && outputFile.exists()) {
                runCatching { outputFile.delete() }
            }
            activeAudioRecord.compareAndSet(audioRecord, null)
            stopAudioRecordSafely(audioRecord)
            runCatching { audioRecord.release() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecordSetup? {
        val sampleRates = intArrayOf(PREFERRED_SAMPLE_RATE, FALLBACK_SAMPLE_RATE)
        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.MIC
        )

        for (rate in sampleRates) {
            val minBufferBytes = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufferBytes <= 0) continue
            val bufferBytes = maxOf(minBufferBytes * 2, rate / 5 * 2) // >= ~200 ms safety buffer
            val readChunkShorts = (rate / METER_UPDATES_PER_SEC).coerceAtLeast(256)

            for (source in sources) {
                val candidate = AudioRecord(
                    source,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes
                )
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    return AudioRecordSetup(
                        audioRecord = candidate,
                        sampleRate = rate,
                        readChunkShorts = readChunkShorts
                    )
                } else {
                    runCatching { candidate.release() }
                }
            }
        }
        return null
    }

    private fun stopAudioRecordSafely(record: AudioRecord?) {
        if (record == null) return
        runCatching {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                record.stop()
            }
        }
    }

    private data class AudioRecordSetup(
        val audioRecord: AudioRecord,
        val sampleRate: Int,
        val readChunkShorts: Int
    )

    companion object {
        const val PREFERRED_SAMPLE_RATE: Int = 48_000
        const val FALLBACK_SAMPLE_RATE: Int = 44_100
        private const val METER_UPDATES_PER_SEC: Int = 25 // ~40 ms per waveform bar update
        private const val PITCH_UPDATE_TICK_STRIDE: Int = 3 // ~120 ms per live tuner refresh
    }
}
