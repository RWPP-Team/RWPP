/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.coroutines

/** Native frame callback work kept outside the injection adapter package. */
object GameDispatcherNativeCallbacks {
    fun beginNativeFrame(target: Any, deltaTime: Float, deltaMillis: Int) {
        GameMainDispatcher.drainNativeFrame()
        GameDispatcherHooks.onFrameBegin?.invoke(target, deltaTime, deltaMillis)
    }

    fun endNativeFrame(target: Any, deltaTime: Float, deltaMillis: Int) {
        GameDispatcherHooks.onFrameEnd?.invoke(target, deltaTime, deltaMillis)
    }
}
