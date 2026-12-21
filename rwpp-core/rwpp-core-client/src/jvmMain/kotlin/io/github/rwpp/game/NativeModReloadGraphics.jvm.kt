/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.game.units.custom.CustomUnitMetadataLoader
import com.corrodinggames.rts.gameFramework.mod.Mod
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import com.corrodinggames.rts.gameFramework.sound.SoundHandle
import com.corrodinggames.rts.java.JavaCanvas
import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.ui.DesktopComposeRuntime
import kotlinx.coroutines.withContext
import org.lwjgl.opengl.*
import org.newdawn.slick.opengl.TextureImpl

internal actual suspend fun <T> runNativeModWork(reloadData: Boolean, action: () -> T): T =
    if (reloadData) DesktopComposeRuntime.runModReload(action) else withContext(GameMainDispatcher) { action() }

internal actual fun presentNativeModProgress() = DesktopComposeRuntime.presentModProgress()

/** Isolate Slick uploads from pixel-store state left by another renderer sharing the context. */
internal fun <T> withSlickTextureUploadState(block: () -> T): T {
    val names = intArrayOf(
        GL11.GL_UNPACK_ALIGNMENT, GL11.GL_UNPACK_ROW_LENGTH,
        GL11.GL_UNPACK_SKIP_PIXELS, GL11.GL_UNPACK_SKIP_ROWS
    )
    val previous = names.map(GL11::glGetInteger)
    val previousBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING)
    try {
        GL13.glActiveTexture(GL13.GL_TEXTURE0)
        GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0)
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1)
        for (index in 1 until names.size) GL11.glPixelStorei(names[index], 0)
        return block()
    } finally {
        names.forEachIndexed { index, name -> GL11.glPixelStorei(name, previous[index]) }
        GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, previousBuffer)
    }
}

internal actual fun reloadNativeMods(engine: GameEngine) = withNativeModReloadGraphics(engine) {
    // Release RWPP references to textures owned by the current mod table before the native
    // loader invalidates and rebuilds its caches.
    io.github.rwpp.graphics.releaseNativeHudTarget()
    io.github.rwpp.graphics.UnitAppearanceRenderBridge.clearForModReload()
    io.github.rwpp.graphics.SkiaNativeTextures.clearForModReload()
    io.github.rwpp.graphics.NativeWorldPresentation.clearForModReload()
    try {
        engine.modManager.reloadModData()
    } finally {
        sweepUnreferencedModAssets()
    }
}

/** Native reload marks assets used by the rebuilt unit table but leaves stale cache entries behind. */
private fun sweepUnreferencedModAssets() {
    val images = CustomUnitMetadataLoader.imageCache.entries.iterator()
    while (images.hasNext()) {
        val entry = images.next() as Map.Entry<*, *>
        val texture = entry.value as? BitmapOrTexture
        if (texture == null || !texture.PENDING_boolean_v || texture.isErrorImage) {
            images.remove()
            if (texture != null && !texture.isErrorImage) runCatching { texture.disposeBitmap() }
        }
    }

    val sounds = CustomUnitMetadataLoader.soundCache.entries.iterator()
    while (sounds.hasNext()) {
        val sound = (sounds.next() as Map.Entry<*, *>).value as? SoundHandle
        if (sound == null || !sound.g) sounds.remove()
    }
}

private fun withNativeModReloadGraphics(engine: GameEngine, reload: () -> Unit) {
    val canvas = engine.graphics as? JavaCanvas ?: return reload()
    check(Display.isCurrent()) { "Mod textures must be loaded on the native Slick GL thread" }
    synchronized(engine.renderLock) {
        canvas.PENDING_syncCanvasPublic()
        try {
            withSlickTextureUploadState {
                try {
                    reload()
                } finally {
                    canvas.PENDING_syncCanvasPublic()
                }
            }
        } finally {
            // Loading and recoloring create GL textures outside JavaCanvas' paint cache.
            GL13.glActiveTexture(GL13.GL_TEXTURE0)
            GL20.glUseProgram(0)
            JavaCanvas.currentShader = null
            JavaCanvas.lastBoundGraphics = null
            TextureImpl.unbind()
            canvas.makeCurrent()
        }
    }
}
