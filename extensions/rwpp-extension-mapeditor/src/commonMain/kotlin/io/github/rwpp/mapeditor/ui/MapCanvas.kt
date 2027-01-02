/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/components/MapCanvas.vue, Minimap.vue), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isAltPressed as isPointerAltPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed as isPointerShiftPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.ui.core.UnitTypeIconBridge
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.editor.Stamp
import io.github.rwpp.mapeditor.editor.Tool
import io.github.rwpp.mapeditor.game.AutoTileEngine
import io.github.rwpp.mapeditor.game.MacroBrushEngine
import io.github.rwpp.mapeditor.game.ObjectTypes
import io.github.rwpp.mapeditor.game.ShapeGeometry
import io.github.rwpp.mapeditor.game.ShapeKind
import io.github.rwpp.mapeditor.game.SymmetryMode
import io.github.rwpp.mapeditor.game.SymmetryOps
import io.github.rwpp.mapeditor.game.ObjectUnit
import io.github.rwpp.mapeditor.game.resolveUnit
import io.github.rwpp.mapeditor.tmx.FLIP_D
import io.github.rwpp.mapeditor.tmx.FLIP_H
import io.github.rwpp.mapeditor.tmx.FLIP_V
import io.github.rwpp.mapeditor.tmx.TmxObject
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.TmxPoint
import io.github.rwpp.mapeditor.tmx.rawGid
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class DragMode { NONE, PENDING, CHILD, PAN, PINCH, PAINT, AUTOTILE, ERASE, RECT, PICK_RECT, OBJECT_MOVE, OBJECT_RESIZE, OBJECT_VERTEX, OBJECT_CREATE }

private class CanvasInteraction {
    var mode = DragMode.NONE
    var startX = 0f
    var startY = 0f
    var lastX = 0f
    var lastY = 0f
    var lastPinchDist = 0f
    var startTileX = 0
    var startTileY = 0
    var lastTileX = Int.MIN_VALUE
    var lastTileY = Int.MIN_VALUE
    var target: TmxObject? = null
    var targetBefore: TmxObject? = null
    var vertexIndex = -1
    var spaceDown = false
}

