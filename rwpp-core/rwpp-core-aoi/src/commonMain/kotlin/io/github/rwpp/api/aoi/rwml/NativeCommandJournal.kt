/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNNECESSARY_SAFE_CALL")

package io.github.rwpp.api.aoi.rwml

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.network.InputNetStream
import com.corrodinggames.rts.gameFramework.network.OutputNetStream
import io.github.rwpp.api.aoi.accessor.CommandScopeAccess
import io.github.rwpp.api.aoi.core.*
import io.github.rwpp.api.game.impl.ReverseMoveProtocol
import java.util.IdentityHashMap

/** Records commands at native dispatch, including AI commands, rather than at network admission. */
object NativeCommandJournal {
    private val tagged = IdentityHashMap<CommandControllerCommand, GroupCommand>()
    private val commands = ArrayList<GroupCommand>()
    private var sequence = 0L
    private var active = false

    fun tag(original: CommandControllerCommand, value: ValidatedCommand) {
        tagged[original] = GroupCommand(
            value.playerId, value.sequence, value.team, value.entityIds, value.kind, value.x, value.y,
            value.targetId, value.actionId, value.queued, value.cancel, value.attackMode,
            value.finishNonBuild, value.cancelDuplicate,
        )
    }
    fun beginFrame(enabled: Boolean) {
        active = enabled
        commands.clear()
    }

    @JvmStatic fun record(original: CommandControllerCommand) {
        if (!active || original.hasSystemAction) return
        original.resolvePendingUnitIds()
        val access = original as CommandScopeAccess
        val selected = (access.veilUnits() as List<*>).filterIsInstance<OrderableUnit>()
            .filter { it.id > 0 && !it.removed && !it.dead }
        if (selected.isEmpty()) return
        val team = original.team?.teamId?.takeIf { it >= 0 } ?: return
        val waypoint = original.waypoint
        val point = access.veilFactoryRallyPoint()
        val targetGroundAction = SpecialAction.isRealActionId(original.actionId) &&
            original.targetPoint != null && selected.any { unit ->
                unit.specialActions.filterIsInstance<SpecialAction>().any {
                    it.actionIdString == original.actionId.id && it.actionType == ActionType.targetGround
                }
            }
        val type = when {
            original.attackMode != null -> CommandKind.ATTACK_MODE

            point != null -> CommandKind.RALLY

            targetGroundAction -> CommandKind.ACTION_POINT

            SpecialAction.isRealActionId(original.actionId) -> CommandKind.ACTION

            waypoint == null -> CommandKind.STOP

            else -> when (waypoint.type) {
                WaypointType.move -> if (ReverseMoveProtocol.isReverseMoveWaypoint(waypoint)) {
                    CommandKind.REVERSE_MOVE
                } else {
                    CommandKind.MOVE
                }
                WaypointType.attackMove -> CommandKind.ATTACK_MOVE
                WaypointType.attack -> CommandKind.ATTACK
                WaypointType.patrol -> CommandKind.PATROL
                WaypointType.repair -> CommandKind.REPAIR
                WaypointType.reclaim -> CommandKind.RECLAIM
                WaypointType.guard -> CommandKind.GUARD
                WaypointType.loadInto -> CommandKind.LOAD
                WaypointType.unloadAt -> CommandKind.UNLOAD
                WaypointType.build -> CommandKind.BUILD
                else -> CommandKind.STOP // The bounded native body retains other stock waypoint flags.
            }
        }
        val action = when (type) {
            CommandKind.BUILD -> selected.first().specialActions.filterIsInstance<SpecialAction>().firstOrNull {
                it.guiBuildUnitType === waypoint?.unitType && it.techLevel == waypoint?.buildTechLevel
            }?.actionIdString

            CommandKind.ACTION, CommandKind.ACTION_POINT -> original.actionId?.id

            else -> null
        }
        val normalized = tagged.remove(original) ?: GroupCommand(
            -1, sequence++, team, selected.map { it.id }, type,
            point?.x ?: original.targetPoint?.x ?: waypoint?.targetX ?: 0f,
            point?.y ?: original.targetPoint?.y ?: waypoint?.targetY ?: 0f,
            waypoint?.targetUnit?.id?.takeIf { it > 0 } ?: original.targetUnit?.id?.takeIf { it > 0 },
            action, original.queueOrder, original.removeFromQueue, original.attackMode?.ordinal,
            original.finishNonBuildWaypoints, original.cancelDuplicateWaypoint,
        )
        // Native command payloads travel only authority -> admitted observers. The client resolves
        // references inside its admitted world and discards asynchronous cached-path optimisation.
        val allowed = normalized.unitIds.toSet() + listOfNotNull(normalized.targetId)
        val out = object : OutputNetStream(96) {
            override fun writeGameObject(value: com.corrodinggames.rts.gameFramework.GameObject?) {
                super.writeGameObject(value?.takeIf { it.id in allowed })
            }
        }
        original.write(out)
        val bytes = out.toByteArray()
        require(bytes.size <= 64 * 1024)
        commands.add(normalized.copy(nativeBytes = bytes))
    }
    fun drain(): List<GroupCommand> = commands.toList().also {
        active = false
        commands.clear()
    }
    fun project(command: GroupCommand, admitted: Set<Long>): GroupCommand? {
        val selected = command.unitIds.filter(admitted::contains)
        if (selected.isEmpty() || (command.targetId != null && command.targetId !in admitted)) return null
        if (selected.size == command.unitIds.size) return command
        val bytes = command.nativeBytes ?: return command.copy(unitIds = selected)
        val engine = com.corrodinggames.rts.gameFramework.GameEngine.getInstance()
        val original = engine.commandController.createCommand()
        original.read(
            InputNetStream(bytes).apply {
                setVersion(96)
                setProtocolVersion(176)
            },
        )
        original.resolvePendingUnitIds()
        val access = original as CommandScopeAccess

        @Suppress("UNCHECKED_CAST")
        val nativeUnits = access.veilUnits() as MutableList<OrderableUnit>
        nativeUnits.removeAll { it.id !in admitted }
        @Suppress("UNCHECKED_CAST")
        (access.veilCachedPaths() as MutableList<Any>).clear()
        val allowed = selected.toSet() + listOfNotNull(command.targetId)
        val out = object : OutputNetStream(96) {
            override fun writeGameObject(value: com.corrodinggames.rts.gameFramework.GameObject?) {
                super.writeGameObject(value?.takeIf { it.id in allowed })
            }
        }
        original.write(out)
        return command.copy(unitIds = selected, nativeBytes = out.toByteArray())
    }
    fun clear() {
        active = false
        commands.clear()
        tagged.clear()
        sequence = 0
    }
}

