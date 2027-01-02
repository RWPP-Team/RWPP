/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import kotlin.math.ceil
import kotlin.math.min

private const val MIN_UNITS = 2
private const val REFERENCE_UNITS = 50
private const val MAP_SHORT_EDGE_DIVISOR = 128f
private const val NEARBY_GAP_RATIO = 0.25
private const val RETAIN_GAP_RATIO = 0.375
private const val RETAIN_DENSITY_RATIO = 0.75
private const val RETAIN_OVERLAP_RATIO = 0.6
private const val BOX_PADDING_WORLD = 3f

internal fun aeroDenseSelectionReferenceSide(mapWidth: Float, mapHeight: Float): Float =
    minOf(mapWidth, mapHeight) / MAP_SHORT_EDGE_DIVISOR

internal fun aeroDenseSelectionRequiredUnits(width: Float, height: Float, referenceSide: Float): Int =
    ceil(REFERENCE_UNITS * width.toDouble() * height / (referenceSide.toDouble() * referenceSide))
        .toInt().coerceAtLeast(MIN_UNITS)

internal data class AeroDenseSelectionBox(val bounds: Rect, val color: Color, val emphasized: Boolean)

internal class AeroDenseSelectionPlan(
    val boxes: List<AeroDenseSelectionBox>, private val grouped: BooleanArray,
    val denseAreas: List<AeroDenseSelectionBox> = boxes,
) {
    fun contains(markIndex: Int): Boolean = markIndex in grouped.indices && grouped[markIndex]

    companion object {
        val Empty = AeroDenseSelectionPlan(emptyList(), BooleanArray(0))
    }
}

/** Prefer a single outline for each sufficiently dense area; split sparse areas at gaps in the selection. */
internal class AeroDenseSelection {
    private class Point(val index: Int, val mark: AeroSelectionMark) {
        val x get() = mark.center.x
        val y get() = mark.center.y
        val bounds = Rect(mark.center, mark.center).inflate(mark.radius + BOX_PADDING_WORLD)
    }

    private data class Region(val from: Int, val until: Int, val clip: Rect?)

    // A split never separates equal coordinates. Use the point index as a stable tie breaker.
    private fun sortKey(value: Float, index: Int): Long {
        val bits = value.toRawBits()
        val ordered = if (bits < 0) bits xor Int.MAX_VALUE else bits
        return (ordered.toLong() shl 32) or index.toLong()
    }

