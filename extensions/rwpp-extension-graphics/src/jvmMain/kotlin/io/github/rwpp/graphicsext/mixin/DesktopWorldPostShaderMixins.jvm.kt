/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.graphicsext.mixin

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.PaintGLShader
import io.github.rwpp.graphicsext.lighting.DesktopWorldPostShaderEnhancements
import io.github.rwpp.graphicsext.lighting.WorldPostShaderSources
import kim.der.relaycn.asm.api.annotation.*

@AsmMixin("com/corrodinggames/rts/gameFramework/GameEngine")
object DesktopWorldPostProcessingMixin {
    @AsmInject(method = "canUseShaderEffects()Z", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun enableSupportedPostProcessing(callback: CallbackInfo) {
        if (DesktopWorldPostShaderEnhancements.supportsWorldPostProcessing()) callback.setReturnValue(true)
    }
}

@AsmMixin("com/corrodinggames/rts/game/RWGameEngine")
object DesktopWorldPostImageMixin {
    @WrapMethod(method = "setupPostprocessing()Z", require = 1)
    fun prepareWorldPostProcessing(original: Operation<Boolean>): Boolean =
        DesktopWorldPostShaderEnhancements.setupNativePostProcessing(GameEngine.getInstance()) { original.call() }
}

@AsmMixin("com/corrodinggames/rts/java/JavaCanvas")
object WorldPostSamplerLogMixin {
    @Redirect(
        method = "updateShaderUniforms(Lcom/corrodinggames/rts/gameFramework/render/PaintGLShader;)V",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com/corrodinggames/rts/gameFramework/render/PaintGLShader.logShader(Ljava/lang/String;)V"
        ), require = 1
    )
    fun samplerLog(shader: Any, message: String) {
        // Filter at the native uploader call site: shader subclasses and early-loaded native
        // shader instances also pass through it. Keep errors and missing-uniform diagnostics.
        if (!message.startsWith("Updating texture to:")) (shader as PaintGLShader).logShader(message)
    }
}

/** Native uploader assigns every secondary sampler to unit 1. The displacement pass now has
 * both screenBase and material coverage: give each its own unit after the native upload.
 * Scope this to our own program; vanilla/team-colour shaders retain their native bindings.
 */
@AsmMixin("com/corrodinggames/rts/java/JavaCanvas")
object WorldDisplacementSamplerMixin {
    @AsmInject(
        method = "updateShaderUniforms(Lcom/corrodinggames/rts/gameFramework/render/PaintGLShader;)V",
        target = InjectionPoint.HEAD,
        require = 1
    )
    fun refreshScreenBaseSampler(callback: CallbackInfo, self: Any, shader: Any) {
        // The native uploader only binds dirty textures. Unit 1 is context state: terrain,
        // material and effect passes can replace its binding while screenBase itself stays the same.
        val nativeShader = shader as PaintGLShader
        for (value in nativeShader.values) {
            if (value.shaderName == "screenBase" && value.texture != null && !value.textureSizeUniform) {
                value.dirty = true
                break
            }
        }
    }

    @AsmInject(
        method = "updateShaderUniforms(Lcom/corrodinggames/rts/gameFramework/render/PaintGLShader;)V",
        target = InjectionPoint.RETURN,
        require = 1
    )
    fun bindSamplers(callback: CallbackInfo, self: Any, shader: Any) {
        val nativeShader = shader as PaintGLShader
        if ((nativeShader.fragmentSource !== WorldPostShaderSources.DESKTOP_DISPLACEMENT_FRAGMENT_SHADER &&
                nativeShader.fragmentSource !== WorldPostShaderSources.DISPLACEMENT_FRAGMENT_SHADER) ||
            nativeShader.errorState != 0 || nativeShader.programId == 0
        ) return
        var unit = 1
        try {
            for (value in nativeShader.values) {
                val texture = value.texture ?: continue
                if (value.textureSizeUniform) continue
                val loaded: Any = texture.loadedImage
                val image = (loaded as? com.corrodinggames.rts.java.JavaBitmap)?.slickImage ?: continue
                if (value.uniformLocation < 0) continue
                org.lwjgl.opengl.GL20.glUniform1i(value.uniformLocation, unit)
                org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0 + unit)
                org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, image.texture.textureID)
                unit++
            }
        } finally {
            org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0)
        }
    }
}
