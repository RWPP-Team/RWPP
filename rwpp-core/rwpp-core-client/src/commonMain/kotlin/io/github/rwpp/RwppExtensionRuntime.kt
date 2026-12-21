package io.github.rwpp

import io.github.rwml.api.ExtensionContext
import io.github.rwpp.graphics.WorldGraphicsEnhancements

/** Runtime services supplied by the RWML extension host. */
object RwppExtensionRuntime {
    private var context: ExtensionContext? = null

    val extensionContext: ExtensionContext
        get() = checkNotNull(context) {
            "RWPP must be loaded by RWML before platform runtime services are used"
        }

    fun initialize(context: ExtensionContext) {
        check(this.context == null) { "RWPP Extension.onLoad was called more than once" }
        this.context = context
        WorldGraphicsEnhancements.installBridgeHost()
        io.github.rwpp.api.extension.SoundPackBridge.legacyPreferences = {
            io.github.rwpp.logic.GameVisualSettings.get()?.let {
                io.github.rwpp.api.extension.SoundPackPreferences(
                    it.enhancedGameSounds, it.enhancedWorldAmbience, it.worldAmbienceVolume,
                )
            }
        }
    }
}
