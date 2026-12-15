/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("CAST_NEVER_SUCCEEDS", "UNUSED_PARAMETER", "unused")

package io.github.rwpp.game.hud

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.IndirectedAction
import com.corrodinggames.rts.game.units.actions.QueueUnitAction
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.game.units.statusEffects.StatusEffectSpecialActionBlock
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.gui.BattleInterface
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import com.corrodinggames.rts.gameFramework.sound.SoundEngine
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.RwppRoomRules
import io.github.rwpp.api.game.impl.RwppCommandOperation
import io.github.rwpp.api.game.mode.RecyclingRulesMode
import io.github.rwpp.appKoin
import io.github.rwpp.game.nativeaccess.NativeCommandsAccess
import io.github.rwpp.game.sandbox.sandboxNativeEditorActionsAllowed
import io.github.rwpp.ui.CommandHover
import kotlinx.coroutines.launch

internal fun hudRoomRules(): RwppRoomRules = appKoin.get<Game>().gameRoom.rwppOptions.value.rules

internal fun isHudActionRestricted(action: SpecialAction, rules: RwppRoomRules, holdFire: HoldFireState?): Boolean {
    val nativeAction = (action as? IndirectedAction)?.wrappedAction ?: action
    val actionId = action.storedActionId?.getId() ?: nativeAction.storedActionId?.getId()
    val unitName = nativeAction.unitType?.internalName
    return isHudActionRestricted(
        rules, actionId, unitName,
        producesUnit = nativeAction is QueueUnitAction || action.actionType == ActionType.placeBuilding,
        reclaims = action.actionType == ActionType.reclaimTarget,
        setsHoldFire = nativeAction === HoldFireAction && holdFire != HoldFireState.ON,
    )
}

internal fun isHudActionRestricted(
    rules: RwppRoomRules,
    actionId: String?,
    unitName: String?,
    producesUnit: Boolean,
    reclaims: Boolean,
    setsHoldFire: Boolean,
): Boolean =
    rules.holdFireDisabled && setsHoldFire ||
        rules.recyclingDisabled && (reclaims || actionId == RecyclingRulesMode.RECLAIM_TARGET_ACTION_ID) ||
        producesUnit && (unitName?.trim()?.removePrefix("u_") in rules.bannedUnits ||
            actionId?.trim()?.removePrefix("u_") in rules.bannedUnits)

internal fun isHudReclaimTargetRestricted(rules: RwppRoomRules, unitName: String?): Boolean =
    rules.recyclingDisabled || unitName?.trim()?.removePrefix("u_")?.lowercase() in rules.recyclingDisabledUnits

/** Use the native command queue so HUD actions retain multiplayer ordering and permission checks. */
internal fun executeHudAction(action: SpecialAction, units: List<Unit>) = executeHudAction(action, units, false)

