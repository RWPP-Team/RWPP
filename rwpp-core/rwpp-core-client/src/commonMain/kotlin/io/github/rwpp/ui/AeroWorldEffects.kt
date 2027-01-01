/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.game.hud.aeroDamageLabel
import io.github.rwpp.game.replay.AeroReplayControlsState
import io.github.rwpp.game.units.comp.EntityRangeUnitComp
import io.github.rwpp.graphics.*
import io.github.rwpp.logic.hud.GameUiPauseState
import org.koin.compose.koinInject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Passive overlay: Compose owns presentation state and drawing; native sampling stays in graphics. */
@Composable
internal fun GameScreen.AeroWorldEffects() {
    AeroOrderClickEffects()
    val settings = koinInject<Settings>()
    val accent = MaterialTheme.colorScheme.primary
    val productionPausedLabel = readI18n("rwpp.hud.production.paused")
    val productionWaitingLabel = readI18n("rwpp.hud.production.waiting")
    var snapshot by remember { mutableStateOf(WorldVisuals()) }
    // On desktop, WorldCanvas draws directly via DesktopWorldCanvases without Compose composition.
    // Keep the sampler's previous snapshot outside Compose state so idle HUD ticks never recompose.
    val desktopSnapshot = remember { arrayOf(WorldVisuals()) }
    val presentation = remember { AeroWorldPresentation() }
    DisposableEffect(presentation) {
        val registration = NativeWorldPresentation.register(presentation)
        onDispose { registration.close() }
    }
    val rangeSettings = remember { appKoin.get<EntityRangeUnitComp>() }
    val sampler = remember(presentation, rangeSettings) {
        AeroWorldEffectsSampler(rangeSettings, presentation)
    }
    OnGameUpdate {
        val previous = if (nativeWorldCanvas) desktopSnapshot[0] else snapshot
        val next = sampler.sampleFrame(
            currentSnapshot = previous,
            settings = settings,
            selectedUnits = selectedUnits,
            accent = accent,
            productionPausedLabel = productionPausedLabel,
            productionWaitingLabel = productionWaitingLabel,
            hoverAllowed = !CommandPointer.inPanel &&
                    !GameUiPauseState.blocked && !isShowSendMessageDialog,
            showAllReplayOrders = AeroReplayControlsState.showAllUnitOrders
        )
        if (nativeWorldCanvas) {
            desktopSnapshot[0] = next
        } else if (next != snapshot) {
            snapshot = next
        }
    }
    val empty = remember { WorldVisuals() }
    AeroWorldEffectSurface(
        if (nativeWorldCanvas) empty else snapshot,
        presentation = presentation.frame,
    )
}

