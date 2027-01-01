package io.github.rwpp.ui

import androidx.compose.ui.graphics.toArgb
import com.corrodinggames.rts.game.Player
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.custom.CustomUnitMetadata
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.ui.coil.CoilFallbackImages
import io.github.rwpp.api.ui.core.AeroThemeState
import io.github.rwpp.api.ui.core.AeroUiSettings
import io.github.rwpp.api.ui.core.ExtensionFileBridge
import io.github.rwpp.api.ui.core.RenderThreadBridge
import io.github.rwpp.api.ui.core.UiSounds
import io.github.rwpp.api.ui.core.UnitTypeIconBridge
import io.github.rwpp.api.ui.hud.HudFrameHooks
import io.github.rwpp.AppContext
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.generated.Res
import io.github.rwpp.graphics.ActionImages
import io.github.rwpp.graphics.nativeHudCanvasAvailable
import io.github.rwpp.sound.Sounds
import java.io.ByteArrayInputStream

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
    UnitTypeIconBridge.loadUnitTypeIcon = ::loadExtensionUnitTypeIcon
    ExtensionFileBridge.openDocument = { onSelected ->
        runCatching { appKoin.get<AppContext>().openFileChooser(onSelected) }
    }
    ExtensionFileBridge.releaseImportedDocument = { file ->
        runCatching { appKoin.get<AppContext>().releasePickerFile(file) }
    }
    ExtensionFileBridge.exportDocument = { suggestedName, bytes, onResult ->
        val ctx = runCatching { appKoin.get<AppContext>() }.getOrNull()
        if (ctx == null) {
            onResult(Result.failure(IllegalStateException("AppContext is unavailable")))
        } else {
            ctx.shareFile(suggestedName, "", { ByteArrayInputStream(bytes) }, onResult)
        }
    }
    RenderThreadBridge.runOnRenderThread = ::runOnPlatformRenderThread
    syncUiApiSettings()
}

// Player(slot, false) computes the native palette without registering a player in Team.teamArray.
private val previewTeams = Array(10) { slot -> lazy { Player(slot, false) } }

private fun loadExtensionUnitTypeIcon(internalName: String, teamId: Int): androidx.compose.ui.graphics.ImageBitmap? {
    val type = resolveLoadedUnitType(internalName) ?: return null
    val team = if (teamId < 0) Team.grayTeam else previewTeams[teamId % previewTeams.size].value
    val sprite = runCatching { ActionImages.loadUnitSprite(type, team) }.getOrNull()
    if (sprite == null && ActionImages.hasPendingImages()) requestExtensionIconFrame()
    return sprite
}

// Full-screen editor pages can suspend the native drawAll loop entirely.
internal expect fun requestExtensionIconFrame()

internal fun renderExtensionIcons(): Boolean {
    val engine = GameEngine.getInstance() ?: return false
    synchronized(engine.renderLock) {
        if (engine.graphics == null || !nativeHudCanvasAvailable()) return false
        ActionImages.renderPending()
    }
    return ActionImages.hasPendingImages()
}

private fun resolveLoadedUnitType(internalName: String): UnitTypeInterface? {
    val needle = internalName.trim()
    if (needle.isEmpty()) return null
    runCatching { appKoin.get<Game>().getAllUnitTypes() }.getOrDefault(emptyList())
        .firstOrNull { runCatching { it.internalName.equals(needle, true) }.getOrDefault(false) }
        ?.let { return it }
    return runCatching {
        val active = CustomUnitMetadata.activeCustomUnits
        val backing = active.toArray()
        val count = active.size.coerceIn(0, backing.size)
        for (i in 0 until count) {
            val meta = backing[i] as? CustomUnitMetadata ?: continue
            if (meta.internalName.equals(needle, true)) return@runCatching meta
        }
        null
    }.getOrNull()
}

internal fun syncUiApiSettings() {
    runCatching { appKoin.get<Settings>() }.getOrNull()?.let { settings ->
        AeroUiSettings.animationsEnabled = settings.enableAnimations
        AeroUiSettings.boldText = settings.boldText
    }
    AeroThemeState.selectedColorSchemeName = UI.selectedColorSchemeName
}

internal expect fun requestClientTouchPauseMenu()

internal expect fun runOnPlatformRenderThread(action: () -> Unit)
