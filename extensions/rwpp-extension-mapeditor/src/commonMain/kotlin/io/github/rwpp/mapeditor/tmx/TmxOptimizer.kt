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
        val count = map.tilesets.size
        if (count == 0) return emptyList()
        val refCounts = IntArray(count)
        val firstGids = IntArray(count) { map.tilesets[it].firstGid }
        val tileCounts = IntArray(count) { map.tilesets[it].tileCount }
        val nextBoundaries = LongArray(count) { index ->
            val current = firstGids[index]
            var next = Long.MAX_VALUE
            for (other in firstGids) if (other > current && other.toLong() < next) next = other.toLong()
            next
        }
        // Sort tileset indices by firstGid for O(log N) lookup with a 1-entry cache for runs of identical tilesets.
        val sortedOrder = (0 until count).sortedBy { firstGids[it] }.toIntArray()
        val sortedFirstGids = IntArray(count) { firstGids[sortedOrder[it]] }
        val usedBits = Array(count) { idx ->
            val tc = tileCounts[idx]
            if (tc in 1..65536) BooleanArray(tc) else null
        }
        val usedOverflow = Array<HashSet<Int>?>(count) { idx ->
            if (usedBits[idx] == null) HashSet() else null
        }

        var lastIdx = -1
        var lastFirst = 0
        var lastNext = 0L

        fun visit(gid: Int) {
            val raw = rawGid(gid)
            if (raw == 0) return
            val tsIdx = if (lastIdx >= 0 && raw >= lastFirst && raw < lastNext) {
                lastIdx
            } else {
                var lo = 0
                var hi = count - 1
                var found = -1
                while (lo <= hi) {
                    val mid = (lo + hi) ushr 1
                    if (sortedFirstGids[mid] <= raw) {
                        found = mid
                        lo = mid + 1
                    } else {
                        hi = mid - 1
                    }
                }
                if (found < 0) return
                val idx = sortedOrder[found]
                if (raw >= nextBoundaries[idx]) return
                lastIdx = idx
                lastFirst = firstGids[idx]
                lastNext = nextBoundaries[idx]
                idx
            }
            refCounts[tsIdx]++
            val local = raw - firstGids[tsIdx]
            val tc = tileCounts[tsIdx]
            if (local >= 0 && (tc <= 0 || local < tc)) {
                val bits = usedBits[tsIdx]
                if (bits != null && local < bits.size) {
                    bits[local] = true
                } else {
                    (usedOverflow[tsIdx] ?: HashSet<Int>().also { usedOverflow[tsIdx] = it }).add(local)
                }
            }
        }

        fun scanLayers(items: List<TmxLayerItem>) {
            for (layer in items) when (layer) {
                is TmxTileLayer -> for (gid in layer.data) visit(gid)
                is TmxObjectGroup -> for (obj in layer.objects) obj.gid?.let(::visit)
                is TmxGroupLayer -> scanLayers(layer.layers)
                is TmxImageLayer -> Unit
            }
        }
        scanLayers(map.layers)

        return map.tilesets.mapIndexed { index, ts ->
            val sorted = ArrayList<Int>()
            usedBits[index]?.let { bits ->
                for (i in bits.indices) if (bits[i]) sorted += i
            }
            usedOverflow[index]?.takeIf { it.isNotEmpty() }?.let { extra ->
                sorted.addAll(extra)
                sorted.sort()
            }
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
            fun remapLayers(items: List<TmxLayerItem>) {
                for (layer in items) when (layer) {
                    is TmxTileLayer -> for (i in layer.data.indices) layer.data[i] = remap(layer.data[i])
                    is TmxObjectGroup -> for (obj in layer.objects) obj.gid?.let { obj.gid = remap(it) }
                    is TmxGroupLayer -> remapLayers(layer.layers)
                    is TmxImageLayer -> Unit
                }
            }
            remapLayers(out.layers)
        }
        if (removed.isNotEmpty()) {
            val remaining = out.tilesets.filterIndexed { index, _ -> index !in removed }
            out.tilesets.clear()
            out.tilesets.addAll(remaining)
        }
        return CompactionResult(out, CompactionStats(compacted, removedCount, skipped, remappedGids))
    }

    private fun cloneLayerItem(item: TmxLayerItem): TmxLayerItem = when (item) {
        is TmxTileLayer -> TmxTileLayer(
            item.name, item.width, item.height, item.data.copyOf(), item.visible, item.opacity,
            TmxProperties(item.properties), TmxProperties(item.extraAttrs),
        )
        is TmxObjectGroup -> TmxObjectGroup(
            item.name, item.objects.mapTo(ArrayList()) { it.copy() }, item.visible, item.opacity, item.color,
            TmxProperties(item.properties), TmxProperties(item.extraAttrs),
        )
        is TmxImageLayer -> item.copyShallow()
        is TmxGroupLayer -> TmxGroupLayer(
            item.name, item.layers.mapTo(ArrayList()) { cloneLayerItem(it) }, item.visible, item.opacity,
            item.offsetX, item.offsetY, item.parallaxX, item.parallaxY, item.tintColor,
            TmxProperties(item.properties), TmxProperties(item.extraAttrs),
        )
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
        layers = map.layers.mapTo(ArrayList()) { cloneLayerItem(it) },
        extraAttrs = TmxProperties(map.extraAttrs),
    )
}