@Composable
internal fun AeroWorldEffectSurface(
    snapshot: WorldVisuals, modifier: Modifier = Modifier,
    presentation: State<WorldVisuals?>? = null,
) {
    val text = rememberTextMeasurer(cacheSize = 256)
    val accent = MaterialTheme.colorScheme.primary
    val density = androidx.compose.ui.platform.LocalDensity.current
    val brackets = remember { AeroSelectionBracketBatch() }
    val bars = remember { AeroUnitBarBatch() }
    val ranges = remember { AeroRangeContourRenderer(AeroRangeLayer()) }
    val orderBatch = remember(text, density) { AeroOrderBatch(text) }
    val rangeShader = remember(orderBatch, accent) { WorldRangeShaderBinding(orderBatch, accent) }
    val latestFrame = rememberUpdatedState { presentation?.value ?: snapshot }
    DisposableEffect(ranges, rangeShader, density) {
        val binding = rangeShader.register(density) { latestFrame.value() }
        onDispose { binding.close(); ranges.clear() }
    }
    val groupNumbers = remember(text, density) { AeroUnitGroupNumbers(text) }
    val orderPath = remember { Path() }
    val orderStroke = remember(density) { Stroke(with(density) { 1.5.dp.toPx() }) }
    val stepLabels = remember(text, density) { arrayOfNulls<androidx.compose.ui.text.TextLayoutResult>(32) }
    val stepStyle = remember { TextStyle(fontSize = 10.sp) }
    val damageStyle = remember(density) {
        TextStyle(
            color = Color(0xffffc18b), fontSize = 13.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            shadow = androidx.compose.ui.graphics.Shadow(
                Color.Black.copy(alpha = 0.8f),
                Offset(0f, with(density) { 1.dp.toPx() }), with(density) { 2.dp.toPx() })
        )
    }
    WorldCanvas(modifier.fillMaxSize(), isActive = {
        val frame = presentation?.value ?: snapshot
        !rangeShader.drewSimpleEffects(frame) && (frame.hasWorldCanvasEffectsBesidesRanges ||
                frame.ranges.isNotEmpty() && !rangeShader.drew(frame))
    }) {
        // Observe the native render-phase snapshot in draw, so HUD re-layout/recomposition
        // cannot pin world-space effects to an old update-phase camera while panning.
        val frame = presentation?.value ?: snapshot
        if (!frame.width.isFinite() || frame.width <= 0f ||
            !frame.height.isFinite() || frame.height <= 0f ||
            !frame.zoom.isFinite() || frame.zoom <= 0f ||
            !frame.camera.x.isFinite() || !frame.camera.y.isFinite()
        ) return@WorldCanvas
        val sx = size.width / frame.width
        val sy = size.height / frame.height
        // A modded preview unit can report an unlimited build or attack range. Projecting that
        // value produces geometry far outside the Skia path range, which the GPU tessellates
        // into a solid team-coloured arc or wedge. Every overlay rectangle, radius and offset
        // therefore has to stay inside a bounded multiple of the viewport.
        val maxScreenExtent = max(size.width, size.height) * 4f
        fun finite(value: Float) = value.isFinite() && abs(value) <= maxScreenExtent
        val viewCenter = frame.camera + Offset(frame.width / (2f * frame.zoom), frame.height / (2f * frame.zoom))
        fun projectRaw(point: Offset) = Offset(
            (point.x - frame.camera.x) * frame.zoom * sx,
            (point.y - frame.camera.y) * frame.zoom * sy
        )
        fun project(point: Offset) = projectRaw(frame.mapPeriods.imageNear(point, viewCenter))
        val seamMargin = 32.dp.toPx() / frame.zoom
        val worldView = Rect(frame.camera.x - seamMargin, frame.camera.y - seamMargin,
            frame.camera.x + frame.width / frame.zoom + seamMargin,
            frame.camera.y + frame.height / frame.zoom + seamMargin)
        if (!rangeShader.drew(frame)) {
            ranges.draw(this, frame.ranges, frame.camera, frame.zoom, frame.width, frame.height, frame.detailedRangeStyle)
        }
        if (frame.collisionBounds.isNotEmpty()) {
            val color = Color(0xdcffd24b)
            val stroke = Stroke(1.5.dp.toPx())
            frame.collisionBounds.forEach { bounds ->
                val center = project(bounds.center)
                val radius = bounds.radius * frame.zoom * min(sx, sy)
                if (finite(center.x) && finite(center.y) && finite(radius) && radius > 0f) {
                    drawCircle(color, radius, center, style = stroke)
                }
                bounds.footprint?.let { footprint ->
                    val topLeft = project(footprint.topLeft)
                    val bottomRight = project(footprint.bottomRight)
                    val width = bottomRight.x - topLeft.x
                    val height = bottomRight.y - topLeft.y
                    if (finite(topLeft.x) && finite(topLeft.y) && finite(width) && finite(height) &&
                        width > 0f && height > 0f
                    ) drawRect(color, topLeft, Size(width, height), style = stroke)
                }
            }
        }
        if (frame.targetLines.isNotEmpty()) {
            val viewport = Rect(Offset.Zero, size)
            frame.targetLines.forEach { (origin, target) ->
                frame.mapPeriods.forEachSegment(origin, target, worldView) { originImage, targetImage ->
                    val from = projectRaw(originImage)
                    val to = projectRaw(targetImage)
                    if (finite(from.x) && finite(from.y) && finite(to.x) && finite(to.y)) {
                        clipAeroSegment(from, to, viewport)?.let { (start, end) ->
                            drawLine(Color(0xccff775c), start, end, 1.5.dp.toPx())
                        }
                    }
                }
            }
        }
        val orders = if (rangeShader.drewOrders(frame)) emptyList() else if (!frame.mapPeriods.active) frame.orders else buildList {
            for (order in frame.orders) frame.mapPeriods.forEachSegment(order.from, order.to, worldView) { from, to ->
                val shift = to - order.to
                add(order.copy(from = from, to = to, grid = order.grid?.let { grid ->
                    grid.copy(left = grid.left + shift.x, right = grid.right + shift.x,
                        top = grid.top + shift.y, bottom = grid.bottom + shift.y)
                }))
            }
        }
        val batchOrders = nativeWorldCanvas && orders.size >= 128
        fun drawVectorOrder(
            order: AeroOrder, from: Offset, end: Offset, to: Offset, delta: Offset, direction: Offset,
            normal: Offset, viewport: Rect, color: Color, width: Float, steps: Int,
        ) {
            drawLine(color.copy(alpha = 0.12f), from, end, width * 3f)
            drawLine(color.copy(alpha = 0.35f), from, end, 1.dp.toPx())
            val chevronDir = if (order.kind == AeroOrderKind.REVERSE_MOVE) -direction else direction
            if (steps > 0) {
                // Each chevron is a separate contour. Submit one stroke per segment instead
                // of allocating and drawing a native path for every arrow on every frame.
                orderPath.reset()
                val arrow = max(5.dp.toPx(), width * 1.5f)
                val tail = chevronDir * arrow
                val wing = normal * (arrow * 0.65f)
                repeat(steps) { i ->
                    val point = from + delta * ((i + frame.phase) / steps)
                    val base = point - tail
                    orderPath.moveTo(base.x + wing.x, base.y + wing.y)
                    orderPath.lineTo(point.x, point.y)
                    orderPath.lineTo(base.x - wing.x, base.y - wing.y)
                }
                drawPath(orderPath, color.copy(alpha = 0.85f), style = orderStroke)
            }
            val marker = 6.dp.toPx()
            if (viewport.contains(to)) when (order.kind) {
                AeroOrderKind.PATROL -> {
                    drawCircle(color, marker, to, style = orderStroke)
                    drawCircle(color, marker * 0.35f, to)
                }
                AeroOrderKind.RALLY -> {
                    val path = orderPath.apply {
                        reset()
                        moveTo(to.x, to.y + marker); lineTo(to.x, to.y - marker * 1.6f)
                        lineTo(to.x + marker * 1.5f, to.y - marker * 0.8f); lineTo(to.x, to.y)
                    }
                    drawPath(path, color, style = orderStroke)
                    drawLine(color, to + Offset(-marker, marker), to + Offset(marker, marker), 1.dp.toPx())
                }

                AeroOrderKind.BUILD -> {
                    val grid = order.grid
                    if (grid != null) {
                        // Draw over the native green squares with the same world-space bounds,
                        // keeping one Aero outline per tile.
                        val topLeft = projectRaw(Offset(grid.left, grid.top))
                        val bottomRight = projectRaw(Offset(grid.right, grid.bottom))
                        if (!finite(topLeft.x) || !finite(topLeft.y) ||
                            !finite(bottomRight.x) || !finite(bottomRight.y)
                        ) return
                        val origin = Offset(min(topLeft.x, bottomRight.x), min(topLeft.y, bottomRight.y))
                        val extent = Size(
                            abs(bottomRight.x - topLeft.x).coerceAtMost(maxScreenExtent),
                            abs(bottomRight.y - topLeft.y).coerceAtMost(maxScreenExtent)
                        )
                        drawRect(color.copy(alpha = 0.08f), origin, extent)
                        drawRect(
                            color, origin, extent, style = Stroke(
                                1.3.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(
                                    floatArrayOf(6.dp.toPx(), 3.dp.toPx()),
                                    frame.phase * 18.dp.toPx()
                                )
                            )
                        )
                        val stepX = grid.stepX * frame.zoom * sx
                        val stepY = grid.stepY * frame.zoom * sy
                        if (stepX > 1f) {
                            var x = origin.x + stepX
                            while (x < origin.x + extent.width - 1f) {
                                drawLine(
                                    color.copy(alpha = 0.45f), Offset(x, origin.y),
                                    Offset(x, origin.y + extent.height), 1.dp.toPx()
                                )
                                x += stepX
                            }
                        }
                        if (stepY > 1f) {
                            var y = origin.y + stepY
                            while (y < origin.y + extent.height - 1f) {
                                drawLine(
                                    color.copy(alpha = 0.45f), Offset(origin.x, y),
                                    Offset(origin.x + extent.width, y), 1.dp.toPx()
                                )
                                y += stepY
                            }
                        }
                        if (order.progress >= 0) drawRect(
                            color,
                            origin + Offset(0f, extent.height + 3.dp.toPx()),
                            Size(extent.width * order.progress, 2.dp.toPx())
                        )
                    } else {
                        val rawRadius = order.radius * frame.zoom * min(sx, sy)
                        if (!rawRadius.isFinite()) return
                        val r = rawRadius.coerceIn(8.dp.toPx(), maxScreenExtent)
                        val extent = Size(r * 2f, r * 2f)
                        drawRect(color.copy(alpha = 0.08f), to - Offset(r, r), extent)
                        drawRect(
                            color, to - Offset(r, r), extent, style = Stroke(
                                1.3.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(
                                    floatArrayOf(6.dp.toPx(), 3.dp.toPx()),
                                    frame.phase * 18.dp.toPx()
                                )
                            )
                        )
                        if (order.progress >= 0) drawRect(
                            color,
                            to + Offset(-r, r + 3.dp.toPx()),
                            Size(r * 2 * order.progress, 2.dp.toPx())
                        )
                    }
                }

                AeroOrderKind.GUARD -> {
                    val path = orderPath.apply {
                        reset()
                        moveTo(to.x - marker, to.y - marker); lineTo(to.x + marker, to.y - marker)
                        lineTo(to.x + marker * 0.8f, to.y + marker * 0.3f); lineTo(to.x, to.y + marker)
                        lineTo(to.x - marker * 0.8f, to.y + marker * 0.3f); close()
                    }
                    drawPath(path, color, style = orderStroke)
                }

                AeroOrderKind.REPAIR, AeroOrderKind.RECLAIM -> {
                    drawLine(color, to - Offset(marker, 0f), to + Offset(marker, 0f), 2.dp.toPx())
                    if (order.kind == AeroOrderKind.REPAIR) drawLine(
                        color,
                        to - Offset(0f, marker),
                        to + Offset(0f, marker),
                        2.dp.toPx()
                    )
                }

                AeroOrderKind.REVERSE_MOVE -> {
                    val outer = if (order.preview) marker * 1.75f else marker * 1.35f
                    drawCircle(color.copy(alpha = 0.14f), outer, to)
                    drawCircle(color, outer, to, style = Stroke(1.5.dp.toPx()))
                    val path = orderPath.apply {
                        reset()
                        moveTo(to.x, to.y - marker); lineTo(to.x + marker, to.y)
                        lineTo(to.x, to.y + marker); lineTo(to.x - marker, to.y); close()
                    }
                    drawPath(path, color, style = orderStroke)
                }

                else -> {
                    val path = orderPath.apply {
                        reset()
                        moveTo(to.x, to.y - marker); lineTo(to.x + marker, to.y)
                        lineTo(to.x, to.y + marker); lineTo(to.x - marker, to.y); close()
                    }
                    drawPath(path, color, style = orderStroke)
                }
            }
            if (viewport.contains(to) && (order.step > 0 || order.kind == AeroOrderKind.PATROL)) {
                val label = stepLabels.getOrNull(order.step)
                    ?: text.measure((order.step + 1).toString(), style = stepStyle, maxLines = 1).also {
                        if (order.step in stepLabels.indices) stepLabels[order.step] = it
                    }
                drawText(label, color = color, topLeft = to + Offset(marker + 3.dp.toPx(), -marker))
            }
            if (order.count > 1) {
                val label = text.measure("×${order.count}", TextStyle(color = color, fontSize = 11.sp))
                val position = from + delta * 0.5f + normal * (width * 2f)
                drawRect(
                    Color.Black.copy(alpha = 0.65f), position - Offset(3.dp.toPx(), 1.dp.toPx()),
                    Size(label.size.width + 6.dp.toPx(), label.size.height + 2.dp.toPx())
                )
                drawText(label, topLeft = position)
            }
        }

        // Keep the per-segment projection separate from the large world drawing callback for JVM compilation.
        fun drawOrder(order: AeroOrder) {
            val to = projectRaw(order.to)
            if (!to.x.isFinite() || !to.y.isFinite()) return
            val margin = max(32.dp.toPx(), order.radius * frame.zoom * max(sx, sy))
                .takeIf { it.isFinite() }?.coerceAtMost(maxScreenExtent) ?: 32.dp.toPx()
            val viewport = Rect(-margin, -margin, size.width + margin, size.height + margin)
            val rawFrom = projectRaw(order.from)
            if (!rawFrom.x.isFinite() || !rawFrom.y.isFinite()) return
            val segment = clipAeroSegment(rawFrom, to, viewport) ?: return
            val from = segment.first
            val delta = segment.second - from
            val length = delta.getDistance()
            val direction = if (length > 0.1f) delta / length else Offset(1f, 0f)
            val normal = Offset(-direction.y, direction.x)
            val color = when (order.kind) {
                AeroOrderKind.ATTACK -> Color(0xffff775c)
                AeroOrderKind.REVERSE_MOVE -> Color(0xff4ee6ff)
                AeroOrderKind.PATROL -> patrolColor
                AeroOrderKind.PATROL_RETURN -> {
                    drawLine(patrolColor.copy(alpha = 50f / 255f), from, segment.second, 1.dp.toPx())
                    return
                }
                AeroOrderKind.GUARD -> Color(0xffa3a3ff)
                AeroOrderKind.BUILD -> Color(0xff72d8f5)
                AeroOrderKind.REPAIR -> Color(0xff78e6a1)
                AeroOrderKind.RECLAIM -> Color(0xffffcb74)
                AeroOrderKind.RALLY -> Color(0xff73e4c0)
                else -> accent
            }.let { if (order.step > 0 || order.preview) it.copy(alpha = 0.72f) else it }
            val width = (1.5f + sqrt(order.count.toFloat())).coerceAtMost(9f).dp.toPx()
            val steps = if (length < 12f) 0 else (length / 32.dp.toPx()).toInt().coerceIn(1, 100)
            if (batchOrders) {
                if ((order.kind == AeroOrderKind.MOVE || order.kind == AeroOrderKind.ATTACK) &&
                    order.step == 0 && !order.preview && color.alpha == 1f &&
                    orderBatch.add(this, from, delta, direction, normal, to, viewport.contains(to),
                        order.count, color, width, steps, frame.phase)
                ) return
                orderBatch.flush(this)
            }
            drawVectorOrder(order, from, segment.second, to, delta, direction, normal, viewport, color, width, steps)
        }
        for (order in orders) drawOrder(order)
        orderBatch.flush(this)
        frame.damageNumbers.forEach { number ->
            val p = project(number.center) + Offset(number.lane * 9.dp.toPx(), -number.age * 32.dp.toPx())
            if (p.x < -32f || p.x > size.width + 32f || p.y < -32f || p.y > size.height + 32f) return@forEach
            val fade = (1f - ((number.age - 0.55f) / 0.45f).coerceIn(0f, 1f))
            val label = text.measure(aeroDamageLabel(number.amount), damageStyle)
            drawText(label, topLeft = p - Offset(label.size.width / 2f, label.size.height.toFloat()), alpha = fade)
        }
        brackets.draw(this, frame, sx, sy)
        bars.draw(this, frame.selected, frame.camera, frame.zoom, sx, sy, frame.mapPeriods, viewCenter)
        frame.production.forEach { item ->
            drawAeroProductionLabel(
                item, project(item.center), item.radius * frame.zoom * min(sx, sy), text,
                frame.pausedLabel, frame.waitingLabel
            )
        }
        groupNumbers.draw(this, frame.unitGroups, frame.camera, Offset(frame.zoom * sx, frame.zoom * sy))
    }
}

/** Request presentation of the latest native frame on the platform HUD surface. */
internal expect fun requestWorldPresentationFrame()
