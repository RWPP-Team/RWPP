/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/components/TilesetPanel.vue), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroBadge
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroDropdownMenu
import io.github.rwpp.api.ui.aero.AeroHeader
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AeroTextField
import io.github.rwpp.api.ui.aero.AnimatedDialog
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.editor.Stamp
import io.github.rwpp.mapeditor.editor.Tool
import io.github.rwpp.mapeditor.game.BuiltinTilesets
import io.github.rwpp.mapeditor.game.LibraryTilesetEntry
import io.github.rwpp.mapeditor.game.TilesetSourceKind
import io.github.rwpp.mapeditor.tmx.TmxOptimizer
import io.github.rwpp.mapeditor.tmx.TmxTileset
import io.github.rwpp.mapeditor.tmx.rawGid
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Tileset selector, built-in/custom tileset management, and draggable multi-tile stamp palette. */
@Composable
fun TilesetPanel(
    state: EditorState,
    actions: EditorActions,
    modifier: Modifier = Modifier,
    embedded: Boolean = false,
) {
    state.structureRevision
    val map = state.map
    val colors = MaterialTheme.colorScheme
    val memory = state.services.tilesetMemory
    var showBuiltinPicker by remember { mutableStateOf(false) }
    var showLibraryPicker by remember { mutableStateOf(false) }
    var showManagerDialog by remember { mutableStateOf(false) }
    var editingTileLocalId by remember { mutableStateOf<Int?>(null) }
    var tileScale by remember(memory) { mutableFloatStateOf(memory.tileScale) }

    val body: @Composable () -> Unit = {
        BoxWithConstraints(if (embedded) Modifier.fillMaxSize() else Modifier.fillMaxSize().padding(8.dp)) {
            val wholeScroll = maxHeight < 360.dp
            val panelScroll = rememberScrollState()
            val paletteHeight = maxOf(190.dp, (maxHeight - 28.dp).coerceAtMost(280.dp))

            Column(
                modifier = if (wholeScroll) {
                    Modifier.fillMaxSize().padding(end = 10.dp).verticalScroll(panelScroll)
                } else {
                    Modifier.fillMaxSize()
                },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!embedded) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AeroHeader(title = "TILESETS", tag = "PALETTE", modifier = Modifier.weight(1f))
                        AeroBadge(text = "${map?.tilesets?.size ?: 0}", color = colors.secondary)
                    }
                    AeroDivider()
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    EditorButton(
                        text = readI18n("mapeditor.tileset.addBuiltin"),
                        onClick = { showBuiltinPicker = true },
                        modifier = Modifier.weight(1f),
                        enabled = map != null,
                        height = if (wholeScroll) 26.dp else 28.dp,
                    )
                    EditorButton(
                        text = readI18n("mapeditor.tileset.quickOpen"),
                        onClick = { showLibraryPicker = true },
                        modifier = Modifier.weight(1f),
                        enabled = map != null,
                        height = if (wholeScroll) 26.dp else 28.dp,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    EditorButton(
                        text = readI18n("mapeditor.tileset.importPng"),
                        onClick = { actions.importTileset() },
                        modifier = Modifier.weight(1f),
                        enabled = map != null,
                        height = if (wholeScroll) 24.dp else 26.dp,
                    )
                    EditorButton(
                        text = readI18n("mapeditor.tileset.manage"),
                        onClick = { showManagerDialog = true },
                        modifier = Modifier.weight(1f),
                        enabled = map != null,
                        accentColor = colors.secondary,
                        height = if (wholeScroll) 24.dp else 26.dp,
                    )
                }

                if (map == null || map.tilesets.isEmpty()) {
                    Text(
                        text = readI18n("mapeditor.tileset.empty"),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    val activeIndex = state.activeTilesetIndex.coerceIn(0, map.tilesets.lastIndex)
                    val tileset = map.tilesets[activeIndex]
                    val names = map.tilesets.mapIndexed { idx, ts ->
                        val tag = when {
                            ts.missing -> " [!]"
                            ts.builtin -> ""
                            else -> " [EMBED]"
                        }
                        "${idx + 1}. ${ts.name.ifBlank { ts.image.ifBlank { "#$idx" } }}$tag"
                    }

                    val canStepTileset = map.tilesets.size > 1
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AeroDropdownMenu(
                            label = "",
                            items = names,
                            selectedIndex = activeIndex,
                            onItemSelected = { state.selectTileset(it) },
                            modifier = Modifier.weight(1f),
                        )
                        Column(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            EditorButton(
                                text = "▲",
                                onClick = { state.stepTileset(-1) },
                                enabled = canStepTileset,
                                modifier = Modifier.width(30.dp),
                                height = 23.dp,
                                fontSize = 10.sp,
                                contentPadding = PaddingValues(0.dp),
                            )
                            EditorButton(
                                text = "▼",
                                onClick = { state.stepTileset(1) },
                                enabled = canStepTileset,
                                modifier = Modifier.width(30.dp),
                                height = 23.dp,
                                fontSize = 10.sp,
                                contentPadding = PaddingValues(0.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${tileset.tileWidth}x${tileset.tileHeight} · ${tileset.tileCount}t · gid ${tileset.firstGid}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        EditorButton(
                            text = "-",
                            onClick = {
                                tileScale = (tileScale - 0.25f).coerceAtLeast(0.75f)
                                memory.tileScale = tileScale
                                memory.save()
                            },
                            height = 24.dp,
                        )
                        EditorButton(
                            text = "+",
                            onClick = {
                                tileScale = (tileScale + 0.25f).coerceAtMost(3f)
                                memory.tileScale = tileScale
                                memory.save()
                            },
                            height = 24.dp,
                        )
                        EditorButton(
                            text = readI18n("mapeditor.common.delete"),
                            isDanger = true,
                            onClick = { state.removeTileset(activeIndex) },
                            height = 24.dp,
                        )
                    }

                    if (tileset.missing) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = readI18n("mapeditor.tileset.missingHint", tileset.image.ifBlank { tileset.source.orEmpty() }),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.error,
                                modifier = Modifier.weight(1f),
                            )
                            EditorButton(
                                text = readI18n("mapeditor.tileset.attachPng"),
                                onClick = { actions.attachTilesetImage(activeIndex) },
                            )
                        }
                    } else {
                        TilesetPaletteCanvas(
                            state = state,
                            tileset = tileset,
                            scale = tileScale,
                            modifier = when {
                                wholeScroll -> Modifier.fillMaxWidth().height(paletteHeight)
                                embedded -> Modifier.fillMaxWidth().weight(1f)
                                else -> Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 120.dp, max = 340.dp)
                            },
                        )
                    }
                }

                state.stamp?.let { stamp ->
                    val currentMap = state.map
                    val activeTs = currentMap?.tilesets?.getOrNull(state.activeTilesetIndex.coerceIn(0, (currentMap.tilesets.size - 1).coerceAtLeast(0)))
                    val firstRaw = rawGid(stamp.gids.firstOrNull() ?: 0)
                    val selLocal = if (activeTs != null && firstRaw in activeTs.firstGid..activeTs.lastGid) {
                        firstRaw - activeTs.firstGid
                    } else {
                        null
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val propCount = if (activeTs != null && selLocal != null) activeTs.tileProperties[selLocal]?.size ?: 0 else 0
                        val infoText = if (propCount > 0) {
                            "${readI18n("mapeditor.tileset.stampInfo", stamp.width, stamp.height)} · #${selLocal} (${propCount})"
                        } else {
                            readI18n("mapeditor.tileset.stampInfo", stamp.width, stamp.height)
                        }
                        Text(
                            text = infoText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (selLocal != null) {
                            EditorButton(
                                text = readI18n("mapeditor.tileset.tileProps"),
                                selected = propCount > 0,
                                accentColor = colors.secondary,
                                height = 22.dp,
                                onClick = { editingTileLocalId = selLocal },
                            )
                        }
                    }
                }
            }
            if (wholeScroll) {
                EditorVerticalScrollbar(panelScroll, Modifier.align(Alignment.CenterEnd))
            }
        }
    }

    if (embedded) {
        Box(modifier) { body() }
    } else {
        AeroPanel(modifier, borderColor = colors.outlineVariant) { body() }
    }

    if (showBuiltinPicker) {
        BuiltinTilesetPickerDialog(
            state = state,
            onDismiss = { showBuiltinPicker = false },
        )
    }

    if (showLibraryPicker) {
        TilesetLibraryDialog(
            state = state,
            actions = actions,
            onDismiss = { showLibraryPicker = false },
        )
    }

    if (showManagerDialog) {
        TilesetManagerDialog(
            state = state,
            actions = actions,
            onDismiss = { showManagerDialog = false },
        )
    }

    val editLocal = editingTileLocalId
    if (editLocal != null && map != null && map.tilesets.isNotEmpty()) {
        val tsIdx = state.activeTilesetIndex.coerceIn(0, map.tilesets.lastIndex)
        TilePropertyEditorDialog(
            state = state,
            tilesetIndex = tsIdx,
            localId = editLocal,
            onDismiss = { editingTileLocalId = null },
        )
    }
}

