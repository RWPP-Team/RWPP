/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.core

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize

fun hudTooltipPosition(anchor: IntRect, window: IntSize, content: IntSize, gap: Int): IntOffset {
    val left = anchor.left - content.width - gap
    val x = if (left >= 0) left else anchor.right + gap
    return IntOffset(
        x.coerceIn(0, (window.width - content.width).coerceAtLeast(0)),
        anchor.top.coerceIn(0, (window.height - content.height).coerceAtLeast(0))
    )
}

