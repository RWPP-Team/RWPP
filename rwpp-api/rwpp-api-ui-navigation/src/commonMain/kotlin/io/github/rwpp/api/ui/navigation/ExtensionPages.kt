/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * A full-screen page contributed by a UI extension and listed in the main menu's extension panel.
 *
 * [title] is evaluated during composition so extensions can return localized text. [subtitle] is
 * a fixed decorative label. [content] renders the whole page; call `close` to return to the menu.
 */
@Stable
class ExtensionPage(
    val id: String,
    val title: () -> String,
    val subtitle: String = "EXTENSION",
    val icon: ImageVector? = null,
    val accentColor: Color? = null,
    val pausesBackground: Boolean = false,
    val content: @Composable (close: () -> Unit) -> Unit,
) {
    init {
        require(id.isNotBlank() && id.length <= 96) { "Invalid extension page id" }
    }
}

/** Registry of extension pages shown by the RWPP main menu. */
object ExtensionPages {
    private val registrations = MutableStateFlow<List<ExtensionPage>>(emptyList())
    val pages: StateFlow<List<ExtensionPage>> = registrations.asStateFlow()

    /**
     * Registers [page]. Close the returned handle when the owning extension unloads, for example
     * through `ExtensionContext.own`, so the menu entry and any open page are removed.
     */
    fun register(page: ExtensionPage): AutoCloseable {
        registrations.update { active ->
            check(active.none { it.id == page.id }) { "Extension page already registered: ${page.id}" }
            Collections.unmodifiableList(active + page)
        }
        return AutoCloseable {
            registrations.update { active ->
                if (active.any { it === page }) Collections.unmodifiableList(active.filterNot { it === page }) else active
            }
        }
    }

    fun find(id: String): ExtensionPage? = registrations.value.firstOrNull { it.id == id }
}

/**
 * Contextual action contributed by an extension to the in-game Esc / pause menu (for example,
 * returning from a live Map Editor playtest back into the Map Editor).
 */
@Stable
class PauseMenuAction(
    val id: String,
    val title: () -> String,
    val subtitle: String = "EXTENSION",
    val accentColor: Color? = null,
    val isDanger: Boolean = false,
    val onClick: () -> Unit,
) {
    init {
        require(id.isNotBlank() && id.length <= 96) { "Invalid pause menu action id" }
    }
}

/** Registry of contextual in-game Esc / pause menu actions contributed by extensions. */
object PauseMenuActions {
    private val registrations = MutableStateFlow<List<PauseMenuAction>>(emptyList())
    val actions: StateFlow<List<PauseMenuAction>> = registrations.asStateFlow()

    fun register(action: PauseMenuAction): AutoCloseable {
        registrations.update { active ->
            Collections.unmodifiableList(active.filterNot { it.id == action.id } + action)
        }
        return AutoCloseable {
            registrations.update { active ->
                if (active.any { it === action }) Collections.unmodifiableList(active.filterNot { it === action }) else active
            }
        }
    }
}
