/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.event

/**
 * Per-thread, depth-indexed storage for events broadcast synchronously from native hooks.
 * Nested broadcasts borrow another slot; concurrent native threads never share an event object.
 */
internal class NativeEventPool<E>(
    private val create: () -> E,
    private val clearPayload: (E) -> Unit,
) where E : AbstractEvent {
    private class State<E> {
        val events = ArrayList<E>(2)
        var depth: Int = 0
    }

    private val local = ThreadLocal.withInitial { State<E>() }

    fun acquire(): E {
        val state = local.get()
        val index = state.depth++
        val event = if (index < state.events.size) {
            state.events[index]
        } else {
            create().also(state.events::add)
        }
        event.resetControlState()
        return event
    }

    fun release(event: E) {
        val state = local.get()
        check(state.depth > 0) { "No native event is currently borrowed on this thread" }
        val index = state.depth - 1
        check(state.events[index] === event) { "Native events must be returned in nested order" }
        clearPayload(event)
        event.resetControlState()
        state.depth = index
    }
}
