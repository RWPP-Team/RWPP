/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor

import io.github.rwpp.api.game.map.MapPreviewRaster
import io.github.rwpp.api.game.map.decodeMapPreviewImage
import io.github.rwpp.api.game.map.encodeMapPreviewPng
import io.github.rwpp.api.ui.navigation.PauseMenuAction
import io.github.rwpp.api.ui.navigation.PauseMenuActions
import io.github.rwpp.mapeditor.editor.PlaytestController
import io.github.rwpp.mapeditor.game.BUILTIN_UNITS
import io.github.rwpp.mapeditor.game.BuiltinTilesets
import io.github.rwpp.mapeditor.game.CLIENT_TEAM_SWATCHES
import io.github.rwpp.mapeditor.game.GameAssetSource
import io.github.rwpp.mapeditor.game.LiveClientCatalog
import io.github.rwpp.mapeditor.game.WaveSpawnGroup
import kotlinx.coroutines.runBlocking
import io.github.rwpp.mapeditor.game.MapFactory
import io.github.rwpp.mapeditor.game.MapValidator
import io.github.rwpp.mapeditor.game.NewMapOptions
import io.github.rwpp.mapeditor.game.Severity
import io.github.rwpp.mapeditor.game.SpawnUnitEntry
import io.github.rwpp.mapeditor.game.SpawnUnits
import io.github.rwpp.mapeditor.game.Survival
import io.github.rwpp.mapeditor.game.TileRaster
import io.github.rwpp.mapeditor.tmx.FLIP_H
import io.github.rwpp.mapeditor.tmx.TmxMap
import io.github.rwpp.mapeditor.tmx.TmxObject
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.TmxOptimizer
import io.github.rwpp.mapeditor.tmx.TmxTileLayer
import io.github.rwpp.mapeditor.tmx.TmxTileset
import io.github.rwpp.mapeditor.tmx.rawGid
import io.github.rwpp.mapeditor.tmx.tmxProperties
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GameRulesAndOptimizerTest {
    @Test
    fun spawnUnitsRoundtrip() {
        val parsed = SpawnUnits.parse("tank*3, heavyTank(gridAlign=true), megaTank*2(team=1)")
        assertEquals(3, parsed.size)
        assertEquals(SpawnUnitEntry("tank", 3, ""), parsed[0])
        assertEquals(SpawnUnitEntry("heavyTank", 1, "gridAlign=true"), parsed[1])
        assertEquals(SpawnUnitEntry("megaTank", 2, "team=1"), parsed[2])
        assertEquals("tank*3, heavyTank(gridAlign=true), megaTank*2(team=1)", SpawnUnits.serialize(parsed))
    }

    @Test
    fun survivalWavesParseAndSerialize() {
        val raw = """
            +0:30 Prepare
            +1:30 Wave 1 [lockSpawn] - 4 tank, 2 heavyTank
            ![unlockSpawn]
            bad line
        """.trimIndent()
        val waves = Survival.parse(raw)
        assertEquals(4, waves.size)
        assertEquals(30, waves[0].absoluteSec)
        assertEquals(120, waves[1].absoluteSec)
        assertEquals(listOf("lockSpawn"), waves[1].options)
        assertEquals(2, waves[1].units.size)
        assertEquals(listOf("unlockSpawn"), waves[2].options)
        assertNotNull(waves[3].errorKey)

        val clean = waves.take(3)
        val reserialized = Survival.serialize(clean)
        val reparsed = Survival.parse(reserialized)
        assertEquals(3, reparsed.size)
        assertEquals(120, reparsed[1].absoluteSec)
        assertEquals(4, reparsed[1].units[0].count)
        assertEquals("tank", reparsed[1].units[0].unit)
    }

    @Test
    fun validatorDetectsRequiredLayersEmptyGroundAndTriggers() {
        val map = TmxMap(width = 4, height = 4)
        val ground = TmxTileLayer("Ground", 4, 4)
        ground.data.fill(1)
        ground.data[5] = 0 // empty hole
        map.tilesets += TmxTileset(firstGid = 1, name = "grass", tileCount = 4, columns = 2)
        map.layers += ground
        // Missing Items intentionally
        val triggers = TmxObjectGroup("Triggers")
        triggers.objects += TmxObject(1, "spawn1", "unitAdd", 20.0, 20.0, 20.0, 20.0)
        triggers.objects += TmxObject(2, "move1", "move", 20.0, 20.0, 20.0, 20.0)
        map.layers += triggers

        val issues = MapValidator.validate(map)
        assertTrue(issues.any { it.id == "ground-empty" && it.severity == Severity.ERROR })
        assertTrue(issues.any { it.id == "missing-items" && it.severity == Severity.ERROR })
        assertTrue(issues.any { it.id == "unitadd-team-1" && it.severity == Severity.ERROR })
        assertTrue(issues.any { it.id == "unitadd-spawn-1" && it.severity == Severity.ERROR })
        assertTrue(issues.any { it.id == "move-target-2" && it.severity == Severity.ERROR })
    }

    @Test
    fun optimizerCompactsUnusedEmbeddedCustomTilesAndPreservesFlipBits() {
        // Build a 2x2 tileset (4 tiles of 4x4 pixels each => 8x8 image), use only localId=3 (bottom-right)
        val pixels = IntArray(8 * 8)
        val marker = 0xFF11AA22.toInt()
        for (y in 4 until 8) for (x in 4 until 8) pixels[y * 8 + x] = marker
        val png = encodeMapPreviewPng(MapPreviewRaster(8, 8, pixels))
        val tileset = TmxTileset(
            firstGid = 10,
            name = "custom",
            tileWidth = 4,
            tileHeight = 4,
            tileCount = 4,
            columns = 2,
            image = "custom.png",
            imageWidth = 8,
            imageHeight = 8,
            properties = tmxProperties(TmxTileset.EMBEDDED_PNG to Base64.getEncoder().encodeToString(png)),
        ).also {
            it.tileProperties[3] = tmxProperties("tag" to "kept")
            it.builtin = false
        }

        val map = TmxMap(width = 2, height = 1, tileWidth = 4, tileHeight = 4)
        map.tilesets += tileset
        val ground = TmxTileLayer("Ground", 2, 1, intArrayOf(13, 13 or FLIP_H))
        map.layers += ground

        val raster = TileRaster(8, 8, pixels)
        val result = TmxOptimizer.compactForSerialization(map) { if (it === tileset) raster else null }
        assertEquals(1, result.stats.compactedTilesets)
        assertEquals(2, result.stats.remappedGids)

        val outTs = result.map.tilesets[0]
        assertEquals(1, outTs.tileCount)
        assertEquals(4, outTs.imageWidth)
        assertEquals(4, outTs.imageHeight)
        assertEquals("kept", outTs.tileProperties[0]?.get("tag"))

        val outGround = result.map.layers[0] as TmxTileLayer
        assertEquals(10, outGround.data[0])
        assertEquals(10 or FLIP_H, outGround.data[1])
        assertEquals(10, rawGid(outGround.data[1]))

        val decoded = decodeMapPreviewImage(Base64.getDecoder().decode(outTs.embeddedPng!!))
        assertEquals(4, decoded.width)
        assertEquals(marker, decoded.pixels[0])

        // Original map was not mutated
        assertEquals(4, tileset.tileCount)
        assertEquals(13, ground.data[0])
    }

    @Test
    fun survivalMapFactoryProducesValidStarterMap() {
        val builtins = BuiltinTilesets(GameAssetSource(null, File(".")))
        val map = MapFactory.create(NewMapOptions(20, 20, mapType = "survival"), builtins)
        assertEquals(20, map.width)
        assertNotNull(map.tileLayer("Ground"))
        assertNotNull(map.tileLayer("Items"))
        assertNotNull(map.objectGroup("Triggers"))
        assertNotNull(map.objectGroup("UnitObjects"))
        val info = Survival.mapInfo(map)
        assertTrue(info.isSurvival)
        assertTrue(info.waves.isNotEmpty())
        assertTrue(info.attackPoints.isNotEmpty())
        assertTrue(info.survivalTeams.isNotEmpty())
    }

    @Test
    fun liveClientCatalogFallsBackToCuratedBuiltinsAndSwatchesCoverAllTeams() = runBlocking {
        val units = LiveClientCatalog.loadUnits()
        assertTrue(units.size >= BUILTIN_UNITS.size)
        assertTrue(units.any { it.internalName == "commandCenter" && it.isBuilding })
        assertTrue(units.any { it.internalName == "tank" && !it.isBuilding })
        val teamValues = CLIENT_TEAM_SWATCHES.map { it.value }.toSet()
        assertTrue(teamValues.containsAll(listOf("0", "1", "2", "9", "-1", "none")))
    }

    @Test
    fun playtestControllerLifecycleIsSafeWithoutGameRuntime() {
        val controller = PlaytestController()
        controller.install()
        assertEquals(null, controller.consumePendingSync())
        controller.close()
    }

    @Test
    fun mindustryWaveSpawnGroupsGenerateAndMergeCleanly() {
        val groups = listOf(
            WaveSpawnGroup(unit = "tank", beginWave = 1, endWave = 5, spacing = 1, baseAmount = 2, scaling = 1f, maxAmount = 10),
            WaveSpawnGroup(unit = "helicopter", beginWave = 2, endWave = 5, spacing = 2, baseAmount = 1, scaling = 2f, maxAmount = 10),
        )
        assertEquals(2, groups[0].spawnedAt(1))
        assertEquals(6, groups[0].spawnedAt(5))
        assertEquals(0, groups[1].spawnedAt(1))
        assertEquals(1, groups[1].spawnedAt(2))
        assertEquals(0, groups[1].spawnedAt(3))
        assertEquals(3, groups[1].spawnedAt(4))

        val generated = Survival.generateFromGroups(groups, totalWaves = 5, intervalSec = 60, warmupSec = 30)
        assertEquals(6, generated.size) // Prepare + 5 waves
        assertEquals("Prepare", generated[0].label)
        assertEquals(2, generated[1].units.single().count)
        assertEquals(2, generated[2].units.size)

        val serialized = Survival.serialize(generated)
        val reparsed = Survival.parse(serialized)
        assertEquals(6, reparsed.size)
        assertTrue(reparsed.all { it.errorKey == null })

        val merged = Survival.mergeGeneratedWaves(generated, generated)
        assertEquals(4, merged[1].units.single().count)
    }

    @Test
    fun pauseMenuActionsRegisterAndUnregisterCleanly() {
        val handle = PauseMenuActions.register(
            PauseMenuAction(
                id = "test.return",
                title = { "Return" },
                subtitle = "TEST",
                onClick = {},
            ),
        )
        assertTrue(PauseMenuActions.actions.value.any { it.id == "test.return" })
        handle.close()
        assertTrue(PauseMenuActions.actions.value.none { it.id == "test.return" })
    }
}
