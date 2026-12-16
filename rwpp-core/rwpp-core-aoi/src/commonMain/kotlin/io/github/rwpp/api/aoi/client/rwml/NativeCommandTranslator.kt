/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.rwml.StockTypes
import io.github.rwpp.api.aoi.rwml.isDiveModeAction

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.game.units.actions.QueueUnitAction
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import io.github.rwpp.api.aoi.accessor.CommandScopeAccess
import io.github.rwpp.api.aoi.api.i18n.AoiText
import io.github.rwpp.api.aoi.client.network.ClientSnapshot
import io.github.rwpp.api.aoi.client.network.CommandIntent
import io.github.rwpp.api.aoi.core.ActionKind
import io.github.rwpp.api.aoi.core.CommandKind
import io.github.rwpp.api.game.impl.ReverseMoveProtocol
import io.github.rwpp.api.game.impl.RwppCommandOperation
import io.github.rwpp.api.game.impl.rwppOperation
import java.util.Collections
import java.util.IdentityHashMap

data class CommandDrainResult(val inspected: Int, val admitted: Int, val rejected: Int, val lastRejection: String?)

/** Converts completed GUI orders to validated intents before local prediction and host execution. */
class NativeCommandTranslator(private val maxCommandsPerFrame: Int = 128) {
    init {
        require(maxCommandsPerFrame in 1..4096)
    }

    /** The three native queues are emptied before any validation or network admission can fail. */
    internal fun drain(
        engine: RWGameEngine,
        projection: NativeProjection,
        snapshot: ClientSnapshot?,
        invalid: (CommandControllerCommand) -> Unit = {},
        submit: (RwppCommandOperation?, List<Pair<CommandControllerCommand, CommandIntent>>) -> Boolean,
    ): CommandDrainResult {
        val controller = engine.commandController
        val commands = ArrayList<Any?>()
        val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        var overflow = 0
        val queues = listOf(
            controller.localPendingCommands,
            controller.networkPendingCommands,
            controller.issuedCommands,
        )
        for (queue in queues) {
            for (command in queue) {
                if (command != null && seen.add(command)) {
                    if (commands.size < maxCommandsPerFrame) commands.add(command) else {
                        if (command is CommandControllerCommand) invalid(command)
                        overflow++
                    }
                }
            }
            queue.clear()
        }
        var admitted = 0
        var rejected = overflow
        var reason: String? = if (overflow > 0) AoiText.text("veil.nativecommandtranslator.cf54641b") else null
        val team = engine.playerTeam?.teamId
        var index = 0
        while (index < commands.size) {
            val operation = (commands[index] as? CommandControllerCommand)?.rwppOperation()
            var end = index + 1
            if (operation != null) {
                while (end < commands.size && (commands[end] as? CommandControllerCommand)?.rwppOperation() === operation) {
                    end++
                }
            }
            val batch = commands.subList(index, end)
            val translated = ArrayList<Pair<CommandControllerCommand, CommandIntent>>(batch.size)
            if (operation == null || operation.size == batch.size) {
                for (raw in batch) {
                    val result = when {
                        raw !is CommandControllerCommand ->
                            Translation.Rejected(AoiText.text("veil.nativecommandtranslator.de34d77a"))
                        snapshot == null || team == null ->
                            Translation.Rejected(AoiText.text("veil.nativecommandtranslator.fefa6b6b"))
                        else -> translate(raw, engine, projection, snapshot, team)
                    }
                    when (result) {
                        is Translation.Rejected -> reason = result.reason
                        is Translation.Accepted -> translated.add((raw as CommandControllerCommand) to result.intent)
                    }
                }
            }
            if (translated.size == batch.size && submit(operation?.kind, translated)) {
                admitted += batch.size
            } else {
                for (raw in batch) if (raw is CommandControllerCommand) invalid(raw)
                rejected += batch.size
                if (reason == null) reason = AoiText.text("veil.nativecommandtranslator.98635961")
            }
            index = end
        }
        return CommandDrainResult(commands.size + overflow, admitted, rejected, reason)
    }

    internal sealed interface Translation {
        data class Accepted(val intent: CommandIntent) : Translation
        data class Rejected(val reason: String) : Translation
    }