/** Interactive map viewport: tile painting, object editing, panning and zooming. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MapCanvas(state: EditorState, actions: EditorActions, modifier: Modifier = Modifier) {
    val renderer = remember(state) { TileRenderer(state) }
    DisposableEffect(state, renderer) {
        renderer.attach()
        onDispose { renderer.dispose() }
    }
    val interaction = remember(state, state.map) { CanvasInteraction() }
    val focusRequester = remember { FocusRequester() }
    val textMeasurer = rememberTextMeasurer(512)
    var hoverX by remember { mutableStateOf(Float.NaN) }
    var hoverY by remember { mutableStateOf(Float.NaN) }
    var dragPreview by remember { mutableIntStateOf(0) }
    var frameTick by remember { mutableIntStateOf(0) }
    val unitIconCache = remember(state.map) { UnitIconCache() }
    val objectRenderCache = remember(state) { ObjectRenderCache() }
    val labelLayoutCache = remember(state) { LabelLayoutCache() }

    LaunchedEffect(renderer, unitIconCache) {
        var wasZooming = false
        while (true) {
            withFrameMillis {
                val zoomingNow = renderer.isActivelyZooming
                if (unitIconCache.poll() || renderer.pending || (wasZooming && !zoomingNow)) {
                    frameTick++
                }
                wasZooming = zoomingNow
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    LaunchedEffect(state.pendingFit, state.map, state.viewportWidth, state.viewportHeight) {
        if (state.pendingFit && state.map != null && state.viewportWidth > 0f && state.viewportHeight > 0f) {
            state.fitToView()
        }
    }

    fun tileOf(screenX: Float, screenY: Float): Pair<Int, Int>? {
        val map = state.map ?: return null
        val wx = (screenX - state.offsetX) / state.zoom
        val wy = (screenY - state.offsetY) / state.zoom
        return floor(wx / map.tileWidth).toInt() to floor(wy / map.tileHeight).toInt()
    }

    fun worldOf(screenX: Float, screenY: Float): Pair<Double, Double> =
        ((screenX - state.offsetX) / state.zoom).toDouble() to ((screenY - state.offsetY) / state.zoom).toDouble()

    fun paintLine(x0: Int, y0: Int, x1: Int, y1: Int, erase: Boolean) {
        // Bresenham keeps fast strokes continuous.
        var x = x0; var y = y0
        val dx = abs(x1 - x0); val dy = -abs(y1 - y0)
        val sx = if (x0 < x1) 1 else -1; val sy = if (y0 < y1) 1 else -1
        var error = dx + dy
        while (true) {
            if (erase) state.erase(x, y) else state.stamp?.let { state.paintStamp(x, y, it) }
            if (x == x1 && y == y1) break
            val e2 = 2 * error
            if (e2 >= dy) { error += dy; x += sx }
            if (e2 <= dx) { error += dx; y += sy }
        }
    }

    fun paintAutoTileLine(x0: Int, y0: Int, x1: Int, y1: Int) {
        var x = x0; var y = y0
        val dx = abs(x1 - x0); val dy = -abs(y1 - y0)
        val sx = if (x0 < x1) 1 else -1; val sy = if (y0 < y1) 1 else -1
        var error = dx + dy
        while (true) {
            state.paintAutoTile(x, y)
            if (x == x1 && y == y1) break
            val e2 = 2 * error
            if (e2 >= dy) { error += dy; x += sx }
            if (e2 <= dx) { error += dx; y += sy }
        }
    }

    fun beginAutoTile(tx: Int, ty: Int) {
        if (state.activeLayer == null) {
            state.setStatus("mapeditor.status.noTileLayer", error = true)
            return
        }
        interaction.mode = DragMode.AUTOTILE
        interaction.lastTileX = tx
        interaction.lastTileY = ty
        paintAutoTileLine(tx, ty, tx, ty)
    }

    fun beginPaint(tx: Int, ty: Int, erase: Boolean) {
        if (state.activeLayer == null) {
            state.setStatus("mapeditor.status.noTileLayer", error = true)
            return
        }
        if (!erase && state.stamp == null) {
            state.setStatus("mapeditor.status.pickTile", error = true)
            return
        }
        interaction.mode = if (erase) DragMode.ERASE else DragMode.PAINT
        interaction.lastTileX = tx
        interaction.lastTileY = ty
        paintLine(tx, ty, tx, ty, erase)
    }

    fun press(x: Float, y: Float, secondary: Boolean, middle: Boolean) {
        val map = state.map ?: return
        interaction.startX = x; interaction.startY = y
        interaction.lastX = x; interaction.lastY = y
        if (secondary || middle || state.tool == Tool.PAN || interaction.spaceDown) {
            interaction.mode = DragMode.PAN
            return
        }
        val (tx, ty) = tileOf(x, y) ?: return
        interaction.startTileX = tx; interaction.startTileY = ty
        when (state.tool) {
            Tool.BRUSH, Tool.ERASE -> beginPaint(tx, ty, erase = state.tool == Tool.ERASE)
            Tool.AUTOTILE -> beginAutoTile(tx, ty)
            Tool.RECT -> {
                if (state.activeLayer == null) { state.setStatus("mapeditor.status.noTileLayer", error = true); return }
                if (!state.shapeUseAutoTile && state.stamp == null) { state.setStatus("mapeditor.status.pickTile", error = true); return }
                interaction.mode = DragMode.RECT
                interaction.target = null
            }
            Tool.FILL -> {
                if (state.stamp == null) { state.setStatus("mapeditor.status.pickTile", error = true); return }
                state.bucketFill(tx, ty, state.stamp)
                state.commitStroke("mapeditor.history.fill")
            }
            Tool.PICKER -> interaction.mode = DragMode.PICK_RECT
            Tool.UNIT -> {
                val (wx, wy) = worldOf(x, y)
                val snapOn = state.snapObjectsToGrid != shiftHeld
                state.placeUnitAt(wx, wy, snapToGrid = snapOn)
            }
            Tool.OBJECT -> {
                val (wx, wy) = worldOf(x, y)
                val selected = state.selectedObject()
                if (selected != null && state.createObjectType == null) {
                    val handle = 9.0 / state.zoom
                    if (selected.hasVertices) {
                        val vIdx = state.polygonVertexAt(selected, wx, wy, handle)
                        if (vIdx >= 0) {
                            interaction.mode = DragMode.OBJECT_VERTEX
                            interaction.target = selected
                            interaction.targetBefore = selected.copy()
                            interaction.vertexIndex = vIdx
                            return
                        }
                    } else if (selected.gid == null && !selected.point) {
                        val (ox, oy, ow, oh) = state.objectBounds(selected)
                        if (abs(wx - (ox + ow)) <= handle && abs(wy - (oy + oh)) <= handle) {
                            interaction.mode = DragMode.OBJECT_RESIZE
                            interaction.target = selected
                            interaction.targetBefore = selected.copy()
                            return
                        }
                    }
                }
                val hits = state.objectsAt(wx, wy, 3.0 / state.zoom)
                val hit = if (hits.isEmpty()) {
                    null
                } else if (altHeld && hits.size > 1 && state.selectedObjectId >= 0) {
                    val idx = hits.indexOfFirst { it.second.id == state.selectedObjectId }
                    if (idx >= 0) hits[(idx + 1) % hits.size] else hits.first()
                } else {
                    hits.first()
                }
                if (hit != null && state.createObjectType == null) {
                    state.lastPickedCandidates = hits.map { it.first to it.second.id }
                    state.select(hit.first, hit.second.id)
                    interaction.mode = DragMode.OBJECT_MOVE
                    interaction.target = hit.second
                    interaction.targetBefore = hit.second.copy()
                } else if (state.createObjectType != null) {
                    state.lastPickedCandidates = emptyList()
                    interaction.mode = DragMode.OBJECT_CREATE
                } else {
                    state.lastPickedCandidates = emptyList()
                    state.select(state.activeObjectGroupIndex, -1)
                }
            }
            Tool.PAN -> interaction.mode = DragMode.PAN
        }
        if (map.width == 0) interaction.mode = DragMode.NONE
    }

    fun move(x: Float, y: Float) {
        hoverX = x; hoverY = y
        val map = state.map ?: return
        tileOf(x, y)?.let { (htx, hty) ->
            if (htx in 0 until map.width && hty in 0 until map.height) {
                state.hoverTileX = htx
                state.hoverTileY = hty
            } else {
                state.hoverTileX = -1
                state.hoverTileY = -1
            }
        }
        val snapOn = state.snapObjectsToGrid != shiftHeld
        when (interaction.mode) {
            DragMode.PAN -> {
                state.offsetX += x - interaction.lastX
                state.offsetY += y - interaction.lastY
            }
            DragMode.PAINT, DragMode.ERASE -> {
                val (tx, ty) = tileOf(x, y) ?: return
                if (tx != interaction.lastTileX || ty != interaction.lastTileY) {
                    paintLine(interaction.lastTileX, interaction.lastTileY, tx, ty, interaction.mode == DragMode.ERASE)
                    interaction.lastTileX = tx
                    interaction.lastTileY = ty
                }
            }
            DragMode.AUTOTILE -> {
                val (tx, ty) = tileOf(x, y) ?: return
                if (tx != interaction.lastTileX || ty != interaction.lastTileY) {
                    paintAutoTileLine(interaction.lastTileX, interaction.lastTileY, tx, ty)
                    interaction.lastTileX = tx
                    interaction.lastTileY = ty
                }
            }
            DragMode.OBJECT_MOVE -> interaction.target?.let { obj ->
                val before = interaction.targetBefore ?: return@let
                val dx = (x - interaction.startX) / state.zoom
                val dy = (y - interaction.startY) / state.zoom
                // Snap to tile grid by default (configurable in Settings; Shift temporarily inverts).
                obj.x = snap(before.x + dx, if (interaction.spaceDown || !snapOn) 1 else map.tileWidth)
                obj.y = snap(before.y + dy, if (interaction.spaceDown || !snapOn) 1 else map.tileHeight)
                state.touchObjects()
            }
            DragMode.OBJECT_RESIZE -> interaction.target?.let { obj ->
                val before = interaction.targetBefore ?: return@let
                val stepX = if (snapOn) map.tileWidth else 1
                val stepY = if (snapOn) map.tileHeight else 1
                obj.width = max(stepX.toDouble(), snap(before.width + (x - interaction.startX) / state.zoom, stepX))
                obj.height = max(stepY.toDouble(), snap(before.height + (y - interaction.startY) / state.zoom, stepY))
                state.touchObjects()
            }
            DragMode.OBJECT_VERTEX -> interaction.target?.let { obj ->
                val verts = obj.vertices() ?: return@let
                val idx = interaction.vertexIndex
                if (idx !in verts.indices) return@let
                val (wx, wy) = worldOf(x, y)
                val stepX = if (interaction.spaceDown || !snapOn) 1 else map.tileWidth
                val stepY = if (interaction.spaceDown || !snapOn) 1 else map.tileHeight
                val snappedWx = snap(wx, stepX)
                val snappedWy = snap(wy, stepY)
                val dx = snappedWx - obj.x
                val dy = snappedWy - obj.y
                val rot = obj.rotation ?: 0.0
                val lx: Double
                val ly: Double
                if (abs(rot) > 1e-6) {
                    val rad = -Math.toRadians(rot)
                    val c = cos(rad)
                    val s = sin(rad)
                    lx = dx * c - dy * s
                    ly = dx * s + dy * c
                } else {
                    lx = dx
                    ly = dy
                }
                verts[idx] = TmxPoint(lx, ly)
                state.touchObjects()
            }
            else -> Unit
        }
        interaction.lastX = x; interaction.lastY = y
        if (interaction.mode != DragMode.NONE) dragPreview++
    }

    fun cancelInteraction() {
        when (interaction.mode) {
            DragMode.PAINT, DragMode.ERASE, DragMode.AUTOTILE -> state.cancelStroke()
            DragMode.OBJECT_MOVE, DragMode.OBJECT_RESIZE, DragMode.OBJECT_VERTEX -> {
                interaction.targetBefore?.let { interaction.target?.assign(it) }
                state.touchObjects()
            }
            else -> Unit
        }
        interaction.target = null
        interaction.targetBefore = null
        interaction.vertexIndex = -1
        interaction.mode = DragMode.NONE
        hoverX = Float.NaN
        hoverY = Float.NaN
        state.hoverTileX = -1
        state.hoverTileY = -1
        dragPreview++
    }

    DisposableEffect(interaction) {
        onDispose { if (interaction.mode != DragMode.NONE) cancelInteraction() }
    }

    fun release(x: Float, y: Float) {
        val map = state.map
        val mode = interaction.mode
        interaction.mode = DragMode.NONE
        if (map == null) return
        val (tx, ty) = tileOf(x, y) ?: return
        when (mode) {
            DragMode.PAN -> {
                val moved = abs(x - interaction.startX) + abs(y - interaction.startY)
                if (moved < 4f && state.createObjectType != null) {
                    state.createObjectType = null
                }
            }
            DragMode.PAINT -> state.commitStroke("mapeditor.history.paint")
            DragMode.AUTOTILE -> state.commitStroke("mapeditor.history.autotile")
            DragMode.ERASE -> state.commitStroke("mapeditor.history.erase")
            DragMode.RECT -> {
                val erase = interaction.target?.id == -1
                state.fillShape(
                    kind = state.shapeKind,
                    x0 = interaction.startTileX,
                    y0 = interaction.startTileY,
                    x1 = tx,
                    y1 = ty,
                    stamp = if (erase) null else state.stamp,
                    useAutoTile = !erase && state.shapeUseAutoTile,
                )
                state.commitStroke(if (erase) "mapeditor.history.erase" else "mapeditor.history.rect")
            }
            DragMode.PICK_RECT -> state.pickTiles(interaction.startTileX, interaction.startTileY, tx, ty)
            DragMode.OBJECT_MOVE -> {
                val obj = interaction.target; val before = interaction.targetBefore
                if (obj != null && before != null) state.commitObjectDrag(obj, before, "mapeditor.history.moveObject")
            }
            DragMode.OBJECT_RESIZE -> {
                val obj = interaction.target; val before = interaction.targetBefore
                if (obj != null && before != null) state.commitObjectDrag(obj, before, "mapeditor.history.resizeObject")
            }
            DragMode.OBJECT_VERTEX -> {
                val obj = interaction.target; val before = interaction.targetBefore
                if (obj != null && before != null) state.commitObjectDrag(obj, before, "mapeditor.history.editObject")
                interaction.vertexIndex = -1
            }
            DragMode.OBJECT_CREATE -> {
                val type = state.createObjectType
                if (type != null) {
                    val (x0, y0) = worldOf(interaction.startX, interaction.startY)
                    val (x1, y1) = worldOf(x, y)
                    val snapOn = state.snapObjectsToGrid != shiftHeld
                    val stepX = if (snapOn) map.tileWidth else 1
                    val stepY = if (snapOn) map.tileHeight else 1
                    val small = abs(x1 - x0) < 4 && abs(y1 - y0) < 4
                    val left = snap(min(x0, x1), stepX)
                    val top = snap(min(y0, y1), stepY)
                    val width = if (small) map.tileWidth * 2.0 else max(stepX.toDouble(), snap(abs(x1 - x0), stepX))
                    val height = if (small) map.tileHeight * 2.0 else max(stepY.toDouble(), snap(abs(y1 - y0), stepY))
                    state.createObject(type, left, top, width, height)
                    state.createObjectType = null
                }
            }
            else -> Unit
        }
        interaction.target = null
        interaction.targetBefore = null
        dragPreview++
    }

    Box(
        modifier
            .background(Color(0xFF0B0E12))
            .onSizeChanged {
                state.viewportWidth = it.width.toFloat()
                state.viewportHeight = it.height.toFloat()
                if (state.pendingFit) state.fitToView()
            }
            .focusRequester(focusRequester)
            .focusable()
            .onKeyEvent { event -> handleKey(event, state, actions, interaction) }
            .pointerInput(state, interaction) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        // The minimap handles its events on the Main pass before this parent.
                        // Keep ownership through the last lift, including drags outside its bounds.
                        if (interaction.mode == DragMode.CHILD || event.changes.any { it.isConsumed }) {
                            if (interaction.mode != DragMode.CHILD &&
                                (interaction.mode != DragMode.NONE || !hoverX.isNaN())
                            ) cancelInteraction()
                            interaction.mode = if (pressed.isEmpty()) DragMode.NONE else DragMode.CHILD
                            continue
                        }
                        if (pressed.size >= 2) {
                            // Two-finger pinch-to-zoom & pan for Android / touchscreens.
                            val p0 = pressed[0].position
                            val p1 = pressed[1].position
                            val cx = (p0.x + p1.x) / 2f
                            val cy = (p0.y + p1.y) / 2f
                            val dist = kotlin.math.hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble()).toFloat().coerceAtLeast(1f)
                            if (interaction.mode != DragMode.PINCH || interaction.lastPinchDist == 0f) {
                                cancelInteraction()
                                interaction.mode = DragMode.PINCH
                                interaction.lastX = cx
                                interaction.lastY = cy
                                interaction.lastPinchDist = dist
                            } else {
                                state.offsetX += cx - interaction.lastX
                                state.offsetY += cy - interaction.lastY
                                if (interaction.lastPinchDist > 1f) {
                                    val factor = (dist / interaction.lastPinchDist).coerceIn(0.75f, 1.35f)
                                    state.zoomAt(cx, cy, factor)
                                }
                                interaction.lastX = cx
                                interaction.lastY = cy
                                interaction.lastPinchDist = dist
                            }
                            pressed.forEach { it.consume() }
                            continue
                        }
                        // A pointer-up event can be the first event that exposes both contacts.
                        // Never turn that lift (or the remaining finger) into a tap or stroke.
                        if (interaction.mode == DragMode.PINCH ||
                            event.changes.count { it.previousPressed || it.pressed } >= 2
                        ) {
                            if (interaction.mode != DragMode.PINCH) cancelInteraction()
                            if (pressed.isEmpty()) {
                                interaction.mode = DragMode.NONE
                            } else {
                                // Rebase when a second finger rejoins, without starting a stroke.
                                interaction.mode = DragMode.PINCH
                                interaction.lastPinchDist = 0f
                            }
                            event.changes.forEach { it.consume() }
                            continue
                        }

                        val change = event.changes.firstOrNull() ?: continue
                        val position = change.position
                        shiftHeld = event.keyboardModifiers.isPointerShiftPressed
                        altHeld = event.keyboardModifiers.isPointerAltPressed
                        val anyButtonDown = event.buttons.isPrimaryPressed || event.buttons.isSecondaryPressed || event.buttons.isTertiaryPressed
                        when (event.type) {
                            PointerEventType.Press -> {
                                runCatching { focusRequester.requestFocus() }
                                if (interaction.mode != DragMode.NONE) cancelInteraction()
                                val middle = event.buttons.isTertiaryPressed
                                val secondary = event.buttons.isSecondaryPressed
                                if (change.type == PointerType.Touch && !secondary && !middle &&
                                    state.tool != Tool.PAN && !interaction.spaceDown
                                ) {
                                    // Wait for a tap or a deliberate stroke before changing the document.
                                    interaction.mode = DragMode.PENDING
                                    interaction.startX = position.x
                                    interaction.startY = position.y
                                } else {
                                    press(position.x, position.y, secondary, middle)
                                }
                                change.consume()
                            }
                            PointerEventType.Move -> {
                                if (interaction.mode != DragMode.NONE && pressed.isEmpty() && !anyButtonDown) {
                                    cancelInteraction()
                                }
                                if (interaction.mode == DragMode.PENDING) {
                                    val start = Offset(interaction.startX, interaction.startY)
                                    if ((position - start).getDistance() < viewConfiguration.touchSlop ||
                                        state.tool == Tool.FILL || state.tool == Tool.UNIT
                                    ) {
                                        change.consume()
                                        continue
                                    }
                                    interaction.mode = DragMode.NONE
                                    press(start.x, start.y, secondary = false, middle = false)
                                }
                                if (interaction.mode != DragMode.NONE && interaction.mode != DragMode.PAN &&
                                    (interaction.spaceDown || event.buttons.isSecondaryPressed || event.buttons.isTertiaryPressed)
                                ) {
                                    cancelInteraction()
                                    press(position.x, position.y, secondary = true, middle = false)
                                }
                                move(position.x, position.y)
                                if (interaction.mode != DragMode.NONE) change.consume()
                            }
                            PointerEventType.Release -> {
                                if (interaction.mode == DragMode.PENDING && pressed.isEmpty()) {
                                    interaction.mode = DragMode.NONE
                                    press(interaction.startX, interaction.startY, secondary = false, middle = false)
                                }
                                if (interaction.mode != DragMode.NONE && pressed.isEmpty()) {
                                    release(position.x, position.y)
                                }
                                change.consume()
                            }
                            PointerEventType.Scroll -> {
                                val delta = change.scrollDelta.y
                                if (delta != 0f) state.zoomAt(position.x, position.y, 1.15f.pow(-delta.coerceIn(-4f, 4f)))
                                change.consume()
                            }
                            PointerEventType.Exit -> {
                                hoverX = Float.NaN; hoverY = Float.NaN
                                state.hoverTileX = -1; state.hoverTileY = -1
                                if (interaction.mode != DragMode.NONE && pressed.isEmpty() && !anyButtonDown) {
                                    cancelInteraction()
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            frameTick
            dragPreview
            state.tileRevision
            state.structureRevision
            val map = state.map ?: return@Canvas
            val zoom = state.zoom
            val ox = state.offsetX
            val oy = state.offsetY
            clipRect {
                drawRect(Color(0xFF1A1F26), Offset(ox, oy), Size(map.pixelWidth * zoom, map.pixelHeight * zoom))
                with(renderer) { drawTiles(zoom, ox, oy) }
                drawGrid(state)
                drawSymmetryGuides(state)
                drawRect(Color(0x99FFFFFF), Offset(ox, oy), Size(map.pixelWidth * zoom, map.pixelHeight * zoom), style = Stroke(1f))
                unitIconCache.beginFrame()
                if (state.showObjects) {
                    drawObjects(
                        state = state,
                        textMeasurer = textMeasurer,
                        unitIconCache = unitIconCache,
                        objectCache = objectRenderCache,
                        labelCache = labelLayoutCache,
                        activelyZooming = renderer.isActivelyZooming,
                    )
                }
                drawToolPreview(state, interaction, hoverX, hoverY, unitIconCache)
                unitIconCache.endFrame()
            }
        }
        if (state.showMinimap && state.map != null) {
            Minimap(state, renderer, Modifier.align(Alignment.BottomStart).padding(8.dp)) { frameTick }
        }
    }
}

private var shiftHeld = false
private var altHeld = false

private fun snap(value: Double, step: Int): Double = if (step <= 1) Math.round(value).toDouble() else Math.round(value / step) * step.toDouble()

private fun handleKey(event: androidx.compose.ui.input.key.KeyEvent, state: EditorState, actions: EditorActions, interaction: CanvasInteraction): Boolean {
    if (event.key == Key.Spacebar) {
        interaction.spaceDown = event.type == KeyEventType.KeyDown
        return true
    }
    if (event.type != KeyEventType.KeyDown) return false
    val ctrl = event.isCtrlPressed || event.isMetaPressed
    if (ctrl) {
        when (event.key) {
            Key.Z -> if (event.isShiftPressed) state.redo() else state.undo()
            Key.Y -> state.redo()
            Key.S -> if (event.isShiftPressed) actions.saveAs() else actions.save()
            Key.O -> actions.open()
            Key.N -> actions.newMap()
            Key.C -> state.copySelectedObject()
            Key.V -> state.pasteObject()
            Key.D -> state.duplicateSelectedObject()
            else -> return false
        }
        return true
    }
    when (event.key) {
        Key.B -> state.tool = Tool.BRUSH
        Key.A -> state.tool = Tool.AUTOTILE
        Key.E -> state.tool = Tool.ERASE
        Key.R -> state.tool = Tool.RECT
        Key.F -> state.tool = Tool.FILL
        Key.I -> state.tool = Tool.PICKER
        Key.O -> state.tool = Tool.OBJECT
        Key.U -> state.tool = Tool.UNIT
        Key.P -> state.tool = Tool.PAN
        Key.G -> state.showGrid = !state.showGrid
        Key.H -> state.showObjects = !state.showObjects
        Key.M -> state.showMinimap = !state.showMinimap
        Key.T -> actions.toggleSurvival()
        Key.X -> state.flipStampHorizontal()
        Key.Y -> state.flipStampVertical()
        Key.Z -> state.rotateStampClockwise()
        Key.Zero -> state.fitToView()
        Key.Delete, Key.Backspace -> state.deleteSelectedObject()
        Key.DirectionLeft -> state.nudgeSelected(-1.0 * step(event, state), 0.0)
        Key.DirectionRight -> state.nudgeSelected(1.0 * step(event, state), 0.0)
        Key.DirectionUp -> state.nudgeSelected(0.0, -1.0 * step(event, state))
        Key.DirectionDown -> state.nudgeSelected(0.0, 1.0 * step(event, state))
        Key.Escape -> {
            if (state.createObjectType != null) state.createObjectType = null
            else if (state.selectedObjectId >= 0) state.select(state.activeObjectGroupIndex, -1)
            else return false
        }
        else -> return false
    }
    return true
}

private fun step(event: androidx.compose.ui.input.key.KeyEvent, state: EditorState): Int =
    if (event.isShiftPressed) state.map?.tileWidth ?: 20 else 1

private fun DrawScope.drawGrid(state: EditorState) {
    val map = state.map ?: return
    if (!state.showGrid) return
    val zoom = state.zoom
    val cellW = map.tileWidth * zoom
    val cellH = map.tileHeight * zoom
    if (cellW < 6f || cellH < 6f) return
    val color = Color(0x33FFFFFF)
    val startX = max(0, floor(-state.offsetX / cellW).toInt())
    val endX = min(map.width, floor((size.width - state.offsetX) / cellW).toInt() + 1)
    val startY = max(0, floor(-state.offsetY / cellH).toInt())
    val endY = min(map.height, floor((size.height - state.offsetY) / cellH).toInt() + 1)
    val top = state.offsetY + startY * cellH
    val bottom = state.offsetY + endY * cellH
    val left = state.offsetX + startX * cellW
    val right = state.offsetX + endX * cellW
    for (x in startX..endX) {
        val sx = state.offsetX + x * cellW
        drawLine(color, Offset(sx, top), Offset(sx, bottom))
    }
    for (y in startY..endY) {
        val sy = state.offsetY + y * cellH
        drawLine(color, Offset(left, sy), Offset(right, sy))
    }
}

/** A native request returns null until the engine finishes drawing. Poll once per distinct
 * unit/team outside the draw pass, invalidating the canvas only when pixels arrive. */
