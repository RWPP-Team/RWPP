/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.platform.imageBitmapFromArgb
import io.github.rwpp.mapeditor.tmx.FLIP_D
import io.github.rwpp.mapeditor.tmx.FLIP_H
import io.github.rwpp.mapeditor.tmx.FLIP_V
import io.github.rwpp.mapeditor.tmx.TmxMap
import io.github.rwpp.mapeditor.tmx.TmxTileLayer
import io.github.rwpp.mapeditor.tmx.rawGid
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws tile layers through a cache of composited chunks. Each chunk holds [CHUNK] x [CHUNK]
 * tiles of every visible layer, rendered at a level of detail chosen from the zoom so large
 * maps stay cheap when zoomed out. Edits invalidate only the touched chunks.
 */
class TileRenderer(private val state: EditorState) {
    private class Chunk(val bitmap: ImageBitmap, val pixels: Int, var generation: Int)

    private val cache = object : LinkedHashMap<Long, Chunk>(64, 0.75f, true) {}
    private var cachedPixels = 0L
    private var generations = IntArray(0)
    private var chunksX = 0
    private var chunksY = 0
    private var mapIdentity: TmxMap? = null
    private var mapWidth = 0
    private var mapHeight = 0

    /** Chunks still missing after the per-frame budget; the canvas schedules another frame. */
    var pending = false
        private set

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
        cache.clear()
        cachedPixels = 0
    }

    fun invalidateAll() {
        cache.clear()
        cachedPixels = 0
        mapIdentity = null
    }

    fun invalidateTiles(x0: Int, y0: Int, x1: Int, y1: Int) {
        ensureGrid()
        if (chunksX == 0) return
        val cx0 = max(0, min(x0, x1) / CHUNK)
        val cy0 = max(0, min(y0, y1) / CHUNK)
        val cx1 = min(chunksX - 1, max(x0, x1) / CHUNK)
        val cy1 = min(chunksY - 1, max(y0, y1) / CHUNK)
        for (cy in cy0..cy1) for (cx in cx0..cx1) generations[cy * chunksX + cx]++
    }

    private fun ensureGrid() {
        val map = state.map
        if (map !== mapIdentity || map == null || map.width != mapWidth || map.height != mapHeight) {
            cache.clear()
            cachedPixels = 0
            mapIdentity = map
            mapWidth = map?.width ?: 0
            mapHeight = map?.height ?: 0
            chunksX = if (map == null) 0 else (map.width + CHUNK - 1) / CHUNK
            chunksY = if (map == null) 0 else (map.height + CHUNK - 1) / CHUNK
            generations = IntArray(chunksX * chunksY)
        }
    }

    /** Level of detail: chunk pixels per world pixel is 1 / 2^lod. */
    private fun levelFor(zoom: Float): Int {
        if (zoom >= 1f) return 0
        val level = floor(-ln2(zoom)).toInt()
        return level.coerceIn(0, MAX_LEVEL)
    }

    fun DrawScope.drawTiles(zoom: Float, offsetX: Float, offsetY: Float) {
        ensureGrid()
        val map = state.map ?: return
        pending = false
        val level = levelFor(zoom)
        val scale = 1f / (1 shl level)
        val chunkWorldW = CHUNK * map.tileWidth
        val chunkWorldH = CHUNK * map.tileHeight
        val left = max(0, floor((-offsetX / zoom) / chunkWorldW).toInt())
        val top = max(0, floor((-offsetY / zoom) / chunkWorldH).toInt())
        val right = min(chunksX - 1, floor(((size.width - offsetX) / zoom) / chunkWorldW).toInt())
        val bottom = min(chunksY - 1, floor(((size.height - offsetY) / zoom) / chunkWorldH).toInt())
        if (left > right || top > bottom) return
        var budget = RENDER_BUDGET
        val paint = if (zoom >= scale) tilePaint else scaledPaint
        for (cy in top..bottom) for (cx in left..right) {
            val generation = generations[cy * chunksX + cx]
            val key = key(cx, cy, level)
            var chunk = cache[key]
            if (chunk == null || chunk.generation != generation) {
                if (budget <= 0) {
                    pending = true
                    // Show any stale or other-level copy instead of a hole while catching up.
                    chunk = chunk ?: (0..MAX_LEVEL).firstNotNullOfOrNull { cache[key(cx, cy, it)] }
                } else {
                    budget--
                    chunk = renderChunk(map, cx, cy, level, scale, generation)
                }
            }
            if (chunk == null) continue
            val worldX = cx * chunkWorldW
            val worldY = cy * chunkWorldH
            val tilesW = min(CHUNK, map.width - cx * CHUNK)
            val tilesH = min(CHUNK, map.height - cy * CHUNK)
            val dstLeft = (offsetX + worldX * zoom).roundToInt()
            val dstTop = (offsetY + worldY * zoom).roundToInt()
            val dstRight = (offsetX + (worldX + tilesW * map.tileWidth) * zoom).roundToInt()
            val dstBottom = (offsetY + (worldY + tilesH * map.tileHeight) * zoom).roundToInt()
            drawContext.canvas.drawImageRect(
                chunk.bitmap,
                IntOffset.Zero,
                IntSize(chunk.bitmap.width, chunk.bitmap.height),
                IntOffset(dstLeft, dstTop),
                IntSize(max(1, dstRight - dstLeft), max(1, dstBottom - dstTop)),
                paint,
            )
        }
        trim()
    }

    private fun renderChunk(map: TmxMap, cx: Int, cy: Int, level: Int, scale: Float, generation: Int): Chunk {
        val tilesW = min(CHUNK, map.width - cx * CHUNK)
        val tilesH = min(CHUNK, map.height - cy * CHUNK)
        val width = max(1, ceil(tilesW * map.tileWidth * scale).toInt())
        val height = max(1, ceil(tilesH * map.tileHeight * scale).toInt())
        val key = key(cx, cy, level)
        cache.remove(key)?.let { cachedPixels -= it.pixels }
        val bitmap = ImageBitmap(width, height)
        val canvas = Canvas(bitmap)
        val paint = Paint().apply { filterQuality = if (level == 0) FilterQuality.None else FilterQuality.Low }
        val tileW = map.tileWidth * scale
        val tileH = map.tileHeight * scale
        for (item in map.layers) {
            val layer = item as? TmxTileLayer ?: continue
            if (!layer.visible || layer.opacity <= 0f) continue
            paint.alpha = layer.opacity.coerceIn(0f, 1f)
            for (ty in 0 until tilesH) {
                val y = cy * CHUNK + ty
                if (y >= layer.height) break
                for (tx in 0 until tilesW) {
                    val x = cx * CHUNK + tx
                    if (x >= layer.width) break
                    val gid = layer.data[y * layer.width + x]
                    val raw = rawGid(gid)
                    if (raw == 0) continue
                    val tileset = map.tilesetFor(raw) ?: continue
                    val image = state.image(tileset) ?: continue
                    val local = raw - tileset.firstGid
                    if (tileset.tileCount in 1..local) continue
                    val source = tileset.sourceRect(local)
                    if (source[0] + source[2] > image.bitmap.width || source[1] + source[3] > image.bitmap.height) continue
                    // Oversized tiles (bridges, trees) anchor at the bottom-left of their cell like the game.
                    val drawW = tileset.tileWidth * scale
                    val drawH = tileset.tileHeight * scale
                    val dx = tx * tileW
                    val dy = ty * tileH + tileH - drawH
                    drawTile(canvas, image.bitmap, source, dx, dy, drawW, drawH, gid, paint)
                }
            }
        }
        val chunk = Chunk(bitmap, width * height, generation)
        cache[key] = chunk
        cachedPixels += chunk.pixels
        return chunk
    }

    private fun drawTile(canvas: Canvas, image: ImageBitmap, source: IntArray, dx: Float, dy: Float, dw: Float, dh: Float, gid: Int, paint: Paint) {
        val flipH = gid and FLIP_H != 0
        val flipV = gid and FLIP_V != 0
        val flipD = gid and FLIP_D != 0
        val dstOffset = IntOffset(dx.roundToInt(), dy.roundToInt())
        val dstSize = IntSize(max(1, (dx + dw).roundToInt() - dstOffset.x), max(1, (dy + dh).roundToInt() - dstOffset.y))
        if (!flipH && !flipV && !flipD) {
            canvas.drawImageRect(image, IntOffset(source[0], source[1]), IntSize(source[2], source[3]), dstOffset, dstSize, paint)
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
        canvas.drawImageRect(image, IntOffset(source[0], source[1]), IntSize(source[2], source[3]), IntOffset.Zero, dstSize, paint)
        canvas.restore()
    }

    private fun trim() {
        if (cachedPixels <= MAX_CACHED_PIXELS) return
        val iterator = cache.entries.iterator()
        while (cachedPixels > MAX_CACHED_PIXELS * 3 / 4 && iterator.hasNext()) {
            cachedPixels -= iterator.next().value.pixels
            iterator.remove()
        }
    }

    private fun key(cx: Int, cy: Int, level: Int): Long = (cx.toLong() shl 36) or (cy.toLong() shl 8) or level.toLong()

    companion object {
        const val CHUNK = 16
        private const val MAX_LEVEL = 5
        private const val RENDER_BUDGET = 40
        private const val MAX_CACHED_PIXELS = 24_000_000L
        private fun ln2(value: Float): Float = (kotlin.math.ln(value.toDouble()) / kotlin.math.ln(2.0)).toFloat()
    }
}

