/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.coroutines

/** Desktop dispatch is drained by the native game update loop. */
internal actual object PlatformGameMainDispatcherPump {
    actual fun start() = Unit
    actual fun stop() = Unit
    actual fun isRunning() = false
    actual fun isPumpThread() = false
    actual fun isNativeLoopActive(): Boolean? = null
}
