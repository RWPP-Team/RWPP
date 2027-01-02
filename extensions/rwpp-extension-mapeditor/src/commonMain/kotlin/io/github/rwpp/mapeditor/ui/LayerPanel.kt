/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/components/LayerPanel.vue), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroBadge
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroHeader
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AeroSlider
import io.github.rwpp.api.ui.aero.AeroTextField
import io.github.rwpp.api.ui.aero.AnimatedDialog
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.tmx.TmxGroupLayer
import io.github.rwpp.mapeditor.tmx.TmxImageLayer
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.TmxTileLayer
import io.github.rwpp.mapeditor.tmx.basename
import kotlin.math.roundToInt

private sealed class LayerDialogPrompt {
    data object AddTile : LayerDialogPrompt()
    data object AddGroup : LayerDialogPrompt()
    data object AddImage : LayerDialogPrompt()
    data class Rename(val index: Int, val currentName: String) : LayerDialogPrompt()
}

/**
 * Layer switcher for Rusted Warfare's standard layers (Ground, Items, Triggers, UnitObjects).
 * Fixed by default to avoid accidental structural edits, with an explicit toggle to unlock
 * adding, reordering, renaming, and removing layers when needed.
 */
@Composable
fun LayerPanel(
    state: EditorState,
    modifier: Modifier = Modifier,
    embedded: Boolean = false,
    actions: EditorActions? = null,
) {
    state.structureRevision
    val map = state.map
    val colors = MaterialTheme.colorScheme
    var editable by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf<LayerDialogPrompt?>(null) }

    val body: @Composable () -> Unit = {
        Column(
            modifier = if (embedded) Modifier.fillMaxSize() else Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!embedded) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AeroHeader(
                        title = "LAYERS",
                        tag = if (editable) "CUSTOM" else "FIXED",
                        modifier = Modifier.weight(1f),
                    )
                    EditorButton(
                        text = readI18n(if (editable) "mapeditor.layer.lock" else "mapeditor.layer.unlock"),
                        selected = editable,
                        accentColor = colors.secondary,
                        height = 24.dp,
                        onClick = { editable = !editable },
                    )
                    AeroBadge(text = "${map?.layers?.size ?: 0}", color = colors.secondary)
                }
                AeroDivider()
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = readI18n(if (editable) "mapeditor.layer.modeCustom" else "mapeditor.layer.modeFixed"),
                        fontSize = 11.sp,
                        color = if (editable) colors.secondary else colors.onSurfaceVariant,
                    )
                    EditorButton(
                        text = readI18n(if (editable) "mapeditor.layer.lock" else "mapeditor.layer.unlock"),
                        selected = editable,
                        accentColor = colors.secondary,
                        height = 26.dp,
                        onClick = { editable = !editable },
                    )
                }
            }

            if (editable && map != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    EditorButton(
                        text = readI18n("mapeditor.layer.addTile"),
                        onClick = { prompt = LayerDialogPrompt.AddTile },
                        modifier = Modifier.weight(1f),
                        height = 26.dp,
                    )
                    EditorButton(
                        text = readI18n("mapeditor.layer.addGroup"),
                        onClick = { prompt = LayerDialogPrompt.AddGroup },
                        modifier = Modifier.weight(1f),
                        height = 26.dp,
                    )
                    EditorButton(
                        text = readI18n("mapeditor.layer.addImage"),
                        onClick = { prompt = LayerDialogPrompt.AddImage },
                        modifier = Modifier.weight(1f),
                        height = 26.dp,
                    )
                }
            }

            if (map == null || map.layers.isEmpty()) {
                Text(
                    text = readI18n("mapeditor.layer.empty"),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                // Display top-most layer first (reverse document order)
                val entries = map.layers.withIndex().toList().asReversed()
                val layerListState = rememberLazyListState()
                Box(if (embedded) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                    LazyColumn(
                        state = layerListState,
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(entries, key = { "${it.index}-${System.identityHashCode(it.value)}" }) { (index, item) ->
                            val selected = when (item) {
                                is TmxTileLayer -> index == state.activeLayerIndex && state.activePanelLayerIndex == index
                                is TmxObjectGroup -> index == state.activeObjectGroupIndex && state.activePanelLayerIndex == index
                                else -> index == state.activePanelLayerIndex
                            } || when (item) {
                                is TmxTileLayer -> index == state.activeLayerIndex && state.activePanelLayerIndex !in map.layers.indices
                                is TmxObjectGroup -> index == state.activeObjectGroupIndex && state.activePanelLayerIndex !in map.layers.indices
                                else -> false
                            }
                            val badgeText = when (item) {
                                is TmxTileLayer -> "TILE"
                                is TmxObjectGroup -> "OBJ"
                                is TmxImageLayer -> "IMG"
                                is TmxGroupLayer -> "GRP"
                            }
                            val accent = when (item) {
                                is TmxTileLayer -> colors.primary
                                is TmxObjectGroup -> colors.secondary
                                is TmxImageLayer -> colors.tertiary
                                is TmxGroupLayer -> colors.primary.copy(alpha = 0.8f)
                            }
                            val border = if (selected) accent else colors.outlineVariant.copy(alpha = 0.55f)
                            val bg = if (selected) accent.copy(alpha = 0.14f) else colors.surfaceVariant.copy(alpha = 0.28f)

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(bg)
                                    .border(if (selected) 1.5.dp else 1.dp, border)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) {
                                        state.activePanelLayerIndex = index
                                        when (item) {
                                            is TmxTileLayer -> state.activeLayerIndex = index
                                            is TmxObjectGroup -> state.activeObjectGroupIndex = index
                                            else -> Unit
                                        }
                                        state.bumpStructure()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    AeroBadge(
                                        text = badgeText,
                                        color = accent,
                                    )
                                    Text(
                                        text = item.name.ifBlank { "#$index" },
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (item.visible) colors.onSurface else colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    when (item) {
                                        is TmxObjectGroup -> Text(
                                            text = "(${item.objects.size})",
                                            fontSize = 11.sp,
                                            color = colors.onSurfaceVariant,
                                        )
                                        is TmxGroupLayer -> Text(
                                            text = "(${item.layers.size})",
                                            fontSize = 11.sp,
                                            color = colors.onSurfaceVariant,
                                        )
                                        is TmxImageLayer -> if (item.missing) {
                                            Text(text = "[!]", fontSize = 11.sp, color = colors.error)
                                        }
                                        else -> Unit
                                    }
                                    EditorButton(
                                        text = readI18n(if (item.visible) "mapeditor.layer.hide" else "mapeditor.layer.show"),
                                        onClick = { state.setLayerVisible(index, !item.visible) },
                                        selected = item.visible,
                                        height = 24.dp,
                                    )
                                }

                                if (selected) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "${(item.opacity * 100).roundToInt()}%",
                                            fontSize = 11.sp,
                                            color = colors.onSurfaceVariant,
                                        )
                                        AeroSlider(
                                            value = item.opacity,
                                            onValueChange = { state.setLayerOpacity(index, it) },
                                            valueRange = 0f..1f,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (item is TmxImageLayer) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = basename(item.imageSource).ifBlank {
                                                    if (item.embeddedPng != null || item.imageDataText != null) {
                                                        readI18n("mapeditor.layer.embeddedImage")
                                                    } else readI18n("mapeditor.layer.noImage")
                                                },
                                                fontSize = 10.sp,
                                                color = if (item.missing) colors.error else colors.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (actions != null) {
                                                EditorButton(
                                                    text = readI18n("mapeditor.layer.pickImage"),
                                                    onClick = { actions.attachImageLayerImage(index) },
                                                    height = 22.dp,
                                                )
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            var oxText by remember(item, item.offsetX) { mutableStateOf(item.offsetX.roundToInt().toString()) }
                                            var oyText by remember(item, item.offsetY) { mutableStateOf(item.offsetY.roundToInt().toString()) }
                                            AeroTextField(
                                                value = oxText,
                                                onValueChange = { v ->
                                                    oxText = v
                                                    v.trim().toDoubleOrNull()?.let { state.setImageLayerOffset(index, it, item.offsetY) }
                                                },
                                                placeholder = "X",
                                                modifier = Modifier.weight(1f),
                                            )
                                            AeroTextField(
                                                value = oyText,
                                                onValueChange = { v ->
                                                    oyText = v
                                                    v.trim().toDoubleOrNull()?.let { state.setImageLayerOffset(index, item.offsetX, it) }
                                                },
                                                placeholder = "Y",
                                                modifier = Modifier.weight(1f),
                                            )
                                            EditorButton(
                                                text = "RX",
                                                selected = item.repeatX,
                                                height = 22.dp,
                                                onClick = { state.setImageLayerRepeat(index, !item.repeatX, item.repeatY) },
                                            )
                                            EditorButton(
                                                text = "RY",
                                                selected = item.repeatY,
                                                height = 22.dp,
                                                onClick = { state.setImageLayerRepeat(index, item.repeatX, !item.repeatY) },
                                            )
                                        }
                                    }
                                }

                                if (editable && selected) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        EditorButton(
                                            text = "↑",
                                            enabled = index < map.layers.lastIndex,
                                            onClick = { state.moveLayer(index, 1) },
                                            height = 24.dp,
                                        )
                                        EditorButton(
                                            text = "↓",
                                            enabled = index > 0,
                                            onClick = { state.moveLayer(index, -1) },
                                            height = 24.dp,
                                        )
                                        EditorButton(
                                            text = readI18n("mapeditor.layer.renameShort"),
                                            onClick = { prompt = LayerDialogPrompt.Rename(index, item.name) },
                                            height = 24.dp,
                                            modifier = Modifier.weight(1f),
                                        )
                                        EditorButton(
                                            text = "×",
                                            isDanger = true,
                                            enabled = map.layers.size > 1,
                                            onClick = { state.removeLayer(index) },
                                            height = 24.dp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    EditorLazyVerticalScrollbar(layerListState, Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }

    if (embedded) {
        Box(modifier) { body() }
    } else {
        AeroPanel(modifier, borderColor = colors.outlineVariant) { body() }
    }

    prompt?.let { active ->
        val title = when (active) {
            LayerDialogPrompt.AddTile -> "ADD TILE LAYER"
            LayerDialogPrompt.AddGroup -> "ADD OBJECT GROUP"
            LayerDialogPrompt.AddImage -> "ADD IMAGE LAYER"
            is LayerDialogPrompt.Rename -> "RENAME LAYER"
        }
        val initial = when (active) {
            LayerDialogPrompt.AddTile -> "Layer ${(map?.layers?.size ?: 0) + 1}"
            LayerDialogPrompt.AddGroup -> "Objects ${(map?.layers?.size ?: 0) + 1}"
            LayerDialogPrompt.AddImage -> "Image ${(map?.layers?.size ?: 0) + 1}"
            is LayerDialogPrompt.Rename -> active.currentName
        }
        LayerNameDialog(
            title = title,
            initialName = initial,
            onConfirm = { entered ->
                val clean = entered.trim()
                if (clean.isNotEmpty()) {
                    when (active) {
                        LayerDialogPrompt.AddTile -> state.addTileLayer(clean)
                        LayerDialogPrompt.AddGroup -> state.addObjectGroup(clean)
                        LayerDialogPrompt.AddImage -> state.addImageLayer(clean)
                        is LayerDialogPrompt.Rename -> state.renameLayer(active.index, clean)
                    }
                }
                prompt = null
            },
            onDismiss = { prompt = null },
        )
    }
}

@Composable
private fun LayerNameDialog(
    title: String,
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(initialName) { mutableStateOf(initialName) }
    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 380.dp) { _, _ ->
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AeroHeaderWithCloseButton(title = title, tag = "LAYER", onDismissRequest = dismiss)
                AeroDivider()
                AeroTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = readI18n("mapeditor.layer.namePlaceholder"),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    EditorButton(text = readI18n("mapeditor.common.cancel"), onClick = dismiss, height = 30.dp)
                    EditorButton(
                        text = readI18n("mapeditor.common.confirm"),
                        selected = true,
                        enabled = draft.isNotBlank(),
                        onClick = {
                            onConfirm(draft)
                            dismiss()
                        },
                        height = 30.dp,
                    )
                }
            }
        }
    }
}
