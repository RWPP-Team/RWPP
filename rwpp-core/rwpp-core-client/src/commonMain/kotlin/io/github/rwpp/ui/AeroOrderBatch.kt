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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.sqrt

private const val MAX_GROUP = 16

/** Keep the glow, moving chevrons, destination and badge in the original per-order draw order. */
internal class AeroOrderBatch(private val text: TextMeasurer) {
    internal class Sheet(scope: DrawScope, text: TextMeasurer) {
        val image: ImageBitmap
        val renderer: AeroAtlasRenderer
        val lines: List<AeroAtlasRegion>
        val arrows: List<AeroAtlasRegion>
        val labels: List<AeroAtlasRegion>
        val labelOffsets: FloatArray
        val diamond: AeroAtlasRegion

        init {
            val layouts = (1..MAX_GROUP).map {
                text.measure("×$it", TextStyle(fontSize = 11.sp), maxLines = 1)
            }
            val d = scope.density
            val side = ceil(24f * d).toInt() + 6
            val row = maxOf(side, layouts.maxOf { it.size.height } + ceil(2 * d).toInt() + 4)
            labelOffsets = FloatArray(layouts.size) { (row - layouts[it].size.height) * .5f }
            lines = layouts.indices.map { AeroAtlasRegion(2, it * row, 4, row) }
            arrows = layouts.indices.map { AeroAtlasRegion(8, it * row, side, side) }
            diamond = AeroAtlasRegion(8 + side, 0, side, side)
            labels = layouts.mapIndexed { i, layout ->
                AeroAtlasRegion(8 + 2 * side, i * row, layout.size.width + ceil(6 * d).toInt() + 4, row)
            }
            image = ImageBitmap(labels.maxOf { it.left + it.width }, row * MAX_GROUP)
            CanvasDrawScope().draw(scope, scope.layoutDirection, Canvas(image),
                Size(image.width.toFloat(), image.height.toFloat())) {
                val stroke = Stroke(1.5.dp.toPx())
                val marker = 6.dp.toPx()
                val cx = diamond.left + side * .5f
                val cy = side * .5f
                drawPath(Path().apply {
                    moveTo(cx, cy - marker)
                    lineTo(cx + marker, cy)
                    lineTo(cx, cy + marker)
                    lineTo(cx - marker, cy)
                    close()
                }, Color.White, style = stroke)
                for (i in layouts.indices) {
                    val width = (1.5f + sqrt(i + 1f)) * d
                    val y = lines[i].top + row * .5f
                    drawLine(Color.White.copy(alpha = .12f), Offset(0f, y), Offset(8f, y), width * 3)
                    drawLine(Color.White.copy(alpha = .35f), Offset(0f, y), Offset(8f, y), d)
                    val arrow = maxOf(5f * d, width * 1.5f)
                    val tip = Offset(arrows[i].left + side * .5f, arrows[i].top + side * .5f)
                    drawPath(Path().apply {
                        moveTo(tip.x - arrow, tip.y + arrow * .65f)
                        lineTo(tip.x, tip.y)
                        lineTo(tip.x - arrow, tip.y - arrow * .65f)
                    }, Color.White.copy(alpha = .85f), style = stroke)
                    val layout = layouts[i]
                    val origin = Offset(labels[i].left + 2f, y - layout.size.height * .5f - d)
                    drawRect(Color.Black.copy(alpha = .65f), origin,
                        Size(layout.size.width + 6f * d, layout.size.height + 2f * d))
                    drawText(layout, color = Color.White, topLeft = origin + Offset(3f * d, d))
                }
            }
            renderer = AeroAtlasRenderer(image)
        }
    }

    private val batch = AeroAtlasBatch()
    var sheet: Sheet? = null
        private set
    private var pending = false

    fun add(
        scope: DrawScope, from: Offset, delta: Offset, direction: Offset, normal: Offset,
        to: Offset, markerVisible: Boolean, count: Int, color: Color, width: Float, steps: Int, phase: Float,
    ): Boolean {
        if (count !in 1..MAX_GROUP) return false
        val atlas = sheet ?: Sheet(scope, text).also { sheet = it }
        val i = count - 1
        val tint = color.toArgb()
        val line = atlas.lines[i]
        val across = normal * line.height.toFloat()
        batch.addOriented(line, from - across * .5f, delta, across, tint)
        if (steps > 0) {
            val arrow = atlas.arrows[i]
            val horizontal = direction * arrow.width.toFloat()
            val vertical = normal * arrow.height.toFloat()
            val origin = from - (horizontal + vertical) * .5f
            repeat(steps) {
                batch.addOriented(arrow, origin + delta * ((it + phase) / steps), horizontal, vertical, tint)
            }
        }
        if (markerVisible) {
            val marker = atlas.diamond
            batch.add(marker, to.x - marker.width * .5f, to.y - marker.height * .5f,
                marker.width.toFloat(), marker.height.toFloat(), tint)
        }
        if (count > 1) {
            val label = atlas.labels[i]
            val position = from + delta * .5f + normal * (width * 2f)
            batch.add(label, position.x - 3f * scope.density - 2f,
                position.y - atlas.labelOffsets[i],
                label.width.toFloat(), label.height.toFloat(), tint)
        }
        pending = true
        return true
    }

    fun flush(scope: DrawScope) {
        if (!pending) return
        batch.finish()
        batch.draw(scope, checkNotNull(sheet).renderer)
        batch.clear()
        pending = false
    }
}
