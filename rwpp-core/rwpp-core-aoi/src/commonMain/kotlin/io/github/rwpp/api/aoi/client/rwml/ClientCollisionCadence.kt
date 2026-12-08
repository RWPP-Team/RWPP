/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** Replaces hidden-world array-index retry phases with a unit-id phase after native collision work. */
internal object ClientCollisionCadence {
    private data class Before(val timer: Int, val nearbyCount: Int, val moving: Boolean)
    private val before = HashMap<Long, Before>()

    fun begin() {
        before.clear()
        for (item in GameUnit.unitList) {
            val unit = item as? OrderableUnit ?: continue
            before[unit.id] = Before(
                unit.nextCollisionCheckMillis,
                unit.nearbyCollisionCount.toInt(),
                unit.isMoving,
            )
        }
    }

    fun end(gameTimeMillis: Int) {
        if (before.isEmpty()) return
        for (item in GameUnit.unitList) {
            val unit = item as? OrderableUnit ?: continue
            val old = before[unit.id] ?: continue
            val next = unit.nextCollisionCheckMillis
            // Native writes a new schedule only when its old timer is due; all branches add >0.
            if (old.timer <= gameTimeMillis && next > gameTimeMillis) {
                val crowdedNewUnit = unit.nearbyCollisionCount > 9 &&
                    unit.createdTimeMillis > gameTimeMillis - 400
                val phase = if (crowdedNewUnit) {
                    Math.floorMod(unit.id, 5L).toInt()
                } else {
                    Math.floorMod(unit.id, 50L).toInt()
                }
                val delay = if (crowdedNewUnit) {
                    5
                } else if (old.moving) {
                    if (old.nearbyCount > 9) 200 else 50
                } else {
                    250
                }
                unit.nextCollisionCheckMillis = gameTimeMillis + delay + phase
            }
        }
        before.clear()
    }

    fun clear() = before.clear()
}
