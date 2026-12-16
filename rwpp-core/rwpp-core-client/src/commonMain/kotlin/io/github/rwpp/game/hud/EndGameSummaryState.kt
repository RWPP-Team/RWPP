/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.hud

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.Unit as NativeUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.StatsHandlerHistoryItem
import com.corrodinggames.rts.gameFramework.StatsHandlerHistoryType
import com.corrodinggames.rts.gameFramework.StatsHandlerTeamStats
import com.corrodinggames.rts.gameFramework.leaderboard.LeaderboardColumn
import io.github.rwpp.api.game.map.MapNames
import io.github.rwpp.game.room.nativePauseMenuOptions
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

enum class EndGameOutcome(
    val aeroTitle: String,
    val badgeText: String,
    val i18nKey: String,
    val isVictoryTone: Boolean,
    val isDefeatTone: Boolean,
) {
    VICTORY(
        aeroTitle = "VICTORY",
        badgeText = "MISSION ACCOMPLISHED",
        i18nKey = "rwpp.endGame.outcome.victory",
        isVictoryTone = true,
        isDefeatTone = false,
    ),
    DEFEAT(
        aeroTitle = "DEFEAT",
        badgeText = "MISSION FAILED",
        i18nKey = "rwpp.endGame.outcome.defeat",
        isVictoryTone = false,
        isDefeatTone = true,
    ),
    REPLAY_FINISHED(
        aeroTitle = "REPLAY ENDED",
        badgeText = "PLAYBACK COMPLETE",
        i18nKey = "rwpp.endGame.outcome.replayEnded",
        isVictoryTone = false,
        isDefeatTone = false,
    ),
    OBSERVED_FINISHED(
        aeroTitle = "MATCH COMPLETE",
        badgeText = "OBSERVATION ENDED",
        i18nKey = "rwpp.endGame.outcome.matchComplete",
        isVictoryTone = false,
        isDefeatTone = false,
    ),
}

enum class EndGameMatchKind(val badgeText: String) {
    CAMPAIGN("CAMPAIGN"),
    SURVIVAL("SURVIVAL"),
    MULTIPLAYER("MULTIPLAYER"),
    REPLAY("REPLAY"),
    SANDBOX("SANDBOX"),
    SKIRMISH("SKIRMISH"),
}

enum class EndGameChartMetric(
    val nativeType: StatsHandlerHistoryType,
    val i18nKey: String,
    val shortBadge: String,
    val signedPrefix: Boolean,
) {
    INCOME(
        nativeType = StatsHandlerHistoryType.income,
        i18nKey = "gui.leaderboard.type.income",
        shortBadge = "INCOME",
        signedPrefix = true,
    ),
    ARMY_VALUE(
        nativeType = StatsHandlerHistoryType.armyValue,
        i18nKey = "gui.leaderboard.type.armyValue",
        shortBadge = "ARMY",
        signedPrefix = false,
    ),
    BUILDING_VALUE(
        nativeType = StatsHandlerHistoryType.buildingValue,
        i18nKey = "gui.leaderboard.type.buildingValue",
        shortBadge = "BUILDINGS",
        signedPrefix = false,
    ),
    TOTAL_VALUE(
        nativeType = StatsHandlerHistoryType.totalValue,
        i18nKey = "gui.leaderboard.type.totalValue",
        shortBadge = "TOTAL",
        signedPrefix = false,
    ),
}

data class EndGamePlayerRow(
    val teamId: Int,
    val allyTeam: Int,
    val allyLetter: String,
    val name: String,
    val colorArgb: Int,
    val isLocal: Boolean,
    val isAI: Boolean,
    val isSpectator: Boolean,
    val eliminated: Boolean,
    val unitsKilled: Int,
    val buildingsKilled: Int,
    val experimentalsKilled: Int,
    val unitsLost: Int,
    val buildingsLost: Int,
    val experimentalsLost: Int,
    val credits: Double,
    val income: Int,
) {
    val combatKilled: Int get() = unitsKilled + experimentalsKilled
    val combatLost: Int get() = unitsLost + experimentalsLost
    val totalKilled: Int get() = unitsKilled + buildingsKilled + experimentalsKilled
    val totalLost: Int get() = unitsLost + buildingsLost + experimentalsLost
}

