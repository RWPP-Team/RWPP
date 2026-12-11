/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.hud

import io.github.rwpp.config.HudComponentData
import io.github.rwpp.config.HudComponentDataList
import io.github.rwpp.game.hud.NATIVE_TOUCH_CONTROL_HUD_IDS
import io.github.rwpp.ui.LEGACY_TOUCH_SELECTION_CONTROLS_HUD_ID
import io.github.rwpp.ui.TouchQuickButton
import kotlin.math.abs

internal const val REPLAY_CONTROLS_HUD_ID = "replay_controls"

internal fun defaultHudComponents(): List<HudComponentData> = listOf(
    HudComponentData("hud_console_vertical", 0f, 0f, relativeX = 1f, relativeY = 0f),
    HudComponentData("telemetry", 0f, 0f, relativeX = 1f, relativeY = 0f, dockToConsole = true),
) + defaultHudMessages() + defaultObserverHud()

private fun defaultObserverHud() =
    HudComponentData("observer_statistics", 0f, 0f, relativeX = 0.70f, relativeY = 0.16f)

private fun defaultHudMessages() = listOf(
    HudComponentData("chat", 0f, 0f, relativeX = 0.02f, relativeY = 0.28f),
    HudComponentData("events", 0f, 0f, relativeX = 0.5f, relativeY = 0.10f),
)

private val previousDefaultAnchors = mapOf(
    "hud_console_vertical" to (1f to 0f),
    "telemetry" to (0.06f to 0.01f),
    "chat" to (0.02f to 0.28f),
    "events" to (0.5f to 0.10f),
    "quick_selection" to (0.02f to 0.98f),
    "unit_groups" to (0.48f to 0.98f),
    "observer_statistics" to (0.70f to 0.16f),
)

private val separatelySeededHudIds = setOf(
    "sandbox_editor",
    "survival_wave",
    LEGACY_TOUCH_SELECTION_CONTROLS_HUD_ID,
    REPLAY_CONTROLS_HUD_ID,
) + TouchQuickButton.allHudIds + NATIVE_TOUCH_CONTROL_HUD_IDS
private val consoleAndStatusAnchors = mapOf("hud_console_vertical" to (1f to 0f), "telemetry" to (1f to 0f))
private val messageHudAnchors = consoleAndStatusAnchors + previousDefaultAnchors.filterKeys { it == "chat" || it == "events" }

/** Recognize the original stock layout by all of its anchors and scales. */
private fun isPreviousDefault(components: List<HudComponentData>): Boolean =
    components.map { it.id }.sorted() == previousDefaultAnchors.keys.sorted() && components.all { component ->
        val (x, y) = previousDefaultAnchors.getValue(component.id)
        val actualX = component.relativeX ?: return@all false
        val actualY = component.relativeY ?: return@all false
        val atDefaultX = abs(actualX - x) < 0.0001f || (component.id == "telemetry" && abs(actualX - 0.02f) < 0.0001f)
        component.scale == 1f && !component.dockToConsole && atDefaultX && abs(actualY - y) < 0.0001f
    }

private fun matchesDockedDefault(components: List<HudComponentData>, anchors: Map<String, Pair<Float, Float>>): Boolean =
    components.map { it.id }.sorted() == anchors.keys.sorted() && components.all { component ->
        val (x, y) = anchors.getValue(component.id)
        component.scale == 1f && component.dockToConsole == (component.id == "telemetry") &&
            abs((component.relativeX ?: return@all false) - x) < 0.0001f &&
            abs((component.relativeY ?: return@all false) - y) < 0.0001f
    }

/** Fill a new layout or update the previous stock layout. */
internal fun initializeDefaultHud(layout: HudComponentDataList) {
    val components = layout.hudComponentDataList
    val standard = components.filterNot { it.id in separatelySeededHudIds }
    val oldDefault = !layout.modeDefaultsInitialized && isPreviousDefault(standard)
    val consoleAndStatusDefault = matchesDockedDefault(standard, consoleAndStatusAnchors)
    val restoreObserver = !layout.modeDefaultsInitialized &&
        (matchesDockedDefault(standard, messageHudAnchors) || (consoleAndStatusDefault && !layout.messageDefaultsInitialized))
    when {
        !layout.defaultsInitialized && components.isEmpty() -> components.addAll(defaultHudComponents())
        oldDefault -> {
            components.removeAll { it.id !in separatelySeededHudIds }
            components.addAll(defaultHudComponents())
        }
        else -> {
            if (!layout.messageDefaultsInitialized && consoleAndStatusDefault) components.addAll(defaultHudMessages())
            if (restoreObserver) components.add(defaultObserverHud())
        }
    }
    // Preserve a returning player's touch layout, except when upgrading an unedited stock layout.
    if (!layout.modeDefaultsInitialized && layout.defaultsInitialized && !oldDefault && !restoreObserver) {
        layout.touchControlsInitialized = true
    }
    if (!layout.replayControlsInitialized && components.none { it.id == REPLAY_CONTROLS_HUD_ID }) {
        components.add(HudComponentData(REPLAY_CONTROLS_HUD_ID, 8f, 52f))
    }
    layout.defaultsInitialized = true
    layout.messageDefaultsInitialized = true
    layout.modeDefaultsInitialized = true
    layout.replayControlsInitialized = true
}
