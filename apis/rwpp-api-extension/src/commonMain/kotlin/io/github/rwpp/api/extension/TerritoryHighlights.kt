/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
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