internal class UnitIconCache {
    private data class Key(val name: String, val team: Int)
    private class Retry(var due: Long = Long.MIN_VALUE, var delayMs: Long = 32)
    private val images = LinkedHashMap<Key, ImageBitmap>(128, 0.75f, true)
    private val pending = LinkedHashMap<Key, Retry>()
    private val visible = HashSet<Key>()
    private var nextPoll = 0L

    fun beginFrame() = visible.clear()

    fun endFrame() {
        pending.keys.retainAll(visible)
        // Evict only offscreen sprites. Evicting a visible one would request it again on
        // every redraw of a large map, continuously displacing another visible sprite.
        val iterator = images.keys.iterator()
        while (images.size + pending.size > 256 && iterator.hasNext()) {
            if (iterator.next() !in visible) iterator.remove()
        }
    }

    fun image(name: String, team: Int): ImageBitmap? {
        val key = Key(name, team)
        visible.add(key)
        images[key]?.let { return it }
        if (key !in pending && visible.size <= 512) {
            pending[key] = Retry()
            nextPoll = Long.MIN_VALUE
        }
        return null
    }

    fun poll(): Boolean {
        if (pending.isEmpty()) return false
        val now = System.nanoTime() / 1_000_000L
        if (now < nextPoll) return false
        val load = UnitTypeIconBridge.loadUnitTypeIcon ?: return false
        nextPoll = Long.MAX_VALUE
        var changed = false
        var budget = 16
        val iterator = pending.iterator()
        while (iterator.hasNext()) {
            val (key, retry) = iterator.next()
            if (now >= retry.due && budget > 0) {
                budget--
                val bitmap = load(key.name, key.team)
                if (bitmap != null) {
                    iterator.remove()
                    images[key] = bitmap
                    changed = true
                    continue
                }
                retry.due = now + retry.delayMs
                retry.delayMs = (retry.delayMs * 2).coerceAtMost(2000L)
            }
            nextPoll = minOf(nextPoll, retry.due)
        }
        return changed
    }
}

