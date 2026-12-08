/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.core.GroupBirth
import java.util.ArrayDeque

/**
 * Keeps the authorized parentage of native objects born in committed group frames.
 *
 * This class only answers which already-present native objects belong to a group
 * simulation. It never creates objects or advances them; the caller owns the stable,
 * once-per-frame update loop.
 */
class EffectEmitterLineage {
    private data class BirthRecord(val parentId: Long, val tick: Long)

    private val parentByChild = LinkedHashMap<Long, Long>()
    private val reportedBirthByChild = HashMap<Long, BirthRecord>()
    private val birthTickByChild = HashMap<Long, Long>()
    private val ambiguousChildren = HashSet<Long>()

    /**
     * Adds births received in committed frames. Repeated identical records are
     * idempotent. Conflicting parents for one simulation ID fail closed.
     */
    fun acceptBirths(births: Iterable<GroupBirth>) {
        acceptBirths(Long.MIN_VALUE, births)
    }

    fun acceptBirths(births: Iterable<GroupBirth>, tick: Long) {
        acceptBirths(tick, births)
    }

    /** Records births with their committed tick so replay cannot step future emitters. */
    fun acceptBirths(tick: Long, births: Iterable<GroupBirth>) {
        val parentsInBatch = HashMap<Long, Long>()
        val conflictingInBatch = HashSet<Long>()

        for ((parentId, ordinal, simulationId) in births) {
            if (parentId < 0L || ordinal < 0 || simulationId <= 0L) continue
            if (parentId == simulationId) continue

            val previous = parentsInBatch[simulationId]
            if (previous == null) {
                parentsInBatch[simulationId] = parentId
            } else if (previous != parentId) {
                conflictingInBatch.add(simulationId)
            }
        }

        for (child in conflictingInBatch) {
            markAmbiguous(child, tick)
        }

        for ((child, parent) in parentsInBatch) {
            if (child in conflictingInBatch || child in ambiguousChildren) continue

            val previous = reportedBirthByChild[child]
            if (previous != null) {
                if (previous.parentId != parent || previous.tick != tick) {
                    markAmbiguous(child, maxOf(previous.tick, tick))
                }
                // A repeated record must not undo a compacted live lineage edge.
                continue
            }

            val previousTick = birthTickByChild[child]
            if (previousTick != null && previousTick != tick) {
                markAmbiguous(child, maxOf(previousTick, tick))
                continue
            }

            reportedBirthByChild[child] = BirthRecord(parent, tick)
            birthTickByChild[child] = tick
            if (parent > 0L) parentByChild[child] = parent
            // A global parent is recorded for conflict detection, but creates no edge.
        }
    }

    /**
     * Returns whether [origin] is a member of the supplied component or descends
     * from one through births already accepted by [acceptBirths].
     */
    fun allow(root: Long, component: Collection<Long>, origin: Long): Boolean =
        allow(root, component, origin, Long.MAX_VALUE)

    /** Tick-aware form used while replaying a historical component frame. */
    fun allow(root: Long, component: Collection<Long>, origin: Long, tick: Long): Boolean {
        if (root <= 0L || origin <= 0L) return false

        val members = component
        if (root !in members) return false

        val visited = HashSet<Long>()
        var current = origin
        while (current > 0L && visited.add(current)) {
            if (birthTickByChild[current]?.let { it > tick } == true) return false
            if (current in members) return true
            if (current in ambiguousChildren) return false
            current = parentByChild[current] ?: return false
        }
        return false
    }

    /**
     * Retains lineages reachable from currently admitted native unit IDs and
     * returns known born IDs that no longer belong to any admitted lineage.
     * The caller can intersect this set with its native object snapshot before
     * destroying stale emitters or unregistered born units.
     */
    fun retire(admitted: Collection<Long>): Set<Long> = retireInternal(admitted, null)

    /**
     * Also compacts dead intermediate nodes using the current native object IDs.
     * Living descendants are reparented to their nearest living ancestor or
     * admitted unit, so a destroyed projectile does not sever a living emitter's
     * authorized lineage.
     */
    fun retire(admitted: Collection<Long>, liveIds: Set<Long>): Set<Long> = retireInternal(admitted, liveIds)

    fun clear() {
        parentByChild.clear()
        reportedBirthByChild.clear()
        birthTickByChild.clear()
        ambiguousChildren.clear()
    }

    private fun retireInternal(admittedInput: Collection<Long>, liveIds: Set<Long>?): Set<Long> {
        val admitted = admittedInput.asSequence().filter { it > 0L }.toHashSet()
        val childrenByParent = HashMap<Long, MutableList<Long>>()
        for ((child, parent) in parentByChild) {
            if (child !in ambiguousChildren) {
                childrenByParent.getOrPut(parent) { ArrayList() }.add(child)
            }
        }

        val reachable = HashSet<Long>()
        val pending = ArrayDeque<Long>()
        for (root in admitted) {
            if (reachable.add(root)) pending.addLast(root)
        }
        while (pending.isNotEmpty()) {
            val parent = pending.removeFirst()
            for (child in childrenByParent[parent].orEmpty()) {
                if (reachable.add(child)) pending.addLast(child)
            }
        }

        val knownBirthIds = HashSet<Long>().apply {
            addAll(parentByChild.keys)
            addAll(reportedBirthByChild.keys)
            addAll(ambiguousChildren)
        }
        val stale = knownBirthIds.asSequence()
            .filter { it !in reachable && (liveIds == null || it in liveIds) }
            .toSortedSet()

        val retainedParents = LinkedHashMap<Long, Long>()
        if (liveIds == null) {
            for ((child, parent) in parentByChild) {
                if (child in reachable && parent in reachable && child !in admitted) {
                    retainedParents[child] = parent
                }
            }
        } else {
            for (child in parentByChild.keys) {
                if (child !in reachable || child !in liveIds || child in admitted) continue

                var ancestor = parentByChild[child] ?: continue
                val visited = HashSet<Long>()
                while (ancestor > 0L && visited.add(ancestor)) {
                    if (ancestor in admitted || ancestor in liveIds) {
                        retainedParents[child] = ancestor
                        break
                    }
                    ancestor = parentByChild[ancestor] ?: break
                }
            }
        }

        parentByChild.clear()
        parentByChild.putAll(retainedParents)

        if (liveIds == null) {
            reportedBirthByChild.keys.retainAll(reachable)
        } else {
            reportedBirthByChild.keys.retainAll(liveIds + admitted)
        }
        if (liveIds == null) {
            ambiguousChildren.retainAll(reachable)
        } else {
            ambiguousChildren.retainAll(liveIds + admitted)
        }
        birthTickByChild.keys.retainAll(reportedBirthByChild.keys + admitted + ambiguousChildren)

        return stale
    }

    private fun markAmbiguous(child: Long, tick: Long) {
        ambiguousChildren.add(child)
        parentByChild.remove(child)
        reportedBirthByChild.remove(child)
        val previousTick = birthTickByChild[child]
        birthTickByChild[child] = if (previousTick == null) tick else maxOf(previousTick, tick)
    }
}
