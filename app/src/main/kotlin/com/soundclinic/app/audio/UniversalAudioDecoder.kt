package com.soundclinic.app.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.MusicTheoryUtil
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Universal Android audio decoder supporting WAV (pure Kotlin fast path) and all common
 * compressed/lossless audio containers (M4A, MP3, AAC, FLAC, OGG, Opus, 3GP, AMR, WebM, MP4)
 * via [MediaExtractor] + [MediaCodec].
 */
class UniversalAudioDecoder {

    /**
     * Decodes audio from an Android content/file [Uri] into a mono [AudioBuffer].
     */
    suspend fun decode(
        context: Context,
        uri: Uri,
        maxDurationSec: Double = DEFAULT_MAX_DURATION_SEC
    ): AudioBuffer = decodeToPcm(context, uri, maxDurationSec).toAudioBuffer()

    /**
     * Decodes audio from an Android content/file [Uri] into a [DecodedPcm].
     */
    suspend fun decodeToPcm(
        context: Context,
        uri: Uri,
        maxDurationSec: Double = DEFAULT_MAX_DURATION_SEC
    ): DecodedPcm = withContext(Dispatchers.IO) {
        require(maxDurationSec.isFinite() && maxDurationSec > 0.0) {
            "maxDurationSec must be finite and > 0.0, was $maxDurationSec"
        }
        coroutineContext.ensureActive()

        val displayName = resolveDisplayName(context, uri)
        val shouldTryWavFastPath = AudioFormatRegistry.isWavFile(displayName) ||
            hasWavHeaderFromUri(context, uri)

        if (shouldTryWavFastPath) {
            val wavResult = try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    decodeWavStream(stream, displayName, maxDurationSec)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (wavResult != null) {
                return@withContext wavResult
            }
        }

        decodeUriWithMediaCodec(context, uri, displayName, maxDurationSec)
    }

    /**
     * Decodes audio from a local [File] into a mono [AudioBuffer].
     */
    suspend fun decodeFile(
        file: File,
        maxDurationSec: Double = DEFAULT_MAX_DURATION_SEC
    ): AudioBuffer = decodeFileToPcm(file, maxDurationSec).toAudioBuffer()

    /**
     * Decodes audio from a local [File] into a [DecodedPcm].
     */
    suspend fun decodeFileToPcm(
        file: File,
        maxDurationSec: Double = DEFAULT_MAX_DURATION_SEC
    ): DecodedPcm = withContext(Dispatchers.IO) {
        require(maxDurationSec.isFinite() && maxDurationSec > 0.0) {
            "maxDurationSec must be finite and > 0.0, was $maxDurationSec"
        }
        require(file.exists() && file.isFile) {
            "Audio file does not exist or is not a file: ${file.absolutePath}"
        }
        coroutineContext.ensureActive()

        val normalizedName = MusicTheoryUtil.normalizeFileName(file.name)
        val shouldTryWavFastPath = AudioFormatRegistry.isWavFile(normalizedName) ||
            hasWavHeaderFromFile(file)

        if (shouldTryWavFastPath && file.length() <= MAX_WAV_FAST_PATH_BYTES) {
            val wavResult = try {
                FileInputStream(file).use { stream ->
                    decodeWavStream(stream, normalizedName, maxDurationSec)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (wavResult != null) {
                return@withContext wavResult
            }
        }

        decodeFileWithMediaCodec(file, normalizedName, maxDurationSec)
    }

    /**
     * Resolves an NFC-normalized display name for [uri], safely handling macOS NFD Japanese names.
     */
    fun resolveDisplayName(context: Context, uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameCol >= 0 && cursor.moveToFirst()) cursor.getString(nameCol) else null
            }
        }.getOrNull()

