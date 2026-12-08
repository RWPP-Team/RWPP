/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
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
