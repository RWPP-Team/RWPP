/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.hud


import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.isSecondaryPressed
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
actual fun isHudSecondaryPress(event: PointerEvent): Boolean =
    event.button == PointerButton.Secondary || event.buttons.isSecondaryPressed

object HudFrameClock {
    private val callbacks = CopyOnWriteArrayList<Runnable>()
    fun register(callback: Runnable): AutoCloseable {
        callbacks.add(callback)
        return AutoCloseable { callbacks.remove(callback) }
    }

    fun tick() {
        val engine = com.corrodinggames.rts.gameFramework.GameEngine.getInstance()
        fun runBatch() {
            callbacks.forEach { callback ->
                try {
                    callback.run()
                } catch (failure: Throwable) {
                    callbacks.remove(callback)
                    HudFrameHooks.onFailure("HUD update", failure)
                }
            }
        }
        if (engine == null) runBatch()
        else synchronized(engine.gameUpdateLock) { runBatch() }
    }
}

actual fun registerHudFrame(callback: Runnable): AutoCloseable = HudFrameClock.register(callback)

/** The desktop frame callback already runs on the game thread that samples the engine. */
actual fun flushPendingHudFrame() = Unit
