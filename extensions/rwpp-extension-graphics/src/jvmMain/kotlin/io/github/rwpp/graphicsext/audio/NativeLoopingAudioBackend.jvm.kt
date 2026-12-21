/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.audio

import com.corrodinggames.rts.gameFramework.sound.SoundEngine
import com.corrodinggames.rts.gameFramework.sound.SoundHandle
import com.corrodinggames.rts.java.OpenALSoundEffect
import com.corrodinggames.rts.java.SlickSoundFactory
import com.corrodinggames.rts.java.audio.Sound
import java.lang.reflect.Field

internal actual object NativeLoopingAudioBackend {
    // Desktop OpenALAudio allocates 20 sources (19 free alongside BGM); reserving at most 6 for
    // spatial loops leaves >= 13 channels free at all times for combat gunfire and explosions.
    actual val maxConcurrentLoops: Int = 6

    internal val openAlSoundField: Field? by lazy {
        runCatching {
            OpenALSoundEffect::class.java.getDeclaredField("sound").apply { isAccessible = true }
        }.getOrElse {
            runCatching {
                OpenALSoundEffect::class.java.declaredFields
                    .firstOrNull { Sound::class.java.isAssignableFrom(it.type) }
                    ?.apply { isAccessible = true }
            }.getOrNull()
        }
    }

    private fun resolveOpenAl(handle: SoundHandle): Pair<SlickSoundFactory, Sound>? {
        val effect = handle as? OpenALSoundEffect ?: return null
        val factory = SoundEngine.factory as? SlickSoundFactory ?: return null
        val field = openAlSoundField ?: return null
        val sound = runCatching { field.get(effect) as? Sound }.getOrNull() ?: return null
        return factory to sound
    }

    actual fun startLoop(handle: SoundHandle, volume: Float, pitch: Float, pan: Float): Long {
        val (factory, sound) = resolveOpenAl(handle) ?: return -1L
        val safeVol = volume.coerceIn(0f, 1f)
        val safePitch = pitch.coerceIn(0.5f, 2.0f)
        val safePan = pan.coerceIn(-1f, 1f)
        return runCatching {
            synchronized(factory.soundLock()) {
                // Use single-arg loop(volume) first instead of 3-arg loop(v, p, pan), because
                // libGDX OpenALSound.loop(v, p, pan) briefly starts at gain 1.0 before lowering it.
                val streamId = sound.loop(safeVol)
                if (streamId >= 0L) {
                    sound.setPitch(streamId, safePitch)
                    sound.setPan(streamId, safePan, safeVol)
                }
                streamId
            }
        }.getOrDefault(-1L)
    }

    actual fun updateLoop(handle: SoundHandle, streamId: Long, volume: Float, pitch: Float, pan: Float) {
        if (streamId < 0L) return
        val (factory, sound) = resolveOpenAl(handle) ?: return
        val safeVol = volume.coerceIn(0f, 1f)
        val safePitch = pitch.coerceIn(0.5f, 2.0f)
        val safePan = pan.coerceIn(-1f, 1f)
        runCatching {
            synchronized(factory.soundLock()) {
                sound.setPan(streamId, safePan, safeVol)
                sound.setPitch(streamId, safePitch)
            }
        }
    }

    actual fun stopLoop(handle: SoundHandle, streamId: Long) {
        if (streamId < 0L) return
        val (factory, sound) = resolveOpenAl(handle) ?: return
        runCatching {
            synchronized(factory.soundLock()) {
                sound.setLooping(streamId, false)
                sound.stop(streamId)
            }
        }
    }

    actual fun playOneShot(handle: SoundHandle, volume: Float, pitch: Float, pan: Float) {
        val safeVol = volume.coerceIn(0f, 1f)
        val safePitch = pitch.coerceIn(0.5f, 2.0f)
        val safePan = pan.coerceIn(-1f, 1f)
        val resolved = resolveOpenAl(handle)
        if (resolved != null) {
            val (factory, sound) = resolved
            val played = runCatching {
                synchronized(factory.soundLock()) {
                    val id = sound.play(safeVol)
                    if (id >= 0L) {
                        sound.setPitch(id, safePitch)
                        sound.setPan(id, safePan, safeVol)
                    }
                }
                true
            }.getOrDefault(false)
            if (played) return
        }
        val left = (safeVol * (1f - safePan.coerceAtLeast(0f))).coerceIn(0f, 1f)
        val right = (safeVol * (1f + safePan.coerceAtMost(0f))).coerceIn(0f, 1f)
        handle.play(left, right, 1, 0, safePitch)
    }
}
