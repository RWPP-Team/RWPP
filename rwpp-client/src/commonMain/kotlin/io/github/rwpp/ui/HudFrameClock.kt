/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.ui

internal expect fun registerHudFrame(callback: Runnable): AutoCloseable

/**
 * Samples the HUD for the native world frame just drawn. Platforms whose HUD already runs in
 * the native render loop treat this as a no-op.
 */
internal expect fun flushPendingHudFrame()

internal expect fun isHudSecondaryPress(event: androidx.compose.ui.input.pointer.PointerEvent): Boolean

internal expect fun requestTouchPauseMenu()
