/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/tmx/optimize.ts), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.tmx

import io.github.rwpp.api.game.map.MapPreviewRaster
import io.github.rwpp.api.game.map.encodeMapPreviewPng
import io.github.rwpp.mapeditor.game.TileRaster
import java.util.Base64
import java.util.TreeMap
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

data class EmbeddedTilesetUsage(
    val tilesetIndex: Int,
    val firstGid: Int,
    val nextFirstGid: Long,
    val usedLocalIds: List<Int>,
    val referencedGids: Int,
    val tileCount: Int,
    val eligible: Boolean,
    val unusedTileCount: Int,
)

data class CompactionStats(
    val compactedTilesets: Int = 0,
    val removedTilesets: Int = 0,
    val skippedTilesets: Int = 0,
    val remappedGids: Int = 0,
)

data class CompactionResult(val map: TmxMap, val stats: CompactionStats)

/**
 * Compacts unused tiles from custom `embedded_png` tilesets on a cloned map for export,
 * keeping the live editor map untouched.
 */
object TmxOptimizer {
    fun isEmbeddedCustom(tileset: TmxTileset): Boolean =
        !tileset.builtin && tileset.source == null && !tileset.embeddedPng.isNullOrBlank()

    fun analyzeUsage(map: TmxMap): List<EmbeddedTilesetUsage> {
        val usedSets = Array(map.tilesets.size) { HashSet<Int>() }
        val refCounts = IntArray(map.tilesets.size)
        val nextBoundaries = LongArray(map.tilesets.size) { index ->
            val current = map.tilesets[index].firstGid
            map.tilesets.filter { it.firstGid > current }.minOfOrNull { it.firstGid.toLong() } ?: Long.MAX_VALUE
        }

        fun visit(gid: Int?) {
            if (gid == null) return
            val raw = rawGid(gid)
            if (raw == 0) return
            for (index in map.tilesets.indices) {
                val ts = map.tilesets[index]
                if (raw >= ts.firstGid && raw < nextBoundaries[index]) {
                    refCounts[index]++
                    val local = raw - ts.firstGid
                    if (local >= 0 && (ts.tileCount <= 0 || local < ts.tileCount)) usedSets[index] += local
                }
            }
        }

        for (layer in map.layers) when (layer) {
            is TmxTileLayer -> for (gid in layer.data) visit(gid)
            is TmxObjectGroup -> for (obj in layer.objects) visit(obj.gid)
        }

        return map.tilesets.mapIndexed { index, ts ->
            val sorted = usedSets[index].sorted()
            EmbeddedTilesetUsage(
                tilesetIndex = index,
                firstGid = ts.firstGid,
                nextFirstGid = nextBoundaries[index],
                usedLocalIds = sorted,
                referencedGids = refCounts[index],
                tileCount = ts.tileCount,
                eligible = isEmbeddedCustom(ts),
                unusedTileCount = max(0, ts.tileCount - sorted.size),
            )
        }
    }

