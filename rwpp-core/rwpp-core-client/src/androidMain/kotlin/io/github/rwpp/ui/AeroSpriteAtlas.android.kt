/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import android.graphics.BitmapShader
import android.graphics.Canvas.VertexMode
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader.TileMode
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas

internal actual class AeroAtlasRenderer actual constructor(bitmap: ImageBitmap) {
    private val image = bitmap.asAndroidBitmap()
    private val meshPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(image, TileMode.CLAMP, TileMode.CLAMP)
    }
    private val spritePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val source = Rect()
    private val destination = RectF()

    actual fun draw(
        scope: DrawScope,
        positions: FloatArray,
        texCoords: FloatArray,
        colors: IntArray,
        indices: ShortArray,
        quads: Int,
    ) {
        val canvas = scope.drawContext.canvas.nativeCanvas
        if (!canvas.isHardwareAccelerated || Build.VERSION.SDK_INT >= 29) {
            canvas.drawVertices(
                VertexMode.TRIANGLES, quads * 8, positions, 0, texCoords, 0, colors, 0, indices, 0, quads * 6,
                meshPaint,
            )
            return
        }

        // Android 8/9 hardware canvases cannot draw vertices. Draw the same cached regions.
        var tint: Int? = null
        for (quad in 0 until quads) {
            val index = quad * 8
            val color = colors[quad * 4]
            if (tint != color) {
                tint = color
                spritePaint.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            }
            source.set(texCoords[index].toInt(), texCoords[index + 1].toInt(),
                texCoords[index + 4].toInt(), texCoords[index + 5].toInt())
            destination.set(positions[index], positions[index + 1], positions[index + 4], positions[index + 5])
            canvas.drawBitmap(image, source, destination, spritePaint)
        }
    }
}

