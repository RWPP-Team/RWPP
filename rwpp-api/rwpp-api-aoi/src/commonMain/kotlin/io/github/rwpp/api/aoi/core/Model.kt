/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.aoi.core

enum class CommandKind {
    MOVE,
    ATTACK,
    STOP,
    BUILD,
    ACTION,
    ATTACK_MOVE,
    REPAIR,
    RECLAIM,
    GUARD,
    PATROL,
    RALLY,
    ATTACK_MODE,
    LOAD,
    UNLOAD,

    /** A validated SpecialAction with ActionType.targetGround and explicit map coordinates. */
    ACTION_POINT,

    /** Forced reverse movement order preserving hull facing across formations and arbitrary distances. */
    REVERSE_MOVE,
}
val TARGET_COMMANDS = setOf(
    CommandKind.ATTACK,
    CommandKind.REPAIR,
    CommandKind.RECLAIM,
    CommandKind.GUARD,
    CommandKind.LOAD,
    CommandKind.UNLOAD,
)
val ACTION_COMMANDS = setOf(CommandKind.BUILD, CommandKind.ACTION, CommandKind.ACTION_POINT)
enum class ActionKind {
    BUILD,
    ACTION,
}
data class PublicAction(val id: String, val kind: ActionKind, val available: Boolean)
data class ClientCommand(
    val sequence: Long,
    val executeTick: Long,
    val kind: CommandKind,
    val unitHandles: List<Int>,
    val x: Float = 0f,
    val y: Float = 0f,
    val targetHandle: Int? = null,
    val actionId: String? = null,
    val queued: Boolean = false,
    val cancel: Boolean = false,
    val attackMode: Int? = null,
    val finishNonBuild: Boolean = false,
    val cancelDuplicate: Boolean = false,
)
data class CommandReceipt(val sequence: Long, val accepted: Boolean)

data class ReplicaUnit(
    val handle: Int,
    val ownerTeam: Int,
    val type: String,
    val x: Float,
    val y: Float,
    val hitPoints: Float,
    val heading: Float,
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

data class SessionInfo(
    val playerId: Int,
    val team: Int,
    val tickHz: Int,
    val inputDelayTicks: Int,
    val maxFutureTicks: Int,
    val maxEntities: Int,
)
data class ReplicaPlayer(
    val team: Int,
    val credits: Double,
    val unitCap: Int,
    val unitCount: Int,
    val defeated: Boolean = false,
    val wipedOut: Boolean = false,
    val observer: Boolean = false,
)
data class ReplicaFog(val team: Int, val width: Int, val height: Int, val cells: ByteArray) {
    init {
        require(
            team >= 0 && width > 0 && height > 0 && width.toLong() * height <= 1_000_000 &&
                cells.size == width * height,
        )
    }
    override fun equals(other: Any?) = other is ReplicaFog && team == other.team && width == other.width &&
        height == other.height && cells.contentEquals(other.cells)
    override fun hashCode() = 31 * (31 * (31 * team + width) + height) + cells.contentHashCode()
}
data class ProjectionFrame(
    val tick: Long,
    val full: Boolean,
    val upserts: List<ReplicaUnit>,
    val forgotten: List<Int>,
    val deltas: List<UnitDelta> = emptyList(),
)
