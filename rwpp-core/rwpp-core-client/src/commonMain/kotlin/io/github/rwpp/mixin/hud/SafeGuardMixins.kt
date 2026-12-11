/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.hud

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import io.github.rwpp.game.hud.SafeGuardController
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import com.corrodinggames.rts.game.units.Unit as NativeUnit

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine")
object SafeGuardMixin {
    @AsmInject(
        method = "orderGuard(Lcom/corrodinggames/rts/game/units/Unit;)V",
        target = InjectionPoint.HEAD,
        require = 1,
    )
    fun suppressNonAttackingGuardUnits(target: Any, unit: Any?) {
        SafeGuardController.beforeOrderGuard(target as InterfaceEngine, unit as? NativeUnit)
    }

    @AsmInject(
        method = "update(F)V",
        target = InjectionPoint.TAIL,
        require = 1,
    )
    fun updateSafeGuardState(target: Any) {
        val engine = GameEngine.getInstance() ?: return
        if (engine.interfaceEngine === target) SafeGuardController.update(engine)
    }
}
