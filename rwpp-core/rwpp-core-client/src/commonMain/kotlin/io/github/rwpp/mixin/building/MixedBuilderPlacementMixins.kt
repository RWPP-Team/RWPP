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
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import io.github.rwpp.game.building.MixedBuilderPlacement
import kim.der.relaycn.asm.api.annotation.*
import com.corrodinggames.rts.game.units.Unit as GameUnit

private const val GET_COMMON_SELECTED_UNIT =
    "com/corrodinggames/rts/gameFramework/gui/BattleInterface.getCommonSelectedUnit()Lcom/corrodinggames/rts/game/units/Unit;"
private const val ADD_SELECTED_UNITS_TO_COMMAND =
    "com/corrodinggames/rts/gameFramework/gui/InterfaceEngine.addSelectedUnitsToCommand(Lcom/corrodinggames/rts/gameFramework/CommandControllerCommand;)V"
private const val GET_FIRST_CONTROLLABLE_UNIT =
    "com/corrodinggames/rts/gameFramework/gui/InterfaceEngine.getFirstControllableSelectedUnit()Lcom/corrodinggames/rts/game/units/OrderableUnit;"

/**
 * Allows mixed builder selections (such as Builder + Combat Engineer) to preview and place
 * buildings without BattleInterface.getCommonSelectedUnit() returning null, and routes each
 * build order only to selected units capable of building it.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine", priority = 1050)
object MixedBuilderPlacementMixin {
    @ModifyExpressionValue(
        method = HANDLE_BUILDING_PLACEMENT,
        ordinal = 0,
        at = At(InjectionPoint.INVOKE, target = GET_COMMON_SELECTED_UNIT),
        require = 1,
    )
    fun resolveMixedBuilderForPlacement(common: GameUnit?): GameUnit? {
        val ui = runCatching { GameEngine.getInstance()?.interfaceEngine }.getOrNull() ?: return common
        return MixedBuilderPlacement.resolvePlacementUnit(ui, common)
    }

    @WrapOperation(
        method = HANDLE_BUILDING_PLACEMENT,
        ordinal = -1,
        at = At(InjectionPoint.INVOKE, target = ADD_SELECTED_UNITS_TO_COMMAND),
        require = 2,
    )
    fun addCapableBuildersOnly(
        self: Any,
        command: CommandControllerCommand,
        original: Operation<kotlin.Unit>,
    ) {
        val ui = self as? InterfaceEngine
        if (ui == null || !MixedBuilderPlacement.addCapableBuildersToCommand(ui, command)) {
            original.call(self, command)
        }
    }

    @WrapOperation(
        method = HANDLE_BUILDING_PLACEMENT,
        ordinal = 0,
        at = At(InjectionPoint.INVOKE, target = GET_FIRST_CONTROLLABLE_UNIT),
        require = 1,
    )
    fun firstCapableBuilderForBlueprint(
        self: Any,
        original: Operation<OrderableUnit?>,
    ): OrderableUnit? {
        val fallback = original.call(self)
        val ui = self as? InterfaceEngine ?: return fallback
        return MixedBuilderPlacement.firstCapableBuilder(ui, fallback)
    }
}

/** Keeps the native (non-Aero) action bar usable when only mixed builder types are selected. */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/BattleInterface", priority = 1050)
object MixedBuilderNativeActionBarMixin {
    @ModifyExpressionValue(
        method = "renderActionBar(F)I",
        ordinal = 0,
        at = At(InjectionPoint.INVOKE, target = GET_COMMON_SELECTED_UNIT),
        require = 1,
    )
    fun resolveMixedBuildersForNativeActionBar(common: GameUnit?): GameUnit? {
        if (common != null) return common
        val ui = runCatching { GameEngine.getInstance()?.interfaceEngine }.getOrNull() ?: return null
        return MixedBuilderPlacement.resolveActionBarOwner(ui, null)
    }
}
