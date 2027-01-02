/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNNECESSARY_NOT_NULL_ASSERTION", "UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.core

import io.github.rwpp.api.aoi.api.i18n.AoiText
import java.util.*

data class PlayerFrame(val playerId: Int, val projection: ProjectionFrame, val receipts: List<CommandReceipt>)
data class ExternalRoomFrame(val reset: Boolean, val players: List<PlayerFrame>)

/** All methods run on one room thread. Network workers only enqueue bytes in EmbeddedRoom. */
class HybridRoom(private val engine: EngineAdapter, private val limits: RoomLimits = RoomLimits()) {
    private class Player(val id: Int, val projection: ProjectionSession, var observer: Boolean) {
        var lastSequence = -1L
        var admittedThisTick = 0
        val receipts = ArrayList<CommandReceipt>()
    }

    private data class Pending(val player: Int, val command: ClientCommand)

    private val players = LinkedHashMap<Int, Player>()
    private val pending = TreeMap<Long, MutableList<Pending>>()
    private var world = engine.snapshot()
    private var owners = world.entities.associate { it.id to it.ownerTeam }
    private var externalTickPrepared = false
    val tick: Long get() = world.tick

    fun identities(playerId: Int): Map<Long, Int> = players.getValue(playerId).projection.identities()
    fun resolveHandle(playerId: Int, handle: Int): Long? = players[playerId]?.projection?.resolve(handle)
    fun teamsFor(ids: Set<Long>): Set<Int> = ids.mapNotNullTo(HashSet()) { owners[it] }

    fun join(playerId: Int, team: Int, observer: Boolean = false): ProjectionFrame {
        require(playerId !in players && players.size < limits.maxPlayers)
        val p =
            Player(
                playerId,
                ProjectionSession(
                    team,
                    limits.maxVisibleEntities,
                    limits.replication,
                    limits.localSimulation,
                    observer,
                    limits.fullWorld,
                ),
                observer,
            )
        val index = ChunkIndex(world.entities)
        val groupIndex = groupIndex()
        val initial = p.projection.project(
            world,
            index,
            excludedIds = partialComponentIds(p, world, index, groupIndex),
        )
        players[playerId] = p
        return initial
    }

    /** Server-authoritative role transition. The caller sends this full frame with a group reset. */
    fun setObserver(playerId: Int, observer: Boolean): ProjectionFrame {
        val player = players.getValue(playerId)
        if (player.observer != observer) {
            player.observer = observer
            player.projection.setObserver(observer)
            pending.values.forEach { it.removeAll { command -> command.player == playerId } }
            pending.entries.removeIf { it.value.isEmpty() }
            player.receipts.clear()
        }
        val index = ChunkIndex(world.entities)
        val groupIndex = groupIndex()
        return player.projection.project(
            world,
            index,
            full = true,
            excludedIds = partialComponentIds(player, world, index, groupIndex),
        )
    }

    fun leave(playerId: Int) {
        players.remove(playerId)
        pending.values.forEach { it.removeAll { p -> p.player == playerId } }
        pending.entries.removeIf { it.value.isEmpty() }
    }

    fun resync(playerId: Int): ProjectionFrame {
        val player = players.getValue(playerId)
        val index = ChunkIndex(world.entities)
        val groupIndex = groupIndex()
        return player.projection.project(
            world,
            index,
            full = true,
            excludedIds = partialComponentIds(player, world, index, groupIndex),
        )
    }

    /**
     * A component is the atomic unit of local simulation. CombatInterest normally admits all of
     * its members together. If an adapter ever produces a partial view, withhold the whole
     * component from this projection so no visible unit is left without its native group state.
     */
    private fun groupIndex(): Map<Long, SimulationGroup> {
        if (!limits.localSimulation || limits.fullWorld) return emptyMap()
        val result = HashMap<Long, SimulationGroup>()
        engine.groupFrame().groups.forEach { group ->
            group.members.forEach { result[it] = group }
        }
        return result
    }

    private fun partialComponentIds(
        player: Player,
        world: WorldSnapshot,
        index: ChunkIndex,
        groupIndex: Map<Long, SimulationGroup>,
    ): Set<Long> {
        if (player.observer || groupIndex.isEmpty()) return emptySet()
        val candidates = index.visible(world, player.projection.team).mapTo(HashSet()) { it.id }
        val visibleGroups = candidates.asSequence().mapNotNull(groupIndex::get)
            .distinctBy { it.ref.id }
        val excluded = HashSet<Long>()
        visibleGroups.forEach { group ->
            if (group.members.size > 1 && !group.members.all(candidates::contains)) excluded.addAll(group.members)
        }
        return excluded
    }

    /** Native rooms receive commands in order; the host chooses their first executable tick. */
    fun submitOnArrival(playerId: Int, command: ClientCommand): Boolean =
        submit(playerId, command.copy(executeTick = tick + limits.inputDelayTicks))

    fun submitBatchOnArrival(playerId: Int, commands: List<ClientCommand>): Boolean {
        val player = players[playerId] ?: return false
        if (player.observer || commands.isEmpty() ||
            player.admittedThisTick + commands.size > limits.maxCommandsPerTick
        ) return false
        val executeTick = tick + limits.inputDelayTicks
        var last = player.lastSequence
        val scheduled = commands.map { command ->
            val order = command.copy(executeTick = executeTick)
            if (!validOrder(order, last)) return false
            last = order.sequence
            Pending(playerId, order)
        }
        player.lastSequence = last
        player.admittedThisTick += scheduled.size
        pending.getOrPut(executeTick) { ArrayList() }.addAll(scheduled)
        return true
    }

