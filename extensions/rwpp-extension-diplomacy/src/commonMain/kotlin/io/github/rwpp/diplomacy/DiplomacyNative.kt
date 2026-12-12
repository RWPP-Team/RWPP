/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.ai.AI
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.extension.WorldBorderSegment
import io.github.rwpp.api.game.GameRoom
import io.github.rwpp.api.game.RwppRoomRules
import io.github.rwpp.api.game.rules.SyncedSimMutation
import io.github.rwpp.api.game.rules.SyncedSimulationMutations
import io.github.rwpp.api.game.rules.TeamAllianceEntry
import kotlin.math.min
import kotlin.math.roundToInt

/** Native side of diplomacy. Only the host mutates simulation state through this object. */
internal object DiplomacyNative {
    private data class AllianceState(val group: Int, val explicit: Boolean)
    private val stateLock = Any()
    private val originalAllyTeams = java.util.IdentityHashMap<Team, AllianceState>()
    private val originalSharedControl = java.util.IdentityHashMap<Team, Boolean>()
    private val originalAiPause = java.util.IdentityHashMap<AI, Boolean>()
    private val plannedAllyTeam = HashMap<Int, Int>()

    fun restoreMatchState() = synchronized(stateLock) {
        for ((team, state) in originalAllyTeams) {
            team.allyTeam = state.group
            team.explicitAllyTeam = state.explicit
        }
        for ((team, value) in originalSharedControl) team.sharedControlEnabled = value
        for ((ai, value) in originalAiPause) ai.aiUpdatePaused = value
        originalAllyTeams.clear()
        originalSharedControl.clear()
        originalAiPause.clear()
        plannedAllyTeam.clear()
    }

    fun rulesOf(room: GameRoom): RwppRoomRules = room.rwppOptions.value.rules

    fun team(id: Int): Team? {
        if (id < 0 || id >= Team.totalTeamSlots) return null
        return Team.getTeam(id)
    }

    fun teamColorArgb(id: Int): Int {
        val raw = runCatching { team(id)?.color }.getOrNull() ?: 0
        return if (raw != 0) (raw or 0xFF000000.toInt()) else FALLBACK_COLORS[id.mod(FALLBACK_COLORS.size)]
    }

    fun players(): Set<Int> = runCatching {
        Team.getTeams().mapNotNull { candidate ->
            val team = candidate as? Team ?: return@mapNotNull null
            if (team.teamId < 0 || team.isSpectator()) null else team.teamId
        }.toSet()
    }.getOrDefault(emptySet())

    /** Current credit generation for a team, summed from the units that generate it. */
    fun income(id: Int): Double {
        var total = 0.0
        val units = Unit.unitList
        for (index in 0 until units.size) {
            val unit = units[index] as? Unit ?: continue
            if (unit.dead || unit.team?.teamId != id) continue
            total += unit.getGenerationCredits().toDouble()
        }
        return total
    }

    /** Estimates combined economic + military strength for balance-of-power display. */
    fun powerScore(id: Int): Int {
        var incomeSum = 0.0
        var unitValueSum = 0.0
        val units = Unit.unitList
        for (index in 0 until units.size) {
            val unit = units[index] as? Unit ?: continue
            if (unit.dead || unit.team?.teamId != id) continue
            incomeSum += unit.getGenerationCredits().toDouble().coerceAtLeast(0.0)
            val cost = unit.unitTypeInterface?.priceValue?.toDouble() ?: 0.0
            if (cost > 0.0) unitValueSum += cost
        }
        return ((incomeSum * 40.0) + (unitValueSum * 0.15)).roundToInt().coerceAtLeast(0)
    }

