/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.building

import com.corrodinggames.rts.game.units.EditorUnit
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.IndirectedAction
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import com.corrodinggames.rts.game.units.Unit as GameUnit

/**
 * Pure selection priority for resolving which unit validates an active building placement when
 * multiple different unit types (e.g. Builder + Combat Engineer) are selected together.
 */
internal fun <U> resolveMixedBuilderPlacementCandidate(
    common: U?,
    preferredSource: U?,
    selectedUnits: List<U>,
    hasAction: (U) -> Boolean,
    isAvailable: (U) -> Boolean,
    canAfford: (U) -> Boolean,
): U? {
    val ordered = buildList {
        if (preferredSource != null) add(preferredSource)
        if (common != null && common !== preferredSource) add(common)
        for (unit in selectedUnits) {
            if (unit !== preferredSource && unit !== common) add(unit)
        }
    }
    ordered.firstOrNull { hasAction(it) && isAvailable(it) && canAfford(it) }?.let { return it }
    ordered.firstOrNull { hasAction(it) && isAvailable(it) }?.let { return it }
    ordered.firstOrNull { hasAction(it) }?.let { return it }
    return common
}

/**
 * Pure filter for selecting which builders in a mixed selection can execute a placement order,
 * avoiding clearing waypoints on units that cannot construct the chosen building.
 */
internal fun <U> filterCapablePlacementBuilders(
    selectedUnits: List<U>,
    canExecute: (U) -> Boolean,
): List<U> = selectedUnits.filter(canExecute)

/**
 * Native HUD fallback: when BattleInterface.getCommonSelectedUnit() returns null because different
 * builder types are selected together, return the first controllable builder if every controllable
 * selected unit can place buildings so native action bars also show merged build options.
 */
internal fun <U> resolveMixedBuilderActionBarOwner(
    common: U?,
    selectedUnits: List<U>,
    isBuildCapable: (U) -> Boolean,
): U? {
    if (common != null) return common
    if (selectedUnits.size < 2) return null
    return if (selectedUnits.all(isBuildCapable)) selectedUnits.firstOrNull() else null
}

internal object MixedBuilderPlacement {
    fun resolvePlacementUnit(ui: InterfaceEngine, common: GameUnit?): GameUnit? {
        val action = ui.activeSpecialAction ?: return common
        if (action.actionType != ActionType.placeBuilding) return common
        if (action is IndirectedAction) {
            val target = action.targetUnit
            if (target != null && !target.dead && runCatching { ui.canPlayerControlUnit(target) }.getOrDefault(false)) {
                ensureSourceUnit(ui, target)
                return target
            }
        }
        val selected = controllableSelectedOrderables(ui)
        val source = (ui.specialActionSourceUnit as? OrderableUnit)?.takeIf {
            it.selected && !it.dead && runCatching { ui.canPlayerControlUnit(it) }.getOrDefault(false)
        }
        val commonControllable = (common as? OrderableUnit)?.takeIf {
            it.selected && !it.dead && runCatching { ui.canPlayerControlUnit(it) }.getOrDefault(false)
        }
        val actionId = action.storedActionId
        val resolved = resolveMixedBuilderPlacementCandidate(
            common = commonControllable,
            preferredSource = source,
            selectedUnits = selected,
            hasAction = { unit ->
                runCatching { unit.getSpecialAction(actionId) != null }.getOrDefault(false)
            },
            isAvailable = { unit ->
                runCatching { action.isAvailableForUnit(unit) }.getOrDefault(false)
            },
            canAfford = { unit ->
                runCatching { action.canAffordForUnit(unit, true) }.getOrDefault(false)
            },
        ) ?: common
        ensureSourceUnit(ui, resolved)
        return resolved
    }

