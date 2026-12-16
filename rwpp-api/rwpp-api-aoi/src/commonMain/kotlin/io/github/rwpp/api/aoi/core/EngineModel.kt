/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.core

import io.github.rwpp.api.aoi.api.i18n.AoiText

/** Authority model. Ordinary projection uses handles; hybrid checkpoints carry admitted simulation identities. */
data class EntityState(
    val id: Long,
    val ownerTeam: Int,
    val type: String,
    val x: Float,
    val y: Float,
    val hitPoints: Float,
    val heading: Float,
    val visionRadius: Float = 0f,
    val actions: List<PublicAction> = emptyList(),
    val height: Float = 0f,
    val maxHitPoints: Float = hitPoints,
    val shield: Float = 0f,
    val maxShield: Float = 0f,
    val buildProgress: Float = 1f,
    val techLevel: Int = 1,
    val velocityX: Float = 0f,
    val velocityY: Float = 0f,
    val moveSpeed: Float = 0f,
)
fun interface VisibilityOracle {
    fun visible(team: Int, entity: EntityState): Boolean
    fun regions(team: Int): List<InterestRegion>? = null
    fun canControlTeam(team: Int, ownerTeam: Int): Boolean = team == ownerTeam
    fun canControl(team: Int, entity: EntityState): Boolean = canControlTeam(team, entity.ownerTeam)
}
data class InterestRegion(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float)
data class WorldSnapshot(val tick: Long, val entities: List<EntityState>, val visibility: VisibilityOracle)
data class ValidatedCommand @JvmOverloads constructor(
    val playerId: Int,
    val team: Int,
    val sequence: Long,
    val executeTick: Long,
    val kind: CommandKind,
    val entityIds: List<Long>,
    val x: Float,
    val y: Float,
    val targetId: Long?,
    val actionId: String? = null,
    val queued: Boolean = false,
    val cancel: Boolean = false,
    val attackMode: Int? = null,
    val finishNonBuild: Boolean = false,
    val cancelDuplicate: Boolean = false,
)
interface EngineAdapter : AutoCloseable {
    val tick: Long
    fun snapshot(): WorldSnapshot
    fun playerState(team: Int): ReplicaPlayer? = null
    fun fogState(team: Int): ReplicaFog? = null
    fun drainAnnouncements(): List<String> = emptyList()
    fun nativeState(identities: Map<Long, Int>): List<NativeObjectState> = emptyList()
    fun nativeState(identities: Map<Long, Int>, includeAllProjectiles: Boolean): List<NativeObjectState> =
        nativeState(identities)

    /** Complete current topology and this frame's committed native inputs. */
    fun groupFrame(): GroupTick = GroupTick(tick, (tick * 16).toInt(), 0)
    fun groupDigests(groups: List<SimulationGroup>): List<GroupDigest> = emptyList()
    fun projectGroupBirths(births: List<GroupBirth>, admitted: Set<Long>): List<GroupBirth> =
        GroupBirthProjection.filter(births, admitted)
    fun projectGroupCommand(command: GroupCommand, admitted: Set<Long>): GroupCommand? {
        val selected = command.unitIds.filter(admitted::contains)
        if (selected.isEmpty() || (command.targetId != null && command.targetId !in admitted)) return null
        return command.copy(
            unitIds = selected,
            nativeBytes = if (selected ==
                command.unitIds
            ) {
                command.nativeBytes
            } else {
                null
            },
        )
    }
    fun nativeCheckpoint(identities: Map<Long, Int>): NativeStateFrame = NativeStateFrame(tick, nativeState(identities))

    fun nativeCheckpoint(identities: Map<Long, Int>, includeAllProjectiles: Boolean): NativeStateFrame {
        if (!includeAllProjectiles) return nativeCheckpoint(identities)
        return NativeStateFrame(tick, nativeState(identities, includeAllProjectiles = true))
    }

    /** A global checkpoint may reference units in groups that are still being simulated locally. */
    fun globalCheckpoint(identities: Map<Long, Int>, worldIds: Set<Long>, reset: Boolean): NativeStateFrame =
        nativeCheckpoint(identities, includeAllProjectiles = reset)

    fun discontinuousUnits(): Set<Long> = emptySet()

    /** Whether a player on playerTeam may issue native orders to an entity owned by ownerTeam. */
    fun canControlTeam(playerTeam: Int, ownerTeam: Int): Boolean = playerTeam == ownerTeam
    fun canApply(command: ValidatedCommand): Boolean =
        command.kind in setOf(CommandKind.MOVE, CommandKind.REVERSE_MOVE, CommandKind.ATTACK, CommandKind.STOP)
    fun apply(command: ValidatedCommand)
    /** Attempts to queue the order. A normal room-rule rejection must leave the tick running. */
    fun tryApply(command: ValidatedCommand): Boolean {
        if (!canApply(command)) return false
        apply(command)
        return true
    }
    fun step()
    fun configureRoom(settings: io.github.rwpp.api.aoi.host.RoomSettings): Unit =
        throw UnsupportedOperationException(AoiText.text("veil.enginemodel.645e3a86"))
    fun startRoom(settings: io.github.rwpp.api.aoi.host.RoomSettings, players: List<io.github.rwpp.api.aoi.host.LobbyPlayer>) {}

    /** Team slots that can still contest the match. Null when the engine cannot decide. */
    fun contestingTeams(): Set<Int>? = null
    override fun close() {}
}

// 传输契约由 RWPP API 提供，服务端与客户端使用同一套实现。
typealias TransportPeer = io.github.rwpp.api.net.transport.TransportPeer
typealias TransportListener = io.github.rwpp.api.net.transport.TransportListener
typealias ServerTransport = io.github.rwpp.api.net.transport.ServerTransport

