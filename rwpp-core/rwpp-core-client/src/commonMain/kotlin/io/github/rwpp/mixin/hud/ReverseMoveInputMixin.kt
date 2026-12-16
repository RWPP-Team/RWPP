/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.hud

import android.graphics.Point
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import io.github.rwpp.game.hotkeys.NativeGameHotkeys
import io.github.rwpp.game.hotkeys.ReverseMoveAction
import io.github.rwpp.game.hotkeys.ReverseMoveController
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint

/** Dispatches ground/minimap clicks while [ReverseMoveAction] is armed or the reverse hotkey is held. */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine", priority = 1100)
object ReverseMoveInputMixin {
    @AsmInject(
        method = "orderAttackMove(FFLandroid/graphics/Point;)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun dispatchReverseMove(callback: CallbackInfo, self: Any, worldX: Float, worldY: Float, minimapPoint: Any?) {
        val ui = self as InterfaceEngine
        if (ui.activeSpecialAction === ReverseMoveAction) {
            ReverseMoveController.orderReverseMove(GameEngine.getInstance(), worldX, worldY, minimapPoint as? Point)
            callback.cancel()
        }
    }

    @AsmInject(
        method = "orderMove(FFLandroid/graphics/Point;)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun dispatchHeldReverseMove(callback: CallbackInfo, self: Any, worldX: Float, worldY: Float, minimapPoint: Any?) {
        if (GameEngine.isDesktopVersion() && NativeGameHotkeys.isReverseMoveHeld()) {
            val engine = GameEngine.getInstance()
            if (ReverseMoveController.orderReverseMove(engine, worldX, worldY, minimapPoint as? Point)) {
                callback.cancel()
            }
        }
    }
}