/** One pixel per tile overview used by the minimap. */
class MapOverview(private val state: EditorState) {
    private var builtRevision = -1
    private var builtStructure = -1
    var bitmap: ImageBitmap? = null
        private set

    fun update(): ImageBitmap? {
        val map = state.map ?: return null.also { bitmap = null }
        if (builtRevision == state.tileRevision && builtStructure == state.structureRevision && bitmap != null) return bitmap
        builtRevision = state.tileRevision
        builtStructure = state.structureRevision
        val pixels = IntArray(map.width * map.height) { 0xFF101418.toInt() }
        for (item in map.layers) {
            val layer = item as? TmxTileLayer ?: continue
            if (!layer.visible || layer.opacity <= 0f) continue
            var lastTileset: io.github.rwpp.mapeditor.tmx.TmxTileset? = null
            var colors: IntArray? = null
            for (index in 0 until min(pixels.size, layer.data.size)) {
                val raw = rawGid(layer.data[index])
                if (raw == 0) continue
                val tileset = if (lastTileset != null && raw >= lastTileset.firstGid && raw <= lastTileset.lastGid) lastTileset else map.tilesetFor(raw)
                if (tileset !== lastTileset) {
                    lastTileset = tileset
                    colors = tileset?.let { state.image(it)?.averageColors }
                }
                val color = colors?.getOrNull(raw - (tileset?.firstGid ?: 0)) ?: continue
                pixels[index] = blend(pixels[index], color, layer.opacity)
            }
        }
        return imageBitmapFromArgb(map.width, map.height, pixels).also { bitmap = it }
    }

    private fun blend(under: Int, over: Int, opacity: Float): Int {
        val alpha = ((over ushr 24) * opacity).toInt().coerceIn(0, 255)
        if (alpha == 0) return under
        val inverse = 255 - alpha
        val r = (((over shr 16) and 0xFF) * alpha + ((under shr 16) and 0xFF) * inverse) / 255
        val g = (((over shr 8) and 0xFF) * alpha + ((under shr 8) and 0xFF) * inverse) / 255
        val b = ((over and 0xFF) * alpha + (under and 0xFF) * inverse) / 255
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

internal fun Color.Companion.fromArgb(argb: Long): Color = Color(argb.toInt())

internal fun DrawScope.worldRect(state: EditorState, x: Double, y: Double, w: Double, h: Double): Pair<Offset, Size> =
    Offset((state.offsetX + x * state.zoom).toFloat(), (state.offsetY + y * state.zoom).toFloat()) to
        Size((w * state.zoom).toFloat(), (h * state.zoom).toFloat())
