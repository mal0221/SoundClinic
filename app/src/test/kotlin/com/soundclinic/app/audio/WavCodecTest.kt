package com.soundclinic.app.audio

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WavCodecTest {

    @Test
    fun roundTripEncodeDecodePcm16Mono() {
        val sampleRate = 48_000
        val count = 1024
        val originalShorts = ShortArray(count) { i ->
            val sine = sin(2.0 * PI * 440.0 * i / sampleRate)
            (sine * 30_000.0).toInt().toShort()
        }

        val wavBytes = WavCodec.encodePcm16Mono(originalShorts, sampleRate)
        assertEquals(WavCodec.WAV_HEADER_SIZE + count * 2, wavBytes.size)
        assertTrue(WavCodec.hasWavSignature(wavBytes))

        // Also test NFD Japanese filename normalization through decode()
        val nfdName = "録音テス\u3099ト.wav"
        val decoded = WavCodec.decode(wavBytes, fileName = nfdName)
        assertEquals(sampleRate, decoded.sampleRate)
        assertEquals(1, decoded.channelCount)
        assertEquals("録音テズト.wav", decoded.sourceFileName)
        assertEquals(count, decoded.monoSamples.size)

        for (i in 0 until count) {
            val expected = originalShorts[i] / 32768.0f
            assertEquals("Sample mismatch at $i", expected, decoded.monoSamples[i], 1e-6f)
        }

        val audioBuffer = decoded.toAudioBuffer()
        assertEquals(sampleRate, audioBuffer.sampleRate)
        assertEquals("録音テズト.wav", audioBuffer.sourceFileName)
        assertArrayEquals(decoded.monoSamples, audioBuffer.samples, 0f)
    }

    @Test
    fun writeWavHeaderStreamingRoundTrip() {
        val tempFile = File.createTempFile("wavcodec_stream_", ".wav")
        try {
            val sampleRate = 44_100
            val samples = shortArrayOf(0, 16384, -16384, 32767, -32768)
            RandomAccessFile(tempFile, "rw").use { raf ->
                WavCodec.writeWavHeader(raf, sampleRate, channels = 1, bitsPerSample = 16, dataSizeBytes = 0L)
                for (s in samples) {
                    val v = s.toInt()
                    raf.write(v and 0xFF)
                    raf.write((v ushr 8) and 0xFF)
                }
                WavCodec.writeWavHeader(
                    raf,
                    sampleRate,
                    channels = 1,
                    bitsPerSample = 16,
                    dataSizeBytes = samples.size.toLong() * 2L
                )
            }

            val decoded = WavCodec.decode(tempFile.readBytes(), tempFile.name)
            assertEquals(sampleRate, decoded.sampleRate)
            assertEquals(1, decoded.channelCount)
            assertEquals(samples.size, decoded.monoSamples.size)
            assertEquals(0.0f, decoded.monoSamples[0], 1e-6f)
            assertEquals(0.5f, decoded.monoSamples[1], 1e-6f)
            assertEquals(-0.5f, decoded.monoSamples[2], 1e-6f)
            assertEquals(32767f / 32768f, decoded.monoSamples[3], 1e-6f)
            assertEquals(-1.0f, decoded.monoSamples[4], 1e-6f)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun decode8BitUnsignedPcm() {
        val pcm8 = byteArrayOf(0, 64, 128.toByte(), 192.toByte(), 255.toByte())
        val wav = buildCustomWav(
            audioFormat = 1,
            channels = 1,
            sampleRate = 22_050,
            bitsPerSample = 8,
            dataBytes = pcm8
        )

        val decoded = WavCodec.decode(wav)
        assertEquals(22_050, decoded.sampleRate)
        assertEquals(1, decoded.channelCount)
        assertEquals(-1.0f, decoded.monoSamples[0], 1e-6f)
        assertEquals(-0.5f, decoded.monoSamples[1], 1e-6f)
        assertEquals(0.0f, decoded.monoSamples[2], 1e-6f)
        assertEquals(0.5f, decoded.monoSamples[3], 1e-6f)
        assertEquals(127f / 128f, decoded.monoSamples[4], 1e-6f)
    }

    @Test
    fun decode24BitSignedLittleEndianPcm() {
        val values24 = intArrayOf(0, 4_194_304, -4_194_304, 8_388_607, -8_388_608)
        val data = ByteArray(values24.size * 3)
        for (i in values24.indices) {
            val v = values24[i]
            data[i * 3] = (v and 0xFF).toByte()
            data[i * 3 + 1] = ((v ushr 8) and 0xFF).toByte()
            data[i * 3 + 2] = ((v ushr 16) and 0xFF).toByte()
        }

        val wav = buildCustomWav(
            audioFormat = 1,
            channels = 1,
            sampleRate = 48_000,
            bitsPerSample = 24,
            dataBytes = data
        )

        val decoded = WavCodec.decode(wav)
        assertEquals(48_000, decoded.sampleRate)
        assertEquals(5, decoded.monoSamples.size)
        assertEquals(0.0f, decoded.monoSamples[0], 1e-6f)
        assertEquals(0.5f, decoded.monoSamples[1], 1e-6f)
        assertEquals(-0.5f, decoded.monoSamples[2], 1e-6f)
        assertEquals(8_388_607f / 8_388_608f, decoded.monoSamples[3], 1e-6f)
        assertEquals(-1.0f, decoded.monoSamples[4], 1e-6f)
    }

    @Test
    fun decode32BitIeeeFloatAndSanitizeNonFinite() {
        val floatValues = floatArrayOf(-1.0f, -0.25f, 0.0f, 0.75f, 1.0f, Float.NaN)
        val data = ByteArray(floatValues.size * 4)
        for (i in floatValues.indices) {
            val bits = floatValues[i].toRawBits()
            data[i * 4] = (bits and 0xFF).toByte()
            data[i * 4 + 1] = ((bits ushr 8) and 0xFF).toByte()
            data[i * 4 + 2] = ((bits ushr 16) and 0xFF).toByte()
            data[i * 4 + 3] = ((bits ushr 24) and 0xFF).toByte()
        }

        val wav = buildCustomWav(
            audioFormat = 3,
            channels = 1,
            sampleRate = 44_100,
            bitsPerSample = 32,
            dataBytes = data
        )

        val decoded = WavCodec.decode(wav)
        assertEquals(44_100, decoded.sampleRate)
        assertEquals(floatValues.size, decoded.monoSamples.size)
        assertEquals(-1.0f, decoded.monoSamples[0], 1e-6f)
        assertEquals(-0.25f, decoded.monoSamples[1], 1e-6f)
        assertEquals(0.0f, decoded.monoSamples[2], 1e-6f)
        assertEquals(0.75f, decoded.monoSamples[3], 1e-6f)
        assertEquals(1.0f, decoded.monoSamples[4], 1e-6f)
        assertEquals(0.0f, decoded.monoSamples[5], 1e-6f)
        // Must convert to AudioBuffer without failing finiteness checks
        assertEquals(6, decoded.toAudioBuffer().samples.size)
    }

    @Test
    fun stereoToMonoDownmix() {
        // Frame 0: L=+0.5, R=-0.5 -> 0.0
        // Frame 1: L=+0.75, R=+0.25 -> +0.5
        // Frame 2: L=-1.0, R=-0.5 -> -0.75
        val interleaved = shortArrayOf(
            16384, -16384,
            24576, 8192,
            -32768, -16384
        )
        val data = ByteArray(interleaved.size * 2)
        for (i in interleaved.indices) {
            val v = interleaved[i].toInt()
            data[i * 2] = (v and 0xFF).toByte()
            data[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }

        val wav = buildCustomWav(
            audioFormat = 1,
            channels = 2,
            sampleRate = 48_000,
            bitsPerSample = 16,
            dataBytes = data
        )

        val decoded = WavCodec.decode(wav)
        assertEquals(2, decoded.channelCount)
        assertEquals(3, decoded.monoSamples.size)
        assertEquals(0.0f, decoded.monoSamples[0], 1e-5f)
        assertEquals(0.5f, decoded.monoSamples[1], 1e-5f)
        assertEquals(-0.75f, decoded.monoSamples[2], 1e-5f)
    }

    @Test
    fun skipsUnknownRiffChunksIncludingOddLengthPadding() {
        val samples = shortArrayOf(8192, -8192, 16384)
        val pcmBytes = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            pcmBytes[i * 2] = (v and 0xFF).toByte()
            pcmBytes[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }

        val wav = buildCustomWav(
            audioFormat = 1,
            channels = 1,
            sampleRate = 44_100,
            bitsPerSample = 16,
            dataBytes = pcmBytes,
            extraLeadingChunks = listOf(
                "JUNK" to ByteArray(7) { 0x55 }, // odd size -> requires 1 pad byte
                "bext" to ByteArray(20) { 0x11 }
            ),
            extraTrailingChunks = listOf(
                "LIST" to "INFOINAM\u0005Test\u0000".encodeToByteArray()
            )
        )

        val decoded = WavCodec.decode(wav, "with_metadata.wav")
        assertEquals(44_100, decoded.sampleRate)
        assertEquals(3, decoded.monoSamples.size)
        assertEquals(0.25f, decoded.monoSamples[0], 1e-5f)
        assertEquals(-0.25f, decoded.monoSamples[1], 1e-5f)
        assertEquals(0.5f, decoded.monoSamples[2], 1e-5f)
    }

    @Test
    fun rejectsTruncatedAndCorruptWavInputs() {
        val valid = WavCodec.encodePcm16Mono(shortArrayOf(100, 200, 300, 400), 44_100)

        // Empty / too short
        assertIllegalArgument { WavCodec.decode(ByteArray(0)) }
        assertIllegalArgument { WavCodec.decode(ByteArray(11)) }

        // Bad RIFF signature
        val badRiff = valid.copyOf().apply { this[0] = 'X'.code.toByte() }
        assertFalse(WavCodec.hasWavSignature(badRiff))
        assertIllegalArgument { WavCodec.decode(badRiff) }

        // Bad WAVE signature
        val badWave = valid.copyOf().apply { this[8] = 'M'.code.toByte() }
        assertIllegalArgument { WavCodec.decode(badWave) }

        // Truncated data payload (declared 8 bytes, actual 5 bytes)
        val truncatedData = valid.copyOf(valid.size - 3)
        assertIllegalArgument { WavCodec.decode(truncatedData) }

        // Missing data chunk (header stops after fmt)
        val missingData = valid.copyOf(36)
        assertIllegalArgument { WavCodec.decode(missingData) }

        // Unaligned 16-bit data chunk size (3 bytes for 2-byte frames)
        val unaligned = buildCustomWav(
            audioFormat = 1,
            channels = 1,
            sampleRate = 44_100,
            bitsPerSample = 16,
            dataBytes = byteArrayOf(1, 2, 3)
        )
        assertIllegalArgument { WavCodec.decode(unaligned) }

        // Unsupported audio format tag (e.g., 6 = A-law)
        val unsupportedFmt = buildCustomWav(
            audioFormat = 6,
            channels = 1,
            sampleRate = 44_100,
            bitsPerSample = 8,
            dataBytes = byteArrayOf(0, 1)
        )
        assertIllegalArgument { WavCodec.decode(unsupportedFmt) }
    }

    @Test
    fun decodedPcmEqualsAndHashCode() {
        val a = DecodedPcm(floatArrayOf(0.1f, -0.2f), 48_000, 2, "a.wav")
        val b = DecodedPcm(floatArrayOf(0.1f, -0.2f), 48_000, 2, "a.wav")
        val c = DecodedPcm(floatArrayOf(0.1f, 0.2f), 48_000, 2, "a.wav")

        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }

    private fun assertIllegalArgument(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected IllegalArgumentException to be thrown")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }

    private fun buildCustomWav(
        audioFormat: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        dataBytes: ByteArray,
        extraLeadingChunks: List<Pair<String, ByteArray>> = emptyList(),
        extraTrailingChunks: List<Pair<String, ByteArray>> = emptyList()
    ): ByteArray {
        val body = ByteArrayOutputStream()

        fun writeChunk(id: String, payload: ByteArray) {
            body.write(id.toByteArray(Charsets.US_ASCII))
            writeInt32LE(body, payload.size)
            body.write(payload)
            if (payload.size % 2 == 1) {
                body.write(0)
            }
        }

        for ((id, payload) in extraLeadingChunks) {
            writeChunk(id, payload)
        }

        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        val fmtPayload = ByteArrayOutputStream().apply {
            writeInt16LE(this, audioFormat)
            writeInt16LE(this, channels)
            writeInt32LE(this, sampleRate)
            writeInt32LE(this, byteRate)
            writeInt16LE(this, blockAlign)
            writeInt16LE(this, bitsPerSample)
        }.toByteArray()
        writeChunk("fmt ", fmtPayload)
        writeChunk("data", dataBytes)

        for ((id, payload) in extraTrailingChunks) {
            writeChunk(id, payload)
        }

        val bodyBytes = body.toByteArray()
        val riff = ByteArrayOutputStream()
        riff.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeInt32LE(riff, 4 + bodyBytes.size)
        riff.write("WAVE".toByteArray(Charsets.US_ASCII))
        riff.write(bodyBytes)
        return riff.toByteArray()
    }

    private fun writeInt16LE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun writeInt32LE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
