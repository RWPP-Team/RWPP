/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.graphics.AeroUnitGroupVisual
import io.github.rwpp.graphics.aeroUnitGroupColors
import kotlin.math.ceil

private val groupNumberStyle = TextStyle(
    fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 11.sp,
)
private const val LABEL_PADDING = 2

internal class AeroUnitGroupNumbers(private val text: TextMeasurer) {
    private class NumberAtlas(scope: DrawScope, text: TextMeasurer) {
        val regions: List<AeroAtlasRegion>
        val renderer: AeroAtlasRenderer
        val rowHeight: Int

        init {
            val layouts = aeroUnitGroupColors.indices.map {
                text.measure((it + 1).toString(), style = groupNumberStyle, maxLines = 1)
            }
            var nextX = 0
            regions = with(scope) {
                layouts.map { layout ->
                    val width = ceil(maxOf(19.dp.toPx(), layout.size.width + 8.dp.toPx())).toInt()
                    val height = ceil(layout.size.height + 2.dp.toPx()).toInt()
                    AeroAtlasRegion(nextX, 0, width + LABEL_PADDING * 2, height + LABEL_PADDING * 2).also {
                        nextX += it.width
                    }
                }
            }
            rowHeight = regions.maxOf { it.height }
            val image = ImageBitmap(nextX, rowHeight)
            CanvasDrawScope().draw(scope, scope.layoutDirection, Canvas(image),
                Size(image.width.toFloat(), image.height.toFloat())) {
                for ((index, region) in regions.withIndex()) {
                    val origin = Offset((region.left + LABEL_PADDING).toFloat(), LABEL_PADDING.toFloat())
                    val chip = Size((region.width - LABEL_PADDING * 2).toFloat(),
                        (region.height - LABEL_PADDING * 2).toFloat())
                    val layout = layouts[index]
                    drawRoundRect(Color(0xe6141a25), origin, chip, CornerRadius(3.dp.toPx()))
                    drawText(layout, color = aeroUnitGroupColors[index], topLeft = origin +
                        Offset((chip.width - layout.size.width) / 2f, (chip.height - layout.size.height) / 2f))
                }
            }
            renderer = AeroAtlasRenderer(image)
        }
    }

    private data class Label(val number: Int, val bounds: Rect)
    private val rows = HashMap<Int, MutableList<Label>>()
    private val batch = AeroAtlasBatch()
    private var atlas: NumberAtlas? = null
    private var previous: List<AeroUnitGroupVisual>? = null
    private var previousCamera = Offset.Zero
    private var previousScale = Offset.Zero
    private var previousViewport = Size.Zero

    fun draw(scope: DrawScope, groups: List<AeroUnitGroupVisual>, camera: Offset, scale: Offset) = with(scope) {
        if (groups.isEmpty() || size.width <= 0f || size.height <= 0f) return
        val cached = atlas ?: NumberAtlas(this, text).also { atlas = it }
        if (previous !== groups || previousCamera != camera || previousScale != scale || previousViewport != size) {
            previous = groups
            previousCamera = camera
            previousScale = scale
            previousViewport = size
            layout(groups, camera, scale, cached)
        }
        batch.draw(this, cached.renderer)
    }

    private fun DrawScope.layout(groups: List<AeroUnitGroupVisual>, camera: Offset, scale: Offset, atlas: NumberAtlas) {
        rows.clear()
        batch.clear()
        val viewport = Rect(Offset.Zero, size)
        val spacing = 8.dp.toPx()
        for ((number, bounds, _) in groups) {
            val left = (bounds.left - camera.x) * scale.x
            val top = (bounds.top - camera.y) * scale.y
            val right = (bounds.right - camera.x) * scale.x
            val bottom = (bounds.bottom - camera.y) * scale.y
            if (!viewport.overlaps(Rect(left, top, right, bottom))) continue
            val region = atlas.regions[number - 1]
            val labelSize = Size((region.width - LABEL_PADDING * 2).toFloat(),
                (region.height - LABEL_PADDING * 2).toFloat())
            val maxTop = (size.height - labelSize.height).coerceAtLeast(0f)
            val preferred = Offset(
                ((left + right - labelSize.width) * 0.5f).coerceIn(0f, (size.width - labelSize.width).coerceAtLeast(0f)),
                (top - labelSize.height - 3.dp.toPx()).coerceIn(0f, maxTop),
            )
            var label = Rect(preferred, labelSize)
            if (overlaps(label.inflate(spacing), atlas.rowHeight, number)) continue
            val step = labelSize.height + 3.dp.toPx()
            for (lane in 0 until aeroUnitGroupColors.size * 2) {
                if (!overlaps(label, atlas.rowHeight)) break
                val shift = (lane / 2 + 1) * step * if (lane % 2 == 0) -1f else 1f
                label = Rect(Offset(preferred.x, (preferred.y + shift).coerceIn(0f, maxTop)), labelSize)
            }
            if (overlaps(label, atlas.rowHeight)) continue
            rows.getOrPut((label.top / atlas.rowHeight).toInt()) { ArrayList() }.add(Label(number, label))
            batch.add(region, label.left - LABEL_PADDING, label.top - LABEL_PADDING,
                region.width.toFloat(), region.height.toFloat(), -1)
        }
        batch.finish()
    }

    private fun overlaps(bounds: Rect, rowHeight: Int, number: Int? = null): Boolean {
        val first = (bounds.top / rowHeight).toInt() - 1
        val last = (bounds.bottom / rowHeight).toInt()
        for (row in first..last) {
            val labels = rows[row] ?: continue
            if (labels.any { (number == null || it.number == number) && it.bounds.overlaps(bounds) }) return true
        }
        return false
    }
}
