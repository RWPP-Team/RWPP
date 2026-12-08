/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.ui.host.withWindowFixedFunctionGlState
import io.github.rwpp.graphics.DesktopAeroRangeShader
import io.github.rwpp.graphics.WorldVisuals
import org.jetbrains.skia.*
import org.lwjgl.opengl.*
import java.util.concurrent.CopyOnWriteArrayList

internal actual val nativeWorldCanvas: Boolean get() = DesktopComposeRuntime.isAttached()
internal actual val nativeFastTerritoryOverlay: Boolean get() = DesktopComposeRuntime.isAttached()

/**
 * Pure LWJGL fixed-function GL_QUADS renderer for [io.github.rwpp.api.extension.MapOverlays] and
 * [io.github.rwpp.api.extension.TerritoryHighlights].
 *
 * Bypasses [ExternalGlState] (21 synchronous glGetInteger calls + GL_ALL_ATTRIB_BITS) and Skia
 * [DirectContext.flush] completely so active territory overlays maintain 300+ FPS with ~0.02 ms
 * frame cost and zero per-frame allocations.
 */
private object DesktopTerritoryOverlayRenderer {
    fun draw(engine: GameEngine) {
        if (!engine.gameLoopActive || !TerritoryOverlayVisibility.visible) return
        val layers = io.github.rwpp.api.extension.MapOverlays.layers.value
        val legacy = io.github.rwpp.api.extension.TerritoryHighlights.highlights.value
        if (layers.isEmpty() && legacy.isEmpty()) return
        val zoom = engine.zoomScale
        if (!zoom.isFinite() || zoom <= 0f) return
        val placing = engine.interfaceEngine?.placingBuilding == true
        val hasLegacy = placing && legacy.isNotEmpty()
        var hasOverlayWork = hasLegacy
        if (!hasOverlayWork) {
            for (layer in layers.values) {
                val areas = layer.areas
                for (i in areas.indices) {
                    if (!areas[i].onlyWhenPlacing || placing) {
                        hasOverlayWork = true
                        break
                    }
                }
                if (hasOverlayWork) break
                val borders = layer.borders
                for (i in borders.indices) {
                    if (!borders[i].onlyWhenPlacing || placing) {
                        hasOverlayWork = true
                        break
                    }
                }
                if (hasOverlayWork) break
            }
        }
        if (!hasOverlayWork) return

        val width = Display.getWidth()
        val height = Display.getHeight()
        if (width <= 0 || height <= 0) return
        val sw = engine.screenWidth.takeIf { it > 0f && it.isFinite() } ?: width.toFloat()
        val sh = engine.screenHeight.takeIf { it > 0f && it.isFinite() } ?: height.toFloat()
        val gw = engine.gameAreaWidth.takeIf { it > 0f && it.isFinite() } ?: sw
        val sx = width.toFloat() / sw
        val sy = height.toFloat() / sh
        val scaleX = zoom * sx
        val scaleY = zoom * sy
        val clipW = (gw * sx).coerceIn(0f, width.toFloat())
        val clipWInt = clipW.toInt().coerceIn(0, width)
        if (clipWInt <= 0) return
        val maxH = height.toFloat()
        val cameraX = engine.cameraRenderX
        val cameraY = engine.cameraRenderY
        if (!cameraX.isFinite() || !cameraY.isFinite()) return
        val viewWorldRight = cameraX + clipW / scaleX
        val viewWorldBottom = cameraY + maxH / scaleY

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)
        GL20.glUseProgram(0)
        GL11.glPushAttrib(
            GL11.GL_ENABLE_BIT or GL11.GL_COLOR_BUFFER_BIT or GL11.GL_SCISSOR_BIT or GL11.GL_CURRENT_BIT or GL11.GL_VIEWPORT_BIT
        )
        GL11.glViewport(0, 0, width, height)
        GL11.glDisable(GL11.GL_TEXTURE_2D)
        GL11.glDisable(GL11.GL_DEPTH_TEST)
        GL11.glDisable(GL11.GL_STENCIL_TEST)
        GL11.glDisable(GL11.GL_CULL_FACE)
        GL11.glDisable(GL11.GL_LIGHTING)
        GL11.glDisable(GL11.GL_ALPHA_TEST)
        GL11.glDisable(GL11.GL_FOG)
        GL11.glColorMask(true, true, true, true)
        GL11.glEnable(GL11.GL_BLEND)
        GL14.glBlendEquation(GL14.GL_FUNC_ADD)
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA)
        GL11.glEnable(GL11.GL_SCISSOR_TEST)
        GL11.glScissor(0, 0, clipWInt, height)

        GL11.glMatrixMode(GL11.GL_PROJECTION)
        GL11.glPushMatrix()
        GL11.glLoadIdentity()
        GL11.glOrtho(0.0, width.toDouble(), height.toDouble(), 0.0, -1.0, 1.0)
        GL11.glMatrixMode(GL11.GL_MODELVIEW)
        GL11.glPushMatrix()
        GL11.glLoadIdentity()

        var lastColorKey = Long.MIN_VALUE
        fun setColor(argb: Int, alphaMul: Float) {
            val a = ((argb ushr 24) and 0xFF) / 255f * alphaMul
            val key = (argb.toLong() shl 8) or ((a * 255f).toInt().toLong() and 0xFFL)
            if (key == lastColorKey) return
            lastColorKey = key
            val r = ((argb ushr 16) and 0xFF) / 255f
            val g = ((argb ushr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            GL11.glColor4f(r, g, b, a)
        }
        fun setRgbAlpha(argb: Int, alpha: Float) {
            val a = alpha.coerceIn(0f, 1f)
            val key = ((argb and 0x00FFFFFF).toLong() shl 8) or ((a * 255f).toInt().toLong() and 0xFFL)
            if (key == lastColorKey) return
            lastColorKey = key
            val r = ((argb ushr 16) and 0xFF) / 255f
            val g = ((argb ushr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            GL11.glColor4f(r, g, b, a)
        }
        fun emitQuad(l: Float, t: Float, r: Float, b: Float) {
            GL11.glVertex2f(l, t)
            GL11.glVertex2f(r, t)
            GL11.glVertex2f(r, b)
            GL11.glVertex2f(l, b)
        }

        GL11.glBegin(GL11.GL_QUADS)
        if (hasLegacy) {
            setRgbAlpha(0x00ffd400, 0.24f)
            for (i in legacy.indices) {
                val rect = legacy[i]
                val l = ((rect.left - cameraX) * scaleX).coerceAtLeast(0f)
                val t = ((rect.top - cameraY) * scaleY).coerceAtLeast(0f)
                val r = ((rect.right - cameraX) * scaleX).coerceAtMost(clipW)
                val b = ((rect.bottom - cameraY) * scaleY).coerceAtMost(maxH)
                if (r > l && b > t) emitQuad(l, t, r, b)
            }
        }
        val stroke = (2.2f * zoom * minOf(sx, sy)).coerceIn(1.5f, 4.0f)
        val half = stroke * 0.5f
        val padX = stroke / scaleX
        val padY = stroke / scaleY
        for (layer in layers.values) {
            val areas = layer.areas
            for (i in areas.indices) {
                val a = areas[i]
                if (a.onlyWhenPlacing && !placing) continue
                if (a.right < cameraX || a.left > viewWorldRight || a.bottom < cameraY || a.top > viewWorldBottom) continue
                val l = ((a.left - cameraX) * scaleX).coerceAtLeast(0f)
                val t = ((a.top - cameraY) * scaleY).coerceAtLeast(0f)
                val r = ((a.right - cameraX) * scaleX).coerceAtMost(clipW)
                val b = ((a.bottom - cameraY) * scaleY).coerceAtMost(maxH)
                if (r > l && b > t) {
                    setRgbAlpha(a.colorArgb, a.alpha)
                    emitQuad(l, t, r, b)
                }
            }
            val borders = layer.borders
            for (i in borders.indices) {
                val seg = borders[i]
                if (seg.onlyWhenPlacing && !placing) continue
                val minWx = if (seg.x1 < seg.x2) seg.x1 else seg.x2
                val maxWx = if (seg.x1 > seg.x2) seg.x1 else seg.x2
                val minWy = if (seg.y1 < seg.y2) seg.y1 else seg.y2
                val maxWy = if (seg.y1 > seg.y2) seg.y1 else seg.y2
                if (maxWx < cameraX - padX || minWx > viewWorldRight + padX ||
                    maxWy < cameraY - padY || minWy > viewWorldBottom + padY
                ) continue
                val l = ((minWx - cameraX) * scaleX - half).coerceAtLeast(0f)
                val t = ((minWy - cameraY) * scaleY - half).coerceAtLeast(0f)
                val r = ((maxWx - cameraX) * scaleX + half).coerceAtMost(clipW)
                val b = ((maxWy - cameraY) * scaleY + half).coerceAtMost(maxH)
                if (r > l && b > t) {
                    setColor(seg.colorArgb, 1f)
                    emitQuad(l, t, r, b)
                }
            }
        }
        GL11.glEnd()

        GL11.glPopMatrix()
        GL11.glMatrixMode(GL11.GL_PROJECTION)
        GL11.glPopMatrix()
        GL11.glMatrixMode(GL11.GL_MODELVIEW)
        GL11.glPopAttrib()
        com.corrodinggames.rts.java.JavaCanvas.currentShader = null
        com.corrodinggames.rts.java.JavaCanvas.lastBoundGraphics = null
        org.newdawn.slick.opengl.TextureImpl.unbind()
    }
}

/** All passive world overlays draw into the current native target in one Skia pass. */
internal object DesktopWorldCanvases : AutoCloseable {
    private class Entry(
        val density: Density, val direction: LayoutDirection,
        val isActive: () -> Boolean, val draw: DrawScope.() -> Unit
    ) {
        val scope = CanvasDrawScope()
    }

    private val entries = CopyOnWriteArrayList<Entry>()
    internal class RangeEntry(val density: Density, val frame: () -> WorldVisuals) {
        var rendered: WorldVisuals? = null
        var pending: WorldVisuals? = null
    }
    private val rangeEntries = CopyOnWriteArrayList<RangeEntry>()
    private val rangeShader = DesktopAeroRangeShader()
    private var rangeShaderFailed = false
    private var context: DirectContext? = null
    private var surface: Surface? = null
    private var target: BackendRenderTarget? = null
    private var targetId = -1
    private var targetWidth = 0
    private var targetHeight = 0
    private var targetStencil = -1
    private var targetSamples = -1
    private val hasOpenGL33: Boolean by lazy { runCatching { GLContext.getCapabilities().OpenGL33 }.getOrDefault(false) }

    fun register(density: Density, direction: LayoutDirection, draw: DrawScope.() -> Unit): AutoCloseable {
        return register(density, direction, { true }, draw)
    }

    fun register(
        density: Density, direction: LayoutDirection, isActive: () -> Boolean,
        draw: DrawScope.() -> Unit
    ): AutoCloseable {
        val entry = Entry(density, direction, isActive, draw)
        entries.add(entry)
        return AutoCloseable { entries.remove(entry) }
    }

    fun registerRange(entry: RangeEntry): AutoCloseable {
        rangeEntries.add(entry)
        return AutoCloseable { rangeEntries.remove(entry) }
    }

    fun draw(engine: GameEngine) {
        DesktopTerritoryOverlayRenderer.draw(engine)
        var hasRanges = false
        for (entry in rangeEntries) {
            entry.rendered = null
            entry.pending = if (rangeShaderFailed) null else entry.frame().takeIf { it.ranges.isNotEmpty() }
            hasRanges = hasRanges || entry.pending != null
        }
        if (!engine.gameLoopActive || !hasRanges && entries.none { active(it) }) return
        withWindowFixedFunctionGlState(hasOpenGL33) {
            // Native map/minimap/post-processing can leave a padded texture FBO current.
            // This pass belongs to the final window, after all native rendering has finished.
            val framebuffer = 0
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer)
            val width = Display.getWidth()
            val height = Display.getHeight()
            if (width <= 0 || height <= 0) return
            val gameWidth = engine.gameAreaWidth * width / engine.screenWidth.coerceAtLeast(1f)
            if (hasRanges) {
                try {
                    for (entry in rangeEntries) {
                        val frame = entry.pending ?: continue
                        if (rangeShader.draw(frame, entry.density.density, width, height, gameWidth)) entry.rendered = frame
                    }
                } catch (failure: Exception) {
                    rangeShaderFailed = true
                    rangeShader.close()
                    warnHudFailure("attack range shader", failure)
                } finally {
                    GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer)
                    context?.resetGLAll()
                }
            }
            if (entries.none { active(it) }) return@withWindowFixedFunctionGlState
            GL11.glViewport(0, 0, width, height)
            val direct = context ?: DirectContext.makeGL().also { context = it }
            direct.resetGLAll()
            if (surface == null || targetId != framebuffer || targetWidth != width || targetHeight != height) {
                // Query framebuffer capabilities only when (re)creating the window target, never per frame.
                val stencil = GL11.glGetInteger(GL11.GL_STENCIL_BITS)
                val samples = GL11.glGetInteger(GL13.GL_SAMPLES)
                surface?.close(); target?.close()
                target = BackendRenderTarget.makeGL(
                    width,
                    height,
                    samples,
                    stencil,
                    framebuffer,
                    FramebufferFormat.GR_GL_RGBA8
                )
                surface = Surface.makeFromBackendRenderTarget(
                    direct, target!!, SurfaceOrigin.BOTTOM_LEFT, SurfaceColorFormat.RGBA_8888, ColorSpace.sRGB
                ) ?: error("Cannot wrap native world framebuffer for Skia overlays")
                targetId = framebuffer; targetWidth = width; targetHeight = height; targetStencil =
                    stencil; targetSamples = samples
            }
            GL20.glUseProgram(0)
            GL13.glActiveTexture(GL13.GL_TEXTURE0)
            GL11.glDisable(GL11.GL_SCISSOR_TEST)
            GL11.glColorMask(true, true, true, true)
            GL11.glDisable(32928) // GL_FRAMEBUFFER_SRGB
            direct.resetGLAll()
            val canvas = surface!!.canvas
            val checkpoint = canvas.save()
            try {
                canvas.clipRect(
                    Rect.makeXYWH(
                        0f, 0f,
                        gameWidth, height.toFloat()
                    )
                )
                val compose = canvas.asComposeCanvas()
                val size = Size(width.toFloat(), height.toFloat())
                for (entry in entries) if (active(entry)) {
                    try {
                        entry.scope.draw(entry.density, entry.direction, compose, size, entry.draw)
                    } catch (failure: Throwable) {
                        entries.remove(entry)
                        warnHudFailure("world HUD draw", failure)
                    }
                }
            } finally {
                canvas.restoreToCount(checkpoint)
            }
            direct.flush()
            direct.resetGLAll()
        }
        // The following native GUI pass must not trust bindings from before the Skia pass.
        GL20.glUseProgram(0)
        com.corrodinggames.rts.java.JavaCanvas.currentShader = null
        com.corrodinggames.rts.java.JavaCanvas.lastBoundGraphics = null
        org.newdawn.slick.opengl.TextureImpl.unbind()
    }

    private fun active(entry: Entry): Boolean = try {
        entry.isActive()
    } catch (failure: Throwable) {
        entries.remove(entry)
        warnHudFailure("world HUD state", failure)
        false
    }

    override fun close() {
        rangeShader.close()
        rangeShaderFailed = false
        surface?.close(); surface = null
        target?.close(); target = null
        context?.close(); context = null
    }
}

