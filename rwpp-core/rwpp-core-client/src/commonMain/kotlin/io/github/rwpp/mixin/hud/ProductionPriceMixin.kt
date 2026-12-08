/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.hud

import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.custom.price.CustomPrice
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import io.github.rwpp.game.hud.OverflowProductionQueue
import io.github.rwpp.game.hud.ProductionPriceProbe
import kim.der.relaycn.asm.api.annotation.*

@AsmMixin("com/corrodinggames/rts/game/units/actions/SpecialAction")
object ProductionPriceMixin {
    @WrapOperation(
        method = "canAffordForUnit(Lcom/corrodinggames/rts/game/units/Unit;Z)Z",
        at = At(InjectionPoint.INVOKE, target =
            "com/corrodinggames/rts/game/units/custom/price/CustomPrice.canAffordWithLagHiding(Lcom/corrodinggames/rts/game/units/Unit;Z)Z"),
        require = 1,
    )
    fun checkResourceAmounts(price: CustomPrice, owner: Unit, useLagHiding: Boolean, original: Operation<Boolean>): Boolean =
        ProductionPriceProbe.allows(price, owner) ?: original.call(price, owner, useLagHiding)

    @WrapOperation(
        method = "canAffordForUnit(Lcom/corrodinggames/rts/game/units/Unit;Z)Z",
        at = At(InjectionPoint.INVOKE, target =
            "com/corrodinggames/rts/game/units/custom/price/CustomPrice.canAfford(Lcom/corrodinggames/rts/game/units/Unit;)Z"),
        require = 1,
    )
    fun checkActualResources(price: CustomPrice, owner: Unit, original: Operation<Boolean>): Boolean =
        ProductionPriceProbe.allows(price, owner) ?: original.call(price, owner)
}

@AsmMixin("com/corrodinggames/rts/gameFramework/CommandControllerCommand")
object DeferredProductionCommandMixin {
    @AsmInject(method = "applyQueuedActionBookkeeping()V", target = InjectionPoint.TAIL, require = 1)
    fun sent(target: Any) = OverflowProductionQueue.recordNetworkSend(target as CommandControllerCommand)

    @AsmInject(method = "issueCommand()V", target = InjectionPoint.HEAD, require = 1)
    fun beforeIssue(target: Any) = OverflowProductionQueue.beforeApplication(target as CommandControllerCommand)

    @AsmInject(method = "issueCommand()V", target = InjectionPoint.RETURN, require = 1)
    fun afterIssue(target: Any) = OverflowProductionQueue.afterApplication(target as CommandControllerCommand)
}