    /** Single-pass power score computation across all teams (O(U) instead of O(N*U) for 20+ players). */
    fun powerScoresAll(activeTeams: Set<Int>): Map<Int, Int> {
        if (activeTeams.isEmpty()) return emptyMap()
        val incomeFast = DoubleArray(64)
        val valueFast = DoubleArray(64)
        var incomeOverflow: HashMap<Int, Double>? = null
        var valueOverflow: HashMap<Int, Double>? = null
        val units = Unit.unitList
        for (index in 0 until units.size) {
            val unit = units[index] as? Unit ?: continue
            if (unit.dead) continue
            val teamId = unit.team?.teamId ?: continue
            if (teamId < 0) continue
            val gen = unit.getGenerationCredits().toDouble()
            val cost = unit.unitTypeInterface?.priceValue?.toDouble() ?: 0.0
            if (teamId < 64) {
                if (gen > 0.0) incomeFast[teamId] += gen
                if (cost > 0.0) valueFast[teamId] += cost
            } else {
                if (gen > 0.0) {
                    val map = incomeOverflow ?: HashMap<Int, Double>().also { incomeOverflow = it }
                    map[teamId] = (map[teamId] ?: 0.0) + gen
                }
                if (cost > 0.0) {
                    val map = valueOverflow ?: HashMap<Int, Double>().also { valueOverflow = it }
                    map[teamId] = (map[teamId] ?: 0.0) + cost
                }
            }
        }
        val result = HashMap<Int, Int>(activeTeams.size)
        for (id in activeTeams) {
            val inc = if (id in 0 until 64) incomeFast[id] else (incomeOverflow?.get(id) ?: 0.0)
            val value = if (id in 0 until 64) valueFast[id] else (valueOverflow?.get(id) ?: 0.0)
            result[id] = ((inc * 40.0) + (value * 0.15)).roundToInt().coerceAtLeast(0)
        }
        return result
    }

    fun credits(id: Int): Double = team(id)?.credits ?: 0.0

    fun isAi(id: Int): Boolean = team(id) is AI

    fun defeated(id: Int): Boolean = team(id)?.let { it.defeated || it.wipedOut || it.eliminated } ?: true

    fun applyAlliance(members: List<Int>, group: Int?) {
        val entries = ArrayList<TeamAllianceEntry>(members.size)
        synchronized(stateLock) {
            for (id in members) {
                val team = team(id) ?: continue
                if (group != null) {
                    originalAllyTeams.putIfAbsent(team, AllianceState(team.allyTeam, team.explicitAllyTeam))
                    plannedAllyTeam[id] = group
                    entries += TeamAllianceEntry(id, group, explicitAllyTeam = true)
                } else {
                    val previous = originalAllyTeams.remove(team)
                    val restoredGroup = previous?.group ?: id
                    val restoredExplicit = previous?.explicit ?: false
                    plannedAllyTeam[id] = restoredGroup
                    entries += TeamAllianceEntry(id, restoredGroup, restoredExplicit)
                }
            }
        }
        if (entries.isEmpty()) return
        if (!SyncedSimulationMutations.enqueue(SyncedSimMutation.SetTeamAlliances(entries))) {
            for (entry in entries) {
                val team = team(entry.teamId) ?: continue
                team.allyTeam = entry.allyTeam
                team.explicitAllyTeam = entry.explicitAllyTeam
            }
            val network = GameEngine.getInstance()?.networkEngine
            runCatching { network?.updateTeamStatuses(); network?.markPlayerListDirty() }
        }
    }

    /** Native ally groups already present when the match starts, keyed by allyTeam. */
    fun nativeAlliances(): Map<Int, List<Int>> = players().groupBy { team(it)?.allyTeam ?: it }
        .filterValues { it.size > 1 }

    fun applyVassalAlliance(lord: Int, vassal: Int) {
        val lordTeam = team(lord) ?: return
        val vassalTeam = team(vassal) ?: return
        val entry = synchronized(stateLock) {
            val targetGroup = plannedAllyTeam[lord] ?: lordTeam.allyTeam
            originalAllyTeams.putIfAbsent(vassalTeam, AllianceState(vassalTeam.allyTeam, vassalTeam.explicitAllyTeam))
            plannedAllyTeam[vassal] = targetGroup
            TeamAllianceEntry(vassal, targetGroup, explicitAllyTeam = true)
        }
        if (!SyncedSimulationMutations.enqueue(SyncedSimMutation.SetTeamAlliances(listOf(entry)))) {
            vassalTeam.allyTeam = entry.allyTeam
            vassalTeam.explicitAllyTeam = entry.explicitAllyTeam
            val network = GameEngine.getInstance()?.networkEngine
            runCatching { network?.updateTeamStatuses(); network?.markPlayerListDirty() }
        }
    }