private val RW_SPECIAL_TILE_PROPS = listOf(
    "res_pool",
    "water",
    "water-bridge",
    "lava",
    "lava-cliff",
    "cliff",
    "large-cliff",
    "cliff-soft",
    "trees",
    "small-rock",
    "large-rock",
    "block-land",
    "block-buildings",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TilePropertyEditorDialog(
    state: EditorState,
    tilesetIndex: Int,
    localId: Int,
    onDismiss: () -> Unit,
) {
    state.structureRevision
    val tileset = state.map?.tilesets?.getOrNull(tilesetIndex) ?: return
    val colors = MaterialTheme.colorScheme
    val props = tileset.tileProperties[localId] ?: emptyMap()
    var newKey by remember { mutableStateOf("") }
    var newValue by remember { mutableStateOf("") }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 500.dp, maxHeight = 520.dp) { _, _ ->
            val scroll = rememberScrollState()
            Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AeroHeaderWithCloseButton(
                    title = "TILE PROPERTIES",
                    tag = "${tileset.name.uppercase()} #$localId",
                    onDismissRequest = dismiss,
                )
                AeroDivider()
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp).verticalScroll(scroll),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = readI18n("mapeditor.tileProps.hint"),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            for (flag in RW_SPECIAL_TILE_PROPS) {
                                val enabled = props.containsKey(flag)
                                EditorButton(
                                    text = "$flag (${readI18n("mapeditor.tileProps.flag.$flag")})",
                                    selected = enabled,
                                    accentColor = if (flag == "res_pool") Color(0xFFF0B840) else colors.primary,
                                    height = 26.dp,
                                    onClick = {
                                        state.setTileProperty(tilesetIndex, localId, flag, if (enabled) null else "")
                                    },
                                )
                            }
                        }

                        AeroDivider()
                        Text(
                            text = readI18n("mapeditor.tileProps.current", props.size),
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.primary,
                        )
                        for ((k, v) in props.entries.toList()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = k,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = colors.primary,
                                    modifier = Modifier.weight(0.4f),
                                )
                                AeroTextField(
                                    value = v,
                                    onValueChange = { state.setTileProperty(tilesetIndex, localId, k, it) },
                                    placeholder = "",
                                    modifier = Modifier.weight(0.6f),
                                )
                                EditorButton(
                                    text = "×",
                                    isDanger = true,
                                    onClick = { state.setTileProperty(tilesetIndex, localId, k, null) },
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            AeroTextField(newKey, { newKey = it }, readI18n("mapeditor.inspector.keyPlaceholder"), Modifier.weight(0.4f))
                            AeroTextField(newValue, { newValue = it }, readI18n("mapeditor.inspector.valuePlaceholder"), Modifier.weight(0.6f))
                            EditorButton(
                                text = "+",
                                height = 38.dp,
                                enabled = newKey.isNotBlank(),
                                onClick = {
                                    state.setTileProperty(tilesetIndex, localId, newKey.trim(), newValue)
                                    newKey = ""
                                    newValue = ""
                                },
                            )
                        }
                    }
                    EditorVerticalScrollbar(scroll, Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }
}