    fun resolveActionBarOwner(ui: InterfaceEngine, common: GameUnit?): GameUnit? {
        if (common != null) return common
        val selected = controllableSelectedOrderables(ui)
        return resolveMixedBuilderActionBarOwner(
            common = null,
            selectedUnits = selected,
            isBuildCapable = ::hasPlaceBuildingAction,
        )
    }

    fun capableBuildersForActivePlacement(ui: InterfaceEngine): List<OrderableUnit> {
        val action = ui.activeSpecialAction ?: return emptyList()
        if (action.actionType != ActionType.placeBuilding) return emptyList()
        val selected = controllableSelectedOrderables(ui)
        if (selected.isEmpty()) return emptyList()
        val unitType = action.unitType
        val techLevel = action.techLevel
        val isActionPlacement = runCatching { action.isBuildingPlacementAction }.getOrDefault(false)
        return filterCapablePlacementBuilders(selected) { unit ->
            canUnitExecutePlacement(unit, action, unitType, techLevel, isActionPlacement)
        }
    }

    fun addCapableBuildersToCommand(ui: InterfaceEngine, command: CommandControllerCommand): Boolean {
        val capable = capableBuildersForActivePlacement(ui)
        if (capable.isEmpty()) return false
        for (unit in capable) {
            command.addUnit(unit)
        }
        return true
    }

    fun firstCapableBuilder(ui: InterfaceEngine, fallback: OrderableUnit?): OrderableUnit? =
        capableBuildersForActivePlacement(ui).firstOrNull() ?: fallback

    private fun ensureSourceUnit(ui: InterfaceEngine, candidate: GameUnit?) {
        val current = ui.specialActionSourceUnit
        if (candidate != null && (current == null || current.dead || !current.selected)) {
            ui.specialActionSourceUnit = candidate
        }
    }

    private fun controllableSelectedOrderables(ui: InterfaceEngine): List<OrderableUnit> {
        val list = ui.selectedUnits ?: return emptyList()
        val result = ArrayList<OrderableUnit>(list.size)
        for (item in list) {
            val unit = item as? OrderableUnit ?: continue
            if (!unit.selected || unit.dead) continue
            if (runCatching { ui.canPlayerControlUnit(unit) }.getOrDefault(false)) {
                result.add(unit)
            }
        }
        return result
    }

    private fun canUnitExecutePlacement(
        unit: OrderableUnit,
        action: SpecialAction,
        unitType: UnitTypeInterface?,
        techLevel: Int,
        isActionPlacement: Boolean,
    ): Boolean {
        if (unit is EditorUnit) return true
        if (isActionPlacement) {
            val owned = runCatching { unit.getSpecialAction(action.storedActionId) }.getOrNull() ?: return false
            return runCatching { owned.isAvailableForUnit(unit) && !owned.isNoCostForUnit(unit) }.getOrDefault(false)
        }
        if (unitType != null) {
            // Mirror OrderableUnit.isValidNewWaypoint(WaypointType.build): native validates by
            // (unitType, techLevel), so mixed builders with distinct action IDs for the same building
            // still cooperate, while units that cannot build this building keep their own waypoints.
            val byType = runCatching { unit.getSpecialAction(unitType, techLevel, false) }.getOrNull()
            if (byType != null) {
                return runCatching {
                    !byType.isNoCostForUnit(unit) && byType.isAvailableForUnit(unit)
                }.getOrDefault(false)
            }
        }
        val byId = runCatching { unit.getSpecialAction(action.storedActionId) }.getOrNull() ?: return false
        return runCatching {
            !byId.isNoCostForUnit(unit) && byId.isAvailableForUnit(unit)
        }.getOrDefault(false)
    }

    private fun hasPlaceBuildingAction(unit: OrderableUnit): Boolean {
        if (unit is EditorUnit) return true
        return runCatching {
            unit.specialActions.any { entry ->
                val action = entry as? SpecialAction
                action != null && action.actionType == ActionType.placeBuilding && action.unitType != null
            }
        }.getOrDefault(false)
    }
}
