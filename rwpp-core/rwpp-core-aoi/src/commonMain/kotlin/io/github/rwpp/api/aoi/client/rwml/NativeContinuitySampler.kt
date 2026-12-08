/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.game.units.buildings.Factory
import io.github.rwpp.api.aoi.accessor.FactoryAccess
import io.github.rwpp.api.aoi.accessor.WaypointAccess
import io.github.rwpp.api.aoi.core.NativeContinuity
import java.nio.charset.StandardCharsets

/** Stable controls-only fingerprint used to decide whether a local native unit can keep simulating. */
object NativeContinuitySampler {
    @Suppress("CAST_NEVER_SUCCEEDS") // Attached to the native class at load time by @AddInterface.
    fun sample(unit: Unit, timeMillis: Int): NativeContinuity {
        val hash = StableHash()
        val type = unit.unitTypeInterface
        val orderable = unit as? OrderableUnit
        hash.addInt(1)
        hash.addInt(unit.team?.teamId ?: -1)
        hash.addString(type?.internalName)
        hash.addLong(unit.transportedBy?.id ?: 0L)
        hash.addInt(orderable?.techLevel ?: type?.techLevel ?: -1)
        hash.addInt(orderable?.attackMode?.ordinal ?: -1)

        val waypointCount = orderable?.waypointCount ?: 0
        hash.addInt(waypointCount)
        for (index in 0 until waypointCount) {
            val waypoint = orderable?.getWaypoint(index)
            if (waypoint == null) {
                hash.addInt(-1)
                continue
            }
            hash.addInt(waypoint.type?.ordinal ?: -1)
            val target = waypoint.getTargetUnit()
            val combatTarget = waypoint.type == WaypointType.attack || waypoint.type == WaypointType.guard
            val sameOrAlliedTarget = target?.let { candidate ->
                val ownTeam = unit.team
                val targetTeam = candidate.team
                !combatTarget || (
                    ownTeam != null && targetTeam != null &&
                        (ownTeam === targetTeam || !ownTeam.isEnemy(targetTeam))
                    )
            } == true
            // An enemy attack/guard target can be absent on a client outside current vision.
            // Normalize both the pointer marker and coordinates for those intent-only orders.
            hash.addBoolean(sameOrAlliedTarget)
            if (sameOrAlliedTarget && target != null) {
                hash.addLong(target.id)
            } else if (!combatTarget) {
                hash.addFloat(waypoint.targetX)
                hash.addFloat(waypoint.targetY)
            }
            hash.addString(waypoint.unitType?.internalName)
            hash.addInt(waypoint.buildTechLevel)
            hash.addString((waypoint as WaypointAccess).veilActionId()?.id)
        }

        hash.addInt(unit.ammo)
        hash.addInt(unit.energy)

        val factory = unit as? Factory
        val queue = factory?.let { (it as FactoryAccess).veilBuildQueue() }
        hash.addBoolean(factory != null)
        if (factory != null) {
            val items = factory.queuedItems
            hash.addInt(items.size)
            for (index in items.indices) {
                val item = items[index] as? com.corrodinggames.rts.game.units.buildings.BuildQueueItem
                if (item == null) {
                    hash.addBoolean(false)
                    continue
                }
                hash.addBoolean(true)
                hash.addString(item.actionId?.id)
                hash.addInt(item.buildCount)
                hash.addBoolean(item.priority)
                hash.addString(item.unitType?.internalName)
            }
            val rally = queue?.rallyPoint
            hash.addBoolean(rally != null)
            if (rally != null) {
                hash.addFloat(rally.x)
                hash.addFloat(rally.y)
            }
        }

        val queuedBuildProgress = if (queue != null && factory.queuedItems.size > 0) queue.buildProgress else null
        val buildProgress = queuedBuildProgress ?: unit.buildProgress
        val elapsedSinceDamage = timeMillis - unit.lastDamagedAt
        val recentlyDamaged = elapsedSinceDamage in 0 until 1_000
        // A target pointer expresses intent, not a shot. A positive cooldown is sampled after
        // the native firing path and provides a stateless, matching client/server fire gate.
        val firing = unit.turrets?.any { turret -> turret.reloadTimer > 0f } == true
        val peaceful = !unit.dead && !unit.removed && !recentlyDamaged && !firing

        return NativeContinuity(
            hash.finish(),
            unit.hp,
            unit.shield,
            buildProgress,
            unit.randomSeed,
            peaceful,
        )
    }

    fun applyProgressDelta(unit: Unit, delta: Float) {
        val factory = unit as? Factory
        val queue = factory?.let { (it as FactoryAccess).veilBuildQueue() }
        if (queue != null && factory.queuedItems.isNotEmpty()) {
            queue.buildProgress = (queue.buildProgress + delta).coerceIn(0f, 1f)
        } else {
            unit.buildProgress = (unit.buildProgress + delta).coerceIn(0f, 1f)
        }
    }

    private class StableHash {
        private var value = OFFSET

        fun addBoolean(input: Boolean) = addByte(if (input) 1 else 0)

        fun addInt(input: Int) {
            for (shift in 0..24 step 8) addByte(input ushr shift)
        }

        fun addLong(input: Long) {
            for (shift in 0..56 step 8) addByte((input ushr shift).toInt())
        }

        fun addFloat(input: Float) = addInt(java.lang.Float.floatToIntBits(input))

        fun addString(input: String?) {
            if (input == null) {
                addInt(-1)
                return
            }
            val bytes = input.toByteArray(StandardCharsets.UTF_8)
            addInt(bytes.size)
            bytes.forEach { addByte(it.toInt()) }
        }

        fun finish() = value

        private fun addByte(input: Int) {
            value = (value xor (input and 0xff).toLong()) * PRIME
        }

        private companion object {
            const val OFFSET = -0x340d631b7bdddcdbL
            const val PRIME = 0x100000001b3L
        }
    }
}
