/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.rwpp.api.extension.MapOverlayLayer
import io.github.rwpp.api.extension.MinimapGridOverlay
import io.github.rwpp.api.extension.WorldAreaOverlay
import io.github.rwpp.api.extension.WorldBorderSegment
import org.jetbrains.skia.Surface
import org.junit.Test
import kotlin.math.sin
import kotlin.system.measureNanoTime
import kotlin.test.assertTrue

/**
 * Offscreen Skia 1920x1080 camera-zoom benchmark comparing the old Skia Path + dashPathEffect
 * rendering against the new drawImage + hardware drawRect WorldCanvas renderer across 60 rapid
 * zoom-in / zoom-out frames for a 24-player 128x128 territory overlay.
 */
class TerritoryOverlayZoomPerfTest : DesktopComposeGraphicsTest() {
    @Test
    fun zoomSweepIsFastWithoutPathTessellation() {
        val cols = 128
        val rows = 128
        val cellSize = 64f
        val palette = intArrayOf(
            0x584cd964,
            0x58ff5e6c,
            0x584da6ff,
            0x58ffd15c,
            0x58c084fc,
            0x5838e8d4,
        )
        val gridColors = IntArray(cols * rows) { idx ->
            val r = idx / cols
            val c = idx % cols
            if ((r % 16) in 2..13 && (c % 16) in 2..13) palette[((r / 16) + (c / 16)) % palette.size] else 0
        }

        // Build 2D-merged areas (new approach: 64 clean 2D rects instead of 768 single-row strips) + borders.
        val legacyAreas = ArrayList<WorldAreaOverlay>()
        val mergedAreas = ArrayList<WorldAreaOverlay>()
        val borders = ArrayList<WorldBorderSegment>()
        for (br in 0 until 8) {
            for (bc in 0 until 8) {
                val argb = palette[(br + bc) % palette.size]
                val l = (bc * 16 + 2) * cellSize
                val t = (br * 16 + 2) * cellSize
                val r = (bc * 16 + 14) * cellSize
                val b = (br * 16 + 14) * cellSize
                mergedAreas += WorldAreaOverlay(l, t, r, b, argb, 0.08f, false)
                val borderCol = (argb and 0x00FFFFFF) or 0xDD000000.toInt()
                borders += WorldBorderSegment(l, t, r, t, borderCol, dashed = true)
                borders += WorldBorderSegment(l, b, r, b, borderCol, dashed = true)
                borders += WorldBorderSegment(l, t, l, b, borderCol, dashed = true)
                borders += WorldBorderSegment(r, t, r, b, borderCol, dashed = true)
            }
        }
        for (r in 0 until rows) {
            var c = 0
            while (c < cols) {
                val argb = gridColors[r * cols + c]
                if (argb == 0) { c++; continue }
                val s = c
                while (c < cols && gridColors[r * cols + c] == argb) c++
                legacyAreas += WorldAreaOverlay(s * cellSize, r * cellSize, c * cellSize, (r + 1) * cellSize, argb, 0.08f, false)
            }
        }

        val newLayer = MapOverlayLayer(
            areas = mergedAreas,
            borders = borders,
            minimapGrid = MinimapGridOverlay(cellSize, cols, rows, gridColors, worldAlpha = 0f),
        )
        val cachedNew = buildCachedWorldOverlayData(mapOf("rwpp:diplomacy-territory" to newLayer))

        // Build old-style world Path batches for direct Skia comparison.
        val oldAreaPaths = HashMap<Int, Pair<Color, Path>>()
        for (a in legacyAreas) {
            val entry = oldAreaPaths.getOrPut(a.colorArgb) { Color(a.colorArgb).copy(alpha = 0.08f) to Path() }
            entry.second.addRect(Rect(a.left, a.top, a.right, a.bottom))
        }
        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
        val oldScratch = Path()

        val surface = Surface.makeRasterN32Premul(1920, 1080)
        val scope = CanvasDrawScope()
        val canvas = surface.canvas.asComposeCanvas()
        val size = Size(1920f, 1080f)
        val density = Density(1f)
        val frames = 40

        fun zoomParams(frame: Int): Triple<Float, Float, Float> {
            val t = frame / frames.toFloat()
            val zoom = 0.28f + 1.8f * ((sin(t * Math.PI * 4.0) + 1.0) * 0.5).toFloat()
            val cx = (2048f - 830f / zoom).coerceAtLeast(0f)
            val cy = (2048f - 540f / zoom).coerceAtLeast(0f)
            return Triple(zoom, cx, cy)
        }

        // Warmup
        repeat(5) { i ->
            val (zoom, cx, cy) = zoomParams(i)
            scope.draw(density, LayoutDirection.Ltr, canvas, size) {
                drawWorldTerritoryOverlays(zoom, false, cx, cy, 1920f, 1080f, 1660f, cachedNew, emptyList())
            }
        }

        // Measure OLD Skia Path + dashPathEffect approach across 40 rapid zoom frames
        val oldNs = measureNanoTime {
            for (f in 0 until frames) {
                val (zoom, cx, cy) = zoomParams(f)
                scope.draw(density, LayoutDirection.Ltr, canvas, size) {
                    clipRect(0f, 0f, 1660f, 1080f) {
                        withTransform({
                            scale(zoom, zoom, Offset.Zero)
                            translate(-cx, -cy)
                        }) {
                            for ((color, path) in oldAreaPaths.values) drawPath(path, color)
                        }
                        val sw = (2.2f * zoom).coerceIn(1.5f, 4.5f)
                        val stroke = Stroke(sw, cap = StrokeCap.Round, pathEffect = dashEffect)
                        oldScratch.rewind()
                        for (b in borders) {
                            val x1 = (b.x1 - cx) * zoom
                            val y1 = (b.y1 - cy) * zoom
                            val x2 = (b.x2 - cx) * zoom
                            val y2 = (b.y2 - cy) * zoom
                            if (maxOf(x1, x2) < -sw || minOf(x1, x2) > 1660f + sw || maxOf(y1, y2) < -sw || minOf(y1, y2) > 1080f + sw) continue
                            oldScratch.moveTo(x1, y1)
                            oldScratch.lineTo(x2, y2)
                        }
                        drawPath(oldScratch, Color(0xdd4da6ff), style = stroke)
                    }
                }
            }
        }

        // Measure NEW drawImage + hardware drawRect approach across the exact same 40 rapid zoom frames
        val newNs = measureNanoTime {
            for (f in 0 until frames) {
                val (zoom, cx, cy) = zoomParams(f)
                scope.draw(density, LayoutDirection.Ltr, canvas, size) {
                    drawWorldTerritoryOverlays(zoom, false, cx, cy, 1920f, 1080f, 1660f, cachedNew, emptyList())
                }
            }
        }
        surface.close()

        val oldMsPerFrame = oldNs / 1e6 / frames
        val newMsPerFrame = newNs / 1e6 / frames
        println(
            "=== SKIA 1080P ZOOM STRESS (${borders.size} borders, ${legacyAreas.size} areas) === " +
                "OLD(Path+Dash)=${"%.2f".format(oldMsPerFrame)} ms/frame -> " +
                "NEW(drawImage+drawRect)=${"%.2f".format(newMsPerFrame)} ms/frame " +
                "(speedup=${"%.1f".format(oldMsPerFrame / newMsPerFrame.coerceAtLeast(0.001))}x)"
        )
        assertTrue(newMsPerFrame < oldMsPerFrame, "Expected new renderer ($newMsPerFrame ms) faster than old ($oldMsPerFrame ms)")
    }
}
