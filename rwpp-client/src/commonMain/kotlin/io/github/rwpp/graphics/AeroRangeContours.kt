/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.graphics

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import kotlin.math.max

internal data class AeroRangeOwnership(val group: Int, val color: Color)

internal fun aeroRangeOwnership(
    playerId: Int,
    allyTeam: Int,
    playerColor: Color,
    useTeamColors: Boolean
): AeroRangeOwnership {
    if (!useTeamColors) return AeroRangeOwnership(playerId, playerColor)
    // lookupTeamColor indexes a fixed palette. A negative team id must not reach it as a
    // negative index, and ids beyond the palette wrap in the same way as the native HUD.
    val colorIndex = ((allyTeam % 10) + 10) % 10
    return AeroRangeOwnership(allyTeam, Color(com.corrodinggames.rts.game.Team.lookupTeamColor(colorIndex)))
}

/** One circular range in world coordinates. Ranges of different kinds never merge. */
internal data class AeroRangeCircle(
    val center: Offset,
    val radius: Float,
    val team: Int,
    val color: Color,
    val kind: String = "attack",
)

/** The circles that are composited into one opaque mask before tinting. */
internal data class AeroRangeGroup(
    val team: Int,
    val kind: String,
    val color: Color,
    val circles: List<AeroRangeCircle>,
)

/**
 * The engine treats a build range above this value as unlimited
 * (InterfaceEngine.handleBuildingPlacement and OrderableUnit.processBuildWaypoint).
 * Such a range has no visible arc. Expanding it into screen-space geometry instead
 * overflows the path tessellator and paints a solid team-coloured block over the canvas.
 */
internal const val AERO_RANGE_MAX_WORLD_RADIUS = 800_000f

/**
 * A projected radius may never exceed this multiple of the longer viewport edge.
 * A radius beyond it has no visible arc inside the viewport, but its screen-space oval still has
 * to be tessellated. GPU path tessellators have different coordinate and atlas limits, so such
 * geometry is the source of the solid team-coloured blocks reported on some JVM machines.
 * Reject it instead of handing an oversized path to the driver.
 */
internal const val AERO_RANGE_MAX_PROJECTED_RADIUS_FACTOR = 8f

/**
 * Filters invalid circles and groups the remaining samples. Every platform draws the
 * groups as ordinary Compose vector geometry, so overlaps do not accumulate alpha and
 * only the outside of the combined mask receives an outline.
 */
internal class AeroRangeGroupBuilder {
    private val groups = LinkedHashMap<Pair<Int, String>, MutableList<AeroRangeCircle>>()

    fun add(circle: AeroRangeCircle) {
        if (!circle.hasUsableBounds()) return
        groups.getOrPut(circle.team to circle.kind) { ArrayList() }.add(circle)
    }

    fun build(): List<AeroRangeGroup> = groups.map { (key, values) ->
        AeroRangeGroup(key.first, key.second, values.first().color, values.toList())
    }
}

internal fun buildAeroRangeGroups(circles: List<AeroRangeCircle>): List<AeroRangeGroup> {
    val builder = AeroRangeGroupBuilder()
    for (circle in circles) builder.add(circle)
    return builder.build()
}

/** Keep range metadata sampled cheaply while following its native owner every HUD frame. */
internal class AeroRangeTracker<T> {
    private val samples = ArrayList<Pair<T, AeroRangeCircle>>()
    private var cachedSamples: List<Pair<T, AeroRangeCircle>> = emptyList()
    private var dirty = false

    fun clear() {
        if (samples.isNotEmpty()) {
            samples.clear()
            dirty = true
        }
    }

    fun snapshot(): List<Pair<T, AeroRangeCircle>> {
        if (dirty) {
            if (cachedSamples != samples) cachedSamples = samples.toList()
            dirty = false
        }
        return cachedSamples
    }

    fun add(owner: T, circle: AeroRangeCircle) {
        samples += owner to circle
        dirty = true
    }

    fun frame(centerOf: (T) -> Offset?): List<AeroRangeGroup> {
        val builder = AeroRangeGroupBuilder()
        for ((owner, circle) in samples) {
            val center = centerOf(owner) ?: continue
            builder.add(circle.copy(center = center))
        }
        return builder.build()
    }
}

internal data class AeroRangeContour(val path: Path, val color: Color)

internal fun DrawScope.drawAeroRangePaths(contours: List<AeroRangeContour>, strokeWidth: Float, alpha: Float) {
    val stroke = Stroke(strokeWidth)
    for ((path, color) in contours) {
        drawPath(path, color.copy(alpha = 0.025f))
        drawPath(path, color.copy(alpha = color.alpha * alpha), style = stroke)
    }
}

internal expect class AeroRangeLayer() {
    fun draw(scope: DrawScope, contours: List<AeroRangeContour>, dx: Float, dy: Float, stroke: Float, alpha: Float): Boolean
    fun clear()
}

/** Exact vector unions cached across stationary frames and short pans. */
internal class AeroRangeContourRenderer(private val layer: AeroRangeLayer? = null) {
    private data class Shape(val path: Path, val bounds: Rect)

    private var source: List<AeroRangeGroup> = emptyList()
    private var projection = Offset.Zero
    private var viewport = Size.Zero
    private var anchor = Offset.Zero
    private var contours: List<AeroRangeContour> = emptyList()

    fun clear() {
        source = emptyList()
        contours = emptyList()
        layer?.clear()
    }

