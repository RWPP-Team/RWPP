/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.ui.core.AeroThemeState

/** Diagonally chamfered top-left / bottom-right shape matching the classic RWPP Aero design. */
@Immutable
data class ChamferCutShape(val cutSize: Float = 16f) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val cut = cutSize.coerceIn(0f, minOf(size.width, size.height) * 0.5f)
        val path = Path().apply {
            moveTo(cut, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width, size.height - cut)
            lineTo(size.width - cut, size.height)
            lineTo(0f, size.height)
            lineTo(0f, cut)
            close()
        }
        return Outline.Generic(path)
    }
}

/** Symmetrically faceted eight-corner shape suited for arcane, crystalline, or ornate themes. */
@Immutable
data class OctagonCutShape(val cutSize: Float = 12f) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val cut = cutSize.coerceIn(0f, minOf(size.width, size.height) * 0.5f)
        val path = Path().apply {
            moveTo(cut, 0f)
            lineTo(size.width - cut, 0f)
            lineTo(size.width, cut)
            lineTo(size.width, size.height - cut)
            lineTo(size.width - cut, size.height)
            lineTo(cut, size.height)
            lineTo(0f, size.height - cut)
            lineTo(0f, cut)
            close()
        }
        return Outline.Generic(path)
    }
}

@Immutable
data class ThemePanelDrawContext(
    val borderColor: Color,
    val accentColor: Color,
    val secondaryColor: Color,
    val tertiaryColor: Color,
    val surfaceColor: Color,
    val alpha: Float,
    val timeSeconds: Float,
    val animationsEnabled: Boolean,
)

@Immutable
data class ThemeControlDrawContext(
    val accentColor: Color,
    val secondaryColor: Color,
    val tertiaryColor: Color,
    val borderColor: Color,
    val surfaceColor: Color,
    val isHovered: Boolean,
    val isPressed: Boolean,
    val isFocused: Boolean = false,
    val isSelected: Boolean = false,
    val isDanger: Boolean = false,
    val enabled: Boolean = true,
    val timeSeconds: Float = 0f,
    val animationsEnabled: Boolean = true,
)

@Immutable
data class ThemeToggleDrawContext(
    val accentColor: Color,
    val secondaryColor: Color,
    val tertiaryColor: Color,
    val borderColor: Color,
    val surfaceColor: Color,
    val checked: Boolean,
    val isHovered: Boolean,
    val isPressed: Boolean,
    val enabled: Boolean = true,
    val timeSeconds: Float = 0f,
    val animationsEnabled: Boolean = true,
)

@Immutable
data class ThemeSliderDrawContext(
    val accentColor: Color,
    val secondaryColor: Color,
    val tertiaryColor: Color,
    val borderColor: Color,
    val surfaceColor: Color,
    val fraction: Float,
    val startFraction: Float = 0f,
    val isRange: Boolean = false,
    val isHovered: Boolean = false,
    val isDragging: Boolean = false,
    val enabled: Boolean = true,
    val timeSeconds: Float = 0f,
    val animationsEnabled: Boolean = true,
)

@Immutable
data class ThemeScrollbarDrawContext(
    val accentColor: Color,
    val secondaryColor: Color,
    val tertiaryColor: Color,
    val borderColor: Color,
    val surfaceColor: Color,
    val isVertical: Boolean,
    val isHighlighted: Boolean,
    val isSelected: Boolean,
    val timeSeconds: Float = 0f,
    val animationsEnabled: Boolean = true,
)

@Immutable
data class ThemeHeaderDrawContext(
    val accentColor: Color,
    val secondaryColor: Color,
    val tertiaryColor: Color,
    val onSurfaceColor: Color,
    val timeSeconds: Float,
    val animationsEnabled: Boolean,
)

@Immutable
data class ThemeDividerDrawContext(
    val color: Color,
    val accentColor: Color,
    val secondaryColor: Color,
    val tertiaryColor: Color,
    val timeSeconds: Float,
    val animationsEnabled: Boolean,
)

@Immutable
data class ThemeTransitionDrawContext(
    val progress: Float,
    val timeSeconds: Float,
    val primaryColor: Color,
    val secondaryColor: Color,
    val tertiaryColor: Color,
    val isDanger: Boolean = false,
)

@Immutable
data class ThemeAmbientDrawContext(
    val primaryColor: Color,
    val secondaryColor: Color,
    val tertiaryColor: Color,
    val surfaceColor: Color,
    val timeSeconds: Float,
    val animationsEnabled: Boolean,
    val hasCustomWallpaper: Boolean,
)

