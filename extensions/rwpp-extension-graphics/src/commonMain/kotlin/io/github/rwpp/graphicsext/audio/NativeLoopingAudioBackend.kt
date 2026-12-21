/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.audio

import com.corrodinggames.rts.gameFramework.sound.SoundHandle

/**
 * Platform bridge for real-time continuous spatial sound loops and true stereo panning.
 *
 * - Desktop (`jvmMain`): controls RW's libGDX `OpenALSound` under `SlickSoundFactory.soundLock()`,
 *   providing Mindustry-style continuous `loop` / `setPan` / `setPitch` / `stop` updates without
 *   initial full-volume pops.
 * - Android (`androidMain`): controls `AndroidSoundFactory.soundPool` looping streams directly via
 *   `play(..., loop = -1)` / `setVolume` / `setRate` / `stop`.
 */
internal expect object NativeLoopingAudioBackend {
    /** Starts a looping spatial stream and returns an opaque handle (`>= 0L`), or `-1L` if unavailable. */
    fun startLoop(handle: SoundHandle, volume: Float, pitch: Float, pan: Float): Long

    /** Updates gain (`0f..1f`), pitch, and stereo pan (`-1f..+1f`) of an active loop stream in real time. */
    fun updateLoop(handle: SoundHandle, streamId: Long, volume: Float, pitch: Float, pan: Float)

    /** Immediately stops and releases an active loop stream so its audio channel can be reused. */
    fun stopLoop(handle: SoundHandle, streamId: Long)

    /** Plays a spatial one-shot with true stereo pan (`-1f..+1f`), falling back to `handle.play(...)`. */
    fun playOneShot(handle: SoundHandle, volume: Float, pitch: Float, pan: Float)

    /** Maximum concurrent continuous loops safe for this platform's SFX channel pool. */
    val maxConcurrentLoops: Int
}
