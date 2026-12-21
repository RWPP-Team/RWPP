/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE", "DEPRECATION")

package io.github.rwpp.api.ui.host

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.*
import androidx.compose.ui.scene.PointerEventResult
import androidx.compose.ui.scene.hasInvalidations
import androidx.compose.ui.scene.skia.InputMethodEndCompositionWorkaround
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import io.github.rwpp.api.event.broadcastIn
import io.github.rwpp.api.ui.event.KeyboardEvent
import io.github.rwpp.api.ui.platform.desktopBackDispatcher
import io.github.rwpp.api.ui.platform.routeDesktopKeyEvent
import io.github.rwpp.api.ui.host.RenderThreadDispatcher
import io.github.rwpp.api.ui.host.desktopComposeKeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.jetbrains.skia.*
import org.lwjgl.opengl.*
import org.newdawn.slick.Input
import org.newdawn.slick.InputListener
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Window
import java.awt.event.InputMethodEvent
import java.awt.event.InputMethodListener
import java.awt.event.KeyListener
import java.awt.im.InputContext
import java.awt.im.InputMethodRequests
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.SwingUtilities

class OffscreenComposeRenderer(
    private val bridge: DesktopComposeHostBridge = DesktopComposeHostBridge.NoOp,
) : AutoCloseable, InputListener {

    private val renderDispatcher = RenderThreadDispatcher()
    private val renderScope = CoroutineScope(SupervisorJob() + renderDispatcher)

    private val directContext = DirectContext.makeGL()
    private val hudRecorder = PictureRecorder()

    /** OpenGL framebuffer size in device pixels (Compose scene size is expressed in the same pixels). */
    var framebufferWidth: Int = 0
        private set
    var framebufferHeight: Int = 0
        private set

    lateinit var _input: Input

    private var textureId: Int = 0
    private var fboId: Int = 0

    /** Depth/stencil storage owned by the offscreen target; Skia is told it has 8 stencil bits. */
    private var stencilId: Int = 0
    private var needRender = true
    private val hasOpenGL33: Boolean by lazy { runCatching { GLContext.getCapabilities().OpenGL33 }.getOrDefault(false) }
    private lateinit var surface: Surface
    private lateinit var renderTarget: BackendRenderTarget
    private lateinit var canvas: Canvas
    private fun createImeDialog(): ImeDialog = ImeDialog(
        Window.getWindows().filterIsInstance<JFrame>().firstOrNull { it.isDisplayable }
    ).apply {
        isUndecorated = true
        opacity = 0.0f
        setSize(1, 1)
        // The game owns the display in immersive fullscreen; a topmost window stays above it
        // instead of pushing the game out of the foreground.
        isAlwaysOnTop = true
        // This offscreen host has no visible AWT window. Keep a native peer alive so AWT
        // cannot retire and replace the EDT while the scene and its GL dispatcher still exist.
        addNotify()
    }

    val platformContext = OffscreenAwtPlatformContext {
        IntSize(framebufferWidth, framebufferHeight)
    }

    @OptIn(InternalComposeUiApi::class)
    private val frameRecomposer = FrameRecomposer(renderScope.coroutineContext) { needRender = true }

    @OptIn(InternalComposeUiApi::class)
    private val scene = androidx.compose.ui.scene.CanvasLayersComposeScene(
        frameRecomposer = frameRecomposer,
        size = IntSize(framebufferWidth, framebufferHeight),
        density = Density(
            GraphicsEnvironment.getLocalGraphicsEnvironment()
                .defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX.toFloat()
        ),
        platformContext = platformContext,
        invalidateLayout = { needRender = true },
        invalidateDraw = { needRender = true }
    )

    private var drawX = 0f
    private var drawY = 0f

    private val viewportBuffer = ByteBuffer.allocateDirect(Int.SIZE_BYTES * 16)
        .order(ByteOrder.nativeOrder())
        .asIntBuffer()

    private val imeDialog: ImeDialog = createImeDialog()

    private var lastX = 0
    private var lastY = 0

    private fun getDisplayWidth(): Int = runCatching {
        Display.getWidth()
    }.getOrDefault(framebufferWidth).coerceAtLeast(1)

    private fun getDisplayHeight(): Int = runCatching {
        Display.getHeight()
    }.getOrDefault(framebufferHeight).coerceAtLeast(1)

    /** Reads the active GL viewport, which is in physical pixels even on scaled AWT desktops. */
    private fun getCurrentViewport(): IntArray? = runCatching {
        viewportBuffer.clear()
        GL11.glGetInteger(GL11.GL_VIEWPORT, viewportBuffer)
        intArrayOf(viewportBuffer.get(0), viewportBuffer.get(1), viewportBuffer.get(2), viewportBuffer.get(3))
    }.getOrNull()?.takeIf { it[2] > 0 && it[3] > 0 }

    @OptIn(InternalComposeUiApi::class)
    fun updateBounds(newWidth: Int, newHeight: Int) {
        if (newWidth <= 0 || newHeight <= 0) return

        if (this.framebufferWidth == newWidth && this.framebufferHeight == newHeight) {
            return
        }

        this.framebufferWidth = newWidth
        this.framebufferHeight = newHeight
        platformContext.updateSize(IntSize(newWidth, newHeight))

        initOpenGLFrameBuffer(framebufferWidth, framebufferHeight)

        scene.size = IntSize(framebufferWidth, framebufferHeight)
        needRender = true
    }

    private fun initOpenGLFrameBuffer(pWidth: Int, pHeight: Int) {
        ExternalGlState().use {
            cleanupOpenGLResources()

            GL13.glActiveTexture(GL13.GL_TEXTURE0)
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0)

            textureId = GL11.glGenTextures()
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId)
            GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                GL11.GL_RGBA8,
                pWidth,
                pHeight,
                0,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                null as ByteBuffer?
            )
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)

            fboId = GL30.glGenFramebuffers()
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId)
            GL30.glFramebufferTexture2D(
                GL30.GL_FRAMEBUFFER,
                GL30.GL_COLOR_ATTACHMENT0,
                GL11.GL_TEXTURE_2D,
                textureId,
                0
            )

            // Skia is told the target has 8 stencil bits below. Some drivers expose implicit stencil
            // storage for a colour-only FBO, others do not. Attaching a real depth/stencil renderbuffer
            // keeps the declared and actual formats identical on every GPU; a missing attachment used
            // to make stencil clip layers cover their whole bounding rectangle with a solid colour.
            stencilId = GL30.glGenRenderbuffers()
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, stencilId)
            GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL30.GL_DEPTH24_STENCIL8, pWidth, pHeight)
            GL30.glFramebufferRenderbuffer(
                GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_STENCIL_ATTACHMENT, GL30.GL_RENDERBUFFER, stencilId
            )
            val status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER)
            val stencilBits = if (status == GL30.GL_FRAMEBUFFER_COMPLETE) {
                8
            } else {
                // Do not claim stencil support that the driver refused. Skia then chooses a clip
                // path that works without stencil instead of writing to a non-existent attachment.
                GL30.glFramebufferRenderbuffer(
                    GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_STENCIL_ATTACHMENT, GL30.GL_RENDERBUFFER, 0
                )
                GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0)
                GL30.glDeleteRenderbuffers(stencilId)
                stencilId = 0
                io.github.rwpp.api.logging.logger().warn(
                    "Compose offscreen framebuffer has no stencil attachment: 0x${status.toString(16)}"
                )
                0
            }

            // glTexImage2D(null) leaves the texture contents undefined. Initialise every attachment
            // once so a scissored or skipped frame can never expose uninitialised GPU memory.
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS)
            GL11.glDisable(GL11.GL_SCISSOR_TEST)
            GL11.glColorMask(true, true, true, true)
            GL11.glClearColor(0f, 0f, 0f, 0f)
            GL11.glClearStencil(0)
            GL11.glClearDepth(1.0)
            // glClear obeys write masks too. Native rendering may have disabled stencil/depth
            // writes; a fresh attachment must not retain undefined bits for Skia's clipping.
            GL11.glStencilMask(-1)
            GL11.glDepthMask(true)
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT or GL11.GL_DEPTH_BUFFER_BIT or GL11.GL_STENCIL_BUFFER_BIT)
            GL11.glPopAttrib()

            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0)

            renderTarget = BackendRenderTarget.makeGL(
                pWidth, pHeight, 0, stencilBits, fboId, FramebufferFormat.GR_GL_RGBA8
            )

            directContext.resetGLAll()
            surface = Surface.makeFromBackendRenderTarget(
                directContext, renderTarget, SurfaceOrigin.BOTTOM_LEFT, SurfaceColorFormat.RGBA_8888, ColorSpace.sRGB
            )!!
            canvas = surface.canvas.asComposeCanvas()
        }
    }

    private fun cleanupOpenGLResources() {
        if (::surface.isInitialized) runCatching { surface.close() }
        if (::renderTarget.isInitialized) runCatching { renderTarget.close() }

        if (fboId != 0) {
            GL30.glDeleteFramebuffers(fboId)
            fboId = 0
        }
        if (stencilId != 0) {
            GL30.glDeleteRenderbuffers(stencilId)
            stencilId = 0
        }
        if (textureId != 0) {
            GL11.glDeleteTextures(textureId)
            textureId = 0
        }
    }

    @OptIn(InternalComposeUiApi::class)
    fun setContent(content: @androidx.compose.runtime.Composable () -> Unit) {
        scene.setContent(content = content)
        scene.size = IntSize(framebufferWidth, framebufferHeight)
    }

    fun forceFrame() {
        Snapshot.sendApplyNotifications()
        needRender = true
    }

    /**
     * Phase 1 (AWT EDT, zero OpenGL context switch): ticks HUD observers, recomposes, and lays out
     * the scene. Returns `true` only when the offscreen FBO texture actually needs to be redrawn.
     */
    @OptIn(InternalComposeUiApi::class)
    fun prepareFrame(): Boolean {
        bridge.onFrameTick()
        renderDispatcher.drain()
        renderDispatcher.drain()
        frameRecomposer.performFrame(System.nanoTime())
        renderDispatcher.drain()
        val width = getDisplayWidth()
        val height = getDisplayHeight()
        if (width != framebufferWidth || height != framebufferHeight) {
            needRender = true
            return true
        }
        scene.measureAndLayout()
        return needRender || scene.hasInvalidations() || shouldUpdate()
    }

    /** Record on the EDT. Slick consumes and closes this picture before the next HUD recording. */
    @OptIn(InternalComposeUiApi::class)
    fun recordPreparedHud(): Picture? {
        // A resize changes both the GL target and scene layout. Keep those together on the EDT.
        if (getDisplayWidth() != framebufferWidth || getDisplayHeight() != framebufferHeight) return null
        needRender = false
        val recording = hudRecorder.beginRecording(Rect.makeWH(framebufferWidth.toFloat(), framebufferHeight.toFloat()))
        scene.draw(recording.asComposeCanvas())
        return hudRecorder.finishRecordingAsPicture()
    }

    /** Replay on the context owner, without transferring the window context twice per HUD frame. */
    fun drawRecordedHud(picture: Picture) = drawToTexture { surface.canvas.drawPicture(picture) }

    /** Menus, loading progress and resizing run on the EDT with the borrowed GL context. */
    @OptIn(InternalComposeUiApi::class)
    fun drawPreparedFrame() {
        val width = getDisplayWidth()
        val height = getDisplayHeight()
        if (width != framebufferWidth || height != framebufferHeight) {
            updateBounds(width, height)
            scene.measureAndLayout()
        }
        needRender = false
        drawToTexture {
            scene.size = IntSize(framebufferWidth, framebufferHeight)
            scene.draw(canvas)
        }
    }

    private inline fun drawToTexture(draw: () -> Unit) {
        withWindowFixedFunctionGlState(hasOpenGL33) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId)
            GL11.glViewport(0, 0, framebufferWidth, framebufferHeight)

            // Slick and the world post-processing pass leave their own GL state behind. Skia manages
            // its program and texture bindings, but not the inherited state below, so normalise it
            // before the surface is cleared. A leftover scissor box or colour mask otherwise clears
            // only part of the target and leaves the previous frame as a solid block.
            GL20.glUseProgram(0)
            GL13.glActiveTexture(GL13.GL_TEXTURE0)
            GL11.glDisable(GL11.GL_SCISSOR_TEST)
            GL11.glColorMask(true, true, true, true)
            GL11.glDisable(32928) // GL_FRAMEBUFFER_SRGB

            // Layout and native icon rendering can touch this context between Skia draws. Invalidate
            // Skia's binding cache immediately before it resumes ownership, including the first draw.
            directContext.resetGLAll()
            surface.canvas.clear(Color.TRANSPARENT)

            draw()

            directContext.flush()
        }
        directContext.resetGLAll()
    }

    @OptIn(InternalComposeUiApi::class)
    fun render() {
        if (!prepareFrame()) return
        drawPreparedFrame()
    }

    /**
     * Composites the offscreen Compose HUD texture onto framebuffer 0 with zero `glGetInteger`
     * queries, zero `GL_ALL_ATTRIB_BITS`, zero `glPushClientAttrib`, and zero heap allocations
     * so idle gameplay sustains 300+ FPS without per-frame GL driver stalls.
     */
    fun drawToScreen() {
        val physWinW = getDisplayWidth().coerceAtLeast(1)
        val physWinH = getDisplayHeight().coerceAtLeast(1)
        val winW = physWinW.toFloat()
        val winH = physWinH.toFloat()

        this.drawX = 0f
        this.drawY = 0f

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0)
        GL20.glUseProgram(0)
        GL30.glBindVertexArray(0)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0)

        GL11.glPushAttrib(
            GL11.GL_ENABLE_BIT or GL11.GL_COLOR_BUFFER_BIT or GL11.GL_SCISSOR_BIT or
                GL11.GL_TEXTURE_BIT or GL11.GL_VIEWPORT_BIT or GL11.GL_CURRENT_BIT or GL11.GL_POLYGON_BIT
        )
        GL11.glDisable(32928) // GL_FRAMEBUFFER_SRGB
        GL11.glDisable(GL13.GL_MULTISAMPLE)
        GL11.glDisable(GL11.GL_SCISSOR_TEST)
        GL11.glDisable(GL11.GL_STENCIL_TEST)
        GL11.glDisable(GL11.GL_DEPTH_TEST)
        GL11.glDisable(GL11.GL_CULL_FACE)
        GL11.glDisable(GL11.GL_LIGHTING)
        GL11.glDisable(GL11.GL_ALPHA_TEST)
        GL11.glDisable(GL11.GL_FOG)
        GL11.glDisable(GL11.GL_COLOR_LOGIC_OP)
        GL11.glDisable(GL11.GL_TEXTURE_GEN_S)
        GL11.glDisable(GL11.GL_TEXTURE_GEN_T)
        GL11.glDisable(GL11.GL_TEXTURE_GEN_R)
        GL11.glDisable(GL11.GL_TEXTURE_GEN_Q)
        GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_FILL)

        GL11.glViewport(0, 0, physWinW, physWinH)
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        if (hasOpenGL33) GL33.glBindSampler(0, 0)
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE)
        GL11.glEnable(GL11.GL_TEXTURE_2D)
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId)

        GL11.glColorMask(true, true, true, true)
        GL11.glEnable(GL11.GL_BLEND)
        GL14.glBlendEquation(GL14.GL_FUNC_ADD)
        GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA)
        GL11.glColor4f(1f, 1f, 1f, 1f)

        GL11.glMatrixMode(GL11.GL_TEXTURE)
        GL11.glPushMatrix()
        GL11.glLoadIdentity()

        GL11.glMatrixMode(GL11.GL_PROJECTION)
        GL11.glPushMatrix()
        GL11.glLoadIdentity()
        GL11.glOrtho(0.0, winW.toDouble(), winH.toDouble(), 0.0, -1.0, 1.0)

        GL11.glMatrixMode(GL11.GL_MODELVIEW)
        GL11.glPushMatrix()
        GL11.glLoadIdentity()

        GL11.glBegin(GL11.GL_QUADS)
        GL11.glTexCoord2f(0f, 1f); GL11.glVertex2f(0f, 0f)
        GL11.glTexCoord2f(1f, 1f); GL11.glVertex2f(winW, 0f)
        GL11.glTexCoord2f(1f, 0f); GL11.glVertex2f(winW, winH)
        GL11.glTexCoord2f(0f, 0f); GL11.glVertex2f(0f, winH)
        GL11.glEnd()

        GL11.glPopMatrix() // MODELVIEW
        GL11.glMatrixMode(GL11.GL_PROJECTION)
        GL11.glPopMatrix()
        GL11.glMatrixMode(GL11.GL_TEXTURE)
        GL11.glPopMatrix()
        GL11.glMatrixMode(GL11.GL_MODELVIEW)
        GL11.glPopAttrib()
    }

    private fun resetGLStateToFixedFunction() {
        GL20.glUseProgram(0)
        GL30.glBindVertexArray(0)
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0)
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0)

        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0)
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0)
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0)
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4)

        GL11.glDisable(32928) // GL_FRAMEBUFFER_SRGB
        GL11.glDisable(GL13.GL_MULTISAMPLE)
        GL11.glDisable(GL11.GL_SCISSOR_TEST)
        GL11.glDisable(GL11.GL_STENCIL_TEST)
        GL11.glDisable(GL11.GL_DEPTH_TEST)

        for (i in 0..7) {
            if (GLContext.getCapabilities().OpenGL33) GL33.glBindSampler(i, 0)
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + i)
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0)
            GL11.glDisable(GL11.GL_TEXTURE_2D)
        }

        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        GL13.glClientActiveTexture(GL13.GL_TEXTURE0)

        GL11.glMatrixMode(GL11.GL_TEXTURE)
        GL11.glLoadIdentity()
        GL11.glMatrixMode(GL11.GL_MODELVIEW)
    }

    @OptIn(InternalComposeUiApi::class)
    fun shouldUpdate() = frameRecomposer.hasPendingWork() || scene.hasInvalidations()

    /**
     * Gameplay owns the native window, so system IME hotkeys are suppressed there. A focused
     * Compose text field owns its own hidden AWT IME window instead; the gate must stay open
     * for the whole text session, otherwise Chinese input loses its composition events.
     */
    fun syncSystemShortcutGate(): Boolean {
        val gameplay = bridge.isGameplayActive()
        DesktopSystemShortcutGate.update(gameplay && !imeDialog.inputMethodsEnabled)
        return gameplay
    }

    private fun calculateLogicalOffset(x: Float, y: Float): Offset {
        val relX = x - drawX
        val relY = y - drawY

        // Slick input coordinates follow Display's window units, while scene coordinates are pixels.
        val currentRenderW = getDisplayWidth().toFloat()
        val currentRenderH = getDisplayHeight().toFloat()

        val scaleX = framebufferWidth.toFloat() / currentRenderW
        val scaleY = framebufferHeight.toFloat() / currentRenderH

        return Offset(relX * scaleX, relY * scaleY)
    }

    @OptIn(InternalComposeUiApi::class)
    override fun close() {
        DesktopSystemShortcutGate.restore()
        scene.close()
        frameRecomposer.close()
        renderScope.cancel()
        hudRecorder.close()
        cleanupOpenGLResources()
        directContext.close()
        SwingUtilities.invokeLater {
            imeDialog.dispose()
        }
    }

    @OptIn(InternalComposeUiApi::class)
    override fun mouseMoved(oldx: Int, oldy: Int, newx: Int, newy: Int) {
        val result = sendPointerEvent(PointerEventType.Move, newx.toFloat(), newy.toFloat())
        // The native listener owns mouseX/mouseY, and the game draws its own cursor from them
        // while the mouse is captured. Only a consumed Compose move may suppress that update;
        // menu screens used to swallow every move, which froze the captured cursor.
        if (result.anyChangeConsumed) _input.consumeEvent()
    }

    @OptIn(InternalComposeUiApi::class)
    override fun mouseDragged(oldx: Int, oldy: Int, newx: Int, newy: Int) {
        mouseDraggedConsumed(oldx, oldy, newx, newy)
    }

    @OptIn(InternalComposeUiApi::class)
    fun mouseDraggedConsumed(oldx: Int, oldy: Int, newx: Int, newy: Int): Boolean {
        val result = sendPointerEvent(PointerEventType.Move, newx.toFloat(), newy.toFloat(), slickButton = -1)
        val consumed = !bridge.hasExternalMouseCapture() && result.anyChangeConsumed
        if (consumed) _input.consumeEvent()
        return result.anyChangeConsumed
    }

    @OptIn(InternalComposeUiApi::class)
    override fun mousePressed(button: Int, x: Int, y: Int) {
        mousePressedConsumed(button, x, y)
    }

    @OptIn(InternalComposeUiApi::class)
    internal fun mousePressedConsumed(button: Int, x: Int, y: Int): Boolean {
        if (imeDialog.inputMethodsEnabled) SwingUtilities.invokeLater { imeDialog.resetFocus() }
        val result = sendPointerEvent(PointerEventType.Press, x.toFloat(), y.toFloat(), slickButton = button)
        val consumed = result.anyChangeConsumed || menuOwnsInput()
        if (consumed) _input.consumeEvent()
        return consumed
    }

    @OptIn(InternalComposeUiApi::class)
    override fun mouseReleased(button: Int, x: Int, y: Int) {
        mouseReleasedConsumed(button, x, y)
    }

    @OptIn(InternalComposeUiApi::class)
    internal fun mouseReleasedConsumed(button: Int, x: Int, y: Int): Boolean {
        val result = sendPointerEvent(PointerEventType.Release, x.toFloat(), y.toFloat(), slickButton = button)
        // Selection can reveal a consuming HUD between native press and release.
        // Always forward button-up so the native listener cannot retain a held button.
        return result.anyChangeConsumed
    }

    @OptIn(InternalComposeUiApi::class)
    override fun mouseWheelMoved(change: Int) {
        mouseWheelMovedConsumed(change)
    }

    @OptIn(InternalComposeUiApi::class)
    fun mouseWheelMovedConsumed(change: Int): Boolean {
        val result = sendPointerEvent(
            PointerEventType.Scroll,
            _input.mouseX.toFloat(), _input.mouseY.toFloat(),
            scrollDelta = Offset(0f, -change.toFloat() * 0.01f)
        )
        val consumed = result.anyChangeConsumed || menuOwnsInput()
        if (consumed) _input.consumeEvent()
        return consumed
    }

    @OptIn(InternalComposeUiApi::class)
    private fun sendPointerEvent(
        type: PointerEventType,
        x: Float,
        y: Float,
        slickButton: Int = -1,
        scrollDelta: Offset = Offset.Zero
    ): PointerEventResult {
        lastX = x.toInt()
        lastY = y.toInt()

        val button = when (slickButton) {
            Input.MOUSE_LEFT_BUTTON -> PointerButton.Primary
            Input.MOUSE_RIGHT_BUTTON -> PointerButton.Secondary
            Input.MOUSE_MIDDLE_BUTTON -> PointerButton.Tertiary
            else -> null
        }

        val primaryDown = when {
            type == PointerEventType.Press && button == PointerButton.Primary -> true
            type == PointerEventType.Release && button == PointerButton.Primary -> false
            else -> runCatching { _input.isMouseButtonDown(Input.MOUSE_LEFT_BUTTON) }.getOrDefault(false)
        }
        val secondaryDown = when {
            type == PointerEventType.Press && button == PointerButton.Secondary -> true
            type == PointerEventType.Release && button == PointerButton.Secondary -> false
            else -> runCatching { _input.isMouseButtonDown(Input.MOUSE_RIGHT_BUTTON) }.getOrDefault(false)
        }
        val tertiaryDown = when {
            type == PointerEventType.Press && button == PointerButton.Tertiary -> true
            type == PointerEventType.Release && button == PointerButton.Tertiary -> false
            else -> runCatching { _input.isMouseButtonDown(Input.MOUSE_MIDDLE_BUTTON) }.getOrDefault(false)
        }

        val result = scene.sendPointerEvent(
            eventType = type,
            position = calculateLogicalOffset(x, y),
            scrollDelta = scrollDelta,
            buttons = androidx.compose.ui.input.pointer.PointerButtons(
                isPrimaryPressed = primaryDown,
                isSecondaryPressed = secondaryDown,
                isTertiaryPressed = tertiaryDown,
            ),
            button = button,
            timeMillis = System.currentTimeMillis()
        )
        // Compose's invalidateDraw/invalidateLayout already marks needRender when hover/scroll state
        // changes; avoid forcing a full-screen FBO repaint on unconsumed world mouse moves/zooms.
        if (result.anyChangeConsumed || ((type == PointerEventType.Press || type == PointerEventType.Release) && menuOwnsInput())) {
            needRender = true
        }
        return result
    }

    override fun keyPressed(key: Int, c: Char) {
        sendComposeKeyEvent(KeyEventType.KeyDown, key, c)
    }

    override fun keyReleased(key: Int, c: Char) {
        sendComposeKeyEvent(KeyEventType.KeyUp, key, c)
    }

    @OptIn(InternalComposeUiApi::class)
    private fun sendComposeKeyEvent(type: KeyEventType, slickKey: Int, c: Char) {
        val composeKey = slickToComposeKey(slickKey)

        val isShift = _input.isKeyDown(Input.KEY_LSHIFT) || _input.isKeyDown(Input.KEY_RSHIFT)
        val isCtrl = _input.isKeyDown(Input.KEY_LCONTROL) || _input.isKeyDown(Input.KEY_RCONTROL)
        val isAlt = _input.isKeyDown(Input.KEY_LALT) || _input.isKeyDown(Input.KEY_RALT)

        val composeKeyEvent = desktopComposeKeyEvent(composeKey, type, c, isCtrl, isAlt, isShift)

        val consumed = routeKeyEvent(composeKeyEvent)
        // Key releases still reach Slick so held game keys can be cleared.
        if (type == KeyEventType.KeyDown && (consumed || composeKey == Key.Escape)) {
            _input.consumeEvent()
        }
        needRender = true
    }

    /** Pause menu or HUD edit mode is open over gameplay, with no other screen or chat on top. */
    private fun gameOverlayOwnsEscape(): Boolean = bridge.isBackKeyRoutable()

    internal fun canContinueWorldDrag(): Boolean = !bridge.hasExternalMouseCapture() && inGameWorld()

    internal fun inGameWorld(): Boolean = bridge.isGameplayActive() && !bridge.blocksGameWorldInput()

    private fun menuOwnsInput(): Boolean = bridge.blocksGameWorldInput()

    @OptIn(InternalComposeUiApi::class)
    private fun routeKeyEvent(event: KeyEvent, forwardToGame: Boolean = true): Boolean {
        val blocked = menuOwnsInput()
        val escapeDown = event.key == Key.Escape && event.type == KeyEventType.KeyDown
        // Tab remains a gameplay hotkey when no overlay owns the keyboard.
        val gameOwnsTab = forwardToGame && event.key == Key.Tab && !blocked && !imeDialog.inputMethodsEnabled &&
                bridge.allowsNativeOverlayHotkeys()
        return routeDesktopKeyEvent(
            escapeDown = escapeDown,
            sceneConsumed = !gameOwnsTab && scene.sendKeyEvent(event),
            gameInputBlocked = blocked && !(escapeDown && gameOverlayOwnsEscape()),
            forwardToGame = forwardToGame,
            dispatchBack = desktopBackDispatcher::dispatch,
            broadcastToGame = {
                KeyboardEvent(event).broadcastIn()
                Unit
            },
        )
    }

    @OptIn(InternalComposeUiApi::class)
    fun sendAwtKeyEvent(e: java.awt.event.KeyEvent, type: KeyEventType) {
        val composeKey = Key(e.keyCode)

        val c = e.keyChar
        val codePoint = if (c != java.awt.event.KeyEvent.CHAR_UNDEFINED && (c.code in 32..126 || c.code > 127)) {
            c.code
        } else {
            0
        }

        val isShift = e.isShiftDown
        val isCtrl = e.isControlDown
        val isAlt = e.isAltDown

        val composeKeyEvent = KeyEvent(
            key = composeKey,
            type = type,
            codePoint = codePoint,
            isCtrlPressed = isCtrl,
            isAltPressed = isAlt,
            isShiftPressed = isShift,
            nativeEvent = e
        )

        // The IME peer only owns Compose input; Slick remains the source of game hotkeys.
        if (routeKeyEvent(composeKeyEvent, forwardToGame = false)) e.consume()
        needRender = true
    }

    private fun slickToComposeKey(slickKey: Int): Key {
        return when (slickKey) {
            Input.KEY_A -> Key.A; Input.KEY_B -> Key.B; Input.KEY_C -> Key.C
            Input.KEY_D -> Key.D; Input.KEY_E -> Key.E; Input.KEY_F -> Key.F
            Input.KEY_G -> Key.G; Input.KEY_H -> Key.H; Input.KEY_I -> Key.I
            Input.KEY_J -> Key.J; Input.KEY_K -> Key.K; Input.KEY_L -> Key.L
            Input.KEY_M -> Key.M; Input.KEY_N -> Key.N; Input.KEY_O -> Key.O
            Input.KEY_P -> Key.P; Input.KEY_Q -> Key.Q; Input.KEY_R -> Key.R
            Input.KEY_S -> Key.S; Input.KEY_T -> Key.T; Input.KEY_U -> Key.U
            Input.KEY_V -> Key.V; Input.KEY_W -> Key.W; Input.KEY_X -> Key.X
            Input.KEY_Y -> Key.Y; Input.KEY_Z -> Key.Z
            Input.KEY_0 -> Key.Zero; Input.KEY_1 -> Key.One; Input.KEY_2 -> Key.Two
            Input.KEY_3 -> Key.Three; Input.KEY_4 -> Key.Four; Input.KEY_5 -> Key.Five
            Input.KEY_6 -> Key.Six; Input.KEY_7 -> Key.Seven; Input.KEY_8 -> Key.Eight
            Input.KEY_9 -> Key.Nine
            Input.KEY_F1 -> Key.F1; Input.KEY_F2 -> Key.F2; Input.KEY_F3 -> Key.F3
            Input.KEY_F4 -> Key.F4; Input.KEY_F5 -> Key.F5; Input.KEY_F6 -> Key.F6
            Input.KEY_F7 -> Key.F7; Input.KEY_F8 -> Key.F8; Input.KEY_F9 -> Key.F9
            Input.KEY_F10 -> Key.F10; Input.KEY_F11 -> Key.F11; Input.KEY_F12 -> Key.F12
            Input.KEY_NUMPAD0 -> Key.NumPad0; Input.KEY_NUMPAD1 -> Key.NumPad1; Input.KEY_NUMPAD2 -> Key.NumPad2
            Input.KEY_NUMPAD3 -> Key.NumPad3; Input.KEY_NUMPAD4 -> Key.NumPad4; Input.KEY_NUMPAD5 -> Key.NumPad5
            Input.KEY_NUMPAD6 -> Key.NumPad6; Input.KEY_NUMPAD7 -> Key.NumPad7; Input.KEY_NUMPAD8 -> Key.NumPad8
            Input.KEY_NUMPAD9 -> Key.NumPad9; Input.KEY_NUMPADENTER -> Key.NumPadEnter
            Input.KEY_PRIOR -> Key.PageUp; Input.KEY_NEXT -> Key.PageDown; Input.KEY_INSERT -> Key.Insert
            Input.KEY_ENTER -> Key.Enter; Input.KEY_ESCAPE -> Key.Escape
            Input.KEY_BACK -> Key.Backspace; Input.KEY_DELETE -> Key.Delete
            Input.KEY_TAB -> Key.Tab; Input.KEY_SPACE -> Key.Spacebar
            Input.KEY_MINUS -> Key.Minus; Input.KEY_EQUALS -> Key.Equals
            Input.KEY_LEFT -> Key.DirectionLeft; Input.KEY_RIGHT -> Key.DirectionRight
            Input.KEY_UP -> Key.DirectionUp; Input.KEY_DOWN -> Key.DirectionDown
            Input.KEY_HOME -> Key.MoveHome; Input.KEY_END -> Key.MoveEnd
            Input.KEY_LSHIFT, Input.KEY_RSHIFT -> Key.ShiftLeft
            Input.KEY_LCONTROL, Input.KEY_RCONTROL -> Key.CtrlLeft
            Input.KEY_LALT, Input.KEY_RALT -> Key.AltLeft
            Input.KEY_COMMA -> Key.Comma; Input.KEY_PERIOD -> Key.Period
            Input.KEY_SLASH -> Key.Slash; Input.KEY_SEMICOLON -> Key.Semicolon
            Input.KEY_APOSTROPHE -> Key.Apostrophe; Input.KEY_BACKSLASH -> Key.Backslash
            Input.KEY_GRAVE -> Key.Grave
            else -> Key.Unknown
        }
    }

    override fun mouseClicked(p0: Int, p1: Int, p2: Int, p3: Int) {
        if (menuOwnsInput()) _input.consumeEvent()
    }

    override fun inputEnded() {}
    override fun inputStarted() {}
    override fun isAcceptingInput(): Boolean = true
    override fun setInput(input: Input?) {}
    override fun controllerButtonPressed(controller: Int, button: Int) {}
    override fun controllerButtonReleased(controller: Int, button: Int) {}
    override fun controllerDownPressed(controller: Int) {}
    override fun controllerDownReleased(controller: Int) {}
    override fun controllerLeftPressed(controller: Int) {}
    override fun controllerLeftReleased(controller: Int) {}
    override fun controllerRightPressed(controller: Int) {}
    override fun controllerRightReleased(controller: Int) {}
    override fun controllerUpPressed(controller: Int) {}
    override fun controllerUpReleased(controller: Int) {}

    @OptIn(InternalComposeUiApi::class)
    inner class OffscreenAwtPlatformContext(
        private val getOffscreenSize: () -> IntSize,
    ) : PlatformContext by PlatformContext.Empty() {
        private val windowInfoState = OffscreenWindowInfo(getOffscreenSize())

        override val windowInfo: WindowInfo
            get() = windowInfoState

        fun updateSize(size: IntSize) {
            windowInfoState.containerSize = size
        }

        override suspend fun startInputMethod(request: PlatformTextInputMethodRequest): Nothing {
            imeDialog.startInputMethod(request)
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    inner class ImeDialog(owner: JFrame?) : JDialog(owner) {
        private var endCompositionWorkaround: InputMethodEndCompositionWorkaround? = null

        var currentInputMethodRequests: InputMethodRequests? = null
            private set

        private var pendingInputMethodRequest: PlatformTextInputMethodRequest? = null

        var platformTextInputMethodRequest: PlatformTextInputMethodRequest? = null
            private set

        val platformComponent = DesktopPlatformComponent()
        private var activeInputSession: Any? = null


        private val focusProxy = javax.swing.JPanel().apply {
            isFocusable = true
            enableInputMethods(false)
            focusTraversalKeysEnabled = false
        }
        private var focusGeneration = 0L

        @Volatile
        var inputMethodsEnabled = false

        init {
            isUndecorated = true
            setSize(1, 1)
            isFocusable = true

            focusTraversalKeysEnabled = false

            enableInputMethods(true)
            add(focusProxy)
            focusProxy.addFocusListener(object : java.awt.event.FocusAdapter() {
                override fun focusGained(event: java.awt.event.FocusEvent) {
                    val generation = focusGeneration
                    SwingUtilities.invokeLater {
                        if (inputMethodsEnabled && generation == focusGeneration) this@ImeDialog.requestFocus()
                    }
                }
            })
            val imeListener = object : InputMethodListener {
                override fun inputMethodTextChanged(event: InputMethodEvent) {
                    if (event.isConsumed) return
                    val request = platformTextInputMethodRequest ?: return
                    val iterator = event.text
                    val text = buildString {
                        if (iterator != null) {
                            var char = iterator.first()
                            while (char != java.text.CharacterIterator.DONE) {
                                append(char)
                                char = iterator.next()
                            }
                        }
                    }
                    val committedCount = event.committedCharacterCount.coerceIn(0, text.length)
                    val committed = text.take(committedCount)
                    val composing = text.drop(committedCount)
                    renderScope.launch {
                        if (platformTextInputMethodRequest !== request) return@launch
                        request.editText {
                            commitText(committed, 1)
                            if (composing.isNotEmpty()) setComposingText(composing, 1)
                        }
                    }
                    event.consume()
                }

                override fun caretPositionChanged(event: InputMethodEvent) {
                    return
                }
            }
            addInputMethodListener(imeListener)

            val keyListener = object : KeyListener {
                override fun keyTyped(e: java.awt.event.KeyEvent) {
                }

                override fun keyPressed(e: java.awt.event.KeyEvent) {
                    val request = platformTextInputMethodRequest
                    renderScope.launch {
                        if (platformTextInputMethodRequest !== request) return@launch
                        val char = e.keyChar

                        if (char != java.awt.event.KeyEvent.CHAR_UNDEFINED && !char.isISOControl()) {
                            request?.editText {
                                commitText(char.toString(), 1)
                            }
                            e.consume()
                        } else {
                            sendAwtKeyEvent(e, KeyEventType.KeyDown)
                        }
                    }
                }

                override fun keyReleased(e: java.awt.event.KeyEvent) {
                    renderScope.launch {
                        sendAwtKeyEvent(e, KeyEventType.KeyUp)
                    }
                }
            }
            addKeyListener(keyListener)

        }

        override fun getInputMethodRequests(): InputMethodRequests? {
            return currentInputMethodRequests
        }

        override fun getInputContext(): InputContext? =
            endCompositionWorkaround?.inputContext ?: super.getInputContext()

        override fun addNotify() {
            super.addNotify()
            endCompositionWorkaround = InputMethodEndCompositionWorkaround.forCurrentEnvironment(
                componentInputContext = { super.getInputContext() }
            )
        }

        suspend fun startInputMethod(request: PlatformTextInputMethodRequest): Nothing {
            val session = Any()
            activeInputSession = session
            pendingInputMethodRequest = request
            val sessionComponent = object : PlatformComponent by platformComponent {
                override fun enableInput(inputMethodRequests: InputMethodRequests) {
                    if (activeInputSession === session) platformComponent.enableInput(inputMethodRequests)
                }

                override fun disableInput() {
                    // Cancellation of a previous field must not clear the newly focused field.
                    if (activeInputSession === session) platformComponent.disableInput()
                }

                override fun endComposition() {
                    if (activeInputSession === session) platformComponent.endComposition()
                }
            }
            try {
                // This service supplies AWT editor queries; text commits are handled explicitly above.
                DesktopTextInputService2(sessionComponent).startInputMethod(request)
            } finally {
                if (activeInputSession === session) {
                    activeInputSession = null
                    pendingInputMethodRequest = null
                }
            }
        }

        fun resetFocus() {
            if (!inputMethodsEnabled) return
            // Force a real AWT focus-lost/focus-gained cycle on the same persistent dialog.
            // The proxy never handles text; returning to the dialog reactivates its IME client.
            focusGeneration++
            focusableWindowState = true
            toFront()
            if (focusProxy.isFocusOwner || !focusProxy.requestFocusInWindow()) requestFocus()
        }

        inner class DesktopPlatformComponent : PlatformComponent {
            override val locationOnScreen: Point
                get() = runCatching { this@ImeDialog.locationOnScreen }.getOrDefault(Point(0, 0))

            @OptIn(InternalComposeUiApi::class)
            override val density: Density
                get() = this@OffscreenComposeRenderer.scene.density

            override fun enableInput(inputMethodRequests: InputMethodRequests) {
                currentInputMethodRequests = inputMethodRequests
                platformTextInputMethodRequest = pendingInputMethodRequest
                inputMethodsEnabled = true
                SwingUtilities.invokeLater {
                    if (currentInputMethodRequests !== inputMethodRequests || !inputMethodsEnabled) return@invokeLater
                    isVisible = true
                    resetFocus()
                }
            }

            override fun disableInput() {
                focusGeneration++
                currentInputMethodRequests = null
                inputMethodsEnabled = false
                platformTextInputMethodRequest = null
                SwingUtilities.invokeLater {
                    if (!inputMethodsEnabled) isVisible = false
                }
            }

            override fun endComposition() {
                inputContext?.endComposition()
            }
        }
    }
}

private class OffscreenWindowInfo(initialSize: IntSize) : WindowInfo {
    override var isWindowFocused: Boolean by mutableStateOf(true)
    override var containerSize: IntSize by mutableStateOf(initialSize)
}

