/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.map

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.CommonUtils
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.GameObject
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
import kotlin.math.abs
import kotlin.math.floor

data class MapEdgeLeg(val x: Float, val y: Float, val exitX: Float, val exitY: Float)

/** Apply one scheduled crossing after the moving unit finishes its simulation step. */
object NativeMapEdges {
    @Volatile var edges = MapEdges.Closed
    private val crossings = LinkedHashSet<Long>()
    private val exitLeg = ThreadLocal<MapEdgeLeg>()

    fun drainCrossings(): Set<Long> = if (crossings.isEmpty()) emptySet() else crossings.toSet().also { crossings.clear() }

    fun update(obj: GameObject, delta: Float) {
        val axes = edges
        if (axes == MapEdges.Closed) {
            obj.update(delta)
            return
        }
        when (obj) {
            is OrderableUnit -> {
                val previous = exitLeg.get()
                exitLeg.set(null)
                try {
                    obj.update(delta)
                    val leg = exitLeg.get()
                    if (leg != null && !obj.dead && !obj.removed && obj.isBuiltAndNotTransported) cross(obj, leg)
                } finally {
                    exitLeg.set(previous)
                }
            }
            is Projectile -> {
                obj.update(delta)
                val map = GameEngine.getInstance()?.map ?: return
                if (axes.horizontal) obj.x = canonical(obj.x, map.pixelWidth)
                if (axes.vertical) obj.y = canonical(obj.y, map.pixelHeight)
            }
            else -> obj.update(delta)
        }
    }

    @Suppress("CAST_NEVER_SUCCEEDS") // The loader adds the path accessors to the native class.
    fun steerTowardSeam(unit: OrderableUnit) {
        val current = edges
        if (current == MapEdges.Closed || unit.moveSpeed <= 0f || !unit.canReceiveOrders()) return
        val aoi = ProtectedSessionBridge.current
        if (!aoi.isOrderableUnitMoveActive(unit)) return
        val engine = GameEngine.getInstance() ?: return
        val map = engine.map ?: return
        val leg = route(current, unit.x, unit.y, aoi.orderableUnitMoveX(unit), aoi.orderableUnitMoveY(unit),
            map.mapWidthInTiles, map.mapHeightInTiles, map.tileWidth, map.tileHeight) { x, y ->
            !engine.pathEngine.isBlockedIgnoreUnits(unit.movementType, x, y)
        } ?: return
        aoi.setOrderableUnitMoveTarget(unit, leg.x, leg.y, 0, unit.isAirMovementType)
        if (unit.queueLeader != null) unit.setQueueLeader(null)
        exitLeg.set(leg)
    }

    /** The shared field has already checked both cells. Keep the real order target intact. */
    fun scheduleCrossing(x: Float, y: Float, exitX: Float, exitY: Float) {
        exitLeg.set(MapEdgeLeg(x, y, exitX, exitY))
    }

    private fun cross(unit: OrderableUnit, leg: MapEdgeLeg) {
        val engine = GameEngine.getInstance()
        val map = engine.map ?: return
        val inset = minOf(map.tileWidth, map.tileHeight) * 0.48f
        if (abs(unit.x - leg.x) <= inset && abs(unit.y - leg.y) <= inset) {
            unit.setPositionDirect(leg.exitX, leg.exitY)
            unit.clearPathAndCollisionState()
            engine.unitGeoIndex.updateUnitBucket(unit)
            if (ProtectedSessionBridge.current.nativeHost) crossings.add(unit.id)
        }
    }

    fun canonical(value: Float, extent: Float): Float {
        if (!value.isFinite() || extent <= 0f) return value
        if (value >= 0f && value < extent) return value
        val rest = value % extent
        return if (rest >= 0f) rest else (rest + extent).let { if (it < extent) it else 0f }
    }

    fun offset(delta: Float, extent: Float): Float {
        if (abs(delta) <= extent / 2f || extent <= 0f || !delta.isFinite()) return delta
        val shortest = delta % extent
        return when {
            shortest > extent / 2f -> shortest - extent
            shortest < -extent / 2f -> shortest + extent
            else -> shortest
        }
    }

    fun distanceSquared(x: Float, y: Float, toX: Float, toY: Float): Float {
        val axes = edges
        if (axes == MapEdges.Closed) return CommonUtils.distanceSquared(x, y, toX, toY)
        val map = GameEngine.getInstance()?.map ?: return CommonUtils.distanceSquared(x, y, toX, toY)
        val dx = if (axes.horizontal) offset(toX - x, map.pixelWidth) else toX - x
        val dy = if (axes.vertical) offset(toY - y, map.pixelHeight) else toY - y
        return dx * dx + dy * dy
    }

    fun angle(x: Float, y: Float, toX: Float, toY: Float): Float {
        val axes = edges
        if (axes == MapEdges.Closed) return CommonUtils.angleBetweenPoints(x, y, toX, toY)
        val map = GameEngine.getInstance()?.map ?: return CommonUtils.angleBetweenPoints(x, y, toX, toY)
        val wrappedX = if (axes.horizontal) x + offset(toX - x, map.pixelWidth) else toX
        val wrappedY = if (axes.vertical) y + offset(toY - y, map.pixelHeight) else toY
        return CommonUtils.angleBetweenPoints(x, y, wrappedX, wrappedY)
    }

    fun route(
        axes: MapEdges, x: Float, y: Float, targetX: Float, targetY: Float,
        columns: Int, rows: Int, tileWidth: Int, tileHeight: Int, passable: (Int, Int) -> Boolean,
    ): MapEdgeLeg? {
        if (columns < 2 || rows < 2) return null
        val width = columns.toFloat() * tileWidth
        val height = rows.toFloat() * tileHeight
        if (!(x >= 0f && x < width && y >= 0f && y < height &&
                targetX >= 0f && targetX < width && targetY >= 0f && targetY < height)) return null
        val dx = targetX - x
        val dy = targetY - y
        val wrapX = axes.horizontal && abs(dx) > width / 2
        val wrapY = axes.vertical && abs(dy) > height / 2
        if (!wrapX && !wrapY) return null
        val stepX = if (wrapX) dx - if (dx > 0f) width else -width else dx
        val stepY = if (wrapY) dy - if (dy > 0f) height else -height else dy
        val tx = if (!wrapX) Float.POSITIVE_INFINITY else (if (stepX < 0f) -x else width - x) / stepX
        val ty = if (!wrapY) Float.POSITIVE_INFINITY else (if (stepY < 0f) -y else height - y) / stepY
        val horizontal = tx <= ty
        val along = if (horizontal) y + stepY * tx else x + stepX * ty
        val size = if (horizontal) tileHeight else tileWidth
        val count = if (horizontal) rows else columns
        val desired = floor(along / size).toInt().coerceIn(0, count - 1)
        val across = if (horizontal) columns else rows
        val entry = if ((if (horizontal) stepX else stepY) < 0f) 0 else across - 1
        val exit = across - 1 - entry
        for (offset in intArrayOf(0, -1, 1, -2, 2)) {
            val index = desired + offset
            if (index !in 0 until count) continue
            val entryX = if (horizontal) entry else index
            val entryY = if (horizontal) index else entry
            val exitX = if (horizontal) exit else index
            val exitY = if (horizontal) index else exit
            if (passable(entryX, entryY) && passable(exitX, exitY)) {
                return MapEdgeLeg((entryX + 0.5f) * tileWidth, (entryY + 0.5f) * tileHeight,
                    (exitX + 0.5f) * tileWidth, (exitY + 0.5f) * tileHeight)
            }
        }
        return null
    }
}
