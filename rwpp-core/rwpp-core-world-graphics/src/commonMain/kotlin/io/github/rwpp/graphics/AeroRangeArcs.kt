/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

data class AeroProjectedRange(val center: Offset, val radius: Float, val bounds: Rect)

private const val TURN = 2 * PI
private const val DEGREES = 180 / PI
private const val FULL_ARC = 4.0
private const val SEAM = -1L

private data class CoveredArc(val start: Double, val end: Double, val startKey: Long, val endKey: Long)
private data class ExposedArc(val bounds: Rect, val start: Float, val sweep: Float, val endKey: Long)

/** Build each outline from the arcs outside all other circles, in world coordinates. A common
 * projection maps those arcs to screen ellipses without changing where they intersect. */
fun aeroExposedRangeContour(circles: List<AeroProjectedRange>): Path? {
    val result = Path()
    if (circles.size == 1) {
        result.addOval(circles.single().bounds)
        return result
    }
    val ordered = circles.sortedBy { it.center.x }
    val maxReach = ordered.maxOf { it.radius }.toDouble() * 2
    val covered = ArrayList<CoveredArc>()
    val exposed = LinkedHashMap<Long, ExposedArc>()
    var firstCandidate = 0
    var afterCandidate = 0
    for ((index, circle) in ordered.withIndex()) {
        covered.clear()
        val x = circle.center.x.toDouble()
        val y = circle.center.y.toDouble()
        val radius = circle.radius.toDouble()
        // The candidate window follows x; work outward from the current circle so neighboring
        // circles can cover it before we visit all the more distant overlaps.
        while (x - ordered[firstCandidate].center.x >= maxReach) firstCandidate++
        while (afterCandidate < ordered.size && ordered[afterCandidate].center.x - x < maxReach) afterCandidate++
        var left = index - 1
        var right = index + 1
        var hidden = false
        while (left >= firstCandidate || right < afterCandidate) {
            val otherIndex = if (right == afterCandidate || left >= firstCandidate && index - left <= right - index) {
                left--
            } else right++
            val other = ordered[otherIndex]
            val dx = other.center.x - x
            val dy = other.center.y - y
            val reach = radius + other.radius
            if (abs(dx) >= reach || abs(dy) >= reach) continue
            val distanceSquared = dx * dx + dy * dy
            val reachSquared = reach * reach
            if (distanceSquared >= reachSquared) continue
            val difference = other.radius - radius
            val differenceSquared = difference * difference
            if (distanceSquared <= differenceSquared) {
                if (difference > 0 || difference == 0.0 && otherIndex < index) {
                    hidden = true
                    break
                }
                continue
            }
            // Compute both actual intersections in the (dx,dy) basis. Sorting their directions
            // on a unit diamond preserves the angular order and defers atan2 to exposed arcs.
            val scale = 0.5 / distanceSquared
            val along = (distanceSquared - difference * reach) * scale
            val across = sqrt((reachSquared - distanceSquared) * (distanceSquared - differenceSquared)) * scale
            val ax = dx * along
            val ay = dy * along
            val bx = dy * across
            val by = dx * across
            val start = arcOrder(ax + bx, ay - by)
            val end = arcOrder(ax - bx, ay + by)
            if (start == end) return null
            val startKey = intersectionKey(index, otherIndex, false)
            val endKey = intersectionKey(index, otherIndex, true)
            if (start < end) {
                cover(covered, start, end, startKey, endKey)
            } else {
                cover(covered, start, FULL_ARC, startKey, SEAM)
                cover(covered, 0.0, end, SEAM, endKey)
            }
            if (covered.size == 1 && covered[0].start == 0.0 && covered[0].end == FULL_ARC) {
                hidden = true
                break
            }
        }
        if (hidden) continue
        if (covered.isEmpty()) {
            result.addOval(circle.bounds)
            continue
        }
        var previous = covered.last()
        for ((arcIndex, arc) in covered.withIndex()) {
            val gap = arc.start - previous.end + if (arcIndex == 0) FULL_ARC else 0.0
            if (gap > 0.0) {
                if (previous.endKey == SEAM || arc.startKey == SEAM) return null
                val startAngle = arcAngle(previous.end)
                val sweep = arcAngle(arc.start) - startAngle + if (arcIndex == 0) TURN else 0.0
                val segment = ExposedArc(
                    circle.bounds, (startAngle * DEGREES).toFloat(), (sweep * DEGREES).toFloat(), arc.startKey,
                )
                if (exposed.put(previous.endKey, segment) != null) return null
            }
            previous = arc
        }
    }

    // Both circles name a shared intersection with the same key. Following the exposed arcs
    // builds closed outer outlines and outlines of holes, with their original winding.
    while (exposed.isNotEmpty()) {
        val first = exposed.keys.first()
        var key = first
        do {
            val arc = exposed.remove(key) ?: return null
            result.arcTo(arc.bounds, arc.start, arc.sweep, forceMoveTo = key == first)
            key = arc.endKey
        } while (key != first)
        result.close()
    }
    return result
}

private fun arcOrder(x: Double, y: Double): Double {
    val normalizedX = x / (abs(x) + abs(y))
    return if (y >= 0.0) 1.0 - normalizedX else 3.0 + normalizedX
}

private fun arcAngle(order: Double): Double {
    if (order <= 2.0) {
        val x = 1.0 - order
        return atan2(1.0 - abs(x), x)
    }
    val x = order - 3.0
    return TURN + atan2(abs(x) - 1.0, x)
}

private fun intersectionKey(index: Int, other: Int, positive: Boolean): Long {
    val first = minOf(index, other).toLong()
    val last = maxOf(index, other).toLong()
    val side = if (positive == (index < other)) 1L else 0L
    return (first shl 32) or (last shl 1) or side
}

/** Maintain the sorted union of blocked intervals. Dense interior circles can stop as soon
 * as that union covers a full turn. */
private fun cover(covered: MutableList<CoveredArc>, start: Double, end: Double, startKey: Long, endKey: Long) {
    var insert = 0
    while (insert < covered.size && covered[insert].end < start) insert++
    if (insert == covered.size || end < covered[insert].start) {
        covered.add(insert, CoveredArc(start, end, startKey, endKey))
        return
    }
    val first = covered[insert]
    if (first.start <= start && first.end >= end) return
    var last = first
    while (insert + 1 < covered.size && covered[insert + 1].start <= end) last = covered.removeAt(insert + 1)
    covered[insert] = CoveredArc(
        minOf(start, first.start), maxOf(end, last.end),
        if (start < first.start) startKey else first.startKey, if (end > last.end) endKey else last.endKey,
    )
}
