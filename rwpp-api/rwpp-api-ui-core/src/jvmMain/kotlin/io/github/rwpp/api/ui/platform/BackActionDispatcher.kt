/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.platform

/** A later enabled handler owns Back; disposing it restores the enclosing handler. */
class BackActionDispatcher {
    private class Handler(val enabled: () -> Boolean, val onBack: () -> Unit)

    private val handlers = mutableListOf<Handler>()

    fun register(enabled: () -> Boolean = { true }, onBack: () -> Unit): () -> Unit {
        val handler = Handler(enabled, onBack)
        synchronized(handlers) { handlers += handler }
        return {
            synchronized(handlers) { handlers.remove(handler) }
            Unit
        }
    }

    fun dispatch(): Boolean {
        val handler = synchronized(handlers) { handlers.lastOrNull { it.enabled() } } ?: return false
        handler.onBack()
        return true
    }
}

val desktopBackDispatcher = BackActionDispatcher()

/** Compose dialogs and focused controls precede page Back handlers, which precede game hotkeys. */
fun routeDesktopKeyEvent(
    escapeDown: Boolean,
    sceneConsumed: Boolean,
    gameInputBlocked: Boolean,
    forwardToGame: Boolean = true,
    dispatchBack: () -> Boolean,
    broadcastToGame: () -> Unit,
): Boolean {
    val consumed = sceneConsumed || (escapeDown && dispatchBack())
    if (!consumed && !gameInputBlocked && forwardToGame) broadcastToGame()
    return consumed || gameInputBlocked
}
