/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import android.graphics.RectF
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine
import com.corrodinggames.rts.java.JavaCanvas
import org.newdawn.slick.opengl.TextureImpl

private val offscreenClip = RectF()

internal actual fun clipNativeConnectedWorld(graphics: GraphicsEngine, bounds: RectF) {
    // Slick texture canvases draw in unscaled texture coordinates, with logical Y increasing
    // in the same direction as GL Y. JavaCanvas still converts scissor Y as for the window.
    if (graphics is JavaCanvas) {
        graphics.makeCurrent()
        // Slick restores GL texture state on each target switch, but its binding cache is global.
        TextureImpl.unbind()
        if (graphics.targetBitmap != null) {
            val height = graphics.getHeight().toFloat()
            offscreenClip.set(bounds.left, height - bounds.bottom, bounds.right, height - bounds.top)
            graphics.clipRect(offscreenClip)
            return
        }
    }
    graphics.clipRect(bounds)
}

internal actual fun drawNativeWorld(engine: Any, canvas: Any?, frameDelta: Float) {
    DesktopWorldProjectedShadows.beginDrawGame()
    try {
        try {
            invokeNativeWorld(engine, canvas, frameDelta)
            DesktopWorldPostShaderEnhancements.bindNativePostShader(engine)
        } catch (exception: java.lang.reflect.InvocationTargetException) {
            throw exception.targetException
        }
    } finally {
        DesktopWorldProjectedShadows.endDrawGame()
    }
}
