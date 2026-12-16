/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.graphicsext.mixin

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import com.corrodinggames.rts.gameFramework.utility.AssetInputStream
import io.github.rwpp.graphicsext.lighting.drawAndroidWrappedFastPath
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.ModifyReturnValue
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.WrapMethod
import java.io.InputStream

/**
 * Registers vanilla drawables / asset textures, accelerates Android tiled/wrapped draws via GPU
 * `BitmapShader(REPEAT)` + `1x1` dummy-tile fast-skip (eliminating 4,000/frame `tileImage hit limit`
 * CPU loops from `water_layer1`/`water_layer2`), and performs draw-time HD sprite substitution for
 * `GraphicsEngineAndroid`.
 *
 * Uses `@WrapMethod` on `loadImage(IZ)` so `registerVanillaDrawable` always observes the original
 * game `com.corrodinggames.rts.R.drawable.*` ID before RWML's `GraphicsEngineAndroidMixin` remaps
 * `resId` for host APK resources, and `@ModifyReturnValue` on `loadImageFromStream` so it composes
 * cleanly in any registration order with RWPP's `AndroidBitmapDecodeOomMixin` (`@WrapOperation`).
 * Keeps `GraphicsEngineAndroid` out of all descriptors.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/render/GraphicsEngineAndroid")
object WorldHdTextureAndroidMixin {
    private val replacing = ThreadLocal.withInitial { false }

    @WrapMethod(
        method = "loadImage(IZ)Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;",
        require = 1,
    )
    fun registerHdDrawable(
        resId: Int,
        hasAlpha: Boolean,
        original: Operation<BitmapOrTexture>,
    ): BitmapOrTexture = original.call(resId, hasAlpha).also {
        WorldHdTextures.registerVanillaDrawable(resId, it)
    }

    @ModifyReturnValue(
        method = "loadImageFromStream(Ljava/io/InputStream;Z)Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;",
        require = 1,
    )
    fun registerHdAsset(
        result: BitmapOrTexture?,
        stream: InputStream?,
        hasAlpha: Boolean,
    ): BitmapOrTexture? {
        if (result != null) {
            val assetPath = (stream as? AssetInputStream)?.getPath()
            if (!assetPath.isNullOrBlank()) {
                WorldHdTextures.onAssetTextureLoaded(assetPath, result)
            }
        }
        return result
    }

    private inline fun replace(
        callback: CallbackInfo,
        self: Any,
        draw: (GraphicsEngine) -> Boolean,
    ) {
        if (replacing.get() == true) return
        val graphics = self as GraphicsEngine
        replacing.set(true)
        val handled = try {
            draw(graphics)
        } finally {
            replacing.set(false)
        }
        if (handled) callback.cancel()
    }

    @AsmInject(
        method = "drawImageTiled(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/Rect;Landroid/graphics/Paint;IIII)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun tiled(
        callback: CallbackInfo,
        self: Any,
        texture: BitmapOrTexture,
        destination: Rect,
        paint: Paint?,
        offsetX: Int,
        offsetY: Int,
        spacingX: Int,
        spacingY: Int,
    ) {
        if (drawAndroidWrappedFastPath(
                self as GraphicsEngine,
                texture,
                destination.left.toFloat(),
                destination.top.toFloat(),
                destination.right.toFloat(),
                destination.bottom.toFloat(),
                paint,
                offsetX.toFloat(),
                offsetY.toFloat(),
                spacingX,
                spacingY,
            )
        ) {
            callback.cancel()
        }
    }

    @AsmInject(
        method = "drawImageWrapped(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/RectF;Landroid/graphics/Paint;FFII)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun wrapped(
        callback: CallbackInfo,
        self: Any,
        texture: BitmapOrTexture,
        destination: RectF,
        paint: Paint?,
        offsetX: Float,
        offsetY: Float,
        spacingX: Int,
        spacingY: Int,
    ) {
        if (drawAndroidWrappedFastPath(
                self as GraphicsEngine,
                texture,
                destination.left,
                destination.top,
                destination.right,
                destination.bottom,
                paint,
                offsetX,
                offsetY,
                spacingX,
                spacingY,
            )
        ) {
            callback.cancel()
        }
    }

    @AsmInject(
        method = "drawImageTopLeft(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;FFLandroid/graphics/Paint;)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun topLeft(
        callback: CallbackInfo,
        self: Any,
        texture: BitmapOrTexture,
        x: Float,
        y: Float,
        paint: Paint?,
    ) {
        replace(callback, self) { g -> WorldHdTextures.drawTopLeft(g, texture, x, y, paint) }
    }

    @AsmInject(
        method = "drawImage(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/Rect;Landroid/graphics/Rect;Landroid/graphics/Paint;)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun rect(
        callback: CallbackInfo,
        self: Any,
        texture: BitmapOrTexture,
        source: Rect,
        destination: Rect,
        paint: Paint?,
    ) {
        replace(callback, self) { g -> WorldHdTextures.drawRect(g, texture, source, destination, paint) }
    }

    @AsmInject(
        method = "drawImage(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/Rect;Landroid/graphics/RectF;Landroid/graphics/Paint;)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun rectF(
        callback: CallbackInfo,
        self: Any,
        texture: BitmapOrTexture,
        source: Rect,
        destination: RectF,
        paint: Paint?,
    ) {
        replace(callback, self) { g -> WorldHdTextures.drawRectF(g, texture, source, destination, paint) }
    }

    @AsmInject(
        method = "drawImageSoftware(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/Rect;Landroid/graphics/Rect;Landroid/graphics/Paint;)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
    )
    fun software(
        callback: CallbackInfo,
        self: Any,
        texture: BitmapOrTexture,
        source: Rect,
        destination: Rect,
        paint: Paint?,
    ) {
        replace(callback, self) { g -> WorldHdTextures.drawSoftware(g, texture, source, destination, paint) }
    }
}