enum class RwppDialogTransitionKind {
    SCIFI_LASER,
    CLASSIC_POP,
    CELESTIAL_BLOOM,
}

enum class RwppSceneTransitionKind {
    CYBER_GLITCH,
    CLASSIC_FADE,
    STARLIGHT_VEIL,
}

@Immutable
data class RwppThemeShapes(
    val panel: Shape = ChamferCutShape(20f),
    val dialog: Shape = ChamferCutShape(16f),
    val menuButton: Shape = ChamferCutShape(12f),
    val button: Shape = ChamferCutShape(10f),
    val control: Shape = ChamferCutShape(8f),
    val compact: Shape = ChamferCutShape(4f),
    val badge: Shape = RoundedCornerShape(4.dp),
)

@Immutable
data class RwppPanelStyle(
    val borderWidth: Dp = 1.dp,
    val topAlpha: Float = 0.85f,
    val bottomAlpha: Float = 0.95f,
    val surfaceTopColor: Color? = null,
    val surfaceBottomColor: Color? = null,
    val borderBrush: ((Color) -> Brush)? = null,
    val backgroundPainter: (DrawScope.(ThemePanelDrawContext) -> Unit)? = null,
    val foregroundPainter: (DrawScope.(ThemePanelDrawContext) -> Unit)? = null,
    val animated: Boolean = false,
)

@Immutable
data class RwppButtonStyle(
    val borderWidth: Dp = 1.dp,
    val hoverScale: Float = 1.02f,
    val pressScale: Float = 0.95f,
    val showLeftAccentBar: Boolean = true,
    val showTrailingIndicatorDot: Boolean = true,
    val hoverTextColor: Color? = null,
    val pressTextColor: Color? = null,
    val menuButtonBackgroundPainter: (DrawScope.(ThemeControlDrawContext) -> Unit)? = null,
    val buttonBackgroundPainter: (DrawScope.(ThemeControlDrawContext) -> Unit)? = null,
    val iconButtonBackgroundPainter: (DrawScope.(ThemeControlDrawContext) -> Unit)? = null,
    val foregroundOverlayPainter: (DrawScope.(ThemeControlDrawContext) -> Unit)? = null,
    val animated: Boolean = false,
)

@Immutable
data class RwppHeaderStyle(
    val showLeadingBar: Boolean = true,
    val letterSpacing: TextUnit = 2.sp,
    val leadingEmblemWidth: Dp = 4.dp,
    val leadingEmblemHeight: Dp = 16.dp,
    val leadingEmblemPainter: (DrawScope.(ThemeHeaderDrawContext) -> Unit)? = null,
    val dividerHeight: Dp = 1.dp,
    val dividerPainter: (DrawScope.(ThemeDividerDrawContext) -> Unit)? = null,
)

@Immutable
data class RwppTypographyStyle(
    val useMonospaceControls: Boolean = true,
    val displayLetterSpacing: TextUnit = 4.sp,
)

@Immutable
data class RwppTransitionStyle(
    val dialogEffect: RwppDialogTransitionKind = RwppDialogTransitionKind.SCIFI_LASER,
    val sceneEffect: RwppSceneTransitionKind = RwppSceneTransitionKind.CYBER_GLITCH,
    val dialogOverlayPainter: (DrawScope.(ThemeTransitionDrawContext) -> Unit)? = null,
    val sceneOverlayPainter: (DrawScope.(ThemeTransitionDrawContext) -> Unit)? = null,
)

@Immutable
data class RwppAmbientStyle(
    val backdropPainter: (DrawScope.(ThemeAmbientDrawContext) -> Unit)? = null,
    val animated: Boolean = false,
    val alphaOverWallpaper: Float = 0.45f,
)

/** Semantic UI sound slots that themes can customize independently. */
enum class RwppUiSoundSlot {
    HOVER,
    HOVER_ALT,
    SELECT,
    SELECT_ALT,
    OPEN_POPUP,
    CLOSE_POPUP,
    SWIPE,
    CANCEL,
}

/**
 * Sound source descriptor provided by a theme for a [RwppUiSoundSlot].
 * Extensions never need direct game-engine or audio-backend internals to supply custom UI sounds.
 */
