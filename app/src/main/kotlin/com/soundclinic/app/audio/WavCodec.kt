package com.soundclinic.app.audio

import com.soundclinic.model.AudioBuffer
import com.soundclinic.model.MusicTheoryUtil
import java.io.RandomAccessFile

/**
 * Decoded mono PCM audio data along with source channel and sample-rate metadata.
 */
data class DecodedPcm(
    val monoSamples: FloatArray,
    val sampleRate: Int,
    val channelCount: Int,
    val sourceFileName: String
) {
    init {
        require(sampleRate > 0) { "DecodedPcm.sampleRate must be > 0, was $sampleRate" }
        require(channelCount >= 1) { "DecodedPcm.channelCount must be >= 1, was $channelCount" }
    }

    /** Converts this decoded PCM payload into a `:core:model` [AudioBuffer]. */
    fun toAudioBuffer(): AudioBuffer = AudioBuffer(
        samples = monoSamples,
        sampleRate = sampleRate,
        sourceFileName = sourceFileName
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecodedPcm) return false
        return monoSamples.contentEquals(other.monoSamples) &&
            sampleRate == other.sampleRate &&
            channelCount == other.channelCount &&
            sourceFileName == other.sourceFileName
    }

    override fun hashCode(): Int {
        var result = monoSamples.contentHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + channelCount
        result = 31 * result + sourceFileName.hashCode()
        return result
    }
}

/**
 * Pure Kotlin RIFF/WAVE encoder and decoder supporting 8-bit, 16-bit, 24-bit, 32-bit PCM,
 * and 32-bit IEEE float waveforms with arbitrary channel counts and unknown chunk skipping.
 */
object WavCodec {
    const val WAV_HEADER_SIZE: Int = 44

    private const val FORMAT_PCM: Int = 1
    private const val FORMAT_IEEE_FLOAT: Int = 3
    private const val FORMAT_EXTENSIBLE: Int = 0xFFFE
    private const val MAX_RIFF_DATA_BYTES: Long = 0xFFFF_FFFFL - 36L

    /**
     * Decodes a RIFF/WAVE byte array into a mono floating-point [DecodedPcm].
     *
     * Supports PCM 8-bit (unsigned), 16-bit LE, 24-bit LE, 32-bit LE, and 32-bit IEEE float LE
     * across arbitrary channel counts, downmixing multi-channel audio by arithmetic mean.
     * Unknown RIFF subchunks (such as `LIST`, `JUNK`, `bext`, `fact`) are skipped safely.
     */
    fun decode(bytes: ByteArray, fileName: String = "recording.wav"): DecodedPcm {
        require(bytes.size >= 12) {
            "WAV data is too short (${bytes.size} bytes); expected at least 12 bytes for RIFF header"
        }
        require(matchesAscii(bytes, 0, "RIFF")) { "Missing 'RIFF' signature in WAV header" }
        require(matchesAscii(bytes, 8, "WAVE")) { "Missing 'WAVE' signature in WAV header" }

        var fmtFound = false
        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var blockAlign = 0
        var bitsPerSample = 0

        var dataOffset = -1
        var dataSize = -1L

        var offset = 12L
        val totalLen = bytes.size.toLong()
        while (offset + 8L <= totalLen) {
            val chunkOffset = offset.toInt()
            val chunkId = readAscii(bytes, chunkOffset, 4)
            val chunkSize = readUInt32LE(bytes, chunkOffset + 4)
            val chunkDataStart = offset + 8L
            val chunkDataEnd = chunkDataStart + chunkSize

            require(chunkSize >= 0L && chunkDataEnd <= totalLen) {
                "WAV chunk '$chunkId' at offset $offset is truncated or corrupt " +
                    "(declared $chunkSize bytes, available ${totalLen - chunkDataStart} bytes)"
            }

            when (chunkId) {
                "fmt " -> {
                    require(chunkSize >= 16L) {
                        "WAV 'fmt ' chunk is too small ($chunkSize bytes); expected at least 16"
                    }
                    val fmtStart = chunkDataStart.toInt()
                    val rawFormat = readUInt16LE(bytes, fmtStart)
                    channels = readUInt16LE(bytes, fmtStart + 2)
                    val rawSampleRate = readUInt32LE(bytes, fmtStart + 4)
                    blockAlign = readUInt16LE(bytes, fmtStart + 12)
                    bitsPerSample = readUInt16LE(bytes, fmtStart + 14)

                    audioFormat = if (rawFormat == FORMAT_EXTENSIBLE) {
                        require(chunkSize >= 40L) {
                            "WAV extensible 'fmt ' chunk must be at least 40 bytes, was $chunkSize"
                        }
                        readUInt16LE(bytes, fmtStart + 24)
                    } else {
                        rawFormat
                    }

                    require(channels >= 1) { "Invalid WAV channel count: $channels" }
                    require(rawSampleRate in 1L..Int.MAX_VALUE.toLong()) {
                        "Invalid WAV sample rate: $rawSampleRate"
                    }
                    sampleRate = rawSampleRate.toInt()
                    validateFormat(audioFormat, bitsPerSample, channels, blockAlign)
                    fmtFound = true
                }

                "data" -> {
                    if (dataOffset < 0) {
                        dataOffset = chunkDataStart.toInt()
                        dataSize = chunkSize
                    }
                }

                else -> {
                    // Skip unknown metadata/padding chunks (e.g., LIST, JUNK, bext, fact).
                }
            }

            // RIFF chunks are word-aligned (padded by 1 byte when chunkSize is odd).
            val paddedEnd = if ((chunkSize and 1L) == 1L && chunkDataEnd < totalLen) {
                chunkDataEnd + 1L
            } else {
                chunkDataEnd
            }
            offset = paddedEnd
        }

        require(fmtFound) { "WAV file is missing required 'fmt ' chunk" }
        require(dataOffset >= 0 && dataSize >= 0L) { "WAV file is missing required 'data' chunk" }
        require(dataSize % blockAlign.toLong() == 0L) {
            "WAV 'data' chunk size ($dataSize) is not aligned to blockAlign ($blockAlign)"
        }

        val frameCountLong = dataSize / blockAlign.toLong()
        require(frameCountLong <= Int.MAX_VALUE.toLong()) {
            "WAV frame count exceeds supported limit: $frameCountLong"
        }
        val frameCount = frameCountLong.toInt()
        val monoSamples = decodeFramesToMono(
            bytes = bytes,
            dataOffset = dataOffset,
            frameCount = frameCount,
            channels = channels,
            audioFormat = audioFormat,
            bitsPerSample = bitsPerSample,
            blockAlign = blockAlign
        )

        return DecodedPcm(
            monoSamples = monoSamples,
            sampleRate = sampleRate,
            channelCount = channels,
            sourceFileName = MusicTheoryUtil.normalizeFileName(fileName)
        )
    }

