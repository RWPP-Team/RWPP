/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.editor.TilesetImage
import io.github.rwpp.mapeditor.platform.imageBitmapFromArgb
import io.github.rwpp.mapeditor.tmx.FLIP_D
import io.github.rwpp.mapeditor.tmx.FLIP_H
import io.github.rwpp.mapeditor.tmx.FLIP_V
import io.github.rwpp.mapeditor.game.previewLayers
import io.github.rwpp.mapeditor.game.previewTerrain
import io.github.rwpp.mapeditor.platform.drawPreviewMarkers
import io.github.rwpp.mapeditor.platform.releasePreviewBitmap
import io.github.rwpp.mapeditor.tmx.TmxImageLayer
import io.github.rwpp.mapeditor.tmx.TmxMap
import io.github.rwpp.mapeditor.tmx.TmxTileLayer
import io.github.rwpp.mapeditor.tmx.TmxTileset
import io.github.rwpp.mapeditor.tmx.rawGid
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Near views use detailed chunks. The minimap and distant views share a one-pixel-per-tile
 * texture, following RELAY-CN/TMX-Web-Edit (src/render/avgColor.ts, Apache-2.0). Split it
 * into pages so a stroke only rebuilds touched pages and initial work fits a frame budget.
 * Each tile run owns its pages to preserve offsets and interleaved image layers.
 */
class TileRenderer(private val state: EditorState) {
    /** Complete terrain image, independent of viewport, LOD caches and per-frame budgets.
     * Call on the editor thread so an in-progress edit cannot change the document mid-export.
     */
    fun renderPreview(maxEdge: Int = 2048): ImageBitmap {
        val map = checkNotNull(state.map)
        val worldW = map.width.toLong() * map.tileWidth
        val worldH = map.height.toLong() * map.tileHeight
        require(worldW > 0 && worldH > 0)
        val zoom = min(1.0, maxEdge.toDouble() / max(worldW, worldH)).toFloat()
        val width = max(1, (worldW * zoom).roundToInt())
        val height = max(1, (worldH * zoom).roundToInt())
        val bitmap = ImageBitmap(width, height)
        try {
            paintPreview(map, bitmap, zoom)
            return bitmap
        } catch (failure: Throwable) {
            releasePreviewBitmap(bitmap)
            throw failure
        }
    }

