/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor

import io.github.rwpp.api.ui.navigation.ExtensionPage
import io.github.rwpp.api.ui.navigation.ExtensionPages
import io.github.rwpp.mapeditor.editor.EditorServices
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.editor.LoadedDocument
import io.github.rwpp.mapeditor.editor.Stamp
import io.github.rwpp.mapeditor.editor.UnitPreset
import io.github.rwpp.mapeditor.game.GameAssetSource
import io.github.rwpp.mapeditor.tmx.TmxMap
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.TmxTileLayer
import io.github.rwpp.mapeditor.tmx.TmxTileset
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditorStateTest {
    private fun newState(): EditorState {
        val temp = Files.createTempDirectory("rwpp-mapeditor-test").toFile()
        val services = EditorServices(GameAssetSource(null, temp), temp, temp)
        val state = EditorState(services)
        val map = TmxMap(width = 6, height = 6)
        map.tilesets += TmxTileset(firstGid = 1, name = "test", tileCount = 16, columns = 4)
        map.layers += TmxTileLayer("Ground", 6, 6).apply { data.fill(1) }
        map.layers += TmxTileLayer("Items", 6, 6)
        map.layers += TmxObjectGroup("Triggers")
        state.loadDocument(LoadedDocument(map, null, "test.tmx", emptyMap()))
        return state
    }

    @Test
    fun paintRectBucketFillAndUndoRedo() {
        val state = newState()
        val ground = state.activeLayer!!
        assertEquals("Ground", ground.name)

        // Paint 2x1 stamp
        state.paintStamp(1, 1, Stamp(2, 1, intArrayOf(3, 4)))
        state.commitStroke("mapeditor.history.paint")
        assertEquals(3, ground[1, 1])
        assertEquals(4, ground[2, 1])
        assertTrue(state.dirty)
        assertTrue(state.canUndo)

        // Bucket fill remaining gid=1 cells with gid=2
        state.bucketFill(0, 0, Stamp.single(2))
        state.commitStroke("mapeditor.history.fill")
        assertEquals(2, ground[0, 0])
        assertEquals(2, ground[5, 5])
        assertEquals(3, ground[1, 1])

        // Undo fill -> returns to 1 everywhere except stamp
        state.undo()
        assertEquals(1, ground[0, 0])
        assertEquals(3, ground[1, 1])

        // Undo paint -> returns to 1 everywhere
        state.undo()
        assertEquals(1, ground[1, 1])
        assertFalse(state.canUndo)

        // Redo both
        state.redo()
        state.redo()
        assertEquals(2, ground[5, 5])
        assertEquals(3, ground[1, 1])
    }

    @Test
    fun unitPlacementLayersObjectsAndResizeUndo() {
        val state = newState()
        state.unitPreset = UnitPreset("tank")
        state.placeTeam = "2"
        state.placeUnitAt(45.0, 25.0)

        val unitGroup = state.map!!.objectGroup("UnitObjects")
        assertNotNull(unitGroup)
        assertEquals(1, unitGroup.objects.size)
        val unit = unitGroup.objects[0]
        assertEquals("tank", unit.properties["unit"])
        assertEquals("2", unit.properties["team"])
        assertEquals(40.0, unit.x)
        assertEquals(20.0, unit.y)

        assertTrue(state.duplicateSelectedObject())
        assertEquals(2, unitGroup.objects.size)
        assertTrue(state.deleteSelectedObject())
        assertEquals(1, unitGroup.objects.size)

        // Resize map and undo
        state.resizeMap(10, 8)
        assertEquals(10, state.map!!.width)
        assertEquals(8, state.map!!.height)
        assertEquals(80, state.map!!.tileLayer("Ground")!!.data.size)

        state.undo()
        assertEquals(6, state.map!!.width)
        assertEquals(6, state.map!!.height)
        assertEquals(36, state.map!!.tileLayer("Ground")!!.data.size)
    }

    @Test
    fun extensionPagesRegistryLifecycle() {
        val page = ExtensionPage(
            id = "io.github.rwpp.test.page",
            title = { "Test" },
            subtitle = "TEST",
            content = { _ -> },
        )
        val handle = ExtensionPages.register(page)
        assertNotNull(ExtensionPages.find(page.id))
        handle.close()
        assertNull(ExtensionPages.find(page.id))
    }

    @Test
    fun sandboxSavedAndEditorPlacedUnitsShareUnifiedTypeAndFields() {
        val sandboxUnit = io.github.rwpp.mapeditor.tmx.TmxObject(
            id = 1,
            name = "",
            type = "",
            properties = io.github.rwpp.mapeditor.tmx.tmxProperties("unit" to "tank", "team" to "15"),
        )
        val editorUnit = io.github.rwpp.mapeditor.tmx.TmxObject(
            id = 2,
            name = "tank (t:15)",
            type = "unit",
            properties = io.github.rwpp.mapeditor.tmx.tmxProperties("unit" to "tank", "team" to "15"),
        )
        assertTrue(sandboxUnit.isUnit)
        assertTrue(editorUnit.isUnit)
        assertEquals("unit", io.github.rwpp.mapeditor.game.ObjectTypes.effectiveType(sandboxUnit))
        assertEquals("unit", io.github.rwpp.mapeditor.game.ObjectTypes.effectiveType(editorUnit))
        assertEquals(
            io.github.rwpp.mapeditor.game.ObjectTypes.fieldsFor(editorUnit),
            io.github.rwpp.mapeditor.game.ObjectTypes.fieldsFor(sandboxUnit),
        )
        assertEquals(
            io.github.rwpp.mapeditor.game.ObjectTypes.color(editorUnit),
            io.github.rwpp.mapeditor.game.ObjectTypes.color(sandboxUnit),
        )
    }

    @Test
    fun teamSelectorSupportsFullRangeZeroToNinetyNineAndNeutral() {
        assertEquals("-1", io.github.rwpp.mapeditor.ui.parseTeamValue("-1", allowNone = true, allowUnset = true))
        assertEquals("0", io.github.rwpp.mapeditor.ui.parseTeamValue("0", allowNone = true, allowUnset = true))
        assertEquals("42", io.github.rwpp.mapeditor.ui.parseTeamValue("42", allowNone = true, allowUnset = true))
        assertEquals("99", io.github.rwpp.mapeditor.ui.parseTeamValue("99", allowNone = true, allowUnset = true))
        assertNull(io.github.rwpp.mapeditor.ui.parseTeamValue("100", allowNone = true, allowUnset = true))
        assertNull(io.github.rwpp.mapeditor.ui.parseTeamValue("-2", allowNone = true, allowUnset = true))
        assertEquals("none", io.github.rwpp.mapeditor.ui.parseTeamValue("NONE", allowNone = true, allowUnset = false))
        assertNull(io.github.rwpp.mapeditor.ui.parseTeamValue("none", allowNone = false, allowUnset = false))
        assertEquals("10", io.github.rwpp.mapeditor.ui.stepTeamValue("9", 1))
        assertEquals("99", io.github.rwpp.mapeditor.ui.stepTeamValue("99", 1))
        assertEquals("-1", io.github.rwpp.mapeditor.ui.stepTeamValue("-1", -1))
    }

    @Test
    fun builtinPickerExcludesUnitsAndTilesetMemoryPersists() {
        val dir = Files.createTempDirectory("rwpp-mapeditor-mem").toFile()
        val builtins = io.github.rwpp.mapeditor.game.BuiltinTilesets(
            io.github.rwpp.mapeditor.game.GameAssetSource(null, dir),
        )
        assertTrue(builtins.tsxPaths.any { it.equals("units.tsx", true) })
        assertTrue(builtins.pickerTsxPaths.none { io.github.rwpp.mapeditor.game.BuiltinTilesets.isUnitTilesetPath(it) })
        assertTrue(builtins.pickerTsxPaths.any { it.equals("terrain/Long Grass.tsx", true) })

        val prefs = java.io.File(dir, "prefs.properties")
        val mem1 = io.github.rwpp.mapeditor.editor.TilesetUiMemory(prefs)
        mem1.tileScale = 2.0f
        mem1.pickerFirstIndex = 12
        mem1.pickerFirstOffset = 45
        mem1.pickerGroup = "ridges"
        mem1.recordOpenedBuiltin("ridges/LongGrass Dirt - Flat.tsx")
        mem1.save()

        val mem2 = io.github.rwpp.mapeditor.editor.TilesetUiMemory(prefs)
        assertEquals(2.0f, mem2.tileScale)
        assertEquals(12, mem2.pickerFirstIndex)
        assertEquals(45, mem2.pickerFirstOffset)
        assertEquals("ridges", mem2.pickerGroup)
        assertEquals(listOf("ridges/LongGrass Dirt - Flat.tsx"), mem2.openedBuiltinTilesets)
        assertEquals("ridges/longgrass dirt - flat.tsx", mem2.lastActiveTilesetKey)
    }

    @Test
    fun autoTileEngineMatchesRustedWarfare3x7LayoutForwardReverseAndCustom() {
        val table = io.github.rwpp.mapeditor.game.AutoTileEngine.TILE_TABLE
        assertEquals(io.github.rwpp.mapeditor.game.AutoTileSlot(2, 2), table[io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_NW])
        assertEquals(io.github.rwpp.mapeditor.game.AutoTileSlot(0, 2), table[io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_NE])
        assertEquals(io.github.rwpp.mapeditor.game.AutoTileSlot(0, 0), table[io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_SE])
        assertEquals(io.github.rwpp.mapeditor.game.AutoTileSlot(2, 0), table[io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_SW])
        assertEquals(io.github.rwpp.mapeditor.game.AutoTileSlot(1, 2), table[io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_N])
        assertEquals(io.github.rwpp.mapeditor.game.AutoTileSlot(0, 1), table[io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_E])
        assertEquals(io.github.rwpp.mapeditor.game.AutoTileSlot(1, 0), table[io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_S])
        assertEquals(io.github.rwpp.mapeditor.game.AutoTileSlot(2, 1), table[io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_W])
        assertEquals(
            io.github.rwpp.mapeditor.game.AutoTileSlot(0, 6),
            table[io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_N or io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_E],
        )
        assertEquals(
            io.github.rwpp.mapeditor.game.AutoTileSlot(2, 6),
            table[io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_W or io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_N],
        )
        assertTrue(table[io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_N or io.github.rwpp.mapeditor.game.AutoTileEngine.BIT_S]!!.isSolidCenter)

        // Forward: paint ShallowWater onto a 9x9 LongGrass map
        val dir = Files.createTempDirectory("rwpp-autotile").toFile()
        val builtins = io.github.rwpp.mapeditor.game.BuiltinTilesets(
            io.github.rwpp.mapeditor.game.GameAssetSource(null, dir),
        )
        val grassTs = io.github.rwpp.mapeditor.tmx.TmxTileset(
            firstGid = 1, name = "Long Grass", tileWidth = 20, tileHeight = 20, tileCount = 40, columns = 5,
            source = "terrain/Long Grass.tsx", image = "longgrass.png",
        )
        val waterTs = io.github.rwpp.mapeditor.tmx.TmxTileset(
            firstGid = 41, name = "Shallow Water", tileWidth = 20, tileHeight = 20, tileCount = 10, columns = 5,
            source = "terrain/Shallow Water.tsx", image = "shallowwater.png",
        )
        val transTs = io.github.rwpp.mapeditor.tmx.TmxTileset(
            firstGid = 51, name = "LongGrass ShallowWater - Flat", tileWidth = 20, tileHeight = 20, tileCount = 21, columns = 3,
            source = "ridges/LongGrass ShallowWater - Flat.tsx", image = "longgrass2shallowwater_flat.png",
        )
        val layer = io.github.rwpp.mapeditor.tmx.TmxTileLayer("Ground", 9, 9, IntArray(81) { 1 })
        val map = io.github.rwpp.mapeditor.tmx.TmxMap(width = 9, height = 9, tilesets = mutableListOf(grassTs, waterTs, transTs), layers = mutableListOf(layer))
        val bySource = map.tilesets.associateBy { it.source!!.lowercase() }

        io.github.rwpp.mapeditor.game.AutoTileEngine.paintTerrain(
            map = map, layer = layer, builtins = builtins,
            targetTerrainId = "shallowwater", edgeStyle = io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle.FLAT,
            centerX = 4, centerY = 4, radius = 1,
            ensureBuiltinTileset = { path -> bySource[path.lowercase()] },
            writeTile = { x, y, gid -> layer.data[y * 9 + x] = gid },
        )
        // Center 3x3 (3..5, 3..5) must be solid ShallowWater (41)
        assertEquals(41, layer[4, 4])
        // Border around 3x3 must be exact LongGrass->ShallowWater transition tiles (firstGid=51)
        assertEquals(51 + 0, layer[2, 2]) // SE neighbor is water -> (0,0) = local 0
        assertEquals(51 + 1, layer[4, 2]) // S neighbor is water -> (1,0) = local 1
        assertEquals(51 + 2, layer[6, 2]) // SW neighbor is water -> (2,0) = local 2
        assertEquals(51 + 3, layer[2, 4]) // E neighbor is water -> (0,1) = local 3
        assertEquals(51 + 5, layer[6, 4]) // W neighbor is water -> (2,1) = local 5
        assertEquals(51 + 6, layer[2, 6]) // NE neighbor is water -> (0,2) = local 6
        assertEquals(51 + 7, layer[4, 6]) // N neighbor is water -> (1,2) = local 7
        assertEquals(51 + 8, layer[6, 6]) // NW neighbor is water -> (2,2) = local 8

        // Reverse: paint LongGrass island onto a 9x9 ShallowWater map
        layer.data.fill(41)
        io.github.rwpp.mapeditor.game.AutoTileEngine.paintTerrain(
            map = map, layer = layer, builtins = builtins,
            targetTerrainId = "longgrass", edgeStyle = io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle.FLAT,
            centerX = 4, centerY = 4, radius = 1,
            ensureBuiltinTileset = { path -> bySource[path.lowercase()] },
            writeTile = { x, y, gid -> layer.data[y * 9 + x] = gid },
        )
        assertEquals(1, layer[4, 4])          // pure grass center
        assertEquals(51 + 20, layer[3, 3])    // W+N water -> (2,6) = local 20
        assertEquals(51 + 7, layer[4, 3])     // N water -> (1,2) = local 7
        assertEquals(51 + 18, layer[5, 3])    // N+E water -> (0,6) = local 18
        assertEquals(51 + 14, layer[3, 5])    // S+W water -> (2,4) = local 14
        assertEquals(51 + 12, layer[5, 5])    // E+S water -> (0,4) = local 12
    }

    @Test
    fun stoneAndLavaAutoTileUse3x5TableBaseLocalId4AndSynthesizedBitmaps() {
        val engine = io.github.rwpp.mapeditor.game.AutoTileEngine
        // Lava's pure solid interior tile is localId=4 (tile 0 is lava-cliff!).
        val lavaSpec = engine.terrainById("lava")!!
        assertEquals(4, lavaSpec.baseLocalId)
        // Stone's flat ground tile is localId=15 ((3,2) in 6x6 stone.png; tile 0 is the 3x5 raised rock cliff corner).
        assertEquals(15, engine.terrainById("stone")!!.baseLocalId)

        // 3x5 stone2lava / stone2shallowwater_ridge concave inner corners map to 10, 11, 13, 14 (within 15 tiles).
        val t3x5 = engine.TILE_TABLE_3X5
        assertEquals(10, t3x5[engine.BIT_E or engine.BIT_S]!!.localId(3))
        assertEquals(11, t3x5[engine.BIT_S or engine.BIT_W]!!.localId(3))
        assertEquals(13, t3x5[engine.BIT_N or engine.BIT_E]!!.localId(3))
        assertEquals(14, t3x5[engine.BIT_W or engine.BIT_N]!!.localId(3))

        // Built-in transition bitmaps without .tsx (longgrass2stone_ridge.png, longgrass2lava_ridge.png) are discovered & synthesized.
        val dir = Files.createTempDirectory("rwpp-stone-lava").toFile()
        val builtins = io.github.rwpp.mapeditor.game.BuiltinTilesets(io.github.rwpp.mapeditor.game.GameAssetSource(null, dir))
        val grassToStone = engine.findTransition(builtins, "longgrass", "stone", io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle.RIDGE)
        assertNotNull(grassToStone)
        assertEquals("longgrass2stone_ridge.png", grassToStone.bitmapName)

        val grassToLava = engine.findTransition(builtins, "longgrass", "lava", io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle.RIDGE)
        assertNotNull(grassToLava)
        assertEquals("longgrass2lava_ridge.png", grassToLava.bitmapName)

        // Paint Lava onto Stone using the 3x5 stone2lava.png tileset — center must be lava firstGid+4, corners within 0..14!
        val stoneTs = io.github.rwpp.mapeditor.tmx.TmxTileset(
            firstGid = 1, name = "Stone", tileWidth = 20, tileHeight = 20, tileCount = 36, columns = 6,
            source = "terrain/Stone.tsx", image = "stone.png",
        )
        val lavaTs = io.github.rwpp.mapeditor.tmx.TmxTileset(
            firstGid = 37, name = "Lava", tileWidth = 20, tileHeight = 20, tileCount = 21, columns = 3,
            source = "terrain/Lava.tsx", image = "lava.png",
        )
        val stoneLavaTs = io.github.rwpp.mapeditor.tmx.TmxTileset(
            firstGid = 58, name = "Stone Lava - Ridge", tileWidth = 20, tileHeight = 20, tileCount = 15, columns = 3,
            source = "ridges/Stone Lava - Ridge.tsx", image = "stone2lava.png",
        )
        val layer = io.github.rwpp.mapeditor.tmx.TmxTileLayer("Ground", 9, 9, IntArray(81) { 1 })
        val map = io.github.rwpp.mapeditor.tmx.TmxMap(
            width = 9, height = 9,
            tilesets = mutableListOf(stoneTs, lavaTs, stoneLavaTs),
            layers = mutableListOf(layer),
        )
        val bySrc = map.tilesets.associateBy { it.source!!.lowercase() }
        engine.paintTerrain(
            map = map, layer = layer, builtins = builtins,
            targetTerrainId = "lava", edgeStyle = io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle.RIDGE,
            centerX = 4, centerY = 4, radius = 1,
            ensureBuiltinTileset = { bySrc[it.lowercase()] },
            writeTile = { x, y, gid -> layer.data[y * 9 + x] = gid },
        )
        assertEquals(37 + 4, layer[4, 4]) // pure lava interior tile (id=4), NOT cliff tile (id=0)
        // Now paint a Stone island inside Lava to exercise 3x5 inner corners (10, 11, 13, 14)
        layer.data.fill(37 + 4)
        engine.paintTerrain(
            map = map, layer = layer, builtins = builtins,
            targetTerrainId = "stone", edgeStyle = io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle.RIDGE,
            centerX = 4, centerY = 4, radius = 1,
            ensureBuiltinTileset = { bySrc[it.lowercase()] },
            writeTile = { x, y, gid -> layer.data[y * 9 + x] = gid },
        )
        assertEquals(1 + 15, layer[4, 4])     // pure flat stone center (localId=15)
        assertEquals(58 + 14, layer[3, 3])    // W+N lava -> 3x5 local 14
        assertEquals(58 + 13, layer[5, 3])    // N+E lava -> 3x5 local 13
        assertEquals(58 + 11, layer[3, 5])    // S+W lava -> 3x5 local 11
        assertEquals(58 + 10, layer[5, 5])    // E+S lava -> 3x5 local 10
    }

    @Test
    fun brushEraserSizesCleanAutoTile3x3ResourcesAndCustomTilePropertiesWork() {
        val dir = Files.createTempDirectory("rwpp-brush-props").toFile()
        val services = EditorServices(io.github.rwpp.mapeditor.game.GameAssetSource(null, dir), dir, dir)
        val state = EditorState(services)
        val grassTs = io.github.rwpp.mapeditor.tmx.TmxTileset(
            firstGid = 1, name = "Long Grass", tileWidth = 20, tileHeight = 20, tileCount = 50, columns = 5,
            source = "terrain/Long Grass.tsx", image = "longgrass.png",
        )
        val miscTs = io.github.rwpp.mapeditor.tmx.TmxTileset(
            firstGid = 51, name = "misc", tileWidth = 20, tileHeight = 20, tileCount = 18, columns = 3,
            source = "misc.tsx", image = "misc.png",
        )
        val ground = io.github.rwpp.mapeditor.tmx.TmxTileLayer("Ground", 12, 12, IntArray(144) { 1 })
        val items = io.github.rwpp.mapeditor.tmx.TmxTileLayer("Items", 12, 12, IntArray(144))
        val map = io.github.rwpp.mapeditor.tmx.TmxMap(
            width = 12, height = 12,
            tilesets = mutableListOf(grassTs, miscTs),
            layers = mutableListOf(ground, items),
        )
        state.loadDocument(io.github.rwpp.mapeditor.editor.LoadedDocument(map, null, "test.tmx", emptyMap()))

        // Brush size 3x3 paints centered 3x3 square, Eraser size 3x3 clears it.
        state.brushSize = 3
        state.paintStamp(5, 5, Stamp.single(5))
        for (dy in -1..1) for (dx in -1..1) assertEquals(5, ground[5 + dx, 5 + dy])
        state.eraserSize = 3
        state.erase(5, 5)
        for (dy in -1..1) for (dx in -1..1) assertEquals(0, ground[5 + dx, 5 + dy])

        // 3x3 resource pool & 1x1 transparent tree units in applyGeneratedMap.
        val generated = io.github.rwpp.mapeditor.game.GeneratedMapResult(
            width = 12, height = 12,
            terrainGrid = Array(144) { "longgrass" },
            treeCells = listOf(1 to 1),
            resourceCells = listOf(6 to 6),
        )
        state.applyGeneratedMap(generated, io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle.FLAT, applyAutoTile = false)
        // Full 3x3 misc.tsx block (0..8 -> gids 51..59) centered at (6, 6)
        assertEquals(51 + 0, items[5, 5])
        assertEquals(51 + 4, items[6, 6]) // res_pool center
        assertEquals(51 + 8, items[7, 7])
        // Tree at (1, 1) must be 1x1 transparent tree unit (misc.tsx 10..14 -> gids 61..65)
        assertTrue(items[1, 1] in (51 + 10)..(51 + 14))

        // cleanGridForAutoTile removes 1-tile slivers cleanly.
        val sliver = Array(25) { "longgrass" }
        sliver[12] = "shallowwater" // isolated 1x1 speckle at (2, 2)
        val cleaned = io.github.rwpp.mapeditor.game.AutoTileEngine.cleanGridForAutoTile(sliver, 5, 5)
        assertEquals("longgrass", cleaned[12])

        // Customizing tile gameplay properties converts external TSX to inline and supports Undo/Redo.
        assertEquals("terrain/Long Grass.tsx", grassTs.source)
        state.setTileProperty(0, 2, "res_pool", "")
        assertNull(grassTs.source)
        assertTrue(grassTs.tileProperties[2]?.containsKey("res_pool") == true)
        state.undo()
        assertEquals("terrain/Long Grass.tsx", grassTs.source)
        assertFalse(grassTs.tileProperties[2]?.containsKey("res_pool") == true)
    }

    @Test
    fun shapesSymmetryStampTransformsGridSnapAndGeneratorsWork() {
        val dir = Files.createTempDirectory("rwpp-special-tools").toFile()
        val services = EditorServices(io.github.rwpp.mapeditor.game.GameAssetSource(null, dir), dir, dir)
        val state = EditorState(services)

        // Default grid snap must be ON and toggleable + persisted.
        assertTrue(state.snapObjectsToGrid)
        state.setGridSnap(false)
        assertFalse(state.snapObjectsToGrid)
        val reloadedMem = io.github.rwpp.mapeditor.editor.TilesetUiMemory(java.io.File(dir, "mapeditor-tileset-prefs.properties"))
        assertFalse(reloadedMem.snapObjectsToGrid)
        state.setGridSnap(true)

        // ShapeGeometry tests
        val hollow = io.github.rwpp.mapeditor.game.ShapeGeometry.cells(io.github.rwpp.mapeditor.game.ShapeKind.RECT_HOLLOW, 1, 1, 4, 4)
        assertEquals(12, hollow.size) // 4x4 perimeter = 12 cells
        assertFalse((2 to 2) in hollow)
        val line = io.github.rwpp.mapeditor.game.ShapeGeometry.cells(io.github.rwpp.mapeditor.game.ShapeKind.LINE, 0, 0, 5, 5)
        assertEquals(6, line.size)
        val ellipse = io.github.rwpp.mapeditor.game.ShapeGeometry.cells(io.github.rwpp.mapeditor.game.ShapeKind.ELLIPSE_FILLED, 0, 0, 6, 6)
        assertTrue((3 to 3) in ellipse)
        assertFalse((0 to 0) in ellipse)
        val diamond = io.github.rwpp.mapeditor.game.ShapeGeometry.cells(io.github.rwpp.mapeditor.game.ShapeKind.DIAMOND, 0, 0, 4, 4)
        assertTrue((2 to 2) in diamond)
        assertFalse((0 to 0) in diamond)

        // SymmetryOps tests
        val quad = io.github.rwpp.mapeditor.game.SymmetryOps.expandTile(1, 2, 10, 10, io.github.rwpp.mapeditor.game.SymmetryMode.MIRROR_XY)
        assertEquals(setOf(1 to 2, 8 to 2, 1 to 7, 8 to 7), quad.toSet())

        // Stamp Flip H/V & 4x Rotate CW identity
        val stamp = Stamp(2, 1, intArrayOf(10, 20))
        val flipped = stamp.flipHorizontal()
        assertEquals(20, io.github.rwpp.mapeditor.tmx.rawGid(flipped[0, 0]))
        assertTrue((flipped[0, 0] and io.github.rwpp.mapeditor.tmx.FLIP_H) != 0)
        val rot4 = stamp.rotateClockwise().rotateClockwise().rotateClockwise().rotateClockwise()
        assertEquals(2, rot4.width)
        assertEquals(1, rot4.height)
        assertEquals(10, rot4[0, 0])
        assertEquals(20, rot4[1, 0])

        // MacroBrushStore persistence + MacroBrushEngine Items overlay
        val customMacro = io.github.rwpp.mapeditor.game.MacroBrushPreset(
            id = "test_macro", name = "Test Macro", shape = io.github.rwpp.mapeditor.game.MacroBrushShape.DIAMOND,
            radius = 2, autoTileMode = io.github.rwpp.mapeditor.game.MacroAutoTileMode.NONE,
            weightedTiles = listOf(io.github.rwpp.mapeditor.game.WeightedTileEntry(5, 3)),
            clearItemsOverlay = true,
        )
        services.macroStore.upsert(customMacro)
        val reloadedStore = io.github.rwpp.mapeditor.game.MacroBrushStore(java.io.File(dir, "mapeditor-macros.properties"))
        val loadedMacro = reloadedStore.presets.firstOrNull { it.id == "test_macro" }
        assertNotNull(loadedMacro)
        assertEquals(io.github.rwpp.mapeditor.game.MacroBrushShape.DIAMOND, loadedMacro.shape)
        assertTrue(loadedMacro.clearItemsOverlay)

        // Procedural generator symmetry invariant + PNG heightmap generator
        val proc = io.github.rwpp.mapeditor.game.MapGenerators.generateProcedural(
            24, 24,
            io.github.rwpp.mapeditor.game.ProceduralConfig(seed = 42L, symmetry = io.github.rwpp.mapeditor.game.SymmetryMode.MIRROR_X),
        )
        assertEquals(24 * 24, proc.terrainGrid.size)
        for (y in 0 until 24) for (x in 0 until 12) {
            assertEquals(proc.terrainGrid[y * 24 + x], proc.terrainGrid[y * 24 + (23 - x)])
        }

        val raster = io.github.rwpp.mapeditor.game.TileRaster(
            width = 2, height = 2,
            pixels = intArrayOf(
                0xFF102060.toInt(), // dark blue -> deepwater
                0xFFD9C07C.toInt(), // sand
                0xFF3E7A38.toInt(), // longgrass
                0xFFD94A26.toInt(), // lava
            ),
        )
        val fromPng = io.github.rwpp.mapeditor.game.MapGenerators.generateFromPng(
            raster, 4, 4,
            io.github.rwpp.mapeditor.game.PngMapConfig(
                mode = io.github.rwpp.mapeditor.game.PngMapMode.PALETTE_MATCH,
                smoothIterations = 0,
            ),
        )
        assertEquals("deepwater", fromPng.terrainGrid[0])
        assertEquals("lava", fromPng.terrainGrid[15])
    }
}