    fun submit(playerId: Int, command: ClientCommand): Boolean {
        val p = players[playerId] ?: return false
        if (p.observer || p.admittedThisTick >= limits.maxCommandsPerTick || !validOrder(command, p.lastSequence)) return false
        p.lastSequence = command.sequence
        p.admittedThisTick++
        // A late datagram still receives full ownership/action validation at execution.
        // Retiming within the bounded jitter window avoids rejecting ordinary WAN orders.
        val scheduled = command.copy(executeTick = maxOf(command.executeTick, tick + limits.inputDelayTicks))
        pending.getOrPut(scheduled.executeTick) { ArrayList() }.add(Pending(playerId, scheduled))
        return true
    }

    private fun validOrder(command: ClientCommand, lastSequence: Long): Boolean =
        command.sequence >= 0 && command.sequence > lastSequence &&
            command.executeTick >= maxOf(0, tick - limits.maxFutureTicks) &&
            command.executeTick <= tick + limits.maxFutureTicks &&
            command.unitHandles.isNotEmpty() && command.unitHandles.size <= limits.maxUnitsPerCommand &&
            command.unitHandles.distinct().size == command.unitHandles.size &&
            command.unitHandles.all { it > 0 } && command.x.isFinite() && command.y.isFinite() &&
            command.x >= 0 && command.y >= 0 && command.x <= limits.mapWidth && command.y <= limits.mapHeight &&
            ((command.kind in TARGET_COMMANDS) == (command.targetHandle != null)) &&
            ((command.kind in ACTION_COMMANDS) == (command.actionId != null)) &&
            (!command.cancel || command.kind == CommandKind.ACTION) &&
            ((command.kind == CommandKind.ATTACK_MODE) == (command.attackMode != null)) &&
            (command.attackMode == null || command.attackMode in 0..5) &&
            (command.actionId == null || command.actionId!!.toByteArray(Charsets.UTF_8).size in 1..128)

    /** Applies validated orders before the native host engine's own next simulation tick. */
    fun prepareExternalTick() {
        check(!externalTickPrepared && engine.tick == tick)
        applyDueCommands()
        externalTickPrepared = true
    }

    /** Captures projections after the native host engine has advanced itself. */
    fun captureExternalTick(onPlayerFailure: (Int, Exception) -> Unit): ExternalRoomFrame {
        val previousTick = tick
        val currentTick = engine.tick
        check(currentTick > previousTick)
        val reset = !externalTickPrepared || currentTick != previousTick + 1
        externalTickPrepared = false
        if (reset) {
            // Missed orders cannot be applied retroactively to a newer world.
            val missed = pending.headMap(currentTick, true)
            for ((player, command) in missed.values.flatten()) {
                players[player]?.receipts?.add(CommandReceipt(command.sequence, false))
            }
            missed.clear()
        }
        return ExternalRoomFrame(reset, captureFrames(onPlayerFailure, nativeCorrections = limits.localSimulation && !limits.fullWorld))
    }

    fun retryReceipts(frame: PlayerFrame) {
        players[frame.playerId]?.receipts?.addAll(frame.receipts)
    }

    fun advance(): List<PlayerFrame> {
        applyDueCommands()
        val before = engine.tick
        engine.step()
        check(engine.tick == before + 1) { AoiText.text("veil.hybridroom.e51c17f7") }
        return captureFrames()
    }

    private fun applyDueCommands() {
        // Validate immediately before execution; an admitted target may have gone into fog.
        val due = pending.remove(tick + 1) ?: return
        val entities = world.entities.associateBy { it.id }
        due.sortWith(compareBy({ it.player }, { it.command.sequence }))
        due.forEach { item ->
            val p = players[item.player] ?: return@forEach
            val c = item.command
            val ids = c.unitHandles.map { p.projection.resolve(it) }
            val targetId = c.targetHandle?.let(p.projection::resolve)
            val target = targetId?.let(entities::get)
            var accepted = !p.observer && ids.all { id ->
                id != null && entities[id]?.ownerTeam?.let { ownerTeam ->
                    engine.canControlTeam(p.projection.team, ownerTeam)
                } == true
            } &&
                (
                    c.kind !in TARGET_COMMANDS || (
                        target != null &&
                            (
                                target.ownerTeam == p.projection.team || world.visibility.visible(
                                    p.projection.team,
                                    target,
                                )
                                )
                        )
                    )
            if (accepted) {
                val validated = ValidatedCommand(
                    p.id, p.projection.team, c.sequence, c.executeTick,
                    c.kind, ids.filterNotNull(), c.x, c.y, targetId, c.actionId, c.queued, c.cancel, c.attackMode,
                    c.finishNonBuild, c.cancelDuplicate,
                )
                accepted = engine.tryApply(validated)
            }
            p.receipts.add(CommandReceipt(c.sequence, accepted))
        }
    }

    private fun captureFrames(
        onPlayerFailure: ((Int, Exception) -> Unit)? = null,
        nativeCorrections: Boolean = false,
    ): List<PlayerFrame> {
        val nextWorld = engine.snapshot()
        check(nextWorld.tick == engine.tick)
        val index = ChunkIndex(nextWorld.entities)
        val groupIndex = groupIndex()
        owners = nextWorld.entities.associate { it.id to it.ownerTeam }
        world = nextWorld
        return players.values.mapNotNull { p ->
            p.admittedThisTick = 0
            try {
                p.projection.nativeCorrections = nativeCorrections
                val projection = p.projection.project(
                    world,
                    index,
                    excludedIds = partialComponentIds(p, world, index, groupIndex),
                )
                PlayerFrame(p.id, projection, p.receipts.toList()).also { p.receipts.clear() }
            } catch (failure: Exception) {
                if (onPlayerFailure == null) throw failure
                onPlayerFailure(p.id, failure)
                null
            }
        }
    }
}