    private fun paintPreview(map: TmxMap, bitmap: ImageBitmap, zoom: Float) {
        val width = bitmap.width
        val height = bitmap.height
        val canvas = Canvas(bitmap)
        val lookup = TilesetLookup(map, state)
        // At a pixel per tile or less, use bounded pages instead of millions of individual blits.
        // Oversized sprites still need the original tile geometry.
        val thumbnail = max(map.tileWidth, map.tileHeight) * zoom <= 1.001f &&
            map.tilesets.all { it.tileWidth == map.tileWidth && it.tileHeight == map.tileHeight }
        val paint = Paint().apply { filterQuality = FilterQuality.Low }
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, canvas, Size(width.toFloat(), height.toFloat())) {
            drawRect(parseTmxColor(map.extraAttrs["backgroundcolor"]) ?: Color(0xFF0B0E12))
            for (resolved in map.previewLayers()) {
                if (!resolved.visible || resolved.opacity <= 0f) continue
                when (val layer = resolved.item) {
                    is TmxImageLayer -> {
                        // Missing-resource outlines belong to the editor, never to an exported image.
                        if (state.layerImage(layer) != null) {
                            drawImageLayerPass(RenderPass.ImagePass(layer, resolved.opacity, resolved.offsetX, resolved.offsetY), zoom, 0f, 0f)
                        }
                    }
                    is TmxTileLayer -> {
                        if (!layer.previewTerrain()) continue
                        if (thumbnail) {
                            val layers = listOf(ResolvedTileLayer(layer, resolved.opacity))
                            val w = min(map.width, layer.width)
                            val h = min(map.height, layer.height)
                            val stepX = map.tileWidth * zoom
                            val stepY = map.tileHeight * zoom
                            for (y in 0 until h step PAGE) for (x in 0 until w step PAGE) {
                                val pw = min(PAGE, w - x)
                                val ph = min(PAGE, h - y)
                                val left = (x * stepX + resolved.offsetX * zoom).roundToInt()
                                val top = (y * stepY + resolved.offsetY * zoom).roundToInt()
                                val right = ((x + pw) * stepX + resolved.offsetX * zoom).roundToInt()
                                val bottom = ((y + ph) * stepY + resolved.offsetY * zoom).roundToInt()
                                if (right <= left || bottom <= top) continue
                                val page = averageTexture(layers, lookup, x, y, pw, ph)
                                try {
                                    canvas.drawImageRect(page, IntOffset.Zero, IntSize(pw, ph), IntOffset(left, top),
                                        IntSize(right - left, bottom - top), scaledPaint)
                                } finally {
                                    releasePreviewBitmap(page)
                                }
                            }
                            continue
                        }
                        paint.alpha = resolved.opacity
                        for (y in 0 until min(map.height, layer.height)) for (x in 0 until min(map.width, layer.width)) {
                            val gid = layer.data[y * layer.width + x]
                            val raw = rawGid(gid)
                            if (raw == 0) continue
                            val ts = lookup.find(raw) ?: continue
                            val local = raw - ts.firstGid
                            if (ts.tileCount in 1..local) continue
                            val srcX = ts.margin + local % ts.cols * ts.stepX
                            val srcY = ts.margin + local / ts.cols * ts.stepY
                            val image = ts.image.bitmap
                            if (srcX + ts.tileWidth > image.width || srcY + ts.tileHeight > image.height) continue
                            drawTile(
                                canvas, image, srcX, srcY, ts.tileWidth, ts.tileHeight,
                                ((x.toDouble() * map.tileWidth + resolved.offsetX) * zoom).toFloat(),
                                ((y.toDouble() * map.tileHeight + map.tileHeight - ts.tileHeight + resolved.offsetY) * zoom).toFloat(),
                                ts.tileWidth * zoom, ts.tileHeight * zoom, gid, paint,
                            )
                        }
                    }
                    else -> Unit // Trigger bounds, labels and selection overlays are editing aids.
                }
            }
        }
        drawPreviewMarkers(map, bitmap)
    }

    private class Chunk(val bitmap: ImageBitmap, val pixels: Int, var generation: Int)

    private class ResolvedTileLayer(val layer: TmxTileLayer, val opacity: Float)

    private sealed class RenderPass {
        class TileRun(
            val runIndex: Int,
            val layers: List<ResolvedTileLayer>,
            val offsetX: Double,
            val offsetY: Double,
        ) : RenderPass()

        class ImagePass(
            val layer: TmxImageLayer,
            val opacity: Float,
            val offsetX: Double,
            val offsetY: Double,
        ) : RenderPass()
    }

    private class TilesetLookupEntry(
        val firstGid: Int,
        val nextBoundary: Long,
        val tileCount: Int,
        val cols: Int,
        val margin: Int,
        val stepX: Int,
        val stepY: Int,
        val tileWidth: Int,
        val tileHeight: Int,
        val image: TilesetImage,
    )

    private class TilesetLookup(map: TmxMap, state: EditorState) {
        private val entries: Array<TilesetLookupEntry>
        private val firstGids: IntArray
        private var last: TilesetLookupEntry? = null

        init {
            val sorted = map.tilesets.sortedBy { it.firstGid }
            val list = ArrayList<TilesetLookupEntry>(sorted.size)
            for (i in sorted.indices) {
                val ts = sorted[i]
                val img = state.image(ts) ?: continue
                val next = if (i + 1 < sorted.size) sorted[i + 1].firstGid.toLong() else Long.MAX_VALUE
                list += TilesetLookupEntry(
                    firstGid = ts.firstGid,
                    nextBoundary = next,
                    tileCount = ts.tileCount,
                    cols = max(1, ts.columns),
                    margin = ts.margin,
                    stepX = ts.tileWidth + ts.spacing,
                    stepY = ts.tileHeight + ts.spacing,
                    tileWidth = ts.tileWidth,
                    tileHeight = ts.tileHeight,
                    image = img,
                )
            }
            entries = list.toTypedArray()
            firstGids = IntArray(entries.size) { entries[it].firstGid }
        }

        fun find(raw: Int): TilesetLookupEntry? {
            val cached = last
            if (cached != null && raw >= cached.firstGid && raw < cached.nextBoundary) return cached
            var lo = 0
            var hi = firstGids.size - 1
            var found = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (firstGids[mid] <= raw) {
                    found = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            if (found < 0) return null
            val entry = entries[found]
            if (raw >= entry.nextBoundary) return null
            last = entry
            return entry
        }
    }

    private val detailCache = object : LinkedHashMap<Long, Chunk>(128, 0.75f, true) {}
    private val coarseCache = object : LinkedHashMap<Long, Chunk>(256, 0.75f, true) {}
    private var detailCachedPixels = 0L
    private var coarseCachedPixels = 0L
    private var generations = IntArray(0)
    private var pageGenerations = IntArray(0)
    private var pagesX = 0
    private var pagesY = 0
    private var chunksX = 0
    private var chunksY = 0
    private var mapIdentity: TmxMap? = null
    private var mapWidth = 0
    private var mapHeight = 0
    private var cachedLookup: TilesetLookup? = null
    private var cachedPasses: List<RenderPass> = emptyList()
    private var cachedMetaMap: TmxMap? = null
    private var cachedMetaTileRev = -1
    private var cachedMetaStructRev = -1
    private var lastZoom = Float.NaN
    private var lastZoomChangeNanos = 0L

    /** Chunks still missing after the per-frame time budget; the canvas schedules another frame. */
    private var mainPending = false
    private var miniPending = false
    val pending get() = mainPending || (state.showMinimap && miniPending)

    /** True while the user is actively zooming (within debounce window). */
    val isActivelyZooming: Boolean
        get() = (System.nanoTime() - lastZoomChangeNanos) < ZOOM_SETTLE_NANOS

    private val tilePaint = Paint().apply { filterQuality = FilterQuality.None }
    private val scaledPaint = Paint().apply { filterQuality = FilterQuality.Low }
    private val tilesChangedListener: (Int, Int, Int, Int) -> Unit = ::invalidateTiles
    private val allTilesChangedListener: () -> Unit = ::invalidateAll

    fun attach() {
        state.onTilesChanged = tilesChangedListener
        state.onAllTilesChanged = allTilesChangedListener
    }

    fun dispose() {
        if (state.onTilesChanged === tilesChangedListener) state.onTilesChanged = null
        if (state.onAllTilesChanged === allTilesChangedListener) state.onAllTilesChanged = null
        clearCaches()
    }

    private fun clearCaches() {
        detailCache.clear()
        coarseCache.clear()
        detailCachedPixels = 0L
        coarseCachedPixels = 0L
    }

    fun invalidateAll() {
        clearCaches()
        mapIdentity = null
        cachedMetaMap = null
        cachedLookup = null
        cachedPasses = emptyList()
    }

    fun invalidateTiles(x0: Int, y0: Int, x1: Int, y1: Int) {
        ensureGrid()
        if (chunksX == 0 || chunksY == 0) return
        val cx0 = max(0, min(x0, x1) / CHUNK)
        val cy0 = max(0, min(y0, y1) / CHUNK)
        val cx1 = min(chunksX - 1, max(x0, x1) / CHUNK)
        val cy1 = min(chunksY - 1, max(y0, y1) / CHUNK)
        if (cx0 > cx1 || cy0 > cy1) return
        for (cy in cy0..cy1) for (cx in cx0..cx1) generations[cy * chunksX + cx]++
        for (py in cy0 / PAGE_CHUNKS..cy1 / PAGE_CHUNKS) {
            for (px in cx0 / PAGE_CHUNKS..cx1 / PAGE_CHUNKS) pageGenerations[py * pagesX + px]++
        }
    }

    private fun ensureGrid() {
        val map = state.map
        if (map !== mapIdentity || map == null || map.width != mapWidth || map.height != mapHeight) {
            clearCaches()
            mapIdentity = map
            mapWidth = map?.width ?: 0
            mapHeight = map?.height ?: 0
            chunksX = if (map == null) 0 else (map.width + CHUNK - 1) / CHUNK
            chunksY = if (map == null) 0 else (map.height + CHUNK - 1) / CHUNK
            generations = IntArray(chunksX * chunksY)
            pagesX = (chunksX + PAGE_CHUNKS - 1) / PAGE_CHUNKS
            pagesY = (chunksY + PAGE_CHUNKS - 1) / PAGE_CHUNKS
            pageGenerations = IntArray(pagesX * pagesY)
        }
    }

    /** Detail levels 0..2 halve the raster each step. The last level uses tile averages. */
    internal fun levelFor(zoom: Float): Int = when {
        zoom >= 0.85f -> 0
        zoom >= 0.42f -> 1
        zoom >= 0.21f -> 2
        else -> MAX_LEVEL
    }

    private fun cacheFor(level: Int): LinkedHashMap<Long, Chunk> =
        if (level < MAX_LEVEL) detailCache else coarseCache

    private fun getCached(cx: Int, cy: Int, level: Int, runIndex: Int): Chunk? =
        cacheFor(level)[key(cx, cy, level, runIndex)]

    private fun putCached(cx: Int, cy: Int, level: Int, runIndex: Int, chunk: Chunk) {
        val k = key(cx, cy, level, runIndex)
        if (level < MAX_LEVEL) {
            detailCache.remove(k)?.let { detailCachedPixels -= it.pixels }
            detailCache[k] = chunk
            detailCachedPixels += chunk.pixels
        } else {
            coarseCache.remove(k)?.let { coarseCachedPixels -= it.pixels }
            coarseCache[k] = chunk
            coarseCachedPixels += chunk.pixels
        }
    }

    private fun buildPasses(map: TmxMap): List<RenderPass> {
        val passes = ArrayList<RenderPass>(4)
        var currentRun: ArrayList<ResolvedTileLayer>? = null
        var currentOffX = 0.0
        var currentOffY = 0.0
        var runIndex = 0
        fun flushRun() {
            val run = currentRun ?: return
            if (run.isNotEmpty()) {
                passes += RenderPass.TileRun(runIndex++, run, currentOffX, currentOffY)
            }
            currentRun = null
        }
        for (resolved in map.resolvedLayers()) {
            if (!resolved.visible || resolved.opacity <= 0f) continue
            when (val item = resolved.item) {
                is TmxTileLayer -> {
                    if (currentRun == null || resolved.offsetX != currentOffX || resolved.offsetY != currentOffY) {
                        flushRun()
                        currentRun = ArrayList()
                        currentOffX = resolved.offsetX
                        currentOffY = resolved.offsetY
                    }
                    currentRun!! += ResolvedTileLayer(item, resolved.opacity)
                }
                is TmxImageLayer -> {
                    flushRun()
                    passes += RenderPass.ImagePass(item, resolved.opacity, resolved.offsetX, resolved.offsetY)
                }
                else -> Unit
            }
        }
        flushRun()
        return passes
    }

    fun DrawScope.drawTiles(zoom: Float, offsetX: Float, offsetY: Float, minimap: Boolean = false) {
        ensureGrid()
        val map = state.map ?: return
        if (minimap) miniPending = false else mainPending = false
        val nowNanos = System.nanoTime()
        if (!minimap && lastZoom != zoom) {
            if (!lastZoom.isNaN()) lastZoomChangeNanos = nowNanos
            lastZoom = zoom
        }
        val activeZoom = !minimap && isActivelyZooming
        if (cachedMetaMap !== map || cachedMetaTileRev != state.tileRevision || cachedMetaStructRev != state.structureRevision) {
            cachedMetaMap = map
            cachedMetaTileRev = state.tileRevision
            cachedMetaStructRev = state.structureRevision
            cachedPasses = buildPasses(map)
            cachedLookup = TilesetLookup(map, state)
        }
        val passes = cachedPasses
        val lookup = cachedLookup ?: return
        if (passes.isEmpty()) return
        val cellSize = max(map.tileWidth, map.tileHeight) * zoom
        val level = if (minimap || cellSize < 4.2f || (activeZoom && cellSize < 8f)) MAX_LEVEL else levelFor(zoom)
        val scale = 1f / (1 shl level)
        val startNanos = nowNanos
        var renderedThisFrame = 0

        for (pass in passes) {
            when (pass) {
                is RenderPass.ImagePass -> drawImageLayerPass(pass, zoom, offsetX, offsetY)
                is RenderPass.TileRun -> {
                    renderedThisFrame = drawTileRun(
                        map = map,
                        run = pass,
                        lookup = lookup,
                        zoom = zoom,
                        offsetX = (offsetX + pass.offsetX * zoom).toFloat(),
                        offsetY = (offsetY + pass.offsetY * zoom).toFloat(),
                        level = level,
                        scale = scale,
                        startNanos = startNanos,
                        renderedSoFar = renderedThisFrame,
                        activeZoom = activeZoom,
                        minimap = minimap,
                    )
                }
            }
        }
        trim()
    }

    private fun DrawScope.drawImageLayerPass(pass: RenderPass.ImagePass, zoom: Float, offsetX: Float, offsetY: Float) {
        val layer = pass.layer
        val decoded = state.layerImage(layer)
        val worldW = (if (layer.imageWidth > 0) layer.imageWidth else decoded?.sourceWidth ?: 0).toFloat()
        val worldH = (if (layer.imageHeight > 0) layer.imageHeight else decoded?.sourceHeight ?: 0).toFloat()
        val baseX = offsetX + (pass.offsetX * zoom).toFloat()
        val baseY = offsetY + (pass.offsetY * zoom).toFloat()
        if (decoded == null) {
            if (worldW > 0f && worldH > 0f) {
                val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                drawRect(
                    color = Color(0x22FF6B6B),
                    topLeft = Offset(baseX, baseY),
                    size = Size(worldW * zoom, worldH * zoom),
                )
                drawRect(
                    color = Color(0xCCFF6B6B),
                    topLeft = Offset(baseX, baseY),
                    size = Size(worldW * zoom, worldH * zoom),
                    style = Stroke(1.5f, pathEffect = dash),
                )
            }
            return
        }
        val drawW = max(1f, worldW * zoom)
        val drawH = max(1f, worldH * zoom)
        val tint = parseTmxColor(layer.tintColor)
        val paint = Paint().apply {
            filterQuality = FilterQuality.Low
            alpha = pass.opacity.coerceIn(0f, 1f)
            if (tint != null) colorFilter = ColorFilter.tint(tint, BlendMode.Modulate)
        }
        val srcSize = IntSize(decoded.bitmap.width, decoded.bitmap.height)

        if (!layer.repeatX && !layer.repeatY) {
            if (baseX > size.width || baseY > size.height || baseX + drawW < 0f || baseY + drawH < 0f) return
            drawContext.canvas.drawImageRect(
                decoded.bitmap,
                IntOffset.Zero,
                srcSize,
                IntOffset(baseX.roundToInt(), baseY.roundToInt()),
                IntSize(max(1, drawW.roundToInt()), max(1, drawH.roundToInt())),
                paint,
            )
            return
        }

        val startTileX = if (layer.repeatX) floor((0f - baseX) / drawW).toInt() else 0
        val endTileX = if (layer.repeatX) ceil((size.width - baseX) / drawW).toInt() else 0
        val startTileY = if (layer.repeatY) floor((0f - baseY) / drawH).toInt() else 0
        val endTileY = if (layer.repeatY) ceil((size.height - baseY) / drawH).toInt() else 0
        // Guard against extreme repeat counts when zoomed far out on tiny images.
        if ((endTileX - startTileX + 1).toLong() * (endTileY - startTileY + 1).toLong() > 4096L) return
        val dstSize = IntSize(max(1, drawW.roundToInt()), max(1, drawH.roundToInt()))
        for (ty in startTileY..endTileY) {
            val dy = (baseY + ty * drawH).roundToInt()
            for (tx in startTileX..endTileX) {
                val dx = (baseX + tx * drawW).roundToInt()
                drawContext.canvas.drawImageRect(decoded.bitmap, IntOffset.Zero, srcSize, IntOffset(dx, dy), dstSize, paint)
            }
        }
    }

    private fun DrawScope.drawTileRun(
        map: TmxMap,
        run: RenderPass.TileRun,
        lookup: TilesetLookup,
        zoom: Float,
        offsetX: Float,
        offsetY: Float,
        level: Int,
        scale: Float,
        startNanos: Long,
        renderedSoFar: Int,
        activeZoom: Boolean,
        minimap: Boolean,
    ): Int {
        val overview = level == MAX_LEVEL
        val span = if (overview) PAGE else CHUNK
        val columns = if (overview) pagesX else chunksX
        val rows = if (overview) pagesY else chunksY
        val revisions = if (overview) pageGenerations else generations
        val chunkWorldW = span * map.tileWidth
        val chunkWorldH = span * map.tileHeight
        val left = max(0, floor((-offsetX / zoom) / chunkWorldW).toInt())
        val top = max(0, floor((-offsetY / zoom) / chunkWorldH).toInt())
        val right = min(columns - 1, floor(((size.width - offsetX) / zoom) / chunkWorldW).toInt())
        val bottom = min(rows - 1, floor(((size.height - offsetY) / zoom) / chunkWorldH).toInt())
        if (left > right || top > bottom) return renderedSoFar

        var rendered = renderedSoFar
        val paint = if (overview) {
            if (min(map.tileWidth, map.tileHeight) * zoom < 2f) scaledPaint else tilePaint
        } else if (zoom >= scale) tilePaint else scaledPaint
        for (cy in top..bottom) for (cx in left..right) {
            val generation = revisions[cy * columns + cx]
            var chunk = getCached(cx, cy, level, run.runIndex)
            var cropPage = false
            if (chunk == null || chunk.generation != generation) {
                val budget = if (activeZoom || minimap) ACTIVE_ZOOM_BUDGET_NANOS else FRAME_BUDGET_NANOS
                val withinBudget = rendered == 0 ||
                    (rendered < MAX_CHUNKS_PER_FRAME && System.nanoTime() - startNanos < budget)
                if (withinBudget && (!activeZoom || overview)) {
                    rendered++
                    chunk = if (overview) renderOverviewPage(map, run, lookup, cx, cy, generation)
                        else renderChunk(map, run, lookup, cx, cy, level, scale, generation)
                } else {
                    if (minimap) miniPending = true else mainPending = true
                    if (!overview && chunk == null) {
                        chunk = findFallbackChunk(cx, cy, level, run.runIndex, generation)
                        if (chunk == null) {
                            // On phones the minimap is usually hidden, so zoom can reach an
                            // uncached region before any detailed chunks exist there.
                            val px = cx / PAGE_CHUNKS
                            val py = cy / PAGE_CHUNKS
                            val revision = pageGenerations[py * pagesX + px]
                            chunk = getCached(px, py, MAX_LEVEL, run.runIndex)
                            if (activeZoom && withinBudget && chunk?.generation != revision) {
                                rendered++
                                chunk = renderOverviewPage(map, run, lookup, px, py, revision)
                            }
                            cropPage = true
                        }
                    }
                }
            }
            if (chunk == null) continue
            val worldX = cx * chunkWorldW
            val worldY = cy * chunkWorldH
            val tilesW = min(span, map.width - cx * span)
            val tilesH = min(span, map.height - cy * span)
            val dstLeft = (offsetX + worldX * zoom).roundToInt()
            val dstTop = (offsetY + worldY * zoom).roundToInt()
            val dstRight = (offsetX + (worldX + tilesW * map.tileWidth) * zoom).roundToInt()
            val dstBottom = (offsetY + (worldY + tilesH * map.tileHeight) * zoom).roundToInt()
            drawContext.canvas.drawImageRect(
                chunk.bitmap,
                if (cropPage) IntOffset(cx * CHUNK % PAGE, cy * CHUNK % PAGE) else IntOffset.Zero,
                if (cropPage) IntSize(tilesW, tilesH) else IntSize(chunk.bitmap.width, chunk.bitmap.height),
                IntOffset(dstLeft, dstTop),
                IntSize(max(1, dstRight - dstLeft), max(1, dstBottom - dstTop)),
                paint,
            )
        }
        return rendered
    }

    private fun findFallbackChunk(cx: Int, cy: Int, targetLevel: Int, runIndex: Int, generation: Int): Chunk? {
        // Prefer nearest cached LOD (fresh generation first, then any cached level).
        var bestStale: Chunk? = null
        for (delta in 1 until MAX_LEVEL) {
            val finer = targetLevel - delta
            if (finer >= 0) {
                val c = getCached(cx, cy, finer, runIndex)
                if (c != null) {
                    if (c.generation == generation) return c
                    if (bestStale == null) bestStale = c
                }
            }
            val coarser = targetLevel + delta
            if (coarser < MAX_LEVEL) {
                val c = getCached(cx, cy, coarser, runIndex)
                if (c != null) {
                    if (c.generation == generation) return c
                    if (bestStale == null) bestStale = c
                }
            }
        }
        return bestStale
    }

    private fun renderChunk(
        map: TmxMap,
        run: RenderPass.TileRun,
        lookup: TilesetLookup,
        cx: Int,
        cy: Int,
        level: Int,
        scale: Float,
        generation: Int,
    ): Chunk {
        val tilesW = min(CHUNK, map.width - cx * CHUNK)
        val tilesH = min(CHUNK, map.height - cy * CHUNK)
        val width = max(1, ceil(tilesW * map.tileWidth * scale).toInt())
        val height = max(1, ceil(tilesH * map.tileHeight * scale).toInt())

        // Fast path 1: downsample in 1 blit if a fresh finer LOD chunk is already cached.
        if (level > 0) {
            for (finer in (level - 1) downTo 0) {
                val src = getCached(cx, cy, finer, run.runIndex)
                if (src != null && src.generation == generation) {
                    val bitmap = ImageBitmap(width, height)
                    val canvas = Canvas(bitmap)
                    canvas.drawImageRect(
                        src.bitmap,
                        IntOffset.Zero,
                        IntSize(src.bitmap.width, src.bitmap.height),
                        IntOffset.Zero,
                        IntSize(width, height),
                        scaledPaint,
                    )
                    return Chunk(bitmap, width * height, generation).also {
                        putCached(cx, cy, level, run.runIndex, it)
                    }
                }
            }
        }

        val bitmap = ImageBitmap(width, height)
        val canvas = Canvas(bitmap)
        val paint = Paint().apply { filterQuality = if (level == 0) FilterQuality.None else FilterQuality.Low }
        val tileW = map.tileWidth * scale
        val tileH = map.tileHeight * scale
        val baseX = cx * CHUNK
        val baseY = cy * CHUNK
        for (resolved in run.layers) {
            val layer = resolved.layer
            paint.alpha = resolved.opacity.coerceIn(0f, 1f)
            val data = layer.data
            val lw = layer.width
            val lh = layer.height
            for (ty in 0 until tilesH) {
                val y = baseY + ty
                if (y >= lh) break
                val rowOffset = y * lw
                for (tx in 0 until tilesW) {
                    val x = baseX + tx
                    if (x >= lw) break
                    val gid = data[rowOffset + x]
                    val raw = rawGid(gid)
                    if (raw == 0) continue
                    val ts = lookup.find(raw) ?: continue
                    val local = raw - ts.firstGid
                    if (ts.tileCount in 1..local) continue
                    val col = local % ts.cols
                    val row = local / ts.cols
                    val srcX = ts.margin + col * ts.stepX
                    val srcY = ts.margin + row * ts.stepY
                    val imgBmp = ts.image.bitmap
                    if (srcX + ts.tileWidth > imgBmp.width || srcY + ts.tileHeight > imgBmp.height) continue
                    val drawW = ts.tileWidth * scale
                    val drawH = ts.tileHeight * scale
                    val dx = tx * tileW
                    val dy = ty * tileH + tileH - drawH
                    drawTile(canvas, imgBmp, srcX, srcY, ts.tileWidth, ts.tileHeight, dx, dy, drawW, drawH, gid, paint)
                }
            }
        }
        return Chunk(bitmap, width * height, generation).also {
            putCached(cx, cy, level, run.runIndex, it)
        }
    }

    private fun renderOverviewPage(
        map: TmxMap,
        run: RenderPass.TileRun,
        lookup: TilesetLookup,
        cx: Int,
        cy: Int,
        generation: Int,
    ): Chunk {
        val baseX = cx * PAGE
        val baseY = cy * PAGE
        val tilesW = min(PAGE, map.width - baseX)
        val tilesH = min(PAGE, map.height - baseY)
        val bitmap = averageTexture(run.layers, lookup, baseX, baseY, tilesW, tilesH)
        return Chunk(bitmap, tilesW * tilesH, generation).also {
            putCached(cx, cy, MAX_LEVEL, run.runIndex, it)
        }
    }

    private fun averageTexture(
        layers: List<ResolvedTileLayer>,
        lookup: TilesetLookup,
        baseX: Int, baseY: Int, tilesW: Int, tilesH: Int,
    ): ImageBitmap {
        val tilePixels = IntArray(tilesW * tilesH)
        for (resolved in layers) {
            val layer = resolved.layer
            val opacity = resolved.opacity
            val data = layer.data
            val lw = layer.width
            val lh = layer.height
            for (ty in 0 until tilesH) {
                val y = baseY + ty
                if (y >= lh) break
                val srcRow = y * lw
                val dstRow = ty * tilesW
                for (tx in 0 until tilesW) {
                    val x = baseX + tx
                    if (x >= lw) break
                    val raw = rawGid(data[srcRow + x])
                    if (raw == 0) continue
                    val ts = lookup.find(raw) ?: continue
                    val local = raw - ts.firstGid
                    val color = ts.image.averageColors.getOrNull(local) ?: continue
                    if (color == 0) continue
                    tilePixels[dstRow + tx] = blendArgb(tilePixels[dstRow + tx], color, opacity)
                }
            }
        }
        return imageBitmapFromArgb(tilesW, tilesH, tilePixels)
    }

    private fun drawTile(
        canvas: Canvas,
        image: ImageBitmap,
        srcX: Int,
        srcY: Int,
        srcW: Int,
        srcH: Int,
        dx: Float,
        dy: Float,
        dw: Float,
        dh: Float,
        gid: Int,
        paint: Paint,
    ) {
        val flipH = gid and FLIP_H != 0
        val flipV = gid and FLIP_V != 0
        val flipD = gid and FLIP_D != 0
        val dstOffset = IntOffset(dx.roundToInt(), dy.roundToInt())
        val dstSize = IntSize(max(1, (dx + dw).roundToInt() - dstOffset.x), max(1, (dy + dh).roundToInt() - dstOffset.y))
        if (!flipH && !flipV && !flipD) {
            canvas.drawImageRect(image, IntOffset(srcX, srcY), IntSize(srcW, srcH), dstOffset, dstSize, paint)
            return
        }
        canvas.save()
        val centerX = dstOffset.x + dstSize.width / 2f
        val centerY = dstOffset.y + dstSize.height / 2f
        canvas.translate(centerX, centerY)
        if (flipD) {
            // Diagonal flip = transpose: rotate 90 degrees, then mirror horizontally.
            canvas.rotate(90f)
            canvas.scale(-1f, 1f)
        }
        canvas.scale(if (flipH) -1f else 1f, if (flipV) -1f else 1f)
        canvas.translate(-dstSize.width / 2f, -dstSize.height / 2f)
        canvas.drawImageRect(image, IntOffset(srcX, srcY), IntSize(srcW, srcH), IntOffset.Zero, dstSize, paint)
        canvas.restore()
    }

    private fun trim() {
        if (detailCachedPixels > MAX_DETAIL_PIXELS) {
            val iterator = detailCache.entries.iterator()
            while (detailCachedPixels > MAX_DETAIL_PIXELS * 3 / 4 && iterator.hasNext()) {
                detailCachedPixels -= iterator.next().value.pixels
                iterator.remove()
            }
        }
        if (coarseCachedPixels > MAX_COARSE_PIXELS) {
            val iterator = coarseCache.entries.iterator()
            while (coarseCachedPixels > MAX_COARSE_PIXELS * 3 / 4 && iterator.hasNext()) {
                coarseCachedPixels -= iterator.next().value.pixels
                iterator.remove()
            }
        }
    }

    private fun key(cx: Int, cy: Int, level: Int, runIndex: Int): Long =
        ((runIndex.toLong() and 0xFFL) shl 56) or
            ((cx.toLong() and 0xFFFFFL) shl 32) or
            ((cy.toLong() and 0xFFFFFL) shl 8) or
            (level.toLong() and 0xFFL)

    companion object {
        const val CHUNK = 16
        private const val PAGE_CHUNKS = 16
        private const val PAGE = CHUNK * PAGE_CHUNKS
        private const val MAX_LEVEL = 3
        private const val MAX_CHUNKS_PER_FRAME = 64
        private const val FRAME_BUDGET_NANOS = 6_000_000L
        private const val ACTIVE_ZOOM_BUDGET_NANOS = 2_000_000L
        private const val ZOOM_SETTLE_NANOS = 80_000_000L
        private const val MAX_DETAIL_PIXELS = 64_000_000L
        private const val MAX_COARSE_PIXELS = 32_000_000L
    }
}

