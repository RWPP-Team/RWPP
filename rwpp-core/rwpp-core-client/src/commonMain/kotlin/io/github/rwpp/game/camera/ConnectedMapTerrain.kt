/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.camera

import com.corrodinggames.rts.game.ScorchMark
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.map.MapLayerBuffer
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.game.map.MapEdges

/** Keep a rolling native terrain/fog cache for each of the other visible edges. */
internal object ConnectedMapTerrain {
    private var map: NativeMap? = null
    private var primary: MapLayerBuffer? = null
    private val additional = arrayOfNulls<MapLayerBuffer>(3)

    fun prepare(current: NativeMap?) {
        if (map === current) return
        for (i in additional.indices) {
            additional[i]?.let(::release)
            additional[i] = null
        }
        map = current
        primary = null
    }

    fun prepareForLoadedMap(engine: GameEngine) {
        val edges = configuredMapEdges()
        val current = engine.map?.takeIf { it.mapLoaded && edges != MapEdges.Closed }
        prepare(current)
        if (current == null) return
        primary = NativeMap.mapLayerBuffer
        // Reserve the native cache for the window before the map becomes interactive.
        // The lobby and gameplay can reserve different amounts of room for the sidebar.
        val width = engine.gameAreaWidth
        val height = engine.gameAreaHeight
        try {
            engine.gameAreaWidth = maxOf(width, engine.screenWidth)
            engine.gameAreaHeight = maxOf(height, engine.screenHeight)
            if (edges.horizontal) bufferFor(1).setupLayerBuffers()
            if (edges.vertical) bufferFor(2).setupLayerBuffers()
            if (edges.horizontal && edges.vertical) bufferFor(3).setupLayerBuffers()
        } finally {
            engine.gameAreaWidth = width
            engine.gameAreaHeight = height
        }
    }

    private fun bufferFor(copy: Int): MapLayerBuffer =
        additional[copy - 1] ?: MapLayerBuffer().also { additional[copy - 1] = it }

    fun draw(screenCopy: Int, original: MapLayerBuffer, delta: Float) {
        if (screenCopy == 0 || map == null) {
            original.updateAndDraw(delta)
            return
        }
        primary = original
        val buffer = bufferFor(screenCopy)
        // The native redraw routines resolve their target cells through this static field.
        NativeMap.mapLayerBuffer = buffer
        try {
            buffer.setupLayerBuffers()
            buffer.updateAndDraw(delta)
        } finally {
            NativeMap.mapLayerBuffer = original
        }
    }

    fun markTileDirty(source: Any, tileX: Int, tileY: Int, fade: Boolean) {
        if (source !== primary) return
        for (buffer in additional) buffer?.markTileDirty(tileX, tileY, fade)
    }

    fun invalidate(source: Any) {
        if (source !== primary) return
        for (buffer in additional) buffer?.invalidateAll()
    }

    fun redrawScorchMark(source: Any, mark: ScorchMark) {
        if (source !== primary) return
        for (buffer in additional) buffer?.redrawScorchMark(mark)
    }

    private fun release(buffer: MapLayerBuffer) {
        var x = 0
        while (buffer.getBuffer(x, 0) != null) {
            var y = 0
            while (true) {
                val cell = buffer.getBuffer(x, y++) ?: break
                cell.tileCanvas?.PENDING_noop_q()
                cell.fadeOutCanvas?.PENDING_noop_q()
                cell.tileBitmap?.takeUnless { it.isErrorImage }?.disposeBitmap()
                cell.fadeOutBitmap?.takeUnless { it.isErrorImage }?.disposeBitmap()
            }
            x++
        }
        buffer.stagingCanvas?.PENDING_noop_q()
        buffer.stagingImage?.takeUnless { it.isErrorImage }?.disposeBitmap()
    }
}