    /**
     * Encodes 16-bit mono PCM samples into a complete RIFF/WAVE byte array.
     */
    fun encodePcm16Mono(samples: ShortArray, sampleRate: Int): ByteArray {
        require(sampleRate > 0) { "sampleRate must be > 0, was $sampleRate" }
        val dataSizeBytes = samples.size.toLong() * 2L
        require(dataSizeBytes <= MAX_RIFF_DATA_BYTES) {
            "PCM data size exceeds WAV RIFF 32-bit limit: $dataSizeBytes"
        }

        val header = buildWavHeader(
            sampleRate = sampleRate,
            channels = 1,
            bitsPerSample = 16,
            dataSizeBytes = dataSizeBytes
        )
        val output = ByteArray(WAV_HEADER_SIZE + samples.size * 2)
        header.copyInto(output, destinationOffset = 0)

        var pos = WAV_HEADER_SIZE
        for (sample in samples) {
            val value = sample.toInt()
            output[pos] = (value and 0xFF).toByte()
            output[pos + 1] = ((value ushr 8) and 0xFF).toByte()
            pos += 2
        }
        return output
    }

    /**
     * Writes (or overwrites) a 44-byte RIFF/WAVE PCM header at offset 0 of [out].
     *
     * Intended for streaming [android.media.AudioRecord] output: write a placeholder header with
     * `dataSizeBytes = 0L` before streaming PCM frames, then call again on stop with the final
     * byte count.
     */
    fun writeWavHeader(
        out: RandomAccessFile,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        dataSizeBytes: Long
    ) {
        val header = buildWavHeader(
            sampleRate = sampleRate,
            channels = channels,
            bitsPerSample = bitsPerSample,
            dataSizeBytes = dataSizeBytes
        )
        out.seek(0L)
        out.write(header)
    }

    /**
     * Returns true if [bytes] begins with a valid `RIFF....WAVE` header prefix.
     */
    fun hasWavSignature(bytes: ByteArray): Boolean =
        bytes.size >= 12 && matchesAscii(bytes, 0, "RIFF") && matchesAscii(bytes, 8, "WAVE")

    internal fun buildWavHeader(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        dataSizeBytes: Long
    ): ByteArray {
        require(sampleRate > 0) { "sampleRate must be > 0, was $sampleRate" }
        require(channels in 1..65535) { "channels must be in 1..65535, was $channels" }
        require(bitsPerSample in setOf(8, 16, 24, 32)) {
            "bitsPerSample must be 8, 16, 24, or 32, was $bitsPerSample"
        }
        require(dataSizeBytes in 0L..MAX_RIFF_DATA_BYTES) {
            "dataSizeBytes must be in 0..$MAX_RIFF_DATA_BYTES, was $dataSizeBytes"
        }

        val bytesPerSample = bitsPerSample / 8
        val blockAlign = channels * bytesPerSample
        val byteRate = sampleRate.toLong() * blockAlign.toLong()
        val riffChunkSize = 36L + dataSizeBytes

        val header = ByteArray(WAV_HEADER_SIZE)
        writeAscii(header, 0, "RIFF")
        writeUInt32LE(header, 4, riffChunkSize)
        writeAscii(header, 8, "WAVE")
        writeAscii(header, 12, "fmt ")
        writeUInt32LE(header, 16, 16L) // PCM fmt chunk size
        writeUInt16LE(header, 20, FORMAT_PCM)
        writeUInt16LE(header, 22, channels)
        writeUInt32LE(header, 24, sampleRate.toLong())
        writeUInt32LE(header, 28, byteRate)
        writeUInt16LE(header, 32, blockAlign)
        writeUInt16LE(header, 34, bitsPerSample)
        writeAscii(header, 36, "data")
        writeUInt32LE(header, 40, dataSizeBytes)
        return header
    }

