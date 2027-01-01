/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.extension

import io.github.rwml.api.ExtensionContext
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * A setting the client can render without depending on the extension's UI toolkit.
 * If provided, [state] supplies the displayed value instead of [read], and [enabledState]
 * supplies editability instead of [isEnabled]. Publish accepted changes to [state] in [write].
 * Without flows, the client re-reads the panel after a successful write.
 */
sealed class ExtensionSetting<T>(
    val label: String,
    val read: () -> T,
    val write: (T) -> Unit,
    /** Optional observable value. The client collects it so extension-owned state stays live. */
    val state: StateFlow<T>? = null,
    /** Optional observable enabled state. A disabled field remains visible but cannot be edited. */
    val enabledState: StateFlow<Boolean>? = null,
    val isEnabled: () -> Boolean = { true },
) {
    init {
        require(label.isNotBlank()) { "An extension setting needs a label" }
    }

    class Toggle(
        label: String,
        read: () -> Boolean,
        write: (Boolean) -> Unit,
        state: StateFlow<Boolean>? = null,
        enabledState: StateFlow<Boolean>? = null,
        isEnabled: () -> Boolean = { true },
    ) : ExtensionSetting<Boolean>(label, read, write, state, enabledState, isEnabled) {
        /** Binary/source-compatible constructor used by extensions built against the old API. */
        constructor(label: String, read: () -> Boolean, write: (Boolean) -> Unit) :
            this(label, read, write, null, null, { true })
    }

    /** The value is a zero-based index into [options]. */
    class Choice(
        label: String,
        options: List<String>,
        read: () -> Int,
        write: (Int) -> Unit,
        state: StateFlow<Int>? = null,
        enabledState: StateFlow<Boolean>? = null,
        isEnabled: () -> Boolean = { true },
    ) : ExtensionSetting<Int>(label, read, write, state, enabledState, isEnabled) {
        /** Binary/source-compatible constructor used by extensions built against the old API. */
        constructor(label: String, options: List<String>, read: () -> Int, write: (Int) -> Unit) :
            this(label, options, read, write, null, null, { true })

        val options: List<String> = Collections.unmodifiableList(ArrayList(options))

        init {
            require(this.options.isNotEmpty() && this.options.none(String::isBlank)) {
                "A choice setting needs non-empty options"
            }
        }
    }

    class Text(
        label: String,
        read: () -> String,
        write: (String) -> Unit,
        state: StateFlow<String>? = null,
        enabledState: StateFlow<Boolean>? = null,
        isEnabled: () -> Boolean = { true },
    ) : ExtensionSetting<String>(label, read, write, state, enabledState, isEnabled) {
        /** Binary/source-compatible constructor used by extensions built against the old API. */
        constructor(label: String, read: () -> String, write: (String) -> Unit) :
            this(label, read, write, null, null, { true })
    }
}

/** Contributions displayed for loaded extensions in the RWPP client. */
object ExtensionSettings {
    private val registrations = MutableStateFlow<Map<String, List<ExtensionSetting<*>>>>(emptyMap())
    val panels: StateFlow<Map<String, List<ExtensionSetting<*>>>> = registrations.asStateFlow()

    /**
     * Registers one settings panel for [owner]. Call from the extension's onLoad.
     *
     * RWML removes the panel when the extension unloads or fails to load. The client calls
     * the callbacks on its UI thread. Keep them short, and own validation and persistence
     * in the extension. Closing the returned handle early unregisters the panel.
     */
    fun register(owner: ExtensionContext, settings: List<ExtensionSetting<*>>): AutoCloseable {
        require(settings.isNotEmpty()) { "An extension settings panel needs at least one setting" }
        val id = owner.extensionId()
        val panel = Collections.unmodifiableList(ArrayList(settings))
        val registration = AutoCloseable {
            registrations.update { active ->
                if (active[id] === panel) Collections.unmodifiableMap(active - id) else active
            }
        }
        registrations.update { active ->
            check(id !in active) { "Settings already registered for extension $id" }
            Collections.unmodifiableMap(active + (id to panel))
        }
        return try {
            owner.own(registration)
        } catch (failure: Throwable) {
            registration.close()
            throw failure
        }
    }
}
