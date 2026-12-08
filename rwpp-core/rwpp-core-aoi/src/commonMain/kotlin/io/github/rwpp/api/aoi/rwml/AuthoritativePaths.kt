/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.rwml

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.af
import com.corrodinggames.rts.gameFramework.path.Path
import io.github.rwpp.api.aoi.accessor.OrderableUnitPathAccess
import io.github.rwpp.api.aoi.accessor.hasSolvedNodes
import io.github.rwpp.api.aoi.core.GroupPath
import io.github.rwpp.api.aoi.core.PathPoint
import java.util.IdentityHashMap
import kotlin.math.roundToInt
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** Captures native routes at a frame boundary and publishes the route actually installed on each unit. */
object AuthoritativePaths {
    private const val PATH_POINT_SCALE = 16f
    private const val MAX_PATH_POINTS = 120

    private val ready = IdentityHashMap<OrderableUnit, Path>()
    private val applying = IdentityHashMap<OrderableUnit, Path>()
    private val revisions = HashMap<Long, Long>()
    private val outgoing = ArrayList<GroupPath>()
    private var frameEngine: RWGameEngine? = null
    private var expectedTick = -1L
    private var enabled = false
    private var previousFlowFieldMode: Boolean? = null

    /** Called immediately before the native update that advances the world to [nextTick]. */
    @JvmOverloads
    fun beginFrame(
        engine: RWGameEngine,
        nextTick: Long,
        enabled: Boolean = true,
        releaseCompletedPaths: Boolean = false,
    ) {
        ready.clear()
        applying.clear()
        this.enabled = enabled
        frameEngine = if (enabled) engine else null
        expectedTick = if (enabled) nextTick else -1L

        if (!enabled) {
            restoreFlowFieldMode()
            return
        }

        if (previousFlowFieldMode == null) {
            previousFlowFieldMode = OrderableUnit.PENDING_L
        }
        // PathEngine creates FlowFieldPath when this flag is set; its grid is not in GroupPath.
        OrderableUnit.PENDING_L = false

        for (item in GameUnit.unitList) {
            val unit = item as? OrderableUnit ?: continue
            val path = (unit as OrderableUnitPathAccess).veilPendingPath() ?: continue
            // Snapshot readiness here. A solver completing later in this frame waits until the next one.
            // The protected host journals the route itself, so peers can follow its release tick.
            if (releaseCompletedPaths && !path.releasedForUse && path.hasSolvedNodes()) {
                path.releasedForUse = true
            }
            if (path.getNodes() != null) ready[unit] = path
        }
    }

    /** True when the current native path was ready at the frame boundary and may be consumed now. */
    @JvmStatic
    fun gate(unit: OrderableUnit): Boolean {
        if (!enabled) return true
        val path = (unit as OrderableUnitPathAccess).veilPendingPath() ?: return true
        // The cast above is the mixin contract: without it the authority cannot gate any route.
        val engine = frameEngine ?: return false
        if (engine.simulationTick.toLong() != expectedTick) return false
        val approved = ready.remove(unit) ?: return false
        if (approved !== path) return false
        applying[unit] = approved
        return true
    }

    /** Called at applyPendingPath RETURN; the native unit fields are then the installed route. */
    @JvmStatic
    fun consumed(unit: OrderableUnit) {
        val access = unit as OrderableUnitPathAccess
        if (applying.remove(unit) == null || access.veilPendingPath() != null) return
        val engine = frameEngine ?: return
        val unitId = unit.id
        if (unitId <= 0L) return

        val pathArray = access.veilPathNodes() ?: emptyArray<af>()
        val activeCount = access.veilActivePathCount().coerceIn(0, minOf(MAX_PATH_POINTS, pathArray.size))
        val total = maxOf(activeCount, access.veilPathNodeTotal())
        val truncated = access.veilPathTruncated()
        val points = ArrayList<PathPoint>(activeCount)
        for (index in 0 until activeCount) {
            val nativePoint = requireNotNull(pathArray[index]) { "Native path node $index is missing" }
            val x = nativePoint.a
            val y = nativePoint.b
            require(x.isFinite() && y.isFinite()) { "Native path node is not finite" }
            points += PathPoint((x * PATH_POINT_SCALE).roundToInt(), (y * PATH_POINT_SCALE).roundToInt())
        }

        // Quantize on the authority too, so subsequent simulation uses exactly what peers install.
        points.forEachIndexed { index, point ->
            unit.setPathNode(index, point.x / PATH_POINT_SCALE, point.y / PATH_POINT_SCALE)
        }
        access.veilSetActivePathCount(activeCount)
        access.veilSetPathNodeTotal(total)
        access.veilSetPathTruncated(truncated)

        val previousRevision = revisions[unitId] ?: 0L
        check(previousRevision < Long.MAX_VALUE) { "Path revision overflow for unit $unitId" }
        val revision = previousRevision + 1L
        revisions[unitId] = revision
        outgoing += GroupPath(
            unitId = unitId,
            revision = revision,
            effectiveTick = engine.simulationTick.toLong(),
            nodes = points,
            truncated = truncated,
            total = total,
        )
    }

    fun drain(): List<GroupPath> = outgoing.toList().also { outgoing.clear() }

    fun clear() {
        ready.clear()
        applying.clear()
        revisions.clear()
        outgoing.clear()
        frameEngine = null
        expectedTick = -1L
        enabled = false
        restoreFlowFieldMode()
    }

    private fun restoreFlowFieldMode() {
        previousFlowFieldMode?.let { OrderableUnit.PENDING_L = it }
        previousFlowFieldMode = null
    }
}
