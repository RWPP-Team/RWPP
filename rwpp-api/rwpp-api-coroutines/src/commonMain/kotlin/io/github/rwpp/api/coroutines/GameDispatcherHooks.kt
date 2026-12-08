/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

package io.github.rwpp.api.coroutines

import com.corrodinggames.rts.gameFramework.GameEngine

/** Decoupled runtime hooks invoked by the game-thread coroutine dispatcher and frame callbacks. */
object GameDispatcherHooks {
    @Volatile
    var onFrameBegin: ((target: Any, deltaTime: Float, deltaMillis: Int) -> Unit)? = null

    @Volatile
    var onFrameEnd: ((target: Any, deltaTime: Float, deltaMillis: Int) -> Unit)? = null

    @Volatile
    var onGameTaskFailure: ((engine: GameEngine?, failure: Throwable) -> Unit)? = null
}