@Composable
private fun TilesetPaletteCanvas(
    state: EditorState,
    tileset: TmxTileset,
    scale: Float,
    modifier: Modifier = Modifier,
) {
    val image = state.image(tileset)
    val colors = MaterialTheme.colorScheme
    if (image == null) {
        Text(
            text = readI18n("mapeditor.tileset.noBitmap"),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(8.dp),
        )
        return
    }
    val cols = max(1, tileset.columns)
    val rows = max(1, (tileset.tileCount + cols - 1) / cols)
    val cellW = (tileset.tileWidth * scale).coerceAtLeast(12f)
    val cellH = (tileset.tileHeight * scale).coerceAtLeast(12f)
    val canvasW = (cols * cellW).dp
    val canvasH = (rows * cellH).dp

    var dragging by remember(tileset) { mutableStateOf(false) }
    var startCol by remember(tileset) { mutableIntStateOf(-1) }
    var startRow by remember(tileset) { mutableIntStateOf(-1) }
    var endCol by remember(tileset) { mutableIntStateOf(-1) }
    var endRow by remember(tileset) { mutableIntStateOf(-1) }

    fun applySelection(c0: Int, r0: Int, c1: Int, r1: Int) {
        val left = min(c0, c1).coerceIn(0, cols - 1)
        val right = max(c0, c1).coerceIn(0, cols - 1)
        val top = min(r0, r1).coerceIn(0, rows - 1)
        val bottom = max(r0, r1).coerceIn(0, rows - 1)
        val w = right - left + 1
        val h = bottom - top + 1
        val gids = IntArray(w * h) { index ->
            val sx = left + index % w
            val sy = top + index / w
            val local = sy * cols + sx
            if (local < tileset.tileCount) tileset.firstGid + local else 0
        }
        state.stamp = Stamp(w, h, gids)
        if (state.tool != Tool.BRUSH && state.tool != Tool.RECT && state.tool != Tool.FILL) {
            state.tool = Tool.BRUSH
        }
    }

    val memory = state.services.tilesetMemory
    val savedScroll = remember(tileset) { memory.getPaletteScroll(tileset) }
    val hScroll = rememberScrollState(initial = savedScroll.first)
    val vScroll = rememberScrollState(initial = savedScroll.second)
    LaunchedEffect(tileset, hScroll, vScroll) {
        snapshotFlow { hScroll.value to vScroll.value }.collect { (hx, vy) ->
            memory.savePaletteScroll(tileset, hx, vy)
        }
    }
    DisposableEffect(tileset, hScroll, vScroll) {
        onDispose { memory.savePaletteScroll(tileset, hScroll.value, vScroll.value) }
    }
    Box(
        modifier = modifier
            .background(Color(0xFF12161C))
            .border(1.dp, colors.outlineVariant),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(end = 9.dp, bottom = 9.dp)
                .horizontalScroll(hScroll)
                .verticalScroll(vScroll),
        ) {
            Canvas(
            modifier = Modifier
                .size(canvasW, canvasH)
                .pointerInput(tileset, scale) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: continue
                            val col = floor(change.position.x / (size.width.toFloat() / cols)).toInt().coerceIn(0, cols - 1)
                            val row = floor(change.position.y / (size.height.toFloat() / rows)).toInt().coerceIn(0, rows - 1)
                            when (event.type) {
                                PointerEventType.Press -> {
                                    val isPrimary = event.buttons.isPrimaryPressed ||
                                        (!event.buttons.isSecondaryPressed && !event.buttons.isTertiaryPressed)
                                    if (isPrimary) {
                                        dragging = true
                                        startCol = col; startRow = row
                                        endCol = col; endRow = row
                                        applySelection(startCol, startRow, endCol, endRow)
                                    }
                                    change.consume()
                                }
                                PointerEventType.Move -> if (dragging) {
                                    if (!change.pressed) {
                                        dragging = false
                                    } else {
                                        endCol = col; endRow = row
                                        applySelection(startCol, startRow, endCol, endRow)
                                        change.consume()
                                    }
                                }
                                PointerEventType.Release -> if (dragging) {
                                    dragging = false
                                    endCol = col; endRow = row
                                    applySelection(startCol, startRow, endCol, endRow)
                                    change.consume()
                                }
                                PointerEventType.Exit -> if (dragging && !change.pressed) dragging = false
                                else -> Unit
                            }
                        }
                    }
                },
        ) {
            val cw = size.width / cols
            val ch = size.height / rows
            for (local in 0 until tileset.tileCount) {
                val src = tileset.sourceRect(local)
                if (src[0] + src[2] > image.bitmap.width || src[1] + src[3] > image.bitmap.height) continue
                val col = local % cols
                val row = local / cols
                val dx = (col * cw).toInt()
                val dy = (row * ch).toInt()
                val dw = max(1, ((col + 1) * cw).toInt() - dx)
                val dh = max(1, ((row + 1) * ch).toInt() - dy)
                drawImage(
                    image.bitmap,
                    IntOffset(src[0], src[1]),
                    IntSize(src[2], src[3]),
                    IntOffset(dx, dy),
                    IntSize(dw, dh),
                    filterQuality = FilterQuality.None,
                )
            }
            // Subtle grid overlay
            val gridColor = Color(0x28FFFFFF)
            for (c in 1 until cols) {
                val x = c * cw
                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height))
            }
            for (r in 1 until rows) {
                val y = r * ch
                drawLine(gridColor, Offset(0f, y), Offset(size.width, y))
            }
            // Highlight active selection (persist from state.stamp across drawer open/close)
            var hlLeftCol = -1
            var hlTopRow = -1
            var hlWCols = 0
            var hlHRows = 0
            if (startCol >= 0 && startRow >= 0 && endCol >= 0 && endRow >= 0) {
                hlLeftCol = min(startCol, endCol)
                hlTopRow = min(startRow, endRow)
                hlWCols = max(startCol, endCol) - hlLeftCol + 1
                hlHRows = max(startRow, endRow) - hlTopRow + 1
            } else {
                val curStamp = state.stamp
                val first = curStamp?.gids?.firstOrNull() ?: 0
                val local = first - tileset.firstGid
                if (curStamp != null && local in 0 until tileset.tileCount) {
                    hlLeftCol = local % cols
                    hlTopRow = local / cols
                    hlWCols = curStamp.width.coerceAtMost(cols - hlLeftCol)
                    hlHRows = curStamp.height.coerceAtMost(rows - hlTopRow)
                }
            }
            if (hlLeftCol >= 0 && hlTopRow >= 0 && hlWCols > 0 && hlHRows > 0) {
                val left = hlLeftCol * cw
                val top = hlTopRow * ch
                val w = hlWCols * cw
                val h = hlHRows * ch
                drawRect(Color(0x3340D0FF), Offset(left, top), Size(w, h))
                drawRect(Color(0xFF40D0FF), Offset(left, top), Size(w, h), style = Stroke(2f))
            }
        }
        }
        EditorVerticalScrollbar(vScroll, Modifier.align(Alignment.CenterEnd).padding(bottom = 9.dp))
        EditorHorizontalScrollbar(hScroll, Modifier.align(Alignment.BottomCenter).padding(end = 9.dp))
    }
}

