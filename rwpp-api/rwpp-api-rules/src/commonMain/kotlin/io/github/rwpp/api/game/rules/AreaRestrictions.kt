package io.github.rwpp.api.game.rules

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.event.EventOwner
import kotlin.math.floor

/** Simulation policies are additive. On lockstep games register the same policy on every peer. */
object AreaRestrictions {
    interface Policy {
        /** World-space footprint; touching an edge is not an overlap. */
        fun blocksBuilding(team: Int, left: Float, top: Float, right: Float, bottom: Float): Boolean = false
        /** World-space movement segment. Implementations may allow units already inside to exit. */
        fun blocksMovement(team: Int, fromX: Float, fromY: Float, toX: Float, toY: Float): Boolean = false
    }

    @Volatile private var entries: List<Entry> = emptyList()
    private class Entry(val policy: Policy)

    @Synchronized
    fun register(policy: Policy, owner: EventOwner? = null): AutoCloseable {
        val entry = Entry(policy)
        entries = entries + entry
        val registration = AutoCloseable { synchronized(this) { entries = entries - entry } }
        return owner?.own(registration) ?: registration
    }

    fun blocksBuilding(team: Int, left: Float, top: Float, right: Float, bottom: Float): Boolean {
        val list = entries
        for (i in list.indices) {
            if (list[i].policy.blocksBuilding(team, left, top, right, bottom)) return true
        }
        return false
    }

    fun blocksMovement(team: Int, fromX: Float, fromY: Float, toX: Float, toY: Float): Boolean {
        val list = entries
        for (i in list.indices) {
            if (list[i].policy.blocksMovement(team, fromX, fromY, toX, toY)) return true
        }
        return false
    }

    fun blocksNativePlacement(unit: OrderableUnit, team: Int): Boolean {
        if (entries.isEmpty()) return false
        val map = GameEngine.getInstance()?.map ?: return false
        val footprint = unit.getConstructionFootprint() ?: return false
        val x = floor((unit.x - map.halfTileWidth + 1f) * map.inverseTileWidth) * map.tileWidth
        val y = floor((unit.y - map.halfTileHeight + 1f) * map.inverseTileHeight) * map.tileHeight
        return blocksBuilding(team, x + footprint.left * map.tileWidth, y + footprint.top * map.tileHeight,
            x + (footprint.right + 1) * map.tileWidth, y + (footprint.bottom + 1) * map.tileHeight)
    }

    private val units = ArrayList<OrderableUnit>()
    private var positions = FloatArray(0)

    fun beforeTick() {
        units.clear()
        if (entries.isEmpty()) return
        val live = GameUnit.unitList
        for (i in 0 until live.size) {
            val unit = live[i] as? OrderableUnit ?: continue
            if (!unit.dead && !unit.isBuilding()) units.add(unit)
        }
        if (positions.size / 2 < units.size) positions = FloatArray(maxOf(positions.size * 2, units.size * 2))
        for (i in units.indices) {
            val unit = units[i]
            positions[2 * i] = unit.x
            positions[2 * i + 1] = unit.y
        }
    }

    fun afterTick() {
        for (i in units.indices) {
            val unit = units[i]
            if (unit.dead) continue
            val team = unit.team?.teamId ?: continue
            val x = positions[2 * i]
            val y = positions[2 * i + 1]
            if ((x != unit.x || y != unit.y) && blocksMovement(team, x, y, unit.x, unit.y)) {
                val canSlideX = !blocksMovement(team, x, y, unit.x, y)
                val canSlideY = !blocksMovement(team, x, y, x, unit.y)
                when {
                    canSlideX -> unit.setPosition(unit.x, y)
                    canSlideY -> unit.setPosition(x, unit.y)
                    else -> unit.setPosition(x, y)
                }
            }
        }
        units.clear()
    }
}
