/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.game

import io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle
import io.github.rwpp.mapeditor.tmx.TmxMap
import io.github.rwpp.mapeditor.tmx.TmxProperties
import io.github.rwpp.mapeditor.tmx.TmxTileLayer
import io.github.rwpp.mapeditor.tmx.TmxTileset
import io.github.rwpp.mapeditor.tmx.rawGid
import kotlin.math.max
import kotlin.math.min

/** One terrain entry usable by the NotTiled-style auto-tile paint brush & generators. */
data class AutoTileTerrain(
    val id: String,
    val baseTsx: String,
    val swatchArgb: Long,
    /** Local tile id of the pure solid interior tile (e.g. Lava.tsx uses id=4, not id=0 which is lava-cliff). */
    val baseLocalId: Int = 0,
)

data class AutoTileSlot(val col: Int, val row: Int) {
    val isSolidCenter: Boolean get() = col == 1 && row == 1
    fun localId(columns: Int = 3): Int = row * columns + col
}

data class TransitionTilesetInfo(
    /** Built-in `.tsx` path when backed by a `ridges/` TSX file, or `null` for built-in bitmap synthesis. */
    val tsxPath: String?,
    /** Built-in bitmap filename (e.g. `longgrass2stone_flat.png`) when synthesized directly from game bitmaps. */
    val bitmapName: String?,
    val outerTerrain: String,
    val innerTerrain: String,
    val style: String,
)

/**
 * NotTiled-style auto-tile engine matching Rusted Warfare's official 3x5, 3x7, and 3x10 ridge & flat
 * transition tilesets (same 8-neighbor bitmask layout used by native `TerrainTiler`), plus direct
 * support for built-in transition bitmaps (such as `longgrass2stone_flat.png` and `longgrass2lava_ridge.png`)
 * and user-imported custom 3x5 / 3x7 / 3x10 transition sheets.
 */
object AutoTileEngine {
    const val BIT_NW = 1
    const val BIT_NE = 2
    const val BIT_SE = 4
    const val BIT_SW = 8
    const val BIT_N = 16
    const val BIT_E = 32
    const val BIT_S = 64
    const val BIT_W = 128

    val SOLID_CENTER = AutoTileSlot(1, 1)

    val TERRAINS: List<AutoTileTerrain> = listOf(
        AutoTileTerrain("longgrass", "terrain/Long Grass.tsx", 0xFF3E7A38, baseLocalId = 0),
        AutoTileTerrain("shortgrass", "terrain/Short Grass.tsx", 0xFF5D9944, baseLocalId = 0),
        AutoTileTerrain("dirt", "terrain/Dirt.tsx", 0xFF8C6B47, baseLocalId = 0),
        AutoTileTerrain("sand", "terrain/Sand.tsx", 0xFFD9C07C, baseLocalId = 0),
        AutoTileTerrain("dust", "terrain/Dust.tsx", 0xFFB89E7A, baseLocalId = 0),
        AutoTileTerrain("shallowwater", "terrain/Shallow Water.tsx", 0xFF4CA8C9, baseLocalId = 0),
        AutoTileTerrain("water", "terrain/Water.tsx", 0xFF2873AD, baseLocalId = 0),
        AutoTileTerrain("deepwater", "terrain/Deep Water.tsx", 0xFF154375, baseLocalId = 0),
        // Stone.tsx (6x6): cols 0..2 rows 0..4 are a 3x5 raised cliff rock with shadows; (3,2)=15 is flat stone ground.
        AutoTileTerrain("stone", "terrain/Stone.tsx", 0xFF7B8188, baseLocalId = 15),
        AutoTileTerrain("mountain", "terrain/Mountain.tsx", 0xFF635A52, baseLocalId = 0),
        AutoTileTerrain("snow", "terrain/Snow.tsx", 0xFFDDE7EE, baseLocalId = 0),
        AutoTileTerrain("ice", "terrain/Ice.tsx", 0xFF9CD4EA, baseLocalId = 0),
        // Lava.tsx is a 3x7 sheet where tile 4 is pure lava and 0..3,5..8,10..14 are lava-cliff.
        AutoTileTerrain("lava", "terrain/Lava.tsx", 0xFFD94A26, baseLocalId = 4),
    )

    private val terrainById = TERRAINS.associateBy { it.id }

