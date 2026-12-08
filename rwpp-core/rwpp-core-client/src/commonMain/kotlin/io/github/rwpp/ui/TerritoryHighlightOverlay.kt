/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.extension.MapOverlayLayer
import io.github.rwpp.api.extension.MapOverlays
import io.github.rwpp.api.extension.TerritoryHighlights
import io.github.rwpp.api.extension.WorldHighlight
import io.github.rwpp.graphics.hudImageFromPixels
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private val TERRITORY_WARNING_FILL = Color(0xffffd400).copy(alpha = 0.24f)

/** Lock-free visibility flag read by the desktop pure-GL territory renderer (zero Compose state overhead). */
internal object TerritoryOverlayVisibility {
    @Volatile
    var visible: Boolean = false
}

internal class CachedWorldGrid(
    val bitmap: ImageBitmap,
    val cellSize: Float,
    val columns: Int,
    val rows: Int,
    val worldAlpha: Float,
)

internal class PrecomputedArea(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val color: Color,
    val onlyWhenPlacing: Boolean,
)

internal class PrecomputedBorder(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val color: Color,
    val onlyWhenPlacing: Boolean,
    val axisAligned: Boolean,
)

internal class CachedWorldOverlayData(
    val grids: List<CachedWorldGrid>,
    val areas: List<PrecomputedArea>,
    val borders: List<PrecomputedBorder>,
    val hasAlwaysVisibleContent: Boolean,
)

internal fun buildCachedWorldOverlayData(layers: Map<String, MapOverlayLayer>): CachedWorldOverlayData {
    if (layers.isEmpty()) return CachedWorldOverlayData(emptyList(), emptyList(), emptyList(), hasAlwaysVisibleContent = false)
    val grids = ArrayList<CachedWorldGrid>(layers.size)
    val areas = ArrayList<PrecomputedArea>()
    val borders = ArrayList<PrecomputedBorder>()
    val colorCache = HashMap<Long, Color>()
    var alwaysVisible = false

    fun cachedColor(argb: Int, alpha: Float): Color {
        val alphaBits = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        val key = (argb.toLong() shl 8) or (alphaBits.toLong() and 0xFFL)
        return colorCache.getOrPut(key) { Color(argb).copy(alpha = alpha.coerceIn(0f, 1f)) }
    }

    fun cachedSolidColor(argb: Int): Color {
        val key = (argb.toLong() shl 8) or 0x100L
        return colorCache.getOrPut(key) { Color(argb) }
    }

    for (layer in layers.values) {
        val grid = layer.minimapGrid
        if (grid != null && grid.worldAlpha > 0f) {
            runCatching { hudImageFromPixels(grid.cellColorsArgb, grid.columns, grid.rows) }.getOrNull()?.let { bmp ->
                grids += CachedWorldGrid(bmp, grid.cellSize, grid.columns, grid.rows, grid.worldAlpha)
                alwaysVisible = true
            }
        }
        for (a in layer.areas) {
            if (!a.onlyWhenPlacing) alwaysVisible = true
            areas += PrecomputedArea(a.left, a.top, a.right, a.bottom, cachedColor(a.colorArgb, a.alpha), a.onlyWhenPlacing)
        }
        for (b in layer.borders) {
            if (!b.onlyWhenPlacing) alwaysVisible = true
            val aligned = abs(b.x1 - b.x2) < 0.01f || abs(b.y1 - b.y2) < 0.01f
            borders += PrecomputedBorder(b.x1, b.y1, b.x2, b.y2, cachedSolidColor(b.colorArgb), b.onlyWhenPlacing, aligned)
        }
    }
    return CachedWorldOverlayData(grids, areas, borders, alwaysVisible)
}

/**
 * Hardware-friendly world renderer for generic [MapOverlays] and legacy [TerritoryHighlights].
 *
 * Uses [WorldCanvas] on desktop so territory rendering runs directly inside the native GL world
 * pass (underneath unit bars and Compose controls) with:
 * - Zero Compose state mutations and zero Compose FBO re-renders during camera zoom/pan.
 * - Zero Skia `Path` / `dashPathEffect` / `StrokeCap.Round` CPU tessellation on zoom.
 * - Single viewport-cropped GPU `drawImage` quad for territory fill + hardware `drawRect` borders.
 */
