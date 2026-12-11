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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed as isPointerShiftPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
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
import io.github.rwpp.mapeditor.platform.imageBitmapFromArgb
import io.github.rwpp.mapeditor.tmx.TmxObject
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.rawGid
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

private enum class DragMode { NONE, PAN, PINCH, PAINT, AUTOTILE, ERASE, RECT, PICK_RECT, OBJECT_MOVE, OBJECT_RESIZE, OBJECT_CREATE }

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
    val overview = remember(state) { MapOverview(state) }
    val interaction = remember { CanvasInteraction() }
    val focusRequester = remember { FocusRequester() }
    val textMeasurer = rememberTextMeasurer(64)
    var hoverX by remember { mutableStateOf(Float.NaN) }
    var hoverY by remember { mutableStateOf(Float.NaN) }
    var dragPreview by remember { mutableIntStateOf(0) }
    var frameTick by remember { mutableIntStateOf(0) }
    val unitBitmaps = remember(state) { HashMap<String, ImageBitmap?>() }

    LaunchedEffect(renderer) {
        while (true) {
            withFrameMillis { if (renderer.pending) frameTick++ }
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
                if (selected != null) {
                    val (ox, oy, ow, oh) = state.objectBounds(selected)
                    val handle = 8.0 / state.zoom
                    if (selected.gid == null && !selected.point && abs(wx - (ox + ow)) <= handle && abs(wy - (oy + oh)) <= handle) {
                        interaction.mode = DragMode.OBJECT_RESIZE
                        interaction.target = selected
                        interaction.targetBefore = selected.copy()
                        return
                    }
                }
                val hit = state.objectAt(wx, wy, 3.0 / state.zoom)
                if (hit != null && state.createObjectType == null) {
                    state.select(hit.first, hit.second.id)
                    interaction.mode = DragMode.OBJECT_MOVE
                    interaction.target = hit.second
                    interaction.targetBefore = hit.second.copy()
                } else if (state.createObjectType != null) {
                    interaction.mode = DragMode.OBJECT_CREATE
                } else {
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
            else -> Unit
        }
        interaction.lastX = x; interaction.lastY = y
        if (interaction.mode != DragMode.NONE) dragPreview++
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
            .pointerInput(state) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size >= 2) {
                            // Two-finger pinch-to-zoom & pan for Android / touchscreens.
                            val p0 = pressed[0].position
                            val p1 = pressed[1].position
                            val cx = (p0.x + p1.x) / 2f
                            val cy = (p0.y + p1.y) / 2f
                            val dist = kotlin.math.hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble()).toFloat().coerceAtLeast(1f)
                            if (interaction.mode != DragMode.PINCH) {
                                if (interaction.mode == DragMode.PAINT || interaction.mode == DragMode.AUTOTILE || interaction.mode == DragMode.ERASE) {
                                    state.commitStroke(
                                        when (interaction.mode) {
                                            DragMode.ERASE -> "mapeditor.history.erase"
                                            DragMode.AUTOTILE -> "mapeditor.history.autotile"
                                            else -> "mapeditor.history.paint"
                                        },
                                    )
                                }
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
                        if (interaction.mode == DragMode.PINCH) {
                            if (pressed.isEmpty()) interaction.mode = DragMode.NONE
                            event.changes.forEach { it.consume() }
                            continue
                        }

                        val change = event.changes.firstOrNull() ?: continue
                        val position = change.position
                        shiftHeld = event.keyboardModifiers.isPointerShiftPressed
                        val anyButtonDown = event.buttons.isPrimaryPressed || event.buttons.isSecondaryPressed || event.buttons.isTertiaryPressed
                        when (event.type) {
                            PointerEventType.Press -> {
                                runCatching { focusRequester.requestFocus() }
                                // Recover cleanly if a previous drag missed its Release event.
                                if (interaction.mode != DragMode.NONE) release(position.x, position.y)
                                val primary = event.buttons.isPrimaryPressed
                                val middle = !primary && event.buttons.isTertiaryPressed
                                val secondary = !primary && !middle && event.buttons.isSecondaryPressed
                                press(position.x, position.y, secondary = secondary, middle = middle)
                                change.consume()
                            }
                            PointerEventType.Move -> {
                                if (interaction.mode != DragMode.NONE && pressed.isEmpty() && !anyButtonDown) {
                                    release(position.x, position.y)
                                }
                                move(position.x, position.y)
                                if (interaction.mode != DragMode.NONE) change.consume()
                            }
                            PointerEventType.Release -> {
                                if (interaction.mode != DragMode.NONE && (pressed.isEmpty() || !anyButtonDown)) {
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
                                    release(position.x, position.y)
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
                if (state.showObjects) drawObjects(state, textMeasurer, unitBitmaps)
                drawToolPreview(state, interaction, hoverX, hoverY)
            }
        }
        if (state.showMinimap && state.map != null) {
            Minimap(state, overview, Modifier.align(Alignment.BottomStart).padding(8.dp))
        }
    }
}

private var shiftHeld = false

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

private fun DrawScope.drawObjects(state: EditorState, textMeasurer: androidx.compose.ui.text.TextMeasurer, unitBitmaps: HashMap<String, ImageBitmap?>) {
    val map = state.map ?: return
    val zoom = state.zoom
    var labels = 0
    val selectedGroup = state.activeObjectGroupIndex
    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))
    for ((index, item) in map.layers.withIndex()) {
        val group = item as? TmxObjectGroup ?: continue
        if (!group.visible || group.opacity <= 0f) continue
        for (obj in group.objects) {
            if (!obj.visible) continue
            val bounds = state.objectBounds(obj)
            val (offset, size) = worldRect(state, bounds[0], bounds[1], bounds[2], bounds[3])
            if (offset.x > this.size.width + 40 || offset.y > this.size.height + 40 || offset.x + size.width < -40 || offset.y + size.height < -40) continue
            val color = Color.fromArgb(ObjectTypes.color(obj)).copy(alpha = group.opacity)
            val selected = index == selectedGroup && obj.id == state.selectedObjectId
            val drewIcon = drawObjectImage(state, obj, offset, size, unitBitmaps)
            if (obj.point || (bounds[2] <= 0.0 && bounds[3] <= 0.0)) {
                drawCircle(color, radius = 5f, center = offset)
                drawCircle(Color.Black, radius = 5f, center = offset, style = Stroke(1f))
            } else if (!drewIcon || selected) {
                drawRect(color.copy(alpha = 0.14f * group.opacity), offset, size)
                drawRect(color, offset, size, style = Stroke(if (selected) 2f else 1f, pathEffect = if (obj.ellipse) dash else null))
            }
            if (selected) {
                drawRect(Color.White, offset - Offset(2f, 2f), Size(size.width + 4f, size.height + 4f), style = Stroke(1f, pathEffect = dash))
                if (obj.gid == null && !obj.point) {
                    drawRect(Color.White, offset + Offset(size.width - 4f, size.height - 4f), Size(8f, 8f))
                }
            }
            val label = obj.name.ifBlank { ObjectTypes.effectiveType(obj) }
            if (label.isNotEmpty() && labels < 400 && (size.width >= 28f || selected) && zoom >= 0.35f && !drewIcon) {
                labels++
                drawText(
                    textMeasurer, label.take(40), topLeft = offset + Offset(2f, 1f),
                    style = TextStyle(color = color, fontSize = 10.sp, shadow = androidx.compose.ui.graphics.Shadow(Color.Black, Offset(1f, 1f), 1f)),
                )
            }
        }
    }
}

