/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.rwml

import io.github.rwpp.api.game.map.ConnectedMapSpatial
import io.github.rwpp.api.game.map.NativeMapEdges
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

internal data class CombatCollisionBody(
    val id: Long,
    val x: Float,
    val y: Float,
    val radius: Float,
    val collisionLayer: Int,
    val canReceiveOrders: Boolean,
    val interactTargetId: Long?,
)

/** Current broadphase dependencies used by OrderableUnit.updateAllCollisions. */
internal object CombatCollisionInterest {
    private data class Cell(val x: Long, val y: Long)

    /**
     * An orderable unit can initiate collision scans only when it can receive orders.
     * The scanned candidate need not receive orders: static buildings return false here,
     * but still take part in resolveUnitCollision as obstacles for an orderable unit.
     */
    fun resolve(bodies: Collection<CombatCollisionBody>, wrapWidth: Float = 0f, wrapHeight: Float = 0f): Set<Pair<Long, Long>> {
        // Sort once. A repeated valid ID disqualifies all bodies with that ID.
        val sorted = bodies.filter {
            it.id > 0L && it.x.isFinite() && it.y.isFinite() &&
                it.radius.isFinite() && it.radius >= 0f && it.collisionLayer >= 0
        }.sortedBy { it.id }
        val allBodies = ArrayList<CombatCollisionBody>(sorted.size)
        var maxRadius = 0f
        var hasSource = false
        for ((i, body) in sorted.withIndex()) {
            if ((i > 0 && sorted[i - 1].id == body.id) ||
                (i < sorted.lastIndex && sorted[i + 1].id == body.id)) continue
            allBodies.add(body)
            maxRadius = max(maxRadius, body.radius)
            if (body.canReceiveOrders) hasSource = true
        }
        if (!hasSource) return emptySet()

        // Each search spans the source cell and its eight neighbours per mirrored centre.
        val cellSize = max(64f, maxRadius * 2f + 8f)
        nativeStages?.let { backend ->
            val nativeCapacity = (allBodies.size.toLong() * 32L).coerceAtMost(4_000_000L).toInt()
            backend.resolve(allBodies, wrapWidth, wrapHeight, cellSize, nativeCapacity)
                ?.let { return it }
        }

        return resolveJvm(allBodies, wrapWidth, wrapHeight, maxRadius, cellSize)
    }

    internal fun resolveJvm(
        allBodies: List<CombatCollisionBody>, wrapWidth: Float, wrapHeight: Float,
        maxRadius: Float, cellSize: Float,
    ): Set<Pair<Long, Long>> {
        val buckets = HashMap<Cell, MutableList<CombatCollisionBody>>()
        for (body in allBodies) {
            buckets.getOrPut(cell(body.x, body.y, cellSize)) { ArrayList() }.add(body)
        }

        val links = HashSet<Pair<Long, Long>>()
        for (source in allBodies) {
            if (!source.canReceiveOrders) continue
            val candidates = sequence {
                val reach = source.radius + maxRadius + 7f
                val xs = ConnectedMapSpatial.mirroredCenters(source.x, reach, wrapWidth, wrapWidth > 0f)
                val ys = ConnectedMapSpatial.mirroredCenters(source.y, reach, wrapHeight, wrapHeight > 0f)
                for (y in ys) for (x in xs) {
                    val c = cell(x, y, cellSize)
                    if (c.x <= Long.MIN_VALUE + 1L || c.x >= Long.MAX_VALUE - 1L ||
                        c.y <= Long.MIN_VALUE + 1L || c.y >= Long.MAX_VALUE - 1L) yieldAll(allBodies)
                    else for (cx in c.x - 1L..c.x + 1L) for (cy in c.y - 1L..c.y + 1L) {
                        buckets[Cell(cx, cy)]?.let { yieldAll(it) }
                    }
                }
            }

            for (candidate in candidates) {
                if (candidate.id == source.id || candidate.collisionLayer != source.collisionLayer) continue
                if (source.interactTargetId == candidate.id || candidate.interactTargetId == source.id) continue
                val broadphaseRange = source.radius + candidate.radius + 7f
                if (abs(NativeMapEdges.offset(source.x - candidate.x, wrapWidth)) > broadphaseRange ||
                    abs(NativeMapEdges.offset(source.y - candidate.y, wrapHeight)) > broadphaseRange
                ) {
                    continue
                }
                links.add(if (source.id < candidate.id) source.id to candidate.id else candidate.id to source.id)
            }
        }
        return links.toSortedSet(compareBy({ it.first }, { it.second }))
    }

    private fun cell(x: Float, y: Float, cellSize: Float) =
        Cell(floor(x / cellSize).toLong(), floor(y / cellSize).toLong())
}