data class EndGameAllianceRow(
    val allyTeam: Int,
    val allyLetter: String,
    val colorArgb: Int,
    val memberCount: Int,
    val isLocalAlliance: Boolean,
    val eliminated: Boolean,
    val unitsKilled: Int,
    val buildingsKilled: Int,
    val experimentalsKilled: Int,
    val unitsLost: Int,
    val buildingsLost: Int,
    val experimentalsLost: Int,
    val credits: Double,
    val income: Int,
) {
    val combatKilled: Int get() = unitsKilled + experimentalsKilled
    val combatLost: Int get() = unitsLost + experimentalsLost
    val totalKilled: Int get() = unitsKilled + buildingsKilled + experimentalsKilled
    val totalLost: Int get() = unitsLost + buildingsLost + experimentalsLost
}

data class EndGameHistoryPoint(
    val timeMs: Int,
    val value: Int,
)

data class EndGameHistorySeries(
    val key: String,
    val label: String,
    val colorArgb: Int,
    val allyTeam: Int,
    val isLocal: Boolean,
    val points: List<EndGameHistoryPoint>,
) {
    fun valueAtTime(timeMs: Int): Int {
        if (points.isEmpty()) return 0
        var last = points[0].value
        for (i in points.indices) {
            val pt = points[i]
            if (pt.timeMs > timeMs) return last
            last = pt.value
        }
        return last
    }
}

data class EndGameRelativeSlice(
    val timeMs: Int,
    val values: IntArray,
    val fractions: FloatArray,
)

data class EndGameChartDataset(
    val metric: EndGameChartMetric,
    val series: List<EndGameHistorySeries>,
    val minValue: Int,
    val maxValue: Int,
    val maxTimeMs: Int,
    val relativeSlices: List<EndGameRelativeSlice>,
) {
    val hasData: Boolean
        get() = series.any { it.points.isNotEmpty() } && maxTimeMs >= 0

    fun sliceIndexAtTime(timeMs: Int): Int {
        if (relativeSlices.isEmpty()) return -1
        var lo = 0
        var hi = relativeSlices.lastIndex
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (relativeSlices[mid].timeMs <= timeMs) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return best
    }
}

data class EndGameSummarySnapshot(
    val outcome: EndGameOutcome,
    val matchKind: EndGameMatchKind,
    val mapDisplayName: String,
    val durationMillis: Long,
    val survivalWave: Int?,
    val survivalDifficulty: String?,
    val localPlayer: EndGamePlayerRow?,
    val players: List<EndGamePlayerRow>,
    val alliances: List<EndGameAllianceRow>,
    val playerCharts: Map<EndGameChartMetric, EndGameChartDataset>,
    val allianceCharts: Map<EndGameChartMetric, EndGameChartDataset>,
    val canReturnToBattleroom: Boolean,
    val nextCampaignMapPath: String?,
) {
    val hasHistoryGraphs: Boolean
        get() = playerCharts.values.any { it.hasData } || allianceCharts.values.any { it.hasData }

    val hasMultipleAlliances: Boolean
        get() = alliances.size > 1 && alliances.any { it.memberCount > 1 }
}

internal fun shouldShowEndGameSummary(
    victoryScreenShown: Boolean,
    defeatScreenShown: Boolean,
    skipEndGamePopup: Boolean,
): Boolean = (victoryScreenShown || defeatScreenShown) && !skipEndGamePopup

