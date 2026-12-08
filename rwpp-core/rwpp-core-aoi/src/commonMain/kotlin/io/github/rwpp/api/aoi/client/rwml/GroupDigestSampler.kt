/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.af
import io.github.rwpp.api.aoi.accessor.OrderableUnitPathAccess
import io.github.rwpp.api.aoi.core.GroupUnitDigest

/** Produces the same stable per-unit row as the authority for same-tick group checksums. */
internal object GroupDigestSampler {
    private val groupTraceEnabled = java.lang.Boolean.getBoolean("aoiveil.probe.groupTrace")
    fun sampleDigest(unit: Unit, timeMillis: Int): GroupUnitDigest {
        val orderable = unit as? OrderableUnit
        val turrets = unit.turrets
        val firingTurrets = turrets?.filter { it.reloadTimer > 0f }.orEmpty()
        val visualActive = firingTurrets.isNotEmpty()
        val targetId = firingTurrets.firstNotNullOfOrNull { it.target?.takeIf(::isEffectiveTarget)?.id } ?: 0L
        val tactical = StableHash()
        tactical.addBoolean(unit.dead)
        tactical.addBoolean(unit.removed)
        tactical.addLong(targetId)
        tactical.addInt(firingTurrets.size)
        firingTurrets.forEach { turret ->
            tactical.addLong(turret.target?.takeIf(::isEffectiveTarget)?.id ?: 0L)
            tactical.addFloat(turret.angle)
            tactical.addFloat(turret.reloadTimer)
        }

        return GroupUnitDigest(
            id = unit.id,
            x = unit.x,
            y = unit.y,
            height = unit.height,
            heading = unit.angle,
            continuity = NativeContinuitySampler.sample(unit, timeMillis),
            pathHash = orderable?.let(::pathHash) ?: 0L,
            targetId = targetId,
            tacticalHash = tactical.finish(),
            visualActive = visualActive,
        )
    }

    /** Machine-joinable row for the opt-in same-tick client/server combat trace. */
    fun traceRow(unit: Unit, digest: GroupUnitDigest): String {
        val turrets = unit.turrets?.filter { it.reloadTimer > 0f }?.joinToString(";") { turret ->
            "${turret.target?.takeIf(::isEffectiveTarget)?.id ?: 0L}:${turret.angle}:${turret.reloadTimer}"
        } ?: ""
        val continuity = digest.continuity
        return listOf(
            digest.id,
            digest.x,
            digest.y,
            digest.height,
            digest.heading,
            continuity.controlHash,
            continuity.hitPoints,
            continuity.shield,
            continuity.buildProgress,
            continuity.unitRandomSeed,
            continuity.peaceful,
            digest.visualActive,
            digest.pathHash,
            digest.targetId,
            digest.tacticalHash,
            unit.dead,
            unit.removed,
            turrets,
        ).joinToString(",")
    }

    fun traceEnabled(): Boolean = groupTraceEnabled

    private fun isEffectiveTarget(target: Unit): Boolean = !target.dead && !target.removed

    /** Hash the installed route values, not a native cache that can be stale after restoration. */
    private fun pathHash(unit: OrderableUnit): Long {
        val access = unit as OrderableUnitPathAccess
        val nodes = access.veilPathNodes() ?: emptyArray<af>()
        val count = access.veilActivePathCount().coerceIn(0, nodes.size)
        val hash = StableHash()
        hash.addInt(count)
        hash.addInt(access.veilPathNodeTotal())
        hash.addBoolean(access.veilPathTruncated())
        for (index in 0 until count) {
            val node = requireNotNull(nodes[index]) { "Native path node $index is missing" }
            hash.addFloat(node.a)
            hash.addFloat(node.b)
        }
        return hash.finish()
    }

    private class StableHash {
        private var value = OFFSET

        fun addBoolean(input: Boolean) = addByte(if (input) 1 else 0)

        fun addInt(input: Int) {
            for (shift in 24 downTo 0 step 8) addByte(input ushr shift)
        }

        fun addLong(input: Long) {
            for (shift in 56 downTo 0 step 8) addByte(((input ushr shift) and 0xffL).toInt())
        }

        fun addFloat(input: Float) = addInt(java.lang.Float.floatToIntBits(input))

        fun finish(): Long = value

        private fun addByte(input: Int) {
            value = (value xor (input and 0xff).toLong()) * PRIME
        }

        private companion object {
            const val OFFSET = -3750763034362895579L
            const val PRIME = 1_099_511_628_211L
        }
    }
}
