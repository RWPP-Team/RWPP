/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.camera

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.corrodinggames.rts.gameFramework.GameEngine
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

internal data class ConnectedMapPeriods(val x: Float = 0f, val y: Float = 0f) {
    val active: Boolean get() = x > 0f || y > 0f

    fun canonical(point: Offset): Offset = Offset(wrapMapPosition(point.x, x), wrapMapPosition(point.y, y))

    fun contains(left: Float, top: Float, right: Float, bottom: Float, px: Float, py: Float): Boolean =
        containsAxis(left, right, px, x) && containsAxis(top, bottom, py, y)

    private fun containsAxis(start: Float, end: Float, point: Float, period: Float): Boolean {
        val relative = point - start
        val offset = if (period > 0f) wrapMapPosition(relative, period) else relative
        return offset >= 0f && offset < end - start
    }

    fun imageNear(point: Offset, center: Offset): Offset = if (!active) point else Offset(
        if (x > 0f) center.x + shortestMapDelta(point.x - center.x, x) else point.x,
        if (y > 0f) center.y + shortestMapDelta(point.y - center.y, y) else point.y,
    )

    /** Translate both endpoints together after choosing the shortest direction on each axis. */
    inline fun forEachSegment(from: Offset, to: Offset, view: Rect, draw: (Offset, Offset) -> Unit) {
        if (!from.x.isFinite() || !from.y.isFinite() || !to.x.isFinite() || !to.y.isFinite()) return
        if (!active) {
            draw(from, to)
            return
        }
        val target = Offset(from.x + shortestMapDelta(to.x - from.x, x), from.y + shortestMapDelta(to.y - from.y, y))
        val xs = visibleCopies(from.x, target.x, view.left, view.right, x)
        val ys = visibleCopies(from.y, target.y, view.top, view.bottom, y)
        for (iy in ys) for (ix in xs) {
            val shift = Offset(ix * x, iy * y)
            draw(from + shift, target + shift)
        }
    }

    companion object {
        val Closed = ConnectedMapPeriods()
    }
}

internal fun shortestMapDelta(delta: Float, period: Float): Float {
    if (period <= 0f || abs(delta) <= period / 2f) return delta
    val remainder = delta % period
    return when {
        remainder > period / 2f -> remainder - period
        remainder < -period / 2f -> remainder + period
        else -> remainder
    }
}

internal fun visibleCopies(first: Float, last: Float, low: Float, high: Float, period: Float): IntRange {
    if (period <= 0f) return 0..0
    val start = ceil((low - maxOf(first, last)) / period).toInt()
    val end = floor((high - minOf(first, last)) / period).toInt()
    return start..end
}

internal fun connectedMapPeriods(engine: GameEngine): ConnectedMapPeriods {
    val map = engine.map ?: return ConnectedMapPeriods.Closed
    val edges = roomMapEdges(engine)
    if (!edges.horizontal && !edges.vertical) return ConnectedMapPeriods.Closed
    return ConnectedMapPeriods(if (edges.horizontal) map.pixelWidth else 0f, if (edges.vertical) map.pixelHeight else 0f)
}
