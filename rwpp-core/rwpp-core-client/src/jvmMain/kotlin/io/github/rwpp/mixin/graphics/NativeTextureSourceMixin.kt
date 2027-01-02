/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.mixin.graphics

import com.corrodinggames.rts.game.TeamColorMode
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.render.BitmapOrTextureLazyColoring
import io.github.rwpp.graphics.SkiaNativeTextures
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint
import kim.der.relaycn.asm.api.annotation.Operation
import kim.der.relaycn.asm.api.annotation.WrapMethod
import org.lwjgl.opengl.*
import org.newdawn.slick.opengl.TextureImpl

/** Lazy team colouring reads back the source once, then caches the coloured GPU copy. */
@AsmMixin("com/corrodinggames/rts/java/JavaBitmap")
object NativeTextureReadbackMixin {
    @WrapMethod(method = "recreateImageDataFromTexture()V", require = 1)
    fun readSource(original: Operation<Unit>) = withSlickTextureReadback { original.call() }
}

internal fun <T> withSlickTextureReadback(read: () -> T): T {
    val active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE)
    GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT)
    try {
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        // Slick caches the last Texture object independently of the actual GL binding.
        TextureImpl.unbind()
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0)
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1)
        GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0)
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0)
        GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0)
        return read()
    } finally {
        TextureImpl.unbind()
        GL11.glPopClientAttrib()
        GL13.glActiveTexture(active)
    }
}

@AsmMixin("com/corrodinggames/rts/gameFramework/render/BitmapOrTextureLazyColoring")
object NativeTextureSourceMixin {
    @AsmInject(method = "colorImage(Z)V", target = InjectionPoint.HEAD, require = 1)
    fun retainSource(callback: CallbackInfo, self: Any, verbose: Boolean) {
        SkiaNativeTextures.retainColorSource(self as BitmapOrTextureLazyColoring)
    }
}

/** Retain provenance immediately after native setTeamImages publishes its eager variants. */
@AsmMixin("com/corrodinggames/rts/gameFramework/render/BitmapOrTexture")
object NativeEagerTeamColorSourceMixin {
    @AsmInject(
        method = "setTeamImages(Lcom/corrodinggames/rts/game/TeamColorMode;[Lcom/corrodinggames/rts/gameFramework/render/BitmapOrTexture;)V",
        target = InjectionPoint.RETURN,
        require = 1,
    )
    fun retainEagerSources(callback: CallbackInfo, self: Any, mode: Any) {
        // Capture only the object-typed prefix. The native array in the callback descriptor
        // would recursively load BitmapOrTexture while the host is still transforming it.
        val source = self as BitmapOrTexture
        val colorMode = mode as TeamColorMode
        source.getTeamImages(colorMode)?.let {
            SkiaNativeTextures.retainEagerTeamColorSources(source, colorMode, it)
        }
    }
}
