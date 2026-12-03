package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.units.search.Area
import com.corrodinggames.rts.game.units.search.AreaList
import com.corrodinggames.rts.game.units.search.UnitGeoIndex
import com.corrodinggames.rts.gameFramework.utility.UnitList
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** Makes native spatial-query and collision iteration independent of projection insertion order. */
internal object ClientUnitSpatialOrder {
    private var sortedGrid: Array<Array<Area>>? = null

    @Synchronized
    fun prepare(engine: RWGameEngine) {
        sort(GameUnit.unitList)
        val grid = engine.unitGeoIndex.areaGrid ?: return
        if (grid !== sortedGrid) {
            grid.forEach { row -> row.forEach(::sortArea) }
            sortedGrid = grid
        }
    }

    fun bucketChanged(index: UnitGeoIndex, unit: GameUnit) {
        val grid = index.areaGrid ?: return
        val x = unit.geoCellX
        val y = unit.geoCellY
        if (x !in grid.indices || y !in grid[x].indices) return
        val area = grid[x][y]
        sort(area.allUnits)
        when (val team = unit.geoCellTeamId) {
            in area.unitsByTeam.indices -> sort(area.unitsByTeam[team])
            -1 -> sort(area.teamMinusOneUnits)
            -2 -> sort(area.teamMinusTwoUnits)
        }
    }

    private fun sortArea(area: Area) {
        sort(area.allUnits)
        area.unitsByTeam.forEach(::sort)
        sort(area.teamMinusTwoUnits)
        sort(area.teamMinusOneUnits)
    }

    private fun sort(list: UnitList) {
        sort(list.items(), list.size)
    }

    private fun sort(list: AreaList) {
        sort(list.backingArray, list.size)
    }

    private fun sort(items: Array<GameUnit>, size: Int) {
        for (index in 1 until size) {
            val unit = items[index]
            var insertAt = index
            while (insertAt > 0 && items[insertAt - 1].id > unit.id) {
                items[insertAt] = items[insertAt - 1]
                insertAt--
            }
            items[insertAt] = unit
        }
    }
}