internal fun resolveEndGameOutcome(
    victoryScreenShown: Boolean,
    defeatScreenShown: Boolean,
    isReplay: Boolean,
    isObserver: Boolean,
): EndGameOutcome? {
    if (!victoryScreenShown && !defeatScreenShown) return null
    return when {
        isReplay -> EndGameOutcome.REPLAY_FINISHED
        isObserver -> EndGameOutcome.OBSERVED_FINISHED
        defeatScreenShown && !victoryScreenShown -> EndGameOutcome.DEFEAT
        victoryScreenShown -> EndGameOutcome.VICTORY
        else -> EndGameOutcome.DEFEAT
    }
}

internal fun canAdvanceNextCampaignLevel(
    multiplayer: Boolean,
    isReplay: Boolean,
    victoryScreenShown: Boolean,
    defeatScreenShown: Boolean,
    nextMapPath: String?,
): Boolean =
    !multiplayer &&
        !isReplay &&
        victoryScreenShown &&
        !defeatScreenShown &&
        !nextMapPath.isNullOrBlank()

internal fun formatEndGameDuration(durationMillis: Long): String {
    val totalSeconds = (durationMillis.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(Locale.ROOT, hours, minutes, seconds)
    } else {
        "%02d:%02d".format(Locale.ROOT, minutes, seconds)
    }
}

internal fun formatEndGameMetricValue(metric: EndGameChartMetric, value: Int): String {
    val formattedAbs = NumberFormat.getIntegerInstance(Locale.US).format(abs(value.toLong()))
    return when {
        metric.signedPrefix && value >= 0 -> "+\$$formattedAbs"
        metric.signedPrefix && value < 0 -> "-\$$formattedAbs"
        value < 0 -> "-\$$formattedAbs"
        else -> "\$$formattedAbs"
    }
}

internal fun formatEndGameCompactAxisValue(metric: EndGameChartMetric, value: Int): String {
    val sign = when {
        value < 0 -> "-"
        metric.signedPrefix -> "+"
        else -> ""
    }
    val absVal = abs(value.toLong())
    val compact = when {
        absVal >= 1_000_000L -> "%.1fM".format(Locale.ROOT, absVal / 1_000_000.0)
        absVal >= 10_000L -> "%.0fk".format(Locale.ROOT, absVal / 1_000.0)
        absVal >= 1_000L -> "%.1fk".format(Locale.ROOT, absVal / 1_000.0)
        else -> absVal.toString()
    }
    return "$sign\$$compact"
}

internal fun formatEndGameKdRatio(kills: Int, losses: Int): String = when {
    kills <= 0 && losses <= 0 -> "0.00"
    losses <= 0 -> "∞"
    else -> "%.2f".format(Locale.ROOT, kills.toDouble() / losses.toDouble())
}

/**
 * Pure-Kotlin step-function summation across multiple history point streams.
 * Produces deduplicated, chronologically monotonic points without relying on native
 * StatsHandlerTeamHistory.interpolateHistoryItem.
 */
internal fun mergeHistorySeriesPoints(
    streams: List<List<EndGameHistoryPoint>>,
): List<EndGameHistoryPoint> {
    val nonEmpty = streams.filter { it.isNotEmpty() }
    if (nonEmpty.isEmpty()) return emptyList()
    if (nonEmpty.size == 1) return nonEmpty[0]

    val indices = IntArray(nonEmpty.size)
    val currentValues = IntArray(nonEmpty.size)
    val result = ArrayList<EndGameHistoryPoint>()

    while (true) {
        var nextTime = Int.MAX_VALUE
        for (i in nonEmpty.indices) {
            val stream = nonEmpty[i]
            val idx = indices[i]
            if (idx < stream.size) {
                val t = stream[idx].timeMs
                if (t < nextTime) nextTime = t
            }
        }
        if (nextTime == Int.MAX_VALUE) break

        for (i in nonEmpty.indices) {
            val stream = nonEmpty[i]
            var idx = indices[i]
            while (idx < stream.size && stream[idx].timeMs <= nextTime) {
                currentValues[i] = stream[idx].value
                idx++
            }
            indices[i] = idx
        }

        var sum = 0
        for (v in currentValues) sum += v
        if (result.isEmpty() || result.last().timeMs != nextTime) {
            result.add(EndGameHistoryPoint(nextTime, sum))
        } else {
            result[result.lastIndex] = EndGameHistoryPoint(nextTime, sum)
        }
    }
    return result
}

