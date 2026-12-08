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
        val byId = bodies.asSequence()
            .filter {
                it.id > 0L && it.x.isFinite() && it.y.isFinite() &&
                    it.radius.isFinite() && it.radius >= 0f && it.collisionLayer >= 0
            }
            .groupBy { it.id }
            .filterValues { it.size == 1 }
            .mapValues { it.value.single() }
        if (byId.isEmpty()) return emptySet()

        val allBodies = byId.values.sortedBy { it.id }
        // Keep the maximum current geometric envelope between scans. Transient dirty flags
        // and +5/+7 scan phases must not split and rebuild an otherwise unchanged group.
        val sources = allBodies.filter { it.canReceiveOrders }
        if (sources.isEmpty()) return emptySet()

        // A collision pair's broadphase range is at most 2 * maxRadius + 7, so every
        // candidate lies in the source's cell or one of its eight adjacent cells.
        val maxRadius = allBodies.maxOf { it.radius }
        val cellSize = max(64f, maxRadius * 2f + 8f)
        val buckets = HashMap<Cell, MutableList<CombatCollisionBody>>()
        for (body in allBodies) {
            buckets.getOrPut(cell(body.x, body.y, cellSize)) { ArrayList() }.add(body)
        }

        val links = HashSet<Pair<Long, Long>>()
        for (source in sources) {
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
