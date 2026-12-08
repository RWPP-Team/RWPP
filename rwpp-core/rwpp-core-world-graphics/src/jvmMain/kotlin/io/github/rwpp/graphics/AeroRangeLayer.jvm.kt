/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphics

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.toArgb
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import kotlin.math.ceil
import kotlin.math.floor

/** Cache exact range pixels, using one alpha byte per pixel for a single team colour. */
actual class AeroRangeLayer actual constructor() {
    private val layerScope = CanvasDrawScope()
    private var surface: Surface? = null
    private var image: Image? = null
    private var tint: Paint? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var surfaceIsMask = false
    private var alphaMaskSupported = true
    private var source: List<AeroRangeContour>? = null
    private var viewport = Size.Zero
    private var left = 0
    private var top = 0
    private var lastX = 0f
    private var lastY = 0f
    private var lastStroke = 0f
    private var lastAlpha = 0f
    private var fullBoundsCached = false

    actual fun draw(
        scope: DrawScope, contours: List<AeroRangeContour>, dx: Float, dy: Float, stroke: Float, alpha: Float,
    ): Boolean {
        val canvas = scope.drawContext.canvas.skiaCanvas
        if (canvas.recordingContext == null) return false
        val sameContours = source === contours && viewport == scope.size && stroke == lastStroke && alpha == lastAlpha
        val moveX = dx - lastX
        val moveY = dy - lastY
        // An integral screen translation of an unclipped layer preserves its exact pixel coverage.
        if (sameContours && (moveX == 0f && moveY == 0f ||
                fullBoundsCached && moveX == moveX.toInt().toFloat() && moveY == moveY.toInt().toFloat())
        ) {
            image?.let { canvas.drawImage(it, left + moveX, top + moveY, tint.takeIf { surfaceIsMask }) }
            return true
        }
        source = null
        image?.close()
        image = null
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for ((path) in contours) {
            val bounds = path.getBounds()
            minX = minOf(minX, bounds.left)
            minY = minOf(minY, bounds.top)
            maxX = maxOf(maxX, bounds.right)
            maxY = maxOf(maxY, bounds.bottom)
        }
        val padding = stroke * 2f + 1f
        val paddedLeft = minX + dx - padding
        val paddedTop = minY + dy - padding
        val paddedRight = maxX + dx + padding
        val paddedBottom = maxY + dy + padding
        left = floor(paddedLeft).toInt().coerceAtLeast(0)
        top = floor(paddedTop).toInt().coerceAtLeast(0)
        val width = ceil(paddedRight.coerceAtMost(scope.size.width)).toInt() - left
        val height = ceil(paddedBottom.coerceAtMost(scope.size.height)).toInt() - top
        if (width <= 0 || height <= 0) return true

        val color = contours.first().color.copy(alpha = 1f)
        val useMask = alphaMaskSupported && contours.all { it.color.copy(alpha = 1f) == color }
        if (!prepareSurface(width, height, useMask)) return false
        val target = surface ?: return false
        val layerCanvas = target.canvas
        layerCanvas.clear(0)
        layerScope.draw(scope, scope.layoutDirection, layerCanvas.asComposeCanvas(), Size(width.toFloat(), height.toFloat())) {
            translate(dx - left, dy - top) { drawAeroRangePaths(contours, stroke, alpha) }
        }
        source = contours
        viewport = scope.size
        lastX = dx
        lastY = dy
        lastStroke = stroke
        lastAlpha = alpha
        fullBoundsCached = paddedLeft >= 0f && paddedTop >= 0f && paddedRight <= scope.size.width &&
            paddedBottom <= scope.size.height
        image = target.makeImageSnapshot()
        if (surfaceIsMask) {
            val paint = tint ?: Paint().also { tint = it }
            paint.color = color.toArgb()
        }
        canvas.drawImage(image ?: return false, left.toFloat(), top.toFloat(), tint.takeIf { surfaceIsMask })
        return true
    }

    private fun prepareSurface(width: Int, height: Int, useMask: Boolean): Boolean {
        if (surface != null && surfaceWidth >= width && surfaceHeight >= height && surfaceIsMask == useMask) return true
        val newWidth = (width + 31) / 32 * 32
        val newHeight = (height + 31) / 32 * 32
        val mask = if (useMask) runCatching {
            Surface.makeRaster(ImageInfo(newWidth, newHeight, ColorType.ALPHA_8, ColorAlphaType.PREMUL))
        }.getOrNull() else null
        if (useMask && mask == null) alphaMaskSupported = false
        val replacement = mask ?: runCatching { Surface.makeRasterN32Premul(newWidth, newHeight) }.getOrNull()
            ?: return false
        surface?.close()
        surface = replacement
        surfaceWidth = newWidth
        surfaceHeight = newHeight
        surfaceIsMask = mask != null
        return true
    }

    actual fun clear() {
        image?.close()
        image = null
        surface?.close()
        surface = null
        tint?.close()
        tint = null
        source = null
    }
}
