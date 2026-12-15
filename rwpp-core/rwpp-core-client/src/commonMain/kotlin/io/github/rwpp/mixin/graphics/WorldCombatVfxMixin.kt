/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.graphics

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.effects.EffectEngine
import io.github.rwpp.api.extension.WorldGraphicsBridge
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Redirect

/**
 * Forwards post-effect-layer hook inside `drawGame` to an optional graphics extension (if loaded),
 * while camera zoom is active and before full-scene post-processing.
 */
@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object WorldCombatVfxMixin {
    @Redirect(
        method = "drawGame(Lcom/corrodinggames/rts/gameFramework/render/CanvasLike;F)V",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/gameFramework/effects/EffectEngine.drawEffectsForLayer(FI)I"
        ),
        require = 2
    )
    fun drawEffectLayerWithCombatParticles(effects: EffectEngine, frameDelta: Float, layer: Int): Int {
        val drawn = effects.drawEffectsForLayer(frameDelta, layer)
        val hook = WorldGraphicsBridge.renderHook
        if (hook != null) {
            GameEngine.getInstance()?.let { hook.onAfterEffectLayer(it, frameDelta, layer) }
        }
        return drawn
    }
}
