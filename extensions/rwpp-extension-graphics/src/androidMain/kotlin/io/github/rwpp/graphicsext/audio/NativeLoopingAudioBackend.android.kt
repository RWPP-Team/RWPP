/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.audio

import android.media.SoundPool
import com.corrodinggames.rts.gameFramework.sound.AndroidSoundFactory
import com.corrodinggames.rts.gameFramework.sound.AndroidSoundHandle
import com.corrodinggames.rts.gameFramework.sound.SoundEngine
import com.corrodinggames.rts.gameFramework.sound.SoundHandle
import java.lang.reflect.Field

internal actual object NativeLoopingAudioBackend {
    // AndroidSoundFactory creates SoundPool(16, ...); keeping at most 4 continuous loops leaves
    // >= 12 streams free for weapons, explosions, and UI feedback.
    actual val maxConcurrentLoops: Int = 4

    private val soundIdField: Field? by lazy {
        runCatching {
            AndroidSoundHandle::class.java.getDeclaredField("soundId").apply { isAccessible = true }
        }.getOrElse {
            runCatching {
                AndroidSoundHandle::class.java.declaredFields
                    .firstOrNull { it.type == Int::class.javaPrimitiveType }
                    ?.apply { isAccessible = true }
            }.getOrNull()
        }
    }

    private val soundPoolField: Field? by lazy {
        runCatching {
            AndroidSoundFactory::class.java.getDeclaredField("soundPool").apply { isAccessible = true }
        }.getOrElse {
            runCatching {
                AndroidSoundFactory::class.java.declaredFields
                    .firstOrNull { SoundPool::class.java.isAssignableFrom(it.type) }
                    ?.apply { isAccessible = true }
            }.getOrNull()
        }
    }

    private fun resolveSoundPool(handle: SoundHandle): Pair<SoundPool, Int>? {
        val androidHandle = handle as? AndroidSoundHandle ?: return null
        val factory = SoundEngine.factory as? AndroidSoundFactory ?: return null
        val pool = runCatching { soundPoolField?.get(factory) as? SoundPool }.getOrNull() ?: return null
        val soundId = runCatching { soundIdField?.getInt(androidHandle) ?: 0 }.getOrDefault(0)
        if (soundId <= 0) return null
        return pool to soundId
    }

    private fun stereoGains(volume: Float, pan: Float): Pair<Float, Float> {
        val v = volume.coerceIn(0f, 1f)
        val p = pan.coerceIn(-1f, 1f)
        val left = (v * (1f - p.coerceAtLeast(0f))).coerceIn(0f, 1f)
        val right = (v * (1f + p.coerceAtMost(0f))).coerceIn(0f, 1f)
        return left to right
    }

    actual fun startLoop(handle: SoundHandle, volume: Float, pitch: Float, pan: Float): Long {
        val (pool, soundId) = resolveSoundPool(handle) ?: return -1L
        val (left, right) = stereoGains(volume, pan)
        val safeRate = pitch.coerceIn(0.5f, 2.0f)
        val streamId = runCatching {
            pool.play(soundId, left, right, 0, -1, safeRate)
        }.getOrDefault(0)
        return if (streamId > 0) streamId.toLong() else -1L
    }

    actual fun updateLoop(handle: SoundHandle, streamId: Long, volume: Float, pitch: Float, pan: Float) {
        if (streamId <= 0L) return
        val (pool, _) = resolveSoundPool(handle) ?: return
        val (left, right) = stereoGains(volume, pan)
        val safeRate = pitch.coerceIn(0.5f, 2.0f)
        runCatching {
            pool.setVolume(streamId.toInt(), left, right)
            pool.setRate(streamId.toInt(), safeRate)
        }
    }

    actual fun stopLoop(handle: SoundHandle, streamId: Long) {
        if (streamId <= 0L) return
        val (pool, _) = resolveSoundPool(handle) ?: return
        runCatching {
            pool.stop(streamId.toInt())
        }
    }

    actual fun playOneShot(handle: SoundHandle, volume: Float, pitch: Float, pan: Float) {
        val (left, right) = stereoGains(volume, pan)
        handle.play(left, right, 1, 0, pitch.coerceIn(0.5f, 2.0f))
    }
}
