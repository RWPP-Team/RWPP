/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.gameFramework.render.CanvasLike
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.Redirect
import kim.der.relaycn.asm.api.annotation.WrapOperation

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object GroupRenderMixin {
    @JvmStatic
    @Redirect(
        method = "drawAllSynchronized(Lcom/corrodinggames/rts/gameFramework/render/CanvasLike;F)V",
        target = "com.corrodinggames.rts.game.RWGameEngine.drawAll(" +
            "Lcom/corrodinggames/rts/gameFramework/render/CanvasLike;F)V",
        require = 1,
        allow = 1,
    )
    fun drawWithCorrections(receiver: Any, canvas: CanvasLike?, delta: Float) {
        val engine = receiver as RWGameEngine
        if (SessionMode.aoi || RenderCorrections.hasOffsets()) {
            RenderCorrections.render(engine, canvas, delta)
        } else {
            engine.drawAll(canvas, delta)
        }
    }
}

@AsmMixin("com/corrodinggames/rts/game/units/Unit")
object ProtectedCombatRenderMixin {
    @JvmStatic
    @WrapOperation(
        method = "shouldRender(Lcom/corrodinggames/rts/gameFramework/GameEngine;)Z",
        at = At(
            InjectionPoint.INVOKE,
            target = "com.corrodinggames.rts.game.units.Unit.isVisibleToTeam(Lcom/corrodinggames/rts/game/Team;)Z",
        ),
        require = 1,
    )
    fun includeCombatContact(unit: Any, viewer: Any?, original: Operation<Boolean>): Boolean {
        if (SessionMode.nativeGuest && ProtectedNativeRuntime.showsCombatContact(unit as Unit, viewer as Team?)) {
            return true
        }
        return original.call(unit, viewer)
    }
}
