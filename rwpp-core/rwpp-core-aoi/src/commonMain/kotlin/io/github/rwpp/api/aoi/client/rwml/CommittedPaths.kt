/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.GameObject
import com.corrodinggames.rts.gameFramework.path.Path
import io.github.rwpp.api.aoi.accessor.OrderableUnitPathAccess
import io.github.rwpp.api.aoi.accessor.hasSolvedNodes
import io.github.rwpp.api.aoi.core.GroupPath
import java.util.Collections
import java.util.IdentityHashMap
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** Installs host-selected path nodes when native reaches applyPendingPath during a committed tick. */
object CommittedPaths {
    private const val PATH_POINT_SCALE = 16f
    private const val MAX_PATH_POINTS = 120

    private val lastRevision = HashMap<Long, Long>()
    private val staged = IdentityHashMap<OrderableUnit, GroupPath>()
    private var speculativeUnits: Set<Long> = emptySet()
    private val indexedUnits = Collections.newSetFromMap(IdentityHashMap<OrderableUnit, Boolean>())
    private val indexedPathByUnit = IdentityHashMap<OrderableUnit, Path>()
    private val indexedUnitsByPath = IdentityHashMap<Path, MutableSet<OrderableUnit>>()
    private var pathOwnersIndexed = false
    private var indexedUnitListSize = -1

    @Volatile
    var active: Boolean = false
        private set

    var applied: Long = 0L
        private set

    val appliedCount: Long get() = applied

    var unconsumed: Long = 0L
        private set

    /** Stages this tick's routes and makes sure native update reaches applyPendingPath. */
    fun beginFrame(
        paths: List<GroupPath>,
        tick: Long,
        units: Collection<OrderableUnit>,
        speculativeUnits: Set<Long> = emptySet(),
    ) {
        check(!active)
        try {
            require(tick >= 0L)
            val selected = paths.asSequence()
                .filter { it.effectiveTick == tick }
                .sortedBy { it.unitId }
                .toList()
            val pathIds = HashSet<Long>()
            selected.forEach { path ->
                require(path.unitId > 0L && path.revision >= 0L)
                require(pathIds.add(path.unitId))
                require(
                    path.nodes.size <= MAX_PATH_POINTS && path.total >= path.nodes.size &&
                        (path.truncated || path.total == path.nodes.size),
                )
            }
            val unitsById = if (selected.isEmpty()) emptyMap() else units.associateBy { it.id }
            val nextStage = IdentityHashMap<OrderableUnit, GroupPath>()
            selected.forEach { path ->
                val unit = unitsById[path.unitId] ?: return@forEach
                if (path.revision <= (lastRevision[path.unitId] ?: -1L)) return@forEach
                nextStage[unit] = path
            }

            nextStage.keys.forEach(::ensurePendingPath)
            staged.clear()
            staged.putAll(nextStage)
            this.speculativeUnits = speculativeUnits
            clearPendingPathIndex()
            active = true
        } catch (failure: Throwable) {
            staged.clear()
            active = false
            throw failure
        }
    }

    fun prepareForUpdate() {
        // A same-frame order can clear the old pending query after beginFrame staged its route.
        // Re-establish the native consumption sentinel after dispatch, without starting a solver.
        if (active) staged.keys.forEach(::ensurePendingPath)
    }

    /** Snapshot after command dispatch and unit-list publication, before unit updates begin. */
    fun snapshotPendingPathOwners() {
        // Most committed frames carry no new route. Keep the O(units) owner snapshot limited to
        // frames that can actually replace a pending query.
        if (!active || staged.isEmpty()) return
        clearPendingPathIndex()
        for (item in GameUnit.unitList) {
            val unit = item as? OrderableUnit ?: continue
            if (!unit.removed) trackPendingPath(unit)
        }
        staged.keys.forEach { if (!it.removed) trackPendingPath(it) }
        indexedUnitListSize = GameUnit.unitList.size
        pathOwnersIndexed = true
    }

    /** Refresh a unit after native update; it can clear or replace its pending query. */
    fun refreshPendingPath(unit: OrderableUnit) {
        if (!active || !pathOwnersIndexed) return
        trackPendingPath(unit)
    }

    /** True when the native worker's result must be replaced or suppressed. */
    fun intercept(unit: OrderableUnit): Boolean {
        if (!active) return false
        val path = staged[unit]
        if (path == null) {
            if (unit.id !in speculativeUnits) return true
            val pending = (unit as OrderableUnitPathAccess).veilPendingPath() ?: return true
            // The native lockstep release timer is unnecessary for a rollback-safe local route.
            if (!pending.hasSolvedNodes()) return true
            pending.releasedForUse = true
            return false
        }
        if (path.revision <= (lastRevision[path.unitId] ?: -1L)) {
            staged.remove(unit)
            return true
        }
        install(unit, path)
        staged.remove(unit)
        lastRevision[path.unitId] = path.revision
        applied++
        return true
    }

    private fun ensurePendingPath(unit: OrderableUnit) {
        val access = unit as OrderableUnitPathAccess
        if (access.veilPendingPath() == null) {
            // This sentinel is not submitted to PathEngine; it only enters native's apply point.
            access.veilSetPendingPath(Path(GameEngine.getInstance().pathEngine, false))
        }
    }

