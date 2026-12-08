/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

package io.github.rwpp.api.event

import io.github.rwpp.api.coroutines.GameMainDispatcher
import kotlin.reflect.KClass

/** Waits for native-boundary listeners without forcing them onto a different dispatcher. */
private val eventBroadcaster: suspend Event.() -> Event = GlobalEventChannel.Companion::broadcast

fun <T : Event> broadcastNativeEvent(event: T): T {
    @Suppress("UNCHECKED_CAST")
    return GameMainDispatcher.runBlockingWithGameDispatcher(eventBroadcaster, event) as T
}

fun hasNativeEventListeners(eventType: KClass<out Event>): Boolean =
    GlobalEventChannel.hasListeners(eventType)