@Immutable
sealed interface RwppThemeSoundSource {
    /** Keeps the default RWPP Aero UI sound for this slot. */
    data object Default : RwppThemeSoundSource

    /** Silences this slot. */
    data object Silent : RwppThemeSoundSource

    /**
     * Plays a built-in native Rusted Warfare sound handle (e.g. `"click"`, `"clickAdd"`,
     * `"clickRemove"`, `"interfaceError"`, `"message"`, `"move"`, `"warning"`), scaled by RWPP's
     * interface volume and game master volume.
     */
    @Immutable
    data class NativeGameSound(
        val id: String,
        val volumeScale: Float = 1f,
        val pitch: Float = 1f,
    ) : RwppThemeSoundSource

    /**
     * Plays raw audio bytes (`.wav` 8/16-bit PCM mono/stereo or `.ogg` Vorbis) decoded lazily and
     * cached once under [cacheKey] by the host sound pool.
     */
    @Immutable
    class AudioBytes(
        val cacheKey: String,
        val formatExtension: String = "wav",
        val volumeScale: Float = 1f,
        val bytesProvider: () -> ByteArray,
    ) : RwppThemeSoundSource {
        init {
            require(cacheKey.isNotBlank()) { "Theme sound cacheKey must not be blank." }
        }

        override fun equals(other: Any?): Boolean =
            this === other || (other is AudioBytes &&
                cacheKey == other.cacheKey &&
                formatExtension == other.formatExtension &&
                volumeScale == other.volumeScale)

        override fun hashCode(): Int {
            var result = cacheKey.hashCode()
            result = 31 * result + formatExtension.hashCode()
            result = 31 * result + volumeScale.hashCode()
            return result
        }
    }
}

/** Per-theme UI sound palette attached to [RwppThemeStyle.sounds]. */
@Immutable
data class RwppThemeSoundStyle(
    val hover: RwppThemeSoundSource = RwppThemeSoundSource.Default,
    val hoverAlt: RwppThemeSoundSource = RwppThemeSoundSource.Default,
    val select: RwppThemeSoundSource = RwppThemeSoundSource.Default,
    val selectAlt: RwppThemeSoundSource = RwppThemeSoundSource.Default,
    val openPopup: RwppThemeSoundSource = RwppThemeSoundSource.Default,
    val closePopup: RwppThemeSoundSource = RwppThemeSoundSource.Default,
    val swipe: RwppThemeSoundSource = RwppThemeSoundSource.Default,
    val cancel: RwppThemeSoundSource = RwppThemeSoundSource.Default,
) {
    fun resolve(slot: RwppUiSoundSlot): RwppThemeSoundSource = when (slot) {
        RwppUiSoundSlot.HOVER -> hover
        RwppUiSoundSlot.HOVER_ALT -> hoverAlt
        RwppUiSoundSlot.SELECT -> select
        RwppUiSoundSlot.SELECT_ALT -> selectAlt
        RwppUiSoundSlot.OPEN_POPUP -> openPopup
        RwppUiSoundSlot.CLOSE_POPUP -> closePopup
        RwppUiSoundSlot.SWIPE -> swipe
        RwppUiSoundSlot.CANCEL -> cancel
    }

    companion object {
        val Default = RwppThemeSoundStyle()
    }
}

@Immutable
data class RwppInputStyle(
    val borderWidth: Dp = 1.dp,
    val showBracketedLabel: Boolean = true,
    val showFocusAccentBar: Boolean = true,
    val backgroundPainter: (DrawScope.(ThemeControlDrawContext) -> Unit)? = null,
    val foregroundPainter: (DrawScope.(ThemeControlDrawContext) -> Unit)? = null,
    val animated: Boolean = false,
)

@Immutable
data class RwppToggleStyle(
    val borderWidth: Dp = 1.dp,
    val indicatorSize: Dp = 14.dp,
    val backgroundPainter: (DrawScope.(ThemeToggleDrawContext) -> Unit)? = null,
    val foregroundPainter: (DrawScope.(ThemeToggleDrawContext) -> Unit)? = null,
    val indicatorPainter: (DrawScope.(ThemeToggleDrawContext) -> Unit)? = null,
    val animated: Boolean = false,
)

@Immutable
data class RwppSliderStyle(
    val borderWidth: Dp = 1.dp,
    val trackHeight: Dp = 26.dp,
    val thumbWidth: Dp = 10.dp,
    val trackPainter: (DrawScope.(ThemeSliderDrawContext) -> Unit)? = null,
    val thumbPainter: (DrawScope.(ThemeSliderDrawContext) -> Unit)? = null,
    val animated: Boolean = false,
)

