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
import kotlin.math.sqrt

internal data class CombatAreaBody(
    val id: Long,
    val x: Float,
    val y: Float,
    val radius: Float,
    val height: Float,
    val teamId: Int,
    val airUnit: Boolean,
    val transported: Boolean,
)

internal data class CombatAreaCenter(val x: Float, val y: Float, val hitHeight: Float)

/** One currently active projectile damage envelope; it has no history or retained membership. */
internal data class CombatAreaZone(
    val sourceId: Long?,
    val centers: List<CombatAreaCenter>,
    val radius: Float,
    val radiusFromUnitEdge: Boolean,
    val edgeSearchExtra: Float = 150f,
    val ignoreUnitsCloserThan: Float = -1f,
    /** Null allows every team; otherwise this is the set passing Projectile.tryAreaDamageUnit. */
    val eligibleTeamIds: Set<Int>? = null,
    val hitUnderwater: Boolean = false,
    val requireAirLandMatch: Boolean = true,
    val hitAirAndLandAtSameTime: Boolean = false,
    val excludedUnitIds: Set<Long> = emptySet(),
)

internal data class CombatAreaClosure(val links: Set<Pair<Long, Long>>, val combatIds: Set<Long>)

/**
 * Spatially links only units that a live projectile's area effect can currently reach.
 * The query mirrors Projectile.applyAreaDamage/tryAreaDamageUnit and rebuilds from the
 * current projectile set each snapshot, so a removed shell leaves no historical edge.
 */
internal object CombatAreaInterest {
    private data class Cell(val x: Long, val y: Long)

    fun resolve(bodies: Collection<CombatAreaBody>, zones: Collection<CombatAreaZone>,
                wrapWidth: Float = 0f, wrapHeight: Float = 0f): CombatAreaClosure {
        val byId = bodies.asSequence()
            .filter {
                it.id > 0L && it.x.isFinite() && it.y.isFinite() &&
                    it.radius.isFinite() && it.radius >= 0f && it.height.isFinite()
            }
            .groupBy { it.id }
            .filterValues { it.size == 1 }
            .mapValues { it.value.single() }
        if (byId.isEmpty() || zones.isEmpty()) return CombatAreaClosure(emptySet(), emptySet())

        val bodyList = byId.values.sortedBy { it.id }
        val cellSize = max(64f, (bodyList.maxOfOrNull { it.radius } ?: 0f) * 2f + 8f)
        val buckets = HashMap<Cell, MutableList<CombatAreaBody>>()
        for (body in bodyList) {
            buckets.getOrPut(cell(body.x, body.y, cellSize)) { ArrayList() }.add(body)
        }

        val links = HashSet<Pair<Long, Long>>()
        val combatIds = HashSet<Long>()
        for (zone in zones) {
            if (!zone.radius.isFinite() || zone.radius < 0f ||
                !zone.edgeSearchExtra.isFinite() || zone.edgeSearchExtra < 0f
            ) {
                continue
            }
            val centers = zone.centers.filter { it.x.isFinite() && it.y.isFinite() && it.hitHeight.isFinite() }
            if (centers.isEmpty()) continue

            val affectedIds = HashSet<Long>()
            val queryReach = zone.radius + if (zone.radiusFromUnitEdge) zone.edgeSearchExtra else 0f
            if (!queryReach.isFinite()) continue

            for (center in centers.asSequence().flatMap { center ->
                if (wrapWidth == 0f && wrapHeight == 0f) sequenceOf(center)
                else sequence {
                    val xs = ConnectedMapSpatial.mirroredCenters(center.x, queryReach, wrapWidth, wrapWidth > 0f)
                    val ys = ConnectedMapSpatial.mirroredCenters(center.y, queryReach, wrapHeight, wrapHeight > 0f)
                    for (y in ys) for (x in xs) yield(center.copy(x = x, y = y))
                }
            }) {
                for (body in candidates(center, queryReach, cellSize, bodyList, buckets)) {
                    if (abs(body.x - center.x) > queryReach || abs(body.y - center.y) > queryReach) continue
                    if (body.id in zone.excludedUnitIds) continue
                    if (zone.eligibleTeamIds != null && body.teamId !in zone.eligibleTeamIds) continue
                    if (body.transported) continue
                    if (body.height < -5f && center.hitHeight >= -2f && !zone.hitUnderwater) continue
                    if (zone.requireAirLandMatch) {
                        if (body.airUnit != (center.hitHeight >= 5f)) continue
                    } else if (!zone.hitAirAndLandAtSameTime && body.airUnit) {
                        continue
                    }

                    val dx = NativeMapEdges.offset(body.x - center.x, wrapWidth)
                    val dy = NativeMapEdges.offset(body.y - center.y, wrapHeight)
                    val distance = sqrt(dx * dx + dy * dy)
                    val effectDistance = if (zone.radiusFromUnitEdge) {
                        max(0f, distance - body.radius)
                    } else {
                        distance
                    }
                    if (effectDistance > zone.radius || effectDistance < zone.ignoreUnitsCloserThan) continue
                    affectedIds.add(body.id)
                }
            }

            if (affectedIds.isEmpty()) continue
            val affected = affectedIds.sorted()
            val sourceId = zone.sourceId?.takeIf { it > 0L && it in byId }
            if (sourceId != null) {
                combatIds.add(sourceId)
                combatIds.addAll(affected)
                for (id in affected) addLink(links, sourceId, id)
            } else {
                combatIds.addAll(affected)
                val first = affected.first()
                for (index in 1 until affected.size) addLink(links, first, affected[index])
            }
        }

        return CombatAreaClosure(
            links = LinkedHashSet(links.sortedWith(compareBy({ it.first }, { it.second }))),
            combatIds = combatIds.toSortedSet(),
        )
    }

    private fun candidates(
        center: CombatAreaCenter,
        reach: Float,
        cellSize: Float,
        allBodies: List<CombatAreaBody>,
        buckets: Map<Cell, List<CombatAreaBody>>,
    ): Sequence<CombatAreaBody> {
        val lowX = floor((center.x - reach) / cellSize).toLong()
        val highX = floor((center.x + reach) / cellSize).toLong()
        val lowY = floor((center.y - reach) / cellSize).toLong()
        val highY = floor((center.y + reach) / cellSize).toLong()
        if (lowX == Long.MIN_VALUE || highX == Long.MAX_VALUE ||
            lowY == Long.MIN_VALUE || highY == Long.MAX_VALUE
        ) {
            return allBodies.asSequence()
        }
        val width = highX - lowX + 1L
        val height = highY - lowY + 1L
        val budget = max(1L, allBodies.size.toLong() * 2L)
        if (width <= 0L || height <= 0L || width > budget / height) return allBodies.asSequence()

        return sequence {
            var x = lowX
            while (x <= highX) {
                var y = lowY
                while (y <= highY) {
                    buckets[Cell(x, y)]?.let { yieldAll(it) }
                    y++
                }
                x++
            }
        }
    }

    private fun cell(x: Float, y: Float, cellSize: Float) =
        Cell(floor(x / cellSize).toLong(), floor(y / cellSize).toLong())


    private fun addLink(links: MutableSet<Pair<Long, Long>>, left: Long, right: Long) {
        if (left == right) return
        links.add(if (left < right) left to right else right to left)
    }
}
