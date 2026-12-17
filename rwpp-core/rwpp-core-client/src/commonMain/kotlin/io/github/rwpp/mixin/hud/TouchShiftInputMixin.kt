/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.hud

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.game.hotkeys.TouchShiftController
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.ModifyReturnValue

/**
 * Feeds the Android virtual Shift HUD toggle into native `InterfaceEngine.isShiftKeyDown`,
 * allowing waypoint queueing, repeated targeting orders, additive selection, and batch queueing
 * even when `settings.keyboardSupport` is disabled on touch devices.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine", priority = 1000)
object TouchShiftInputMixin {
    @ModifyReturnValue(
        method = "isShiftKeyDown(Lcom/corrodinggames/rts/gameFramework/GameEngine;)Z",
        require = 1,
    )
    fun applyTouchShift(original: Boolean, engine: Any?): Boolean =
        original || TouchShiftController.isActiveForEngine(engine as? GameEngine)
}
