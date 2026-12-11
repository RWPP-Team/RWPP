/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.game

import io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle
import io.github.rwpp.mapeditor.tmx.TmxMap
import io.github.rwpp.mapeditor.tmx.TmxTileLayer
import io.github.rwpp.mapeditor.tmx.TmxTileset
import java.io.File
import java.util.Properties
import kotlin.math.abs
import kotlin.random.Random

enum class MacroBrushShape(val key: String) {
    SQUARE("square"),
    CIRCLE("circle"),
    DIAMOND("diamond"),
    SCATTER("scatter"),
}

enum class MacroLayerTarget(val key: String) {
    ACTIVE("active"),
    GROUND("ground"),
    ITEMS("items"),
}

enum class MacroAutoTileMode(val key: String) {
    NONE("none"),
    BUILTIN_TERRAIN("builtinTerrain"),
    ACTIVE_CUSTOM_SHEET("customSheet"),
}

data class WeightedTileEntry(val gid: Int, val weight: Int = 1)

/**
 * Highly customizable Macro / Rule Brush preset (combining NotTiled auto-tiling, Tiled weighted
 * random tile palettes, brush shapes/scatter density, and multi-layer Ground+Items post-actions).
 */
data class MacroBrushPreset(
    val id: String,
    val name: String,
    val colorArgb: Long = 0xFF4CA8C9,
    val shape: MacroBrushShape = MacroBrushShape.CIRCLE,
    val radius: Int = 1,
    val density: Float = 1f,
    val targetLayer: MacroLayerTarget = MacroLayerTarget.GROUND,
    val autoTileMode: MacroAutoTileMode = MacroAutoTileMode.BUILTIN_TERRAIN,
    val terrainId: String = "shallowwater",
    val edgeStyle: AutoTileEdgeStyle = AutoTileEdgeStyle.FLAT,
    val weightedTiles: List<WeightedTileEntry> = emptyList(),
    val clearItemsOverlay: Boolean = false,
    val scatterItemsOverlay: Boolean = false,
    val scatterItemsChance: Float = 0.2f,
    val scatterItemsGids: List<Int> = emptyList(),
)

/** Persistent store for built-in and user-authored [MacroBrushPreset]s. */
class MacroBrushStore(private val file: File) {
    val presets = ArrayList<MacroBrushPreset>()

    init {
        load()
        if (presets.isEmpty()) {
            presets += defaultPresets()
        }
    }

    fun upsert(preset: MacroBrushPreset) {
        val idx = presets.indexOfFirst { it.id == preset.id }
        if (idx >= 0) presets[idx] = preset else presets += preset
        save()
    }

    fun delete(id: String) {
        if (presets.size <= 1) return
        presets.removeAll { it.id == id }
        save()
    }

    fun resetDefaults() {
        presets.clear()
        presets += defaultPresets()
        save()
    }

