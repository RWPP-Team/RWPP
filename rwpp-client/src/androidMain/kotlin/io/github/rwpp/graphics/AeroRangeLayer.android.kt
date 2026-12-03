package io.github.rwpp.graphics

import androidx.compose.ui.graphics.drawscope.DrawScope

internal actual class AeroRangeLayer actual constructor() {
    actual fun draw(
        scope: DrawScope, contours: List<AeroRangeContour>, dx: Float, dy: Float, stroke: Float, alpha: Float,
    ): Boolean = false

    actual fun clear() = Unit
}
