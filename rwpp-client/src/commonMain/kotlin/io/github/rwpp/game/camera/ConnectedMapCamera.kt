package io.github.rwpp.game.camera

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.map.MapEdges
import io.github.rwpp.appKoin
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

internal fun roomMapEdges(engine: GameEngine): MapEdges {
    val network = engine.networkEngine
    if (!network.gameStarted || (!network.networked && !network.singlePlayerServer) ||
        engine.replayEngine.isPlayingReplay
    ) return MapEdges.Closed
    return appKoin.getOrNull<Game>()?.gameRoom?.rwppOptions?.value?.mapEdges ?: MapEdges.Closed
}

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
    private data class Slice(val bounds: RectF, val engine: GameEngine, val terrainCopy: Int, val terrainDelta: Float)
    private var slice: Slice? = null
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
        val xs = mapViewSpans(x, engine.gameAreaWidth / zoom, map.pixelWidth, edges.horizontal)
        val ys = mapViewSpans(y, engine.gameAreaHeight / zoom, map.pixelHeight, edges.vertical)
        if (xs.size == 1 && ys.size == 1 && xs[0].start == x && ys[0].start == y) {
            render(delta)
            return
        }
        try {
            for ((i, sy) in ys.withIndex()) for ((j, sx) in xs.withIndex()) {
                val bounds = RectF(
                    (sx.screenOffset * zoom).roundToInt().toFloat(),
                    (sy.screenOffset * zoom).roundToInt().toFloat(),
                    ((sx.screenOffset + sx.length) * zoom).roundToInt().toFloat(),
                    ((sy.screenOffset + sy.length) * zoom).roundToInt().toFloat(),
                )
                if (bounds.isEmpty) continue
                engine.setCamera(sx.start - sx.screenOffset, sy.start - sy.screenOffset)
                val terrainCopy = (if (j == 0) 0 else 1) or (if (i == 0) 0 else 2)
                // Terrain caches have independent fog fades. Advance each one once per frame.
                slice = Slice(bounds, engine, terrainCopy, if (i <= 1 && j <= 1) delta else 0f)
                render(if (i == 0 && j == 0) delta else 0f)
            }
        } finally {
            slice = null
            engine.setCamera(x, y)
        }
    }

    fun clip(graphics: GraphicsEngine, rect: Rect) {
        val pass = slice
        if (pass == null || pass.engine.graphics !== graphics) {
            graphics.clipRect(rect)
            return
        }
        val scale = if (rect === pass.engine.viewWorldRect) pass.engine.zoomScale else 1f
        val bounds = pass.bounds
        graphics.clipRect(RectF(
            maxOf(rect.left.toFloat(), bounds.left / scale),
            maxOf(rect.top.toFloat(), bounds.top / scale),
            minOf(rect.right.toFloat(), bounds.right / scale),
            minOf(rect.bottom.toFloat(), bounds.bottom / scale),
        ))
    }

    fun screenClip(): RectF? = slice?.bounds

    fun terrainCopy(): Int = slice?.terrainCopy ?: 0

    fun terrainDelta(nativeDelta: Float): Float = slice?.terrainDelta ?: nativeDelta

    fun clearSlice(engine: GameEngine): Boolean {
        val pass = slice ?: return false
        engine.graphics.drawRect(pass.bounds, black)
        return true
    }
}