    fun draw(
        scope: DrawScope, groups: List<AeroRangeGroup>, camera: Offset, zoom: Float,
        worldWidth: Float, worldHeight: Float, detailed: Boolean,
    ) = with(scope) {
        if (!(zoom > 0f) || !zoom.isFinite() || !(worldWidth > 0f) || !worldWidth.isFinite() ||
            !(worldHeight > 0f) || !worldHeight.isFinite()
        ) return
        drawProjected(this, groups, camera, Offset(zoom * size.width / worldWidth, zoom * size.height / worldHeight), detailed)
    }

    fun drawProjected(
        scope: DrawScope, groups: List<AeroRangeGroup>, camera: Offset, scale: Offset, detailed: Boolean,
    ) = with(scope) {
        if (groups.isEmpty()) {
            if (source.isNotEmpty()) clear()
            return
        }
        if (size.width <= 0f || size.height <= 0f || !camera.x.isFinite() || !camera.y.isFinite() ||
            !scale.x.isFinite() || !scale.y.isFinite() || scale.x <= 0f || scale.y <= 0f
        ) return
        val marginX = size.width * 0.5f
        val marginY = size.height * 0.5f
        var dx = (anchor.x - camera.x) * scale.x
        var dy = (anchor.y - camera.y) * scale.y
        if (source !== groups || projection != scale || viewport != size ||
            kotlin.math.abs(dx) >= marginX || kotlin.math.abs(dy) >= marginY
        ) {
            val paddedView = Rect(-marginX, -marginY, size.width + marginX, size.height + marginY)
            val maxRadius = max(size.width, size.height) * AERO_RANGE_MAX_PROJECTED_RADIUS_FACTOR
            contours = groups.mapNotNull { group ->
                val path = buildContour(group.circles, paddedView, camera, scale, maxRadius)
                path?.let { AeroRangeContour(it, group.color) }
            }
            source = groups
            projection = scale
            viewport = size
            anchor = camera
            dx = 0f
            dy = 0f
        }
        if (contours.isEmpty()) return
        val stroke = if (detailed) 1.4.dp.toPx() else 1.dp.toPx()
        val alpha = if (detailed) 0.8f else 0.76f
        clipRect {
            if (layer?.draw(this, contours, dx, dy, stroke, alpha) == true) return@clipRect
            translate(dx, dy) {
                drawAeroRangePaths(contours, stroke, alpha)
            }
        }
    }

    private fun buildContour(
        circles: List<AeroRangeCircle>, view: Rect, camera: Offset, scale: Offset, maxRadius: Float,
    ): Path? {
        val ovals = ArrayList<AeroProjectedRange>()
        val seen = HashSet<Rect>()
        for (circle in circles) {
            if (!circle.hasUsableBounds()) continue
            val rx = circle.radius * scale.x
            val ry = circle.radius * scale.y
            if (rx > maxRadius || ry > maxRadius || rx <= 0f || ry <= 0f) continue
            val x = (circle.center.x - camera.x) * scale.x
            val y = (circle.center.y - camera.y) * scale.y
            val bounds = Rect(x - rx, y - ry, x + rx, y + ry)
            if (bounds.left.isFinite() && bounds.top.isFinite() && bounds.right.isFinite() &&
                bounds.bottom.isFinite() && view.overlaps(bounds) && seen.add(bounds)
            ) ovals += AeroProjectedRange(circle.center, circle.radius, bounds)
        }
        if (ovals.isEmpty()) return null
        aeroExposedRangeContour(ovals)?.let { return it }
        // Combine nearby ovals first, then merge balanced subtrees instead of unioning every
        // circle with an ever-growing contour when intersections cannot be joined unambiguously.
        val horizontal = view.width >= view.height
        ovals.sortBy { if (horizontal) it.center.x else it.center.y }
        return merge(ovals, 0, ovals.size).path
    }

    private fun merge(ovals: List<AeroProjectedRange>, from: Int, until: Int): Shape {
        if (until - from == 1) {
            val bounds = ovals[from].bounds
            return Shape(Path().apply { addOval(bounds) }, bounds)
        }
        val mid = (from + until) / 2
        val a = merge(ovals, from, mid)
        val b = merge(ovals, mid, until)
        val path = if (!a.bounds.overlaps(b.bounds)) {
            a.path.apply { addPath(b.path) }
        } else Path.combine(PathOperation.Union, a.path, b.path)
        val bounds = Rect(
            minOf(a.bounds.left, b.bounds.left), minOf(a.bounds.top, b.bounds.top),
            maxOf(a.bounds.right, b.bounds.right), maxOf(a.bounds.bottom, b.bounds.bottom),
        )
        return Shape(path, bounds)
    }
}

@Suppress("UNUSED_PARAMETER")
internal fun DrawScope.drawAeroRangeGroupMask(
    group: AeroRangeGroup, camera: Offset, worldToScreen: Offset, worldPerPixel: Offset, phase: Float, detailed: Boolean,
) = AeroRangeContourRenderer().drawProjected(this, listOf(group), camera, worldToScreen, detailed)

@Suppress("UNUSED_PARAMETER")
internal fun DrawScope.drawAeroRangeContours(
    groups: List<AeroRangeGroup>, camera: Offset, zoom: Float, worldWidth: Float, worldHeight: Float, phase: Float,
    detailed: Boolean,
) = AeroRangeContourRenderer().draw(this, groups, camera, zoom, worldWidth, worldHeight, detailed)

/** Reject unlimited radii before they reach either the update-phase or render-phase cache. */
internal fun AeroRangeCircle.hasUsableBounds(): Boolean {
    return !(!center.x.isFinite() || !center.y.isFinite() || !radius.isFinite() ||
            radius <= 0f || radius > AERO_RANGE_MAX_WORLD_RADIUS) && (center.x - radius).isFinite() && (center.x + radius).isFinite() &&
            (center.y - radius).isFinite() && (center.y + radius).isFinite()
}