    private fun load() {
        if (!file.isFile) return
        runCatching {
            val props = Properties()
            file.inputStream().reader(Charsets.UTF_8).use(props::load)
            val count = props.getProperty("count")?.toIntOrNull()?.coerceIn(0, 128) ?: 0
            presets.clear()
            for (i in 0 until count) {
                val p = "m$i."
                val id = props.getProperty("${p}id")?.takeIf(String::isNotBlank) ?: continue
                val name = props.getProperty("${p}name")?.takeIf(String::isNotBlank) ?: id
                val color = props.getProperty("${p}color")?.toLongOrNull() ?: 0xFF4CA8C9
                val shape = MacroBrushShape.entries.firstOrNull { it.name == props.getProperty("${p}shape") } ?: MacroBrushShape.CIRCLE
                val radius = props.getProperty("${p}radius")?.toIntOrNull()?.coerceIn(0, 8) ?: 1
                val density = props.getProperty("${p}density")?.toFloatOrNull()?.coerceIn(0.05f, 1f) ?: 1f
                val target = MacroLayerTarget.entries.firstOrNull { it.name == props.getProperty("${p}target") } ?: MacroLayerTarget.GROUND
                val autoMode = MacroAutoTileMode.entries.firstOrNull { it.name == props.getProperty("${p}autoMode") } ?: MacroAutoTileMode.BUILTIN_TERRAIN
                val terrain = props.getProperty("${p}terrain").orEmpty().ifBlank { "shallowwater" }
                val edge = AutoTileEdgeStyle.entries.firstOrNull { it.name == props.getProperty("${p}edge") } ?: AutoTileEdgeStyle.FLAT
                val weighted = props.getProperty("${p}weighted").orEmpty().split(',')
                    .mapNotNull { token ->
                        val parts = token.trim().split(':')
                        val g = parts.getOrNull(0)?.toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
                        val w = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 999) ?: 1
                        WeightedTileEntry(g, w)
                    }
                val clearItems = props.getProperty("${p}clearItems")?.toBooleanStrictOrNull() ?: false
                val scatterItems = props.getProperty("${p}scatterItems")?.toBooleanStrictOrNull() ?: false
                val scatterChance = props.getProperty("${p}scatterChance")?.toFloatOrNull()?.coerceIn(0.01f, 1f) ?: 0.2f
                val scatterGids = props.getProperty("${p}scatterGids").orEmpty().split(',')
                    .mapNotNull { it.trim().toIntOrNull()?.takeIf { g -> g > 0 } }
                presets += MacroBrushPreset(
                    id = id, name = name, colorArgb = color, shape = shape, radius = radius, density = density,
                    targetLayer = target, autoTileMode = autoMode, terrainId = terrain, edgeStyle = edge,
                    weightedTiles = weighted, clearItemsOverlay = clearItems,
                    scatterItemsOverlay = scatterItems, scatterItemsChance = scatterChance, scatterItemsGids = scatterGids,
                )
            }
        }
    }

    fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            val props = Properties()
            props.setProperty("count", presets.size.toString())
            presets.forEachIndexed { i, m ->
                val p = "m$i."
                props.setProperty("${p}id", m.id)
                props.setProperty("${p}name", m.name)
                props.setProperty("${p}color", m.colorArgb.toString())
                props.setProperty("${p}shape", m.shape.name)
                props.setProperty("${p}radius", m.radius.toString())
                props.setProperty("${p}density", m.density.toString())
                props.setProperty("${p}target", m.targetLayer.name)
                props.setProperty("${p}autoMode", m.autoTileMode.name)
                props.setProperty("${p}terrain", m.terrainId)
                props.setProperty("${p}edge", m.edgeStyle.name)
                props.setProperty("${p}weighted", m.weightedTiles.joinToString(",") { "${it.gid}:${it.weight}" })
                props.setProperty("${p}clearItems", m.clearItemsOverlay.toString())
                props.setProperty("${p}scatterItems", m.scatterItemsOverlay.toString())
                props.setProperty("${p}scatterChance", m.scatterItemsChance.toString())
                props.setProperty("${p}scatterGids", m.scatterItemsGids.joinToString(","))
            }
            file.outputStream().writer(Charsets.UTF_8).use { props.store(it, "RWPP Map Editor Macro Brushes") }
        }
    }

    companion object {
        fun defaultPresets(): List<MacroBrushPreset> = listOf(
            MacroBrushPreset(
                id = "lake_flat",
                name = "Shallow Lake",
                colorArgb = 0xFF4CA8C9,
                shape = MacroBrushShape.CIRCLE,
                radius = 2,
                terrainId = "shallowwater",
                edgeStyle = AutoTileEdgeStyle.FLAT,
                clearItemsOverlay = true,
            ),
            MacroBrushPreset(
                id = "stone_plateau",
                name = "Stone Cliff",
                colorArgb = 0xFF7B8188,
                shape = MacroBrushShape.CIRCLE,
                radius = 2,
                terrainId = "stone",
                edgeStyle = AutoTileEdgeStyle.RIDGE,
                clearItemsOverlay = true,
            ),
            MacroBrushPreset(
                id = "lava_rift",
                name = "Lava Rift",
                colorArgb = 0xFFD94A26,
                shape = MacroBrushShape.CIRCLE,
                radius = 1,
                terrainId = "lava",
                edgeStyle = AutoTileEdgeStyle.RIDGE,
                clearItemsOverlay = true,
            ),
            MacroBrushPreset(
                id = "forest_grass",
                name = "Forest Grass",
                colorArgb = 0xFF3E7A38,
                shape = MacroBrushShape.CIRCLE,
                radius = 2,
                terrainId = "longgrass",
                edgeStyle = AutoTileEdgeStyle.FLAT,
                scatterItemsOverlay = true,
                scatterItemsChance = 0.22f,
            ),
            MacroBrushPreset(
                id = "desert_sand",
                name = "Sand Dunes",
                colorArgb = 0xFFD9C07C,
                shape = MacroBrushShape.CIRCLE,
                radius = 2,
                terrainId = "sand",
                edgeStyle = AutoTileEdgeStyle.FLAT,
            ),
        )
    }
}

