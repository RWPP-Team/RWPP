/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import android.graphics.PointF
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.QueueUnitAction
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.game.units.buildings.Factory
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import com.corrodinggames.rts.gameFramework.network.Packet
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
import io.github.rwpp.api.aoi.core.ClientCommand
import io.github.rwpp.api.aoi.core.CommandKind
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.DisconnectEvent
import io.github.rwpp.api.event.events.RoomReturnedEvent
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.net.Net
import io.github.rwpp.api.net.impl.NativeCommandPayload
import java.util.WeakHashMap
import com.corrodinggames.rts.game.units.Unit as NativeUnit

/** Carries special operations in the ordered native gameplay stream of non-AOI RWPP rooms. */
object NativeRoomOperations {
    const val PACKET_TYPE = 21
    private val submitted = WeakHashMap<CommandControllerCommand, Boolean>()
    private val budgets = WeakHashMap<Team, RoomCommandBudget>()
    private val received = WeakHashMap<Connection, Long>()
    private val sequences = WeakHashMap<Connection, Long>()

    fun install(owner: EventOwner) {
        GlobalEventChannel.filter(RoomReturnedEvent::class).subscribeAlways(owner) { reset() }
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(owner) { reset() }
    }

    private fun reset() {
        submitted.clear()
        budgets.clear()
        received.clear()
        sequences.clear()
    }

    private fun active(network: NetworkEngine): Boolean =
        network.networked && network.gameStarted && !network.singlePlayerServer &&
            !ProtectedSessionBridge.current.nativeGuest && !ProtectedSessionBridge.current.nativeHost &&
            appKoin.get<Game>().gameRoom.rwppOptions.value.exclusive

    /** Called before the native client writes an issued order. Later entries are marked as sent. */
    fun sendIfTracked(first: CommandControllerCommand): Boolean {
        if (submitted.remove(first) != null) return true
        val operation = first.rwppOperation() ?: return false
        val engine = GameEngine.getInstance()
        val network = engine.networkEngine
        if (network.isServer || !active(network)) return false
        val peer = network.clientConnection ?: return false
        val commands = engine.commandController.issuedCommands.asSequence()
            .dropWhile { it !== first }
            .takeWhile { (it as? CommandControllerCommand)?.rwppOperation() === operation }
            .filterIsInstance<CommandControllerCommand>().toList()
        if (commands.size != operation.size || commands.any { it.isComplete }) return false
        val ids = LinkedHashMap<Long, Int>()
        val start = sequences[peer] ?: 0L
        val orders = commands.mapIndexed { index, command ->
            encodeOrder(command, start + index, ids) ?: return false
        }
        val operationPacket = RwppOperationPacket(operation.kind, orders, ids.keys.toList())
        if (!operationPacket.valid()) return false
        val payload = RwppOperationPacket.encode(operationPacket)
        val packet = try {
            NativeCommandPayload.pack(network, PACKET_TYPE, payload)
        } catch (_: IllegalArgumentException) {
            return false
        }
        network.sendPacketToServer(packet)
        sequences[peer] = start + orders.size
        for (command in commands) {
            command.applyQueuedActionBookkeeping()
            if (command !== first) submitted[command] = true
        }
        return true
    }

    private fun encodeOrder(command: CommandControllerCommand, sequence: Long, ids: MutableMap<Long, Int>): ClientCommand? {
        val aoi = ProtectedSessionBridge.current
        if (command.hasSystemAction ||
            command.clearWaypointsFirst || command.targetUnit != null || aoi.hasPendingUnitIds(command)
        ) return null
        fun index(id: Long) = ids.getOrPut(id) { ids.size + 1 }
        val units = aoi.commandUnits(command)
        if (units.size !in 1..256) return null
        val handles = units.map { index(it.id) }
        val waypoint = command.waypoint
        val point = command.targetPoint
        val action = command.actionId.id
        val rally = aoi.commandFactoryRallyPoint(command)
        val order = when (waypoint?.type) {
            WaypointType.move -> {
                if (ReverseMoveProtocol.hasUnknownMoveActionId(waypoint)) return null
                val kind = if (ReverseMoveProtocol.isReverseMoveWaypoint(waypoint)) {
                    CommandKind.REVERSE_MOVE
                } else {
                    CommandKind.MOVE
                }
                ClientCommand(sequence, 0, kind, handles, waypoint.targetX, waypoint.targetY)
            }
            WaypointType.repair -> ClientCommand(sequence, 0, CommandKind.REPAIR, handles,
                targetHandle = index(waypoint.targetUnit?.id ?: return null))
            WaypointType.loadInto -> ClientCommand(sequence, 0, CommandKind.LOAD, handles,
                targetHandle = index(waypoint.targetUnit?.id ?: return null))
            WaypointType.build -> {
                val build = actions(units.first()).firstOrNull {
                    it.actionType == ActionType.placeBuilding && it.guiBuildUnitType === waypoint.unitType &&
                        it.techLevel == waypoint.buildTechLevel
                } ?: return null
                ClientCommand(sequence, 0, CommandKind.BUILD, handles, waypoint.targetX, waypoint.targetY,
                    actionId = build.actionIdString)
            }
            null -> when {
                rally != null -> ClientCommand(sequence, 0, CommandKind.RALLY, handles, rally.x, rally.y)
                command.attackMode != null -> ClientCommand(sequence, 0, CommandKind.ATTACK_MODE, handles,
                    attackMode = command.attackMode.ordinal)
                !SpecialAction.isRealActionId(command.actionId) -> return null
                point == null -> ClientCommand(sequence, 0, CommandKind.ACTION, handles, actionId = action)
                else -> ClientCommand(sequence, 0, CommandKind.ACTION_POINT, handles, point.x, point.y, actionId = action)
            }
            else -> return null
        }
        return order.copy(queued = command.queueOrder, cancel = command.removeFromQueue,
            finishNonBuild = command.finishNonBuildWaypoints, cancelDuplicate = command.cancelDuplicateWaypoint)
    }

