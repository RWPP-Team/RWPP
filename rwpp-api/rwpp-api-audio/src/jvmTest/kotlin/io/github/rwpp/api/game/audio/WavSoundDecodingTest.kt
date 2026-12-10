package io.github.rwpp.api.game.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WavSoundDecodingTest {
    private fun makeWav(
        channels: Int = 1,
        sampleRate: Int = 44_100,
        bitsPerSample: Int = 16,
        pcmBytes: ByteArray = byteArrayOf(0x01, 0x02, 0x03, 0x04),
        includeJunkChunk: Boolean = false,
    ): ByteArray {
        val junkChunkSize = if (includeJunkChunk) 8 + 4 else 0
        val total = 12 + (8 + 16) + junkChunkSize + (8 + pcmBytes.size)
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(total - 8)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * (bitsPerSample / 8))
            putShort((channels * (bitsPerSample / 8)).toShort())
            putShort(bitsPerSample.toShort())
            if (includeJunkChunk) {
                put("JUNK".toByteArray(Charsets.US_ASCII))
                putInt(4)
                putInt(0)
            }
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmBytes.size)
            put(pcmBytes)
        }.array()
    }

    @Test
    fun `parseWavPcm decodes mono and stereo PCM WAV including extra metadata chunks`() {
        val pcm = byteArrayOf(0x10, 0x20, 0x30, 0x40, 0x50, 0x60, 0x70, 0x7F)
        val wav = makeWav(channels = 2, sampleRate = 48_000, bitsPerSample = 16, pcmBytes = pcm, includeJunkChunk = true)
        assertTrue(isWavAudio(wav))

        val decoded = parseWavPcm(wav, "test.wav")
        assertEquals(2, decoded.channels)
        assertEquals(16, decoded.bitsPerSample)
        assertEquals(48_000, decoded.sampleRate)
        assertEquals(pcm.size, decoded.data.remaining())
        val out = ByteArray(pcm.size)
        decoded.data.get(out)
        assertTrue(pcm.contentEquals(out))
    }

    @Test
    fun `isWavAudio rejects OGG headers and parseWavPcm rejects non-PCM streams`() {
        val oggHeader = "OggS\u0000\u0002\u0000\u0000\u0000\u0000\u0000\u0000".toByteArray(Charsets.US_ASCII)
        assertFalse(isWavAudio(oggHeader))
        assertFailsWith<IllegalStateException> { parseWavPcm(oggHeader, "sample.ogg") }
    }
}