    internal fun translate(
        command: CommandControllerCommand,
        engine: RWGameEngine,
        projection: NativeProjection,
        snapshot: ClientSnapshot,
        localTeam: Int,
    ): Translation {
        fun reject(reason: String) = Translation.Rejected(reason)
        if (command.team?.teamId != localTeam || (command.player != null && command.player.teamId != localTeam)) {
            return reject(AoiText.text("veil.nativecommandtranslator.174277f8"))
        }
        if (command.isReplayCommand || command.hasSystemAction || command.systemActionId != 0 ||
            command.changeStepRate != 0f || command.PENDING_systemCommandFloat != 0f
        ) {
            return reject(AoiText.text("veil.nativecommandtranslator.b76feb7f"))
        }
        // The original GUI sets this flag even for an ordinary, nonqueued right-click Move.
        // issueCommand only acts on it inside the queueOrder branch, so it has no Move semantics here.
        val access = command as CommandScopeAccess
        val units = access.veilUnits() as List<*>
        val pendingIds = access.veilUnitIdsPending() as List<*>
        if (pendingIds.isNotEmpty()) {
            return reject(AoiText.text("veil.nativecommandtranslator.68692056"))
        }
        // Cached paths are a native optimisation, never authority. Reconstruct them independently.
        if (units.size !in 1..256) return reject(AoiText.text("veil.nativecommandtranslator.1b51a99e"))
        val selected = ArrayList<OrderableUnit>(units.size)
        val handles = ArrayList<Int>(units.size)
        val uniqueHandles = HashSet<Int>(units.size)
        for (value in units) {
            val unit = value as? OrderableUnit ?: return reject(AoiText.text("veil.nativecommandtranslator.72bd5f2c"))
            val handle = projection.handle(unit) ?: return reject(AoiText.text("veil.nativecommandtranslator.1d54f894"))
            val replica =
                snapshot.entities[handle] ?: return reject(AoiText.text("veil.nativecommandtranslator.1d54f894"))
            if (!NativeTeamControl.mayControl(engine, localTeam, replica.ownerTeam) ||
                unit.team?.teamId != replica.ownerTeam || unit.dead || unit.removed
            ) {
                return reject(AoiText.text("veil.nativecommandtranslator.538005c3"))
            }
            if (!uniqueHandles.add(handle)) return reject(AoiText.text("veil.nativecommandtranslator.e9ffb935"))
            selected.add(unit)
            handles.add(handle)
        }
        val waypoint = command.waypoint
        val hasAction = SpecialAction.isRealActionId(command.actionId)
        if (command.attackMode != null) {
            if (waypoint != null || hasAction || command.attackMode.ordinal !in 0..5) {
                return reject(AoiText.text("veil.nativecommandtranslator.3b1497b4"))
            }
            return Translation.Accepted(
                CommandIntent(CommandKind.ATTACK_MODE, handles, attackMode = command.attackMode.ordinal),
            )
        }
        val rally = (command as CommandScopeAccess).veilFactoryRallyPoint()
        if (rally != null) {
            val rallyX = rally.x
            val rallyY = rally.y
            if (waypoint != null || hasAction || !coordinates(rallyX, rallyY) ||
                selected.any {
                    it !is com.corrodinggames.rts.game.units.buildings.Factory
                }
            ) {
                return reject(AoiText.text("veil.nativecommandtranslator.39d7a2ec"))
            }
            return Translation.Accepted(CommandIntent(CommandKind.RALLY, handles, rallyX, rallyY))
        }
        if (command.removeFromQueue && (!hasAction || waypoint != null)) {
            return reject(AoiText.text("veil.nativecommandtranslator.9dbc90ca"))
        }
        val pointTarget = command.targetPoint
        if (command.targetUnit != null || (pointTarget != null && (!hasAction || waypoint != null))) {
            return reject(AoiText.text("veil.nativecommandtranslator.6c814585"))
        }
        if (waypoint != null) {
            if (hasAction ||
                command.clearWaypointsFirst
            ) {
                return reject(AoiText.text("veil.nativecommandtranslator.96f02584"))
            }
            if (waypoint.formationFaceEnemy || waypoint.automatic || waypoint.addedByAction ||
                waypoint.repairReclaimRangePadding != -1f || waypoint.maxWaypointDuration != -1f ||
                waypoint.group != null
            ) {
                return reject(AoiText.text("veil.nativecommandtranslator.19473bf1"))
            }
            return when (waypoint.type) {
                WaypointType.move, WaypointType.attackMove, WaypointType.patrol -> {
                    if (waypoint.targetUnit != null || !coordinates(waypoint.targetX, waypoint.targetY) ||
                        ReverseMoveProtocol.hasUnknownMoveActionId(waypoint)
                    ) {
                        reject(AoiText.text("veil.nativecommandtranslator.58de413d"))
                    } else {
                        Translation.Accepted(
                            CommandIntent(
                                when (waypoint.type) {
                                    WaypointType.attackMove -> CommandKind.ATTACK_MOVE
                                    WaypointType.patrol -> CommandKind.PATROL
                                    else -> if (ReverseMoveProtocol.isReverseMoveWaypoint(waypoint)) {
                                        CommandKind.REVERSE_MOVE
                                    } else {
                                        CommandKind.MOVE
                                    }
                                },
                                handles,
                                waypoint.targetX,
                                waypoint.targetY,
                                queued = command.queueOrder,
                                finishNonBuild = command.finishNonBuildWaypoints,
                                cancelDuplicate = command.cancelDuplicateWaypoint,
                            ),
                        )
                    }
                }

                WaypointType.attack -> {
                    val target =
                        waypoint.targetUnit ?: return reject(AoiText.text("veil.nativecommandtranslator.9fd8773b"))
                    val targetHandle = projection.handle(target)
                        ?: return reject(AoiText.text("veil.nativecommandtranslator.9fd8773b"))
                    val replica = snapshot.entities[targetHandle]
                        ?: return reject(AoiText.text("veil.nativecommandtranslator.9fd8773b"))
                    if (target.dead || target.removed || replica.ownerTeam == localTeam) {
                        reject(AoiText.text("veil.nativecommandtranslator.440c733f"))
                    } else {
                        Translation.Accepted(
                            CommandIntent(
                                CommandKind.ATTACK,
                                handles,
                                targetHandle = targetHandle,
                                queued = command.queueOrder,
                            ),
                        )
                    }
                }

                WaypointType.repair,
                WaypointType.reclaim,
                WaypointType.guard,
                WaypointType.loadInto,
                WaypointType.unloadAt,
                -> {
                    val target =
                        waypoint.targetUnit ?: return reject(AoiText.text("veil.nativecommandtranslator.f4c643d4"))
                    val handle =
                        projection.handle(target)
                            ?: return reject(AoiText.text("veil.nativecommandtranslator.8b738265"))
                    if (target.dead || target.removed ||
                        handle !in snapshot.entities
                    ) {
                        return reject(AoiText.text("veil.nativecommandtranslator.bf2bd274"))
                    }
                    Translation.Accepted(
                        CommandIntent(
                            when (waypoint.type) {
                                WaypointType.repair -> CommandKind.REPAIR
                                WaypointType.reclaim -> CommandKind.RECLAIM
                                WaypointType.guard -> CommandKind.GUARD
                                WaypointType.loadInto -> CommandKind.LOAD
                                else -> CommandKind.UNLOAD
                            },
                            handles,
                            targetHandle = handle,
                            queued = command.queueOrder,
                        ),
                    )
                }

                WaypointType.build -> {
                    if (!StockTypes.supported(waypoint.unitType) || waypoint.buildTechLevel !in 1..3 ||
                        !coordinates(waypoint.targetX, waypoint.targetY)
                    ) {
                        return reject(AoiText.text("veil.nativecommandtranslator.c4890402"))
                    }
                    val candidates = selected.flatMap(::nativeActions).distinctBy {
                        it.actionIdString
                    }.filter { action ->
                        action.actionType == ActionType.placeBuilding &&
                            action.guiBuildUnitType === waypoint.unitType &&
                            action.techLevel == waypoint.buildTechLevel
                    }
                    val action = candidates.firstOrNull { candidate ->
                        selected.indices.any { index ->
                            allowed(snapshot, handles[index], candidate.actionIdString, ActionKind.BUILD) &&
                                nativeActions(selected[index]).any {
                                    it.actionIdString == candidate.actionIdString &&
                                        it.actionType == ActionType.placeBuilding &&
                                        it.guiBuildUnitType === waypoint.unitType &&
                                        it.techLevel == waypoint.buildTechLevel
                                }
                        }
                    } ?: return reject(AoiText.text("veil.nativecommandtranslator.42a06e2d"))
                    val builders = selected.indices.filter { index ->
                        allowed(snapshot, handles[index], action.actionIdString, ActionKind.BUILD) &&
                            nativeActions(selected[index]).any { it.actionIdString == action.actionIdString }
                    }.map { handles[it] }
                    Translation.Accepted(
                        CommandIntent(
                            CommandKind.BUILD,
                            builders,
                            waypoint.targetX,
                            waypoint.targetY,
                            actionId = action.actionIdString,
                            queued = command.queueOrder,
                            finishNonBuild = command.finishNonBuildWaypoints,
                            cancelDuplicate = command.cancelDuplicateWaypoint,
                        ),
                    )
                }

                else -> reject(AoiText.text("veil.nativecommandtranslator.5542e8a1"))
            }
        }
        if (command.clearWaypointsFirst) {
            if (hasAction) return reject(AoiText.text("veil.nativecommandtranslator.8b1bdd76"))
            return Translation.Accepted(CommandIntent(CommandKind.STOP, handles))
        }
        if (hasAction) {
            // Only compare already-existing native IDs. Never intern network/action strings.
            val id = command.actionId.id
            if (pointTarget != null) {
                if (command.removeFromQueue) {
                    return reject(AoiText.text("veil.nativecommandtranslator.6c814585"))
                }
                val intent = pointActionIntent(
                    selected,
                    handles,
                    snapshot,
                    id,
                    pointTarget.x,
                    pointTarget.y,
                    command.queueOrder,
                ) ?: return reject(AoiText.text("veil.nativecommandtranslator.75c9aeeb"))
                return Translation.Accepted(intent)
            }
            val eligible = selected.indices.filter { index ->
                if (!allowed(snapshot, handles[index], id, ActionKind.ACTION, command.removeFromQueue)) {
                    return@filter false
                }

                nativeActions(selected[index]).any { action ->
                    if (action.actionIdString != id) return@any false

                    val immediateAction = action.actionType == ActionType.popupQueue || action is QueueUnitAction ||
                        action.actionType == ActionType.directToAction ||
                        (!command.removeFromQueue && isDiveModeAction(action))
                    immediateAction && (action.unitType == null || StockTypes.supported(action.unitType))
                }
            }
            if (eligible.isEmpty()) {
                return reject(AoiText.text("veil.nativecommandtranslator.75c9aeeb"))
            }
            return Translation.Accepted(
                CommandIntent(
                    CommandKind.ACTION,
                    eligible.map {
                        handles[it]
                    },
                    actionId = id,
                    cancel = command.removeFromQueue,
                    cancelDuplicate = command.cancelDuplicateWaypoint,
                ),
            )
        }
        return reject(AoiText.text("veil.nativecommandtranslator.2e8eb2a2"))
    }

