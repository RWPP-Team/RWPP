/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import com.corrodinggames.rts.game.InGameImage
import com.corrodinggames.rts.game.map.MapLayerBufferBufferImage
import com.corrodinggames.rts.gameFramework.render.PaintGLShader
import com.corrodinggames.rts.gameFramework.render.GraphicsEngine

interface NativeMapBufferAccess {
    fun rwppBufferScale(): Float
    fun rwppBufferGrid(): Array<Array<MapLayerBufferBufferImage>>?
}

interface NativeDesktopWorldAccess {
    fun rwppPostImage(): InGameImage?
    fun rwppDisplacementImage(): InGameImage?
}

// The host can resolve InGameImage while registering other native accessors. An already
// loaded class cannot gain an interface, so resolve these two fields once instead.
private object NativePostImageFields {
    val shader = InGameImage::class.java.getDeclaredField("shader").apply { isAccessible = true }
    val graphics = InGameImage::class.java.getDeclaredField("bitmapGraphics").apply { isAccessible = true }
}

fun InGameImage.nativePostShader(): PaintGLShader? = NativePostImageFields.shader.get(this) as PaintGLShader?

fun InGameImage.nativePostGraphics(): GraphicsEngine? = NativePostImageFields.graphics.get(this) as GraphicsEngine?
