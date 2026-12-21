package io.github.rwpp.api.extension

import com.corrodinggames.rts.gameFramework.GameEngine

data class SoundPackPreferences(
    val enhancedGameSounds: Boolean,
    val enhancedWorldAmbience: Boolean,
    val worldAmbienceVolume: Float,
)

/** Optional audio packs are supplied by the graphics extension; the client owns playback routing. */
interface SoundPackProvider {
    fun update(engine: GameEngine)
    fun reset()
}

object SoundPackBridge {
    @Volatile var legacyPreferences: (() -> SoundPackPreferences?)? = null
    @Volatile var provider: SoundPackProvider? = null
        private set

    fun register(value: SoundPackProvider): AutoCloseable {
        provider = value
        return AutoCloseable {
            if (provider === value) {
                provider = null
                value.reset()
            }
        }
    }
}
