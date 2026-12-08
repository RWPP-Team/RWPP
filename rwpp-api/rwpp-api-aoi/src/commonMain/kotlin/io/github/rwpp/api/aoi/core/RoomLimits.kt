/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.core

data class RoomLimits(
    val maxPlayers: Int = 64,
    val inputDelayTicks: Int = 2,
    val maxFutureTicks: Int = 12,
    val maxCommandsPerTick: Int = 32,
    val maxUnitsPerCommand: Int = 256,
    val maxVisibleEntities: Int = 100_000,
    val mapWidth: Float = 1_000_000f,
    val mapHeight: Float = 1_000_000f,
    val replication: ReplicationPolicy? = null,
    val localSimulation: Boolean = true,
    val fullWorld: Boolean = false,
) {
    init {
        require(maxPlayers in 1..1024 && inputDelayTicks >= 1 && maxFutureTicks >= inputDelayTicks)
        require(maxCommandsPerTick in 1..1024 && maxUnitsPerCommand in 1..4096)
        require(maxVisibleEntities in 1..1_000_000)
        require(mapWidth.isFinite() && mapWidth > 0 && mapHeight.isFinite() && mapHeight > 0)
    }
}
