/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.graphics

import android.graphics.Paint
import android.graphics.Rect
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import io.github.rwpp.game.hud.NativeTouchHudLayout
import io.github.rwpp.graphics.AeroNativeZoomPainter
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.At
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.Redirect
import kim.der.relaycn.asm.api.annotation.WrapOperation

/** Replaces zoom artwork and honors custom HUD editor bounds while keeping native drag gestures and limits. */
@AsmMixin("com/corrodinggames/rts/gameFramework/gui/BattleInterface")
object AeroNativeZoomMixin {
    @WrapOperation(
        method = "handleZoomControls(F)V",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/gameFramework/render/GraphicsEngine.drawRectAlt(Landroid/graphics/Rect;Landroid/graphics/Paint;)V",
        ),
        require = 1,
    )
    fun zoomTrackRect(
        graphics: GraphicsEngine,
        rect: Rect,
        paint: Paint,
        original: Operation<Unit>,
    ) {
        val custom = NativeTouchHudLayout.zoomTrackRect(GameEngine.getInstance())
        if (custom != null) rect.set(custom.left, custom.top, custom.right, custom.bottom)
        original.call(graphics, rect, paint)
    }

    @WrapOperation(
        method = "handleZoomControls(F)V",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "android/graphics/Rect.set(IIII)V",
        ),
        ordinal = 1,
        require = 1,
    )
    fun zoomButtonRect(
        rect: Rect,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        original: Operation<Unit>,
    ) {
        val custom = NativeTouchHudLayout.zoomButtonRect(GameEngine.getInstance())
        if (custom != null) original.call(rect, custom.left, custom.top, custom.right, custom.bottom)
        else original.call(rect, left, top, right, bottom)
    }

    @Redirect(
        method = "handleZoomControls(F)V", at = At(
            value = InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/gameFramework/render/GraphicsEngine.PENDING_drawImageRotatedClipped(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;FFLandroid/graphics/Paint;FF)V"
        ), require = 1
    )
    fun zoom(
        graphics: GraphicsEngine, image: BitmapOrTexture, x: Float, y: Float,
        nativePaint: Paint, rotation: Float, scale: Float
    ) {
        val drawScale = NativeTouchHudLayout.zoomDrawScale(GameEngine.getInstance()) ?: scale
        AeroNativeZoomPainter.draw(graphics, x, y, drawScale, nativePaint.alpha >= 220)
    }
}
