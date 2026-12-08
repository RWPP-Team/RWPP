/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

package io.github.rwpp.api.event.hooks

import io.github.rwpp.api.event.Event
import kotlin.reflect.KClass

internal fun <T : Event> broadcastNativeEvent(event: T): T =
    io.github.rwpp.api.event.broadcastNativeEvent(event)

internal fun hasNativeEventListeners(eventType: KClass<out Event>): Boolean =
    io.github.rwpp.api.event.hasNativeEventListeners(eventType)