    private fun install(unit: OrderableUnit, path: GroupPath) {
        val access = unit as OrderableUnitPathAccess
        cancelPendingPath(unit)
        unit.flowFieldFollower = null

        // Match the native applyPendingPath reset, then install the authority's quantized values.
        access.veilSetActivePathCount(0)
        access.veilSetPathNodeTotal(0)
        access.veilSetPathTruncated(false)
        path.nodes.forEachIndexed { index, point ->
            unit.setPathNode(index, point.x / PATH_POINT_SCALE, point.y / PATH_POINT_SCALE)
        }
        access.veilSetActivePathCount(path.nodes.size)
        access.veilSetPathNodeTotal(maxOf(path.total, path.nodes.size))
        access.veilSetPathTruncated(path.truncated)
        if (path.nodes.size == 1) {
            access.veilSetPathRetryCount((access.veilPathRetryCount() + 1).toByte())
        }
    }

    private fun cancelPendingPath(unit: OrderableUnit) {
        val access = unit as OrderableUnitPathAccess
        val path = access.veilPendingPath()
        if (path != null) {
            val sharedPending = Collections.newSetFromMap(IdentityHashMap<Path, Boolean>())
            if (hasOtherPendingOwner(unit, path)) sharedPending.add(path)
            NativePathMaintenance.abandon(GameEngine.getInstance().pathEngine, path, sharedPending)
        }
        access.veilSetPendingPath(null)
        refreshPendingPath(unit)
    }

    private fun hasOtherPendingOwner(unit: OrderableUnit, path: Path): Boolean {
        if (!pathOwnersIndexed) return scanOtherPendingOwner(unit, path)

        // New units are normally published before the snapshot, and same-frame births are
        // tracked after their parent update. A list-size change is the conservative fallback
        // for any other native mutation that could have introduced an unindexed owner.
        if (GameUnit.unitList.size != indexedUnitListSize) rebuildPendingPathIndex()
        trackPendingPath(unit)
        val owners = indexedUnitsByPath[path] ?: return false
        return owners.any { other ->
            other !== unit && !other.removed &&
                (other as OrderableUnitPathAccess).veilPendingPath() === path
        }
    }

    private fun scanOtherPendingOwner(unit: OrderableUnit, path: Path): Boolean =
        GameObject.fastGameObjectList.toList().asSequence()
            .filterIsInstance<OrderableUnit>()
            .any { other ->
                other !== unit && !other.removed &&
                    (other as OrderableUnitPathAccess).veilPendingPath() === path
            }

    private fun rebuildPendingPathIndex() {
        val previouslyTracked = indexedUnits.toList()
        clearPendingPathIndex()
        for (item in GameUnit.unitList) {
            val unit = item as? OrderableUnit ?: continue
            if (!unit.removed) trackPendingPath(unit)
        }
        // Retain live same-frame births that are not in Unit.unitList until deferred publication.
        previouslyTracked.forEach { if (!it.removed) trackPendingPath(it) }
        staged.keys.forEach { if (!it.removed) trackPendingPath(it) }
        indexedUnitListSize = GameUnit.unitList.size
        pathOwnersIndexed = true
    }

    private fun trackPendingPath(unit: OrderableUnit) {
        if (unit.removed) {
            forgetPendingPath(unit)
            return
        }
        val next = (unit as OrderableUnitPathAccess).veilPendingPath()
        val wasIndexed = indexedUnits.add(unit)
        val previous = indexedPathByUnit[unit]
        if (wasIndexed || previous !== next) {
            previous?.let { oldPath ->
                val owners = indexedUnitsByPath[oldPath] ?: return@let
                owners.remove(unit)
                if (owners.isEmpty()) indexedUnitsByPath.remove(oldPath)
            }
            if (next == null) {
                indexedPathByUnit.remove(unit)
            } else {
                indexedPathByUnit[unit] = next
                indexedUnitsByPath.getOrPut(next) {
                    Collections.newSetFromMap(IdentityHashMap())
                }.add(unit)
            }
        }
    }

    private fun forgetPendingPath(unit: OrderableUnit) {
        if (!indexedUnits.remove(unit)) return
        indexedPathByUnit.remove(unit)?.let { oldPath ->
            val owners = indexedUnitsByPath[oldPath] ?: return@let
            owners.remove(unit)
            if (owners.isEmpty()) indexedUnitsByPath.remove(oldPath)
        }
    }

    private fun clearPendingPathIndex() {
        indexedUnits.clear()
        indexedPathByUnit.clear()
        indexedUnitsByPath.clear()
        pathOwnersIndexed = false
        indexedUnitListSize = -1
    }

    fun endFrame() {
        staged.keys.forEach { unit ->
            if (!unit.removed) unconsumed++
        }
        staged.clear()
        speculativeUnits = emptySet()
        active = false
        clearPendingPathIndex()
    }

    /** Allows authoritative journal replay to reapply older routes for only the rewound units. */
    fun rewind(unitIds: Collection<Long>) {
        unitIds.forEach(lastRevision::remove)
    }

    /** Allows a full rollback restore to replay any earlier revision at the same simulation tick. */
    fun rewind() {
        lastRevision.clear()
    }

    fun clear() {
        active = false
        speculativeUnits = emptySet()
        staged.clear()
        clearPendingPathIndex()
        lastRevision.clear()
        applied = 0L
        unconsumed = 0L
    }
}
