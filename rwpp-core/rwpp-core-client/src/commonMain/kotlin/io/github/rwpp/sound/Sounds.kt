/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.sound

import com.corrodinggames.rts.gameFramework.sound.SoundEngine
import com.corrodinggames.rts.gameFramework.sound.SoundHandle
import io.github.rwpp.api.config.ConfigIO
import io.github.rwpp.api.game.audio.GameSound
import io.github.rwpp.api.game.audio.GameSoundPool
import io.github.rwpp.api.ui.theme.RwppThemeRegistry
import io.github.rwpp.api.ui.theme.RwppThemeSoundSource
import io.github.rwpp.api.ui.theme.RwppUiSoundSlot
import io.github.rwpp.appKoin
import io.github.rwpp.generated.Res
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.ConcurrentHashMap

/** Stable handles exist before composition; the serial worker lazily loads each native sound. */
object Sounds {
    val none: GameSound? = null
    val hover = slot(RwppUiSoundSlot.HOVER, "hover")
    val hover2 = slot(RwppUiSoundSlot.HOVER_ALT, "hover_2")
    val select = slot(RwppUiSoundSlot.SELECT, "select")
    val select2 = slot(RwppUiSoundSlot.SELECT_ALT, "select_2")
    val closePopup = slot(RwppUiSoundSlot.CLOSE_POPUP, "close_popup")
    val openPopup = slot(RwppUiSoundSlot.OPEN_POPUP, "open_popup")
    val swipe = slot(RwppUiSoundSlot.SWIPE, "swipe")
    val cancel = slot(RwppUiSoundSlot.CANCEL, "cancel")

    private val themeAudioCache = ConcurrentHashMap<String, GameSound>()

    private fun slot(slot: RwppUiSoundSlot, defaultAssetName: String) = GameSound { volume ->
        playSlotSound(slot, defaultAssetName, volume)
    }

    internal fun resolveActiveSoundSource(slot: RwppUiSoundSlot): RwppThemeSoundSource =
        RwppThemeRegistry.resolve(RwppThemeRegistry.activeThemeId).style.sounds.resolve(slot)

    private fun playSlotSound(slot: RwppUiSoundSlot, defaultAssetName: String, volume: Float) {
        when (val source = resolveActiveSoundSource(slot)) {
            RwppThemeSoundSource.Default -> playDefaultAsset(defaultAssetName, volume)
            RwppThemeSoundSource.Silent -> Unit
            is RwppThemeSoundSource.NativeGameSound -> {
                if (!playNativeGameSound(source, volume)) {
                    playDefaultAsset(defaultAssetName, volume)
                }
            }
            is RwppThemeSoundSource.AudioBytes -> {
                val gain = (volume * source.volumeScale).coerceIn(0f, 1f)
                if (gain <= 0f) return
                val sound = loadThemeAudio(source)
                sound.play(gain)
            }
        }
    }

    private fun playDefaultAsset(name: String, volume: Float) {
        runBlocking { loadSound(name) }.play(volume)
    }

    private fun playNativeGameSound(source: RwppThemeSoundSource.NativeGameSound, volume: Float): Boolean {
        val handle = resolveNativeSoundHandle(source.id) ?: return false
        val baseHandleVolume = if (handle.volume.isFinite() && handle.volume > 0f) handle.volume else 1f
        val gain = (volume * source.volumeScale * baseHandleVolume).coerceIn(0f, 1f)
        if (gain <= 0f) return true
        val pitch = source.pitch.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.5f, 2f) ?: 1f
        return runCatching {
            handle.play(gain, gain, 1, 0, pitch)
            true
        }.getOrDefault(false)
    }

    internal fun resolveNativeSoundHandle(id: String): SoundHandle? = when (id) {
        "click" -> SoundEngine.click
        "clickAdd", "click_add" -> SoundEngine.clickAdd
        "clickRemove", "click_remove" -> SoundEngine.clickRemove
        "interfaceError", "interface_error" -> SoundEngine.interfaceError
        "message" -> SoundEngine.message
        "move" -> SoundEngine.move
        "warning" -> SoundEngine.warning
        else -> null
    }

    private fun loadThemeAudio(source: RwppThemeSoundSource.AudioBytes): GameSound {
        val ext = source.formatExtension.trim().trimStart('.').ifBlank { "wav" }
        val poolName = "theme_${source.cacheKey}.$ext"
        return themeAudioCache.computeIfAbsent(poolName) {
            val bytes = source.bytesProvider()
            appKoin.get<GameSoundPool>().newSound(bytes.inputStream(), poolName)
        }
    }

    private val audioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val playback = UiAudioQueue(audioScope) { failure ->
        io.github.rwpp.api.logging.logger().warn("Interface sound playback failed", failure)
    }

    fun playSound(sound: GameSound?) {
        if (sound == null) return
        playback.submit(throttle = sound === hover || sound === hover2) {
            val config = appKoin.get<ConfigIO>()
            val volume = interfaceSoundVolume(
                config.getGameConfig("enableSounds"),
                config.getGameConfig("masterVolume"), config.getGameConfig("interfaceVolume")
            )
            if (volume > 0.0) sound.play(volume.toFloat())
        }
    }

    suspend fun loadSound(name: String): GameSound = appKoin.get<GameSoundPool>()
        .newSound(Res.readBytes("files/sounds/$name.ogg").inputStream(), "$name.ogg")
}

/** Device startup and backend playback never run on the caller/game thread. Keep only the newest
 * pending UI sound so a busy audio device cannot build up a stale hover/click backlog. */
internal class UiAudioQueue(
    scope: CoroutineScope, private val intervalNanos: Long = 60_000_000L,
    onFailure: (Throwable) -> Unit = {}
) {
    private data class Request(val throttle: Boolean, val play: () -> Unit)

    private val pending = Channel<Request>(Channel.CONFLATED)

    init {
        scope.launch {
            var lastPlay: Long? = null
            for ((throttle, play) in pending) {
                val now = System.nanoTime()
                if (throttle && lastPlay?.let { now - it < intervalNanos } == true) continue
                lastPlay = now
                try {
                    play()
                } catch (failure: Throwable) {
                    if (failure is CancellationException) throw failure
                    onFailure(failure)
                }
            }
        }
    }

    fun submit(throttle: Boolean = true, play: () -> Unit) {
        pending.trySend(Request(throttle, play))
    }
}

internal fun interfaceSoundVolume(enabled: Boolean, master: Float, ui: Float): Double =
    if (!enabled || !master.isFinite() || !ui.isFinite()) 0.0
    else (master.coerceIn(0f, 1f) * ui.coerceIn(0f, 1f)).toDouble()