internal fun executeHudAction(action: SpecialAction, units: List<Unit>, remove: Boolean, salvo: Boolean = false) {
    GameScope.launch {
        val engine = GameEngine.getInstance()
        val ui = engine.interfaceEngine
        if (units.any { it is com.corrodinggames.rts.game.units.EditorUnit } &&
            !sandboxNativeEditorActionsAllowed(engine)
        ) return@launch

        // UnitTypeInfo changes the current selection from its button callback. It is deliberately
        // available for all selected units (including units the player cannot command), and it
        // must not fall through to any game command handling.
        if (action.actionType == ActionType.infoOnly) {
            InterfaceEngine.markUiDirty()
            action.onButtonClicked(units.firstOrNull(), remove)
            return@launch
        }
        if (engine.replayEngine.isPlayingReplay || isAeroLiveObserver(engine)) return@launch
        if (!remove && isHudActionRestricted(
                action, hudRoomRules(), if (action === HoldFireAction) HoldFireAction.state(engine, units) else null,
            )
        ) return@launch
        if (salvo && !TargetedSalvo.supports(ui, action, units)) return@launch

        val targets = units.filterIsInstance<OrderableUnit>().filter {
            val owned = if (salvo) it.getSpecialAction(action.storedActionId) else action
            ui.canPlayerControlUnit(it) && (remove || owned != null && hudActionUnlocked(owned, it))
        }
        val actionPrimary = hudActionPrimaryOwner(action, targets, remove)

        // Target-mode cancellation is local UI state. It must remain possible after selection
        // changes, and cancelActiveAction also clears placement and patrol marker state.
        if (actionPrimary == null) {
            val route = hudActionRoute(
                action.actionType, remove, queueEntryAvailable = false,
                activeActionMatches = ui.activeSpecialAction == action
            )
            if (route == HudActionRoute.CancelActiveAction) {
                InterfaceEngine.markUiDirty()
                ui.cancelActiveAction()
            }
            return@launch
        }

        InterfaceEngine.markUiDirty()
        if (action.onButtonClicked(actionPrimary, remove)) return@launch

        // onButtonClicked precedes replay handling in the native action bar. Keep that ordering
        // for ordinary actions after preserving UnitTypeInfo's earlier selection-only path.
        if (engine.replayEngine.isPlayingReplay || isAeroLiveObserver(engine)) return@launch
        val route = hudActionRoute(
            action.actionType, remove,
            queueEntryAvailable = when (action.actionType) {
                ActionType.none, ActionType.popupQueue -> hudActionHasQueueEntry(action, targets)
                else -> false
            },
            activeActionMatches = ui.activeSpecialAction == action
        )
        if (route == HudActionRoute.CancelActiveAction) {
            ui.cancelActiveAction()
            return@launch
        }
        // Cancellation mirrors the placement fan-out: every selected owner spends its own quota in
        // the waiting queue first (upgrades release one waiting turret each, production spends the
        // modifier batch per factory), and whatever is still owed on the native build queue is
        // issued as removeFromQueue commands. Nothing owed means the click is fully served here.
        var removeQuota: Int? = null
        if (route == HudActionRoute.RemoveQueueAction) {
            val cancelBatch = hudQueueBatch(
                action.canQueueMultiple(), ui.isShiftKeyDown(engine), ui.isCtrlKeyDown(engine)
            )
            val cancellation = OverflowProductionQueue.cancelWaiting(engine, action, targets, cancelBatch)
            if (cancellation.nativeCommands > 0) {
                removeQuota = cancellation.nativeCommands
            } else if (cancellation.removed > 0) {
                playQueueFeedback(engine, action, remove = true)
                return@launch
            }
        }
        if (route == HudActionRoute.QueueAction &&
            OverflowProductionQueue.enqueue(engine, action, targets)
        ) {
            playQueueFeedback(engine, action, remove = false)
            return@launch
        }

        // Native placement remains selectable without funds; the engine validates payment when
        // actually issuing a build. Keep queue/target actions subject to their availability.
        val available = remove || hudActionAvailable(action) { ui.isSpecialActionAvailable(action, false) }
        if (!available && action.actionType != ActionType.placeBuilding) {
            if (route == HudActionRoute.QueueAction) engine.sound.playInterfaceSound(SoundEngine.interfaceError, 0.8f)
            return@launch
        }

        when (route) {
            HudActionRoute.QueueAction, HudActionRoute.RemoveQueueAction, HudActionRoute.RemoveTargetedOrder -> {
                if (route != HudActionRoute.RemoveTargetedOrder) {
                    TargetedSalvo.arm(null)
                    ui.activeSpecialAction = null
                    playQueueFeedback(engine, action, remove = route == HudActionRoute.RemoveQueueAction)
                }
                // The native action bar raises this hint from its own click handling, which the Aero
                // action bar replaces; without this the player queues into a full cap in silence.
                if (route == HudActionRoute.QueueAction && action.canQueueMultiple()) {
                    val team = engine.playerTeam
                    if (team != null && team.unitsMax <= team.unitCapCount) {
                        ui.showImportantScreenMessage(ui.battleInterface.unitCapReachedText)
                    }
                }
                val commandPlan = hudQueueCommandPlan(
                    action.isUnitSpecificAction,
                    remove = route != HudActionRoute.QueueAction
                )
                val batch = when {
                    route == HudActionRoute.RemoveTargetedOrder -> 1
                    // Removal reuses whatever the waiting queue left of its cancellation quota.
                    removeQuota != null -> removeQuota
                    else -> hudQueueBatch(
                        action.canQueueMultiple(), ui.isShiftKeyDown(engine), ui.isCtrlKeyDown(engine)
                    )
                }
                val commands = List(batch) {
                    val command = ui.playerCommandQueued
                    command.removeFromQueue = commandPlan.removeFromQueue
                    if (commandPlan.useUnitSpecificAction) {
                        (ui as NativeCommandsAccess).rwppAddActionUnit(command, action, commandPlan.removeFromQueue)
                    } else {
                        (ui as NativeCommandsAccess).rwppAddActionUnits(command, action)
                    }
                    command.setActionId(action.actionId)
                    if (commandPlan.queueExtraActionOrder) ui.queueExtraActionOrder(action, null, null, command)
                    command
                }
                if (route != HudActionRoute.RemoveTargetedOrder &&
                    hudActionOwnsQueueUnitAction(action, targets)
                ) RwppCommandOperation.Production.track(commands)
            }

            HudActionRoute.PerformDirectAction -> {
                if (action === HoldFireAction) {
                    if (!remove) HoldFireAction.toggle(engine, targets)
                } else action.performDirectAction(actionPrimary)
            }
            HudActionRoute.ActivateAction, HudActionRoute.PlaceBuilding -> {
                if (route == HudActionRoute.PlaceBuilding) {
                    engine.sound.playInterfaceSound(if (available) SoundEngine.click else SoundEngine.interfaceError, 0.8f)
                }
                TargetedSalvo.arm(action.takeIf { salvo })
                ui.specialActionSourceUnit = if (route == HudActionRoute.PlaceBuilding) actionPrimary else null
                if (action.actionType == ActionType.patrol) ui.patrolWaypointCount = 0
                if (route == HudActionRoute.PlaceBuilding && ui.activeSpecialAction == null) ui.queuePlacementMode =
                    false
                ui.activeSpecialAction = action
                if (route == HudActionRoute.PlaceBuilding) {
                    if (GameEngine.isDesktopPlatform) CommandHover.clear()
                    ui.placementTapTimer = 0f
                    ui.lastPlacementTapX = -99f
                    ui.lastPlacementTapY = -99f
                    if (!ui.placingBuilding) {
                        ui.placingPointerX = engine.viewCenterWorldX * engine.zoomScale
                        ui.placingPointerY = engine.viewCenterWorldY * engine.zoomScale
                    }
                    ui.placingBuilding = true
                }
            }

            HudActionRoute.Ignore -> kotlin.Unit
        }
    }
}

