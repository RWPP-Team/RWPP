/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroSlider
import io.github.rwpp.api.ui.aero.AeroTextField
import io.github.rwpp.api.ui.aero.AeroToggleTile
import io.github.rwpp.api.ui.aero.AnimatedDialog
import io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.editor.Tool
import io.github.rwpp.mapeditor.game.AutoTileEngine
import io.github.rwpp.mapeditor.game.MacroAutoTileMode
import io.github.rwpp.mapeditor.game.MacroBrushPreset
import io.github.rwpp.mapeditor.game.MacroBrushShape
import io.github.rwpp.mapeditor.game.MacroLayerTarget
import io.github.rwpp.mapeditor.game.WeightedTileEntry
import kotlin.math.roundToInt

private val MACRO_SWATCHES = listOf(
    0xFF4CA8C9L,
    0xFF3E7A38L,
    0xFF7B8188L,
    0xFFD94A26L,
    0xFFD9C07CL,
    0xFF8C6B47L,
    0xFFDDE7EEL,
    0xFF64B5F6L,
    0xFFF0B840L,
    0xFFBA68C8L,
)

/** Full customizable Macro / Special Brush manager & editor dialog. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MacroBrushDialog(
    state: EditorState,
    onDismiss: () -> Unit,
) {
    state.macroRevision
    val store = state.services.macroStore
    val colors = MaterialTheme.colorScheme
    val initial = state.activeMacroPreset() ?: store.presets.first()
    var selectedId by remember { mutableStateOf(initial.id) }
    var draft by remember(selectedId) {
        mutableStateOf(store.presets.firstOrNull { it.id == selectedId } ?: store.presets.first())
    }

    fun persistDraft(activate: Boolean) {
        val cleaned = draft.copy(name = draft.name.trim().ifBlank { draft.id })
        store.upsert(cleaned)
        state.notifyMacrosChanged()
        if (activate) {
            state.activeMacroId = cleaned.id
            state.tool = Tool.AUTOTILE
            state.setStatus("mapeditor.status.macroActivated", cleaned.name)
        } else {
            state.setStatus("mapeditor.status.macroSaved", cleaned.name)
        }
    }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 720.dp, maxHeight = 590.dp) { panelWidth, panelHeight ->
            val compact = panelHeight < 470.dp
            val wide = panelWidth >= 560.dp

            Column(
                modifier = Modifier.fillMaxSize().padding(if (compact) 10.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
            ) {
                AeroHeaderWithCloseButton(
                    title = "MACRO BRUSHES",
                    tag = "CUSTOM RULES",
                    onDismissRequest = dismiss,
                )
                AeroDivider()

                val presetListBlock: @Composable (Modifier) -> Unit = { mod ->
                    val listScroll = rememberScrollState()
                    Column(mod, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            EditorButton(
                                text = readI18n("mapeditor.macro.new"),
                                height = 26.dp,
                                onClick = {
                                    val newId = "macro_${System.currentTimeMillis() % 100000}"
                                    val created = MacroBrushPreset(
                                        id = newId,
                                        name = readI18n("mapeditor.macro.defaultName"),
                                        terrainId = state.autoTileTerrainId,
                                        edgeStyle = state.autoTileEdgeStyle,
                                    )
                                    store.upsert(created)
                                    state.notifyMacrosChanged()
                                    selectedId = created.id
                                    draft = created
                                },
                            )
                            EditorButton(
                                text = readI18n("mapeditor.macro.duplicate"),
                                height = 26.dp,
                                onClick = {
                                    val copyId = "macro_${System.currentTimeMillis() % 100000}"
                                    val copied = draft.copy(id = copyId, name = "${draft.name} Copy")
                                    store.upsert(copied)
                                    state.notifyMacrosChanged()
                                    selectedId = copied.id
                                    draft = copied
                                },
                            )
                            EditorButton(
                                text = readI18n("mapeditor.common.delete"),
                                isDanger = true,
                                enabled = store.presets.size > 1,
                                height = 26.dp,
                                onClick = {
                                    store.delete(draft.id)
                                    state.notifyMacrosChanged()
                                    val next = store.presets.first()
                                    selectedId = next.id
                                    draft = next
                                },
                            )
                            EditorButton(
                                text = readI18n("mapeditor.macro.reset"),
                                height = 26.dp,
                                onClick = {
                                    store.resetDefaults()
                                    state.notifyMacrosChanged()
                                    val next = store.presets.first()
                                    selectedId = next.id
                                    draft = next
                                },
                            )
                        }

                        Box(Modifier.weight(1f, fill = wide).fillMaxWidth()) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(end = 10.dp).verticalScroll(listScroll),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                for (preset in store.presets) {
                                    val selected = preset.id == draft.id
                                    val swatch = Color(preset.colorArgb.toInt())
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(if (selected) swatch.copy(alpha = 0.25f) else colors.surfaceVariant.copy(alpha = 0.25f))
                                            .border(if (selected) 1.5.dp else 1.dp, if (selected) swatch else colors.outlineVariant.copy(alpha = 0.5f))
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                            ) {
                                                selectedId = preset.id
                                                draft = preset
                                            }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(Modifier.size(10.dp).background(swatch).border(0.5.dp, Color.White.copy(alpha = 0.6f)))
                                        Column(Modifier.weight(1f)) {
                                            Text(preset.name, fontSize = 11.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                "${readI18n("mapeditor.macro.shape.${preset.shape.key}")} · r${preset.radius}",
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = colors.onSurfaceVariant,
                                            )
                                        }
                                        if (state.activeMacroId == preset.id) {
                                            Text("●", fontSize = 10.sp, color = colors.primary)
                                        }
                                    }
                                }
                            }
                            EditorVerticalScrollbar(listScroll, Modifier.align(Alignment.CenterEnd))
                        }
                    }
                }

                val editorBlock: @Composable (Modifier) -> Unit = { mod ->
                    val editScroll = rememberScrollState()
                    Box(mod) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(end = 10.dp).verticalScroll(editScroll),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(readI18n("mapeditor.macro.name"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                                AeroTextField(
                                    value = draft.name,
                                    onValueChange = { draft = draft.copy(name = it) },
                                    placeholder = "Macro",
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            // Color swatch selector
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (argb in MACRO_SWATCHES) {
                                    val chosen = draft.colorArgb == argb
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .background(Color(argb.toInt()))
                                            .border(if (chosen) 2.dp else 1.dp, if (chosen) Color.White else colors.outlineVariant)
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                            ) { draft = draft.copy(colorArgb = argb) },
                                    )
                                }
                            }

                            // Brush shape
                            Text(readI18n("mapeditor.macro.shape"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (shape in MacroBrushShape.entries) {
                                    EditorButton(
                                        text = readI18n("mapeditor.macro.shape.${shape.key}"),
                                        selected = draft.shape == shape,
                                        height = 26.dp,
                                        onClick = { draft = draft.copy(shape = shape) },
                                    )
                                }
                            }

                            // Radius & Density
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(readI18n("mapeditor.macro.radius"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                                Text("${draft.radius * 2 + 1}×${draft.radius * 2 + 1} (r=${draft.radius})", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.primary)
                            }
                            AeroSlider(
                                value = draft.radius.toFloat(),
                                onValueChange = { draft = draft.copy(radius = it.roundToInt().coerceIn(0, 8)) },
                                valueRange = 0f..8f,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(readI18n("mapeditor.macro.density"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                                Text("${(draft.density * 100).roundToInt()}%", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.primary)
                            }
                            AeroSlider(
                                value = draft.density,
                                onValueChange = { draft = draft.copy(density = it.coerceIn(0.05f, 1f)) },
                                valueRange = 0.05f..1f,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            // Target layer
                            Text(readI18n("mapeditor.macro.targetLayer"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (target in MacroLayerTarget.entries) {
                                    EditorButton(
                                        text = readI18n("mapeditor.macro.layer.${target.key}"),
                                        selected = draft.targetLayer == target,
                                        accentColor = colors.secondary,
                                        height = 26.dp,
                                        onClick = { draft = draft.copy(targetLayer = target) },
                                    )
                                }
                            }

                            // Auto-tile mode
                            Text(readI18n("mapeditor.macro.autoTileMode"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (mode in MacroAutoTileMode.entries) {
                                    EditorButton(
                                        text = readI18n("mapeditor.macro.mode.${mode.key}"),
                                        selected = draft.autoTileMode == mode,
                                        height = 26.dp,
                                        onClick = { draft = draft.copy(autoTileMode = mode) },
                                    )
                                }
                            }

                            if (draft.autoTileMode == MacroAutoTileMode.BUILTIN_TERRAIN) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    for (style in AutoTileEdgeStyle.entries) {
                                        EditorButton(
                                            text = readI18n("mapeditor.autotile.edge.${style.key}"),
                                            selected = draft.edgeStyle == style,
                                            accentColor = colors.secondary,
                                            height = 24.dp,
                                            onClick = { draft = draft.copy(edgeStyle = style) },
                                        )
                                    }
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    for (terrain in AutoTileEngine.TERRAINS) {
                                        val isSel = draft.terrainId == terrain.id
                                        val sw = Color(terrain.swatchArgb.toInt())
                                        Row(
                                            modifier = Modifier
                                                .height(24.dp)
                                                .background(if (isSel) sw.copy(alpha = 0.30f) else colors.surfaceVariant.copy(alpha = 0.25f))
                                                .border(if (isSel) 1.5.dp else 1.dp, if (isSel) sw else colors.outlineVariant.copy(alpha = 0.5f))
                                                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                                    draft = draft.copy(terrainId = terrain.id, colorArgb = terrain.swatchArgb)
                                                }
                                                .padding(horizontal = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(Modifier.size(8.dp).background(sw))
                                            Text(readI18n("mapeditor.autotile.terrain.${terrain.id}"), fontSize = 10.sp)
                                        }
                                    }
                                }
                            }

                            if (draft.autoTileMode == MacroAutoTileMode.NONE) {
                                AeroDivider()
                                Text(readI18n("mapeditor.macro.weightedPalette"), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = colors.primary)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    EditorButton(
                                        text = readI18n("mapeditor.macro.captureStamp"),
                                        enabled = state.stamp != null,
                                        height = 26.dp,
                                        onClick = {
                                            val gids = state.stamp?.nonEmptyGids()?.distinct().orEmpty()
                                            if (gids.isNotEmpty()) {
                                                val merged = draft.weightedTiles.toMutableList()
                                                for (g in gids) {
                                                    if (merged.none { it.gid == g }) merged += WeightedTileEntry(g, 1)
                                                }
                                                draft = draft.copy(weightedTiles = merged)
                                            }
                                        },
                                    )
                                    EditorButton(
                                        text = readI18n("mapeditor.macro.clearPalette"),
                                        isDanger = true,
                                        enabled = draft.weightedTiles.isNotEmpty(),
                                        height = 26.dp,
                                        onClick = { draft = draft.copy(weightedTiles = emptyList()) },
                                    )
                                }
                                if (draft.weightedTiles.isEmpty()) {
                                    Text(readI18n("mapeditor.macro.weightedEmpty"), fontSize = 10.sp, color = colors.onSurfaceVariant)
                                } else {
                                    for ((idx, entry) in draft.weightedTiles.withIndex()) {
                                        Row(
                                            Modifier.fillMaxWidth().background(colors.surfaceVariant.copy(alpha = 0.2f)).padding(horizontal = 6.dp, vertical = 3.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text("GID ${entry.gid}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                                            EditorButton(text = "-", height = 22.dp, onClick = {
                                                val next = draft.weightedTiles.toMutableList()
                                                next[idx] = entry.copy(weight = (entry.weight - 1).coerceAtLeast(1))
                                                draft = draft.copy(weightedTiles = next)
                                            })
                                            Text("×${entry.weight}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.primary)
                                            EditorButton(text = "+", height = 22.dp, onClick = {
                                                val next = draft.weightedTiles.toMutableList()
                                                next[idx] = entry.copy(weight = (entry.weight + 1).coerceAtMost(99))
                                                draft = draft.copy(weightedTiles = next)
                                            })
                                            EditorButton(text = "×", isDanger = true, height = 22.dp, onClick = {
                                                val next = draft.weightedTiles.toMutableList().apply { removeAt(idx) }
                                                draft = draft.copy(weightedTiles = next)
                                            })
                                        }
                                    }
                                }
                            }

                            AeroDivider()
                            Text(readI18n("mapeditor.macro.itemsOverlay"), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = colors.secondary)
                            AeroToggleTile(
                                label = readI18n("mapeditor.macro.clearItems"),
                                checked = draft.clearItemsOverlay,
                                onCheckedChange = {
                                    draft = draft.copy(clearItemsOverlay = it, scatterItemsOverlay = if (it) false else draft.scatterItemsOverlay)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            AeroToggleTile(
                                label = readI18n("mapeditor.macro.scatterItems"),
                                checked = draft.scatterItemsOverlay,
                                onCheckedChange = {
                                    draft = draft.copy(scatterItemsOverlay = it, clearItemsOverlay = if (it) false else draft.clearItemsOverlay)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (draft.scatterItemsOverlay) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(readI18n("mapeditor.macro.scatterChance"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                                    Text("${(draft.scatterItemsChance * 100).roundToInt()}%", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.primary)
                                }
                                AeroSlider(
                                    value = draft.scatterItemsChance,
                                    onValueChange = { draft = draft.copy(scatterItemsChance = it.coerceIn(0.02f, 1f)) },
                                    valueRange = 0.02f..1f,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    EditorButton(
                                        text = readI18n("mapeditor.macro.captureScatter"),
                                        enabled = state.stamp != null,
                                        height = 24.dp,
                                        onClick = {
                                            val gids = state.stamp?.nonEmptyGids()?.distinct().orEmpty()
                                            if (gids.isNotEmpty()) draft = draft.copy(scatterItemsGids = gids)
                                        },
                                    )
                                    EditorButton(
                                        text = readI18n("mapeditor.macro.useDefaultTrees"),
                                        enabled = draft.scatterItemsGids.isNotEmpty(),
                                        height = 24.dp,
                                        onClick = { draft = draft.copy(scatterItemsGids = emptyList()) },
                                    )
                                    Text(
                                        if (draft.scatterItemsGids.isEmpty()) readI18n("mapeditor.macro.defaultTreesTag") else "${draft.scatterItemsGids.size} GIDs",
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        EditorVerticalScrollbar(editScroll, Modifier.align(Alignment.CenterEnd))
                    }
                }

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (wide) {
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            presetListBlock(Modifier.width(210.dp).fillMaxHeight())
                            editorBlock(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            presetListBlock(Modifier.fillMaxWidth().height(150.dp))
                            AeroDivider()
                            editorBlock(Modifier.weight(1f).fillMaxWidth())
                        }
                    }
                }

                AeroDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    EditorButton(text = readI18n("mapeditor.common.cancel"), height = 32.dp, onClick = dismiss)
                    EditorButton(text = readI18n("mapeditor.macro.save"), height = 32.dp, onClick = { persistDraft(activate = false) })
                    EditorButton(
                        text = readI18n("mapeditor.macro.saveAndUse"),
                        selected = true,
                        accentColor = Color(0xFF39D98A),
                        height = 32.dp,
                        onClick = {
                            persistDraft(activate = true)
                            dismiss()
                        },
                    )
                }
            }
        }
    }
}
