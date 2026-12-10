/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.theme.gemini

import io.github.rwpp.api.ui.theme.RwppThemeSoundSource
import io.github.rwpp.api.ui.theme.RwppThemeSoundStyle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Pure-Kotlin procedural 16-bit 44.1 kHz PCM WAV synthesizer for the Gemini Starlight theme.
 * Each UI cue is crafted as a short crystalline chime / lunar harp pluck with smooth anti-click
 * envelopes and normalized headroom, lazily synthesized once and cached by the host audio pool.
 */
internal object GeminiStarlightSounds {
    private const val SAMPLE_RATE = 44_100

    private data class BellNote(
        val startSec: Double,
        val freqHz: Double,
        val gain: Double,
        val decayRate: Double,
        val shimmerRatio: Double = 2.003,
        val sparkleRatio: Double = 3.007,
    )

    val soundStyle: RwppThemeSoundStyle = RwppThemeSoundStyle(
        hover = wavSource("gemini_starlight_hover", volumeScale = 0.44f, ::buildHoverWav),
        hoverAlt = wavSource("gemini_starlight_hover_alt", volumeScale = 0.40f, ::buildHoverAltWav),
        select = wavSource("gemini_starlight_select", volumeScale = 0.88f, ::buildSelectWav),
        selectAlt = wavSource("gemini_starlight_select_alt", volumeScale = 0.90f, ::buildSelectAltWav),
        openPopup = wavSource("gemini_starlight_open_popup", volumeScale = 0.86f, ::buildOpenPopupWav),
        closePopup = wavSource("gemini_starlight_close_popup", volumeScale = 0.82f, ::buildClosePopupWav),
        swipe = wavSource("gemini_starlight_swipe", volumeScale = 0.72f, ::buildSwipeWav),
        cancel = wavSource("gemini_starlight_cancel", volumeScale = 0.84f, ::buildCancelWav),
    )

    private fun wavSource(
        cacheKey: String,
        volumeScale: Float,
        generator: () -> ByteArray,
    ): RwppThemeSoundSource.AudioBytes = RwppThemeSoundSource.AudioBytes(
        cacheKey = cacheKey,
        formatExtension = "wav",
        volumeScale = volumeScale,
        bytesProvider = generator,
    )

    /** Delicate high starlight twinkle (E6 + faint B6 crystalline shimmer). */
    internal fun buildHoverWav(): ByteArray = renderBellPhrase(
        durationSec = 0.065,
        notes = listOf(
            BellNote(startSec = 0.0, freqHz = 1318.51, gain = 0.78, decayRate = 48.0, shimmerRatio = 1.501, sparkleRatio = 2.004),
            BellNote(startSec = 0.008, freqHz = 1975.53, gain = 0.28, decayRate = 62.0),
        ),
    )

    /** Softer lunar dewdrop tick (D6 + A6 shimmer). */
    internal fun buildHoverAltWav(): ByteArray = renderBellPhrase(
        durationSec = 0.060,
        notes = listOf(
            BellNote(startSec = 0.0, freqHz = 1174.66, gain = 0.76, decayRate = 50.0, shimmerRatio = 1.499, sparkleRatio = 2.003),
            BellNote(startSec = 0.008, freqHz = 1760.00, gain = 0.24, decayRate = 65.0),
        ),
    )

    /** Bright magical two-note rising crystal chime (A5 -> E6). */
    internal fun buildSelectWav(): ByteArray = renderBellPhrase(
        durationSec = 0.165,
        notes = listOf(
            BellNote(startSec = 0.0, freqHz = 880.00, gain = 0.85, decayRate = 24.0),
            BellNote(startSec = 0.024, freqHz = 1318.51, gain = 0.92, decayRate = 19.0, shimmerRatio = 2.005, sparkleRatio = 3.012),
        ),
    )

    /** Sparkling Gemini twin-star triad bloom (A5 -> C#6 -> E6). */
    internal fun buildSelectAltWav(): ByteArray = renderBellPhrase(
        durationSec = 0.210,
        notes = listOf(
            BellNote(startSec = 0.0, freqHz = 880.00, gain = 0.72, decayRate = 22.0),
            BellNote(startSec = 0.024, freqHz = 1108.73, gain = 0.78, decayRate = 20.0),
            BellNote(startSec = 0.048, freqHz = 1318.51, gain = 0.92, decayRate = 16.0, shimmerRatio = 2.004, sparkleRatio = 3.010),
        ),
    )

    /** Ascending lunar harp sweep (E5 -> A5 -> B5 -> E6). */
    internal fun buildOpenPopupWav(): ByteArray = renderBellPhrase(
        durationSec = 0.260,
        notes = listOf(
            BellNote(startSec = 0.000, freqHz = 659.25, gain = 0.65, decayRate = 19.0),
            BellNote(startSec = 0.026, freqHz = 880.00, gain = 0.72, decayRate = 18.0),
            BellNote(startSec = 0.052, freqHz = 987.77, gain = 0.78, decayRate = 16.5),
            BellNote(startSec = 0.078, freqHz = 1318.51, gain = 0.90, decayRate = 14.0, shimmerRatio = 2.005, sparkleRatio = 3.008),
        ),
    )