    fun layout(
        marks: List<AeroSelectionMark>, referenceSide: Float, accent: Color,
        previous: AeroDenseSelectionPlan = AeroDenseSelectionPlan.Empty,
    ): AeroDenseSelectionPlan {
        if (marks.size < MIN_UNITS || !referenceSide.isFinite() || referenceSide <= 0f) return AeroDenseSelectionPlan.Empty
        val points = ArrayList<Point>(marks.size)
        for ((index, mark) in marks.withIndex()) {
            if (mark.center.x.isFinite() && mark.center.y.isFinite() && mark.radius.isFinite() && mark.radius >= 0f) {
                val point = Point(index, mark)
                if (point.bounds.left.isFinite() && point.bounds.top.isFinite() &&
                    point.bounds.right.isFinite() && point.bounds.bottom.isFinite()
                ) points += point
            }
        }
        if (points.size < MIN_UNITS) return AeroDenseSelectionPlan.Empty

        val grouped = BooleanArray(marks.size)
        val boxes = ArrayList<AeroDenseSelectionBox>()
        val suffixEdge = FloatArray(points.size)
        val byX = LongArray(points.size) { sortKey(points[it].x, it) }
        val byY = LongArray(points.size) { sortKey(points[it].y, it) }
        val scratch = LongArray(points.size)
        var sorted = false
        val regions = ArrayDeque<Region>()
        regions.addLast(Region(0, points.size, null))
        while (regions.isNotEmpty()) {
            val (from, until, clip) = regions.removeLast()
            val first = points[byX[from].toInt()]
            var minX = first.bounds.left
            var maxX = first.bounds.right
            var minY = first.bounds.top
            var maxY = first.bounds.bottom
            var left = first.x
            var right = first.x
            var top = first.y
            var bottom = first.y
            for (index in from + 1 until until) {
                val point = points[byX[index].toInt()]
                minX = minOf(minX, point.bounds.left)
                maxX = maxOf(maxX, point.bounds.right)
                minY = minOf(minY, point.bounds.top)
                maxY = maxOf(maxY, point.bounds.bottom)
                left = minOf(left, point.x)
                right = maxOf(right, point.x)
                top = minOf(top, point.y)
                bottom = maxOf(bottom, point.y)
            }
            var bounds = Rect(minX, minY, maxX, maxY)
            if (clip != null) bounds = bounds.intersect(clip)
            val count = until - from
            val required = aeroDenseSelectionRequiredUnits(bounds.width, bounds.height, referenceSide)
            if (count >= required || count >= required * RETAIN_DENSITY_RATIO &&
                previous.denseAreas.any { bounds.matches(it.bounds) }
            ) {
                val firstColor = first.mark.color
                var color = firstColor
                var emphasized = false
                for (index in from until until) {
                    val point = points[byX[index].toInt()]
                    grouped[point.index] = true
                    if (point.mark.color != firstColor) color = accent
                    emphasized = emphasized || point.mark.emphasized
                }
                boxes += AeroDenseSelectionBox(bounds, color, emphasized)
                continue
            }

            // Partition the actual selection, keeping the resulting rectangles on disjoint sides
            // of the cut. Prefer a wider gap, with a weight that avoids repeatedly peeling off one unit.
            if (left == right && top == bottom || count < MIN_UNITS * 2) continue
            val horizontal = right.toDouble() - left >= bottom.toDouble() - top
            if (!sorted) {
                byX.sort()
                byY.sort()
                sorted = true
            }
            val axis = if (horizontal) byX else byY
            var nearEdge = Float.POSITIVE_INFINITY
            for (index in until - 1 downTo from) {
                val footprint = points[axis[index].toInt()].bounds
                nearEdge = minOf(nearEdge, if (horizontal) footprint.left else footprint.top)
                suffixEdge[index] = nearEdge
            }
            var split = -1
            var position = 0f
            var score = 0.0
            var separatesFootprints = false
            var farEdge = Float.NEGATIVE_INFINITY
            for (index in from + 1 until until) {
                val previous = points[axis[index - 1].toInt()]
                farEdge = maxOf(farEdge, if (horizontal) previous.bounds.right else previous.bounds.bottom)
                val before = if (horizontal) previous.x else previous.y
                val next = points[axis[index].toInt()]
                val after = if (horizontal) next.x else next.y
                if (before >= after) continue
                val emptyGap = suffixEdge[index].toDouble() - farEdge
                val separates = emptyGap > 0.0
                if (separatesFootprints && !separates) continue
                val weight = min(index - from, until - index)
                val candidate = (if (separates) emptyGap else after.toDouble() - before) * weight
                if (separatesFootprints == separates && candidate <= score) continue
                split = index
                position = if (separates) ((farEdge.toDouble() + suffixEdge[index]) / 2).toFloat()
                    else ((before.toDouble() + after) / 2).toFloat()
                score = candidate
                separatesFootprints = separates
            }
            if (split < 0) continue
            // Stable partition of the other axis keeps both child ranges sorted.
            // Use the actual split coordinate, not the rounded midpoint of the gap.
            val other = if (horizontal) byY else byX
            val pivot = points[axis[split].toInt()]
            var low = from
            var high = split
            for (i in from until until) {
                val key = other[i]
                val point = points[key.toInt()]
                val before = if (horizontal) point.x < pivot.x else point.y < pivot.y
                scratch[if (before) low++ else high++] = key
            }
            scratch.copyInto(other, from, from, until)
            val afterClip = if (horizontal) bounds.copy(left = position) else bounds.copy(top = position)
            val beforeClip = if (horizontal) bounds.copy(right = position) else bounds.copy(bottom = position)
            if (until - split >= MIN_UNITS) regions.addLast(Region(split, until, afterClip))
            if (split - from >= MIN_UNITS) regions.addLast(Region(from, split, beforeClip))
        }
        if (boxes.isEmpty()) return AeroDenseSelectionPlan.Empty
        val joined = mergeNearby(boxes, referenceSide, accent, previous.boxes)
        if (joined.size < boxes.size) {
            // Joining can enclose a sparse area between the dense parts. It should draw the same
            // single outline as the rest of the joined box, including its hover and team state.
            for (point in points) {
                if (grouped[point.index]) continue
                val index = joined.indexOfFirst { it.bounds.contains(point.mark.center) }
                if (index < 0) continue
                val box = joined[index]
                grouped[point.index] = true
                joined[index] = box.copy(
                    color = if (box.color == point.mark.color) box.color else accent,
                    emphasized = box.emphasized || point.mark.emphasized,
                )
            }
        }
        return AeroDenseSelectionPlan(joined, grouped, boxes)
    }

    /** Join already qualified boxes without running the density test again. */
    private fun mergeNearby(
        boxes: MutableList<AeroDenseSelectionBox>, referenceSide: Float, accent: Color,
        previous: List<AeroDenseSelectionBox>,
    ): MutableList<AeroDenseSelectionBox> {
        if (boxes.size < 2) return boxes
        val maximumGap = referenceSide * NEARBY_GAP_RATIO
        val maximumDistanceSquared = maximumGap * maximumGap
        val retainGap = referenceSide * RETAIN_GAP_RATIO
        val retainDistanceSquared = retainGap * retainGap
        val result = ArrayList<AeroDenseSelectionBox>()
        for (box in boxes) {
            var joined = box
            var index = 0
            while (index < result.size) {
                val other = result[index]
                val distanceSquared = joined.bounds.gapSquared(other.bounds)
                if (distanceSquared > retainDistanceSquared) {
                    index++
                    continue
                }
                val combined = joined.bounds.enclose(other.bounds)
                if (distanceSquared > maximumDistanceSquared && previous.none {
                        it.bounds.contains(joined.bounds.center) && it.bounds.contains(other.bounds.center) &&
                            combined.matches(it.bounds)
                    }
                ) {
                    index++
                    continue
                }
                joined = AeroDenseSelectionBox(
                    combined,
                    if (joined.color == other.color) joined.color else accent,
                    joined.emphasized || other.emphasized,
                )
                result.removeAt(index)
                // The expanded rectangle can reach a box checked before the merge.
                index = 0
            }
            result += joined
        }
        return result
    }
}

private fun Rect.matches(previous: Rect): Boolean {
    if (!overlaps(previous)) return false
    val common = intersect(previous)
    val largerArea = maxOf(width.toDouble() * height, previous.width.toDouble() * previous.height)
    return common.width.toDouble() * common.height >= largerArea * RETAIN_OVERLAP_RATIO
}

private fun Rect.gapSquared(other: Rect): Double {
    val dx = maxOf(0.0, other.left.toDouble() - right, left.toDouble() - other.right)
    val dy = maxOf(0.0, other.top.toDouble() - bottom, top.toDouble() - other.bottom)
    return dx * dx + dy * dy
}

private fun Rect.enclose(other: Rect) = Rect(
    minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom)
)
