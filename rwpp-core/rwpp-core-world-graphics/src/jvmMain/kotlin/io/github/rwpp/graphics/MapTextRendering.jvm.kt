/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import android.graphics.Paint
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import com.corrodinggames.rts.java.JavaCanvas

actual fun drawScaledMapText(
    graphics: GraphicsEngine, text: String, x: Float, y: Float, paint: Paint, scale: Float, renderScale: Float,
) {
    val slick = (graphics as? JavaCanvas)?.slickGraphics
    if (slick == null) {
        graphics.save()
        try {
            graphics.scaleAroundPoint(scale, scale, x, y)
            graphics.drawText(text, x, y, paint)
        } finally {
            graphics.restore()
        }
        return
    }

    // JavaCanvas transforms text coordinates only. Scale the glyphs in Slick while keeping
    // the original paint size so zooming reuses the same font atlas and cached glyphs.
    val pivotX = x * renderScale
    val pivotY = y * renderScale
    slick.pushTransform()
    try {
        slick.translate(pivotX, pivotY)
        slick.scale(scale, scale)
        slick.translate(-pivotX, -pivotY)
        graphics.drawText(text, x, y, paint)
    } finally {
        slick.popTransform()
    }
}
