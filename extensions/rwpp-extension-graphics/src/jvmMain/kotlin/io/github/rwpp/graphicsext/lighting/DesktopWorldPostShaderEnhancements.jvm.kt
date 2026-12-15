/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import com.corrodinggames.rts.game.InGameImage
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.render.PaintGLShader
import com.corrodinggames.rts.java.JavaCanvas
import org.lwjgl.opengl.ContextCapabilities
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL20
import org.lwjgl.opengl.GL30
import org.lwjgl.opengl.GLContext
import org.newdawn.slick.opengl.pbuffer.FBOGraphics
import org.newdawn.slick.opengl.pbuffer.GraphicsFactory
import java.util.*
import com.corrodinggames.rts.gameFramework.render.Paint as ShaderUniform

internal object DesktopWorldPostShaderEnhancements {
    private val originals = WeakHashMap<PaintGLShader, String>()
    private val originalUniforms = WeakHashMap<PaintGLShader, Array<ShaderUniform>>()
    private val installed = WeakHashMap<PaintGLShader, Boolean>()
    private val failed = WeakHashMap<PaintGLShader, Boolean>()
    private var window: JavaCanvas? = null
    private var context: ContextCapabilities? = null
    private var maxTextureSize = 0
    private var width = 0
    private var height = 0
    private var targetsVerified = false
    private var targetRejected = false
    private var baseValidated = false
    private var requestedEffects = -1
    private var retryPrograms = false
    private val dynamicLights = WorldDynamicLightSet()
    internal val FRAGMENT_SHADER get() = WorldPostShaderSources.FRAGMENT_SHADER
    internal fun supportsCustomShader(
        enhanced: Boolean,
        graphicsClassName: String?,
        nativeShadersEnabled: Boolean
    ): Boolean =
        enhanced && nativeShadersEnabled && graphicsClassName == "com.corrodinggames.rts.java.JavaCanvas"

    private fun supported(graphics: Any?) = WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled() &&
            (graphics as? JavaCanvas)?.shadersEnabled == true

    internal fun supportsWorldPostProcessing(): Boolean {
        val engine = GameEngine.getInstance() ?: return false
        val enhanced = supported(engine.graphics)
        val requested = (if (engine.settings.shaderEffects) 1 else 0) or (if (enhanced) 2 else 0)
        if (requestedEffects != requested) {
            requestedEffects = requested
            targetRejected = false
            retryPrograms = true
        }
        return enhanced
    }

    /** Run before drawAll redirects the world into a texture for this frame. */
    internal fun setupNativePostProcessing(engine: GameEngine?, nativeSetup: () -> Boolean): Boolean {
        baseValidated = false
        val renderer = engine?.graphics as? JavaCanvas ?: return false
        // RWGameEngine warms up its post targets before Slick attaches the window graphics.
        if (renderer.slickGraphics == null || renderer.targetBitmap != null) return false
        val caps = runCatching { GLContext.getCapabilities() }.getOrNull() ?: return false
        if (window !== renderer) {
            window = renderer
            context = caps
            maxTextureSize = if (caps.OpenGL30) GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE) else 0
            width = 0; height = 0
        }
        // Native images and program IDs are owned by the canvas's original GL context.
        if (context !== caps) return false
        // JavaCanvas's raw width/height fields are used only by texture canvases.
        val w = renderer.getWidth()
        val h = renderer.getHeight()
        if (w <= 0 || h <= 0) return false
        if (width != w || height != h) {
            width = w; height = h
            targetsVerified = false
            targetRejected = false
        }
        if (targetRejected) return false
        if (!renderer.shadersEnabled) return false
        if (!GraphicsFactory.usingFBO() || !postTargetFits(w, h, maxTextureSize)) {
            return rejectTarget("framebuffer unsupported or target exceeds the driver limit")
        }

        val access = engine as NativeDesktopWorldAccess
        if (!targetsVerified) resetSlickBindings(renderer)
        val initialized = try {
            nativeSetup()
        } catch (failure: Exception) {
            return rejectTarget("could not allocate post-processing targets", failure)
        } finally {
            if (!targetsVerified) resetSlickBindings(renderer)
        }
        if (!initialized) return rejectTarget("native post-processing targets are unavailable")
        val base = access.rwppPostImage() ?: return rejectTarget("missing scene target")
        val displacement = access.rwppDisplacementImage() ?: return rejectTarget("missing displacement target")
        if (!targetsVerified) {
            try {
                check(isCompleteTarget(renderer, base) && isCompleteTarget(renderer, displacement))
                targetsVerified = true
            } catch (failure: Exception) {
                return rejectTarget("post-processing framebuffer incomplete", failure)
            }
        }

