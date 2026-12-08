/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.diplomacy

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.ai.AI
import com.corrodinggames.rts.game.units.Unit
import com.corrodinggames.rts.game.units.buildings.Building
import com.corrodinggames.rts.game.units.custom.price.CustomPrice
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.GameRoom
import io.github.rwpp.api.game.RwppRoomRules
import kotlin.math.max
import kotlin.math.min

/** Native side of diplomacy. Only the host mutates simulation state through this object. */
internal object DiplomacyNative {
    private data class AllianceState(val group: Int, val explicit: Boolean)
    private val originalAllyTeams = java.util.IdentityHashMap<Team, AllianceState>()
    private val originalSharedControl = java.util.IdentityHashMap<Team, Boolean>()
    private val originalAiPause = java.util.IdentityHashMap<AI, Boolean>()

    fun restoreMatchState() {
        for ((team, state) in originalAllyTeams) {
            team.allyTeam = state.group
            team.explicitAllyTeam = state.explicit
        }
        for ((team, value) in originalSharedControl) team.sharedControlEnabled = value
        for ((ai, value) in originalAiPause) ai.aiUpdatePaused = value
        originalAllyTeams.clear()
        originalSharedControl.clear()
        originalAiPause.clear()
    }

    fun rulesOf(room: GameRoom): RwppRoomRules = room.rwppOptions.value.rules

    fun diplomacyRules(rules: RwppRoomRules): DiplomacyRules = DiplomacyRules(
        alliancesEnabled = rules.alliancesEnabled,
        allianceDissolveEnabled = rules.allianceDissolveEnabled,
        teamCap = TeamCapRule(
            mode = when (rules.teamCapMode) {
                1 -> TeamCapMode.INCOME_SHARE
                2 -> TeamCapMode.UNLIMITED
                3 -> TeamCapMode.FIXED_PLAYERS
                else -> TeamCapMode.AVERAGE
            },
            teamCount = rules.teamCapTeams,
            incomeNumerator = rules.teamIncomeNumerator,
            incomeDenominator = rules.teamIncomeDenominator,
        ),
        vassalEconomyGapPercent = rules.vassalEconomyGapPercent,
    )

    fun team(id: Int): Team? = Team.getTeam(id)