    private fun validateFormat(
        audioFormat: Int,
        bitsPerSample: Int,
        channels: Int,
        blockAlign: Int
    ) {
        when (audioFormat) {
            FORMAT_PCM -> require(bitsPerSample in setOf(8, 16, 24, 32)) {
                "Unsupported WAV PCM bit depth: $bitsPerSample"
            }

            FORMAT_IEEE_FLOAT -> require(bitsPerSample == 32) {
                "Unsupported WAV IEEE float bit depth: $bitsPerSample"
            }

            else -> throw IllegalArgumentException(
                "Unsupported WAV audio format tag: $audioFormat"
            )
        }
        val minBlockAlign = channels * (bitsPerSample / 8)
        require(blockAlign >= minBlockAlign) {
            "Invalid WAV blockAlign ($blockAlign) for $channels ch x $bitsPerSample-bit"
        }
    }

    private fun decodeFramesToMono(
        bytes: ByteArray,
        dataOffset: Int,
        frameCount: Int,
        channels: Int,
        audioFormat: Int,
        bitsPerSample: Int,
        blockAlign: Int
    ): FloatArray {
        val output = FloatArray(frameCount)
        val bytesPerSample = bitsPerSample / 8
        val invChannels = 1.0 / channels.toDouble()

        var frameStart = dataOffset
        for (frame in 0 until frameCount) {
            var sum = 0.0
            var sampleOffset = frameStart
            for (ch in 0 until channels) {
                val sample = when (audioFormat) {
                    FORMAT_PCM -> when (bitsPerSample) {
                        8 -> ((bytes[sampleOffset].toInt() and 0xFF) - 128) / 128.0
                        16 -> {
                            val lo = bytes[sampleOffset].toInt() and 0xFF
                            val hi = bytes[sampleOffset + 1].toInt()
                            ((hi shl 8) or lo).toDouble() / 32768.0
                        }

                        24 -> {
                            val b0 = bytes[sampleOffset].toInt() and 0xFF
                            val b1 = bytes[sampleOffset + 1].toInt() and 0xFF
                            val b2 = bytes[sampleOffset + 2].toInt() // sign-extended
                            val signed24 = (b2 shl 16) or (b1 shl 8) or b0
                            signed24.toDouble() / 8388608.0
                        }

                        32 -> {
                            val signed32 = readInt32LE(bytes, sampleOffset)
                            signed32.toDouble() / 2147483648.0
                        }

                        else -> error("Unreachable bit depth: $bitsPerSample")
                    }

                    FORMAT_IEEE_FLOAT -> {
                        val rawFloat = Float.fromBits(readInt32LE(bytes, sampleOffset))
                        if (rawFloat.isFinite()) rawFloat.toDouble() else 0.0
                    }

                    else -> error("Unreachable audio format: $audioFormat")
                }
                sum += sample
                sampleOffset += bytesPerSample
            }
            val mono = (sum * invChannels).toFloat()
            output[frame] = if (mono.isFinite()) mono else 0f
            frameStart += blockAlign
        }
        return output
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, expected: String): Boolean {
        if (offset < 0 || offset + expected.length > bytes.size) return false
        for (i in expected.indices) {
            if (bytes[offset + i].toInt().toChar() != expected[i]) return false
        }
        return true
    }

    private fun readAscii(bytes: ByteArray, offset: Int, length: Int): String {
        val chars = CharArray(length)
        for (i in 0 until length) {
            chars[i] = (bytes[offset + i].toInt() and 0xFF).toChar()
        }
        return String(chars)
    }

    private fun readUInt16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readInt32LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
        readInt32LE(bytes, offset).toLong() and 0xFFFF_FFFFL

    private fun writeAscii(buffer: ByteArray, offset: Int, text: String) {
        for (i in text.indices) {
            buffer[offset + i] = text[i].code.toByte()
        }
    }

    private fun writeUInt16LE(buffer: ByteArray, offset: Int, value: Int) {
        buffer[offset] = (value and 0xFF).toByte()
        buffer[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeUInt32LE(buffer: ByteArray, offset: Int, value: Long) {
        buffer[offset] = (value and 0xFFL).toByte()
        buffer[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        buffer[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        buffer[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }
}
