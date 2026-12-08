/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.VertexMode

internal actual class AeroAtlasRenderer actual constructor(bitmap: ImageBitmap) {
    private val paint = Paint().apply {
        shader = Image.makeFromBitmap(bitmap.asSkiaBitmap()).use {
            it.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null)
        }
    }

    actual fun draw(
        scope: DrawScope,
        positions: FloatArray,
        texCoords: FloatArray,
        colors: IntArray,
        indices: ShortArray,
        quads: Int,
    ) {
        scope.drawContext.canvas.nativeCanvas.drawVertices(
            VertexMode.TRIANGLES, positions, colors, texCoords, indices, BlendMode.MODULATE, paint
        )
    }
}