@Composable
internal fun GameScreen.TerritoryHighlightOverlay(visible: Boolean) {
    if (nativeFastTerritoryOverlay) {
        androidx.compose.runtime.DisposableEffect(visible) {
            TerritoryOverlayVisibility.visible = visible
            onDispose { TerritoryOverlayVisibility.visible = false }
        }
        return
    }
    if (!visible) return
    val legacyRectangles by TerritoryHighlights.highlights.collectAsState()
    val overlayLayers by MapOverlays.layers.collectAsState()
    if (legacyRectangles.isEmpty() && overlayLayers.isEmpty()) return

    val cached = remember(overlayLayers) { buildCachedWorldOverlayData(overlayLayers) }
    val latestCached = rememberUpdatedState(cached)
    val latestLegacy = rememberUpdatedState(legacyRectangles)

    // Only Android (where nativeWorldCanvas == false) needs an update tick to invalidate Compose Canvas.
    val androidDrawTick = remember { mutableLongStateOf(0L) }
    if (!nativeWorldCanvas) {
        OnGameUpdate {
            androidDrawTick.longValue = androidDrawTick.longValue + 1L
        }
    }

    WorldCanvas(
        modifier = Modifier.fillMaxSize(),
        isActive = {
            val data = latestCached.value
            val legacy = latestLegacy.value
            if (data.hasAlwaysVisibleContent) true
            else {
                val placing = GameEngine.getInstance()?.interfaceEngine?.placingBuilding == true
                placing && (legacy.isNotEmpty() || data.areas.isNotEmpty() || data.borders.isNotEmpty())
            }
        },
    ) {
        if (!nativeWorldCanvas) {
            // Read tick in draw phase only on Android fallback to schedule redraws without recomposing.
            androidDrawTick.longValue
        }
        val engine = GameEngine.getInstance() ?: return@WorldCanvas
        drawWorldTerritoryOverlays(engine, latestCached.value, latestLegacy.value)
    }
}

internal fun DrawScope.drawWorldTerritoryOverlays(
    engine: GameEngine,
    cached: CachedWorldOverlayData,
    legacyRectangles: List<WorldHighlight>,
) {
    val sw = engine.screenWidth.takeIf { it > 0f && it.isFinite() } ?: 0f
    val sh = engine.screenHeight.takeIf { it > 0f && it.isFinite() } ?: 0f
    val gw = engine.gameAreaWidth.takeIf { it > 0f && it.isFinite() } ?: sw
    drawWorldTerritoryOverlays(
        zoom = engine.zoomScale,
        placement = engine.interfaceEngine?.placingBuilding == true,
        cameraX = engine.cameraRenderX,
        cameraY = engine.cameraRenderY,
        screenWidth = sw,
        screenHeight = sh,
        gameAreaWidth = gw,
        cached = cached,
        legacyRectangles = legacyRectangles,
    )
}

