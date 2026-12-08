/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.latejoin

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.MovementType
import com.corrodinggames.rts.game.units.Unit as NativeUnit
import com.corrodinggames.rts.game.units.UnitType
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.game.map.MapSpawnPosition
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.random.Random

internal data class SpawnTile(val column: Int, val row: Int)

/** Try the map's tile first, then visit each candidate once from a random starting point. */
internal fun chooseSpawnTile(
    columns: Int,
    rows: Int,
    preferred: SpawnTile?,
    random: Random,
    usable: (SpawnTile) -> Boolean,
): SpawnTile? {
    val width = columns - 2
    val height = rows - 2
    if (width <= 0 || height <= 0) return null
    if (preferred != null && preferred.column in 1..width && preferred.row in 1..height && usable(preferred)) {
        return preferred
    }
    val count = width * height
    var index = random.nextInt(count)
    repeat(count) {
        val tile = SpawnTile(1 + index % width, 1 + index / width)
        if (tile != preferred && usable(tile)) return tile
        index = (index + 1) % count
    }
    return null
}

internal fun placeLateJoinBase(
    engine: GameEngine,
    network: NetworkEngine,
    team: Team,
    positions: List<MapSpawnPosition>,
): Boolean {
    val map = engine.map ?: return false
    val columns = map.mapWidthInTiles
    val rows = map.mapHeightInTiles
    if (!map.mapLoaded || columns < 3 || rows < 3 || map.tileWidth <= 0 || map.tileHeight <= 0) return false
    val pathing = engine.pathEngine ?: return false
    val occupied = BooleanArray(columns * rows)
    val spacing = 4 * maxOf(map.tileWidth, map.tileHeight)
    for (unit in NativeUnit.unitList.filterIsInstance<NativeUnit>()) {
        if (unit.dead || unit.isVirtualUnit || !unit.x.isFinite() || !unit.y.isFinite()) continue
        val radius = spacing + unit.radius.coerceAtLeast(0f)
        val left = floor((unit.x - radius) / map.tileWidth).toInt().coerceAtLeast(0)
        val right = floor((unit.x + radius) / map.tileWidth).toInt().coerceAtMost(columns - 1)
        val top = floor((unit.y - radius) / map.tileHeight).toInt().coerceAtLeast(0)
        val bottom = floor((unit.y + radius) / map.tileHeight).toInt().coerceAtMost(rows - 1)
        for (row in top..bottom) for (column in left..right) occupied[row * columns + column] = true
    }

    fun clear(tile: SpawnTile): Boolean =
        tile.column in 0 until columns && tile.row in 0 until rows &&
            !occupied[tile.row * columns + tile.column] &&
            !pathing.isBlocked(MovementType.LAND, tile.column, tile.row)

    fun hasFoundation(tile: SpawnTile): Boolean {
        for (row in tile.row - 1..tile.row + 1) {
            for (column in tile.column - 1..tile.column + 1) {
                if (!clear(SpawnTile(column, row)) || pathing.isBlocked(MovementType.BUILDING, column, row)) return false
            }
        }
        return true
    }

    val preferred = positions.firstOrNull { it.slot == team.teamId }?.let {
        SpawnTile((it.xFraction * columns).toInt(), (it.yFraction * rows).toInt())
    }
    val base = chooseSpawnTile(columns, rows, preferred, Random.Default, ::hasFoundation) ?: return false
    val builderDistance = ceil(40f / minOf(map.tileWidth, map.tileHeight)).toInt().coerceAtLeast(2)
    val builder = listOf(
        SpawnTile(base.column, base.row + builderDistance),
        SpawnTile(base.column + builderDistance, base.row),
        SpawnTile(base.column, base.row - builderDistance),
        SpawnTile(base.column - builderDistance, base.row),
    ).firstOrNull(::clear)
    val usedAllies = Team.getTeams().filterIsInstance<Team>().filterNot { it.isSpectator }.mapTo(HashSet()) { it.allyTeam }
    val ally = (0..usedAllies.size).first { it !in usedAllies }

    team.allyTeam = ally
    team.defeated = false
    team.wipedOut = false
    team.eliminated = false
    team.credits = network.currentStartingCredits.toDouble()
    if (map.fogOfWarEnabled) {
        team.fogWidth = columns
        team.fogHeight = rows
        team.fogGrid = Array(columns) { ByteArray(rows) { 10 } }
    }

    fun spawn(tile: SpawnTile, type: UnitType) {
        engine.commandController.createCommand().apply {
            this.team = team
            hasSystemAction = true
            systemActionId = 5
            setBuildWaypoint((tile.column + 0.5f) * map.tileWidth, (tile.row + 0.5f) * map.tileHeight, type, 1)
        }.issueCommand()
    }
    spawn(base, UnitType.commandCenter)
    if (builder != null) spawn(builder, UnitType.builder)
    return true
}
