/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.java.JavaCanvas
import org.newdawn.slick.opengl.pbuffer.FBOGraphics
import org.newdawn.slick.opengl.pbuffer.GraphicsFactory
import org.lwjgl.opengl.*
import java.nio.ByteBuffer

actual fun nativeHudCanvasAvailable(): Boolean = GraphicsFactory.usingFBO()

actual fun prepareHudTexture(texture: BitmapOrTexture) {
    SkiaNativeTextures.image(texture)
}

actual fun readHudTexturePixels(
    texture: BitmapOrTexture, left: Int, top: Int,
    sourceWidth: Int, sourceHeight: Int, width: Int, height: Int
): IntArray =
    SkiaNativeTextures.pixels(texture).let { source ->
        IntArray(width * height) { i ->
            source[(top + i / width * sourceHeight / height) * texture.width + left + i % width * sourceWidth / width]
        }
    }

actual fun hudImageFromPixels(pixels: IntArray, width: Int, height: Int): ImageBitmap =
    skiaImageFromArgb(pixels, width, height).toComposeImageBitmap()

// The icon is copied before publication. Only the native scratch target is shared, under renderLock.
private class HudIconTarget(val owner: JavaCanvas) : AutoCloseable {
    val image = owner.createImage(96, 96, true)
    val canvas = try {
        (owner.createBitmapCanvas(image) as JavaCanvas).also {
            // A nested atlas upload would change the current FBO halfway through drawing an icon.
            it.textureAtlas = null
            check(it.slickGraphics is FBOGraphics) { "Native HUD image framebuffer unavailable" }
        }
    } catch (failure: Throwable) {
        image.disposeBitmap()
        throw failure
    }
    val bytes = org.lwjgl.BufferUtils.createByteBuffer(96 * 96 * 4)
    private var buffer = 0
    private var fence: GLSync? = null
    private var pending: HudIconKey? = null
    private var generation = 0L

    private inline fun withPackBuffer(block: () -> Unit) {
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT)
        try {
            if (buffer == 0) {
                buffer = GL15.glGenBuffers()
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, buffer)
                GL15.glBufferData(GL21.GL_PIXEL_PACK_BUFFER, bytes.capacity().toLong(), GL15.GL_STREAM_READ)
            } else GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, buffer)
            block()
        } finally {
            GL11.glPopClientAttrib()
        }
    }

    fun submit(key: HudIconKey, requestGeneration: Long) {
        check(fence == null)
        withPackBuffer {
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0)
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0)
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0)
            GL11.glReadPixels(0, 0, 96, 96, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L)
            fence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            pending = key
            generation = requestGeneration
        }
    }

    /** The game swaps between polls. Never block the render thread waiting for the GPU. */
    fun poll(): Boolean {
        val sync = fence ?: return true
        val key = checkNotNull(pending)
        val status = GL32.glClientWaitSync(sync, 0, 0L)
        if (status == GL32.GL_TIMEOUT_EXPIRED) return false
        try {
            check(status == GL32.GL_ALREADY_SIGNALED || status == GL32.GL_CONDITION_SATISFIED)
            withPackBuffer {
                bytes.clear()
                GL15.glGetBufferSubData(GL21.GL_PIXEL_PACK_BUFFER, 0L, bytes)
            }
            ActionImages.publish(key, generation, copyIcon(bytes))
        } catch (failure: Exception) {
            ActionImages.failed(key, generation, failure)
        } finally {
            GL32.glDeleteSync(sync)
            fence = null
            pending = null
        }
        return true
    }

    override fun close() {
        fence?.let { GL32.glDeleteSync(it) }
        pending?.let { ActionImages.publish(it, generation, null) }
        if (buffer != 0) GL15.glDeleteBuffers(buffer)
        canvas.PENDING_noop_q()
        image.disposeBitmap()
    }
}

private var iconTarget: HudIconTarget? = null

/** Called by the desktop client while the Slick context is current. */
fun releaseNativeHudTarget() {
    val old = iconTarget ?: return
    iconTarget = null
    old.close()
}

private fun copyIcon(bytes: ByteBuffer): ImageBitmap {
    val pixels = IntArray(96 * 96) { i ->
        val offset = i * 4
        ((bytes.get(offset + 3).toInt() and 255) shl 24) or
                ((bytes.get(offset).toInt() and 255) shl 16) or
                ((bytes.get(offset + 1).toInt() and 255) shl 8) or (bytes.get(offset + 2).toInt() and 255)
    }
    return hudImageFromPixels(pixels, 96, 96)
}

actual fun withNativeHudCanvas(draw: (com.corrodinggames.rts.gameFramework.render.GraphicsEngine) -> Unit): ImageBitmap =
    renderIcon(draw) { target ->
        val bytes = target.bytes.apply { clear() }
        GL11.glReadPixels(0, 0, 96, 96, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, bytes)
        copyIcon(bytes)
    }

private inline fun <T> renderIcon(
    draw: (com.corrodinggames.rts.gameFramework.render.GraphicsEngine) -> Unit,
    read: (HudIconTarget) -> T,
): T {
    val engine = com.corrodinggames.rts.gameFramework.GameEngine.getInstance()
    check(Thread.holdsLock(engine.renderLock)) { "HUD images require the native render boundary" }
    check(nativeHudCanvasAvailable()) { "Native HUD image framebuffer unavailable" }
    val original = engine.graphics as JavaCanvas
    original.PENDING_syncCanvasPublic()
    var completed = false
    try {
        if (iconTarget?.owner !== original) releaseNativeHudTarget()
        val target = iconTarget ?: HudIconTarget(original).also { iconTarget = it }
        val canvas = target.canvas
        engine.graphics = canvas
        org.newdawn.slick.opengl.TextureImpl.unbind()
        com.corrodinggames.rts.java.JavaCanvas.lastBoundGraphics = null
        canvas.makeCurrent()
        canvas.setPorterDuffMode(0, android.graphics.PorterDuff.Mode.CLEAR)
        draw(canvas)
        canvas.flushBitmap()
        // The 96px Slick image occupies the first 96 rows of its padded 128px texture.
        canvas.makeCurrent()
        val result = read(target)
        canvas.PENDING_syncCanvasPublic()
        completed = true
        return result
    } finally {
        engine.graphics = original
        try {
            // Never reuse a target whose draw failed with an unbalanced native transform or clip.
            if (!completed) {
                try {
                    iconTarget?.canvas?.PENDING_syncCanvasPublic()
                } finally {
                    releaseNativeHudTarget()
                }
            }
        } finally {
            original.makeCurrent()
        }
    }
}

/** One outstanding transfer bounds both scratch memory and per-frame icon work. */
internal actual fun renderNextHudIcons() {
    if (!GLContext.getCapabilities().OpenGL32) return ActionImages.renderPending(::renderNativeHudIcon)
    if (iconTarget?.poll() == false) return
    val (request, generation) = ActionImages.takeRequest() ?: return
    try {
        conversionEmblemImage(request)?.let {
            ActionImages.publish(request.key, generation, it)
            return
        }
        renderIcon({ drawHudIcon(request, it) }) { it.submit(request.key, generation) }
    } catch (failure: Exception) {
        ActionImages.failed(request.key, generation, failure)
    }
}