internal fun DrawScope.drawWorldTerritoryOverlays(
    zoom: Float,
    placement: Boolean,
    cameraX: Float,
    cameraY: Float,
    screenWidth: Float,
    screenHeight: Float,
    gameAreaWidth: Float,
    cached: CachedWorldOverlayData,
    legacyRectangles: List<WorldHighlight>,
) {
    if (!zoom.isFinite() || zoom <= 0f) return
    val hasLegacy = placement && legacyRectangles.isNotEmpty()
    if (!hasLegacy && cached.grids.isEmpty() && cached.areas.isEmpty() && cached.borders.isEmpty()) return

    val sx = if (screenWidth > 0f) size.width / screenWidth else 1f
    val sy = if (screenHeight > 0f) size.height / screenHeight else 1f
    val scaleX = zoom * sx
    val scaleY = zoom * sy
    val clipW = if (screenWidth > 0f && gameAreaWidth in 1f..screenWidth) (gameAreaWidth * sx).coerceIn(0f, size.width) else size.width
    val maxH = size.height
    if (!cameraX.isFinite() || !cameraY.isFinite()) return
    val viewWorldRight = cameraX + clipW / scaleX
    val viewWorldBottom = cameraY + maxH / scaleY

    clipRect(left = 0f, top = 0f, right = clipW, bottom = maxH) {
        // 1. Legacy placement warning rects (pure hardware drawRect, zero Path).
        if (hasLegacy) {
            for (i in legacyRectangles.indices) {
                val rect = legacyRectangles[i]
                val l = ((rect.left - cameraX) * scaleX).coerceAtLeast(0f)
                val t = ((rect.top - cameraY) * scaleY).coerceAtLeast(0f)
                val r = ((rect.right - cameraX) * scaleX).coerceAtMost(clipW)
                val b = ((rect.bottom - cameraY) * scaleY).coerceAtMost(maxH)
                if (r > l && b > t) {
                    drawRect(TERRITORY_WARNING_FILL, Offset(l, t), Size(r - l, b - t))
                }
            }
        }

        // 2. World territory grid tint: single viewport-cropped GPU drawImage quad per layer.
        val grids = cached.grids
        for (i in grids.indices) {
            val g = grids[i]
            val invCell = 1f / g.cellSize
            val srcLeft = floor(cameraX * invCell).toInt().coerceIn(0, g.columns)
            val srcTop = floor(cameraY * invCell).toInt().coerceIn(0, g.rows)
            val srcRight = ceil(viewWorldRight * invCell).toInt().coerceIn(srcLeft, g.columns)
            val srcBottom = ceil(viewWorldBottom * invCell).toInt().coerceIn(srcTop, g.rows)
            val srcW = srcRight - srcLeft
            val srcH = srcBottom - srcTop
            if (srcW <= 0 || srcH <= 0) continue
            val dstLeft = (srcLeft * g.cellSize - cameraX) * scaleX
            val dstTop = (srcTop * g.cellSize - cameraY) * scaleY
            val dstRight = (srcRight * g.cellSize - cameraX) * scaleX
            val dstBottom = (srcBottom * g.cellSize - cameraY) * scaleY
            val dl = dstLeft.roundToInt()
            val dt = dstTop.roundToInt()
            val dr = dstRight.roundToInt()
            val db = dstBottom.roundToInt()
            if (dr <= dl || db <= dt) continue
            drawImage(
                image = g.bitmap,
                srcOffset = IntOffset(srcLeft, srcTop),
                srcSize = IntSize(srcW, srcH),
                dstOffset = IntOffset(dl, dt),
                dstSize = IntSize(dr - dl, db - dt),
                alpha = g.worldAlpha,
                filterQuality = FilterQuality.None,
            )
        }

        // 3. Generic world areas (e.g. yellow no-build rects while placing): viewport-clamped hardware drawRect.
        val areas = cached.areas
        for (i in areas.indices) {
            val a = areas[i]
            if (a.onlyWhenPlacing && !placement) continue
            if (a.right < cameraX || a.left > viewWorldRight || a.bottom < cameraY || a.top > viewWorldBottom) continue
            val l = ((a.left - cameraX) * scaleX).coerceAtLeast(0f)
            val t = ((a.top - cameraY) * scaleY).coerceAtLeast(0f)
            val r = ((a.right - cameraX) * scaleX).coerceAtMost(clipW)
            val b = ((a.bottom - cameraY) * scaleY).coerceAtMost(maxH)
            if (r > l && b > t) {
                drawRect(a.color, Offset(l, t), Size(r - l, b - t))
            }
        }

        // 4. World borders: axis-aligned segments drawn as viewport-clamped hardware drawRect (zero Path/dashEffect).
        val borders = cached.borders
        if (borders.isNotEmpty()) {
            val stroke = (2.2f * zoom * minOf(sx, sy)).coerceIn(1.5f, 4.0f)
            val half = stroke * 0.5f
            val padX = stroke / scaleX
            val padY = stroke / scaleY
            for (i in borders.indices) {
                val seg = borders[i]
                if (seg.onlyWhenPlacing && !placement) continue
                val minWx = if (seg.x1 < seg.x2) seg.x1 else seg.x2
                val maxWx = if (seg.x1 > seg.x2) seg.x1 else seg.x2
                val minWy = if (seg.y1 < seg.y2) seg.y1 else seg.y2
                val maxWy = if (seg.y1 > seg.y2) seg.y1 else seg.y2
                if (maxWx < cameraX - padX || minWx > viewWorldRight + padX ||
                    maxWy < cameraY - padY || minWy > viewWorldBottom + padY
                ) continue
                if (seg.axisAligned) {
                    val l = ((minWx - cameraX) * scaleX - half).coerceAtLeast(0f)
                    val t = ((minWy - cameraY) * scaleY - half).coerceAtLeast(0f)
                    val r = ((maxWx - cameraX) * scaleX + half).coerceAtMost(clipW)
                    val b = ((maxWy - cameraY) * scaleY + half).coerceAtMost(maxH)
                    if (r > l && b > t) {
                        drawRect(seg.color, Offset(l, t), Size(r - l, b - t))
                    }
                } else {
                    drawLine(
                        color = seg.color,
                        start = Offset((seg.x1 - cameraX) * scaleX, (seg.y1 - cameraY) * scaleY),
                        end = Offset((seg.x2 - cameraX) * scaleX, (seg.y2 - cameraY) * scaleY),
                        strokeWidth = stroke,
                        cap = StrokeCap.Butt,
                    )
                }
            }
        }
    }
}
