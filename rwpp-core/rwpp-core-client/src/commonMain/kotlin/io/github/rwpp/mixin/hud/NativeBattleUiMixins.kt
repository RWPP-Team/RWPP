/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.hud

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.actions.AttackModeToggle
import com.corrodinggames.rts.game.units.actions.CutSpecialAction
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.game.hud.HoldFireAction
import io.github.rwpp.game.hud.ShowSelectedUnitAttackRangeAction
import io.github.rwpp.game.hud.isAeroLiveObserver
import io.github.rwpp.game.hud.hudRoomRules
import io.github.rwpp.game.hud.isHudReclaimTargetRestricted
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.ModifyReturnValue
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.WrapMethod
import com.corrodinggames.rts.game.units.Unit as GameUnit

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/BattleInterface")
object NativeBattleUiMixin {
    @ModifyReturnValue(
        method = "getSpecialActionsForSelection(Lcom/corrodinggames/rts/game/units/Unit;Ljava/util/ArrayList;)Ljava/util/ArrayList;",
        require = 1,
    )
    fun updateSelectionActions(
        result: ArrayList<*>?,
        selectedUnit: GameUnit?,
        selectedUnits: ArrayList<*>?,
    ): ArrayList<*>? {
        if (result == null) return null
        @Suppress("UNCHECKED_CAST")
        val actions = result as ArrayList<Any>
        appendAttackRangeActions(actions, selectedUnit)
        if (selectedUnit != null && selectedUnits != null) restoreHoldFire(actions, selectedUnits)
        return actions
    }

    private fun appendAttackRangeActions(actions: ArrayList<Any>, selectedUnit: GameUnit?) {
        if (!appKoin.get<Settings>().showExtraButton) return
        if (selectedUnit == null) {
            actions.addIfMissing(ShowBuildingAttackRangeAction)
            actions.addIfMissing(ShowUnitAttackRangeAction)
        } else if (selectedUnit is OrderableUnit && selectedUnit.maxAttackRange > 0f) {
            actions.addIfMissing(ShowSelectedUnitAttackRangeAction)
        }
    }

    private fun ArrayList<Any>.addIfMissing(action: CutSpecialAction) {
        if (none { it is CutSpecialAction && it.actionIdString == action.actionIdString }) add(action)
    }

    private fun restoreHoldFire(actions: ArrayList<Any>, selection: ArrayList<*>) {
        val engine = GameEngine.getInstance()
        if (engine.replayEngine.isPlayingReplay || isAeroLiveObserver(engine) ||
            !HoldFireAction.isVisible(engine, selection)
        ) return
        val existing = actions.indexOfFirst { it is AttackModeToggle }
        if (existing >= 0) actions[existing] = HoldFireAction
        else actions.add(0, HoldFireAction)
    }

    /** Retains native group selection and hotkeys while the Aero HUD draws the visible group row. */
    @WrapMethod(method = "handleUnitGroups(F)V", require = 1)
    fun updateNativeGroups(deltaTime: Float, operation: Operation<*>) {
        val engine = GameEngine.getInstance()
        val nativeShowGroups = engine.settings.showUnitGroups
        if (nativeShowGroups) engine.settings.showUnitGroups = false
        try {
            operation.call(deltaTime)
        } finally {
            engine.settings.showUnitGroups = nativeShowGroups
        }
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/gui/InterfaceEngine")
object NativeReclaimFeedbackMixin {
    @AsmInject(
        method = "orderReclaim(Lcom/corrodinggames/rts/game/units/Unit;)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun rejectRestrictedTarget(callback: CallbackInfo, receiver: Any, target: GameUnit?) {
        if (target == null) {
            callback.cancel()
            return
        }
        if (!isHudReclaimTargetRestricted(hudRoomRules(), target.unitTypeInterface?.internalName)) return
        (receiver as InterfaceEngine).playOrderErrorEffect(target.x, target.y, target.height)
        callback.cancel()
    }
}

private object ShowBuildingAttackRangeAction : CutSpecialAction("c_show_attack_range_building") {
    override fun getDisplayName(): String = "Show Attack Range Building"

    override fun getDisplayDescription(): String = readI18n("rwpp.settings.showAttackRange")

    override fun onButtonClicked(unit: GameUnit, alternate: Boolean): Boolean {
        appKoin.get<Settings>().showBuildingAttackRange = !appKoin.get<Settings>().showBuildingAttackRange
        return true
    }

    override fun compareTo(other: Any?): Int = 0
}

private object ShowUnitAttackRangeAction : CutSpecialAction("c_show_attack_range_units") {
    override fun getDisplayName(): String = "Show Attack Range Units"

    override fun getDisplayDescription(): String =
        "${readI18n("rwpp.settings.showAttackRange")}\n${appKoin.get<Settings>().showAttackRangeUnit}"

    override fun onButtonClicked(unit: GameUnit, alternate: Boolean): Boolean {
        val settings = appKoin.get<Settings>()
        val types = Settings.unitAttackRangeTypes
        val index = types.indexOf(settings.showAttackRangeUnit)
        settings.showAttackRangeUnit = types.getOrNull(index + 1) ?: types.first()
        return true
    }

    override fun compareTo(other: Any?): Int = 0
}
