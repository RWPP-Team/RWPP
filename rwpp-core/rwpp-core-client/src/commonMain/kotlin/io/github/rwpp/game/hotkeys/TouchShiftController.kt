/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.hotkeys

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.config.Settings

/**
 * Virtual Shift toggle for Android touch HUD controls.
 *
 * When active, [io.github.rwpp.mixin.hud.TouchShiftInputMixin] makes native
 * `InterfaceEngine.isShiftKeyDown(GameEngine)` return `true`, enabling Shift-queued orders
 * (move, attack, attack-move, reverse-move, reclaim, repair, patrol, special targets),
 * additive unit/box selection, and batch production queueing on touch devices without a keyboard.
 */
internal object TouchShiftController {
    @Volatile
    private var active = false

    @Volatile
    private var mapOwner: Any? = null

    val isActive: Boolean
        get() = active

    fun reset() {
        active = false
        mapOwner = null
    }

    internal fun isActiveForState(mapIdentity: Any?, isReplay: Boolean): Boolean {
        if (!active) return false
        if (mapIdentity == null || isReplay) {
            reset()
            return false
        }
        val owner = mapOwner
        if (owner != null && owner !== mapIdentity) {
            reset()
            return false
        }
        return true
    }

    internal fun toggleForState(mapIdentity: Any?, isReplay: Boolean, isSpectator: Boolean): Boolean? {
        if (mapIdentity == null || isReplay || isSpectator) {
            reset()
            return null
        }
        val owner = mapOwner
        if (owner != null && owner !== mapIdentity) {
            active = false
        }
        val next = !active
        active = next
        mapOwner = if (next) mapIdentity else null
        return next
    }

    fun isActiveForEngine(engine: GameEngine?): Boolean {
        if (!active) return false
        val eng = engine ?: return false
        val isReplay = runCatching { eng.replayEngine?.isPlayingReplay == true }.getOrDefault(false)
        return isActiveForState(eng.map, isReplay)
    }

    fun toggle(
        engine: GameEngine = GameEngine.getInstance(),
        settings: Settings? = null,
    ): Boolean {
        val isReplay = runCatching { engine.replayEngine?.isPlayingReplay == true }.getOrDefault(false)
        val isSpectator = runCatching { engine.playerTeam?.isSpectator == true }.getOrDefault(false)
        val next = toggleForState(engine.map, isReplay, isSpectator) ?: return false
        val message = readI18n(if (next) "rwpp.selection.toast.shiftOn" else "rwpp.selection.toast.shiftOff")
        if (settings?.hideOriginalHud == true && settings.showHotkeyHints) {
            SelectionHotkeyFeedback.publish("SHIFT", message)
        }
        if (settings != null && !settings.hideOriginalHud) {
            runCatching { engine.interfaceEngine.showScreenMessage(message, 75) }
        }
        return next
    }
}
