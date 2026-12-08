/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.camera

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.map.MapEdges
import io.github.rwpp.appKoin
import io.github.rwpp.graphics.clipNativeConnectedWorld
import kotlin.math.roundToInt

internal data class MapViewSpan(val start: Float, val length: Float, val screenOffset: Float)

internal fun wrapMapPosition(position: Float, extent: Float): Float {
    if (!position.isFinite() || !extent.isFinite() || extent <= 0f) return position
    val value = position % extent
    return if (value >= 0f) value else (value + extent).let { if (it < extent) it else 0f }
}

internal fun mapViewSpans(position: Float, length: Float, extent: Float, connected: Boolean): List<MapViewSpan> {
    if (!connected || !position.isFinite() || !extent.isFinite() || extent <= 0f || length <= 0f || !length.isFinite()) {
        return listOf(MapViewSpan(position, length, 0f))
    }
    var start = wrapMapPosition(position, extent)
    return buildList {
        var offset = 0f
        while (offset < length) {
            val part = minOf(length - offset, extent - start)
            add(MapViewSpan(start, part, offset))
            offset += part
            start = 0f
        }
    }
}

/**
 * A canonical native camera and the destination crop in logical viewport pixels.
 * The canvas is translated only after the destination clip is installed.
 */
internal data class ConnectedMapSlice(
    val cameraX: Float,
    val cameraY: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val terrainCopy: Int,
    val advancesTerrain: Boolean,
) {
    val width get() = right - left
    val height get() = bottom - top
}

internal fun connectedMapSlices(
    x: Float, y: Float, viewWidth: Float, viewHeight: Float, zoom: Float,
    mapWidth: Float, mapHeight: Float, edges: MapEdges,
): List<ConnectedMapSlice> {
    val xs = mapViewSpans(x, viewWidth, mapWidth, edges.horizontal)
    val ys = mapViewSpans(y, viewHeight, mapHeight, edges.vertical)
    return buildList(xs.size * ys.size) {
        var advanced = 0
        for ((i, sy) in ys.withIndex()) for ((j, sx) in xs.withIndex()) {
            val left = (sx.screenOffset * zoom).roundToInt().toFloat()
            val top = (sy.screenOffset * zoom).roundToInt().toFloat()
            val right = ((sx.screenOffset + sx.length) * zoom).roundToInt().toFloat()
            val bottom = ((sy.screenOffset + sy.length) * zoom).roundToInt().toFloat()
            if (left >= right || top >= bottom) continue
            val copy = (if (j == 0) 0 else 1) or (if (i == 0) 0 else 2)
            val bit = 1 shl copy
            add(
                ConnectedMapSlice(
                    sx.start, sy.start,
                    left, top, right, bottom, copy, advanced and bit == 0,
                ),
            )
            advanced = advanced or bit
        }
    }
}

internal fun roomMapEdges(engine: GameEngine): MapEdges {
    val network = engine.networkEngine
    if (!network.gameStarted || (!network.networked && !network.singlePlayerServer) ||
        engine.replayEngine.isPlayingReplay
    ) return MapEdges.Closed
    return appKoin.getOrNull<Game>()?.gameRoom?.rwppOptions?.value?.mapEdges ?: MapEdges.Closed
}

/** Edge options alone: the terrain reservation must not depend on the match having started yet. */
internal fun configuredMapEdges(): MapEdges =
    appKoin.getOrNull<Game>()?.gameRoom?.rwppOptions?.value?.mapEdges ?: MapEdges.Closed

internal fun clampConnectedMapCamera(engine: GameEngine, edges: MapEdges): Boolean {
    val map = engine.map ?: return false
    if (edges == MapEdges.Closed) return false
    val oldX = engine.cameraWorldX
    val oldY = engine.cameraWorldY
    val x = if (edges.horizontal) wrapMapPosition(oldX, map.pixelWidth)
        else overscrollCameraAxis(oldX, map.pixelWidth, engine.gameAreaWorldWidth, 0f)
    val y = if (edges.vertical) wrapMapPosition(oldY, map.pixelHeight)
        else overscrollCameraAxis(oldY, map.pixelHeight, engine.viewHeight, 0f)
    engine.cameraWasClamped = (!edges.horizontal && x != oldX) || (!edges.vertical && y != oldY)
    engine.setCamera(x, y)
    return true
}

/** The slice belongs to the current world draw, including nested native terrain and shader passes. */
internal object ConnectedMapDraw {
    var currentSlice: ConnectedMapSlice? = null
        private set
    var sliceIndex = 0
        private set
    private var sliceGraphics: GraphicsEngine? = null
    private var sliceTerrainDelta = 0f
    private val bounds = RectF()
    private val local = RectF()
    private val black = Paint().apply { color = 0xff000000.toInt() }

    fun draw(engine: GameEngine, edges: MapEdges, delta: Float, render: (Float) -> Unit) {
        val map = engine.map
        val zoom = engine.zoomScale
        ConnectedMapTerrain.prepare(map.takeUnless { edges == MapEdges.Closed })
        if (map == null || edges == MapEdges.Closed || !zoom.isFinite() || zoom <= 0f) {
            render(delta)
            return
        }
        val x = engine.cameraWorldX
        val y = engine.cameraWorldY
        val renderX = engine.cameraRenderX
        val renderY = engine.cameraRenderY
        val slices = connectedMapSlices(renderX, renderY, engine.viewWidth, engine.viewHeight, zoom,
            map.pixelWidth, map.pixelHeight, edges)
        if (slices.isEmpty() || slices.size == 1 && slices[0].cameraX == renderX && slices[0].cameraY == renderY) {
            render(delta)
            return
        }
        val graphics = engine.graphics
        try {
            sliceGraphics = graphics
            for ((index, planned) in slices.withIndex()) {
                currentSlice = planned
                sliceIndex = index
                sliceTerrainDelta = if (planned.advancesTerrain) delta else 0f
                bounds.set(planned.left, planned.top, planned.right, planned.bottom)
                local.set(0f, 0f, planned.width, planned.height)
                graphics.save()
                try {
                    clipNativeConnectedWorld(graphics, bounds)
                    graphics.translate(planned.left, planned.top)
                    engine.setCamera(
                        if (planned.cameraX == renderX) x else planned.cameraX,
                        if (planned.cameraY == renderY) y else planned.cameraY,
                    )
                    render(if (index == 0) delta else 0f)
                } finally {
                    graphics.restore()
                }
            }
        } finally {
            currentSlice = null
            sliceGraphics = null
            engine.setCamera(x, y)
        }
    }

    fun clip(graphics: GraphicsEngine, rect: Rect) {
        // These native viewport clips enclose the slice. JavaCanvas and CanvasDirectGL replace
        // the previous clip instead of intersecting it, so issuing them would undo the crop.
        if (graphics !== sliceGraphics) graphics.clipRect(rect)
    }

    fun terrainCopy(): Int = currentSlice?.terrainCopy ?: 0

    fun terrainDelta(nativeDelta: Float): Float = if (currentSlice == null) nativeDelta else sliceTerrainDelta

    fun clearSlice(engine: GameEngine): Boolean {
        if (currentSlice == null) return false
        engine.graphics.drawRect(local, black)
        return true
    }
}
