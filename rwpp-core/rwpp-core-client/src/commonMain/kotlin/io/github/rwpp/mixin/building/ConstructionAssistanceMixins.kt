/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.building

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.game.building.ConstructionAssistance
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.InjectionPoint

@AsmMixin("com/corrodinggames/rts/gameFramework/CommandControllerCommand")
object ConstructionAssistCommandMixin {
    @AsmInject(method = "issueCommand()V", target = InjectionPoint.TAIL, require = 1)
    fun applied(target: Any) = ConstructionAssistance.onCommandApplied(target as CommandControllerCommand)
}

@AsmMixin("com/corrodinggames/rts/game/units/OrderableUnit")
object ConstructionAssistWaypointMixin {
    @AsmInject(method = "popWaypoint()V", target = InjectionPoint.HEAD, require = 1)
    fun observeCompletedConstruction(target: Any) = ConstructionAssistance.beforeWaypointRemoved(target as OrderableUnit)
}

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine")
object ConstructionAssistUpdateMixin {
    @AsmInject(method = "update(F)V", target = InjectionPoint.TAIL, require = 1)
    fun assignIdleHelpers(target: Any) {
        val engine = GameEngine.getInstance() ?: return
        if (engine.interfaceEngine === target) ConstructionAssistance.update(engine)
    }
}
