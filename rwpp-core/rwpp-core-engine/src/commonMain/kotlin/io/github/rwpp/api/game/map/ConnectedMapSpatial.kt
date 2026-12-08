/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.map

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit as NativeUnit
import com.corrodinggames.rts.game.units.search.UnitGeoFilterRect
import com.corrodinggames.rts.game.units.search.UnitGeoIndex
import com.corrodinggames.rts.game.units.search.UnitSearchRequest
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.utility.UnitList
import com.corrodinggames.rts.game.map.Map as NativeMap

object ConnectedMapSpatial {
    fun search(
        index: UnitGeoIndex, x: Float, y: Float, radius: Float,
        source: OrderableUnit, delta: Float, request: UnitSearchRequest,
    ): Boolean {
        val edges = NativeMapEdges.edges
        if (edges == MapEdges.Closed) return false
        val map = GameEngine.getInstance()?.map ?: return false
        val crossX = edges.horizontal && crosses(x, radius, map.pixelWidth)
        val crossY = edges.vertical && crosses(y, radius, map.pixelHeight)
        if (!crossX && !crossY) return false

        val xs = bands(x, radius, map.pixelWidth, crossX)
        val ys = bands(y, radius, map.pixelHeight, crossY)
        val filter = UnitGeoFilterRect()
        // Native search selects enemy buckets and filters each rectangle. Initialize the real
        // request only once, so all rectangles share its nearest-target bookkeeping.
        val wrapped = object : UnitSearchRequest() {
            private var initialized = false
            override fun excludeTeam(unit: OrderableUnit) = request.excludeTeam(unit)
            override fun onlyEnemiesOfTeam(unit: OrderableUnit): Team? = request.onlyEnemiesOfTeam(unit)
            override fun onlyTeam(unit: OrderableUnit): Team? = request.onlyTeam(unit)
            override fun setup(unit: OrderableUnit, delta: Float) {
                if (!initialized) request.setup(unit, delta)
                initialized = true
            }

            override fun callback(unit: OrderableUnit, delta: Float, candidate: NativeUnit) =
                request.callback(unit, delta, candidate)
        }
        for (sy in ys) for (sx in xs) {
            filter.setBounds(sx.start, sy.start, sx.endInclusive, sy.endInclusive)
            index.searchUnitsInRect(filter.bounds, filter, source, delta, wrapped)
        }
        return true
    }

    fun collectNearby(index: UnitGeoIndex, x: Float, y: Float, radius: Float, targets: UnitList) {
        val edges = NativeMapEdges.edges
        val map = if (edges == MapEdges.Closed) null else GameEngine.getInstance()?.map
        if (map == null) {
            index.collectUnitsNearRect(x, y, radius, targets)
            return
        }
        val centerX = if (edges.horizontal) NativeMapEdges.canonical(x, map.pixelWidth) else x
        val centerY = if (edges.vertical) NativeMapEdges.canonical(y, map.pixelHeight) else y
        index.collectUnitsNearRect(centerX, centerY, radius, targets)
        // Native collection includes unit footprints beyond the queried square.
        val xs = mirroredCenters(centerX, radius + 50f, map.pixelWidth, edges.horizontal)
        val ys = mirroredCenters(centerY, radius + 50f, map.pixelHeight, edges.vertical)
        if (xs.size == 1 && ys.size == 1) return
        val seen = HashSet<Long>()
        targets.forEach { unit -> seen.add((unit as NativeUnit).id) }
        val extra = UnitList()
        for (sy in ys) for (sx in xs) {
            if (sx == centerX && sy == centerY) continue
            extra.clear()
            index.collectUnitsNearRect(sx, sy, radius, extra)
            for (item in extra) {
                val unit = item as NativeUnit
                if (seen.add(unit.id)) targets.addUnchecked(unit)
            }
        }
    }

    fun revealFog(map: NativeMap, x: Float, y: Float, radius: Int, team: Team, soft: Boolean) {
        val edges = NativeMapEdges.edges
        map.revealFogForTeam(x, y, radius, team, soft)
        if (edges == MapEdges.Closed || !map.fogOfWarEnabled || team.fogGrid == null) return
        val xs = mirroredCenters(x, radius.toFloat() * map.tileWidth, map.pixelWidth, edges.horizontal)
        val ys = mirroredCenters(y, radius.toFloat() * map.tileHeight, map.pixelHeight, edges.vertical)
        for (sy in ys) for (sx in xs) {
            if (sx != x || sy != y) map.revealFogForTeam(sx, sy, radius, team, soft)
        }
    }

    private fun crosses(center: Float, radius: Float, extent: Float) =
        extent > 0f && (center - radius < 0f || center + radius >= extent)

    internal fun bands(center: Float, radius: Float, extent: Float, wrap: Boolean): List<ClosedFloatingPointRange<Float>> {
        val start = center - radius
        val end = center + radius
        if (!wrap) return listOf(start..end)
        if (radius * 2f >= extent) return listOf(0f..extent)
        if (start < 0f) return listOf(0f..end, (extent + start)..extent)
        return listOf(start..extent, 0f..(end - extent))
    }

    fun mirroredCenters(center: Float, radius: Float, extent: Float, wrap: Boolean): List<Float> =
        if (!wrap || !crosses(center, radius, extent)) listOf(center) else buildList {
            add(center)
            if (center - radius < 0f) add(center + extent)
            if (center + radius >= extent) add(center - extent)
        }
}
