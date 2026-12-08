/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.game

import com.corrodinggames.rts.gameFramework.effects.EffectEmitter
import io.github.rwpp.logic.GameVisualSettings
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Redirect

/** Keep the native emitter's object ID and lifetime, even when its particles are hidden. */
@AsmMixin("com/corrodinggames/rts/game/units/OrderableUnit")
object DeathSmokeMixin {
    @Redirect(
        method = "spawnDeathEffects(Lcom/corrodinggames/rts/game/units/UnitSize;Z)V", at = At(
            value = InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/gameFramework/effects/EffectEmitter.createSmokeEmitter(FF)Lcom/corrodinggames/rts/gameFramework/effects/EffectEmitter;"
        ), require = 1
    )
    fun smoke(x: Float, y: Float): EffectEmitter =
        applyVisualSetting(EffectEmitter.createSmokeEmitter(x, y))

    @Redirect(
        method = "spawnDeathEffects(Lcom/corrodinggames/rts/game/units/UnitSize;Z)V", at = At(
            value = InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/gameFramework/effects/EffectEmitter.createFireEmitter(FF)Lcom/corrodinggames/rts/gameFramework/effects/EffectEmitter;"
        ), require = 1
    )
    fun fire(x: Float, y: Float): EffectEmitter =
        applyVisualSetting(EffectEmitter.createFireEmitter(x, y))

    private fun applyVisualSetting(emitter: EffectEmitter): EffectEmitter = emitter.apply {
        if (GameVisualSettings.get()?.suppressDeathSmoke == true) emitting = false
    }
}
