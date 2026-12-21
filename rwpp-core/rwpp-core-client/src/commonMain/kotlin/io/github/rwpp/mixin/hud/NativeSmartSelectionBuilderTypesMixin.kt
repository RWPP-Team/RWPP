/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.hud

import com.corrodinggames.rts.game.units.BaseUnit
import com.corrodinggames.rts.game.units.OrderableUnit
import io.github.rwpp.logic.GameVisualSettings
import io.github.rwpp.logic.selection.SmartSelectionBuilderTypeRules
import kim.der.relaycn.asm.api.annotation.*

/**
 * Adds configured builder-like types to the native smart-selection rules at the exact
 * mixed-combat drag-selection checks. It does not alter unit capabilities or other selection paths.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/BattleInterface")
object NativeSmartSelectionBuilderTypesMixin {
    private const val ORDERABLE_CAN_ATTACK =
        "com.corrodinggames.rts.game.units.OrderableUnit.canAttack()Z"
    private const val BASE_IS_BUILDER =
        "com.corrodinggames.rts.game.units.BaseUnit.isBuilder()Z"
    private const val BASE_CAN_ATTACK =
        "com.corrodinggames.rts.game.units.BaseUnit.canAttack()Z"

    /** Native short-circuiting reaches this call only after canAttackIndependently() is true. */
    @Redirect(
        method = "handleDragSelection(F)V",
        target = ORDERABLE_CAN_ATTACK,
        require = 1,
    )
    fun configuredBuilderDoesNotStartCombatMode(
        unit: OrderableUnit,
    ): Boolean = unit.canAttack() && !SmartSelectionExtraTypes.contains(unit)

    @Redirect(
        method = "handleDragSelection(F)V",
        target = BASE_IS_BUILDER,
        require = 1,
    )
    fun configuredTypeIsBuilderForMixedSelection(
        unit: BaseUnit,
    ): Boolean = unit.isBuilder || SmartSelectionExtraTypes.contains(unit)

    @Redirect(
        method = "handleDragSelection(F)V",
        target = BASE_CAN_ATTACK,
        require = 1,
    )
    fun configuredTypeIsNonCombatBuilderForMixedSelection(
        unit: BaseUnit,
    ): Boolean = unit.canAttack() && !SmartSelectionExtraTypes.contains(unit)
}

private object SmartSelectionExtraTypes {
    private var cachedText: String? = null
    private var cachedRules = SmartSelectionBuilderTypeRules.fromConfig("")

    fun contains(unit: BaseUnit): Boolean {
        val settings = GameVisualSettings.get() ?: return false
        val currentText = settings.smartSelectionExtraBuilders
        if (currentText != cachedText) {
            cachedText = currentText
            cachedRules = SmartSelectionBuilderTypeRules.fromConfig(currentText)
        }
        if (cachedRules.unitTypeIds.isEmpty()) return false
        val internalName = unit.unitTypeInterface?.internalName ?: return false
        return cachedRules.contains(internalName)
    }
}