private class ObjectRenderEntry(
    val obj: TmxObject,
    val unit: ObjectUnit?,
    val groupOpacity: Float,
    val gx: Double,
    val gy: Double,
    val bx: Double,
    val by: Double,
    val bw: Double,
    val bh: Double,
    val area: Double,
    val colorArgb: Long,
    val label: String,
    val isPointLike: Boolean,
)

/** Caches pre-sorted object render data keyed on (map, structureRevision) for 0-alloc zoom/pan. */
private class ObjectRenderCache {
    private var cachedMap: io.github.rwpp.mapeditor.tmx.TmxMap? = null
    private var cachedStructRev = -1
    var entries: List<ObjectRenderEntry> = emptyList()
        private set

    fun update(state: EditorState): List<ObjectRenderEntry> {
        val map = state.map ?: return emptyList<ObjectRenderEntry>().also { entries = it; cachedMap = null }
        if (cachedMap === map && cachedStructRev == state.structureRevision) return entries
        cachedMap = map
        cachedStructRev = state.structureRevision
        val list = ArrayList<ObjectRenderEntry>()
        for (resolved in map.resolvedLayers()) {
            val group = resolved.item as? TmxObjectGroup ?: continue
            if (!resolved.visible || resolved.opacity <= 0f) continue
            val opacity = resolved.opacity
            val gx = resolved.offsetX
            val gy = resolved.offsetY
            for (obj in group.objects) {
                if (!obj.visible) continue
                val unit = obj.resolveUnit(map)
                val bounds = state.objectBounds(obj)
                val bw = bounds[2]
                val bh = bounds[3]
                val isPointLike = obj.point || (bw <= 0.0 && bh <= 0.0) || obj.isPolyline
                // Points/polylines/units get area 0 so they ALWAYS draw on top of enclosing zones.
                val area = when {
                    isPointLike -> 0.0
                    unit != null -> min(bw * bh, 400.0)
                    else -> max(0.0, bw * bh)
                }
                val effectiveType = ObjectTypes.effectiveType(obj)
                val propId = obj.properties["id"]?.takeIf { it.isNotBlank() }
                val label = when {
                    unit != null -> unit.label
                    obj.name.isNotBlank() -> obj.name
                    propId != null && effectiveType.isNotBlank() -> "$effectiveType#$propId"
                    propId != null -> "#$propId"
                    else -> effectiveType
                }
                list += ObjectRenderEntry(
                    obj = obj,
                    unit = unit,
                    groupOpacity = opacity,
                    gx = gx,
                    gy = gy,
                    bx = bounds[0] + gx,
                    by = bounds[1] + gy,
                    bw = bw,
                    bh = bh,
                    area = area,
                    colorArgb = ObjectTypes.color(effectiveType, obj.name),
                    label = label.take(48),
                    isPointLike = isPointLike,
                )
            }
        }
        // Largest enclosing zones draw FIRST (bottom); smallest nested objects & points draw LAST (top).
        list.sortByDescending { it.area }
        entries = list
        return list
    }
}

