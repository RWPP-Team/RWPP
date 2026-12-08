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
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.rwpp.graphics.WorldVisuals
import kotlin.math.roundToInt

private const val ATLAS_SCALE = 2f
private const val ATLAS_WIDTH = 1024
private const val ATLAS_PADDING = 4
private const val MIN_RADIUS = 8
private const val MAX_CACHED_RADIUS = 34

private data class BracketSprite(
    val region: AeroAtlasRegion, val anchorX: Int, val anchorY: Int,
)

private class BracketAtlas {
    private class Sheet {
        var x = 0
        var y = 0
        var rowHeight = 0

        fun add(side: Int, anchorX: Int, anchorY: Int): BracketSprite {
            if (x + side > ATLAS_WIDTH) {
                x = 0
                y += rowHeight
                rowHeight = 0
            }
            return BracketSprite(AeroAtlasRegion(x, y, side, side), anchorX, anchorY).also {
                x += side
                rowHeight = maxOf(side, rowHeight)
            }
        }
    }

    val boxes: Array<Array<BracketSprite>>
    val corners: Array<Array<BracketSprite>>
    val renderer: AeroAtlasRenderer

    init {
        val sheet = Sheet()
        boxes = Array(2) {
            Array((MAX_CACHED_RADIUS - MIN_RADIUS) * 2 + 1) { index ->
                val radius = index + MIN_RADIUS * 2
                val center = radius + ATLAS_PADDING
                sheet.add(center * 2, center, center)
            }
        }
        val arm = (12 * ATLAS_SCALE).toInt()
        corners = Array(2) {
            Array(4) { corner ->
                sheet.add(arm + ATLAS_PADDING * 2,
                    ATLAS_PADDING + if (corner and 1 == 0) 0 else arm,
                    ATLAS_PADDING + if (corner and 2 == 0) 0 else arm)
            }
        }
        val bitmap = ImageBitmap(ATLAS_WIDTH, sheet.y + sheet.rowHeight)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap),
            Size(bitmap.width.toFloat(), bitmap.height.toFloat())) {
            for (style in boxes.indices) {
                val width = (if (style == 0) 1.5f else 2f) * ATLAS_SCALE
                for ((index, sprite) in boxes[style].withIndex()) {
                    val radius = (index + MIN_RADIUS * 2).toFloat()
                    val armLength = (radius * 0.36f).coerceIn(4f * ATLAS_SCALE, arm.toFloat())
                    for (corner in 0..3) {
                        val x = if (corner and 1 == 0) -1f else 1f
                        val y = if (corner and 2 == 0) -1f else 1f
                        val point = Offset(sprite.region.left + sprite.anchorX + x * radius,
                            sprite.region.top + sprite.anchorY + y * radius)
                        drawCorner(point, x, y, armLength, width)
                    }
                }
                for ((corner, sprite) in corners[style].withIndex()) {
                    val x = if (corner and 1 == 0) -1f else 1f
                    val y = if (corner and 2 == 0) -1f else 1f
                    val point = Offset((sprite.region.left + sprite.anchorX).toFloat(), (sprite.region.top + sprite.anchorY).toFloat())
                    drawCorner(point, x, y, arm.toFloat(), width)
                }
            }
        }
        renderer = AeroAtlasRenderer(bitmap)
    }

    private fun DrawScope.drawCorner(point: Offset, x: Float, y: Float, arm: Float, width: Float) {
        drawLine(Color.White, point, point - Offset(x * arm, 0f), width)
        drawLine(Color.White, point, point - Offset(0f, y * arm), width)
    }
}

private val bracketAtlas by lazy { BracketAtlas() }

/** One textured mesh per chunk. Translation leaves the cached strokes and their colors intact. */
internal class AeroSelectionBracketBatch {
    private val atlas = bracketAtlas
    private val batch = AeroAtlasBatch()
    private val outline = AeroDenseSelectionOutline()
    private var previous: WorldVisuals? = null
    private var previousSize = Size.Zero
    private var previousDensity = 0f

    fun draw(scope: DrawScope, frame: WorldVisuals, sx: Float, sy: Float) = with(scope) {
        val before = previous
        if (before == null || before.denseSelection !== frame.denseSelection ||
            before.camera != frame.camera || before.zoom != frame.zoom || before.width != frame.width ||
            before.height != frame.height || before.mapPeriods != frame.mapPeriods || previousSize != size || previousDensity != density
        ) outline.project(this, frame, sx, sy)
        if (before == null || before.selectionMarks !== frame.selectionMarks || before.selected !== frame.selected ||
            before.denseSelection !== frame.denseSelection || before.hoveredSelectionIndex != frame.hoveredSelectionIndex ||
            before.camera != frame.camera || before.zoom != frame.zoom || before.width != frame.width ||
            before.height != frame.height || before.mapPeriods != frame.mapPeriods || previousSize != size || previousDensity != density
        ) {
            previous = frame
            previousSize = size
            previousDensity = density
            batch.clear()
            val radiusScale = frame.zoom * minOf(sx, sy)
            val viewCenter = frame.camera + Offset(frame.width / (2f * frame.zoom), frame.height / (2f * frame.zoom))
            fun add(center: Offset, radius: Float, color: Color, emphasized: Boolean) {
                val point = frame.mapPeriods.imageNear(center, viewCenter)
                val x = (point.x - frame.camera.x) * frame.zoom * sx
                val y = (point.y - frame.camera.y) * frame.zoom * sy
                val r = (radius * radiusScale).coerceAtLeast(MIN_RADIUS * density)
                if (!x.isFinite() || !y.isFinite() || !r.isFinite() || r > maxOf(size.width, size.height) * 4f ||
                    x + r + density < 0f || x - r - density > size.width ||
                    y + r + density < 0f || y - r - density > size.height
                ) return
                addMark(x, y, r, density, if (emphasized) 1 else 0, color.toArgb())
            }
            for ((index, mark) in frame.selectionMarks.withIndex()) {
                if (index != frame.hoveredSelectionIndex && !frame.denseSelection.contains(index)) {
                    add(mark.center, mark.radius, mark.color, mark.emphasized)
                }
            }
            for (unit in frame.selected) {
                if (unit.selected || unit.hovered || unit.glowHighlight) {
                    add(unit.center, unit.radius, unit.selectionColor, unit.glowHighlight)
                }
            }
            batch.finish()
        }
        outline.draw(this) { batch.draw(this, atlas.renderer) }
    }

    private fun addMark(x: Float, y: Float, r: Float, density: Float, style: Int, color: Int) {
        val relativeRadius = r / density
        if (relativeRadius <= MAX_CACHED_RADIUS) {
            val radiusPixels = (relativeRadius * ATLAS_SCALE).roundToInt().coerceAtLeast(MIN_RADIUS * 2)
            val sprite = atlas.boxes[style][radiusPixels - MIN_RADIUS * 2]
            append(sprite, x, y, r / radiusPixels, color)
        } else {
            for ((index, sprite) in atlas.corners[style].withIndex()) {
                append(sprite, if (index and 1 == 0) x - r else x + r,
                    if (index and 2 == 0) y - r else y + r, density / ATLAS_SCALE, color)
            }
        }
    }

    private fun append(sprite: BracketSprite, x: Float, y: Float, scale: Float, color: Int) {
        val region = sprite.region
        batch.add(region, x - sprite.anchorX * scale, y - sprite.anchorY * scale,
            region.width * scale, region.height * scale, color)
    }
}
