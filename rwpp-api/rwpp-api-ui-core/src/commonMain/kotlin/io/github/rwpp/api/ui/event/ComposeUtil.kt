/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.event

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import io.github.rwpp.api.event.Event
import io.github.rwpp.api.event.EventChannel
import io.github.rwpp.api.event.Listener

/**
 * Make event listening follow the compose lifecycle.
 */
@Composable
inline fun <T : Event> EventChannel<T>.OnDispose(
    crossinline listenerProvider: EventChannel<T>.() -> Listener<T>
) {
    DisposableEffect(Unit) {
        val listener = listenerProvider()
        onDispose {
            unregisterListener(listener)
        }
    }
}