private data class LabelCacheKey(val text: String, val colorArgb: Int, val bold: Boolean)

private class LabelLayoutCache {
    private var cachedFontSize = -1f
    private val map = LinkedHashMap<LabelCacheKey, androidx.compose.ui.text.TextLayoutResult>(256, 0.75f, true)

    fun measure(
        textMeasurer: androidx.compose.ui.text.TextMeasurer,
        text: String,
        color: Color,
        fontSizeSp: Float,
        bold: Boolean,
    ): androidx.compose.ui.text.TextLayoutResult {
        if (cachedFontSize != fontSizeSp) {
            cachedFontSize = fontSizeSp
            map.clear()
        }
        val key = LabelCacheKey(text, color.hashCode(), bold)
        map[key]?.let { return it }
        val result = textMeasurer.measure(
            text = text,
            style = TextStyle(
                color = color,
                fontSize = fontSizeSp.sp,
                fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium,
                shadow = androidx.compose.ui.graphics.Shadow(Color.Black, Offset(1f, 1f), 2f),
            ),
        )
        if (map.size >= 1024) {
            val iter = map.entries.iterator()
            repeat(256) { if (iter.hasNext()) { iter.next(); iter.remove() } }
        }
        map[key] = result
        return result
    }
}

private data class PendingLabelDraw(
    val text: String,
    val objLeft: Float,
    val objTop: Float,
    val objWidth: Float,
    val objHeight: Float,
    val isPointOrSmall: Boolean,
    val color: Color,
    val area: Double,
)

