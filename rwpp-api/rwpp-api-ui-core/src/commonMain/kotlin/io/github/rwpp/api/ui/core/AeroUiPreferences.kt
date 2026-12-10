package io.github.rwpp.api.ui.core

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

const val DEFAULT_HUD_PANEL_OPACITY = 0.7f

object HudOpacity {
    private var state by mutableFloatStateOf(DEFAULT_HUD_PANEL_OPACITY)

    var value: Float
        get() = state
        set(value) {
            state = value.coerceIn(0f, 1f)
        }
}

val LocalPanelAlphaOverride = staticCompositionLocalOf<Float?> { null }

fun hudPanelAlpha(designed: Float): Float =
    (designed + HudOpacity.value - DEFAULT_HUD_PANEL_OPACITY).coerceIn(0.05f, 1f)

@Immutable
data class AeroUiPreferences(
    val animationsEnabled: Boolean = true,
    val isDesktop: Boolean = true,
    val boldText: Boolean = false,
)

val LocalAeroUiPreferences = compositionLocalOf { AeroUiPreferences() }

object AeroUiSettings {
    var animationsEnabled by mutableStateOf(true)
    var isDesktop by mutableStateOf(true)
    var boldText by mutableStateOf(false)
}

object AeroThemeState {
    var selectedColorSchemeName by mutableStateOf("RWPP")
    @Volatile
    var onThemeColorApplied: ((Color) -> Unit)? = null
    @Volatile
    var onThemeSelected: ((String) -> Unit)? = null
}

val LocalWindowManager = compositionLocalOf<WindowManager> {
    WindowManager.Large
}
