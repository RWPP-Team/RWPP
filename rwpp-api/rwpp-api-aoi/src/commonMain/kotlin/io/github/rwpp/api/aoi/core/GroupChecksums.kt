/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.core

import kotlin.math.roundToLong

data class GroupUnitDigest(
    val id: Long,
    val x: Float,
    val y: Float,
    val height: Float,
    val heading: Float,
    val continuity: NativeContinuity,
    val pathHash: Long = 0,
    val targetId: Long = 0,
    val tacticalHash: Long = 0,
    /** True only while native weapon cooldown state indicates a real recent shot. */
    val visualActive: Boolean = false,
)

/** Stable FNV-1a 64-bit digest for a group and its native simulation state. */
object GroupChecksums {
    private const val OFFSET_BASIS = -3750763034362895579L
    private const val PRIME = 1_099_511_628_211L

    fun hash(ref: GroupRef, units: Collection<GroupUnitDigest>): Long {
        require(ref.id > 0 && ref.epoch > 0)
        val uniqueIds = HashSet<Long>()
        val ordered = units.toList()
        ordered.forEach { unit ->
            require(unit.id > 0 && uniqueIds.add(unit.id))
            require(unit.targetId >= 0)
            require(unit.x.isFinite() && unit.y.isFinite() && unit.height.isFinite() && unit.heading.isFinite())
            val continuity = unit.continuity
            require(
                continuity.hitPoints.isFinite() && continuity.hitPoints >= 0f &&
                    continuity.shield.isFinite() && continuity.shield >= 0f &&
                    continuity.buildProgress.isFinite() && continuity.buildProgress in 0f..1f,
            )
        }

        var hash = OFFSET_BASIS
        hash = addLong(hash, ref.id)
        hash = addLong(hash, ref.epoch)
        // continuity.peaceful is an interest marker, not simulated state.
        ordered.sortedBy { it.id }.forEach { unit ->
            val continuity = unit.continuity
            hash = addLong(hash, unit.id)
            hash = addLong(hash, quantize(unit.x, 16.0))
            hash = addLong(hash, quantize(unit.y, 16.0))
            // Idle native animation is not synchronized. In particular, HoverTank's bob phase
            // is omitted from native saves, so idle height would drift forever. Recent damage
            // alone does not enable this gate; only sampled weapon activity does.
            if (unit.visualActive) {
                hash = addLong(hash, quantize(unit.height, 16.0))
                hash = addLong(hash, quantize(unit.heading, 64.0))
            }
            hash = addLong(hash, quantize(continuity.hitPoints, 256.0))
            hash = addLong(hash, quantize(continuity.shield, 256.0))
            hash = addLong(hash, quantize(continuity.buildProgress, 65_536.0))
            hash = addLong(hash, continuity.controlHash)
            hash = addInt(hash, continuity.unitRandomSeed)
            hash = addLong(hash, unit.pathHash)
            if (unit.visualActive) {
                hash = addLong(hash, unit.targetId)
                hash = addLong(hash, unit.tacticalHash)
            }
        }
        return hash
    }

    private fun quantize(value: Float, scale: Double): Long {
        require(value.isFinite())
        val scaled = value.toDouble() * scale
        require(scaled.isFinite() && scaled >= Long.MIN_VALUE.toDouble() && scaled < Long.MAX_VALUE.toDouble())
        return scaled.roundToLong()
    }

    private fun addLong(seed: Long, value: Long): Long {
        var hash = seed
        for (shift in 0..56 step 8) {
            hash = (hash xor ((value ushr shift) and 0xffL)) * PRIME
        }
        return hash
    }

    private fun addInt(seed: Long, value: Int): Long {
        var hash = seed
        for (shift in 0..24 step 8) {
            hash = (hash xor ((value ushr shift) and 0xff).toLong()) * PRIME
        }
        return hash
    }
}