    fun applyEconomy(from: Int, to: Int, amount: Double) {
        if (amount <= 0.0 || !amount.isFinite()) return
        if (!SyncedSimulationMutations.enqueue(SyncedSimMutation.TransferCredits(from, to, amount))) {
            val source = team(from) ?: return
            val target = team(to) ?: return
            val paid = min(amount, source.credits).coerceAtLeast(0.0)
            source.credits -= paid
            target.credits += paid
        }
    }

    fun hasUnitsInArea(rect: WorldRect, from: Int): Boolean {
        val units = Unit.unitList
        for (index in 0 until units.size) {
            val unit = units[index] as? Unit ?: continue
            if (!unit.dead && unit.team?.teamId == from && rect.contains(unit.x, unit.y)) return true
        }
        return false
    }

    /** Moves every unit and building inside [rect] from [from] to [to]; returns how many moved. */
    fun transferArea(rect: WorldRect, from: Int, to: Int): Int {
        val target = team(to) ?: return 0
        var matched = 0
        val units = Unit.unitList
        for (index in 0 until units.size) {
            val unit = units[index] as? Unit ?: continue
            if (unit.dead || unit.team?.teamId != from) continue
            if (!rect.contains(unit.x, unit.y)) continue
            matched++
        }
        if (matched == 0) return 0
        if (!SyncedSimulationMutations.enqueue(
                SyncedSimMutation.TransferUnitsInArea(from, to, rect.left, rect.top, rect.right, rect.bottom),
            )
        ) {
            for (index in 0 until units.size) {
                val unit = units[index] as? Unit ?: continue
                if (unit.dead || unit.team?.teamId != from) continue
                if (!rect.contains(unit.x, unit.y)) continue
                unit.setTeam(target)
            }
        }
        return matched
    }

    fun setFrozen(id: Int, frozen: Boolean) {
        val team = team(id) ?: return
        synchronized(stateLock) {
            if (team is AI) {
                if (frozen) {
                    originalAiPause.putIfAbsent(team, team.aiUpdatePaused)
                } else {
                    originalAiPause.remove(team)
                }
            }
        }
        if (!SyncedSimulationMutations.enqueue(SyncedSimMutation.SetTeamFrozen(id, frozen))) {
            if (team is AI) team.aiUpdatePaused = frozen
            if (frozen) {
                val engine = GameEngine.getInstance() ?: return
                engine.commandController.localPendingCommands.removeAll { command ->
                    (command as? com.corrodinggames.rts.gameFramework.CommandControllerCommand)?.team?.teamId == id
                }
                val units = Unit.unitList
                for (index in 0 until units.size) {
                    val unit = units[index] as? com.corrodinggames.rts.game.units.OrderableUnit ?: continue
                    if (unit.dead || unit.team?.teamId != id) continue
                    unit.clearWaypoints()
                }
            }
        }
    }

    fun setSharedControl(id: Int, enabled: Boolean) {
        val team = team(id) ?: return
        synchronized(stateLock) {
            originalSharedControl.putIfAbsent(team, team.sharedControlEnabled)
        }
        if (!SyncedSimulationMutations.enqueue(SyncedSimMutation.SetSharedControl(id, enabled))) {
            team.sharedControlEnabled = enabled
            GameEngine.getInstance()?.networkEngine?.let {
                it.markPlayerListDirty()
                it.updateTeamStatuses()
            }
        }
    }

    fun createAi(owner: Int): Int? {
        val network = GameEngine.getInstance()?.networkEngine ?: return null
        val ownerTeam = team(owner) ?: return null
        val id = Team.findFreeTeamId()
        if (id < 0) return null
        network.addAIToGame()
        val ai = team(id) as? AI ?: return null
        ai.aiDifficulty = 0
        ai.aiDifficultyOverride = 0
        ai.allyTeam = ownerTeam.allyTeam
        ai.explicitAllyTeam = true
        network.markPlayerListDirty()
        return id
    }

    fun worldRectOf(unit: Unit, map: com.corrodinggames.rts.game.map.Map? = GameEngine.getInstance()?.map): WorldRect? {
        if (unit.dead || unit.isPlaceholder) return null
        val resolvedMap = map ?: return null
        val construction = unit.getConstructionFootprint() ?: return null
        if (construction.right < construction.left || construction.bottom < construction.top) return null
        val tileX = ((unit.x - resolvedMap.halfTileWidth + 1.0f) * resolvedMap.inverseTileWidth).toInt()
        val tileY = ((unit.y - resolvedMap.halfTileHeight + 1.0f) * resolvedMap.inverseTileHeight).toInt()
        val left = tileX * resolvedMap.tileWidth + construction.left * resolvedMap.tileWidth
        val top = tileY * resolvedMap.tileHeight + construction.top * resolvedMap.tileHeight
        val right = tileX * resolvedMap.tileWidth + (construction.right + 1) * resolvedMap.tileWidth
        val bottom = tileY * resolvedMap.tileHeight + (construction.bottom + 1) * resolvedMap.tileHeight
        if (right <= left || bottom <= top) return null
        return WorldRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
    }

