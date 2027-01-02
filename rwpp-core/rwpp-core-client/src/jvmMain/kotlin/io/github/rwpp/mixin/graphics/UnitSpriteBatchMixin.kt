/*
 * Copyright 2023-2026 RWPP contributors
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */
@file:Suppress("UNUSED_PARAMETER", "unused")
package io.github.rwpp.mixin.graphics

import android.graphics.Paint
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import io.github.rwpp.graphics.UnitSpriteBatch
import kim.der.relaycn.asm.api.annotation.*
import org.newdawn.slick.Color
import org.newdawn.slick.Image

internal interface SpriteCanvasAccess {
    fun rwppSprite(image: Image, x: Float, y: Float, w: Float, h: Float,
                   l: Float, t: Float, r: Float, b: Float, color: Color?, angle: Float)
}

@AsmMixin("com/corrodinggames/rts/java/JavaCanvas")
@AddInterface("io/github/rwpp/mixin/graphics/SpriteCanvasAccess")
abstract class SpriteCanvasAccessMixin {
    @Invoker("a")
    abstract fun rwppSprite(image: Image, x: Float, y: Float, w: Float, h: Float,
                            l: Float, t: Float, r: Float, b: Float, color: Color?, angle: Float)
}

/** Redirect only the two final submissions. Keep native visibility, atlas and appearance overrides. */
@AsmMixin("com/corrodinggames/rts/java/JavaCanvas")
object UnitSpriteBatchMixin {
    private const val DRAW = "a(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;FFFFFFFFLandroid/graphics/Paint;)V"

    @Redirect(
        method = DRAW,
        target = "com.corrodinggames.rts.java.JavaCanvas.applyBitmapPaint(Landroid/graphics/Paint;Lcom/corrodinggames/rts/java/JavaBitmap;Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;)V",
        require = 1
    )
    fun paint(self: Any, paint: Paint?, bitmap: Any, texture: BitmapOrTexture?) {
        if (UnitSpriteBatch.active) UnitSpriteBatch.prepare(self, paint, bitmap, texture)
        (self as com.corrodinggames.rts.java.JavaCanvas).applyBitmapPaint(
            paint, bitmap as com.corrodinggames.rts.java.JavaBitmap, texture
        )
    }

    @Redirect(
        method = DRAW,
        target = "com.corrodinggames.rts.java.JavaCanvas.a(Lorg/newdawn/slick/Image;FFFFFFFFLorg/newdawn/slick/Color;F)V",
        require = 1
    )
    fun sprite(self: Any, image: Image, x: Float, y: Float, w: Float, h: Float,
               l: Float, t: Float, r: Float, b: Float, color: Color?, angle: Float) {
        if (!UnitSpriteBatch.active || !UnitSpriteBatch.add(self, image, x, y, w, h, l, t, r, b, color, angle)) {
            (self as SpriteCanvasAccess).rwppSprite(image, x, y, w, h, l, t, r, b, color, angle)
        }
    }
}
