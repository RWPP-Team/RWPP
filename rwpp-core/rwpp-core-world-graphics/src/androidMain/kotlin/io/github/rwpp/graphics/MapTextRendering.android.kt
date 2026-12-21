/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.LruCache
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import com.corrodinggames.rts.gameFramework.render.GraphicsEngineAndroid
import kotlin.math.ceil

actual fun drawScaledMapText(
    graphics: GraphicsEngine, text: String, x: Float, y: Float, paint: Paint, scale: Float, renderScale: Float,
) {
    if (!scale.isFinite() || scale <= 0f) return
    if ((graphics as? GraphicsEngineAndroid)?.isRecordingOrGlCanvas == true) {
        MapTextBitmaps.draw(graphics, text, x, y, paint, scale, renderScale)
        return
    }
    graphics.save()
    try {
        graphics.scaleAroundPoint(scale, scale, x, y)
        graphics.drawText(text, x, y, paint)
    } finally {
        graphics.restore()
    }
}

/** GL text ignores canvas scaling. Cache glyphs at their destination pixel resolution. */
private object MapTextBitmaps {
    private const val CACHE_BYTES = 4 * 1024 * 1024
    private data class Key(
        val text: String, val original: Paint, val size: Float, val color: Int,
        val typeface: android.graphics.Typeface?, val flags: Int, val align: Paint.Align,
        val style: Paint.Style, val strokeWidth: Float, val scaleX: Float, val skewX: Float,
    )
    private class Label(val image: BitmapOrTexture, val source: Rect, val left: Float, val top: Float)

    // Draws and rectangle reuse belong to the native render thread that records the frame.
    private val labels = object : LruCache<Key, Label>(CACHE_BYTES) {
        override fun sizeOf(key: Key, value: Label): Int = value.source.width() * value.source.height() * 4
    }
    private val destination = RectF()
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun draw(graphics: GraphicsEngine, text: String, x: Float, y: Float, paint: Paint, scale: Float, renderScale: Float) {
        val density = renderScale.takeIf { it.isFinite() && it > 0f } ?: 1f
        val rasterScale = (ceil(scale * density * 2f) / 2f).coerceAtLeast(1f)
        val key = Key(text, paint, paint.textSize * rasterScale, paint.color, paint.typeface,
            paint.flags, paint.textAlign, paint.style, paint.strokeWidth, paint.textScaleX, paint.textSkewX)
        val label = labels.get(key) ?: rasterize(text, paint, rasterScale)?.also { labels.put(key, it) }
        if (label == null) {
            // Oversized labels can still draw without allocating a large texture.
            if (text.isNotBlank()) graphics.drawText(text, x, y, Paint(paint).apply { textSize *= scale })
            return
        }
        val drawScale = scale / rasterScale
        val left = x + label.left * drawScale
        val top = y + label.top * drawScale
        destination.set(left, top, left + label.source.width() * drawScale, top + label.source.height() * drawScale)
        graphics.drawImage(label.image, label.source, destination, imagePaint)
    }

    private fun rasterize(text: String, original: Paint, rasterScale: Float): Label? {
        val paint = Paint(original).apply {
            textAlign = Paint.Align.LEFT
            textSize *= rasterScale
            strokeWidth *= rasterScale
            isAntiAlias = true
            isSubpixelText = true
        }
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        if (bounds.isEmpty) return null
        bounds.inset(-2, -2)
        val width = bounds.width()
        val height = bounds.height()
        if (width > 2048 || height > 2048 || width.toLong() * height * 4 > CACHE_BYTES) return null
        val alignment = when (original.textAlign) {
            Paint.Align.CENTER -> paint.measureText(text) / 2f
            Paint.Align.RIGHT -> paint.measureText(text)
            else -> 0f
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawText(text, -bounds.left.toFloat(), -bounds.top.toFloat(), paint)
        val image = BitmapOrTexture().apply { setBitmap(bitmap) }
        return Label(image, Rect(0, 0, width, height), bounds.left - alignment, bounds.top.toFloat())
    }
}