        val enhanced = supported(renderer)
        val baseShader = base.nativePostShader() ?: return rejectTarget("missing scene shader")
        val displacementShader = displacement.nativePostShader()
        if (retryPrograms) {
            retryPrograms = false
            retryProgram(baseShader)
            displacementShader?.let(::retryProgram)
        }
        if (!preparePostProgram(baseShader, enhanced, ::updateSource) { link(renderer, it) }) {
            return rejectTarget("scene shader and its fallback could not be linked")
        }
        displacementShader?.let { shader ->
            // InGameImage.isDisabled checks errorState. A failed displacement program can be
            // omitted while the already validated scene pass still draws to the window.
            if (!preparePostProgram(shader, enhanced, ::updateDisplacementSource) { link(renderer, it) }) {
                shader.errorState = 1
            }
        }
        baseValidated = true
        return true
    }

    private fun retryProgram(shader: PaintGLShader) {
        failed.remove(shader)
        if (shader.errorState != 0) {
            shader.errorState = 0
            shader.needsReload = true
        }
    }

    internal fun bindNativePostShader(owner: Any) {
        if (!baseValidated || !WorldGraphicsEnhancements.isEnhancedWorldRenderingEnabled()) return
        val engine = owner as GameEngine
        val access = owner as NativeDesktopWorldAccess
        val base = access.rwppPostImage()
        val sceneImage = (base?.image?.loadedImage as? com.corrodinggames.rts.java.JavaBitmap)?.slickImage
        if (sceneImage != null && engine.zoomScale.isFinite() && engine.zoomScale > 0f &&
            sceneImage.textureWidth > 0f && sceneImage.textureHeight > 0f
        ) {
            val sceneWidth = sceneImage.width / sceneImage.textureWidth
            val sceneHeight = sceneImage.height / sceneImage.textureHeight
            if (sceneWidth.isFinite() && sceneWidth > 0f && sceneHeight.isFinite() && sceneHeight > 0f) {
                dynamicLights.sample(
                    engine = engine,
                    worldOriginX = engine.cameraRenderX,
                    worldOriginY = engine.cameraRenderY,
                    viewWorldWidth = engine.screenWidth / engine.zoomScale,
                    viewWorldHeight = engine.screenHeight / engine.zoomScale,
                    uvExtentX = engine.screenWidth / sceneWidth,
                    uvExtentY = engine.screenHeight / sceneHeight,
                )
            } else {
                dynamicLights.clear()
            }
        } else {
            dynamicLights.clear()
        }
        fun configure(image: InGameImage?, isDisplacementOverlay: Boolean) {
            image ?: return
            val shader = image.nativePostShader() ?: return
            if (installed[shader] != true || shader.errorState != 0) return
            shader.setFloatUniform("u_sunStrength", WorldGraphicsEnhancements.worldLightingStrength())
            if (isDisplacementOverlay) {
                shader.setFloatUniform("u_overlayPass", 1f)
            }
            // Both passes light the same world texture. The displacement image supplies offsets.
            DesktopWorldTerrainMaterials.bindSceneMaterials(shader, engine, base?.image, dynamicLights)
        }
        configure(base, isDisplacementOverlay = false)
        configure(access.rwppDisplacementImage(), isDisplacementOverlay = true)
    }

    private fun isCompleteTarget(renderer: JavaCanvas, image: InGameImage): Boolean {
        val target = image.nativePostGraphics() as? JavaCanvas ?: return false
        if (target.slickGraphics !is FBOGraphics) return false
        return try {
            target.makeCurrent()
            GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING) != 0 &&
                GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE
        } finally {
            target.flushBitmap()
            resetSlickBindings(renderer)
        }
    }

    private fun link(renderer: JavaCanvas, shader: PaintGLShader): Boolean {
        if (shader.errorState != 0) return false
        if (!shader.needsReload && shader.programId != 0) return true
        resetSlickBindings(renderer)
        val oldProgram = shader.programId
        val oldVertex = shader.vertexShaderId
        val oldFragment = shader.fragmentShaderId
        shader.programId = 0; shader.vertexShaderId = 0; shader.fragmentShaderId = 0
        var linked = false
        try {
            linked = renderer.compileAndUseProgram(shader)
            return linked
        } catch (failure: Exception) {
            GameEngine.logWarning("RWPP post shader link failed: ${failure.message}")
            return false
        } finally {
            GL20.glUseProgram(0)
            JavaCanvas.currentShader = null
            if (oldProgram != 0) GL20.glDeleteProgram(oldProgram)
            if (oldVertex != 0) GL20.glDeleteShader(oldVertex)
            if (oldFragment != 0) GL20.glDeleteShader(oldFragment)
            if (!linked) {
                if (shader.programId != 0) GL20.glDeleteProgram(shader.programId)
                if (shader.vertexShaderId != 0) GL20.glDeleteShader(shader.vertexShaderId)
                if (shader.fragmentShaderId != 0) GL20.glDeleteShader(shader.fragmentShaderId)
                shader.programId = 0; shader.vertexShaderId = 0; shader.fragmentShaderId = 0
            }
        }
    }

    private fun rejectTarget(reason: String, failure: Exception? = null): Boolean {
        targetRejected = true
        val driver = runCatching {
            "${GL11.glGetString(GL11.GL_VENDOR)} / ${GL11.glGetString(GL11.GL_RENDERER)} / ${GL11.glGetString(GL11.GL_VERSION)}"
        }.getOrDefault("no current OpenGL context")
        GameEngine.logWarning("RWPP post-processing off at ${width}x$height ($driver): $reason${failure?.message?.let { ": $it" }.orEmpty()}")
        return false
    }

    private fun invalidate(shader: PaintGLShader) {
        shader.values.forEach { it.uniformLocation = -1; it.dirty = true; it.unknownParameter = false }
    }

    private fun restoreUniforms(shader: PaintGLShader) {
        originalUniforms[shader]?.let { shader.values = it }
    }

    internal fun updateSource(shader: PaintGLShader, enabled: Boolean): Boolean =
        updateSource(shader, enabled, FRAGMENT_SHADER)

    internal fun updateDisplacementSource(shader: PaintGLShader, enabled: Boolean): Boolean =
        updateSource(shader, enabled, WorldPostShaderSources.DESKTOP_DISPLACEMENT_FRAGMENT_SHADER)

    private fun updateSource(shader: PaintGLShader, enabled: Boolean, source: String): Boolean =
        synchronized(originals) {
            val original = originals.getOrPut(shader) { shader.fragmentSource }
            originalUniforms.getOrPut(shader) { shader.values }
            val wasInstalled = installed[shader] == true
            if (!enabled) {
                failed.remove(shader); installed.remove(shader)
                if (wasInstalled || shader.fragmentSource != original) {
                    shader.fragmentSource = original; restoreUniforms(shader); invalidate(shader)
                    shader.errorState = 0; shader.needsReload = true
                }
                return@synchronized false
            }
            if (failed.containsKey(shader)) return@synchronized false
            if (wasInstalled && shader.errorState != 0) {
                failed[shader] = true; installed.remove(shader)
                shader.fragmentSource = original; restoreUniforms(shader); invalidate(shader)
                shader.errorState = 0; shader.needsReload = true
                return@synchronized false
            }
            if (shader.fragmentSource != source) {
                shader.fragmentSource = source; invalidate(shader); shader.needsReload = true
            }
            installed[shader] = true
            true
        }
}

private fun resetSlickBindings(renderer: JavaCanvas) {
    renderer.makeCurrent()
    renderer.PENDING_syncCanvasPublic()
    JavaCanvas.lastBoundGraphics = null
}

/** Slick allocates power-of-two textures, including the native ten-pixel post-target padding. */
internal fun postTargetFits(width: Int, height: Int, limit: Int): Boolean =
    width > 0 && height > 0 && paddedTextureFits(maxOf(width, height).toLong() + 10L, limit)

internal fun paddedTextureFits(size: Long, limit: Int): Boolean =
    size in 1L..Integer.highestOneBit(limit.coerceAtLeast(0)).toLong()

internal fun preparePostProgram(
    shader: PaintGLShader,
    enhanced: Boolean,
    update: (PaintGLShader, Boolean) -> Boolean,
    link: (PaintGLShader) -> Boolean,
): Boolean {
    val custom = update(shader, enhanced)
    if (link(shader)) return true
    if (!custom) return false
    shader.errorState = 1
    update(shader, true)
    return link(shader)
}