@Composable
private fun BuiltinTilesetPickerDialog(
    state: EditorState,
    onDismiss: () -> Unit,
) {
    state.structureRevision
    val builtins = state.services.builtins
    val memory = state.services.tilesetMemory
    var query by remember { mutableStateOf(memory.pickerQuery) }
    var groupFilter by remember { mutableStateOf(memory.pickerGroup) }
    val groups = listOf("all", "recent", "terrain", "ridges", "other")
    val mapTilesets = state.map?.tilesets.orEmpty()
    val existingIndexBySource = mapTilesets.mapIndexedNotNull { idx, ts ->
        ts.source?.lowercase()?.let { it to idx }
    }.toMap()
    val recentSet = remember(memory.openedBuiltinTilesets.size, state.structureRevision) {
        memory.openedBuiltinTilesets.map { it.lowercase() }.toSet()
    }
    val allChoices = remember(builtins.pickerTsxPaths) { builtins.pickerTsxPaths }
    val filtered = remember(query, groupFilter, allChoices, recentSet, existingIndexBySource) {
        val needle = query.trim().lowercase()
        val base = if (groupFilter == "recent") {
            val ordered = buildList {
                for (path in memory.openedBuiltinTilesets) {
                    val match = allChoices.firstOrNull { it.equals(path, ignoreCase = true) }
                    if (match != null && match !in this) add(match)
                }
                for (ts in mapTilesets) {
                    val src = ts.source ?: continue
                    val match = allChoices.firstOrNull { it.equals(src, ignoreCase = true) }
                    if (match != null && match !in this) add(match)
                }
            }
            ordered
        } else {
            allChoices.filter { path -> groupFilter == "all" || BuiltinTilesets.groupOf(path) == groupFilter }
        }
        base.filter { path -> needle.isEmpty() || path.lowercase().contains(needle) }
    }

    val builtinListState = rememberLazyListState(
        initialFirstVisibleItemIndex = memory.pickerFirstIndex,
        initialFirstVisibleItemScrollOffset = memory.pickerFirstOffset,
    )
    LaunchedEffect(builtinListState) {
        snapshotFlow {
            builtinListState.firstVisibleItemIndex to builtinListState.firstVisibleItemScrollOffset
        }.collect { (idx, off) ->
            memory.pickerFirstIndex = idx
            memory.pickerFirstOffset = off
        }
    }
    DisposableEffect(builtinListState) {
        onDispose {
            memory.pickerFirstIndex = builtinListState.firstVisibleItemIndex
            memory.pickerFirstOffset = builtinListState.firstVisibleItemScrollOffset
            memory.pickerQuery = query
            memory.pickerGroup = groupFilter
            memory.save()
        }
    }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 560.dp, maxHeight = 520.dp) { _, panelHeight ->
            val compactHeight = panelHeight < 440.dp
            Column(
                modifier = Modifier.fillMaxSize().padding(if (compactHeight) 10.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 8.dp),
            ) {
                AeroHeaderWithCloseButton(
                    title = "BUILTIN TILESETS",
                    tag = "GAME ASSETS",
                    onDismissRequest = dismiss,
                )
                val filterControls: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AeroTextField(
                            value = query,
                            onValueChange = {
                                query = it
                                memory.pickerQuery = it
                            },
                            placeholder = readI18n("mapeditor.tileset.searchPlaceholder"),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (group in groups) {
                                val selected = groupFilter == group
                                EditorButton(
                                    text = readI18n("mapeditor.tileset.group.$group"),
                                    onClick = {
                                        groupFilter = group
                                        memory.pickerGroup = group
                                        memory.save()
                                    },
                                    selected = selected,
                                )
                            }
                        }
                        AeroDivider()
                    }
                }
                if (!compactHeight) filterControls()
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = builtinListState,
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (compactHeight) {
                            item(key = "builtin-filters") { filterControls() }
                        }
                        items(filtered, key = { it }) { path ->
                            val existingIdx = existingIndexBySource[path.lowercase()]
                            val added = existingIdx != null
                            val openedBefore = path.lowercase() in recentSet
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (added) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                    )
                                    .border(
                                        1.dp,
                                        if (added) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                    )
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) {
                                        if (added) {
                                            state.selectTileset(existingIdx)
                                            dismiss()
                                        } else {
                                            state.addBuiltinTileset(path)
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = builtins.displayName(path),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = path,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (openedBefore && !added) {
                                    AeroBadge(text = "RECENT", color = MaterialTheme.colorScheme.tertiary)
                                }
                                if (added) {
                                    AeroBadge(text = "OPENED", color = MaterialTheme.colorScheme.primary)
                                } else {
                                    AeroBadge(text = BuiltinTilesets.groupOf(path).uppercase(), color = MaterialTheme.colorScheme.secondary)
                                }
                            }
                        }
                    }
                    EditorLazyVerticalScrollbar(builtinListState, Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }
}