internal fun buildEndGameChartDataset(
    metric: EndGameChartMetric,
    series: List<EndGameHistorySeries>,
): EndGameChartDataset {
    var minValue = 0
    var maxValue = 0
    var maxTimeMs = 0
    for (s in series) {
        for (pt in s.points) {
            if (pt.value > maxValue) maxValue = pt.value
            if (pt.value < minValue) minValue = pt.value
            if (pt.timeMs > maxTimeMs) maxTimeMs = pt.timeMs
        }
    }

    val slices = buildRelativeSlices(series)
    return EndGameChartDataset(
        metric = metric,
        series = series,
        minValue = minValue,
        maxValue = maxValue,
        maxTimeMs = maxTimeMs,
        relativeSlices = slices,
    )
}

private fun buildRelativeSlices(series: List<EndGameHistorySeries>): List<EndGameRelativeSlice> {
    val count = series.size
    if (count == 0) return emptyList()
    if (series.all { it.points.isEmpty() }) return emptyList()

    val indices = IntArray(count)
    val current = IntArray(count)
    val slices = ArrayList<EndGameRelativeSlice>()
    var iterations = 0
    val maxIterations = 1_000_000

    while (iterations++ < maxIterations) {
        var nextTime = Int.MAX_VALUE
        for (i in 0 until count) {
            val pts = series[i].points
            val idx = indices[i]
            if (idx < pts.size) {
                val t = pts[idx].timeMs
                if (t < nextTime) nextTime = t
            }
        }
        if (nextTime == Int.MAX_VALUE) break

        for (i in 0 until count) {
            val pts = series[i].points
            var idx = indices[i]
            while (idx < pts.size && pts[idx].timeMs <= nextTime) {
                current[i] = pts[idx].value
                idx++
            }
            indices[i] = idx
        }

        val valuesCopy = current.copyOf()
        val fractions = FloatArray(count)
        var positiveSum = 0.0
        for (v in valuesCopy) {
            if (v > 0) positiveSum += v.toDouble()
        }
        if (positiveSum > 0.0) {
            for (i in 0 until count) {
                fractions[i] = if (valuesCopy[i] > 0) (valuesCopy[i].toDouble() / positiveSum).toFloat() else 0f
            }
        }
        slices.add(EndGameRelativeSlice(timeMs = nextTime, values = valuesCopy, fractions = fractions))
    }
    return slices
}

internal fun aggregateAllianceRows(
    players: List<EndGamePlayerRow>,
    allianceColorLookup: (Int) -> Int = { allyTeam ->
        players.firstOrNull { it.allyTeam == allyTeam }?.colorArgb ?: 0xFF4CC9F0.toInt()
    },
): List<EndGameAllianceRow> {
    val combatants = players.filterNot { it.isSpectator }
    if (combatants.isEmpty()) return emptyList()
    return combatants
        .groupBy { it.allyTeam }
        .entries
        .sortedBy { it.key }
        .map { (allyTeam, members) ->
            val letter = members.firstOrNull()?.allyLetter?.takeIf(String::isNotBlank)
                ?: allianceLetterFallback(allyTeam)
            EndGameAllianceRow(
                allyTeam = allyTeam,
                allyLetter = letter,
                colorArgb = allianceColorLookup(allyTeam),
                memberCount = members.size,
                isLocalAlliance = members.any { it.isLocal },
                eliminated = members.all { it.eliminated },
                unitsKilled = members.sumOf { it.unitsKilled },
                buildingsKilled = members.sumOf { it.buildingsKilled },
                experimentalsKilled = members.sumOf { it.experimentalsKilled },
                unitsLost = members.sumOf { it.unitsLost },
                buildingsLost = members.sumOf { it.buildingsLost },
                experimentalsLost = members.sumOf { it.experimentalsLost },
                credits = members.sumOf { it.credits },
                income = members.sumOf { it.income },
            )
        }
        .sortedWith(
            compareByDescending<EndGameAllianceRow> { !it.eliminated }
                .thenByDescending { it.isLocalAlliance }
                .thenByDescending { it.totalKilled }
                .thenBy { it.allyTeam }
        )
}