    /** Gentle descending twilight bell (E6 -> B5 -> A5). */
    internal fun buildClosePopupWav(): ByteArray = renderBellPhrase(
        durationSec = 0.195,
        notes = listOf(
            BellNote(startSec = 0.000, freqHz = 1318.51, gain = 0.72, decayRate = 24.0),
            BellNote(startSec = 0.026, freqHz = 987.77, gain = 0.75, decayRate = 21.0),
            BellNote(startSec = 0.052, freqHz = 880.00, gain = 0.80, decayRate = 17.5, shimmerRatio = 1.997, sparkleRatio = 2.992),
        ),
    )

    /** Airy meteor stardust glide (740 Hz -> 1480 Hz rising crystal sweep). */
    internal fun buildSwipeWav(): ByteArray {
        val sampleCount = (SAMPLE_RATE * 0.130).toInt()
        val samples = DoubleArray(sampleCount)
        var phaseMain = 0.0
        var phaseHarm = 0.0
        val f0 = 740.0
        val f1 = 1480.0
        val dt = 1.0 / SAMPLE_RATE
        for (i in 0 until sampleCount) {
            val t = i * dt
            val progress = i.toDouble() / sampleCount
            val freq = f0 + (f1 - f0) * progress * progress
            phaseMain += 2.0 * PI * freq * dt
            phaseHarm += 2.0 * PI * (freq * 2.004) * dt
            val attack = (t / 0.010).coerceAtMost(1.0)
            val release = exp(-18.0 * progress) * (1.0 - progress).coerceAtLeast(0.0)
            val env = attack * release
            samples[i] = env * (0.72 * sin(phaseMain) + 0.28 * sin(phaseHarm))
        }
        return encodeMono16Wav(samples)
    }

    /** Soft moonlit descending fifth (D5 -> A4) for dismiss / cancel feedback. */
    internal fun buildCancelWav(): ByteArray = renderBellPhrase(
        durationSec = 0.175,
        notes = listOf(
            BellNote(startSec = 0.000, freqHz = 587.33, gain = 0.80, decayRate = 23.0, shimmerRatio = 2.000, sparkleRatio = 2.995),
            BellNote(startSec = 0.032, freqHz = 440.00, gain = 0.86, decayRate = 18.0, shimmerRatio = 1.998, sparkleRatio = 2.990),
        ),
    )

    private fun renderBellPhrase(durationSec: Double, notes: List<BellNote>): ByteArray {
        val sampleCount = (SAMPLE_RATE * durationSec).toInt().coerceAtLeast(1)
        val samples = DoubleArray(sampleCount)
        val dt = 1.0 / SAMPLE_RATE
        val fadeOutSamples = (SAMPLE_RATE * 0.012).toInt().coerceAtMost(sampleCount / 2)

        for (note in notes) {
            val startIndex = (note.startSec * SAMPLE_RATE).toInt().coerceIn(0, sampleCount)
            val w1 = 2.0 * PI * note.freqHz
            val w2 = 2.0 * PI * (note.freqHz * note.shimmerRatio)
            val w3 = 2.0 * PI * (note.freqHz * note.sparkleRatio)
            for (i in startIndex until sampleCount) {
                val t = (i - startIndex) * dt
                // Smooth 3ms attack prevents speaker pop; crystalline overtones decay faster than fundamental.
                val attack = (t / 0.003).coerceAtMost(1.0)
                val body = exp(-note.decayRate * t)
                val overtone = exp(-note.decayRate * 1.65 * t)
                val sparkle = exp(-note.decayRate * 2.5 * t)
                val wave = 0.64 * sin(w1 * t) * body +
                    0.26 * sin(w2 * t) * overtone +
                    0.10 * sin(w3 * t) * sparkle
                samples[i] += note.gain * attack * wave
            }
        }

        // Smooth tail fade-out so the buffer always ends cleanly at zero.
        for (i in 0 until fadeOutSamples) {
            val idx = sampleCount - 1 - i
            val scale = i.toDouble() / fadeOutSamples.toDouble()
            samples[idx] *= scale
        }

        return encodeMono16Wav(samples)
    }

    private fun encodeMono16Wav(samples: DoubleArray): ByteArray {
        var peak = 0.0
        for (s in samples) {
            val abs = kotlin.math.abs(s)
            if (abs > peak) peak = abs
        }
        val norm = if (peak > 1e-6) 0.88 / max(peak, 0.88) else 1.0
        val dataSize = samples.size * 2
        val totalSize = 44 + dataSize
        val buffer = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        // RIFF header
        buffer.put('R'.code.toByte()).put('I'.code.toByte()).put('F'.code.toByte()).put('F'.code.toByte())
        buffer.putInt(36 + dataSize)
        buffer.put('W'.code.toByte()).put('A'.code.toByte()).put('V'.code.toByte()).put('E'.code.toByte())
        // fmt chunk (16-bit PCM mono)
        buffer.put('f'.code.toByte()).put('m'.code.toByte()).put('t'.code.toByte()).put(' '.code.toByte())
        buffer.putInt(16)
        buffer.putShort(1) // PCM
        buffer.putShort(1) // mono
        buffer.putInt(SAMPLE_RATE)
        buffer.putInt(SAMPLE_RATE * 2)
        buffer.putShort(2) // block align
        buffer.putShort(16) // bits per sample
        // data chunk
        buffer.put('d'.code.toByte()).put('a'.code.toByte()).put('t'.code.toByte()).put('a'.code.toByte())
        buffer.putInt(dataSize)
        for (s in samples) {
            val scaled = (s * norm * 32767.0).toInt().coerceIn(-32768, 32767)
            buffer.putShort(scaled.toShort())
        }
        return buffer.array()
    }
}
