/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package io.github.rwpp.api.ui.host

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import io.github.rwpp.api.ui.platform.routeDesktopKeyEvent
import java.awt.Component
import java.awt.event.InputEvent
import java.awt.event.KeyEvent as AwtKeyEvent

private val nativeKeySource = object : Component() {}

/**
 * A clicked HUD control does not own gameplay keys. Only an input session or an explicit
 * menu/overlay may deliver them to Compose; Escape retains the scene/Back/game ordering.
 * Events from a retired AWT input session never reach another focused control or the game.
 */
fun routeDesktopKeyboardInput(
    event: KeyEvent,
    gameInputBlocked: Boolean,
    textInputActive: Boolean,
    nativeOverlayHotkeysAllowed: Boolean,
    backKeyRoutable: Boolean,
    forwardToGame: Boolean = true,
    dispatchToScene: (KeyEvent) -> Boolean,
    dispatchBack: () -> Boolean,
    broadcastToGame: () -> Unit,
): Boolean {
    if (!forwardToGame && !textInputActive) return false
    val escapeDown = event.key == Key.Escape && event.type == KeyEventType.KeyDown
    val sceneOwnsKeyboard = gameInputBlocked || textInputActive || !nativeOverlayHotkeysAllowed
    val sceneConsumed = (sceneOwnsKeyboard || event.key == Key.Escape) && dispatchToScene(event)
    return routeDesktopKeyEvent(
        escapeDown = escapeDown,
        sceneConsumed = sceneConsumed,
        gameInputBlocked = (gameInputBlocked || textInputActive) &&
                !(escapeDown && backKeyRoutable && !textInputActive),
        forwardToGame = forwardToGame,
        dispatchBack = dispatchBack,
        broadcastToGame = broadcastToGame,
    )
}

/** Desktop Foundation distinguishes typed characters by their native AWT event, not codePoint. */
fun desktopComposeKeyEvent(
    key: Key, type: KeyEventType, character: Char,
    ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false
): KeyEvent {
    val printable = !character.isISOControl() && character != AwtKeyEvent.CHAR_UNDEFINED
    val typed = type == KeyEventType.KeyDown && printable && !ctrl && !alt
    val modifiers = (if (ctrl) InputEvent.CTRL_DOWN_MASK else 0) or
            (if (alt) InputEvent.ALT_DOWN_MASK else 0) or (if (shift) InputEvent.SHIFT_DOWN_MASK else 0)
    val native = AwtKeyEvent(
        nativeKeySource,
        if (typed) AwtKeyEvent.KEY_TYPED else if (type == KeyEventType.KeyUp) AwtKeyEvent.KEY_RELEASED else AwtKeyEvent.KEY_PRESSED,
        System.currentTimeMillis(), modifiers,
        if (typed) AwtKeyEvent.VK_UNDEFINED else key.keyCode.toInt(),
        if (printable) character else AwtKeyEvent.CHAR_UNDEFINED
    )
    return KeyEvent(
        key, type, codePoint = if (printable) character.code else 0,
        isCtrlPressed = ctrl, isAltPressed = alt, isShiftPressed = shift, nativeEvent = native
    )
}