internal fun allianceLetterFallback(allyTeam: Int): String =
    if (allyTeam in 0..25) ('A' + allyTeam).toString() else (allyTeam + 1).toString()

internal fun sampleEndGameSummary(engine: GameEngine): EndGameSummarySnapshot? {
    if (!shouldShowEndGameSummary(engine.victoryScreenShown, engine.defeatScreenShown, engine.skipEndGamePopup)) {
        return null
    }
    val isReplay = engine.replayEngine?.isPlayingReplay == true
    val isMultiplayer = engine.isMultiplayer
    val isSandbox = engine.networkEngine?.sandboxMode == true
    val mapPath = engine.currentMapPath?.takeIf(String::isNotBlank)
        ?: engine.networkEngine?.currentGameMapPath?.takeIf(String::isNotBlank)
        ?: ""
    val normalizedPath = mapPath.replace('\\', '/')
    val isSurvival = engine.triggerEngine?.survivalMap == true
    val isCampaign = normalizedPath.startsWith("maps/normal/") ||
        normalizedPath.startsWith("maps/challenge/") ||
        normalizedPath.startsWith("maps/survival/")

    val localTeam = if (isCampaign && !isMultiplayer) {
        engine.playerTeam ?: engine.networkEngine?.localTeam
    } else {
        engine.networkEngine?.localTeam ?: engine.playerTeam
    }
    val localTeamId = localTeam?.teamId ?: -1
    val localIsObserver = localTeam?.isSpectator == true

    val outcome = resolveEndGameOutcome(
        victoryScreenShown = engine.victoryScreenShown,
        defeatScreenShown = engine.defeatScreenShown,
        isReplay = isReplay,
        isObserver = localIsObserver,
    ) ?: return null

    val matchKind = when {
        isReplay -> EndGameMatchKind.REPLAY
        isMultiplayer -> EndGameMatchKind.MULTIPLAYER
        isSurvival -> EndGameMatchKind.SURVIVAL
        isSandbox -> EndGameMatchKind.SANDBOX
        isCampaign -> EndGameMatchKind.CAMPAIGN
        else -> EndGameMatchKind.SKIRMISH
    }

    val durationMillis = engine.gameTimeMillis.toLong().coerceAtLeast(0L)
    val survivalWave = if (isSurvival) engine.triggerEngine?.currentWaveIndex else null
    val survivalDifficulty = if (isSurvival && engine.triggerEngine?.survivalWavesClassic == false) {
        runCatching { engine.networkEngine.getAIDifficultyName(engine.triggerEngine.aiDifficulty) }.getOrNull()
    } else {
        null
    }

    val mapDisplayName = resolveMapDisplayName(engine, normalizedPath)
    val statsHandler = engine.statsHandler
    @Suppress("UNCHECKED_CAST")
    val statsWithHistory: List<StatsHandlerTeamStats> = runCatching {
        statsHandler?.teamStatsWithHistory as? List<StatsHandlerTeamStats> ?: emptyList()
    }.getOrDefault(emptyList())
    val historyTeamIds = statsWithHistory.mapTo(hashSetOf()) { it.history.teamId }
    val populatedTeamIds = runCatching {
        NativeUnit.unitList.asSequence()
            .filterIsInstance<NativeUnit>()
            .mapNotNull { it.team?.teamId }
            .toSet()
    }.getOrDefault(emptySet())

    val playerRows = ArrayList<EndGamePlayerRow>()
    for (teamId in 0 until Team.maxTeamId) {
        val team = Team.getTeam(teamId) ?: continue
        val teamStats = runCatching { statsHandler?.getTeamStats(team) }.getOrNull()
        val hadCombat = teamStats != null && (
            teamStats.unitsKilled + teamStats.buildingsKilled + teamStats.experimentalsKilled +
                teamStats.unitsLost + teamStats.buildingsLost + teamStats.experimentalsLost > 0
            )
        val hasHistory = teamId in historyTeamIds
        val hasUnits = teamId in populatedTeamIds
        val isLocal = teamId == localTeamId
        if (!isMultiplayer && !isLocal && !hadCombat && !hasHistory && !hasUnits) continue
        if (team.isSpectator && !isLocal && !isMultiplayer) continue

        val income = runCatching {
            teamStats?.history
                ?.takeIf { it.hasHistory() }
                ?.getValueAtTime(
                    StatsHandlerHistoryType.income,
                    durationMillis.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                ) ?: LeaderboardColumn.income.getValueForTeam(team)
        }.getOrDefault(0)

        val allyLetter = runCatching { Team.getLetterForTeamId(team.allyTeam) }
            .getOrNull()
            ?.takeIf(String::isNotBlank)
            ?: allianceLetterFallback(team.allyTeam)
        val displayName = team.name?.takeIf(String::isNotBlank) ?: "Team ${teamId + 1}"

        playerRows.add(
            EndGamePlayerRow(
                teamId = teamId,
                allyTeam = team.allyTeam,
                allyLetter = allyLetter,
                name = displayName,
                colorArgb = runCatching { team.color }.getOrDefault(0xFF4CC9F0.toInt()),
                isLocal = isLocal,
                isAI = team.isAI,
                isSpectator = team.isSpectator,
                eliminated = team.defeated || team.wipedOut,
                unitsKilled = teamStats?.unitsKilled ?: 0,
                buildingsKilled = teamStats?.buildingsKilled ?: 0,
                experimentalsKilled = teamStats?.experimentalsKilled ?: 0,
                unitsLost = teamStats?.unitsLost ?: 0,
                buildingsLost = teamStats?.buildingsLost ?: 0,
                experimentalsLost = teamStats?.experimentalsLost ?: 0,
                credits = team.credits,
                income = income,
            )
        )
    }

    val sortedPlayers = playerRows.sortedWith(
        compareBy<EndGamePlayerRow> { it.isSpectator }
            .thenByDescending { !it.eliminated }
            .thenByDescending { it.isLocal }
            .thenBy { it.allyTeam }
            .thenByDescending { it.totalKilled }
            .thenBy { it.teamId }
    )
    val localRow = sortedPlayers.firstOrNull { it.isLocal }

    val alliances = aggregateAllianceRows(sortedPlayers) { allyTeam ->
        runCatching { Team.lookupTeamColor(allyTeam) }
            .getOrElse { sortedPlayers.firstOrNull { it.allyTeam == allyTeam }?.colorArgb ?: 0xFF4CC9F0.toInt() }
    }

    val playerCharts = EnumMapBuilder.buildCharts { metric ->
        val seriesList = statsWithHistory.mapNotNull { teamStats ->
            val tId = teamStats.history.teamId
            val team = Team.getTeam(tId) ?: return@mapNotNull null
            val pts = extractHistoryPoints(teamStats, metric.nativeType)
            EndGameHistorySeries(
                key = "p_$tId",
                label = team.name?.takeIf(String::isNotBlank) ?: "Team ${tId + 1}",
                colorArgb = runCatching { team.color }.getOrDefault(0xFF4CC9F0.toInt()),
                allyTeam = team.allyTeam,
                isLocal = tId == localTeamId,
                points = pts,
            )
        }
        buildEndGameChartDataset(metric, seriesList)
    }

    val allianceCharts = EnumMapBuilder.buildCharts { metric ->
        val byAlliance = linkedMapOf<Int, MutableList<Pair<Team, List<EndGameHistoryPoint>>>>()
        for (teamStats in statsWithHistory) {
            val tId = teamStats.history.teamId
            val team = Team.getTeam(tId) ?: continue
            val pts = extractHistoryPoints(teamStats, metric.nativeType)
            byAlliance.getOrPut(team.allyTeam) { mutableListOf() }.add(team to pts)
        }
        val seriesList = byAlliance.entries
            .sortedBy { it.key }
            .map { (allyTeam, members) ->
                val letter = runCatching { Team.getLetterForTeamId(allyTeam) }
                    .getOrNull()
                    ?.takeIf(String::isNotBlank)
                    ?: allianceLetterFallback(allyTeam)
                val color = runCatching { Team.lookupTeamColor(allyTeam) }
                    .getOrElse { members.firstOrNull()?.first?.let { runCatching { it.color }.getOrNull() } ?: 0xFF4CC9F0.toInt() }
                EndGameHistorySeries(
                    key = "a_$allyTeam",
                    label = "Team $letter",
                    colorArgb = color,
                    allyTeam = allyTeam,
                    isLocal = members.any { it.first.teamId == localTeamId },
                    points = mergeHistorySeriesPoints(members.map { it.second }),
                )
            }
        buildEndGameChartDataset(metric, seriesList)
    }

    val canReturnRoom = runCatching { nativePauseMenuOptions(engine).returnRoom }.getOrDefault(false)
    val rawNextMap = if (!isMultiplayer && !isReplay && engine.victoryScreenShown && !engine.defeatScreenShown && mapPath.isNotBlank()) {
        runCatching {
            if (GameEngine.getMapLevel(mapPath) != null) GameEngine.findNextMapLevelFile(mapPath) else null
        }.getOrNull()
    } else {
        null
    }
    val nextCampaignMapPath = rawNextMap?.takeIf {
        canAdvanceNextCampaignLevel(
            multiplayer = isMultiplayer,
            isReplay = isReplay,
            victoryScreenShown = engine.victoryScreenShown,
            defeatScreenShown = engine.defeatScreenShown,
            nextMapPath = it,
        )
    }

    return EndGameSummarySnapshot(
        outcome = outcome,
        matchKind = matchKind,
        mapDisplayName = mapDisplayName,
        durationMillis = durationMillis,
        survivalWave = survivalWave,
        survivalDifficulty = survivalDifficulty,
        localPlayer = localRow,
        players = sortedPlayers,
        alliances = alliances,
        playerCharts = playerCharts,
        allianceCharts = allianceCharts,
        canReturnToBattleroom = canReturnRoom,
        nextCampaignMapPath = nextCampaignMapPath,
    )
}

