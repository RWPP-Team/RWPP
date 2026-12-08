package io.github.rwpp.api.ui.hud

import io.github.rwpp.api.logging.logger

object HudFrameHooks {
    @Volatile
    var onFailure: (String, Throwable) -> Unit = { context, failure ->
        logger().warn("$context failed", failure)
    }

    @Volatile
    var onRequestTouchPauseMenu: () -> Unit = {}
}

expect fun registerHudFrame(callback: Runnable): AutoCloseable

expect fun flushPendingHudFrame()

expect fun isHudSecondaryPress(event: androidx.compose.ui.input.pointer.PointerEvent): Boolean

fun requestTouchPauseMenu() = HudFrameHooks.onRequestTouchPauseMenu()
