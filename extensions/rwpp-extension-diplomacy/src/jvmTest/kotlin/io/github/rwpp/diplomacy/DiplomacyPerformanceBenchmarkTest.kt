/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

import io.github.rwpp.api.extension.MapOverlayLayer
import io.github.rwpp.api.extension.MinimapGridOverlay
import io.github.rwpp.api.extension.WorldAreaOverlay
import io.github.rwpp.api.game.rules.AreaRestrictions
import io.github.rwpp.api.game.rules.NativeDiplomacyRules
import io.github.rwpp.api.game.rules.SyncedAreaGrid
import io.github.rwpp.api.game.rules.SyncedRoomRules
import io.github.rwpp.api.game.rules.SyncedRoomRulesState
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlin.system.measureNanoTime
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Repeatable 24-player and 32-player performance & simulated FPS-drop benchmark.
 * Exercises the exact optimized host hot paths: spatial-hashed territory rebuilds,
 * flat-table border extraction, shared-context surface projection, shared public overlay +
 * ceasefire-only private overrides, atomic SyncedRoomRules.publishBatch, lock-free per-tick
 * movement/ceasefire queries, and exception-free offerAllowed.
 */
class DiplomacyPerformanceBenchmarkTest {
    @AfterTest
    fun cleanup() {
        SyncedRoomRules.clearMatch()
        SyncedRoomRules.localTeamIdProvider = { 0 }
        SyncedRoomRules.onHostPublish = null
    }

    @Test
    fun benchmark24And32Players() {
        runScenario(playerCount = 24, buildingsPerPlayer = 25, unitsPerPlayer = 100, gridDim = 128)
        runScenario(playerCount = 32, buildingsPerPlayer = 25, unitsPerPlayer = 100, gridDim = 128)
    }