    fun compactForSerialization(map: TmxMap, rasterProvider: (TmxTileset) -> TileRaster?): CompactionResult {
        val plans = analyzeUsage(map)
        val out = cloneMap(map)
        val remaps = HashMap<Int, Map<Int, Int>>()
        val removed = HashSet<Int>()
        var compacted = 0
        var removedCount = 0
        var skipped = 0

        for (plan in plans) {
            if (!plan.eligible) continue
            val sourceTs = map.tilesets[plan.tilesetIndex]
            val outTs = out.tilesets[plan.tilesetIndex]
            if (plan.referencedGids == 0) {
                removed += plan.tilesetIndex
                removedCount++
                continue
            }
            val raster = rasterProvider(sourceTs)
            if (raster == null || plan.usedLocalIds.isEmpty()) {
                skipped++
                continue
            }
            val alreadyTight = plan.usedLocalIds.size == sourceTs.tileCount && sourceTs.spacing == 0 && sourceTs.margin == 0
            if (alreadyTight) continue

            val cols = max(1, ceil(sqrt(plan.usedLocalIds.size.toDouble())).toInt())
            val rows = max(1, ceil(plan.usedLocalIds.size.toDouble() / cols).toInt())
            val packedW = cols * sourceTs.tileWidth
            val packedH = rows * sourceTs.tileHeight
            val packedPixels = IntArray(packedW * packedH)
            val localRemap = HashMap<Int, Int>(plan.usedLocalIds.size)
            val nextTileProps = TreeMap<Int, TmxProperties>()

            plan.usedLocalIds.forEachIndexed { newLocal, oldLocal ->
                localRemap[oldLocal] = newLocal
                sourceTs.tileProperties[oldLocal]?.takeIf { it.isNotEmpty() }?.let { nextTileProps[newLocal] = TmxProperties(it) }
                val src = sourceTs.sourceRect(oldLocal)
                val dstX = (newLocal % cols) * sourceTs.tileWidth
                val dstY = (newLocal / cols) * sourceTs.tileHeight
                for (py in 0 until src[3]) {
                    val sy = src[1] + py
                    if (sy !in 0 until raster.height) continue
                    for (px in 0 until src[2]) {
                        val sx = src[0] + px
                        if (sx !in 0 until raster.width) continue
                        packedPixels[(dstY + py) * packedW + (dstX + px)] = raster.pixels[sy * raster.width + sx]
                    }
                }
            }

            val pngBytes = encodeMapPreviewPng(MapPreviewRaster(packedW, packedH, packedPixels))
            remaps[plan.tilesetIndex] = localRemap
            outTs.spacing = 0
            outTs.margin = 0
            outTs.columns = cols
            outTs.tileCount = plan.usedLocalIds.size
            outTs.imageWidth = packedW
            outTs.imageHeight = packedH
            outTs.properties[TmxTileset.EMBEDDED_PNG] = Base64.getEncoder().encodeToString(pngBytes)
            outTs.tileProperties.clear()
            outTs.tileProperties.putAll(nextTileProps)
            outTs.builtin = false
            outTs.missing = false
            compacted++
        }

        var remappedGids = 0
        if (remaps.isNotEmpty()) {
            val boundaries = plans.map { it.nextFirstGid }
            fun remap(gid: Int): Int {
                val raw = rawGid(gid)
                if (raw == 0) return gid
                val tsIndex = map.tilesets.indices.firstOrNull { raw >= map.tilesets[it].firstGid && raw < boundaries[it] } ?: return gid
                val localMap = remaps[tsIndex] ?: return gid
                val newLocal = localMap[raw - map.tilesets[tsIndex].firstGid] ?: return gid
                remappedGids++
                return (gid and GID_MASK.inv()) or (map.tilesets[tsIndex].firstGid + newLocal)
            }
            for (layer in out.layers) when (layer) {
                is TmxTileLayer -> for (i in layer.data.indices) layer.data[i] = remap(layer.data[i])
                is TmxObjectGroup -> for (obj in layer.objects) obj.gid?.let { obj.gid = remap(it) }
            }
        }
        if (removed.isNotEmpty()) {
            val remaining = out.tilesets.filterIndexed { index, _ -> index !in removed }
            out.tilesets.clear()
            out.tilesets.addAll(remaining)
        }
        return CompactionResult(out, CompactionStats(compacted, removedCount, skipped, remappedGids))
    }

    private fun cloneMap(map: TmxMap): TmxMap = TmxMap(
        version = map.version,
        tiledVersion = map.tiledVersion,
        renderOrder = map.renderOrder,
        width = map.width,
        height = map.height,
        tileWidth = map.tileWidth,
        tileHeight = map.tileHeight,
        nextObjectId = map.nextObjectId,
        properties = TmxProperties(map.properties),
        tilesets = map.tilesets.mapTo(ArrayList()) { it.copyDefinition() },
        layers = map.layers.mapTo(ArrayList()) { item ->
            when (item) {
                is TmxTileLayer -> TmxTileLayer(
                    item.name, item.width, item.height, item.data.copyOf(), item.visible, item.opacity,
                    TmxProperties(item.properties), TmxProperties(item.extraAttrs),
                )
                is TmxObjectGroup -> TmxObjectGroup(
                    item.name, item.objects.mapTo(ArrayList()) { it.copy() }, item.visible, item.opacity, item.color,
                    TmxProperties(item.properties), TmxProperties(item.extraAttrs),
                )
            }
        },
        extraAttrs = TmxProperties(map.extraAttrs),
    )
}