private object EnumMapBuilder {
    inline fun buildCharts(
        factory: (EndGameChartMetric) -> EndGameChartDataset,
    ): Map<EndGameChartMetric, EndGameChartDataset> =
        EndGameChartMetric.entries.associateWith(factory)
}

private fun extractHistoryPoints(
    teamStats: StatsHandlerTeamStats,
    type: StatsHandlerHistoryType,
): List<EndGameHistoryPoint> {
    val rawList = runCatching { teamStats.history.getHistoryList(type) }.getOrNull() ?: return emptyList()
    if (rawList.isEmpty()) return emptyList()
    val points = ArrayList<EndGameHistoryPoint>(rawList.size)
    for (item in rawList) {
        val entry = item as? StatsHandlerHistoryItem ?: continue
        points.add(EndGameHistoryPoint(timeMs = entry.time, value = entry.value))
    }
    return points
}

private fun resolveMapDisplayName(engine: GameEngine, normalizedPath: String): String {
    if (normalizedPath.isNotBlank()) {
        val friendly = runCatching { MapNames.getPrettyMapName(normalizedPath) }.getOrNull()
        if (!friendly.isNullOrBlank()) return friendly
    }
    val netName = runCatching { engine.networkEngine?.mapDisplayName }.getOrNull()
    if (!netName.isNullOrBlank()) return netName
    return normalizedPath.substringAfterLast('/').removeSuffix(".tmx").ifBlank { "BATTLEFIELD" }
}
