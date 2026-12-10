/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.audio

import org.lwjgl.openal.AL
import org.lwjgl.openal.AL10
import org.newdawn.slick.openal.OggDecoder
import java.io.BufferedInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class DecodedPcmAudio(
    val channels: Int,
    val bitsPerSample: Int,
    val sampleRate: Int,
    val data: ByteBuffer,
)

internal fun isWavAudio(bytes: ByteArray): Boolean =
    bytes.size >= 12 &&
        bytes[0] == 'R'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() &&
        bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() &&
        bytes[9] == 'A'.code.toByte() &&
        bytes[10] == 'V'.code.toByte() &&
        bytes[11] == 'E'.code.toByte()

internal fun parseWavPcm(bytes: ByteArray, name: String): DecodedPcmAudio {
    check(isWavAudio(bytes)) { "Not a RIFF/WAVE stream: $name" }
    val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var offset = 12
    var audioFormat = -1
    var channels = -1
    var sampleRate = -1
    var bitsPerSample = -1
    var dataOffset = -1
    var dataSize = -1

    while (offset + 8 <= bytes.size) {
        val id0 = bytes[offset].toInt().toChar()
        val id1 = bytes[offset + 1].toInt().toChar()
        val id2 = bytes[offset + 2].toInt().toChar()
        val id3 = bytes[offset + 3].toInt().toChar()
        val chunkSize = header.getInt(offset + 4)
        val chunkStart = offset + 8
        if (chunkSize < 0 || chunkStart + chunkSize > bytes.size) break

        if (id0 == 'f' && id1 == 'm' && id2 == 't' && id3 == ' ' && chunkSize >= 16) {
            audioFormat = header.getShort(chunkStart).toInt() and 0xFFFF
            channels = header.getShort(chunkStart + 2).toInt() and 0xFFFF
            sampleRate = header.getInt(chunkStart + 4)
            bitsPerSample = header.getShort(chunkStart + 14).toInt() and 0xFFFF
        } else if (id0 == 'd' && id1 == 'a' && id2 == 't' && id3 == 'a') {
            dataOffset = chunkStart
            dataSize = chunkSize
            break
        }
        // Chunks are word-aligned (padded by 1 byte when chunkSize is odd).
        offset = chunkStart + chunkSize + (chunkSize and 1)
    }

    check(audioFormat == 1) { "Unsupported WAV audio format ($audioFormat) in $name; only PCM is supported" }
    check(channels == 1 || channels == 2) { "Unsupported interface sound channels ($channels): $name" }
    check(bitsPerSample == 8 || bitsPerSample == 16) { "Unsupported WAV bit depth ($bitsPerSample): $name" }
    check(sampleRate > 0 && dataOffset >= 0 && dataSize > 0) { "Incomplete WAV data chunk: $name" }

    val direct = ByteBuffer.allocateDirect(dataSize).order(ByteOrder.nativeOrder())
    direct.put(bytes, dataOffset, dataSize)
    direct.flip()
    return DecodedPcmAudio(channels, bitsPerSample, sampleRate, direct)
}

/** Decodes OGG Vorbis (via Slick) and PCM WAV UI assets onto the game's shared OpenAL context. */
private object DesktopUiAudio {
    private var sources = IntArray(0)
    private var nextSource = 0

    @Synchronized
    fun decode(bytes: ByteArray, name: String): GameSound {
        check(AL.isCreated()) { "The game's OpenAL device is unavailable" }
        val pcm = if (isWavAudio(bytes)) {
            parseWavPcm(bytes, name)
        } else {
            val data = BufferedInputStream(bytes.inputStream()).use { OggDecoder().getData(it) }
            DecodedPcmAudio(data.channels, 16, data.rate, data.data)
        }
        val alFormat = when {
            pcm.channels == 1 && pcm.bitsPerSample == 8 -> AL10.AL_FORMAT_MONO8
            pcm.channels == 1 && pcm.bitsPerSample == 16 -> AL10.AL_FORMAT_MONO16
            pcm.channels == 2 && pcm.bitsPerSample == 8 -> AL10.AL_FORMAT_STEREO8
            pcm.channels == 2 && pcm.bitsPerSample == 16 -> AL10.AL_FORMAT_STEREO16
            else -> error("Unsupported interface sound format (${pcm.channels}ch ${pcm.bitsPerSample}bit): $name")
        }
        val buffer = AL10.alGenBuffers()
        check(buffer != 0) { "Could not allocate interface sound buffer: $name" }
        try {
            AL10.alBufferData(buffer, alFormat, pcm.data, pcm.sampleRate)
            check(AL10.alGetError() == AL10.AL_NO_ERROR) { "Could not decode interface sound: $name" }
        } catch (failure: Throwable) {
            AL10.alDeleteBuffers(buffer)
            throw failure
        }
        return GameSound { volume -> play(buffer, volume) }
    }

    @Synchronized
    private fun play(buffer: Int, volume: Float) {
        if (sources.isEmpty()) {
            sources = IntArray(8) {
                AL10.alGenSources().also { source ->
                    check(source > 0) { "Could not allocate interface audio source" }
                    AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE)
                    AL10.alSource3f(source, AL10.AL_POSITION, 0f, 0f, 0f)
                }
            }
        }
        val source = sources.firstOrNull { AL10.alGetSourcei(it, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING }
            ?: sources[nextSource++ % sources.size]
        AL10.alSourceStop(source)
        AL10.alSourcei(source, AL10.AL_BUFFER, buffer)
        AL10.alSourcef(source, AL10.AL_GAIN, volume.coerceIn(0f, 1f))
        AL10.alSourcef(source, AL10.AL_PITCH, 1f)
        AL10.alSourcei(source, AL10.AL_LOOPING, AL10.AL_FALSE)
        AL10.alSourcePlay(source)
        check(AL10.alGetError() == AL10.AL_NO_ERROR) { "Interface audio playback failed" }
    }
}

internal actual fun decodePlatformSound(bytes: ByteArray, name: String): GameSound = DesktopUiAudio.decode(bytes, name)