        val rawName = queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "audio"
        return MusicTheoryUtil.normalizeFileName(rawName)
    }

    private suspend fun decodeWavStream(
        inputStream: InputStream,
        fileName: String,
        maxDurationSec: Double
    ): DecodedPcm {
        val bytes = readBoundedBytes(inputStream, MAX_WAV_FAST_PATH_BYTES)
        coroutineContext.ensureActive()
        val decoded = WavCodec.decode(bytes, fileName)
        return trimToMaxDuration(decoded, maxDurationSec)
    }

    private suspend fun readBoundedBytes(inputStream: InputStream, maxBytes: Long): ByteArray {
        val buffer = ByteArray(16 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0L
        while (true) {
            coroutineContext.ensureActive()
            val read = inputStream.read(buffer)
            if (read < 0) break
            total += read
            require(total <= maxBytes) {
                "WAV input exceeds fast-path memory bound ($maxBytes bytes)"
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun trimToMaxDuration(decoded: DecodedPcm, maxDurationSec: Double): DecodedPcm {
        val maxSamplesLong = (maxDurationSec * decoded.sampleRate).toLong()
            .coerceAtMost(Int.MAX_VALUE.toLong())
        val maxSamples = maxSamplesLong.toInt()
        if (decoded.monoSamples.size <= maxSamples) return decoded
        return decoded.copy(monoSamples = decoded.monoSamples.copyOf(maxSamples))
    }

    private fun hasWavHeaderFromUri(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val header = ByteArray(12)
            val count = readFully(stream, header)
            count >= 12 && WavCodec.hasWavSignature(header)
        } ?: false
    }.getOrDefault(false)

    private fun hasWavHeaderFromFile(file: File): Boolean = runCatching {
        FileInputStream(file).use { stream ->
            val header = ByteArray(12)
            val count = readFully(stream, header)
            count >= 12 && WavCodec.hasWavSignature(header)
        }
    }.getOrDefault(false)

    private fun readFully(stream: InputStream, target: ByteArray): Int {
        var offset = 0
        while (offset < target.size) {
            val read = stream.read(target, offset, target.size - offset)
            if (read < 0) break
            offset += read
        }
        return offset
    }

    private suspend fun decodeUriWithMediaCodec(
        context: Context,
        uri: Uri,
        fileName: String,
        maxDurationSec: Double
    ): DecodedPcm {
        var extractor: MediaExtractor? = null
        var afd = runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r") }.getOrNull()
        var pfd = if (afd == null) {
            context.contentResolver.openFileDescriptor(uri, "r")
        } else {
            null
        }
        try {
            val mediaExtractor = MediaExtractor()
            extractor = mediaExtractor
            when {
                afd != null -> {
                    if (afd.declaredLength >= 0L) {
                        mediaExtractor.setDataSource(afd.fileDescriptor, afd.startOffset, afd.declaredLength)
                    } else {
                        mediaExtractor.setDataSource(afd.fileDescriptor)
                    }
                }

                pfd != null -> {
                    mediaExtractor.setDataSource(pfd.fileDescriptor)
                }

                else -> throw IllegalArgumentException("Unable to open audio URI: $uri")
            }
            return decodeWithExtractor(mediaExtractor, fileName, maxDurationSec)
        } finally {
            runCatching { extractor?.release() }
            runCatching { afd?.close() }
            runCatching { pfd?.close() }
            afd = null
            pfd = null
        }
    }

    private suspend fun decodeFileWithMediaCodec(
        file: File,
        fileName: String,
        maxDurationSec: Double
    ): DecodedPcm {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            return decodeWithExtractor(extractor, fileName, maxDurationSec)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private suspend fun decodeWithExtractor(
        extractor: MediaExtractor,
        fileName: String,
        maxDurationSec: Double
    ): DecodedPcm {
        var audioTrackIndex = -1
        var audioTrackFormat: MediaFormat? = null
        var mime = ""

        for (trackIndex in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(trackIndex)
            val trackMime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (trackMime.startsWith("audio/")) {
                audioTrackIndex = trackIndex
                audioTrackFormat = format
                mime = trackMime
                break
            }
        }

        require(audioTrackIndex >= 0 && audioTrackFormat != null) {
            "No audio track found in '$fileName'"
        }

        extractor.selectTrack(audioTrackIndex)

        var actualSampleRate = audioTrackFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44100)
        var actualChannelCount = audioTrackFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1)
        var actualPcmEncoding = audioTrackFormat.getIntegerOrDefault(
            MediaFormat.KEY_PCM_ENCODING,
            AudioFormat.ENCODING_PCM_16BIT
        )

        var maxSamples = computeMaxSamples(maxDurationSec, actualSampleRate)
        val accumulator = ChunkedFloatAccumulator()

        val codec = MediaCodec.createDecoderByType(mime)
        var codecStarted = false
        try {
            codec.configure(audioTrackFormat, null, null, 0)
            codec.start()
            codecStarted = true

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var consecutiveIdleSpins = 0

            while (!outputDone) {
                coroutineContext.ensureActive()
                var madeProgress = false

                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        madeProgress = true
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                        if (inputBuffer != null) {
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                                val sampleFlags = extractor.sampleFlags
                                codec.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    sampleSize,
                                    presentationTimeUs,
                                    sampleFlags
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFormat = codec.outputFormat
                        actualSampleRate = outFormat.getIntegerOrDefault(
                            MediaFormat.KEY_SAMPLE_RATE,
                            actualSampleRate
                        ).coerceAtLeast(1)
                        actualChannelCount = outFormat.getIntegerOrDefault(
                            MediaFormat.KEY_CHANNEL_COUNT,
                            actualChannelCount
                        ).coerceAtLeast(1)
                        actualPcmEncoding = outFormat.getIntegerOrDefault(
                            MediaFormat.KEY_PCM_ENCODING,
                            actualPcmEncoding
                        )
                        maxSamples = computeMaxSamples(maxDurationSec, actualSampleRate)
                        madeProgress = true
                    }

                    outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        // Handled below via consecutiveIdleSpins stall guard.
                    }

                    outputIndex >= 0 -> {
                        madeProgress = true
                        try {
                            val outputBuffer = codec.getOutputBuffer(outputIndex)
                            if (outputBuffer != null && bufferInfo.size > 0) {
                                val remainingCapacity = (maxSamples - accumulator.size).coerceAtLeast(0)
                                if (remainingCapacity > 0) {
                                    downmixBufferToMono(
                                        buffer = outputBuffer,
                                        offset = bufferInfo.offset,
                                        size = bufferInfo.size,
                                        channelCount = actualChannelCount,
                                        pcmEncoding = actualPcmEncoding,
                                        maxFramesToAppend = remainingCapacity,
                                        accumulator = accumulator
                                    )
                                }
                                if (accumulator.size >= maxSamples) {
                                    outputDone = true
                                }
                            }
                        } finally {
                            codec.releaseOutputBuffer(outputIndex, false)
                        }

                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }

                    else -> {
                        // Ignore legacy status codes without referencing deprecated constants.
                    }
                }

                if (madeProgress) {
                    consecutiveIdleSpins = 0
                } else {
                    consecutiveIdleSpins++
                    if (inputDone) {
                        if (consecutiveIdleSpins >= MAX_EOS_TRY_AGAIN_SPINS) {
                            outputDone = true
                        }
                    } else if (consecutiveIdleSpins >= MAX_ACTIVE_TRY_AGAIN_SPINS) {
                        throw IllegalStateException(
                            "MediaCodec stalled without progress while decoding '$fileName'"
                        )
                    }
                }
            }
        } finally {
            if (codecStarted) {
                runCatching { codec.stop() }
            }
            runCatching { codec.release() }
        }

        return DecodedPcm(
            monoSamples = accumulator.toFloatArray(),
            sampleRate = actualSampleRate,
            channelCount = actualChannelCount,
            sourceFileName = fileName
        )
    }

    private fun downmixBufferToMono(
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        channelCount: Int,
        pcmEncoding: Int,
        maxFramesToAppend: Int,
        accumulator: ChunkedFloatAccumulator
    ) {
        val channels = channelCount.coerceAtLeast(1)
        val invChannels = 1.0f / channels.toFloat()
        val view = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        view.position(offset)
        view.limit((offset + size).coerceAtMost(view.capacity()))

        val encoding24Bit = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AudioFormat.ENCODING_PCM_24BIT_PACKED
        } else {
            ENCODING_PCM_24BIT_PACKED_COMPAT
        }
        val encoding32Bit = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AudioFormat.ENCODING_PCM_32BIT
        } else {
            ENCODING_PCM_32BIT_COMPAT
        }

        when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val frameBytes = channels * 4
                val frameCount = minOf(view.remaining() / frameBytes, maxFramesToAppend)
                for (frame in 0 until frameCount) {
                    var sum = 0f
                    for (ch in 0 until channels) {
                        val s = view.float
                        sum += if (s.isFinite()) s else 0f
                    }
                    accumulator.append(sum * invChannels)
                }
            }

            AudioFormat.ENCODING_PCM_8BIT -> {
                val frameBytes = channels
                val frameCount = minOf(view.remaining() / frameBytes, maxFramesToAppend)
                for (frame in 0 until frameCount) {
                    var sum = 0f
                    for (ch in 0 until channels) {
                        val unsigned = view.get().toInt() and 0xFF
                        sum += (unsigned - 128) / 128.0f
                    }
                    accumulator.append(sum * invChannels)
                }
            }

            encoding24Bit -> {
                val frameBytes = channels * 3
                val frameCount = minOf(view.remaining() / frameBytes, maxFramesToAppend)
                for (frame in 0 until frameCount) {
                    var sum = 0.0
                    for (ch in 0 until channels) {
                        val b0 = view.get().toInt() and 0xFF
                        val b1 = view.get().toInt() and 0xFF
                        val b2 = view.get().toInt()
                        val signed24 = (b2 shl 16) or (b1 shl 8) or b0
                        sum += signed24 / 8388608.0
                    }
                    accumulator.append((sum / channels.toDouble()).toFloat())
                }
            }

            encoding32Bit -> {
                val frameBytes = channels * 4
                val frameCount = minOf(view.remaining() / frameBytes, maxFramesToAppend)
                for (frame in 0 until frameCount) {
                    var sum = 0.0
                    for (ch in 0 until channels) {
                        sum += view.int / 2147483648.0
                    }
                    accumulator.append((sum / channels.toDouble()).toFloat())
                }
            }

            else -> {
                // Default PCM 16-bit signed little-endian.
                val frameBytes = channels * 2
                val frameCount = minOf(view.remaining() / frameBytes, maxFramesToAppend)
                for (frame in 0 until frameCount) {
                    var sum = 0f
                    for (ch in 0 until channels) {
                        sum += view.short / 32768.0f
                    }
                    accumulator.append(sum * invChannels)
                }
            }
        }
    }

    private fun computeMaxSamples(maxDurationSec: Double, sampleRate: Int): Int {
        val raw = (maxDurationSec * sampleRate.toDouble()).toLong()
        return raw.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, defaultValue: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(defaultValue) else defaultValue

    /**
     * Chunked primitive float buffer that grows in fixed-size blocks (256 KB per chunk) to avoid
     * 2x heap spikes when decoding long rehearsal recordings on Android.
     */
    private class ChunkedFloatAccumulator(
        private val chunkSize: Int = 65_536
    ) {
        private val chunks = ArrayList<FloatArray>()
        private var currentChunk = FloatArray(chunkSize)
        private var currentOffset = 0
        var size: Int = 0
            private set

        fun append(sample: Float) {
            if (currentOffset == chunkSize) {
                chunks.add(currentChunk)
                currentChunk = FloatArray(chunkSize)
                currentOffset = 0
            }
            currentChunk[currentOffset++] = if (sample.isFinite()) sample else 0f
            size++
        }

        fun toFloatArray(): FloatArray {
            val result = FloatArray(size)
            var destPos = 0
            for (chunk in chunks) {
                chunk.copyInto(result, destinationOffset = destPos)
                destPos += chunk.size
            }
            if (currentOffset > 0) {
                currentChunk.copyInto(result, destinationOffset = destPos, startIndex = 0, endIndex = currentOffset)
            }
            return result
        }
    }

    companion object {
        /** Default safety cap on decoded audio length (20 minutes). */
        const val DEFAULT_MAX_DURATION_SEC: Double = 20.0 * 60.0

        private const val MAX_WAV_FAST_PATH_BYTES: Long = 256L * 1024L * 1024L
        private const val CODEC_TIMEOUT_US: Long = 10_000L
        private const val MAX_EOS_TRY_AGAIN_SPINS: Int = 500
        private const val MAX_ACTIVE_TRY_AGAIN_SPINS: Int = 1_000
        private const val ENCODING_PCM_24BIT_PACKED_COMPAT: Int = 21
        private const val ENCODING_PCM_32BIT_COMPAT: Int = 22
    }
}
