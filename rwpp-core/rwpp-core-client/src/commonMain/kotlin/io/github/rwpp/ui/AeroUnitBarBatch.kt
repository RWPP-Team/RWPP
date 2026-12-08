/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import io.github.rwpp.game.camera.ConnectedMapPeriods
import io.github.rwpp.graphics.SelectedVisual
import io.github.rwpp.graphics.nativeUnitHealthBarBounds

private val barTile = AeroAtlasRegion(0, 0, 2, 2)
private val barAtlas by lazy {
    val image = ImageBitmap(2, 2)
    Canvas(image).drawRect(0f, 0f, 2f, 2f, Paint().apply { color = Color.White })
    AeroAtlasRenderer(image)
}

/** Preserve per-unit row order while drawing the solid rows through one shared texture batch. */
internal class AeroUnitBarBatch {
    private val batch = AeroAtlasBatch()
    private var previous: List<SelectedVisual>? = null
    private var previousCamera = Offset.Zero
    private var previousScale = Offset.Zero
    private var previousSize = Size.Zero
    private var previousZoom = 0f
    private var previousPeriods = ConnectedMapPeriods.Closed

    fun draw(
        scope: DrawScope, units: List<SelectedVisual>, camera: Offset, zoom: Float, sx: Float, sy: Float,
        periods: ConnectedMapPeriods = ConnectedMapPeriods.Closed, viewCenter: Offset = camera,
    ) = with(scope) {
        if (units.isEmpty()) return
        val scale = Offset(sx, sy)
        if (previous !== units || previousCamera != camera || previousScale != scale ||
            previousSize != size || previousZoom != zoom || previousPeriods != periods
        ) {
            previous = units
            previousCamera = camera
            previousScale = scale
            previousSize = size
            previousZoom = zoom
            previousPeriods = periods
            batch.clear()
            for (unit in units) {
                val point = periods.imageNear(unit.center, viewCenter)
                val center = Offset((point.x - camera.x) * zoom * sx, (point.y - camera.y) * zoom * sy)
                addRows(unit, center, zoom, sx, sy, size)
            }
            batch.finish()
        }
        batch.draw(this, barAtlas)
    }

    private fun addRows(unit: SelectedVisual, center: Offset, zoom: Float, sx: Float, sy: Float, viewport: Size) {
        if (!unit.healthVisible && !unit.shieldVisible && unit.transportCapacity <= 0 &&
            unit.construction < 0f && unit.secondary < 0f
        ) return
        val bounds = nativeUnitHealthBarBounds(center, unit.barRadius, zoom, sx, sy, unit.barScaledDown, unit.barMini)
        if (!bounds.left.isFinite() || !bounds.top.isFinite() || !bounds.width.isFinite() ||
            !bounds.height.isFinite() || bounds.width <= 0f || bounds.height <= 0f
        ) return
        val rowScale = (if (!unit.barScaledDown && zoom < 1f) 1f else zoom) * sy
        // Wide transports extend ten world units beyond either edge of their health row.
        val transportMargin = if (unit.transportCapacity > 10) 10f * rowScale else 0f
        if (bounds.right + transportMargin < 0f || bounds.left - transportMargin > viewport.width ||
            bounds.top > viewport.height || bounds.bottom + 20f * rowScale < 0f
        ) return
        val width = bounds.width.coerceAtMost(viewport.width * 4f)
        val x = bounds.left
        var y = bounds.top
        if (unit.healthVisible) {
            val fillHeight = if (unit.barMini) bounds.height else 3f * rowScale
            add(x, y, width, bounds.height, 0xa6000000.toInt())
            val filled = width * unit.hp
            if (unit.trail > unit.hp) add(x + filled, y, width * (unit.trail - unit.hp), fillHeight, 0xffffc66b.toInt())
            add(x, y, filled, fillHeight, if (unit.hp < 0.25f) 0xffff6565.toInt() else unit.color.toArgb())
            y += 5f * rowScale
        }
        if (unit.transportCapacity > 0) {
            val gridWidth = width + transportMargin * 2f
            val cell = gridWidth / unit.transportCapacity
            val fill = (cell - 2f * rowScale).coerceAtLeast(1f)
            val height = 3f * rowScale
            val halfStroke = rowScale.coerceAtLeast(0.5f) / 2f
            for (slot in 0 until unit.transportCapacity) {
                val cellX = x - transportMargin + slot * cell
                if (slot < unit.transportUsed) add(cellX, y, fill, height, 0xf00000ff.toInt())
                // Non-overlapping pieces of the centered outline avoid blending the corners twice.
                val tint = 0x6e0000d2
                val stroke = halfStroke * 2f
                if (height <= stroke || fill <= stroke) {
                    add(cellX - halfStroke, y - halfStroke, fill + stroke, height + stroke, tint)
                } else {
                    add(cellX - halfStroke, y - halfStroke, fill + stroke, stroke, tint)
                    add(cellX - halfStroke, y + height - halfStroke, fill + stroke, stroke, tint)
                    add(cellX - halfStroke, y + halfStroke, stroke, height - stroke, tint)
                    add(cellX + fill - halfStroke, y + halfStroke, stroke, height - stroke, tint)
                }
            }
            y += 5f * rowScale
        }
        if (unit.shieldVisible && unit.shield < 1f) {
            add(x, y, width, 3f * rowScale, 0x80000000.toInt())
            add(x, y, width * unit.shield, 2f * rowScale, 0xff64ccff.toInt())
            y += 4f * rowScale
        }
        if (unit.construction >= 0f) {
            addProgress(x, y, width, rowScale, unit.construction, 0xff72d8f5.toInt())
            y += 4f * rowScale
        }
        if (unit.secondary >= 0f) {
            val tint = if (unit.secondaryRecharging) 0xff8b929b.toInt() else 0xffffcb74.toInt()
            addProgress(x, y, width, rowScale, unit.secondary, tint)
        }
    }

    private fun addProgress(x: Float, y: Float, width: Float, scale: Float, amount: Float, tint: Int) {
        add(x, y, width, 3f * scale, 0x99000000.toInt())
        add(x, y, width * amount.coerceIn(0f, 1f), 2f * scale, tint)
    }

    private fun add(x: Float, y: Float, width: Float, height: Float, tint: Int) {
        if (width > 0f && height > 0f) batch.add(barTile, x, y, width, height, tint)
    }
}
