/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.aero

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager

/**
 * Tracks the active focused text-input bounds within a root window/dialog/popup so clicking
 * outside the active input clears focus without interfering with caret placement inside it
 * or focus switching to another input.
 */
class AeroFocusTracker {
    private var activeToken by mutableStateOf<Any?>(null)
    private var activeBoundsInRoot: Rect? = null

    fun onFocused(token: Any, boundsInRoot: Rect?) {
        activeToken = token
        activeBoundsInRoot = boundsInRoot
    }

    fun updateBounds(token: Any, boundsInRoot: Rect) {
        if (activeToken === token) {
            activeBoundsInRoot = boundsInRoot
        }
    }

    fun onBlurred(token: Any) {
        if (activeToken === token) {
            activeToken = null
            activeBoundsInRoot = null
        }
    }

    fun hasActiveFocus(): Boolean = activeToken != null

    fun containsRootPoint(positionInRoot: Offset): Boolean {
        val bounds = activeBoundsInRoot ?: return false
        return bounds.contains(positionInRoot)
    }
}

val LocalAeroFocusTracker = compositionLocalOf<AeroFocusTracker?> { null }

/**
 * Wraps a root surface (main window, dialog, or focusable popup) so pressing outside the
 * currently focused input automatically releases focus.
 *
 * When [clearUnfocusedClicks] is `false` (for example on a transparent HUD overlay above a native
 * game canvas), no full-size `pointerInput` modifier is attached while no tracked input holds
 * focus. Otherwise Android's `ComposeView.dispatchTouchEvent` reports the touch as handled for
 * every pixel on screen and prevents touches from reaching the game view underneath.
 */
@Composable
fun AeroAutoClearFocusHost(
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.TopStart,
    clearUnfocusedClicks: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val tracker = remember { AeroFocusTracker() }
    val focusManager = LocalFocusManager.current
    var hostCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val hasActiveFocus = tracker.hasActiveFocus()
    val pointerModifier = when {
        hasActiveFocus -> Modifier.pointerInput(tracker, focusManager) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press && tracker.hasActiveFocus()) {
                        val firstPress = event.changes.firstOrNull { it.pressed && !it.previousPressed }
                            ?: event.changes.firstOrNull()
                        if (firstPress != null) {
                            val coords = hostCoords
                            val rootPos = if (coords != null && coords.isAttached) {
                                coords.localToRoot(firstPress.position)
                            } else {
                                firstPress.position
                            }
                            if (!tracker.containsRootPoint(rootPos)) {
                                focusManager.clearFocus()
                            }
                        }
                    }
                }
            }
        }

        clearUnfocusedClicks -> Modifier.pointerInput(tracker, focusManager) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    if (event.type == PointerEventType.Press &&
                        !tracker.hasActiveFocus() &&
                        event.changes.none { it.isConsumed }
                    ) {
                        focusManager.clearFocus()
                    }
                }
            }
        }

        else -> Modifier
    }

    CompositionLocalProvider(LocalAeroFocusTracker provides tracker) {
        Box(
            modifier = modifier
                .onGloballyPositioned { hostCoords = it }
                .then(pointerModifier),
            contentAlignment = contentAlignment,
            content = content,
        )
    }
}

/**
 * Registers a text-input container with the nearest [AeroAutoClearFocusHost] while focused.
 */
@Composable
internal fun AeroFocusRegistrationEffect(
    tracker: AeroFocusTracker?,
    token: Any,
    isFocused: Boolean,
    lastBounds: () -> Rect?,
) {
    if (tracker == null) return
    DisposableEffect(tracker, token, isFocused) {
        if (isFocused) {
            tracker.onFocused(token, lastBounds())
        } else {
            tracker.onBlurred(token)
        }
        onDispose {
            tracker.onBlurred(token)
        }
    }
}

internal fun Modifier.aeroFocusBoundsReporter(
    tracker: AeroFocusTracker?,
    token: Any,
    onBoundsChanged: (Rect) -> Unit,
): Modifier {
    if (tracker == null) return this
    return this.onGloballyPositioned { coords ->
        if (coords.isAttached) {
            val rect = coords.boundsInRoot()
            onBoundsChanged(rect)
            tracker.updateBounds(token, rect)
        }
    }
}
