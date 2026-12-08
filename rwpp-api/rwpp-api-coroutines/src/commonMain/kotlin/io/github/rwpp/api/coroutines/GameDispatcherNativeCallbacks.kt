/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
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
