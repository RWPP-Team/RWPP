/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import java.util.TreeMap

const val AERO_GROUP_MERGE_RANGE = 56f

val aeroUnitGroupColors = listOf(
    Color(0xff5ad6fa), Color(0xffffa461), Color(0xffa8e36f), Color(0xffea83e7), Color(0xfff4dc6d),
    Color(0xff9e9cfc), Color(0xffff7785), Color(0xff5ce7c2), Color(0xff77a5fb), Color(0xfff1b4c8),
)

data class AeroUnitGroupVisual(val number: Int, val bounds: Rect, val unitCount: Int)

/** Merge actual members near a representative of their own group. A long chain cannot turn
 * into one label: the join distance is always measured from the representative. */
class AeroUnitGroupClusters {
    private class Member(var x: Float, var y: Float, var radius: Float)
    private class Cluster(val seed: Member) {
        var left = seed.x - seed.radius
        var top = seed.y - seed.radius
        var right = seed.x + seed.radius
        var bottom = seed.y + seed.radius
        var count = 1

        fun include(member: Member) {
            left = minOf(left, member.x - member.radius)
            top = minOf(top, member.y - member.radius)
            right = maxOf(right, member.x + member.radius)
            bottom = maxOf(bottom, member.y + member.radius)
            count++
        }
    }

    private class Group {
        val members = ArrayList<Member>()
        var count = 0
        var changed = false
        var visuals: List<AeroUnitGroupVisual> = emptyList()
    }

    private val groups = Array(aeroUnitGroupColors.size) { Group() }
    private val sorted = ArrayList<Member>()
    private val active = ArrayDeque<Cluster>()
    private val byY = TreeMap<Float, Cluster>()
    private var frame: List<AeroUnitGroupVisual> = emptyList()

    fun clear() {
        groups.forEach {
            it.members.clear()
            it.count = 0
            it.changed = false
            it.visuals = emptyList()
        }
        frame = emptyList()
    }

    fun beginFrame() = groups.forEach { it.count = 0 }

    fun add(number: Int, x: Float, y: Float, radius: Float) {
        if (!x.isFinite() || !y.isFinite() || !radius.isFinite()) return
        val group = groups[number - 1]
        val index = group.count++
        val previous = group.members.getOrNull(index)
        if (previous == null) {
            group.members += Member(x, y, radius)
        } else {
            if (previous.x == x && previous.y == y && previous.radius == radius) return
            previous.x = x
            previous.y = y
            previous.radius = radius
        }
        group.changed = true
    }

    fun build(): List<AeroUnitGroupVisual> {
        var changed = false
        for ((index, group) in groups.withIndex()) {
            if (group.members.size > group.count) {
                group.members.subList(group.count, group.members.size).clear()
                group.changed = true
            }
            if (!group.changed) continue
            group.visuals = merge(index + 1, group.members)
            group.changed = false
            changed = true
        }
        if (changed) {
            frame = groups.flatMap { it.visuals }.sortedWith(compareByDescending<AeroUnitGroupVisual> { it.unitCount }
                .thenBy { it.number }.thenBy { it.bounds.left }.thenBy { it.bounds.top })
        }
        return frame
    }

    private fun merge(number: Int, members: List<Member>): List<AeroUnitGroupVisual> {
        sorted.addAll(members)
        sorted.sortWith(compareBy<Member> { it.x }.thenBy { it.y })
        val clusters = ArrayList<Cluster>()
        val range = AERO_GROUP_MERGE_RANGE
        for (member in sorted) {
            while (active.isNotEmpty() && member.x - active.first().seed.x > range) {
                byY.remove(active.removeFirst().seed.y)
            }
            var best: Cluster? = null
            var bestDistance = range * range
            for (cluster in byY.subMap(member.y - range, true, member.y + range, true).values) {
                val dx = member.x - cluster.seed.x
                val dy = member.y - cluster.seed.y
                val distance = dx * dx + dy * dy
                if (distance <= bestDistance) {
                    best = cluster
                    bestDistance = distance
                }
            }
            if (best != null) best.include(member) else {
                val cluster = Cluster(member)
                clusters += cluster
                active.addLast(cluster)
                byY[member.y] = cluster
            }
        }
        sorted.clear()
        active.clear()
        byY.clear()
        return clusters.map { AeroUnitGroupVisual(number, Rect(it.left, it.top, it.right, it.bottom), it.count) }
    }
}