private fun DrawScope.drawObjects(
    state: EditorState,
    textMeasurer: androidx.compose.ui.text.TextMeasurer,
    unitIconCache: UnitIconCache,
    objectCache: ObjectRenderCache,
    labelCache: LabelLayoutCache,
    activelyZooming: Boolean,
) {
    val map = state.map ?: return
    val zoom = state.zoom
    val ox = state.offsetX
    val oy = state.offsetY
    val viewW = this.size.width
    val viewH = this.size.height
    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))
    val fontSizeSp = state.objectLabelFontSize.coerceIn(8f, 28f)
    val entries = objectCache.update(state)
    if (entries.isEmpty()) return

    val selectedId = state.selectedObjectId
    var selectedEntry: ObjectRenderEntry? = null
    var selectedDrewIcon = false
    val pendingLabels = ArrayList<PendingLabelDraw>(64)

    fun drawSingleObject(entry: ObjectRenderEntry, selected: Boolean): Boolean {
        val obj = entry.obj
        val offset = Offset((ox + entry.bx * zoom).toFloat(), (oy + entry.by * zoom).toFloat())
        val size = Size((entry.bw * zoom).toFloat(), (entry.bh * zoom).toFloat())
        if (!selected && (offset.x > viewW + 60f || offset.y > viewH + 60f || offset.x + size.width < -60f || offset.y + size.height < -60f)) {
            return false
        }
        val groupOpacity = entry.groupOpacity
        val color = Color.fromArgb(entry.colorArgb).copy(alpha = groupOpacity)
        val pivot = Offset((ox + (obj.x + entry.gx) * zoom).toFloat(), (oy + (obj.y + entry.gy) * zoom).toFloat())
        val rot = obj.rotation?.toFloat() ?: 0f
        val drewIcon = drawObjectImage(state, entry, offset, size, pivot, rot, unitIconCache)
        // Larger enclosing zones use a lighter fill so stacking many outer zones never washes out small inner objects.
        val screenArea = size.width * size.height
        val fillAlpha = when {
            selected -> 0.22f * groupOpacity
            screenArea > 16_000f -> 0.06f * groupOpacity
            screenArea > 3_600f -> 0.10f * groupOpacity
            else -> 0.17f * groupOpacity
        }

        val poly = obj.polygon
        val line = obj.polyline
        val textObj = obj.text
        when {
            poly != null && poly.isNotEmpty() -> {
                val path = Path().apply {
                    poly.forEachIndexed { idx, pt ->
                        val sx = pivot.x + (pt.x * zoom).toFloat()
                        val sy = pivot.y + (pt.y * zoom).toFloat()
                        if (idx == 0) moveTo(sx, sy) else lineTo(sx, sy)
                    }
                    if (poly.size >= 3) close()
                }
                withTransform({ if (abs(rot) > 1e-4f) rotate(rot, pivot) }) {
                    if (poly.size >= 3) drawPath(path, color.copy(alpha = fillAlpha))
                    drawPath(path, color, style = Stroke(if (selected) 2.4f else 1.25f))
                    if (selected) {
                        drawPath(path, Color.White.copy(alpha = 0.9f), style = Stroke(1.1f, pathEffect = dash))
                        for (pt in poly) {
                            val vx = pivot.x + (pt.x * zoom).toFloat()
                            val vy = pivot.y + (pt.y * zoom).toFloat()
                            drawRect(Color.White, Offset(vx - 4f, vy - 4f), Size(8f, 8f))
                            drawRect(Color.Black, Offset(vx - 4f, vy - 4f), Size(8f, 8f), style = Stroke(1f))
                        }
                    }
                }
            }
            line != null && line.isNotEmpty() -> {
                val path = Path().apply {
                    line.forEachIndexed { idx, pt ->
                        val sx = pivot.x + (pt.x * zoom).toFloat()
                        val sy = pivot.y + (pt.y * zoom).toFloat()
                        if (idx == 0) moveTo(sx, sy) else lineTo(sx, sy)
                    }
                }
                withTransform({ if (abs(rot) > 1e-4f) rotate(rot, pivot) }) {
                    drawPath(path, color, style = Stroke(if (selected) 2.8f else 1.7f))
                    if (selected) {
                        for (pt in line) {
                            val vx = pivot.x + (pt.x * zoom).toFloat()
                            val vy = pivot.y + (pt.y * zoom).toFloat()
                            drawRect(Color.White, Offset(vx - 4f, vy - 4f), Size(8f, 8f))
                            drawRect(Color.Black, Offset(vx - 4f, vy - 4f), Size(8f, 8f), style = Stroke(1f))
                        }
                    }
                }
            }
            textObj != null -> {
                val rw = (obj.width * zoom).toFloat()
                val rh = (obj.height * zoom).toFloat()
                withTransform({ if (abs(rot) > 1e-4f) rotate(rot, pivot) }) {
                    if (rw > 0f && rh > 0f) {
                        drawRect(color.copy(alpha = fillAlpha), pivot, Size(rw, rh))
                        drawRect(color.copy(alpha = if (selected) 0.95f else 0.5f), pivot, Size(rw, rh), style = Stroke(if (selected) 1.6f else 1f, pathEffect = dash))
                    }
                    val pxSize = ((textObj.pixelSize ?: 16) * zoom).coerceIn(6f, 64f)
                    if (!activelyZooming && textObj.text.isNotEmpty() && pxSize >= 6f) {
                        val tColor = parseTmxColor(textObj.color)?.copy(alpha = groupOpacity) ?: Color.White.copy(alpha = groupOpacity)
                        val deco = when {
                            textObj.underline && textObj.strikeout -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                            textObj.underline -> TextDecoration.Underline
                            textObj.strikeout -> TextDecoration.LineThrough
                            else -> TextDecoration.None
                        }
                        drawText(
                            textMeasurer = textMeasurer,
                            text = textObj.text.take(200),
                            topLeft = pivot + Offset(2f, 1f),
                            style = TextStyle(
                                color = tColor,
                                fontSize = pxSize.sp,
                                fontWeight = if (textObj.bold) FontWeight.Bold else FontWeight.Normal,
                                fontStyle = if (textObj.italic) FontStyle.Italic else FontStyle.Normal,
                                textDecoration = deco,
                                shadow = androidx.compose.ui.graphics.Shadow(Color.Black, Offset(1f, 1f), 1.5f),
                            ),
                        )
                    }
                }
            }
            entry.isPointLike -> {
                drawCircle(color, radius = if (selected) 6.5f else 5f, center = pivot)
                drawCircle(if (selected) Color.White else Color.Black, radius = if (selected) 6.5f else 5f, center = pivot, style = Stroke(if (selected) 1.8f else 1f))
            }
            obj.ellipse -> {
                val rw = (obj.width * zoom).toFloat()
                val rh = (obj.height * zoom).toFloat()
                withTransform({ if (abs(rot) > 1e-4f) rotate(rot, pivot) }) {
                    drawOval(color.copy(alpha = fillAlpha), pivot, Size(rw, rh))
                    drawOval(color, pivot, Size(rw, rh), style = Stroke(if (selected) 2.2f else 1.25f))
                }
            }
            !drewIcon || selected -> {
                val rw = if (obj.gid != null) (if (obj.width > 0.0) obj.width else map.tileWidth.toDouble()).toFloat() * zoom else (obj.width * zoom).toFloat()
                val rh = if (obj.gid != null) (if (obj.height > 0.0) obj.height else map.tileHeight.toDouble()).toFloat() * zoom else (obj.height * zoom).toFloat()
                val localTopLeft = if (obj.gid != null) Offset(pivot.x, pivot.y - rh) else pivot
                withTransform({ if (abs(rot) > 1e-4f) rotate(rot, pivot) }) {
                    drawRect(color.copy(alpha = fillAlpha), localTopLeft, Size(rw, rh))
                    drawRect(color, localTopLeft, Size(rw, rh), style = Stroke(if (selected) 2.2f else 1.15f))
                }
            }
        }

        if (selected && !obj.hasVertices) {
            drawRect(Color.White, offset - Offset(2f, 2f), Size(size.width + 4f, size.height + 4f), style = Stroke(1.4f, pathEffect = dash))
            if (obj.gid == null && !obj.point) {
                drawRect(Color.White, offset + Offset(size.width - 4f, size.height - 4f), Size(8f, 8f))
            }
        }

        if (!selected && !activelyZooming && zoom >= 0.35f && (entry.unit != null || !drewIcon) && !obj.isText && entry.label.isNotEmpty()) {
            pendingLabels += PendingLabelDraw(
                text = entry.label,
                objLeft = offset.x,
                objTop = offset.y,
                objWidth = size.width,
                objHeight = size.height,
                isPointOrSmall = entry.unit != null || entry.isPointLike || size.width < 36f || size.height < 18f,
                color = color,
                area = entry.area,
            )
        }
        return drewIcon
    }

    // Pass 1: Draw all non-selected object shapes from LARGEST area to SMALLEST area so inner small objects stay crisp on top.
    for (entry in entries) {
        if (entry.obj.id == selectedId) {
            selectedEntry = entry
            continue
        }
        drawSingleObject(entry, selected = false)
    }

    // Pass 2: Draw the selected object completely above all other shapes.
    selectedEntry?.let { sel ->
        selectedDrewIcon = drawSingleObject(sel, selected = true)
    }

    // Pass 3: Dedicated TOP-LEVEL labels pass (drawn AFTER every shape so fills/borders never obscure names).
    // Prioritize smallest/innermost objects first and avoid overlapping label piles with screen-space rect checks.
    if (pendingLabels.isNotEmpty()) {
        // pendingLabels was collected largest->smallest; iterate in reverse so smallest/innermost labels win!
        val placedRects = FloatArray(MAX_VISIBLE_LABELS * 4)
        var placedCount = 0
        for (i in pendingLabels.lastIndex downTo 0) {
            if (placedCount >= MAX_VISIBLE_LABELS) break
            val item = pendingLabels[i]
            val layout = labelCache.measure(textMeasurer, item.text, item.color, fontSizeSp, bold = false)
            val lw = layout.size.width.toFloat()
            val lh = layout.size.height.toFloat()
            val px = if (item.isPointOrSmall) {
                item.objLeft + item.objWidth * 0.5f - lw * 0.5f
            } else {
                item.objLeft + 3f
            }
            val py = if (item.isPointOrSmall) {
                item.objTop - lh - 4f
            } else {
                item.objTop + 2f
            }
            if (px + lw < 0f || py + lh < 0f || px > viewW || py > viewH) continue
            val rLeft = px - 2f
            val rTop = py - 1f
            val rRight = px + lw + 2f
            val rBottom = py + lh + 1f
            var overlaps = false
            for (p in 0 until placedCount) {
                val base = p * 4
                if (rLeft < placedRects[base + 2] && rRight > placedRects[base] &&
                    rTop < placedRects[base + 3] && rBottom > placedRects[base + 1]
                ) {
                    overlaps = true
                    break
                }
            }
            if (overlaps) continue
            val base = placedCount * 4
            placedRects[base] = rLeft
            placedRects[base + 1] = rTop
            placedRects[base + 2] = rRight
            placedRects[base + 3] = rBottom
            placedCount++

            drawRect(
                color = Color(0x9E0B1017),
                topLeft = Offset(rLeft, rTop),
                size = Size(lw + 4f, lh + 2f),
            )
            drawText(layout, topLeft = Offset(px, py))
        }
    }

    // Pass 4: Selected object name callout — ALWAYS on the very top layer with accurate measured pill geometry.
    selectedEntry?.let { sel ->
        val obj = sel.obj
        val label = sel.label
        val forceShow = state.alwaysShowSelectedObjectName
        val shouldShow = label.isNotEmpty() && (forceShow || (zoom >= 0.35f && (sel.unit != null || !selectedDrewIcon) && !obj.isText))
        if (shouldShow) {
            val offset = Offset((ox + sel.bx * zoom).toFloat(), (oy + sel.by * zoom).toFloat())
            val size = Size((sel.bw * zoom).toFloat(), (sel.bh * zoom).toFloat())
            val accent = Color.fromArgb(sel.colorArgb)
            val layout = labelCache.measure(textMeasurer, label, Color.White, fontSizeSp, bold = true)
            val lw = layout.size.width.toFloat()
            val lh = layout.size.height.toFloat()
            val padX = 6f
            val padY = 3f
            val boxW = lw + padX * 2f
            val boxH = lh + padY * 2f
            val desiredX = offset.x + size.width * 0.5f - boxW * 0.5f
            val aboveY = offset.y - boxH - 8f
            val belowY = offset.y + size.height + 8f
            val desiredY = if (aboveY >= 4f) aboveY else belowY
            val clampedX = desiredX.coerceIn(4f, max(4f, viewW - boxW - 4f))
            val clampedY = desiredY.coerceIn(4f, max(4f, viewH - boxH - 4f))
            val boxTopLeft = Offset(clampedX, clampedY)
            drawRect(
                color = Color(0xEB0A1017),
                topLeft = boxTopLeft,
                size = Size(boxW, boxH),
            )
            drawRect(
                color = accent,
                topLeft = boxTopLeft,
                size = Size(boxW, boxH),
                style = Stroke(1.6f),
            )
            drawText(layout, topLeft = Offset(clampedX + padX, clampedY + padY))
        }
    }
}

