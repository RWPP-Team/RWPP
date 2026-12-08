/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.map

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.gameFramework.GameEngine

/** Selects the endpoint images of a beam for the current native render pass. */
internal object ConnectedMapProjectileView {
    private class Beam(val sourceX: Float, val sourceY: Float, val dx: Float, val dy: Float,
                       val width: Float, val height: Float)

    private val current = ThreadLocal<Beam>()

    fun begin(projectile: Projectile) {
        val edges = NativeMapEdges.edges
        if (edges == MapEdges.Closed ||
            !(projectile.drawLineToTarget || projectile.beamWeapon || projectile.metadata?.hasBeamImage == true)
        ) return
        val engine = GameEngine.getInstance() ?: return
        val map = engine.map ?: return
        val width = if (edges.horizontal) map.pixelWidth else 0f
        val height = if (edges.vertical) map.pixelHeight else 0f
        current.set(Beam(projectile.x, projectile.y,
            viewOffset(projectile.x, engine.cameraRenderX, engine.gameAreaWorldWidth, width),
            viewOffset(projectile.y, engine.cameraRenderY, engine.viewHeight, height), width, height))
    }

    private fun viewOffset(source: Float, camera: Float, viewport: Float, extent: Float): Float {
        if (extent <= 0f) return 0f
        val center = (maxOf(0f, camera) + minOf(extent, camera + viewport)) / 2f
        return center + NativeMapEdges.offset(source - center, extent) - source
    }

    fun end() { if (current.get() != null) current.remove() }

    fun sourceX(screenX: Float): Float = screenX + (current.get()?.dx ?: 0f)
    fun sourceY(screenY: Float): Float = screenY + (current.get()?.dy ?: 0f)
    fun targetX(worldX: Float): Float = current.get()?.let {
        it.sourceX + it.dx + NativeMapEdges.offset(worldX - it.sourceX, it.width)
    } ?: worldX
    fun targetY(worldY: Float): Float = current.get()?.let {
        it.sourceY + it.dy + NativeMapEdges.offset(worldY - it.sourceY, it.height)
    } ?: worldY
}
