/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * A Compose section in RWPP's Settings screen. Built-in [category] keys are `graphics`,
 * `appearance`, `gameplay`, `hotkeys`, `audio`, `networking`, `developer`, `rwpp-client`
 * and `rwpp-theme`. A new key creates a tab whose label is resolved through RWML messages.
 *
 * Use rememberSaveable for tab-local drafts. Keep values used by [hasChanges], [onSave]
 * and [onDiscard] in extension-owned observable state, since the tab may be inactive.
 */
@Stable
class SettingsSection(
    val id: String,
    val category: String,
    val order: Int = 0,
    val onCapture: (() -> Unit)? = null,
    val hasChanges: (() -> Boolean)? = null,
    val onSave: (() -> Unit)? = null,
    val onDiscard: (() -> Unit)? = null,
    val content: @Composable () -> Unit,
) {
    init {
        require(id.isNotBlank() && id.length <= 96) { "Invalid settings section id" }
        require(category.isNotBlank() && category.length <= 64) { "Invalid settings category" }
    }
}

/** Registry of Compose settings sections contributed by loaded extensions. */
object SettingsSections {
    private val registrations = MutableStateFlow<List<SettingsSection>>(emptyList())
    val sections: StateFlow<List<SettingsSection>> = registrations.asStateFlow()

    fun register(section: SettingsSection): AutoCloseable {
        registrations.update { active ->
            Collections.unmodifiableList(
                (active.filterNot { it.id == section.id } + section).sortedBy { it.order }
            )
        }
        return AutoCloseable {
            registrations.update { active ->
                if (active.any { it === section }) {
                    Collections.unmodifiableList(active.filterNot { it === section })
                } else {
                    active
                }
            }
        }
    }
}