/** Draws unit icons from the official atlases, or the tile of a gid object. */
private fun DrawScope.drawObjectImage(state: EditorState, obj: TmxObject, offset: Offset, size: Size, unitBitmaps: HashMap<String, ImageBitmap?>): Boolean {
    val map = state.map ?: return false
    var bitmap: ImageBitmap? = null
    var source: IntArray? = null
    val gid = obj.gid
    if (gid != null) {
        val tileset = map.tilesetFor(gid)
        val image = tileset?.let { state.image(it) }
        if (tileset != null && image != null) {
            bitmap = image.bitmap
            source = tileset.sourceRect(rawGid(gid) - tileset.firstGid)
        }
    } else if (obj.isUnit) {
        val unitName = obj.properties["customUnit"]?.takeIf { it.isNotBlank() }
            ?: obj.properties["unit"]?.takeIf { it.isNotBlank() }
        val teamId = obj.properties["team"]?.toIntOrNull() ?: -1
        val live = unitName?.let { UnitTypeIconBridge.loadUnitTypeIcon?.invoke(it, teamId) }
        if (live != null) {
            bitmap = live
            source = intArrayOf(0, 0, live.width, live.height)
        } else {
            val preview = runCatching { state.services.units.forObject(obj) }.getOrNull()
            if (preview != null) {
                bitmap = unitBitmaps.getOrPut(preview.tileset.image.lowercase()) {
                    state.services.unitAtlas(preview.tileset.image)?.let { imageBitmapFromArgb(it.width, it.height, it.pixels) }
                }
                source = preview.tileset.sourceRect(preview.localId)
            }
        }
    }
    if (bitmap == null || source == null) return false
    if (source[0] + source[2] > bitmap.width || source[1] + source[3] > bitmap.height) return false
    val side = max(8f, min(max(size.width, size.height), map.tileWidth * state.zoom * 1.6f))
    val center = offset + Offset(size.width / 2f, size.height / 2f)
    val topLeft = center - Offset(side / 2f, side / 2f)
    val rotation = obj.rotation?.toFloat() ?: 0f
    rotate(rotation, center) {
        drawImage(
            bitmap, IntOffset(source[0], source[1]), IntSize(source[2], source[3]),
            IntOffset(topLeft.x.toInt(), topLeft.y.toInt()), IntSize(side.toInt(), side.toInt()),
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

private fun DrawScope.drawToolPreview(state: EditorState, interaction: CanvasInteraction, hoverX: Float, hoverY: Float) {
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
    if (hoverX.isNaN() || interaction.mode == DragMode.PAN) return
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
            val live = UnitTypeIconBridge.loadUnitTypeIcon?.invoke(unitName, state.placeTeam.toIntOrNull() ?: -1)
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
private fun Minimap(state: EditorState, overview: MapOverview, modifier: Modifier) {
    val map = state.map ?: return
    val maxSide = 180f
    val scale = min(maxSide / map.width, maxSide / map.height)
    val width = (map.width * scale).dp
    val height = (map.height * scale).dp
    var dragging by remember { mutableStateOf(false) }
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
                        val jump = event.type == PointerEventType.Press || (dragging && event.type == PointerEventType.Move)
                        if (event.type == PointerEventType.Press) dragging = true
                        if (event.type == PointerEventType.Release) dragging = false
                        if (jump) {
                            val fx = (change.position.x / size.width).coerceIn(0f, 1f)
                            val fy = (change.position.y / size.height).coerceIn(0f, 1f)
                            state.centerOn(fx * map.pixelWidth.toDouble(), fy * map.pixelHeight.toDouble())
                        }
                        if (event.type != PointerEventType.Move || dragging) change.consume()
                    }
                }
            },
    ) {
        state.tileRevision
        state.structureRevision
        clipRect {
            overview.update()?.let { bitmap ->
                drawImage(bitmap, IntOffset.Zero, IntSize(bitmap.width, bitmap.height), IntOffset.Zero, IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.None)
            }
            val sx = size.width / map.pixelWidth
            val sy = size.height / map.pixelHeight
            val left = (-state.offsetX / state.zoom) * sx
            val top = (-state.offsetY / state.zoom) * sy
            val w = (state.viewportWidth / state.zoom) * sx
            val h = (state.viewportHeight / state.zoom) * sy
            drawRect(Color(0xFFFFE066), Offset(left, top), Size(w, h), style = Stroke(1.5f))
        }
    }
}