    fun receive(network: NetworkEngine, packet: Packet) {
        val peer = packet.connection ?: return
        val actor = peer.player ?: return
        if (!network.isServer || !active(network) || !peer.connected || actor.isSpectator ||
            !network.connections.contains(peer) || !RwppRoomProtocol.eligiblePeer(network, peer)
        ) return
        val serverKey = ProtectedSessionBridge.current.serverPayloadKey
        if (network.usingRelayServer && (serverKey == null || !appKoin.get<Net>().supportsPayload(peer, serverKey))) return
        val bytes = packet.data ?: return
        val now = System.nanoTime()
        if (RwppOperationPacket.sequences(bytes).isEmpty() || !NativeRoomInputModeration.admit(network, peer, now)) return
        val budget = budgets.getOrPut(actor) { RoomCommandBudget() }
        if (!budget.operation(now)) return
        val operation = runCatching { RwppOperationPacket.decode(bytes) }.getOrNull() ?: return
        if (operation.nativeIds.isEmpty() || operation.orders.first().sequence <= (received[peer] ?: -1L) ||
            !budget.expanded(now, operation.orders.size)
        ) return
        val engine = GameEngine.getInstance() as? RWGameEngine ?: return
        val unresolved = operation.nativeIds.toHashSet()
        val units = HashMap<Long, NativeUnit>(unresolved.size)
        for (item in NativeUnit.getNewUnits()) {
            val unit = item as? NativeUnit ?: continue
            if (unresolved.remove(unit.id)) units[unit.id] = unit
            if (unresolved.isEmpty()) break
        }
        val lookup = operation.nativeIds.map(units::get)
        val commands = operation.orders.map { order ->
            resolveOrder(engine, actor, order, lookup) ?: return
        }
        received[peer] = operation.orders.last().sequence
        commands.forEach(network::queueCommand)
    }

    private fun resolveOrder(engine: RWGameEngine, actor: Team, order: ClientCommand, lookup: List<NativeUnit?>): CommandControllerCommand? {
        val units = order.unitHandles.map { index ->
            val unit = lookup[index - 1] as? OrderableUnit ?: return null
            if (unit.dead || unit.removed || !ProtectedSessionBridge.current.mayControl(engine, actor.teamId, unit.team?.teamId ?: return null)) {
                return null
            }
            unit
        }
        val map = engine.map ?: return null
        if (order.x < 0 || order.y < 0 || order.x >= map.mapWidthInTiles * map.tileWidth ||
            order.y >= map.mapHeightInTiles * map.tileHeight
        ) return null
        val command = engine.commandController.createCommand()
        command.team = actor
        command.player = actor
        units.forEach(command::addUnit)
        if (order.kind == CommandKind.ACTION || order.kind == CommandKind.ACTION_POINT) {
            val action = actions(units.first()).firstOrNull { matchesAction(it, order) } ?: return null
            if (units.any { unit -> actions(unit).none { matchesAction(it, order) } }) return null
            if (order.kind == CommandKind.ACTION) command.setActionId(action.actionId)
            else command.setActionIdAndTarget(action.actionId, PointF(order.x, order.y), null)
            command.queueOrder = order.queued
            command.removeFromQueue = order.cancel
            command.finishNonBuildWaypoints = order.finishNonBuild
            command.cancelDuplicateWaypoint = order.cancelDuplicate
        } else {
            val target = order.targetHandle?.let { index ->
                lookup[index - 1]?.takeIf {
                    !it.dead && !it.removed && actor.isSameTeam(it.team) && when (order.kind) {
                        CommandKind.REPAIR -> it.isBuilding && it.buildProgress in 0f..<1f &&
                            units.all { unit -> unit.canRepairUnit(it) }
                        CommandKind.LOAD -> it is OrderableUnit && units.all { unit -> unit !== it && it.canLoad(unit, false) }
                        else -> false
                    }
                } ?: return null
            }
            if (order.kind == CommandKind.RALLY && units.any { it !is Factory }) return null
            if (order.kind == CommandKind.BUILD && actions(units.first()).none {
                    it.actionType == ActionType.placeBuilding && it.actionIdString == order.actionId
                }
            ) return null
            ProtectedSessionBridge.current.configureOrder(command, order.kind, order.x, order.y, target, order.actionId, units,
                order.queued, order.cancel, order.attackMode, order.finishNonBuild, order.cancelDuplicate)
        }
        return command.takeIf { it.rebuildAllowedTeamMask() }
    }

    private fun actions(unit: OrderableUnit) = unit.specialActions.filterIsInstance<SpecialAction>()

    private fun matchesAction(action: SpecialAction, order: ClientCommand): Boolean =
        action.actionIdString == order.actionId && when (order.kind) {
            CommandKind.ACTION -> action is QueueUnitAction &&
                (action.actionType == ActionType.none || action.actionType == ActionType.popupQueue)
            CommandKind.ACTION_POINT -> action.actionType == ActionType.targetGround
            else -> false
        }
}
