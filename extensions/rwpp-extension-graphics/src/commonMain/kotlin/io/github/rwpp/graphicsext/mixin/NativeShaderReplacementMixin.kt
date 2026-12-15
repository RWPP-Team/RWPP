/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.graphicsext.mixin

import com.corrodinggames.rts.gameFramework.render.PaintGLShader
import io.github.rwpp.graphicsext.lighting.NativePaintShaderPathAccess
import io.github.rwpp.graphicsext.lighting.NativeReplacementShaderSources
import kim.der.relaycn.asm.api.annotation.Accessor
import kim.der.relaycn.asm.api.annotation.AddInterface
import kim.der.relaycn.asm.api.annotation.AsmInject
import kim.der.relaycn.asm.api.annotation.AsmMixin
import kim.der.relaycn.asm.api.annotation.CallbackInfo
import kim.der.relaycn.asm.api.annotation.InjectionPoint

@AsmMixin("com/corrodinggames/rts/gameFramework/render/PaintGLShader")
@AddInterface("io/github/rwpp/graphicsext/lighting/NativePaintShaderPathAccess")
abstract class NativePaintShaderPathAccessMixin {
    @Accessor("vertexPath")
    abstract fun rwppVertexPath(): String?

    @Accessor("fragmentPath")
    abstract fun rwppFragmentPath(): String?
}

/**
 * Replaces every vanilla `assets/shaders/` source read in `PaintGLShader` with RWPP's own
 * compatible GLSL/SkSL-canonical shaders and disables disk hot-reload for those replaced paths.
 */
@AsmMixin("com/corrodinggames/rts/gameFramework/render/PaintGLShader")
object NativeShaderReplacementMixin {
    @AsmInject(method = "readSources()V", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun replaceNativeSources(callback: CallbackInfo, self: Any) {
        val shader = self as PaintGLShader
        val paths = self as? NativePaintShaderPathAccess ?: return
        val vertex = NativeReplacementShaderSources.vertexForPath(paths.rwppVertexPath())
        val fragment = NativeReplacementShaderSources.fragmentForPath(paths.rwppFragmentPath())
        if (vertex != null && fragment != null) {
            shader.vertexSource = vertex
            shader.fragmentSource = fragment
            callback.cancel()
        }
    }

    @AsmInject(method = "checkSourcesChanged()Z", target = InjectionPoint.HEAD, cancellable = true, require = 1)
    fun skipVanillaFileWatch(callback: CallbackInfo, self: Any) {
        val paths = self as? NativePaintShaderPathAccess ?: return
        if (NativeReplacementShaderSources.fragmentForPath(paths.rwppFragmentPath()) != null) {
            callback.setReturnValue(false)
        }
    }
}
