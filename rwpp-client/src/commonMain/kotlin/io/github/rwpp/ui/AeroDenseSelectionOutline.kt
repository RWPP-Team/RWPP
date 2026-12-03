/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

package io.github.rwpp.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import io.github.rwpp.graphics.WorldVisuals

/** Draw each bounded rectangle and keep all individual corners out of its interior. */
internal class AeroDenseSelectionOutline {
    private data class Box(val bounds: Rect, val color: Color, val stroke: Stroke)

    private val boxes = ArrayList<Box>()
    private val covered = Path()

    fun project(scope: DrawScope, frame: WorldVisuals, sx: Float, sy: Float) = with(scope) {
        boxes.clear()
        covered.reset()
        val viewport = Rect(Offset.Zero, size).inflate(2f * density)
        val scaleX = frame.zoom * sx
        val scaleY = frame.zoom * sy
        for (box in frame.denseSelection.boxes) {
            val area = box.bounds
            val bounds = Rect(
                (area.left - frame.camera.x) * scaleX, (area.top - frame.camera.y) * scaleY,
                (area.right - frame.camera.x) * scaleX, (area.bottom - frame.camera.y) * scaleY,
            )
            if (!viewport.overlaps(bounds)) continue
            val extent = minOf(bounds.width, bounds.height)
            if (extent <= 0f) continue
            val width = minOf((if (box.emphasized) 2f else 1.5f) * density, extent / 2f)
            covered.addRect(bounds)
            // The stroke stays inside its own outline, so neighboring boxes can share an edge.
            boxes += Box(bounds.deflate(width * 0.5f), box.color, Stroke(width))
        }
    }

    fun draw(scope: DrawScope, drawBrackets: DrawScope.() -> Unit) = with(scope) {
        if (boxes.isEmpty()) {
            drawBrackets()
            return
        }
        clipPath(covered, ClipOp.Difference, drawBrackets)
        for (box in boxes) drawRect(box.color, box.bounds.topLeft, box.bounds.size, style = box.stroke)
    }
}