    private fun buildTable(
        neCorner: AutoTileSlot,
        esCorner: AutoTileSlot,
        swCorner: AutoTileSlot,
        wnCorner: AutoTileSlot,
    ): Array<AutoTileSlot?> = Array<AutoTileSlot?>(256) { mask ->
        if (mask == 0) null else SOLID_CENTER
    }.apply {
        fun setCombos(base: Int, optionalBits: IntArray, slot: AutoTileSlot) {
            val count = 1 shl optionalBits.size
            for (combo in 0 until count) {
                var m = base
                for (i in optionalBits.indices) {
                    if ((combo and (1 shl i)) != 0) m = m or optionalBits[i]
                }
                this[m] = slot
            }
        }
        // Pure outer corners (single diagonal neighbor)
        this[BIT_NW] = AutoTileSlot(2, 2)
        this[BIT_NE] = AutoTileSlot(0, 2)
        this[BIT_SE] = AutoTileSlot(0, 0)
        this[BIT_SW] = AutoTileSlot(2, 0)
        // Straight cardinal edges (+ optional adjacent diagonal corners)
        setCombos(BIT_N, intArrayOf(BIT_NW, BIT_NE), AutoTileSlot(1, 2))
        setCombos(BIT_E, intArrayOf(BIT_NE, BIT_SE), AutoTileSlot(0, 1))
        setCombos(BIT_S, intArrayOf(BIT_SW, BIT_SE), AutoTileSlot(1, 0))
        setCombos(BIT_W, intArrayOf(BIT_NW, BIT_SW), AutoTileSlot(2, 1))
        // Concave inner corners (two adjacent cardinal edges + optional 3 touching corners)
        setCombos(BIT_N or BIT_E, intArrayOf(BIT_NW, BIT_NE, BIT_SE), neCorner)
        setCombos(BIT_E or BIT_S, intArrayOf(BIT_NE, BIT_SE, BIT_SW), esCorner)
        setCombos(BIT_S or BIT_W, intArrayOf(BIT_SE, BIT_SW, BIT_NW), swCorner)
        setCombos(BIT_W or BIT_N, intArrayOf(BIT_SW, BIT_NW, BIT_NE), wnCorner)
    }

    /**
     * Exact 256-entry table for standard 3x7 / 3x10 Rusted Warfare transition sheets:
     * concave inner corners live on rows 4 and 6: E+S=(0,4)=12, S+W=(2,4)=14, N+E=(0,6)=18, W+N=(2,6)=20.
     */
    val TILE_TABLE: Array<AutoTileSlot?> = buildTable(
        neCorner = AutoTileSlot(0, 6),
        esCorner = AutoTileSlot(0, 4),
        swCorner = AutoTileSlot(2, 4),
        wnCorner = AutoTileSlot(2, 6),
    )

    /**
     * Exact 256-entry table for 3x5 (15-tile) Rusted Warfare stone/lava ridge sheets
     * (`stone2lava.png`, `stone2shallowwater_ridge.png`, `stone2snow_ridge.png`, `stone2stone_ridge.png`):
     * concave inner corners live on rows 3 and 4: E+S=(1,3)=10, S+W=(2,3)=11, N+E=(1,4)=13, W+N=(2,4)=14.
     */
    val TILE_TABLE_3X5: Array<AutoTileSlot?> = buildTable(
        neCorner = AutoTileSlot(1, 4),
        esCorner = AutoTileSlot(1, 3),
        swCorner = AutoTileSlot(2, 3),
        wnCorner = AutoTileSlot(2, 4),
    )

    fun tableFor(tileset: TmxTileset): Array<AutoTileSlot?> =
        if (tileset.tileCount in 15..20) TILE_TABLE_3X5 else TILE_TABLE

    fun baseGidFor(terrain: AutoTileTerrain, baseTs: TmxTileset): Int {
        val local = terrain.baseLocalId.coerceIn(0, max(0, baseTs.tileCount - 1))
        return baseTs.firstGid + local
    }

    fun terrainById(id: String): AutoTileTerrain? = terrainById[normalizeTerrainName(id)]

    fun normalizeTerrainName(raw: String): String {
        val clean = raw.lowercase().replace(" ", "").replace("_", "").replace("-", "")
        return when (clean) {
            "shalowwater", "shallowwater" -> "shallowwater"
            "landgrass", "longgrass", "longrass" -> "longgrass"
            "shortgrass" -> "shortgrass"
            "deepwater" -> "deepwater"
            else -> clean
        }
    }

