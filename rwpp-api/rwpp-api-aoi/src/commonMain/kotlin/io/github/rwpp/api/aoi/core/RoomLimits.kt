/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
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
