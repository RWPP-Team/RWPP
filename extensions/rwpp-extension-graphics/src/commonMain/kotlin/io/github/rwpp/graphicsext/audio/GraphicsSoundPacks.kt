package io.github.rwpp.graphicsext.audio

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.extension.SoundPackProvider

internal object GraphicsSoundPacks : SoundPackProvider {
    override fun update(engine: GameEngine) = WorldSoundscapeEngine.updateOnGameThread(engine)
    override fun reset() = WorldSoundscapeEngine.reset()
}
