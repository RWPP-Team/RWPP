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
import io.github.rwpp.graphicsext.textures.WorldHdTextures
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.WrapMethod
import java.io.InputStream

/**
 * Registers vanilla drawables / asset textures and performs draw-time HD sprite substitution
 * for Android's GraphicsEngineAndroid across all canvas backends (CanvasDirect, CanvasDirectGL,
 * CanvasRecorder). Keeps GraphicsEngineAndroid out of all method/lambda descriptors to avoid
 * recursive defineClass LinkageError during mixin validation.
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

    @WrapMethod(
        method = "loadImageFromStream(Ljava/io/InputStream;Z)Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;",
        require = 1,
    )
    fun registerHdAsset(
        stream: InputStream?,
        hasAlpha: Boolean,
        original: Operation<BitmapOrTexture?>,
    ): BitmapOrTexture? {
        val assetPath = (stream as? AssetInputStream)?.getPath()
        return original.call(stream, hasAlpha)?.also { loaded ->
            if (!assetPath.isNullOrBlank()) {
                WorldHdTextures.onAssetTextureLoaded(assetPath, loaded)
            }
        }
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
}
