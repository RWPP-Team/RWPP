/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import android.graphics.Paint
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import com.corrodinggames.rts.java.JavaCanvas
import kotlin.math.ceil

private data class MapFontKey(val original: Paint, val size: Float)
private val mapFontPaints = object : LinkedHashMap<MapFontKey, Paint>(32, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MapFontKey, Paint>?) = size > 128
}

actual fun drawScaledMapText(
    graphics: GraphicsEngine, text: String, x: Float, y: Float, paint: Paint, scale: Float, renderScale: Float,
) {
    if (!scale.isFinite() || scale <= 0f) return
    // Round upward to quarter-size steps: generate enough glyph pixels without creating
    // another Slick font atlas for every fractional camera zoom value.
    val rasterScale = (ceil(scale * 4f) / 4f).coerceAtLeast(0.25f)
    val size = paint.textSize * rasterScale
    val scaledPaint = mapFontPaints.getOrPut(MapFontKey(paint, size)) { Paint() }.apply {
        set(paint)
        textSize = size
        strokeWidth = paint.strokeWidth * rasterScale
        isAntiAlias = true
    }
    val slick = (graphics as? JavaCanvas)?.slickGraphics
    if (slick == null) {
        scaledPaint.textSize = paint.textSize * scale
        scaledPaint.strokeWidth = paint.strokeWidth * scale
        graphics.drawText(text, x, y, scaledPaint)
        return
    }

    // Rasterize at the enlarged size, then only downsample the fractional remainder.
    val pivotX = x * renderScale
    val pivotY = y * renderScale
    slick.pushTransform()
    try {
        slick.translate(pivotX, pivotY)
        slick.scale(scale / rasterScale, scale / rasterScale)
        slick.translate(-pivotX, -pivotY)
        graphics.drawText(text, x, y, scaledPaint)
    } finally {
        slick.popTransform()
    }
}