    fun newGrid(): TerritoryGrid {
        val engine = GameEngine.getInstance()
        val map = engine?.map
        val tileWidth = map?.tileWidth ?: 32
        val tileHeight = map?.tileHeight ?: 32
        val width = (map?.mapWidthInTiles ?: 256) * tileWidth
        val height = (map?.mapHeightInTiles ?: 256) * tileHeight
        val minimum = maxOf(tileWidth, tileHeight) * 2f
        val bounded = maxOf(width.toFloat(), height.toFloat()) / 256f
        return TerritoryGrid.forMap(width.toFloat(), height.toFloat(), maxOf(minimum, bounded))
    }

    fun rebuildTerritory(grid: TerritoryGrid, blocOf: (Int) -> Int = { it }): TerritoryGrid {
        val map = GameEngine.getInstance()?.map
        val units = Unit.unitList
        val cores = ArrayList<Pair<WorldRect, Int>>()
        for (index in 0 until units.size) {
            val unit = units[index] as? Unit ?: continue
            if (unit.isPlaceholder || !unit.isBuilding() || unit.dead) continue
            val team = unit.team?.takeUnless { it.isSpectator() }?.teamId?.takeIf { it >= 0 } ?: continue
            val footprint = worldRectOf(unit, map) ?: continue
            cores += footprint to team
        }
        return rebuildTerritoryFromCores(grid, cores, blocOf)
    }

