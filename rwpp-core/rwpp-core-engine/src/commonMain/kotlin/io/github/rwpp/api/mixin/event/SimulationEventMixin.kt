/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.mixin.event

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.event.hooks.publishNativeAfterTick
import io.github.rwpp.api.event.hooks.publishNativeBeforeTick
import io.github.rwpp.api.game.impl.RoomWorldSync
import io.github.rwpp.api.game.impl.ModWorldSync
import io.github.rwpp.api.game.impl.SyncedSimulationExecutor
import io.github.rwpp.api.game.rules.AreaRestrictions
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.InjectionPoint

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object SimulationEventMixin {
    @AsmInject(method = "updateAllGame(F)V", target = InjectionPoint.HEAD, require = 1)
    fun publishBeforeTick(target: Any, deltaTime: Float) {
        publishNativeBeforeTick(target)
        SyncedSimulationExecutor.beforeTick(target as GameEngine)
        AreaRestrictions.beforeTick()
    }

    @AsmInject(method = "updateAllGame(F)V", target = InjectionPoint.TAIL, require = 1)
    fun publishAfterTick(target: Any, deltaTime: Float) {
        AreaRestrictions.afterTick()
        publishNativeAfterTick(target)
        val engine = target as GameEngine
        RoomWorldSync.afterTick(engine)
        ModWorldSync.afterTick(engine)
    }
}
