/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.hud

import io.github.rwpp.config.HudComponentData
import io.github.rwpp.ui.LEGACY_TOUCH_SELECTION_CONTROLS_HUD_ID
import io.github.rwpp.ui.splitLegacyTouchSelectionControls

/** Keep saved components, while merging the retired horizontal bar and detached minimap. */
internal fun normalizeHudComponents(components: MutableList<HudComponentData>) {
    // Move only the previous default anchor out from under the left menu icon.
    components.filter { it.id == "telemetry" && it.relativeX == 0.02f && it.relativeY == 0.01f }
        .forEach { it.relativeX = 0.06f }
    val console = components.firstOrNull { it.id == "hud_console_vertical" }
        ?: components.firstOrNull { it.id == "hud_console" }?.apply {
            id = "hud_console_vertical"
            relativeX = 1f
            relativeY = 0f
        }
    components.removeAll {
        it.id == "minimap" || it.id == "hud_console" ||
                it.id == "hud_console_vertical" && it !== console
    }
    // Mod resources render inside the status readout again; a layout written while they were a
    // separate component must not keep an empty duplicate anchor.
    components.removeAll { it.id == "custom_resources" || it.id == "diplomacy_info" }
    // Split the legacy bundled Android touch controls panel into individually positionable buttons.
    val legacyTouch = components.firstOrNull { it.id == LEGACY_TOUCH_SELECTION_CONTROLS_HUD_ID }
    if (legacyTouch != null) {
        components.removeAll { it.id == LEGACY_TOUCH_SELECTION_CONTROLS_HUD_ID }
        val existingIds = components.mapTo(mutableSetOf()) { it.id }
        for (buttonData in splitLegacyTouchSelectionControls(legacyTouch)) {
            if (buttonData.id !in existingIds) {
                components.add(buttonData)
                existingIds.add(buttonData.id)
            }
        }
    }
}
