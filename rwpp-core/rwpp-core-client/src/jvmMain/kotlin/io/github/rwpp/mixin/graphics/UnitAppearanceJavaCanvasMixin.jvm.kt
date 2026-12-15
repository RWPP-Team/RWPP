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
import android.graphics.RectF
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import com.corrodinggames.rts.gameFramework.utility.AssetInputStream
import io.github.rwpp.api.extension.WorldGraphicsBridge
import io.github.rwpp.api.extension.WorldTextureOverrideHook
import io.github.rwpp.graphics.UnitAppearanceRenderBridge
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.WrapMethod
import java.io.InputStream

/**
 * JavaCanvas is the desktop renderer; CanvasDirect hooks do not see these native draw calls.
 * Keep JavaCanvas out of all method/lambda descriptors here so reflective mixin inspection never
 * triggers recursive defineClass while JavaCanvas itself is being transformed.
 */
@AsmMixin("com/corrodinggames/rts/java/JavaCanvas")
object UnitAppearanceJavaCanvasMixin {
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
        WorldGraphicsBridge.onVanillaDrawableLoaded(resId, it)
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
                WorldGraphicsBridge.onAssetTextureLoaded(assetPath, loaded)
            }
        }
    }

    private inline fun replace(
        callback: CallbackInfo,
        self: Any,
        texture: BitmapOrTexture,
        source: Rect? = null,
        drawAppearance: (GraphicsEngine, UnitAppearanceRenderBridge.DrawOverride) -> Unit,
        drawHd: (WorldTextureOverrideHook, GraphicsEngine) -> Boolean,
    ) {
        if (replacing.get()) return
        val graphics = self as GraphicsEngine
        val appearance = UnitAppearanceRenderBridge.drawOverride(texture, source)
        if (appearance != null) {
            replacing.set(true)
            try {
                drawAppearance(graphics, appearance)
            } finally {
                replacing.set(false)
            }
            callback.cancel()
            return
        }
        val hook = WorldGraphicsBridge.textureHook ?: return
        replacing.set(true)
        val handled = try {
            drawHd(hook, graphics)
        } finally {
            replacing.set(false)
        }
        if (handled) callback.cancel()
    }

    @AsmInject(
        method = "drawImageRotated(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;FFFLandroid/graphics/Paint;)V",
        target = InjectionPoint.HEAD, cancellable = true, require = 1,
    )
    fun rotated(
        callback: CallbackInfo, self: Any,
        texture: BitmapOrTexture,
        x: Float,
        y: Float,
        angle: Float,
        paint: Paint?,
    ) {
        replace(
            callback = callback,
            self = self,
            texture = texture,
            drawAppearance = { g, it -> g.drawImageRotated(it.texture, x, y, angle, paint) },
            drawHd = { hook, g -> hook.drawRotated(g, texture, x, y, angle, paint) },
        )
    }

    @AsmInject(
        method = "drawImageTopLeft(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;FFLandroid/graphics/Paint;)V",
        target = InjectionPoint.HEAD, cancellable = true, require = 1,
    )
    fun topLeft(
        callback: CallbackInfo, self: Any,
        texture: BitmapOrTexture,
        x: Float,
        y: Float,
        paint: Paint?,
    ) {
        replace(
            callback = callback,
            self = self,
            texture = texture,
            drawAppearance = { g, it -> g.drawImageTopLeft(it.texture, x, y, paint) },
            drawHd = { hook, g -> hook.drawTopLeft(g, texture, x, y, paint) },
        )
    }

    @AsmInject(
        method = "drawImage(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;FFLandroid/graphics/Paint;)V",
        target = InjectionPoint.HEAD, cancellable = true, require = 1,
    )
    fun image(
        callback: CallbackInfo, self: Any,
        texture: BitmapOrTexture,
        x: Float,
        y: Float,
        paint: Paint?,
    ) {
        replace(
            callback = callback,
            self = self,
            texture = texture,
            drawAppearance = { g, it -> g.drawImage(it.texture, x, y, paint) },
            drawHd = { hook, g -> hook.drawCentered(g, texture, x, y, paint) },
        )
    }

    @AsmInject(
        method = "drawImage(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/Rect;Landroid/graphics/Rect;Landroid/graphics/Paint;)V",
        target = InjectionPoint.HEAD, cancellable = true, require = 1,
    )
    fun rect(
        callback: CallbackInfo, self: Any,
        texture: BitmapOrTexture,
        source: Rect,
        destination: Rect,
        paint: Paint?,
    ) {
        replace(
            callback = callback,
            self = self,
            texture = texture,
            source = source,
            drawAppearance = { g, it -> g.drawImage(it.texture, it.source ?: source, destination, paint) },
            drawHd = { hook, g -> hook.drawRect(g, texture, source, destination, paint) },
        )
    }

    @AsmInject(
        method = "drawImage(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/Rect;Landroid/graphics/RectF;Landroid/graphics/Paint;)V",
        target = InjectionPoint.HEAD, cancellable = true, require = 1,
    )
    fun rectF(
        callback: CallbackInfo, self: Any,
        texture: BitmapOrTexture,
        source: Rect,
        destination: RectF,
        paint: Paint?,
    ) {
        replace(
            callback = callback,
            self = self,
            texture = texture,
            source = source,
            drawAppearance = { g, it -> g.drawImage(it.texture, it.source ?: source, destination, paint) },
            drawHd = { hook, g -> hook.drawRectF(g, texture, source, destination, paint) },
        )
    }

    @AsmInject(
        method = "drawImageSoftware(Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;Landroid/graphics/Rect;Landroid/graphics/Rect;Landroid/graphics/Paint;)V",
        target = InjectionPoint.HEAD, cancellable = true, require = 1,
    )
    fun software(
        callback: CallbackInfo, self: Any,
        texture: BitmapOrTexture,
        source: Rect,
        destination: Rect,
        paint: Paint?,
    ) {
        replace(
            callback = callback,
            self = self,
            texture = texture,
            source = source,
            drawAppearance = { g, it -> g.drawImageSoftware(it.texture, it.source ?: source, destination, paint) },
            drawHd = { hook, g -> hook.drawSoftware(g, texture, source, destination, paint) },
        )
    }
}
