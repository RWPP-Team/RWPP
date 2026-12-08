/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.core


/** A deterministic connected component of currently tracked simulation objects. */
data class CombatComponent(val id: Long, val epoch: Long, val members: List<Long>, val engaged: Boolean)

/**
 * Tracks current connected components without retaining old links. Call [update] once per
 * authoritative frame with the complete current ID and link sets.
 */
class CombatGroups {
    private val current = HashMap<Long, CombatComponent>()

    // Keep the last issued epoch after a component disappears, so a later component with the
    // same minimum member ID cannot accidentally look like the old component to a client.
    private val lastEpochById = HashMap<Long, Long>()

    fun update(
        ids: Collection<Long>,
        links: Collection<Pair<Long, Long>>,
        combatIds: Set<Long> = emptySet(),
    ): List<CombatComponent> {
        val validIds = ids.asSequence().filter { it > 0 }.toHashSet()
        val parent = HashMap<Long, Long>(validIds.size)
        val size = HashMap<Long, Int>(validIds.size)
        validIds.forEach { id ->
            parent[id] = id
            size[id] = 1
        }

        fun find(start: Long): Long {
            var root = start
            while (parent.getValue(root) != root) root = parent.getValue(root)
            var node = start
            while (node != root) {
                val next = parent.getValue(node)
                parent[node] = root
                node = next
            }
            return root
        }

        links.forEach { (left, right) ->
            if (left <= 0 || right <= 0 || left == right || left !in validIds || right !in validIds) {
                return@forEach
            }
            var leftRoot = find(left)
            var rightRoot = find(right)
            if (leftRoot == rightRoot) return@forEach

            // Union by size keeps both path compression and the overall DSU cost near-linear.
            if (size.getValue(leftRoot) < size.getValue(rightRoot)) {
                val swap = leftRoot
                leftRoot = rightRoot
                rightRoot = swap
            }
            parent[rightRoot] = leftRoot
            size[leftRoot] = size.getValue(leftRoot) + size.getValue(rightRoot)
            size.remove(rightRoot)
        }

        val membersByRoot = HashMap<Long, MutableList<Long>>()
        validIds.forEach { id -> membersByRoot.getOrPut(find(id)) { ArrayList() }.add(id) }

        val next = HashMap<Long, CombatComponent>(membersByRoot.size)
        membersByRoot.values.forEach { members ->
            members.sort()
            val id = members.first()
            val engaged = members.any(combatIds::contains)
            val previous = current[id]
            // Engagement is live metadata. Only a topology change needs a new epoch and a
            // native group baseline; toggling it during firing must not resend every shell.
            val unchanged = previous != null && previous.members == members
            val epoch = when {
                unchanged -> previous.epoch
                previous != null -> Math.addExact(previous.epoch, 1L)
                else -> Math.addExact(lastEpochById[id] ?: 0L, 1L)
            }
            val component = CombatComponent(id, epoch, members.toList(), engaged)
            next[id] = component
            lastEpochById[id] = epoch
        }

        current.clear()
        current.putAll(next)
        return next.values.sortedBy { it.id }
    }

    /** Clears both the current topology and its epoch history. */
    fun clear() {
        current.clear()
        lastEpochById.clear()
    }
}
