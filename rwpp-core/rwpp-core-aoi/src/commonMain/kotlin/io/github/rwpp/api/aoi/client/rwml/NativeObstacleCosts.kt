/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.client.rwml

import android.graphics.Point
import android.graphics.Rect
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** The exact building data MapCosts.rebuildUnitBlocked uses for each movement type. */
internal data class BuildingObstacle(
    val id: Long,
    val tileX: Int,
    val tileY: Int,
    val footprint: FootprintBounds,
    val constructionFootprint: FootprintBounds,
)

internal data class FootprintBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object {
        fun from(rect: Rect) = FootprintBounds(rect.left, rect.top, rect.right, rect.bottom)
    }
}

/** Pure topology comparison used by the runtime tracker and its unit tests. */
internal class BuildingObstacleTracker {
    private data class GridFootprint(
        val tileX: Int,
        val tileY: Int,
        val footprint: FootprintBounds,
        val constructionFootprint: FootprintBounds,
    )

    private val byId = HashMap<Long, BuildingObstacle>()

    fun replace(next: Collection<BuildingObstacle>): Boolean {
        val replacement = next.associateBy { it.id }
        require(replacement.size == next.size) { "Duplicate unit id in building obstacle snapshot" }
        val changed = !sameGridTopology(byId.values, replacement.values)
        byId.clear()
        byId.putAll(replacement)
        return changed
    }

    fun contains(id: Long): Boolean = id in byId

    fun matches(obstacle: BuildingObstacle): Boolean = byId[obstacle.id] == obstacle

    fun forget(id: Long): Boolean = byId.remove(id) != null

    fun clear() = byId.clear()

    private fun sameGridTopology(left: Collection<BuildingObstacle>, right: Collection<BuildingObstacle>): Boolean {
        if (left.size != right.size) return false
        val counts = HashMap<GridFootprint, Int>()
        left.forEach { obstacle ->
            val key = obstacle.gridFootprint()
            counts[key] = (counts[key] ?: 0) + 1
        }
        right.forEach { obstacle ->
            val key = obstacle.gridFootprint()
            val count = counts[key] ?: return false
            if (count == 1) counts.remove(key) else counts[key] = count - 1
        }
        return counts.isEmpty()
    }

    private fun BuildingObstacle.gridFootprint() = GridFootprint(tileX, tileY, footprint, constructionFootprint)
}

/**
 * Keeps the client's native path obstacle grid in step with its admitted buildings.
 * A scan is cheap compared with rebuilding MapCosts; the expensive update runs only after
 * a building enters, leaves, changes occupied tile, or changes either native footprint.
 */
internal object NativeObstacleCosts {
    private val tracker = BuildingObstacleTracker()
    private var initialized = false
    private var dirty = false
    private var forceRebuild = false
    private var knownUnitCount = -1
    var rebuildCount = 0L
        private set

    fun initialize(engine: RWGameEngine) {
        if (initialized) return
        initialized = true
        knownUnitCount = GameUnit.unitList.size
        // The map grids may predate projection/admission, even if there are no buildings.
        dirty = true
        forceRebuild = true
        flush(engine)
    }

    /** Reconcile a restore or other mutation whose complete current topology is authoritative. */
    fun synchronize(engine: RWGameEngine) {
        if (!initialized) {
            initialize(engine)
            return
        }
        dirty = true
        flush(engine)
    }

    /** New or removed native units are the only changes not observed from a unit update. */
    fun synchronizeIfUnitCountChanged(engine: RWGameEngine) {
        if (!initialized || GameUnit.unitList.size != knownUnitCount) synchronize(engine)
    }

    fun observe(engine: RWGameEngine, unit: GameUnit) {
        if (!initialized) return
        val obstacle = footprint(engine, unit)
        dirty = if (obstacle == null) {
            tracker.contains(unit.id) || dirty
        } else {
            !tracker.matches(obstacle) || dirty
        }
    }

    fun rekey(engine: RWGameEngine, oldId: Long, unit: GameUnit) {
        if (!initialized) return
        if (oldId != unit.id || tracker.contains(oldId)) dirty = true
        observe(engine, unit)
    }

    fun forget(unit: GameUnit) {
        if (initialized) dirty = tracker.contains(unit.id) || dirty
    }

    fun flush(engine: RWGameEngine) {
        if (!initialized || !dirty) return
        val changed = tracker.replace(currentBuildings(engine))
        knownUnitCount = GameUnit.unitList.size
        if (changed || forceRebuild) {
            engine.pathEngine.updateUnitCosts(null)
            rebuildCount++
        }
        forceRebuild = false
        dirty = false
    }

    fun clear() {
        tracker.clear()
        initialized = false
        dirty = false
        forceRebuild = false
        knownUnitCount = -1
        rebuildCount = 0L
    }

    private fun currentBuildings(engine: RWGameEngine): List<BuildingObstacle> = GameUnit.unitList.asSequence()
        .filterIsInstance<GameUnit>()
        .mapNotNull { footprint(engine, it) }
        .toList()

    private fun footprint(engine: RWGameEngine, unit: GameUnit): BuildingObstacle? {
        if (unit.dead || unit.removed || !unit.isBuilding) return null
        val position = Point()
        unit.getMinimapPosition(engine.map, position)
        return BuildingObstacle(
            unit.id,
            position.x,
            position.y,
            FootprintBounds.from(requireNotNull(unit.footprint)),
            FootprintBounds.from(requireNotNull(unit.constructionFootprint)),
        )
    }
}
