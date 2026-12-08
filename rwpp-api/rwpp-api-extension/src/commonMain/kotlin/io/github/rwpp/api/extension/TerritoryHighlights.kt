/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.extension

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A world-space rectangle an extension wants painted in the game view. */
data class WorldHighlight(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    init {
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite())
        require(right > left && bottom > top)
    }
}

/**
 * World rectangles the standard client paints in yellow while a building placement is armed.
 * Extensions publish only the areas the current player must not build on; the client applies the
 * camera transform and keeps the overlay non-interactive. An empty list removes the overlay.
 */
object TerritoryHighlights {
    private val state = MutableStateFlow<List<WorldHighlight>>(emptyList())
    val highlights: StateFlow<List<WorldHighlight>> = state.asStateFlow()

    fun publish(rectangles: List<WorldHighlight>) {
        state.value = rectangles
    }

    fun clear() = publish(emptyList())
}