/** Executes a [MacroBrushPreset] onto one or more map layers. */
object MacroBrushEngine {
    fun sampleFootprint(
        centerX: Int,
        centerY: Int,
        radius: Int,
        shape: MacroBrushShape,
        density: Float,
        random: Random = Random.Default,
    ): List<Pair<Int, Int>> {
        val r = radius.coerceIn(0, 8)
        val out = ArrayList<Pair<Int, Int>>((r * 2 + 1) * (r * 2 + 1))
        val rSq = (r + 0.35f) * (r + 0.35f)
        for (dy in -r..r) for (dx in -r..r) {
            val inside = when (shape) {
                MacroBrushShape.SQUARE -> true
                MacroBrushShape.CIRCLE -> (dx * dx + dy * dy) <= rSq
                MacroBrushShape.DIAMOND -> abs(dx) + abs(dy) <= r
                MacroBrushShape.SCATTER -> (dx * dx + dy * dy) <= rSq
            }
            if (!inside) continue
            val keepProb = if (shape == MacroBrushShape.SCATTER) density.coerceIn(0.05f, 1f) else density.coerceIn(0.05f, 1f)
            if (keepProb < 0.999f && random.nextFloat() > keepProb) continue
            out += (centerX + dx) to (centerY + dy)
        }
        return out
    }

    fun pickWeightedGid(entries: List<WeightedTileEntry>, random: Random = Random.Default): Int? {
        if (entries.isEmpty()) return null
        val total = entries.sumOf { it.weight.coerceAtLeast(1) }
        if (total <= 0) return entries.first().gid
        var roll = random.nextInt(total)
        for (entry in entries) {
            roll -= entry.weight.coerceAtLeast(1)
            if (roll < 0) return entry.gid
        }
        return entries.last().gid
    }

    fun apply(
        map: TmxMap,
        primaryLayer: TmxTileLayer,
        itemsLayer: TmxTileLayer?,
        builtins: BuiltinTilesets,
        preset: MacroBrushPreset,
        cells: List<Pair<Int, Int>>,
        activeCustomSheet: TmxTileset?,
        ensureBuiltinTileset: (String) -> TmxTileset?,
        ensureTransitionTileset: (TransitionTilesetInfo) -> TmxTileset?,
        writePrimary: (x: Int, y: Int, gid: Int) -> Unit,
        writeItems: (x: Int, y: Int, gid: Int) -> Unit,
        random: Random = Random.Default,
    ) {
        if (cells.isEmpty()) return
        when (preset.autoTileMode) {
            MacroAutoTileMode.BUILTIN_TERRAIN -> {
                AutoTileEngine.paintTerrainCells(
                    map = map,
                    layer = primaryLayer,
                    builtins = builtins,
                    targetTerrainId = preset.terrainId,
                    edgeStyle = preset.edgeStyle,
                    cells = cells,
                    ensureBuiltinTileset = ensureBuiltinTileset,
                    ensureTransitionTileset = ensureTransitionTileset,
                    writeTile = writePrimary,
                )
            }
            MacroAutoTileMode.ACTIVE_CUSTOM_SHEET -> {
                if (AutoTileEngine.isCustomAutoTileSheet(activeCustomSheet)) {
                    AutoTileEngine.paintWithCustomSheet(primaryLayer, activeCustomSheet!!, cells, writePrimary)
                }
            }
            MacroAutoTileMode.NONE -> {
                if (preset.weightedTiles.isNotEmpty()) {
                    for ((x, y) in cells) {
                        if (!primaryLayer.inBounds(x, y)) continue
                        pickWeightedGid(preset.weightedTiles, random)?.let { writePrimary(x, y, it) }
                    }
                } else {
                    val spec = AutoTileEngine.terrainById(preset.terrainId)
                    val baseTs = spec?.let { ensureBuiltinTileset(it.baseTsx) }
                    if (spec != null && baseTs != null) {
                        val gid = AutoTileEngine.baseGidFor(spec, baseTs)
                        for ((x, y) in cells) {
                            if (primaryLayer.inBounds(x, y)) writePrimary(x, y, gid)
                        }
                    }
                }
            }
        }

        // Optional Items-layer linked overlay macro actions (clear items or scatter trees/decorations).
        if (itemsLayer != null) {
            if (preset.clearItemsOverlay) {
                for ((x, y) in cells) {
                    if (itemsLayer.inBounds(x, y)) writeItems(x, y, 0)
                }
            } else if (preset.scatterItemsOverlay) {
                val scatterPool = if (preset.scatterItemsGids.isNotEmpty()) {
                    preset.scatterItemsGids
                } else {
                    // Default: official 1x1 transparent tree unit tiles (ids 10..14 in misc.tsx, NOT 3x3 LongGrass forest tiles).
                    ensureBuiltinTileset("misc.tsx")?.let { ts ->
                        (10..14).filter { it < ts.tileCount }.map { ts.firstGid + it }
                    }.orEmpty()
                }
                if (scatterPool.isNotEmpty()) {
                    val prob = preset.scatterItemsChance.coerceIn(0.01f, 1f)
                    for ((x, y) in cells) {
                        if (!itemsLayer.inBounds(x, y)) continue
                        if (random.nextFloat() <= prob) {
                            writeItems(x, y, scatterPool[random.nextInt(scatterPool.size)])
                        }
                    }
                }
            }
        }
    }
}