    private fun allowed(
        snapshot: ClientSnapshot,
        handle: Int,
        id: String,
        kind: ActionKind,
        cancel: Boolean = false,
    ): Boolean {
        val actions = snapshot.entities.getValue(handle).actions
        return actions.any { action ->
            action.id == id && action.kind == kind && (action.available || cancel)
        }
    }

    /** Applies the public-menu and native ActionType checks for an explicit map-point action. */
    internal fun pointActionIntent(
        selected: List<OrderableUnit>,
        handles: List<Int>,
        snapshot: ClientSnapshot,
        actionId: String,
        x: Float,
        y: Float,
        queued: Boolean,
    ): CommandIntent? {
        if (selected.isEmpty() || selected.size != handles.size || !coordinates(x, y)) return null
        val eligible = selected.indices.filter { index ->
            allowed(snapshot, handles[index], actionId, ActionKind.ACTION) &&
                nativeActions(selected[index]).any {
                    it.actionIdString == actionId && it.actionType == ActionType.targetGround
                }
        }
        if (eligible.isEmpty()) return null
        return CommandIntent(
            CommandKind.ACTION_POINT,
            eligible.map { handles[it] },
            x,
            y,
            actionId = actionId,
            queued = queued,
        )
    }

    private fun nativeActions(unit: OrderableUnit) = unit.specialActions.filterIsInstance<SpecialAction>()

    private fun coordinates(x: Float, y: Float) = x.isFinite() && y.isFinite() && x >= 0 && y >= 0
}