private const val MAX_VISIBLE_LABELS = 140

/** Draws unit icons from the official atlases, or the tile of a gid object (with flip flags & Tiled rotation pivot). */
private fun DrawScope.drawObjectImage(
    state: EditorState,
    entry: ObjectRenderEntry,
    offset: Offset,
    size: Size,
    pivot: Offset,
    rot: Float,
    unitIconCache: UnitIconCache,
): Boolean {
    val map = state.map ?: return false
    val obj = entry.obj
    val gid = obj.gid
    val unit = entry.unit
    if (unit == null) {
        if (gid == null) return false
        val tileset = map.tilesetFor(gid) ?: return false
        val bitmap = state.image(tileset)?.bitmap ?: return false
        val source = tileset.sourceRect(rawGid(gid) - tileset.firstGid)
        if (source[0] + source[2] > bitmap.width || source[1] + source[3] > bitmap.height) return false
        val rw = max(1f, ((if (obj.width > 0.0) obj.width else map.tileWidth.toDouble()) * state.zoom).toFloat())
        val rh = max(1f, ((if (obj.height > 0.0) obj.height else map.tileHeight.toDouble()) * state.zoom).toFloat())
        val flipH = (gid and FLIP_H) != 0
        val flipV = (gid and FLIP_V) != 0
        val flipD = (gid and FLIP_D) != 0
        withTransform({
            if (abs(rot) > 1e-4f) rotate(rot, pivot)
            val cx = pivot.x + rw / 2f
            val cy = pivot.y - rh / 2f
            if (flipH || flipV || flipD) {
                translate(cx, cy)
                if (flipD) {
                    rotate(90f, Offset.Zero)
                    scale(-1f, 1f, Offset.Zero)
                }
                scale(if (flipH) -1f else 1f, if (flipV) -1f else 1f, Offset.Zero)
                translate(-cx, -cy)
            }
        }) {
            drawImage(
                bitmap,
                IntOffset(source[0], source[1]),
                IntSize(source[2], source[3]),
                IntOffset(pivot.x.roundToInt(), (pivot.y - rh).roundToInt()),
                IntSize(rw.roundToInt(), rh.roundToInt()),
                filterQuality = FilterQuality.None,
            )
        }
        return true
    }
    val bitmap = unitIconCache.image(unit.type, unit.teamId) ?: return false
    val cell = map.tileWidth * state.zoom
    val extent = max(size.width, size.height).takeIf { it > 0f } ?: cell
    val side = max(8f, min(extent, cell * 1.6f))
    val center = offset + Offset(size.width / 2f, size.height / 2f)
    val topLeft = center - Offset(side / 2f, side / 2f)
    rotate(rot, center) {
        drawImage(
            bitmap, IntOffset.Zero, IntSize(bitmap.width, bitmap.height),
            IntOffset(topLeft.x.toInt(), topLeft.y.toInt()), IntSize(side.toInt(), side.toInt()),
            alpha = entry.groupOpacity,
            filterQuality = FilterQuality.None,
        )
    }
    return true
}

private fun DrawScope.drawSymmetryGuides(state: EditorState) {
    val map = state.map ?: return
    val mode = state.symmetryMode
    if (mode == SymmetryMode.NONE) return
    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
    val guideColor = Color(0xAA4CE8FF)
    val ox = state.offsetX
    val oy = state.offsetY
    val mapW = map.pixelWidth * state.zoom
    val mapH = map.pixelHeight * state.zoom
    val midX = ox + mapW / 2f
    val midY = oy + mapH / 2f
    if (mode == SymmetryMode.MIRROR_X || mode == SymmetryMode.MIRROR_XY || mode == SymmetryMode.ROTATE_180) {
        drawLine(guideColor, Offset(midX, oy), Offset(midX, oy + mapH), strokeWidth = 1.5f, pathEffect = dash)
    }
    if (mode == SymmetryMode.MIRROR_Y || mode == SymmetryMode.MIRROR_XY || mode == SymmetryMode.ROTATE_180) {
        drawLine(guideColor, Offset(ox, midY), Offset(ox + mapW, midY), strokeWidth = 1.5f, pathEffect = dash)
    }
    if (mode == SymmetryMode.ROTATE_180) {
        drawCircle(guideColor, radius = 8f, center = Offset(midX, midY), style = Stroke(2f))
    }
}