    internal fun rebuildTerritoryFromCores(
        grid: TerritoryGrid,
        cores: List<Pair<WorldRect, Int>>,
        blocOf: (Int) -> Int = { it },
    ): TerritoryGrid {
        grid.clear()
        val n = cores.size
        if (n == 0) return grid
        val cellSize = grid.cellSize
        val minMargin = cellSize * 1.5f
        for (i in 0 until n) {
            val (rect, team) = cores[i]
            grid.mark(rect, team)
        }
        for (i in 0 until n) {
            val (rect, team) = cores[i]
            val margin = maxOf(minMargin, maxOf(rect.right - rect.left, rect.bottom - rect.top) * 0.5f)
            grid.markIfEmpty(
                WorldRect(rect.left - margin, rect.top - margin, rect.right + margin, rect.bottom + margin),
                team,
            )
        }

        // Spatial hash buckets keyed by (blocId, bx, by) so nearby alliance building linking is O(B) instead of O(B^2).
        val connection = cellSize * 4f
        val connectionSq = connection * connection
        val invBucket = 1f / connection
        val blocs = IntArray(n) { blocOf(cores[it].second) }
        val buckets = HashMap<Long, IntArrayList>(n * 2)
        fun bucketKey(bloc: Int, bx: Int, by: Int): Long =
            ((bloc.toLong() and 0xFFFFFL) shl 44) or ((bx.toLong() and 0x3FFFFFL) shl 22) or (by.toLong() and 0x3FFFFFL)

        for (i in 0 until n) {
            val (a, team) = cores[i]
            val blocA = blocs[i]
            val cx = ((a.left + a.right) * 0.5f * invBucket).toInt()
            val cy = ((a.top + a.bottom) * 0.5f * invBucket).toInt()
            for (dyCell in -1..1) {
                for (dxCell in -1..1) {
                    val list = buckets[bucketKey(blocA, cx + dxCell, cy + dyCell)] ?: continue
                    for (k in 0 until list.size) {
                        val j = list[k]
                        val b = cores[j].first
                        val dx = maxOf(0f, a.left - b.right, b.left - a.right)
                        val dy = maxOf(0f, a.top - b.bottom, b.top - a.bottom)
                        if (dx * dx + dy * dy > connectionSq) continue
                        grid.markIfEmpty(
                            WorldRect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)),
                            team,
                        )
                    }
                }
            }
            val key = bucketKey(blocA, cx, cy)
            val bucket = buckets[key] ?: IntArrayList().also { buckets[key] = it }
            bucket.add(i)
        }
        return grid
    }

    private class IntArrayList {
        private var data = IntArray(4)
        var size = 0
            private set

        fun add(v: Int) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = v
        }

        operator fun get(index: Int): Int = data[index]
    }

    /** Extracts clean merged outer border segments, merging adjacent cells in the same [groupOf] alliance bloc. */
    fun extractBorderSegments(
        grid: TerritoryGrid,
        includeOwner: (Int) -> Boolean,
        colorForGroup: (Int) -> Int,
        groupOf: (Int) -> Int = { it },
        onlyWhenPlacing: Boolean,
        limit: Int = 2_048,
    ): List<WorldBorderSegment> {
        val cols = grid.columns
        val rows = grid.rows
        val total = cols * rows
        val owners = grid.backingOwners

        // Precompute owner byte -> groupId lookup table (256 entries) to avoid 65k+ lambda calls per sweep.
        val ownerToGroup = IntArray(256) { -1 }
        for (encoded in 1..255) {
            val owner = encoded - 1
            if (includeOwner(owner)) ownerToGroup[encoded] = groupOf(owner)
        }
        val cellGroups = IntArray(total)
        var anyNonEmpty = false
        for (i in 0 until total) {
            val g = ownerToGroup[owners[i].toInt() and 0xFF]
            cellGroups[i] = g
            if (g >= 0) anyNonEmpty = true
        }
        if (!anyNonEmpty) return emptyList()

        val colorCache = HashMap<Int, Int>()
        fun groupColor(grp: Int): Int = colorCache.getOrPut(grp) { colorForGroup(grp) }

        val result = ArrayList<WorldBorderSegment>(256)
        val cell = grid.cellSize

        // Horizontal borders (top edge = dir 0, bottom edge = dir 1)
        for (row in 0 until rows) {
            val rowBase = row * cols
            for (dir in 0..1) {
                val neighborRow = if (dir == 0) row - 1 else row + 1
                val neighborBase = if (neighborRow in 0 until rows) neighborRow * cols else -1
                val y = (if (dir == 0) row else row + 1) * cell
                var col = 0
                while (col < cols && result.size < limit) {
                    val grp = cellGroups[rowBase + col]
                    if (grp < 0 || (neighborBase >= 0 && cellGroups[neighborBase + col] == grp)) {
                        col++
                        continue
                    }
                    val color = groupColor(grp)
                    val startCol = col
                    col++
                    while (col < cols && cellGroups[rowBase + col] == grp &&
                        (neighborBase < 0 || cellGroups[neighborBase + col] != grp)
                    ) col++
                    result += WorldBorderSegment(startCol * cell, y, col * cell, y, color, dashed = true, onlyWhenPlacing = onlyWhenPlacing)
                }
            }
        }

        // Vertical borders (left edge = dir 0, right edge = dir 1)
        for (col in 0 until cols) {
            for (dir in 0..1) {
                val neighborCol = if (dir == 0) col - 1 else col + 1
                val hasNeighbor = neighborCol in 0 until cols
                val x = (if (dir == 0) col else col + 1) * cell
                var row = 0
                while (row < rows && result.size < limit) {
                    val idx = row * cols + col
                    val grp = cellGroups[idx]
                    if (grp < 0 || (hasNeighbor && cellGroups[row * cols + neighborCol] == grp)) {
                        row++
                        continue
                    }
                    val color = groupColor(grp)
                    val startRow = row
                    row++
                    while (row < rows && cellGroups[row * cols + col] == grp &&
                        (!hasNeighbor || cellGroups[row * cols + neighborCol] != grp)
                    ) row++
                    result += WorldBorderSegment(x, startRow * cell, x, row * cell, color, dashed = true, onlyWhenPlacing = onlyWhenPlacing)
                }
            }
        }
        return result
    }

    private val FALLBACK_COLORS = intArrayOf(
        0xff4cd964.toInt(),
        0xffff5e6c.toInt(),
        0xff4da6ff.toInt(),
        0xffffd15c.toInt(),
        0xffc084fc.toInt(),
        0xff38e8d4.toInt(),
        0xffff944d.toInt(),
        0xffa3e635.toInt(),
    )
}
