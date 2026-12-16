/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.rwml.isDiveModeAction

import android.graphics.PointF
import com.corrodinggames.rts.game.units.AttackMode
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import io.github.rwpp.api.aoi.core.CommandKind
import io.github.rwpp.api.game.impl.ReverseMoveProtocol

/** Both authority and prediction reconstruct stock commands from validated, bounded fields. */
object NativeOrders {
    fun configure(
        command: CommandControllerCommand,
        kind: CommandKind,
        x: Float,
        y: Float,
        target: Unit?,
        actionId: String?,
        units: List<OrderableUnit>,
        queued: Boolean,
        cancel: Boolean,
        attackMode: Int?,
        finishNonBuild: Boolean = false,
        cancelDuplicate: Boolean = false,
    ): Boolean {
        val actor = command.team ?: return false
        if (units.any { !NativeTeamControl.mayControl(actor, it.team) }) return false
        val needsTarget = kind in TARGET_KINDS
        if ((target != null) != needsTarget) return false
        val resolvedTarget = if (needsTarget) {
            target?.takeIf { !it.dead && !it.removed && it.team != null } ?: return false
        } else {
            null
        }

        val needsAttackMode = kind == CommandKind.ATTACK_MODE
        if ((attackMode != null) != needsAttackMode) return false
        val resolvedAttackMode = if (needsAttackMode) {
            val index = attackMode?.takeIf { it in AttackMode.entries.indices } ?: return false
            AttackMode.entries.getOrNull(index) ?: return false
        } else {
            null
        }

        val needsAction = kind in ACTION_KINDS
        if ((actionId != null) != needsAction) return false
        val action = if (needsAction) {
            if (units.isEmpty()) return false
            val id = actionId?.takeIf(String::isNotBlank) ?: return false
            units.asSequence()
                .flatMap { unit -> unit.specialActions.filterIsInstance<SpecialAction>().asSequence() }
                .firstOrNull { candidate ->
                    candidate.actionIdString == id && when (kind) {
                        CommandKind.BUILD ->
                            candidate.actionType == ActionType.placeBuilding &&
                                candidate.guiBuildUnitType != null && candidate.techLevel in 1..3

                        CommandKind.ACTION -> candidate.actionType in ACTION_TYPES || (!cancel && isDiveModeAction(candidate))

                        CommandKind.ACTION_POINT -> candidate.actionType == ActionType.targetGround

                        else -> false
                    }
                } ?: return false
        } else {
            null
        }

        command.queueOrder = queued
        command.removeFromQueue = cancel
        command.finishNonBuildWaypoints = finishNonBuild
        command.cancelDuplicateWaypoint = cancelDuplicate
        when (kind) {
            CommandKind.MOVE -> command.setMoveWaypoint(x, y)

            CommandKind.REVERSE_MOVE -> ReverseMoveProtocol.setReverseMoveWaypoint(command, x, y)

            CommandKind.ATTACK -> command.setAttackUnitWaypoint(resolvedTarget ?: return false)

            CommandKind.STOP -> command.setClearWaypointsFirst()

            CommandKind.ATTACK_MOVE -> command.setAttackMoveWaypoint(x, y)

            CommandKind.REPAIR -> command.setRepairWaypoint(resolvedTarget ?: return false)

            CommandKind.RECLAIM -> command.setReclaimWaypoint(resolvedTarget ?: return false)

            CommandKind.GUARD -> command.setGuardWaypoint(resolvedTarget ?: return false)

            CommandKind.PATROL -> command.setPatrolWaypoint(x, y)

            CommandKind.RALLY -> command.setFactoryRallyPoint(PointF(x, y))

            CommandKind.ATTACK_MODE -> command.setAttackMode(resolvedAttackMode ?: return false)

            CommandKind.LOAD -> command.setLoadWaypoint(resolvedTarget ?: return false)

            CommandKind.UNLOAD -> command.setUnloadWaypoint(resolvedTarget ?: return false)

            CommandKind.BUILD, CommandKind.ACTION -> {
                val resolvedAction = action ?: return false
                if (kind == CommandKind.BUILD) {
                    command.setBuildWaypoint(
                        x,
                        y,
                        resolvedAction.guiBuildUnitType ?: return false,
                        resolvedAction.techLevel,
                    )
                } else {
                    command.setActionId(resolvedAction.actionId)
                }
            }

            CommandKind.ACTION_POINT -> {
                val resolvedAction = action ?: return false
                if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return false
                command.setActionIdAndTarget(resolvedAction.actionId, PointF(x, y), null)
            }
        }
        return true
    }

    private val TARGET_KINDS = setOf(
        CommandKind.ATTACK,
        CommandKind.REPAIR,
        CommandKind.RECLAIM,
        CommandKind.GUARD,
        CommandKind.LOAD,
        CommandKind.UNLOAD,
    )
    private val ACTION_KINDS = setOf(CommandKind.BUILD, CommandKind.ACTION, CommandKind.ACTION_POINT)
    private val ACTION_TYPES = setOf(ActionType.popupQueue, ActionType.directToAction)
}