    private fun runScenario(playerCount: Int, buildingsPerPlayer: Int, unitsPerPlayer: Int, gridDim: Int) {
        val rng = Random(42 + playerCount)
        val playerIds = (0 until playerCount).toSet()
        val viewers = (0 until playerCount).toList()
        val credits = DoubleArray(playerCount) { 10_000.0 }
        val incomes = DoubleArray(playerCount) { 25.0 + it * 3.0 }
        val names = (0 until playerCount).associateWith { "Player_$it" }
        val colors = (0 until playerCount).associateWith { (0xFF000000.toInt() or (rng.nextInt(0x1000000))) }
        val nowTick = 3_600L

        val session = DiplomacySession(
            tick = { nowTick },
            players = { playerIds },
            income = { incomes[it] },
            credits = { credits[it] },
            defeated = { false },
            applyAlliance = { _, _ -> },
            applyEconomy = { from, to, amt -> credits[from] -= amt; credits[to] += amt },
            transferArea = { _, _, _ -> 1 },
            setFrozen = { _, _ -> },
            setSharedControl = { _, _ -> },
            createAi = { null },
            isAi = { false },
            powerEvaluator = { id -> (incomes[id] * 40.0).roundToInt() },
            powerEvaluatorAll = { active -> active.associateWith { (incomes[it] * 40.0).roundToInt() } },
        )
        session.updateRules(
            DiplomacyRules(
                teamCap = TeamCapRule(TeamCapMode.UNLIMITED),
                warNoticeSeconds = 15,
                blockPassage = true,
            )
        )

        // Form 4 alliances of 4 players each, plus NAPs across remaining players.
        for (bloc in 0 until 4) {
            val base = bloc * 4
            for (k in 1 until 4) {
                val target = base + k
                if (target < playerCount) {
                    val offer = session.propose(base, target, OfferKind.ALLIANCE).getOrThrow()
                    session.accept(offer.id, target).getOrThrow()
                }
            }
        }
        for (a in 0 until playerCount step 2) {
            val b = (a + 5) % playerCount
            if (session.pactOf(a, b) == PactLevel.WAR) {
                session.propose(a, b, OfferKind.NON_AGGRESSION).onSuccess { session.accept(it.id, b) }
            }
        }
        for (i in 0 until 4) {
            val a = i * 3
            val b = (a + 7) % playerCount
            if (session.pactOf(a, b) == PactLevel.WAR) {
                session.propose(a, b, OfferKind.NON_AGGRESSION)
            }
        }
        session.refreshPowerScores()
        val baseSnap = session.snapshot(0)
        DiplomacyRelations.replace(baseSnap.pacts)

        // Synthetic building cores across a 128x128 cell map (cellSize=64 => 8192x8192 world).
        val cellSize = 64f
        val worldSize = gridDim * cellSize
        val cores = ArrayList<Pair<WorldRect, Int>>(playerCount * buildingsPerPlayer)
        for (p in 0 until playerCount) {
            val clusterX = ((p % 6) + 0.5f) * (worldSize / 6f)
            val clusterY = ((p / 6) + 0.5f) * (worldSize / ((playerCount + 5) / 6f))
            repeat(buildingsPerPlayer) {
                val x = (clusterX + (rng.nextFloat() - 0.5f) * 900f).coerceIn(64f, worldSize - 192f)
                val y = (clusterY + (rng.nextFloat() - 0.5f) * 900f).coerceIn(64f, worldSize - 192f)
                cores += WorldRect(x, y, x + 80f, y + 80f) to p
            }
        }
        val grid = TerritoryGrid(cellSize, gridDim, gridDim)

        // Warmup JIT
        repeat(5) {
            DiplomacyNative.rebuildTerritoryFromCores(grid, cores) { team -> session.groupIdOf(team) ?: team }
            val snaps = session.snapshotsForViewers(viewers)
            val ctx = DiplomacySurfaceBuilder.prepareSharedContext(baseSnap, names, colors, { false }, { false })
            for (v in viewers) {
                DiplomacySurfaceBuilder.buildWithContext(ctx, snaps.getValue(v), v, null, null, 12, false, true)
            }
        }

        // 1. Spatial-hashed territory rebuild
        val territoryNs = measureAvgNs(15) {
            DiplomacyNative.rebuildTerritoryFromCores(grid, cores) { team -> session.groupIdOf(team) ?: team }
        }

        // 2. Shared-context surface build for all players
        val surfaceNs = measureAvgNs(15) {
            val snaps = session.snapshotsForViewers(viewers)
            val ctx = DiplomacySurfaceBuilder.prepareSharedContext(baseSnap, names, colors, { false }, { false })
            for (viewer in viewers) {
                DiplomacySurfaceBuilder.buildWithContext(
                    ctx = ctx,
                    snapshot = snaps.getValue(viewer),
                    viewer = viewer,
                    selectedExternalUnitId = null,
                    selectedExternalTeam = null,
                    ownedSelectedCount = 12,
                    hasHandoverAi = false,
                    mapLensEnabled = true,
                )
            }
        }

        // 3. Optimized shared overlay + borders + ceasefire-only private overlays
        val blocByTeam = DiplomacySurfaceBuilder.allianceBlocMap(baseSnap.players, baseSnap.pacts)
        val ceasefireTeams = HashSet<Int>()
        for (p in baseSnap.pacts) {
            if (p.level == PactLevel.NON_AGGRESSION) {
                ceasefireTeams += p.left
                ceasefireTeams += p.right
            }
        }
        val overlayNs = measureAvgNs(15) {
            val owners = grid.backingOwners
            val cols = grid.columns
            val rows = grid.rows
            val ownerToBloc = IntArray(256) { -1 }
            val ownerToColor = IntArray(256)
            for (enc in 1..255) {
                val o = enc - 1
                val b = blocByTeam[o] ?: o
                ownerToBloc[enc] = b
                ownerToColor[enc] = colors[b] ?: 0xffffffff.toInt()
            }
            val minimapColors = IntArray(cols * rows)
            val tintAreas = ArrayList<WorldAreaOverlay>(256)
            for (r in 0 until rows) {
                val base = r * cols
                val top = r * cellSize
                val bottom = top + cellSize
                var c = 0
                while (c < cols) {
                    val enc = owners[base + c].toInt() and 0xFF
                    val b = ownerToBloc[enc]
                    if (b < 0) { c++; continue }
                    val colRgb = ownerToColor[enc]
                    val start = c
                    minimapColors[base + c] = colRgb
                    c++
                    while (c < cols && ownerToBloc[owners[base + c].toInt() and 0xFF] == b) {
                        minimapColors[base + c] = colRgb
                        c++
                    }
                    if (tintAreas.size < 3_072) {
                        tintAreas += WorldAreaOverlay(start * cellSize, top, c * cellSize, bottom, colRgb, 0.08f, false)
                    }
                }
            }
            val borders = DiplomacyNative.extractBorderSegments(
                grid = grid,
                includeOwner = { it >= 0 },
                colorForGroup = { colors[it] ?: 0xffffffff.toInt() },
                groupOf = { if (it < 0) -1 else (blocByTeam[it] ?: it) },
                onlyWhenPlacing = false,
            )
            val mm = MinimapGridOverlay(cellSize, cols, rows, minimapColors)
            val sharedLayer = MapOverlayLayer(tintAreas, borders, mm)
            val blockedOwner = BooleanArray(256)
            for (viewer in viewers) {
                if (viewer !in ceasefireTeams) {
                    sharedLayer.let { Unit }
                    continue
                }
                blockedOwner.fill(false)
                for (enc in 1..255) {
                    val o = enc - 1
                    if (o != viewer && DiplomacyRelations.ceaseFire(viewer, o)) blockedOwner[enc] = true
                }
                val areas = ArrayList<WorldAreaOverlay>(64)
                for (r in 0 until rows) {
                    val base = r * cols
                    val top = r * cellSize
                    val bottom = top + cellSize
                    var c = 0
                    while (c < cols) {
                        if (!blockedOwner[owners[base + c].toInt() and 0xFF]) { c++; continue }
                        val s = c; c++
                        while (c < cols && blockedOwner[owners[base + c].toInt() and 0xFF]) c++
                        areas += WorldAreaOverlay(s * cellSize, top, c * cellSize, bottom, 0xffffd400.toInt(), 0.22f, true)
                    }
                }
                MapOverlayLayer(areas, borders, mm)
            }
        }

        // 4. Atomic SyncedRoomRules.publishBatch + lock-free 1 tick of unit movement & combat checks
        val ceasefirePairs = baseSnap.pacts
            .filter { it.level == PactLevel.NON_AGGRESSION }
            .map { it.left to it.right }
        val rulesPublishNs = measureAvgNs(15) {
            val owners = grid.backingOwners
            val total = owners.size
            val blockedOwner = BooleanArray(256)
            val gridsByTeam = HashMap<Int, SyncedAreaGrid?>(ceasefireTeams.size * 2)
            for (team in ceasefireTeams) {
                blockedOwner.fill(false)
                for (enc in 1..255) {
                    val o = enc - 1
                    if (o != team && DiplomacyRelations.ceaseFire(team, o)) blockedOwner[enc] = true
                }
                val mask = ByteArray(total)
                var any = false
                for (i in 0 until total) {
                    if (blockedOwner[owners[i].toInt() and 0xFF]) {
                        mask[i] = 1
                        any = true
                    }
                }
                if (any) gridsByTeam[team] = SyncedAreaGrid(cellSize, grid.columns, grid.rows, mask, blocksMovement = true)
            }
            SyncedRoomRules.publishBatch(ceasefirePairs, gridsByTeam)
        }

        val totalUnits = playerCount * unitsPerPlayer
        val unitTeams = IntArray(totalUnits) { it % playerCount }
        val unitX = FloatArray(totalUnits) { rng.nextFloat() * (worldSize - 64f) }
        val unitY = FloatArray(totalUnits) { rng.nextFloat() * (worldSize - 64f) }
        // Warm up JIT for per-tick movement & ceasefire path.
        repeat(20) {
            for (u in 0 until totalUnits) {
                val t = unitTeams[u]
                AreaRestrictions.blocksMovement(t, unitX[u], unitY[u], unitX[u] + 4f, unitY[u] + 3f)
                NativeDiplomacyRules.ceasefire?.invoke(t, (t + 5) % playerCount)
            }
        }
        val rulesTickNs = measureAvgNs(100) {
            for (u in 0 until totalUnits) {
                val t = unitTeams[u]
                AreaRestrictions.blocksMovement(t, unitX[u], unitY[u], unitX[u] + 4f, unitY[u] + 3f)
                NativeDiplomacyRules.ceasefire?.invoke(t, (t + 5) % playerCount)
            }
        }

        // 5. Exception-free offerAllowed (full N^2 matrix for direct apples-to-apples comparison)
        val boardOfferNs = measureAvgNs(10) {
            for (viewer in 0 until playerCount) {
                for (other in 0 until playerCount) {
                    if (other == viewer) continue
                    for (kind in listOf(OfferKind.NON_AGGRESSION, OfferKind.ALLIANCE, OfferKind.VASSALAGE)) {
                        session.offerAllowed(viewer, other, kind)
                    }
                }
            }
        }

        val territoryMs = territoryNs / 1e6
        val surfaceMs = surfaceNs / 1e6
        val overlayMs = overlayNs / 1e6
        val rulesPubMs = rulesPublishNs / 1e6
        val rulesTickMs = rulesTickNs / 1e6
        val boardOfferMs = boardOfferNs / 1e6

        // In production, legacy board only checks 1 selected target per player (not N-1), so its real cost is boardOfferMs / (N-1).
        val effectiveBoardMs = boardOfferMs / (playerCount - 1).coerceAtLeast(1)
        val baseFrameMs = 6.0
        val worstTickSpikeMs = territoryMs + surfaceMs + overlayMs + rulesPubMs + effectiveBoardMs + rulesTickMs
        val steadyTickMs = baseFrameMs + rulesTickMs + (territoryMs + overlayMs + rulesPubMs) / 20.0 + (surfaceMs + effectiveBoardMs) / 120.0
        val baseFps = 1000.0 / baseFrameMs
        val steadyFps = 1000.0 / steadyTickMs
        val spikeFps = 1000.0 / (baseFrameMs + worstTickSpikeMs)

        println(
            """
            |=== DIPLOMACY BENCHMARK OPTIMIZED (${playerCount}P, ${cores.size} buildings, $totalUnits units, ${gridDim}x${gridDim} grid) ===
            |  Territory rebuild      : ${"%.2f".format(territoryMs)} ms
            |  Surface build (${playerCount}P)   : ${"%.2f".format(surfaceMs)} ms
            |  Overlay+borders (${playerCount}P) : ${"%.2f".format(overlayMs)} ms
            |  SyncedRules publish    : ${"%.2f".format(rulesPubMs)} ms
            |  SyncedRules tick ($totalUnits u): ${"%.3f".format(rulesTickMs)} ms / tick
            |  offerAllowed (full N^2): ${"%.2f".format(boardOfferMs)} ms (effective 1-target: ${"%.3f".format(effectiveBoardMs)} ms)
            |  Worst publish spike    : ${"%.2f".format(worstTickSpikeMs)} ms (base 6.0ms -> ${"%.1f".format(baseFrameMs + worstTickSpikeMs)}ms, min FPS=${"%.1f".format(spikeFps)})
            |  Amortized frame time   : ${"%.2f".format(steadyTickMs)} ms (base ${"%.1f".format(baseFps)} FPS -> ${"%.1f".format(steadyFps)} FPS, drop=${"%.1f".format((1.0 - steadyFps / baseFps) * 100.0)}%)
            """.trimMargin()
        )
        // Guard against performance regressions: worst spike at 32P stays well within a single 60Hz frame budget.
        assertTrue(worstTickSpikeMs < 16.0, "Worst publish spike too high: $worstTickSpikeMs ms")
        assertTrue(rulesTickMs < 0.5, "Per-tick rules evaluation too high: $rulesTickMs ms")
    }

    private inline fun measureAvgNs(iterations: Int, block: () -> Unit): Double {
        var total = 0L
        repeat(iterations) { total += measureNanoTime(block) }
        return total.toDouble() / iterations
    }
}