private fun DrawScope.drawToolPreview(state: EditorState, interaction: CanvasInteraction, hoverX: Float, hoverY: Float, unitIconCache: UnitIconCache) {
    val map = state.map ?: return
    val zoom = state.zoom
    val cellW = map.tileWidth * zoom
    val cellH = map.tileHeight * zoom
    fun tileScreen(tx: Int, ty: Int) = Offset(state.offsetX + tx * cellW, state.offsetY + ty * cellH)
    if (interaction.mode == DragMode.PICK_RECT) {
        val endX = floor((interaction.lastX - state.offsetX) / cellW).toInt()
        val endY = floor((interaction.lastY - state.offsetY) / cellH).toInt()
        val x0 = min(interaction.startTileX, endX); val y0 = min(interaction.startTileY, endY)
        val x1 = max(interaction.startTileX, endX); val y1 = max(interaction.startTileY, endY)
        val color = Color(0xFF66CCFF)
        drawRect(color.copy(alpha = 0.18f), tileScreen(x0, y0), Size((x1 - x0 + 1) * cellW, (y1 - y0 + 1) * cellH))
        drawRect(color, tileScreen(x0, y0), Size((x1 - x0 + 1) * cellW, (y1 - y0 + 1) * cellH), style = Stroke(2f))
        return
    }
    if (interaction.mode == DragMode.RECT) {
        val endX = floor((interaction.lastX - state.offsetX) / cellW).toInt()
        val endY = floor((interaction.lastY - state.offsetY) / cellH).toInt()
        val color = if (state.shapeUseAutoTile) Color(0xFF4CE8FF) else Color(0xFFFFCC33)
        if (state.shapeKind == ShapeKind.RECT_FILLED && state.symmetryMode == SymmetryMode.NONE) {
            val x0 = min(interaction.startTileX, endX); val y0 = min(interaction.startTileY, endY)
            val x1 = max(interaction.startTileX, endX); val y1 = max(interaction.startTileY, endY)
            drawRect(color.copy(alpha = 0.22f), tileScreen(x0, y0), Size((x1 - x0 + 1) * cellW, (y1 - y0 + 1) * cellH))
            drawRect(color, tileScreen(x0, y0), Size((x1 - x0 + 1) * cellW, (y1 - y0 + 1) * cellH), style = Stroke(2f))
        } else {
            val cells = ShapeGeometry.cells(state.shapeKind, interaction.startTileX, interaction.startTileY, endX, endY)
            val maxDraw = 4096
            var drawn = 0
            for ((cx, cy) in cells) {
                for ((mx, my) in SymmetryOps.expandTile(cx, cy, map.width, map.height, state.symmetryMode)) {
                    if (mx !in 0 until map.width || my !in 0 until map.height) continue
                    val pt = tileScreen(mx, my)
                    drawRect(color.copy(alpha = 0.28f), pt, Size(cellW, cellH))
                    if (cellW >= 6f) drawRect(color.copy(alpha = 0.7f), pt, Size(cellW, cellH), style = Stroke(1f))
                    if (++drawn >= maxDraw) return
                }
            }
        }
        return
    }
    if (interaction.mode == DragMode.OBJECT_CREATE) {
        val left = min(interaction.startX, interaction.lastX); val top = min(interaction.startY, interaction.lastY)
        drawRect(Color(0xFF80FFB0), Offset(left, top), Size(abs(interaction.lastX - interaction.startX), abs(interaction.lastY - interaction.startY)), style = Stroke(2f))
        return
    }
    if (hoverX.isNaN() || interaction.mode == DragMode.PAN || interaction.mode == DragMode.PINCH) return
    val tx = floor((hoverX - state.offsetX) / cellW).toInt()
    val ty = floor((hoverY - state.offsetY) / cellH).toInt()
    when (state.tool) {
        Tool.BRUSH -> {
            val stamp = state.stamp
            val s = state.brushSize.coerceIn(1, 9)
            val w = if (stamp != null) max(stamp.width, s) else s
            val h = if (stamp != null) max(stamp.height, s) else s
            val sx = if (s > 1) tx - w / 2 else tx
            val sy = if (s > 1) ty - h / 2 else ty
            if (stamp != null && s == 1) drawStampGhost(state, stamp, sx, sy)
            for ((mx, my) in SymmetryOps.expandTile(tx, ty, map.width, map.height, state.symmetryMode)) {
                val primary = mx == tx && my == ty
                val bx = if (s > 1) mx - w / 2 else mx
                val by = if (s > 1) my - h / 2 else my
                drawRect(if (primary) Color(0xCCFFFFFF) else Color(0x884CE8FF), tileScreen(bx, by), Size(w * cellW, h * cellH), style = Stroke(1.5f))
            }
        }
        Tool.RECT, Tool.FILL -> {
            val stamp = state.stamp
            if (stamp != null) drawStampGhost(state, stamp, tx, ty)
            val w = stamp?.width ?: 1; val h = stamp?.height ?: 1
            for ((mx, my) in SymmetryOps.expandTile(tx, ty, map.width, map.height, state.symmetryMode)) {
                val primary = mx == tx && my == ty
                drawRect(if (primary) Color(0xCCFFFFFF) else Color(0x884CE8FF), tileScreen(mx, my), Size(w * cellW, h * cellH), style = Stroke(1f))
            }
        }
        Tool.AUTOTILE -> {
            val macro = state.activeMacroPreset()
            if (macro != null) {
                val tint = Color(macro.colorArgb.toInt())
                val footprint = MacroBrushEngine.sampleFootprint(tx, ty, macro.radius, macro.shape, density = 1f)
                for ((cx, cy) in footprint) {
                    for ((mx, my) in SymmetryOps.expandTile(cx, cy, map.width, map.height, state.symmetryMode)) {
                        if (mx !in 0 until map.width || my !in 0 until map.height) continue
                        val primary = mx == cx && my == cy
                        drawRect(tint.copy(alpha = if (primary) 0.25f else 0.14f), tileScreen(mx, my), Size(cellW, cellH))
                    }
                }
                val r = macro.radius.coerceIn(0, 8)
                drawRect(tint, tileScreen(tx - r, ty - r), Size((r * 2 + 1) * cellW, (r * 2 + 1) * cellH), style = Stroke(1.5f))
            } else {
                val r = state.autoTileRadius.coerceIn(0, 8)
                val side = (r * 2 + 1)
                val swatch = AutoTileEngine.terrainById(state.autoTileTerrainId)?.swatchArgb ?: 0xFF40D0FF
                val tint = Color(swatch.toInt())
                for ((mx, my) in SymmetryOps.expandTile(tx, ty, map.width, map.height, state.symmetryMode)) {
                    val primary = mx == tx && my == ty
                    drawRect(tint.copy(alpha = if (primary) 0.25f else 0.14f), tileScreen(mx - r, my - r), Size(side * cellW, side * cellH))
                    drawRect(tint.copy(alpha = if (primary) 1f else 0.65f), tileScreen(mx - r, my - r), Size(side * cellW, side * cellH), style = Stroke(2f))
                }
            }
        }
        Tool.ERASE -> {
            val s = state.eraserSize.coerceIn(1, 9)
            for ((mx, my) in SymmetryOps.expandTile(tx, ty, map.width, map.height, state.symmetryMode)) {
                val ex = if (s > 1) mx - s / 2 else mx
                val ey = if (s > 1) my - s / 2 else my
                drawRect(Color(0x28FF6060), tileScreen(ex, ey), Size(s * cellW, s * cellH))
                drawRect(Color(0xCCFF6060), tileScreen(ex, ey), Size(s * cellW, s * cellH), style = Stroke(1.5f))
            }
        }
        Tool.PICKER -> drawRect(Color(0xCC66CCFF), tileScreen(tx, ty), Size(cellW, cellH), style = Stroke(1.5f))
        Tool.UNIT -> state.unitPreset?.let { preset ->
            val unitName = preset.customUnit ?: preset.unit
            val live = unitIconCache.image(unitName, state.placeTeam.toIntOrNull() ?: -1)
            val snapOn = state.snapObjectsToGrid != shiftHeld
            val topLeft = if (snapOn) tileScreen(tx, ty) else Offset(hoverX - cellW / 2f, hoverY - cellH / 2f)
            if (live != null) {
                drawImage(
                    live, IntOffset.Zero, IntSize(live.width, live.height),
                    IntOffset(topLeft.x.toInt(), topLeft.y.toInt()), IntSize(max(12, cellW.toInt()), max(12, cellH.toInt())),
                    alpha = 0.65f, filterQuality = FilterQuality.None,
                )
            }
            drawRect(Color(0xCCC0F060), topLeft, Size(cellW, cellH), style = Stroke(1.5f))
        }
        else -> Unit
    }
}

private fun DrawScope.drawStampGhost(state: EditorState, stamp: Stamp, tx: Int, ty: Int) {
    val map = state.map ?: return
    if (stamp.width * stamp.height > 256) return
    val zoom = state.zoom
    for (sy in 0 until stamp.height) for (sx in 0 until stamp.width) {
        val gid = stamp[sx, sy]
        val raw = rawGid(gid)
        if (raw == 0) continue
        val tileset = map.tilesetFor(raw) ?: continue
        val image = state.image(tileset) ?: continue
        val source = tileset.sourceRect(raw - tileset.firstGid)
        if (source[0] + source[2] > image.bitmap.width || source[1] + source[3] > image.bitmap.height) continue
        val left = state.offsetX + (tx + sx) * map.tileWidth * zoom
        val top = state.offsetY + ((ty + sy + 1) * map.tileHeight - tileset.tileHeight) * zoom
        drawImage(
            image.bitmap, IntOffset(source[0], source[1]), IntSize(source[2], source[3]),
            IntOffset(left.toInt(), top.toInt()), IntSize(max(1, (tileset.tileWidth * zoom).toInt()), max(1, (tileset.tileHeight * zoom).toInt())),
            alpha = 0.6f, filterQuality = FilterQuality.None,
        )
    }
}

@Composable
private fun Minimap(state: EditorState, renderer: TileRenderer, modifier: Modifier, frame: () -> Int) {
    val map = state.map ?: return
    val maxSide = 180f
    val scale = min(maxSide / map.pixelWidth, maxSide / map.pixelHeight)
    val width = (map.pixelWidth * scale).coerceAtLeast(1f).dp
    val height = (map.pixelHeight * scale).coerceAtLeast(1f).dp
    Canvas(
        modifier
            .size(width, height)
            .background(Color(0xCC000000))
            .border(1.dp, Color(0x88FFFFFF))
            .pointerInput(map) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        if (change.pressed && (event.type == PointerEventType.Press || event.type == PointerEventType.Move)) {
                            val fx = (change.position.x / size.width).coerceIn(0f, 1f)
                            val fy = (change.position.y / size.height).coerceIn(0f, 1f)
                            state.centerOn(fx * map.pixelWidth.toDouble(), fy * map.pixelHeight.toDouble())
                        }
                        event.changes.forEach { it.consume() }
                    }
                }
            },
    ) {
        state.tileRevision
        state.structureRevision
        clipRect {
            frame()
            val sx = size.width / map.pixelWidth
            val sy = size.height / map.pixelHeight
            with(renderer) { drawTiles(min(sx, sy), 0f, 0f, minimap = true) }
            val left = (-state.offsetX / state.zoom) * sx
            val top = (-state.offsetY / state.zoom) * sy
            val w = (state.viewportWidth / state.zoom) * sx
            val h = (state.viewportHeight / state.zoom) * sy
            drawRect(Color(0xFFFFE066), Offset(left, top), Size(w, h), style = Stroke(1.5f))
        }
    }
}
