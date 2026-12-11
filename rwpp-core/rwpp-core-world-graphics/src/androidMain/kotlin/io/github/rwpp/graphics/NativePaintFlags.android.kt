/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Shader

private val resyncSentinelColorFilter by lazy { PorterDuffColorFilter(0, PorterDuff.Mode.DST) }
private val resyncSentinelShader by lazy { LinearGradient(0f, 0f, 1f, 0f, 0, 0, Shader.TileMode.CLAMP) }

/**
 * Android Paint defers nSetColorFilter/nSetShader until getNativeInstance().
 * Paint.set() copies source.mNativePaint (which may still hold a null or stale native filter if
 * source was never passed directly to Canvas) while leaving target's cached mNativeColorFilter /
 * mNativeShader unchanged. Re-assigning through a distinct sentinel forces getNativeInstance() to
 * synchronize SkPaint's color filter and shader on every draw (e.g. black smoke LightingColorFilter).
 */
actual fun copyNativePaint(target: Paint, source: Paint) {
    if (target === source) return
    target.set(source)
    val filter = source.colorFilter
    target.colorFilter = if (filter == null) resyncSentinelColorFilter else null
    target.colorFilter = filter
    val shader = source.shader
    target.shader = if (shader == null) resyncSentinelShader else null
    target.shader = shader
}

actual fun enableNativePaintFiltering(paint: Paint) {
    paint.isFilterBitmap = true
}