    fun players(): Set<Int> = runCatching {
        Team.getTeams().mapNotNull { (it as? Team)?.teamId }
            .filter { Team.getTeam(it)?.isSpectator() == false }
            .toSet()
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

    fun credits(id: Int): Double = team(id)?.credits ?: 0.0

    fun isAi(id: Int): Boolean = team(id) is AI

    fun defeated(id: Int): Boolean = team(id)?.let { it.defeated || it.wipedOut || it.eliminated } ?: true

    fun enemyCount(id: Int, pacts: (Int, Int) -> PactLevel): Int {
        val mine = team(id) ?: return 0
        return players().count { other ->
            other != id && team(other)?.isEnemy(mine) == true && pacts(id, other) == PactLevel.WAR
        }
    }

    fun applyAlliance(members: List<Int>, group: Int?) {
        for (id in members) {
            val team = team(id) ?: continue
            if (group != null) {
                originalAllyTeams.putIfAbsent(team, AllianceState(team.allyTeam, team.explicitAllyTeam))
                team.allyTeam = group
                team.explicitAllyTeam = true
            } else {
                val previous = originalAllyTeams.remove(team)
                team.allyTeam = previous?.group ?: id
                team.explicitAllyTeam = previous?.explicit ?: false
            }
        }
        val network = GameEngine.getInstance()?.networkEngine
        runCatching { network?.updateTeamStatuses(); network?.markPlayerListDirty() }
    }

    /** Binds a vassal to its lord's native ally group so they share vision and control rights. */
    /** Native ally groups already present when the match starts, keyed by allyTeam. */
    fun nativeAlliances(): Map<Int, List<Int>> = players().groupBy { team(it)?.allyTeam ?: it }
        .filterValues { it.size > 1 }

    fun applyVassalAlliance(lord: Int, vassal: Int) {
        val lordTeam = team(lord) ?: return
        val vassalTeam = team(vassal) ?: return
        originalAllyTeams.putIfAbsent(vassalTeam, AllianceState(vassalTeam.allyTeam, vassalTeam.explicitAllyTeam))
        vassalTeam.allyTeam = lordTeam.allyTeam
        vassalTeam.explicitAllyTeam = true
        val network = GameEngine.getInstance()?.networkEngine
        runCatching { network?.updateTeamStatuses(); network?.markPlayerListDirty() }
    }

    fun applyEconomy(from: Int, to: Int, amount: Double) {
        val source = team(from) ?: return
        val target = team(to) ?: return
        val paid = min(amount, source.credits).coerceAtLeast(0.0)
        source.credits -= paid
        target.credits += paid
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
        var moved = 0
        val units = Unit.unitList
        for (index in 0 until units.size) {
            val unit = units[index] as? Unit ?: continue
            if (unit.dead || unit.team?.teamId != from) continue
            if (!rect.contains(unit.x, unit.y)) continue
            unit.setTeam(target)
            moved++
        }
        return moved
    }

    fun setFrozen(id: Int, frozen: Boolean) {
        val team = team(id) ?: return
        if (team is AI) {
            if (frozen) {
                originalAiPause.putIfAbsent(team, team.aiUpdatePaused)
                team.aiUpdatePaused = true
            } else originalAiPause.remove(team)?.let { team.aiUpdatePaused = it }
        }
        if (frozen) {
            val engine = GameEngine.getInstance() ?: return
            engine.commandController.localPendingCommands.removeAll { command ->
                (command as? com.corrodinggames.rts.gameFramework.CommandControllerCommand)?.team?.teamId == id
            }
            // Stop every unit of the frozen team, not just the local selection: the host owns
            // the authoritative unit list and can clear remote players' remaining waypoints.
            val units = Unit.unitList
            for (index in 0 until units.size) {
                val unit = units[index] as? com.corrodinggames.rts.game.units.OrderableUnit ?: continue
                if (unit.dead || unit.team?.teamId != id) continue
                unit.clearWaypoints()
            }
        }
    }

    fun setSharedControl(id: Int, enabled: Boolean) {
        val team = team(id) ?: return
        originalSharedControl.putIfAbsent(team, team.sharedControlEnabled)
        team.sharedControlEnabled = enabled
        GameEngine.getInstance()?.networkEngine?.let {
            it.markPlayerListDirty()
            it.updateTeamStatuses()
        }
    }

    /**
     * Adds an AI on a free slot and removes every income advantage: difficulty zero is the only
     * value whose multiplier is exactly 1.0. Returns the new team id.
     */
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

    fun worldRectOf(unit: Unit): WorldRect? {
        if (unit.dead) return null
        val engine = GameEngine.getInstance() ?: return null
        val map = engine.map ?: return null
        val construction = unit.getConstructionFootprint() ?: return null
        if (construction.right < construction.left || construction.bottom < construction.top) return null
        val tileX = ((unit.x - map.halfTileWidth + 1.0f) * map.inverseTileWidth).toInt()
        val tileY = ((unit.y - map.halfTileHeight + 1.0f) * map.inverseTileHeight).toInt()
        val left = tileX * map.tileWidth + construction.left * map.tileWidth
        val top = tileY * map.tileHeight + construction.top * map.tileHeight
        val right = tileX * map.tileWidth + (construction.right + 1) * map.tileWidth
        val bottom = tileY * map.tileHeight + (construction.bottom + 1) * map.tileHeight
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
        // Two tiles per cell keeps a building's margin proportional without a huge payload.
        // Very large maps get coarser cells so the compressed grid still fits one packet.
        val minimum = maxOf(tileWidth, tileHeight) * 2f
        val bounded = maxOf(width.toFloat(), height.toFloat()) / 640f
        return TerritoryGrid.forMap(width.toFloat(), height.toFloat(), maxOf(minimum, bounded))
    }

    fun rebuildTerritory(grid: TerritoryGrid): TerritoryGrid {
        grid.clear()
        val units = Unit.unitList
        val cores = ArrayList<Pair<WorldRect, Int>>()
        for (index in 0 until units.size) {
            val unit = units[index] as? Unit ?: continue
            if (!unit.isBuilding() || unit.dead) continue
            val team = unit.team?.takeUnless { it.isSpectator() }?.teamId?.takeIf { it >= 0 } ?: continue
            val footprint = DiplomacyNative.worldRectOf(unit) ?: continue
            cores += footprint to team
        }
        // Claim building cores first so no other building's margin can overwrite them.
        for ((rect, team) in cores) grid.mark(rect, team)
        for ((rect, team) in cores) {
            val margin = maxOf(grid.cellSize * 1.5f, maxOf(rect.right - rect.left, rect.bottom - rect.top) * 0.5f)
            grid.markIfEmpty(
                WorldRect(rect.left - margin, rect.top - margin, rect.right + margin, rect.bottom + margin),
                team,
            )
        }
        // Connect nearby same-team footprints without overwriting anyone else's claim.
        val connection = grid.cellSize * 4f
        for (i in cores.indices) {
            val (a, team) = cores[i]
            for (j in 0 until i) {
                val (b, other) = cores[j]
                if (team != other) continue
                val dx = maxOf(0f, a.left - b.right, b.left - a.right)
                val dy = maxOf(0f, a.top - b.bottom, b.top - a.bottom)
                if (dx * dx + dy * dy > connection * connection) continue
                grid.markIfEmpty(WorldRect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)), team)
            }
        }
        return grid
    }

}
