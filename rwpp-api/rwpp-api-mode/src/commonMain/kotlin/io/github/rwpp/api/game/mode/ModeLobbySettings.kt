/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.mode

import java.util.Collections

/**
 * A generic host-configurable lobby setting declared by a [GameMode].
 *
 * Modes own persistence, validation, and network synchronization for their own settings;
 * the client renders these controls generically inside the room configuration panel.
 */
sealed class ModeLobbySetting<T>(
    val id: String,
    val label: String,
    val labelKey: String? = null,
    val visible: () -> Boolean = { true },
    val read: () -> T,
    val write: (T) -> Unit,
) {
    init {
        require(id.isNotBlank()) { "A mode lobby setting needs an id" }
        require(label.isNotBlank()) { "A mode lobby setting needs a fallback label" }
        require(labelKey == null || labelKey.isNotBlank()) { "labelKey must not be blank" }
    }

    class Toggle(
        id: String,
        label: String,
        labelKey: String? = null,
        visible: () -> Boolean = { true },
        read: () -> Boolean,
        write: (Boolean) -> Unit,
    ) : ModeLobbySetting<Boolean>(id, label, labelKey, visible, read, write)

    /** Zero-based index into [options]. */
    class Choice(
        id: String,
        label: String,
        labelKey: String? = null,
        options: List<String>,
        optionKeys: List<String?> = emptyList(),
        visible: () -> Boolean = { true },
        read: () -> Int,
        write: (Int) -> Unit,
    ) : ModeLobbySetting<Int>(id, label, labelKey, visible, read, write) {
        val options: List<String> = Collections.unmodifiableList(ArrayList(options))
        val optionKeys: List<String?> = Collections.unmodifiableList(ArrayList(optionKeys))

        init {
            require(this.options.isNotEmpty() && this.options.none(String::isBlank)) {
                "A choice setting needs non-empty options"
            }
            require(this.optionKeys.isEmpty() || this.optionKeys.size == this.options.size) {
                "optionKeys must be empty or match options size"
            }
        }
    }

    class Slider(
        id: String,
        label: String,
        labelKey: String? = null,
        val min: Float,
        val max: Float,
        val step: Float = 1f,
        val formatValue: (Float) -> String = { it.toInt().toString() },
        visible: () -> Boolean = { true },
        read: () -> Float,
        write: (Float) -> Unit,
    ) : ModeLobbySetting<Float>(id, label, labelKey, visible, read, write) {
        init {
            require(min.isFinite() && max.isFinite() && max > min) { "Invalid slider bounds" }
            require(step.isFinite() && step > 0f) { "Slider step must be positive" }
        }
    }
}
