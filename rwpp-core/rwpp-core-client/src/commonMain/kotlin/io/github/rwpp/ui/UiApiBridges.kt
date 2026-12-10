package io.github.rwpp.ui

import androidx.compose.ui.graphics.toArgb
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.ui.coil.CoilFallbackImages
import io.github.rwpp.api.ui.core.AeroThemeState
import io.github.rwpp.api.ui.core.AeroUiSettings
import io.github.rwpp.api.ui.core.UiSounds
import io.github.rwpp.api.ui.hud.HudFrameHooks
import io.github.rwpp.AppContext
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.generated.Res
import io.github.rwpp.sound.Sounds

internal fun installUiApiBridges() {
    UiSounds.hover = Sounds.hover
    UiSounds.hover2 = Sounds.hover2
    UiSounds.select = Sounds.select
    UiSounds.select2 = Sounds.select2
    UiSounds.openPopup = Sounds.openPopup
    UiSounds.closePopup = Sounds.closePopup
    UiSounds.swipe = Sounds.swipe
    UiSounds.cancel = Sounds.cancel
    UiSounds.play = Sounds::playSound

    CoilFallbackImages.missingMapBytes = { Res.readBytes("drawable/missing_map.png") }

    HudFrameHooks.onFailure = ::warnHudFailure
    HudFrameHooks.onRequestTouchPauseMenu = ::requestClientTouchPauseMenu

    AeroUiSettings.isDesktop = runCatching { appKoin.get<AppContext>().isDesktop() }.getOrDefault(true)
    runCatching { appKoin.get<Settings>() }.getOrNull()?.let { settings ->
        io.github.rwpp.api.ui.core.HudOpacity.value = settings.backgroundTransparency
    }
    AeroThemeState.onThemeColorApplied = { color ->
        val settings = runCatching { appKoin.get<Settings>() }.getOrNull()
        if (settings?.changeGameTheme == true) {
            runCatching {
                GameEngine.getInstance()?.interfaceEngine?.screenMessageTextPaint?.color = color.toArgb()
            }
        }
    }
    AeroThemeState.onThemeSelected = { themeId ->
        UI.selectedColorSchemeName = themeId
        runCatching { appKoin.get<Settings>() }.getOrNull()?.selectedTheme = themeId
        runCatching { appKoin.get<io.github.rwpp.api.config.ConfigIO>().saveAllConfig() }
    }
    syncUiApiSettings()
}

internal fun syncUiApiSettings() {
    runCatching { appKoin.get<Settings>() }.getOrNull()?.let { settings ->
        AeroUiSettings.animationsEnabled = settings.enableAnimations
        AeroUiSettings.boldText = settings.boldText
    }
    AeroThemeState.selectedColorSchemeName = UI.selectedColorSchemeName
}

internal expect fun requestClientTouchPauseMenu()