@Immutable
data class RwppNavigationStyle(
    val containerBorderWidth: Dp = 1.dp,
    val tabBorderWidth: Dp = 1.dp,
    val showSelectedUnderline: Boolean = true,
    val selectedTextColor: Color? = null,
    val hoverTextColor: Color? = null,
    val containerBackgroundPainter: (DrawScope.(ThemePanelDrawContext) -> Unit)? = null,
    val containerForegroundPainter: (DrawScope.(ThemePanelDrawContext) -> Unit)? = null,
    val tabBackgroundPainter: (DrawScope.(ThemeControlDrawContext) -> Unit)? = null,
    val tabForegroundPainter: (DrawScope.(ThemeControlDrawContext) -> Unit)? = null,
    val animated: Boolean = false,
)

@Immutable
data class RwppScrollbarStyle(
    val thumbThickness: Dp = 8.dp,
    val borderWidth: Dp = 1.dp,
    val showCenterCore: Boolean = true,
    val thumbShape: Shape? = null,
    val trackPainter: (DrawScope.(ThemeScrollbarDrawContext) -> Unit)? = null,
    val thumbPainter: (DrawScope.(ThemeScrollbarDrawContext) -> Unit)? = null,
    val animated: Boolean = false,
)

@Immutable
data class RwppListCardStyle(
    val borderWidth: Dp = 1.dp,
    val hoverScale: Float = 1.008f,
    val pressScale: Float = 0.99f,
    val showLeftAccentBar: Boolean = true,
    val headerBackgroundPainter: (DrawScope.(ThemePanelDrawContext) -> Unit)? = null,
    val backgroundPainter: (DrawScope.(ThemeControlDrawContext) -> Unit)? = null,
    val foregroundPainter: (DrawScope.(ThemeControlDrawContext) -> Unit)? = null,
    val animated: Boolean = false,
)

@Immutable
data class RwppThemeStyle(
    val shapes: RwppThemeShapes = RwppThemeShapes(),
    val panel: RwppPanelStyle = RwppPanelStyle(),
    val button: RwppButtonStyle = RwppButtonStyle(),
    val header: RwppHeaderStyle = RwppHeaderStyle(),
    val typography: RwppTypographyStyle = RwppTypographyStyle(),
    val transition: RwppTransitionStyle = RwppTransitionStyle(),
    val ambient: RwppAmbientStyle = RwppAmbientStyle(),
    val sounds: RwppThemeSoundStyle = RwppThemeSoundStyle.Default,
    val input: RwppInputStyle = RwppInputStyle(),
    val toggle: RwppToggleStyle = RwppToggleStyle(),
    val slider: RwppSliderStyle = RwppSliderStyle(),
    val navigation: RwppNavigationStyle = RwppNavigationStyle(),
    val scrollbar: RwppScrollbarStyle = RwppScrollbarStyle(),
    val listCard: RwppListCardStyle = RwppListCardStyle(),
) {
    val requiresAnimationClock: Boolean
        get() = panel.animated ||
            button.animated ||
            ambient.animated ||
            input.animated ||
            toggle.animated ||
            slider.animated ||
            navigation.animated ||
            scrollbar.animated ||
            listCard.animated

    companion object {
        val AeroDefault = RwppThemeStyle()
    }
}

/**
 * Full theme contract that both built-in RWPP palettes and RWML extensions can register into
 * [RwppThemeRegistry]. Extensions only need `compileOnly` access to `rwpp-api-ui-theme` and never
 * require the Compose compiler plugin to author custom visuals.
 */
@Immutable
data class RwppThemeDefinition(
    val id: String,
    val colorScheme: ColorScheme,
    val displayName: String = id,
    val displayNameKey: String? = null,
    val description: String = "",
    val descriptionKey: String? = null,
    val author: String? = null,
    val extensionId: String? = null,
    val style: RwppThemeStyle = RwppThemeStyle.AeroDefault,
    val previewColors: List<Color> = listOf(
        colorScheme.primary,
        colorScheme.secondary,
        colorScheme.tertiary,
        colorScheme.surfaceContainer,
    ),
) {
    init {
        require(id.isNotBlank()) { "Theme id must not be blank." }
    }
}

