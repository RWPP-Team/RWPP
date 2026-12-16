/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.rwml

import android.graphics.PointF
import com.corrodinggames.rts.game.units.AttackMode
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.game.units.air.AmphibiousJet
import com.corrodinggames.rts.game.units.water.SubmarineUnit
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
    ) {
        command.queueOrder = queued
        command.removeFromQueue = cancel
        command.finishNonBuildWaypoints = finishNonBuild
        command.cancelDuplicateWaypoint = cancelDuplicate
        when (kind) {
            CommandKind.MOVE -> command.setMoveWaypoint(x, y)

            CommandKind.REVERSE_MOVE -> ReverseMoveProtocol.setReverseMoveWaypoint(command, x, y)

            CommandKind.ATTACK -> command.setAttackUnitWaypoint(requireNotNull(target))

            CommandKind.STOP -> command.setClearWaypointsFirst()

            CommandKind.ATTACK_MOVE -> command.setAttackMoveWaypoint(x, y)

            CommandKind.REPAIR -> command.setRepairWaypoint(requireNotNull(target))

            CommandKind.RECLAIM -> command.setReclaimWaypoint(requireNotNull(target))

            CommandKind.GUARD -> command.setGuardWaypoint(requireNotNull(target))

            CommandKind.PATROL -> command.setPatrolWaypoint(x, y)

            CommandKind.RALLY -> command.setFactoryRallyPoint(PointF(x, y))

            CommandKind.ATTACK_MODE -> command.setAttackMode(AttackMode.entries[requireNotNull(attackMode)])

            CommandKind.LOAD -> command.setLoadWaypoint(requireNotNull(target))

            CommandKind.UNLOAD -> command.setUnloadWaypoint(requireNotNull(target))

            CommandKind.BUILD, CommandKind.ACTION, CommandKind.ACTION_POINT -> {
                val action = requireNotNull(
                    units.first().specialActions.filterIsInstance<SpecialAction>()
                        .firstOrNull {
                            it.actionIdString == actionId && when (kind) {
                                CommandKind.BUILD -> it.actionType == ActionType.placeBuilding

                                CommandKind.ACTION ->
                                    it.actionType == ActionType.popupQueue ||
                                        it is com.corrodinggames.rts.game.units.actions.QueueUnitAction ||
                                        it.actionType == ActionType.directToAction || isDiveModeAction(it)

                                CommandKind.ACTION_POINT -> it.actionType == ActionType.targetGround
                            }
                        },
                )
                when (kind) {
                    CommandKind.BUILD -> command.setBuildWaypoint(x, y, action.guiBuildUnitType, action.techLevel)
                    CommandKind.ACTION -> command.setActionId(action.actionId)
                    CommandKind.ACTION_POINT -> command.setActionIdAndTarget(action.actionId, PointF(x, y), null)
                }
            }
        }
    }
}

/** These stock buttons use ActionType.none but execute as native unit commands. */
internal fun isDiveModeAction(action: SpecialAction): Boolean =
    action === AmphibiousJet.diveAction || action === AmphibiousJet.surfaceAction ||
        action === SubmarineUnit.diveAction || action === SubmarineUnit.surfaceAction
