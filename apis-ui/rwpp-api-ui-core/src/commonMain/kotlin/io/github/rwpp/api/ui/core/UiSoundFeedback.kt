package io.github.rwpp.api.ui.core

import io.github.rwpp.api.game.audio.GameSound

object UiSounds {
    @Volatile var hover: GameSound? = null
    @Volatile var hover2: GameSound? = null
    @Volatile var select: GameSound? = null
    @Volatile var select2: GameSound? = null
    @Volatile var openPopup: GameSound? = null
    @Volatile var closePopup: GameSound? = null
    @Volatile var swipe: GameSound? = null
    @Volatile var cancel: GameSound? = null
    @Volatile var play: (GameSound?) -> Unit = {}

    fun playSound(sound: GameSound?) = play(sound)
}