@Composable
private fun TilesetLibraryDialog(
    state: EditorState,
    actions: EditorActions,
    onDismiss: () -> Unit,
) {
    val library = state.services.tilesetLibrary
    val memory = state.services.tilesetMemory
    var refreshTick by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var filterKind by remember { mutableStateOf<TilesetSourceKind?>(null) }
    var embedOnAdd by remember { mutableStateOf(true) }

    val entries = remember(refreshTick, state.file, memory.recentTsxPaths.size) {
        library.discoverTilesets(state.file?.absoluteFile?.parentFile, memory.recentTsxPaths)
    }
    val filtered = remember(entries, query, filterKind) {
        val q = query.trim().lowercase()
        entries.filter { entry ->
            (filterKind == null || entry.kind == filterKind) &&
                (q.isEmpty() || q in entry.name.lowercase() || q in entry.relativeLabel.lowercase())
        }
    }
    val listState = rememberLazyListState()
    val colors = MaterialTheme.colorScheme

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 600.dp, maxHeight = 560.dp) { _, panelHeight ->
            val compactHeight = panelHeight < 460.dp
            Column(
                modifier = Modifier.fillMaxSize().padding(if (compactHeight) 10.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 8.dp),
            ) {
                AeroHeaderWithCloseButton(
                    title = "TILESET LIBRARY",
                    tag = "QUICK OPEN",
                    onDismissRequest = dismiss,
                )
                AeroTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = readI18n("mapeditor.tileset.searchPlaceholder"),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EditorButton(
                        text = readI18n("mapeditor.tileset.group.all"),
                        selected = filterKind == null,
                        onClick = { filterKind = null },
                        height = 24.dp,
                    )
                    for (kind in TilesetSourceKind.entries) {
                        EditorButton(
                            text = readI18n("mapeditor.tileset.source.${kind.name.lowercase()}"),
                            selected = filterKind == kind,
                            onClick = { filterKind = kind },
                            height = 24.dp,
                        )
                    }
                    EditorButton(
                        text = readI18n(if (embedOnAdd) "mapeditor.tileset.modeEmbed" else "mapeditor.tileset.modeLink"),
                        selected = embedOnAdd,
                        accentColor = colors.secondary,
                        onClick = { embedOnAdd = !embedOnAdd },
                        height = 24.dp,
                    )
                }
                AeroDivider()

                if (filtered.isEmpty()) {
                    Text(
                        text = readI18n("mapeditor.tileset.libraryEmpty"),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                    )
                } else {
                    Box(Modifier.weight(1f).heightIn(min = 110.dp).fillMaxWidth()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            items(filtered, key = { it.file.absolutePath }) { entry: LibraryTilesetEntry ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(colors.surfaceVariant.copy(alpha = 0.35f))
                                        .border(1.dp, colors.outlineVariant.copy(alpha = 0.6f))
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) {
                                            if (state.importTsxTileset(entry.file, embedIntoMap = embedOnAdd)) {
                                                dismiss()
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = entry.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = entry.relativeLabel,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = colors.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    AeroBadge(
                                        text = entry.kind.name,
                                        color = when (entry.kind) {
                                            TilesetSourceKind.LIBRARY -> colors.primary
                                            TilesetSourceKind.RECENT -> colors.tertiary
                                            TilesetSourceKind.MAP_DIR -> colors.secondary
                                            TilesetSourceKind.MODS -> colors.outline
                                        },
                                    )
                                    if (entry.kind == TilesetSourceKind.LIBRARY) {
                                        EditorButton(
                                            text = "×",
                                            isDanger = true,
                                            height = 24.dp,
                                            onClick = {
                                                if (library.deleteFromLibrary(entry.file)) refreshTick++
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        EditorLazyVerticalScrollbar(listState, Modifier.align(Alignment.CenterEnd))
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    EditorButton(
                        text = readI18n("mapeditor.tileset.importFromFile"),
                        onClick = {
                            dismiss()
                            actions.importTileset()
                        },
                        modifier = Modifier.weight(1f),
                        height = 28.dp,
                    )
                    EditorButton(
                        text = readI18n("mapeditor.common.refresh"),
                        onClick = { refreshTick++ },
                        height = 28.dp,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TilesetManagerDialog(
    state: EditorState,
    actions: EditorActions,
    onDismiss: () -> Unit,
) {
    state.structureRevision
    val map = state.map ?: return
    val colors = MaterialTheme.colorScheme
    val usage = remember(state.structureRevision, state.tileRevision, map) { TmxOptimizer.analyzeUsage(map) }
    val unusedCount = usage.count { it.referencedGids == 0 }
    var selectedIdx by remember(map) { mutableIntStateOf(state.activeTilesetIndex.coerceIn(0, (map.tilesets.size - 1).coerceAtLeast(0))) }
    if (selectedIdx !in map.tilesets.indices && map.tilesets.isNotEmpty()) selectedIdx = map.tilesets.lastIndex
    val listState = rememberLazyListState()

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 660.dp, maxHeight = 600.dp) { _, panelHeight ->
            val compactHeight = panelHeight < 480.dp
            Column(
                modifier = Modifier.fillMaxSize().padding(if (compactHeight) 10.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 8.dp),
            ) {
                AeroHeaderWithCloseButton(
                    title = "TILESET MANAGER",
                    tag = "EMBED & EXPORT",
                    onDismissRequest = dismiss,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = readI18n("mapeditor.tileset.managerSummary", map.tilesets.size, unusedCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    EditorButton(
                        text = readI18n("mapeditor.tileset.cleanUnused"),
                        enabled = unusedCount > 0 && unusedCount < map.tilesets.size,
                        isDanger = true,
                        height = 26.dp,
                        onClick = { state.removeUnusedTilesets() },
                    )
                }
                AeroDivider()

                if (map.tilesets.isEmpty()) {
                    Text(
                        text = readI18n("mapeditor.tileset.empty"),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Box(Modifier.weight(1f).heightIn(min = 110.dp).fillMaxWidth()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            items(map.tilesets.indices.toList(), key = { idx -> "${idx}-${System.identityHashCode(map.tilesets[idx])}" }) { idx ->
                                val ts = map.tilesets[idx]
                                val plan = usage.getOrNull(idx)
                                val refs = plan?.referencedGids ?: 0
                                val isSel = idx == selectedIdx
                                val kindBadge = when {
                                    ts.missing -> "MISSING"
                                    ts.builtin -> "BUILTIN"
                                    ts.source != null -> "EXTERNAL"
                                    ts.embeddedPng != null -> "EMBEDDED"
                                    else -> "INLINE"
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(if (isSel) colors.primary.copy(alpha = 0.14f) else colors.surfaceVariant.copy(alpha = 0.3f))
                                        .border(if (isSel) 1.5.dp else 1.dp, if (isSel) colors.primary else colors.outlineVariant.copy(alpha = 0.6f))
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) {
                                            selectedIdx = idx
                                            state.selectTileset(idx)
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = "${idx + 1}. ${ts.name.ifBlank { ts.image.ifBlank { "#$idx" } }}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "gid ${ts.firstGid} · ${ts.tileWidth}x${ts.tileHeight} · ${ts.tileCount}t · ${readI18n("mapeditor.tileset.refs", refs)}",
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = colors.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    AeroBadge(
                                        text = kindBadge,
                                        color = when {
                                            ts.missing -> colors.error
                                            ts.embeddedPng != null -> colors.tertiary
                                            ts.builtin -> colors.primary
                                            else -> colors.secondary
                                        },
                                    )
                                }
                            }
                        }
                        EditorLazyVerticalScrollbar(listState, Modifier.align(Alignment.CenterEnd))
                    }

                    val activeTs = map.tilesets.getOrNull(selectedIdx)
                    if (activeTs != null) {
                        var nameText by remember(selectedIdx, activeTs.name) { mutableStateOf(activeTs.name) }
                        var twText by remember(selectedIdx, activeTs.tileWidth) { mutableStateOf(activeTs.tileWidth.toString()) }
                        var thText by remember(selectedIdx, activeTs.tileHeight) { mutableStateOf(activeTs.tileHeight.toString()) }
                        var spText by remember(selectedIdx, activeTs.spacing) { mutableStateOf(activeTs.spacing.toString()) }
                        var mgText by remember(selectedIdx, activeTs.margin) { mutableStateOf(activeTs.margin.toString()) }
                        var transText by remember(selectedIdx, activeTs.imageTrans) { mutableStateOf(activeTs.imageTrans.orEmpty()) }
                        val refs = usage.getOrNull(selectedIdx)?.referencedGids ?: 0

                        val editorScroll = rememberScrollState()
                        AeroDivider()
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = if (compactHeight) 160.dp else 210.dp)
                                .background(colors.surfaceVariant.copy(alpha = 0.25f))
                                .border(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
                        ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 14.dp)
                                .verticalScroll(editorScroll),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                AeroTextField(nameText, { nameText = it }, readI18n("mapeditor.inspector.name"), Modifier.weight(1f))
                                AeroTextField(transText, { transText = it }, "Trans #RRGGBB", Modifier.weight(0.6f))
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                                AeroTextField(twText, { twText = it }, "TW", Modifier.weight(1f), typeInOnlyInteger = true)
                                AeroTextField(thText, { thText = it }, "TH", Modifier.weight(1f), typeInOnlyInteger = true)
                                AeroTextField(spText, { spText = it }, "Sp", Modifier.weight(1f), typeInOnlyInteger = true)
                                AeroTextField(mgText, { mgText = it }, "Mg", Modifier.weight(1f), typeInOnlyInteger = true)
                                EditorButton(
                                    text = readI18n("mapeditor.common.apply"),
                                    selected = true,
                                    height = 38.dp,
                                    onClick = {
                                        state.updateTilesetMetadata(
                                            index = selectedIdx,
                                            name = nameText,
                                            tileWidth = twText.toIntOrNull() ?: activeTs.tileWidth,
                                            tileHeight = thText.toIntOrNull() ?: activeTs.tileHeight,
                                            spacing = spText.toIntOrNull() ?: activeTs.spacing,
                                            margin = mgText.toIntOrNull() ?: activeTs.margin,
                                            imageTrans = transText,
                                        )
                                    },
                                )
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                EditorButton(
                                    text = readI18n("mapeditor.tileset.saveToLibrary"),
                                    selected = true,
                                    height = 26.dp,
                                    onClick = { state.saveTilesetToLibrary(selectedIdx, nameText) },
                                )
                                EditorButton(
                                    text = readI18n("mapeditor.tileset.exportTsx"),
                                    height = 26.dp,
                                    onClick = { actions.exportTilesetTsx(selectedIdx) },
                                )
                                EditorButton(
                                    text = readI18n("mapeditor.tileset.exportPng"),
                                    height = 26.dp,
                                    onClick = { actions.exportTilesetPng(selectedIdx) },
                                )
                                if (activeTs.source != null) {
                                    EditorButton(
                                        text = readI18n("mapeditor.tileset.embed"),
                                        accentColor = colors.secondary,
                                        height = 26.dp,
                                        onClick = { state.embedTileset(selectedIdx) },
                                    )
                                }
                                EditorButton(
                                    text = readI18n("mapeditor.tileset.replacePng"),
                                    height = 26.dp,
                                    onClick = { actions.attachTilesetImage(selectedIdx) },
                                )
                                EditorButton(
                                    text = readI18n("mapeditor.common.delete"),
                                    isDanger = true,
                                    enabled = refs == 0 && map.tilesets.size > 1,
                                    height = 26.dp,
                                    onClick = { state.removeTileset(selectedIdx) },
                                )
                            }
                        }
                        EditorVerticalScrollbar(editorScroll, Modifier.align(Alignment.CenterEnd))
                        }
                    }
                }
            }
        }
    }
}