    /** Parses a `ridges/<Outer> <Inner> - <Style>.tsx` path into structured terrain pair metadata. */
    fun parseTransitionPath(tsxPath: String): TransitionTilesetInfo? {
        val norm = tsxPath.replace('\\', '/')
        if (!norm.startsWith("ridges/", ignoreCase = true)) return null
        val base = norm.substringAfterLast('/').removeSuffix(".tsx").trim()
        val dashIdx = base.indexOf(" - ")
        if (dashIdx <= 0) return null
        val pairPart = base.substring(0, dashIdx).trim()
        val stylePart = base.substring(dashIdx + 3).trim().substringBefore(" - ").trim()
        val tokens = pairPart.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.size != 2) return null
        val outer = normalizeTerrainName(tokens[0])
        val inner = normalizeTerrainName(tokens[1])
        if (outer.isEmpty() || inner.isEmpty()) return null
        return TransitionTilesetInfo(tsxPath, null, outer, inner, stylePart.lowercase())
    }

    /** Parses a built-in transition bitmap name like `longgrass2stone_ridge.png` or `stone2lava.png`. */
    fun parseTransitionBitmap(imageName: String): TransitionTilesetInfo? {
        val base = imageName.substringAfterLast('/').substringBeforeLast('.').lowercase()
        if (base.endsWith("_old")) return null
        val styled = Regex("^([a-z]+)2([a-z]+)_(flat|ridge|hill|broken)$").matchEntire(base)
        if (styled != null) {
            val outer = normalizeTerrainName(styled.groupValues[1])
            val inner = normalizeTerrainName(styled.groupValues[2])
            if (outer in terrainById && inner in terrainById) {
                return TransitionTilesetInfo(null, imageName, outer, inner, styled.groupValues[3])
            }
        }
        val plain = Regex("^([a-z]+)2([a-z]+)$").matchEntire(base)
        if (plain != null) {
            val outer = normalizeTerrainName(plain.groupValues[1])
            val inner = normalizeTerrainName(plain.groupValues[2])
            if (outer in terrainById && inner in terrainById) {
                return TransitionTilesetInfo(null, imageName, outer, inner, "ridge")
            }
        }
        return null
    }

    /** Builds an inline built-in [TmxTileset] for a game transition bitmap (e.g. `longgrass2lava_ridge.png`). */
    fun synthesizeBuiltinBitmapTileset(info: TransitionTilesetInfo, firstGid: Int): TmxTileset {
        val bmp = requireNotNull(info.bitmapName)
        val prettyOuter = info.outerTerrain.replaceFirstChar { it.uppercase() }
        val prettyInner = info.innerTerrain.replaceFirstChar { it.uppercase() }
        val prettyStyle = info.style.replaceFirstChar { it.uppercase() }
        val ts = TmxTileset(
            firstGid = firstGid,
            name = "$prettyOuter $prettyInner - $prettyStyle",
            tileWidth = 20,
            tileHeight = 20,
            image = bmp,
            imageSource = "bitmaps/$bmp",
            imageTrans = "008a76",
        ).apply {
            builtin = true
        }
        // Attach Rusted Warfare gameplay tile properties (lava / lava-cliff / large-cliff) once geometry syncs.
        applyStandardTransitionProperties(ts, info)
        return ts
    }

    fun applyStandardTransitionProperties(ts: TmxTileset, info: TransitionTilesetInfo) {
        val isLava = info.innerTerrain == "lava" || info.outerTerrain == "lava"
        val isRidge = info.style == "ridge"
        if (!isLava && !isRidge) return
        val borderIds = if (ts.tileCount in 15..20) {
            listOf(0, 1, 2, 3, 5, 6, 7, 8, 10, 11, 13, 14)
        } else {
            listOf(0, 1, 2, 3, 5, 6, 7, 8, 9, 11, 12, 14, 18, 20)
        }
        if (info.innerTerrain == "lava") {
            ts.tileProperties.getOrPut(4) { TmxProperties() }["lava"] = ""
            val prop = if (isRidge) "lava-cliff" else "lava"
            for (id in borderIds) {
                ts.tileProperties.getOrPut(id) { TmxProperties() }[prop] = ""
            }
        } else if (isRidge) {
            for (id in borderIds) {
                ts.tileProperties.getOrPut(id) { TmxProperties() }["large-cliff"] = ""
            }
        }
    }

    /** Parses a tileset (by source path, name, or image filename) to determine its terrain identity. */
    fun classifyTileset(tileset: TmxTileset): Pair<String, String?>? {
        val src = tileset.source?.replace('\\', '/').orEmpty()
        if (src.startsWith("ridges/", ignoreCase = true)) {
            parseTransitionPath(src)?.let { return it.outerTerrain to it.innerTerrain }
        }
        if (src.startsWith("terrain/", ignoreCase = true)) {
            val name = src.substringAfterLast('/').removeSuffix(".tsx")
            val id = normalizeTerrainName(name)
            if (id in terrainById) return id to null
        }
        parseTransitionBitmap(tileset.image)?.let { return it.outerTerrain to it.innerTerrain }
        val imgBase = tileset.image.substringAfterLast('/').substringBeforeLast('.').lowercase()
        val baseId = normalizeTerrainName(imgBase)
        if (baseId in terrainById) return baseId to null
        val nameId = normalizeTerrainName(tileset.name)
        if (nameId in terrainById) return nameId to null
        return null
    }

    /** Identifies whether a cell holds a solid terrain `id` or a transition between `outer` and `inner`. */
    fun cellTerrainId(map: TmxMap, gid: Int): String? {
        val raw = rawGid(gid)
        if (raw == 0) return null
        val ts = map.tilesetFor(raw) ?: return null
        val local = raw - ts.firstGid
        val (outer, inner) = classifyTileset(ts) ?: return null
        if (inner == null) return outer
        return if (local == SOLID_CENTER.localId(max(1, ts.columns))) inner else outer
    }

    /** True if the cell at (x, y) is solid [terrainId] (base tileset or solid center of a transition into it). */
    fun isSolidTerrain(map: TmxMap, layer: TmxTileLayer, x: Int, y: Int, terrainId: String): Boolean {
        if (!layer.inBounds(x, y)) return false
        val raw = rawGid(layer[x, y])
        if (raw == 0) return false
        val ts = map.tilesetFor(raw) ?: return false
        val (outer, inner) = classifyTileset(ts) ?: return false
        val local = raw - ts.firstGid
        if (inner == null) {
            if (outer != terrainId) return false
            // Lava.tsx is itself a 3x7 sheet: only its center tile (4) is solid lava (others are lava-cliff).
            return if (terrainId == "lava") local == 4 else true
        }
        return inner == terrainId && local == SOLID_CENTER.localId(max(1, ts.columns))
    }

    /**
     * Finds the best built-in transition tileset between [outer] and [inner] for [preferredStyle].
     * Checks official `ridges/` TSX definitions first, then official built-in `bitmaps/` transition sheets
     * (covering `longgrass2stone`, `longgrass2lava`, `dirt2stone`, `dirt2lava`, `sand2lava`, etc.).
     */
    fun findTransition(
        builtins: BuiltinTilesets,
        outer: String,
        inner: String,
        preferredStyle: AutoTileEdgeStyle,
    ): TransitionTilesetInfo? {
        val o = normalizeTerrainName(outer)
        val i = normalizeTerrainName(inner)
        val tsxCandidates = builtins.pickerTsxPaths.mapNotNull(::parseTransitionPath)
            .filter { it.outerTerrain == o && it.innerTerrain == i }
        val bmpCandidates = builtins.builtinImageNames.mapNotNull(::parseTransitionBitmap)
            .filter { it.outerTerrain == o && it.innerTerrain == i }
        val allCandidates = tsxCandidates + bmpCandidates
        if (allCandidates.isEmpty()) return null
        val prefOrder = when (preferredStyle) {
            AutoTileEdgeStyle.FLAT -> listOf("flat", "ridge", "hill", "broken")
            AutoTileEdgeStyle.RIDGE -> listOf("ridge", "flat", "hill", "broken")
            AutoTileEdgeStyle.HILL -> listOf("hill", "ridge", "flat", "broken")
        }
        for (style in prefOrder) {
            tsxCandidates.firstOrNull { it.style == style }?.let { return it }
            bmpCandidates.firstOrNull { it.style == style }?.let { return it }
        }
        return allCandidates.first()
    }

    /** True if [tileset] follows the standard 3x5 / 3x7 / 3x10 auto-tile sheet geometry. */
    fun isCustomAutoTileSheet(tileset: TmxTileset?): Boolean =
        tileset != null && !tileset.missing && tileset.columns == 3 && tileset.tileCount >= 15

    /**
     * Paints with any 3x5 / 3x7 / 3x10 transition tileset: center cells become `(1,1)` (`firstGid + 4`)
     * and surrounding cells automatically receive matching corner/edge tiles from the same tileset.
     */
    fun paintWithCustomSheet(
        layer: TmxTileLayer,
        tileset: TmxTileset,
        cells: Iterable<Pair<Int, Int>>,
        writeTile: (x: Int, y: Int, gid: Int) -> Unit,
    ) {
        val solidGid = tileset.firstGid + SOLID_CENTER.localId(3)
        val minGid = tileset.firstGid
        val maxGid = tileset.firstGid + tileset.tileCount - 1
        val table = tableFor(tileset)

        val frontier = LinkedHashSet<Long>()
        for ((x, y) in cells) {
            if (!layer.inBounds(x, y)) continue
            writeTile(x, y, solidGid)
            enqueueNeighbors(layer, x, y, frontier)
        }

        fun isSolid(x: Int, y: Int): Boolean = layer.inBounds(x, y) && rawGid(layer[x, y]) == solidGid

        var currentFrontier = frontier
        repeat(4) {
            if (currentFrontier.isEmpty()) return@repeat
            val nextFrontier = LinkedHashSet<Long>()
            for (key in currentFrontier) {
                val x = unpackX(key)
                val y = unpackY(key)
                if (isSolid(x, y)) continue
                val mask = computeMask(x, y, ::isSolid)
                val slot = table[mask] ?: continue
                if (slot.isSolidCenter) {
                    writeTile(x, y, solidGid)
                    enqueueNeighbors(layer, x, y, nextFrontier)
                } else {
                    val gid = tileset.firstGid + slot.localId(3)
                    if (gid in minGid..maxGid) writeTile(x, y, gid)
                }
            }
            currentFrontier = nextFrontier
        }
    }

    fun paintWithCustomSheet(
        layer: TmxTileLayer,
        tileset: TmxTileset,
        centerX: Int,
        centerY: Int,
        radius: Int,
        writeTile: (x: Int, y: Int, gid: Int) -> Unit,
    ) {
        val r = radius.coerceIn(0, 8)
        val cells = ArrayList<Pair<Int, Int>>((r * 2 + 1) * (r * 2 + 1))
        for (dy in -r..r) for (dx in -r..r) cells += (centerX + dx) to (centerY + dy)
        paintWithCustomSheet(layer, tileset, cells, writeTile)
    }

    /** Paints an arbitrary set of [cells] with [targetTerrainId] and auto-tiles all resulting borders. */
    fun paintTerrainCells(
        map: TmxMap,
        layer: TmxTileLayer,
        builtins: BuiltinTilesets,
        targetTerrainId: String,
        edgeStyle: AutoTileEdgeStyle,
        cells: List<Pair<Int, Int>>,
        ensureBuiltinTileset: (String) -> TmxTileset?,
        ensureTransitionTileset: (TransitionTilesetInfo) -> TmxTileset?,
        writeTile: (x: Int, y: Int, gid: Int) -> Unit,
    ) {
        if (cells.isEmpty()) return
        val target = terrainById(targetTerrainId) ?: return
        val baseTs = ensureBuiltinTileset(target.baseTsx) ?: return
        val baseGid = baseGidFor(target, baseTs)

        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
        val neighboringTerrains = LinkedHashSet<String>()
        val existingReverseTilesets = LinkedHashMap<String, TmxTileset>()
        for ((cx, cy) in cells) {
            if (!layer.inBounds(cx, cy)) continue
            minX = min(minX, cx); minY = min(minY, cy)
            maxX = max(maxX, cx); maxY = max(maxY, cy)
            for (dy in -2..2) for (dx in -2..2) {
                val nx = cx + dx; val ny = cy + dy
                if (!layer.inBounds(nx, ny)) continue
                val raw = rawGid(layer[nx, ny])
                if (raw == 0) continue
                val ts = map.tilesetFor(raw) ?: continue
                val (outer, inner) = classifyTileset(ts) ?: continue
                val local = raw - ts.firstGid
                val cols = max(1, ts.columns)
                if (inner == null) {
                    if (outer != target.id) neighboringTerrains += outer
                } else {
                    if (outer != target.id) neighboringTerrains += outer
                    if (inner != target.id) neighboringTerrains += inner
                    if (outer == target.id && inner != target.id && local != SOLID_CENTER.localId(cols)) {
                        existingReverseTilesets.putIfAbsent(inner, ts)
                    }
                }
            }
        }
        if (minX > maxX) return

        // Same-terrain Ridge/Hill elevation mode (e.g. LongGrass LongGrass - Hill / Stone Stone - Ridge)
        if (neighboringTerrains.isEmpty() && edgeStyle != AutoTileEdgeStyle.FLAT) {
            val selfTrans = findTransition(builtins, target.id, target.id, edgeStyle)
            if (selfTrans != null && selfTrans.style == edgeStyle.tsxSuffix.lowercase()) {
                val transTs = ensureTransitionTileset(selfTrans)
                if (transTs != null) {
                    paintWithCustomSheet(layer, transTs, cells, writeTile)
                    return
                }
            }
        }

        // Paint core footprint with target base terrain.
        val coreFrontier = LinkedHashSet<Long>()
        val paintedCore = LinkedHashSet<Long>()
        for ((x, y) in cells) {
            if (!layer.inBounds(x, y)) continue
            writeTile(x, y, baseGid)
            paintedCore += pack(x, y)
            enqueueNeighbors(layer, x, y, coreFrontier)
        }
        coreFrontier.removeAll(paintedCore)

        // Clean up or refresh any existing (target -> other) reverse border tiles in the immediate frontier
        // whose `other` cells may have just been overwritten by painting `target`.
        for (key in coreFrontier) {
            val x = unpackX(key)
            val y = unpackY(key)
            val raw = rawGid(layer[x, y])
            if (raw == 0) continue
            val ts = map.tilesetFor(raw) ?: continue
            val (outer, inner) = classifyTileset(ts) ?: continue
            val cols = max(1, ts.columns)
            if (outer == target.id && inner != null && inner != target.id && (raw - ts.firstGid) != SOLID_CENTER.localId(cols)) {
                val mask = computeMask(x, y) { nx, ny -> isSolidTerrain(map, layer, nx, ny, inner) }
                if (mask == 0) {
                    writeTile(x, y, baseGid)
                } else {
                    val slot = tableFor(ts)[mask]
                    if (slot != null && !slot.isSolidCenter) {
                        val local = slot.localId(cols)
                        if (local in 0 until ts.tileCount) writeTile(x, y, ts.firstGid + local)
                    }
                }
            }
        }

        // Resolve per-neighbor-terrain transition direction WITHOUT letting one terrain's transition
        // overwrite neighbors belonging to a different terrain (prevents e.g. mountain edges from
        // spilling across longgrass when painting a third terrain between them).
        val forwardByOuter = LinkedHashMap<String, TmxTileset>()
        val reverseByInner = LinkedHashMap<String, TmxTileset>()
        for (other in neighboringTerrains) {
            val existingReverse = existingReverseTilesets[other]
            if (existingReverse != null) {
                reverseByInner[other] = existingReverse
                continue
            }
            val forwardTs = findTransition(builtins, outer = other, inner = target.id, preferredStyle = edgeStyle)
                ?.let(ensureTransitionTileset)
            if (forwardTs != null) {
                forwardByOuter[other] = forwardTs
                continue
            }
            val reverseTs = findTransition(builtins, outer = target.id, inner = other, preferredStyle = edgeStyle)
                ?.let(ensureTransitionTileset)
            if (reverseTs != null) {
                reverseByInner[other] = reverseTs
            }
        }

        if (forwardByOuter.isNotEmpty()) {
            applyUnifiedForwardTransitions(map, layer, target.id, baseGid, forwardByOuter, coreFrontier, writeTile)
        }
        for ((other, reverseTs) in reverseByInner) {
            applyReverseTransition(map, layer, target.id, other, baseGid, reverseTs, paintedCore, minX, minY, maxX, maxY, writeTile)
        }
    }

    /** Convenience single-center square brush wrapper around [paintTerrainCells]. */
    fun paintTerrain(
        map: TmxMap,
        layer: TmxTileLayer,
        builtins: BuiltinTilesets,
        targetTerrainId: String,
        edgeStyle: AutoTileEdgeStyle,
        centerX: Int,
        centerY: Int,
        radius: Int,
        ensureBuiltinTileset: (String) -> TmxTileset?,
        ensureTransitionTileset: (TransitionTilesetInfo) -> TmxTileset? = { info ->
            info.tsxPath?.let(ensureBuiltinTileset)
        },
        writeTile: (x: Int, y: Int, gid: Int) -> Unit,
    ) {
        val r = radius.coerceIn(0, 8)
        val cells = ArrayList<Pair<Int, Int>>((r * 2 + 1) * (r * 2 + 1))
        for (dy in -r..r) for (dx in -r..r) cells += (centerX + dx) to (centerY + dy)
        paintTerrainCells(
            map = map,
            layer = layer,
            builtins = builtins,
            targetTerrainId = targetTerrainId,
            edgeStyle = edgeStyle,
            cells = cells,
            ensureBuiltinTileset = ensureBuiltinTileset,
            ensureTransitionTileset = ensureTransitionTileset,
            writeTile = writeTile,
        )
    }

    private val WHOLE_MAP_LAYER_ORDER = listOf(
        "longgrass", "shortgrass", "dirt", "sand", "dust", "snow", "ice",
        "shallowwater", "water", "deepwater",
        "stone", "mountain", "lava",
    )

    /**
     * Removes 1-tile-wide slivers and diagonal pinch points so every terrain patch is >= 2 tiles thick,
     * preventing torn edges and broken corners when applying 3x7 / 3x5 Rusted Warfare transitions.
     */
    fun cleanGridForAutoTile(grid: Array<String>, width: Int, height: Int): Array<String> {
        val current = grid.copyOf()
        val next = grid.copyOf()
        repeat(2) {
            for (y in 0 until height) for (x in 0 until width) {
                val here = current[y * width + x]
                val n = if (y > 0) current[(y - 1) * width + x] else here
                val s = if (y < height - 1) current[(y + 1) * width + x] else here
                val w = if (x > 0) current[y * width + (x - 1)] else here
                val e = if (x < width - 1) current[y * width + (x + 1)] else here
                val pinchedH = (w != here && e != here)
                val pinchedV = (n != here && s != here)
                if (pinchedH || pinchedV) {
                    val candidates = arrayOf(n, s, w, e).filter { it != here }
                    next[y * width + x] = candidates.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: here
                } else {
                    next[y * width + x] = here
                }
            }
            System.arraycopy(next, 0, current, 0, current.size)
        }
        return current
    }

    /**
     * Runs a clean, layered whole-map auto-tile pass on [layer] from an array of per-cell terrain IDs:
     * 1. Cleans 1-tile slivers so regions satisfy the 2-tile minimum width of 3x7 / 3x5 transitions.
     * 2. Fills Ground with the dominant background terrain.
     * 3. Paints each remaining terrain layer in nested elevation order via [paintTerrainCells],
     *    eliminating double seams and conflicting two-way transitions.
     */
    fun applyWholeMapFromGrid(
        map: TmxMap,
        layer: TmxTileLayer,
        builtins: BuiltinTilesets,
        terrainGrid: Array<String>,
        edgeStyle: AutoTileEdgeStyle,
        ensureBuiltinTileset: (String) -> TmxTileset?,
        ensureTransitionTileset: (TransitionTilesetInfo) -> TmxTileset?,
        writeTile: (x: Int, y: Int, gid: Int) -> Unit,
    ) {
        val w = layer.width
        val h = layer.height
        if (terrainGrid.size != w * h || terrainGrid.isEmpty()) return

        val cleaned = cleanGridForAutoTile(terrainGrid, w, h)
        val counts = HashMap<String, Int>()
        for (id in cleaned) counts[id] = (counts[id] ?: 0) + 1
        // Prefer a flat land base if closely tied, otherwise pick the dominant terrain on the map.
        val dominant = counts.entries.maxByOrNull { it.value }?.key ?: "longgrass"

        val baseSpec = terrainById(dominant) ?: TERRAINS.first()
        val baseTs = ensureBuiltinTileset(baseSpec.baseTsx) ?: return
        val baseGid = baseGidFor(baseSpec, baseTs)
        for (y in 0 until h) for (x in 0 until w) {
            writeTile(x, y, baseGid)
        }

        // Paint remaining terrains in clean nested order (e.g. shallowwater -> water -> deepwater, stone -> lava).
        val remaining = counts.keys.filter { it != dominant }.sortedBy { id ->
            val idx = WHOLE_MAP_LAYER_ORDER.indexOf(id)
            if (idx >= 0) idx else 100
        }
        for (terrainId in remaining) {
            val cells = ArrayList<Pair<Int, Int>>(counts[terrainId] ?: 16)
            for (y in 0 until h) for (x in 0 until w) {
                if (cleaned[y * w + x] == terrainId) cells += x to y
            }
            if (cells.isEmpty()) continue
            val styleForLayer = when (terrainId) {
                "shallowwater", "water", "deepwater", "sand", "dust", "dirt", "shortgrass", "longgrass", "snow", "ice" -> AutoTileEdgeStyle.FLAT
                else -> edgeStyle
            }
            paintTerrainCells(
                map = map,
                layer = layer,
                builtins = builtins,
                targetTerrainId = terrainId,
                edgeStyle = styleForLayer,
                cells = cells,
                ensureBuiltinTileset = ensureBuiltinTileset,
                ensureTransitionTileset = ensureTransitionTileset,
                writeTile = writeTile,
            )
        }
    }

    private fun terrainOrderRank(terrainId: String): Int {
        val idx = WHOLE_MAP_LAYER_ORDER.indexOf(terrainId)
        return if (idx >= 0) idx else 100
    }

    /**
     * Resolves the true exterior terrain owning cell `(x, y)` relative to [targetId].
     * - Pure solid cells always keep their own terrain.
     * - Existing `(A -> targetId)` border cells keep `A`.
     * - Existing `(targetId -> B)` reverse borders return `null` (handled by reverse pass, not forward).
     * - Existing `(A -> B)` junction borders between two unrelated terrains vote by adjacent solid
     *   neighbors so cliff/mountain borders never leak onto adjacent flat ground.
     */
    private fun resolveExteriorTerrain(
        map: TmxMap,
        layer: TmxTileLayer,
        x: Int,
        y: Int,
        targetId: String,
        ownerCache: Map<Long, String>,
    ): String? {
        ownerCache[pack(x, y)]?.let { return it }
        if (!layer.inBounds(x, y)) return null
        val raw = rawGid(layer[x, y])
        if (raw == 0) return null
        val ts = map.tilesetFor(raw) ?: return null
        val (outer, inner) = classifyTileset(ts) ?: return null
        val cols = max(1, ts.columns)
        val local = raw - ts.firstGid
        if (inner == null) {
            return outer.takeIf { it != targetId }
        }
        if (inner == targetId) {
            return if (local == SOLID_CENTER.localId(cols)) null else outer.takeIf { it != targetId }
        }
        if (outer == targetId) {
            return null
        }
        if (local == SOLID_CENTER.localId(cols)) {
            return inner
        }
        // Cell is an existing transition between two unrelated terrains (outer <-> inner).
        var cardOuter = 0
        var cardInner = 0
        for ((dx, dy) in CARDINALS) {
            if (isSolidTerrain(map, layer, x + dx, y + dy, outer)) cardOuter++
            if (isSolidTerrain(map, layer, x + dx, y + dy, inner)) cardInner++
        }
        if (cardOuter != cardInner) return if (cardOuter > cardInner) outer else inner
        var allOuter = 0
        var allInner = 0
        for (dy in -1..1) for (dx in -1..1) {
            if (dx == 0 && dy == 0) continue
            if (isSolidTerrain(map, layer, x + dx, y + dy, outer)) allOuter++
            if (isSolidTerrain(map, layer, x + dx, y + dy, inner)) allInner++
        }
        if (allOuter != allInner) return if (allOuter > allInner) outer else inner
        return if (terrainOrderRank(outer) <= terrainOrderRank(inner)) outer else inner
    }

    private fun applyUnifiedForwardTransitions(
        map: TmxMap,
        layer: TmxTileLayer,
        targetId: String,
        targetBaseGid: Int,
        forwardByOuter: Map<String, TmxTileset>,
        initialFrontier: Set<Long>,
        writeTile: (x: Int, y: Int, gid: Int) -> Unit,
    ) {
        // Snapshot exterior ownership for the initial frontier before writing any border tiles so
        // 3-way junction voting does not depend on iteration order across neighboring frontier cells.
        val ownerCache = HashMap<Long, String>(initialFrontier.size * 2)
        for (key in initialFrontier) {
            val x = unpackX(key)
            val y = unpackY(key)
            if (!isSolidTerrain(map, layer, x, y, targetId)) {
                resolveExteriorTerrain(map, layer, x, y, targetId, ownerCache)?.let { ownerCache[key] = it }
            }
        }
        var frontier = LinkedHashSet(initialFrontier)
        repeat(4) {
            if (frontier.isEmpty()) return@repeat
            val nextFrontier = LinkedHashSet<Long>()
            for (key in frontier) {
                val x = unpackX(key)
                val y = unpackY(key)
                if (isSolidTerrain(map, layer, x, y, targetId)) continue
                val owner = resolveExteriorTerrain(map, layer, x, y, targetId, ownerCache) ?: continue
                val transTs = forwardByOuter[owner] ?: continue
                val cols = max(1, transTs.columns)
                val table = tableFor(transTs)
                val mask = computeMask(x, y) { nx, ny -> isSolidTerrain(map, layer, nx, ny, targetId) }
                val slot = table[mask] ?: continue
                if (slot.isSolidCenter) {
                    writeTile(x, y, targetBaseGid)
                    ownerCache.remove(key)
                    enqueueNeighbors(layer, x, y, nextFrontier)
                } else {
                    val local = slot.localId(cols)
                    if (local in 0 until transTs.tileCount) {
                        writeTile(x, y, transTs.firstGid + local)
                        ownerCache[key] = owner
                    }
                }
            }
            // Snapshot owners for any newly enqueued pass-2+ neighbors before mutating them.
            for (key in nextFrontier) {
                if (key !in ownerCache) {
                    val nx = unpackX(key)
                    val ny = unpackY(key)
                    if (!isSolidTerrain(map, layer, nx, ny, targetId)) {
                        resolveExteriorTerrain(map, layer, nx, ny, targetId, ownerCache)?.let { ownerCache[key] = it }
                    }
                }
            }
            frontier = nextFrontier
        }
    }

    private fun applyReverseTransition(
        map: TmxMap,
        layer: TmxTileLayer,
        targetId: String,
        otherId: String,
        targetBaseGid: Int,
        transTs: TmxTileset,
        paintedCore: Set<Long>,
        coreMinX: Int,
        coreMinY: Int,
        coreMaxX: Int,
        coreMaxY: Int,
        writeTile: (x: Int, y: Int, gid: Int) -> Unit,
    ) {
        val cols = max(1, transTs.columns)
        val table = tableFor(transTs)
        val expandCheck = ArrayList(paintedCore)
        for (key in expandCheck) {
            val x = unpackX(key)
            val y = unpackY(key)
            val mask = computeMask(x, y) { nx, ny -> isSolidTerrain(map, layer, nx, ny, otherId) }
            val slot = table[mask]
            if (slot != null && slot.isSolidCenter) {
                for (dy in 0..1) for (dx in 0..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (layer.inBounds(nx, ny) && isSolidTerrain(map, layer, nx, ny, otherId)) {
                        writeTile(nx, ny, targetBaseGid)
                    }
                }
            }
        }

        val minX = max(0, coreMinX - 2)
        val maxX = min(layer.width - 1, coreMaxX + 2)
        val minY = max(0, coreMinY - 2)
        val maxY = min(layer.height - 1, coreMaxY + 2)

        // Strictly match ONLY solid target cells or border tiles belonging to THIS reverse tileset,
        // never clobbering borders owned by a third terrain transition.
        fun isSolidTargetOrThisTrans(x: Int, y: Int): Boolean {
            if (!layer.inBounds(x, y)) return false
            val raw = rawGid(layer[x, y])
            if (raw == 0) return false
            val ts = map.tilesetFor(raw) ?: return false
            if (ts === transTs) return (raw - ts.firstGid) != SOLID_CENTER.localId(cols)
            return isSolidTerrain(map, layer, x, y, targetId)
        }

        fun isThisTransBorder(x: Int, y: Int): Boolean {
            if (!layer.inBounds(x, y)) return false
            val raw = rawGid(layer[x, y])
            if (raw == 0) return false
            val ts = map.tilesetFor(raw) ?: return false
            return ts === transTs && (raw - ts.firstGid) != SOLID_CENTER.localId(cols)
        }

        repeat(2) {
            var expanded = false
            for (y in minY..maxY) for (x in minX..maxX) {
                if (!isSolidTargetOrThisTrans(x, y)) continue
                val mask = computeMask(x, y) { nx, ny -> isSolidTerrain(map, layer, nx, ny, otherId) }
                if (mask == 0) {
                    if (isThisTransBorder(x, y)) writeTile(x, y, targetBaseGid)
                    continue
                }
                val slot = table[mask] ?: continue
                if (slot.isSolidCenter) {
                    var widened = false
                    if (pack(x, y) in paintedCore || (x in (coreMinX - 1)..(coreMaxX + 1) && y in (coreMinY - 1)..(coreMaxY + 1))) {
                        for ((dx, dy) in CARDINALS) {
                            val nx = x + dx
                            val ny = y + dy
                            if (layer.inBounds(nx, ny) && isSolidTerrain(map, layer, nx, ny, otherId)) {
                                writeTile(nx, ny, targetBaseGid)
                                widened = true
                            }
                        }
                    }
                    if (widened) expanded = true
                } else {
                    val local = slot.localId(cols)
                    if (local in 0 until transTs.tileCount) {
                        writeTile(x, y, transTs.firstGid + local)
                    }
                }
            }
            if (!expanded) return@repeat
        }
    }

    private val CARDINALS = arrayOf(0 to -1, 1 to 0, 0 to 1, -1 to 0)

    private inline fun computeMask(x: Int, y: Int, match: (Int, Int) -> Boolean): Int {
        var mask = 0
        if (match(x - 1, y - 1)) mask = mask or BIT_NW
        if (match(x + 1, y - 1)) mask = mask or BIT_NE
        if (match(x + 1, y + 1)) mask = mask or BIT_SE
        if (match(x - 1, y + 1)) mask = mask or BIT_SW
        if (match(x, y - 1)) mask = mask or BIT_N
        if (match(x + 1, y)) mask = mask or BIT_E
        if (match(x, y + 1)) mask = mask or BIT_S
        if (match(x - 1, y)) mask = mask or BIT_W
        return mask
    }

    private fun enqueueNeighbors(layer: TmxTileLayer, x: Int, y: Int, out: MutableSet<Long>) {
        for (dy in -1..1) for (dx in -1..1) {
            if (dx == 0 && dy == 0) continue
            val nx = x + dx
            val ny = y + dy
            if (layer.inBounds(nx, ny)) out += pack(nx, ny)
        }
    }

    private fun pack(x: Int, y: Int): Long = (x.toLong() shl 32) or (y.toLong() and 0xFFFFFFFFL)
    private fun unpackX(key: Long): Int = (key ushr 32).toInt()
    private fun unpackY(key: Long): Int = key.toInt()
}
