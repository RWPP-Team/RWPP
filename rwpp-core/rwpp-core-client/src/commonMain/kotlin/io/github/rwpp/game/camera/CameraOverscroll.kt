/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.camera

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.game.map.MapEdges
import io.github.rwpp.config.UNLIMITED_CAMERA_TILES
import io.github.rwpp.logic.GameVisualSettings
import io.github.rwpp.logic.hud.NativeHudVisibility

/** Root coordinates already include the HUD component scale and display density. */
internal object CameraConsole {
    @Volatile private var visibleFraction = 1f

    fun update(left: Float, right: Float, screen: Float) {
        val gap = screen - right
        // A floating panel on the left must not reserve the whole right side.
        visibleFraction = if (left > 0f && right > left && gap in 0f..minOf(left, right - left)) left / screen else 1f
    }

    fun clear() { visibleFraction = 1f }

    fun worldWidth(engine: GameEngine): Float {
        if (!NativeHudVisibility.hidden) return engine.gameAreaWorldWidth
        val zoom = engine.zoomScale
        if (!zoom.isFinite() || zoom <= 0f || engine.screenWidth <= 0f) return engine.gameAreaWorldWidth
        return engine.screenWidth * visibleFraction / zoom
    }
}

internal fun cameraMarginTiles(): Int {
    val settings = GameVisualSettings.get() ?: return 0
    return if (settings.allowCameraOverscroll) settings.cameraOverscrollTiles.coerceIn(0, UNLIMITED_CAMERA_TILES) else 0
}

internal fun cameraAxis(
    position: Float, mapExtent: Float, viewportExtent: Float, tileSize: Int, tiles: Int, connected: Boolean,
): Float {
    if (connected) return wrapMapPosition(if (position.isFinite()) position else 0f, mapExtent)
    if (tiles == UNLIMITED_CAMERA_TILES && position.isFinite()) return position
    return overscrollCameraAxis(position, mapExtent, viewportExtent, tiles * tileSize.toFloat())
}

/** Match native centering on small maps, while allowing a bounded margin on either side. */
internal fun overscrollCameraAxis(position: Float, mapExtent: Float, viewportExtent: Float, margin: Float): Float {
    val extent = (mapExtent - viewportExtent).coerceAtLeast(-viewportExtent)
    val minimum = if (extent < 0f) extent / 2f else 0f
    val maximum = if (extent < 0f) minimum else extent
    val distance = if (margin.isFinite()) margin.coerceAtLeast(0f) else 0f
    return (if (position.isFinite()) position else minimum).coerceIn(minimum - distance, maximum + distance)
}

internal fun clampOverscrollCamera(engine: GameEngine, edges: MapEdges): Boolean {
    val map = engine.map ?: return false
    val tiles = cameraMarginTiles()
    if (edges == MapEdges.Closed && tiles == 0 && !NativeHudVisibility.hidden) return false
    val oldX = engine.cameraWorldX
    val oldY = engine.cameraWorldY
    val x = cameraAxis(oldX, map.pixelWidth, CameraConsole.worldWidth(engine), map.tileWidth, tiles, edges.horizontal)
    val y = cameraAxis(oldY, map.pixelHeight, engine.viewHeight, map.tileHeight, tiles, edges.vertical)
    engine.cameraWasClamped = (!edges.horizontal && x != oldX) || (!edges.vertical && y != oldY)
    engine.setCamera(x, y)
    return true
}