internal fun usesNativeActionFeedback(type: ActionType): Boolean =
    type == ActionType.placeBuilding || type == ActionType.none || type == ActionType.popupQueue

private fun playQueueFeedback(engine: GameEngine, action: SpecialAction, remove: Boolean) {
    if (action.canQueueMultiple()) {
        engine.sound.playInterfaceSound(if (remove) SoundEngine.clickRemove else SoundEngine.clickAdd, 0.5f)
    } else {
        engine.sound.playInterfaceSound(SoundEngine.click, 0.8f)
    }
}

/** Resolves secondary-button routing before the native command queue is touched. */
internal enum class HudActionRoute {
    QueueAction,
    RemoveQueueAction,
    RemoveTargetedOrder,
    ActivateAction,
    PlaceBuilding,
    CancelActiveAction,
    PerformDirectAction,
    Ignore
}

internal fun hudActionRoute(
    actionType: ActionType,
    remove: Boolean,
    queueEntryAvailable: Boolean,
    activeActionMatches: Boolean
): HudActionRoute {
    if (actionType == ActionType.infoOnly) return HudActionRoute.Ignore
    if (actionType == ActionType.directToAction) return HudActionRoute.PerformDirectAction

    if (!remove) return when (actionType) {
        ActionType.none, ActionType.popupQueue -> HudActionRoute.QueueAction
        ActionType.placeBuilding -> HudActionRoute.PlaceBuilding
        else -> HudActionRoute.ActivateAction
    }

    return when (actionType) {
        ActionType.none, ActionType.popupQueue ->
            if (queueEntryAvailable) HudActionRoute.RemoveQueueAction else HudActionRoute.Ignore

        ActionType.targetGround -> HudActionRoute.RemoveTargetedOrder
        else -> if (activeActionMatches) HudActionRoute.CancelActiveAction else HudActionRoute.Ignore
    }
}

internal data class HudQueueCommandPlan(
    val removeFromQueue: Boolean,
    val useUnitSpecificAction: Boolean,
    val queueExtraActionOrder: Boolean
)

internal fun hudQueueCommandPlan(unitSpecificAction: Boolean, remove: Boolean) =
    HudQueueCommandPlan(
        removeFromQueue = remove, useUnitSpecificAction = unitSpecificAction,
        queueExtraActionOrder = !remove
    )

internal fun hudActionAvailable(action: SpecialAction, nativeAvailability: () -> Boolean): Boolean =
    action.isAvailableForSelection || nativeAvailability()

/**
 * Resolves the owning unit for [action] across a mixed selection. In mixed-tier selections
 * (such as T1 and T2 turrets selected together), `targets.firstOrNull()` may belong to a different
 * unit type that does not own the action being cancelled or executed.
 */
internal fun hudActionPrimaryOwner(
    action: SpecialAction,
    targets: List<OrderableUnit>,
    remove: Boolean,
): OrderableUnit? {
    if (action is IndirectedAction) return action.targetUnit
    val id = action.storedActionId
    var firstOwner: OrderableUnit? = null
    for (unit in targets) {
        val owned = runCatching { unit.getSpecialAction(id) }.getOrNull() ?: continue
        if (firstOwner == null) firstOwner = unit
        if (remove && runCatching { owned.getCountForUnit(unit, true) }.getOrDefault(0) > 0) {
            return unit
        }
    }
    return firstOwner ?: targets.firstOrNull()
}

/**
 * Checks whether any selected controllable owner resolves a queueable count for [action].
 * Checking only the first selected unit prevented cancelling upgrades owned by other unit types
 * in a mixed-level selection.
 */