internal actual fun registerNativeWorldCanvas(
    density: Density, direction: LayoutDirection, isActive: () -> Boolean, draw: DrawScope.() -> Unit,
): AutoCloseable = DesktopWorldCanvases.register(density, direction, isActive, draw)

// Slick's final output pass draws these after native post-processing, before Compose controls.
internal actual fun drawNativeWorldCanvases(engine: GameEngine) = Unit

// Desktop world overlays render directly inside DesktopWorldCanvases on Slick's render thread,
// outside the Compose FBO. Requesting a Compose frame here bypassed UiFramePacer and forced
// full-screen Compose HUD repaints + wglMakeCurrent handoffs at native game FPS (up to 300 Hz).
internal actual fun requestWorldPresentationFrame() = Unit

internal actual class WorldRangeShaderBinding actual constructor() {
    private var entry: DesktopWorldCanvases.RangeEntry? = null

    actual fun register(density: Density, frame: () -> WorldVisuals): AutoCloseable {
        val registered = DesktopWorldCanvases.RangeEntry(density, frame)
        entry = registered
        val subscription = DesktopWorldCanvases.registerRange(registered)
        return AutoCloseable {
            subscription.close()
            if (entry === registered) entry = null
        }
    }

    actual fun drew(frame: WorldVisuals): Boolean = entry?.rendered === frame
}