/**
 * Draw-phase clock shared across theme painters. Reading [timeSeconds] only inside draw modifiers
 * avoids recomposing the UI tree on every animation frame.
 */
@Stable
class RwppThemeClock {
    var timeSeconds: Float by mutableFloatStateOf(0f)
        internal set
}

/**
 * Reactive registry of built-in and extension-contributed RWPP UI themes.
 */
object RwppThemeRegistry {
    private val lock = Any()
    private val builtInDefinitions: List<RwppThemeDefinition> = builtInThemeColorSchemes.map { (id, scheme) ->
        RwppThemeDefinition(
            id = id,
            colorScheme = scheme,
            displayName = id,
        )
    }
    private val builtInIds: Set<String> = builtInDefinitions.mapTo(LinkedHashSet()) { it.id }
    private val customTokens = LinkedHashMap<String, RegistrationToken>()
    private val registeredEntries = mutableStateListOf<RwppThemeDefinition>().apply {
        addAll(builtInDefinitions)
    }

    private class RegistrationToken(val definition: RwppThemeDefinition)

    /** Live Compose-observable list of all built-in and extension themes. */
    val entries: List<RwppThemeDefinition>
        get() = registeredEntries

    /** Monotonic revision incremented on every registration, replacement, or removal. */
    var revision: Int by mutableIntStateOf(0)
        private set

    /** Registers or replaces a theme by [RwppThemeDefinition.id], returning a handle to unregister it. */
    fun register(definition: RwppThemeDefinition): AutoCloseable {
        val token = RegistrationToken(definition)
        synchronized(lock) {
            customTokens[definition.id] = token
            rebuildLocked()
        }
        return AutoCloseable {
            synchronized(lock) {
                if (customTokens[definition.id] === token) {
                    customTokens.remove(definition.id)
                    rebuildLocked()
                }
            }
        }
    }

    /** Unregisters a custom theme by [id]. Built-in themes are preserved or restored to default. */
    fun unregister(id: String): Boolean = synchronized(lock) {
        val removed = customTokens.remove(id) != null
        if (removed) rebuildLocked()
        removed
    }

    fun find(id: String): RwppThemeDefinition? =
        registeredEntries.firstOrNull { it.id == id }

    fun resolve(id: String): RwppThemeDefinition =
        find(id) ?: builtInDefinitions.first()

    fun isBuiltIn(id: String): Boolean = id in builtInIds

    fun colorSchemesMap(): Map<String, ColorScheme> =
        LinkedHashMap<String, ColorScheme>(registeredEntries.size).apply {
            for (entry in registeredEntries) {
                put(entry.id, entry.colorScheme)
            }
        }

    /** Currently active theme id. */
    val activeThemeId: String
        get() = AeroThemeState.selectedColorSchemeName

    /** Switches the active theme (persisting through the host when attached). Returns false if unknown. */
    fun selectTheme(id: String): Boolean {
        if (find(id) == null) return false
        AeroThemeState.selectedColorSchemeName = id
        AeroThemeState.onThemeSelected?.invoke(id)
        return true
    }

    /** Clears all non-built-in registrations (primarily for tests). */
    fun clearCustomThemes() {
        synchronized(lock) {
            if (customTokens.isEmpty()) return
            customTokens.clear()
            rebuildLocked()
        }
    }

    private fun rebuildLocked() {
        val merged = ArrayList<RwppThemeDefinition>(builtInDefinitions.size + customTokens.size)
        val defaultBuiltIn = builtInDefinitions.first()
        merged.add(customTokens[defaultBuiltIn.id]?.definition ?: defaultBuiltIn)
        // Show extension-contributed themes right after the default RWPP theme so users see them immediately.
        for ((id, token) in customTokens) {
            if (id !in builtInIds) merged.add(token.definition)
        }
        for (index in 1 until builtInDefinitions.size) {
            val builtIn = builtInDefinitions[index]
            merged.add(customTokens[builtIn.id]?.definition ?: builtIn)
        }
        registeredEntries.clear()
        registeredEntries.addAll(merged)
        revision++
    }
}

val LocalRwppTheme = staticCompositionLocalOf<RwppThemeDefinition> {
    RwppThemeRegistry.resolve("RWPP")
}

val LocalRwppThemeStyle = staticCompositionLocalOf<RwppThemeStyle> {
    RwppThemeStyle.AeroDefault
}

val LocalRwppThemeClock = staticCompositionLocalOf {
    RwppThemeClock()
}