internal fun hudActionHasQueueEntry(
    action: SpecialAction,
    targets: List<Unit>,
): Boolean {
    if (action is IndirectedAction) {
        val target = action.targetUnit
        return runCatching { action.getCountForUnit(target, false) }.getOrDefault(-1) >= 0
    }
    val id = action.storedActionId
    for (unit in targets) {
        if (unit !is OrderableUnit) continue
        val owned = runCatching { unit.getSpecialAction(id) }.getOrNull() ?: continue
        if (runCatching { owned.getCountForUnit(unit, false) }.getOrDefault(-1) >= 0) return true
    }
    return false
}

internal fun hudActionOwnsQueueUnitAction(
    action: SpecialAction,
    targets: List<OrderableUnit>,
): Boolean {
    if (action is IndirectedAction) return action.wrappedAction is QueueUnitAction
    val id = action.storedActionId
    return targets.any { unit ->
        runCatching { unit.getSpecialAction(id) }.getOrNull() is QueueUnitAction
    }
}

/**
 * Native permission for one action is canControlSpecialActionUnits: the action is available to
 * the whole selection, the unit resolves it by id, or it is an indirected action whose target
 * unit the player controls. Attachment slots on modular units wrap another unit's actions, so
 * membership in `unit.specialActions` is not the criterion; those buttons route through the
 * wrapped action and its owning unit.
 */
internal fun hudActionUnlocked(action: SpecialAction, unit: OrderableUnit): Boolean {
    val owner: OrderableUnit = (action as? IndirectedAction)?.targetUnit ?: unit
    val selectionWide = action.isAvailableForSelection
    val owned = if (selectionWide || action is IndirectedAction) action else {
        // A unit without an initialized action list can still resolve the passed native action.
        runCatching { owner.getSpecialAction(action.storedActionId) }.getOrElse { action } ?: return false
    }
    val resolvable = selectionWide ||
            runCatching { owned.isAvailableForUnit(owner) }.getOrDefault(false)
    return resolvable &&
            runCatching { !owned.isNoCostForUnit(owner) }.getOrDefault(false) &&
            runCatching { StatusEffectSpecialActionBlock.a(owner, owned.storedActionId) <= 0 }
                .getOrDefault(false) &&
            !BattleInterface.isSpecialActionDemoBlocked(owned)
}

/**
 * Native resolves permission per selected unit and accepts the action when any controllable unit
 * owns it. Reading only the primary unit hides an upgrade that another selected unit can perform,
 * which is exactly the mixed-level selection case.
 */
internal fun hudActionUnlockedForSelection(action: SpecialAction, units: List<Unit>): Boolean {
    if (action.actionType == ActionType.infoOnly) return true
    val ui = GameEngine.getInstance().interfaceEngine
    if (action is IndirectedAction) {
        return ui.canPlayerControlUnit(action.targetUnit) && hudActionUnlocked(action, action.targetUnit)
    }
    for (unit in units) {
        if (unit !is OrderableUnit) continue
        // A modded or half-initialised unit can throw while resolving its native action list; one
        // broken owner must not disable the button for the rest of the selection.
        val controllable = runCatching { ui.canPlayerControlUnit(unit) }.getOrDefault(false)
        if (!controllable) continue
        if (runCatching { hudActionUnlocked(action, unit) }.getOrDefault(false)) return true
    }
    return false
}

/**
 * Same predicate as BattleInterface.isSpecialActionUsableBySelection: the action is affordable for
 * at least one selected owner. Native paints the button surface from it, so mixing it up with the
 * blinking hint paints every unaffordable action with the red unavailable fill.
 */
internal fun hudActionAffordableForSelection(action: SpecialAction, units: List<Unit>): Boolean {
    if (action.isAvailableForSelection) return true
    if (action is IndirectedAction &&
        runCatching { action.canAffordForUnit(action.targetUnit, true) }.getOrDefault(false)
    ) return true
    val id = action.storedActionId
    for (unit in units) {
        if (unit !is OrderableUnit) continue
        val owned = runCatching { unit.getSpecialAction(id) }.getOrNull() ?: continue
        if (runCatching { owned.canAffordForUnit(unit, true) }.getOrDefault(false)) return true
    }
    return false
}

internal fun unitHealthRatio(current: Float, maximum: Float): Float =
    if (maximum > 0f && maximum.isFinite() && current.isFinite()) (current / maximum).coerceIn(0f, 1f) else 0f

/** Orders every controllable unit accepts; they survive a mixed-type selection. */
internal fun commonActionType(actionType: ActionType): Boolean {
    return when (actionType) {
        ActionType.patrol, ActionType.guardUnit, ActionType.attackMove, ActionType.setRally -> true
        else -> false
    }
}
