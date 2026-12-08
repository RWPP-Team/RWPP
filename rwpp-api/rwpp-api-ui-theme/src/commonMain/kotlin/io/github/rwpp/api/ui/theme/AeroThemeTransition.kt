/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Theme switches keep the active screen, so the navigator would not replay its transition.
 * This counter is read by the navigator and advanced by the theme host whenever another
 * color scheme becomes active.
 */
object AeroThemeTransition {
    var generation by mutableIntStateOf(0)
        private set

    private var lastTheme: String? = null

    fun onThemeChanged(name: String) {
        if (lastTheme == null) {
            // The first reported value is the theme the session starts with.
            lastTheme = name
            return
        }
        if (lastTheme == name) return
        lastTheme = name
        generation++
    }
}