private fun blendArgb(under: Int, over: Int, opacity: Float): Int {
    val srcA = ((over ushr 24) * opacity).toInt().coerceIn(0, 255)
    if (srcA == 0) return under
    if (srcA == 255) return over
    val dstA = under ushr 24
    if (dstA == 0) {
        return (srcA shl 24) or (over and 0x00FFFFFF)
    }
    val invSrcA = 255 - srcA
    val remaining = (dstA * invSrcA) / 255
    val outA = srcA + remaining
    val r = (((over shr 16) and 0xFF) * srcA + ((under shr 16) and 0xFF) * remaining) / outA
    val g = (((over shr 8) and 0xFF) * srcA + ((under shr 8) and 0xFF) * remaining) / outA
    val b = ((over and 0xFF) * srcA + (under and 0xFF) * remaining) / outA
    return (outA shl 24) or (r shl 16) or (g shl 8) or b
}

internal fun parseTmxColor(hex: String?): Color? {
    val raw = hex?.trim()?.removePrefix("#") ?: return null
    return when (raw.length) {
        6 -> raw.toLongOrNull(16)?.let { Color((0xFF000000L or it).toInt()) }
        8 -> raw.toLongOrNull(16)?.let { Color(it.toInt()) }
        else -> null
    }
}

internal fun Color.Companion.fromArgb(argb: Long): Color = Color(argb.toInt())

internal fun DrawScope.worldRect(state: EditorState, x: Double, y: Double, w: Double, h: Double): Pair<Offset, Size> =
    Offset((state.offsetX + x * state.zoom).toFloat(), (state.offsetY + y * state.zoom).toFloat()) to
        Size((w * state.zoom).toFloat(), (h * state.zoom).toFloat())
