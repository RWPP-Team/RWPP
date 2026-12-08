/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.core

/** Only these public fields may be patched. Identity/type/owner changes require a complete enter. */
data class UnitDelta(val handle: Int, val mask: Int, val value: ReplicaUnit) {
    init {
        require(handle > 0 && value.handle == handle && mask in 1..63)
    }
    fun apply(previous: ReplicaUnit): ReplicaUnit {
        require(previous.handle == handle)
        return previous.copy(
            x = if (mask and POSITION != 0) value.x else previous.x,
            y = if (mask and POSITION != 0) value.y else previous.y,
            height = if (mask and POSITION != 0) value.height else previous.height,
            heading = if (mask and HEADING != 0) value.heading else previous.heading,
            hitPoints = if (mask and HEALTH != 0) value.hitPoints else previous.hitPoints,
            maxHitPoints = if (mask and HEALTH != 0) value.maxHitPoints else previous.maxHitPoints,
            shield = if (mask and HEALTH != 0) value.shield else previous.shield,
            maxShield = if (mask and HEALTH != 0) value.maxShield else previous.maxShield,
            actions = if (mask and ACTIONS != 0) value.actions else previous.actions,
            buildProgress = if (mask and PROGRESS != 0) value.buildProgress else previous.buildProgress,
            techLevel = if (mask and PROGRESS != 0) value.techLevel else previous.techLevel,
            velocityX = if (mask and MOTION != 0) value.velocityX else previous.velocityX,
            velocityY = if (mask and MOTION != 0) value.velocityY else previous.velocityY,
            moveSpeed = if (mask and MOTION != 0) value.moveSpeed else previous.moveSpeed,
        )
    }
    companion object {
        const val POSITION = 1
        const val HEADING = 2
        const val HEALTH = 4
        const val ACTIONS = 8
        const val PROGRESS = 16
        const val MOTION = 32
        fun between(before: ReplicaUnit, after: ReplicaUnit): UnitDelta? {
            require(before.handle == after.handle && before.type == after.type && before.ownerTeam == after.ownerTeam)
            var mask = 0
            if (before.x != after.x || before.y != after.y || before.height != after.height) mask = mask or POSITION
            if (before.heading != after.heading) mask = mask or HEADING
            if (before.hitPoints != after.hitPoints || before.maxHitPoints != after.maxHitPoints ||
                before.shield != after.shield || before.maxShield != after.maxShield
            ) {
                mask = mask or HEALTH
            }
            if (before.actions != after.actions) mask = mask or ACTIONS
            if (before.buildProgress != after.buildProgress ||
                before.techLevel != after.techLevel
            ) {
                mask = mask or PROGRESS
            }
            if (before.velocityX != after.velocityX || before.velocityY != after.velocityY ||
                before.moveSpeed != after.moveSpeed
            ) {
                mask = mask or MOTION
            }
            return if (mask == 0) null else UnitDelta(after.handle, mask, after)
        }
    }
}

/** Simulation cadence stays fixed; replication cadence and budget are chosen by the host. */
data class ReplicationPolicy(val tickHz: Int = 60, val updateHz: Int = 15, val bytesPerSecond: Int = 128 * 1024) {
    init {
        require(tickHz in 1..120 && updateHz in 1..tickHz && bytesPerSecond in 16_384..4_194_304)
    }
    val interval: Int get() = maxOf(1, kotlin.math.ceil(tickHz.toDouble() / updateHz).toInt())
}
