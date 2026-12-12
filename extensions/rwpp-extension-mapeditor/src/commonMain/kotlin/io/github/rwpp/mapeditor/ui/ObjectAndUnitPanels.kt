/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (ObjectPanel, UnitPanel, ObjectInspector, UnitPicker), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import io.github.rwpp.api.ui.aero.AeroToggleTile
import io.github.rwpp.api.ui.aero.AnimatedDialog
import io.github.rwpp.api.ui.aero.LocalAeroFocusTracker
import io.github.rwpp.api.ui.core.UnitTypeIconBridge
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.editor.Tool
import io.github.rwpp.mapeditor.editor.UnitPreset
import io.github.rwpp.mapeditor.game.CLIENT_TEAM_SWATCHES
import io.github.rwpp.mapeditor.game.ClientUnitEntry
import io.github.rwpp.mapeditor.game.FieldDef
import io.github.rwpp.mapeditor.game.FieldType
import io.github.rwpp.mapeditor.game.LIVE_UNIT_CATEGORIES
import io.github.rwpp.mapeditor.game.LiveClientCatalog
import io.github.rwpp.mapeditor.game.ObjectGroupKind
import io.github.rwpp.mapeditor.game.ObjectTypes
import io.github.rwpp.mapeditor.game.SpawnUnitEntry
import io.github.rwpp.mapeditor.game.SpawnUnits
import io.github.rwpp.mapeditor.platform.imageBitmapFromArgb
import io.github.rwpp.mapeditor.tmx.TmxObject
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.TmxPoint
import io.github.rwpp.mapeditor.tmx.TmxSerializer
import io.github.rwpp.mapeditor.tmx.TmxText
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal const val MIN_TEAM_ID = -1
internal const val MAX_TEAM_ID = 99

internal fun parseTeamValue(raw: String, allowNone: Boolean, allowUnset: Boolean): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return if (allowUnset) "" else null
    if (trimmed.equals("none", ignoreCase = true)) return if (allowNone) "none" else null
    val parsed = trimmed.toIntOrNull() ?: return null
    if (parsed !in MIN_TEAM_ID..MAX_TEAM_ID) return null
    return parsed.toString()
}

internal fun stepTeamValue(current: String, delta: Int): String {
    val base = current.trim().toIntOrNull() ?: 0
    return (base + delta).coerceIn(MIN_TEAM_ID, MAX_TEAM_ID).toString()
}

internal fun teamSwatchColor(team: String): Color {
    val trimmed = team.trim().lowercase()
    CLIENT_TEAM_SWATCHES.firstOrNull { it.value.equals(trimmed, true) }?.let {
        return Color(it.colorArgb.toInt())
    }
    val numeric = trimmed.toIntOrNull() ?: return Color(0xFF6B7785)
    if (numeric < 0) return Color(0xFF8C96A0)
    val palette = CLIENT_TEAM_SWATCHES.take(10)
    return Color(palette[numeric % palette.size].colorArgb.toInt())
}

private data class ListedObjectEntry(
    val groupIndex: Int,
    val groupName: String,
    val obj: TmxObject,
)

/** Unified right-hand sidebar: single Object list (all object groups, incl. units) + Inspector. */
@Composable
fun RightEditorSidebar(
    state: EditorState,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AeroPanel(Modifier.fillMaxWidth().weight(1f), borderColor = colors.outlineVariant) {
            Column(
                modifier = Modifier.fillMaxSize().padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AeroHeader(title = "OBJECTS", tag = "ALL GROUPS")
                AeroDivider()
                ObjectListSection(state, Modifier.fillMaxWidth().weight(1f))
            }
        }

        ObjectInspectorPanel(state, Modifier.fillMaxWidth().weight(1.25f))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ObjectListSection(state: EditorState, modifier: Modifier, inDrawer: Boolean = false) {
    state.structureRevision
    val map = state.map
    val colors = MaterialTheme.colorScheme
    var search by remember { mutableStateOf("") }
    var groupFilterIndex by remember(map) { mutableIntStateOf(-1) } // -1 = All object groups
    var showCreatePicker by remember { mutableStateOf(false) }
    var showUnitPlacePicker by remember { mutableStateOf(false) }
    val unitBitmaps = remember(state) { HashMap<String, ImageBitmap?>() }

    val objectGroups = remember(map, state.structureRevision) {
        map?.layers?.withIndex()?.mapNotNull { (idx, item) ->
            (item as? TmxObjectGroup)?.let { idx to it }
        }.orEmpty()
    }
    val effectiveFilter = if (groupFilterIndex >= 0 && objectGroups.any { it.first == groupFilterIndex }) {
        groupFilterIndex
    } else {
        -1
    }

    val headerControls: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EditorButton(
                    text = if (state.createObjectType != null) {
                        readI18n("mapeditor.object.cancelCreate")
                    } else {
                        readI18n("mapeditor.object.create")
                    },
                    onClick = {
                        if (state.createObjectType != null) state.createObjectType = null else showCreatePicker = true
                    },
                    isDanger = state.createObjectType != null,
                    selected = state.createObjectType != null,
                    enabled = map != null,
                    modifier = Modifier.weight(1f),
                )
                EditorButton(
                    text = readI18n("mapeditor.object.placeUnit"),
                    selected = state.tool == Tool.UNIT,
                    accentColor = colors.secondary,
                    enabled = map != null,
                    onClick = { showUnitPlacePicker = true },
                )
                EditorButton(
                    text = readI18n("mapeditor.object.duplicate"),
                    onClick = { state.duplicateSelectedObject() },
                    enabled = state.selectedObject() != null,
                )
                EditorButton(
                    text = readI18n("mapeditor.common.delete"),
                    isDanger = true,
                    onClick = { state.deleteSelectedObject() },
                    enabled = state.selectedObject() != null,
                )
            }

            if (state.tool == Tool.UNIT) {
                val activeUnitName = state.unitPreset?.let { it.customUnit ?: it.unit }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.secondary.copy(alpha = 0.1f))
                        .border(1.dp, colors.secondary.copy(alpha = 0.55f))
                        .padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (activeUnitName != null) {
                            LiveUnitIcon(state, activeUnitName, state.placeTeam, unitBitmaps, 24.dp)
                        }
                        Text(
                            text = activeUnitName ?: readI18n("mapeditor.status.pickUnit"),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        EditorButton(
                            text = readI18n("mapeditor.unit.pick"),
                            selected = true,
                            accentColor = colors.secondary,
                            height = 24.dp,
                            onClick = { showUnitPlacePicker = true },
                        )
                    }
                    TeamSelectorField(
                        label = readI18n("mapeditor.unit.team"),
                        value = state.placeTeam,
                        allowUnset = false,
                        allowNone = false,
                        compact = true,
                        onValueChange = { state.placeTeam = it.ifBlank { "0" } },
                    )
                }
            }

            state.createObjectType?.let { pending ->
                Text(
                    text = readI18n("mapeditor.object.dragToCreate", pending.ifBlank { "object" }),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.primary,
                )
            }
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!inDrawer) headerControls()

        if (objectGroups.isEmpty()) {
            if (inDrawer) headerControls()
            Text(
                text = readI18n("mapeditor.object.noGroup"),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        } else {
            val allEntries = remember(objectGroups, effectiveFilter, state.structureRevision) {
                buildList {
                    for ((gIdx, grp) in objectGroups) {
                        if (effectiveFilter >= 0 && gIdx != effectiveFilter) continue
                        for (obj in grp.objects) {
                            add(ListedObjectEntry(gIdx, grp.name, obj))
                        }
                    }
                }
            }
            val needle = search.trim().lowercase()
            val filtered = allEntries.filter { entry ->
                val obj = entry.obj
                val effType = ObjectTypes.effectiveType(obj)
                needle.isEmpty() ||
                    obj.name.lowercase().contains(needle) ||
                    obj.type.lowercase().contains(needle) ||
                    effType.lowercase().contains(needle) ||
                    entry.groupName.lowercase().contains(needle) ||
                    obj.properties.values.any { it.lowercase().contains(needle) }
            }
            val totalCount = objectGroups.sumOf { it.second.objects.size }

            val searchAndMeta: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EditorButton(
                            text = "${readI18n("mapeditor.object.allGroups")} ($totalCount)",
                            selected = effectiveFilter == -1,
                            height = 24.dp,
                            onClick = { groupFilterIndex = -1 },
                        )
                        for ((gIdx, grp) in objectGroups) {
                            EditorButton(
                                text = "${grp.name} (${grp.objects.size})",
                                selected = effectiveFilter == gIdx,
                                accentColor = colors.secondary,
                                height = 24.dp,
                                onClick = {
                                    groupFilterIndex = gIdx
                                    state.activeObjectGroupIndex = gIdx
                                    state.bumpStructure()
                                },
                            )
                        }
                    }
                    AeroTextField(
                        value = search,
                        onValueChange = { search = it },
                        placeholder = readI18n("mapeditor.object.searchPlaceholder"),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EditorButton(
                            text = readI18n("mapeditor.view.snap"),
                            selected = state.snapObjectsToGrid,
                            accentColor = colors.secondary,
                            height = 22.dp,
                            onClick = { state.setGridSnap(!state.snapObjectsToGrid) },
                        )
                        EditorButton(
                            text = readI18n("mapeditor.object.alwaysShowName"),
                            selected = state.alwaysShowSelectedObjectName,
                            accentColor = Color(0xFF4CE8FF),
                            height = 22.dp,
                            onClick = { state.updateAlwaysShowSelectedObjectName(!state.alwaysShowSelectedObjectName) },
                        )
                        EditorButton(
                            text = "-",
                            height = 22.dp,
                            enabled = state.objectLabelFontSize > 8f,
                            onClick = { state.updateObjectLabelFontSize((state.objectLabelFontSize - 2f).coerceAtLeast(8f)) },
                        )
                        Text(
                            text = "${state.objectLabelFontSize.roundToInt()}sp",
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.primary,
                        )
                        EditorButton(
                            text = "+",
                            height = 22.dp,
                            enabled = state.objectLabelFontSize < 28f,
                            onClick = { state.updateObjectLabelFontSize((state.objectLabelFontSize + 2f).coerceAtMost(28f)) },
                        )
                    }
                }
            }
            if (!inDrawer) searchAndMeta()
            val objListState = rememberLazyListState()
            Box(Modifier.fillMaxWidth().weight(1f)) {
                LazyColumn(
                    state = objListState,
                    modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    if (inDrawer) {
                        item(key = "obj-drawer-controls") { headerControls() }
                        item(key = "obj-drawer-search") { searchAndMeta() }
                    }
                    itemsIndexed(filtered, key = { idx, entry -> "${entry.groupIndex}-${entry.obj.id}-$idx" }) { _, entry ->
                        val obj = entry.obj
                        val effType = ObjectTypes.effectiveType(obj)
                        val selected = entry.groupIndex == state.activeObjectGroupIndex && obj.id == state.selectedObjectId
                        val color = Color.fromArgb(ObjectTypes.color(obj))
                        val unitName = if (obj.isUnit) {
                            obj.properties["customUnit"]?.takeIf { it.isNotBlank() }
                                ?: obj.properties["unit"]?.takeIf { it.isNotBlank() }
                        } else {
                            null
                        }
                        val teamProp = obj.properties["team"]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (selected) color.copy(alpha = 0.2f) else colors.surfaceVariant.copy(alpha = 0.25f))
                                .border(if (selected) 1.5.dp else 1.dp, if (selected) color else colors.outlineVariant.copy(alpha = 0.5f))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    state.select(entry.groupIndex, obj.id)
                                    state.tool = Tool.OBJECT
                                    val bounds = state.objectBounds(obj)
                                    state.centerOn(bounds[0] + bounds[2] / 2.0, bounds[1] + bounds[3] / 2.0)
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (unitName != null) {
                                LiveUnitIcon(state, unitName, teamProp, unitBitmaps, 20.dp)
                            } else {
                                Box(Modifier.size(8.dp).background(color))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = obj.name.ifBlank { unitName ?: effType.ifBlank { "#${obj.id}" } },
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (obj.visible) colors.onSurface else colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = buildString {
                                    if (effType.isNotBlank()) append(effType)
                                    if (obj.isUnit && !teamProp.isNullOrBlank()) {
                                        if (isNotEmpty()) append(" · ")
                                        append("T$teamProp")
                                    }
                                    if (effectiveFilter == -1) {
                                        if (isNotEmpty()) append(" · ")
                                        append(entry.groupName)
                                    }
                                }
                                if (subtitle.isNotEmpty()) {
                                    Text(
                                        text = subtitle,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            EditorButton(
                                text = "×",
                                isDanger = true,
                                height = 22.dp,
                                onClick = { state.removeObject(entry.groupIndex, obj.id) },
                            )
                        }
                    }
                }
                EditorLazyVerticalScrollbar(objListState, Modifier.align(Alignment.CenterEnd))
            }
        }
    }

    if (showCreatePicker) {
        ObjectTypePickerDialog(
            onSelect = { type ->
                showCreatePicker = false
                if (type == "unit") {
                    showUnitPlacePicker = true
                } else {
                    state.createObjectType = type
                    state.tool = Tool.OBJECT
                    state.setStatus("mapeditor.object.dragToCreate", type.ifBlank { "object" })
                }
            },
            onDismiss = { showCreatePicker = false },
        )
    }

    if (showUnitPlacePicker) {
        UnitPickerDialog(
            state = state,
            onPickEntry = { entry ->
                state.unitPreset = if (entry.isCustom) {
                    UnitPreset("", customUnit = entry.internalName)
                } else {
                    UnitPreset(entry.internalName)
                }
                state.tool = Tool.UNIT
                state.setStatus("mapeditor.status.unitSelected", entry.displayName, state.placeTeam)
                showUnitPlacePicker = false
            },
            onDismiss = { showUnitPlacePicker = false },
        )
    }
}

@Composable
private fun ObjectTypePickerDialog(
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val grouped = remember {
        ObjectGroupKind.entries.map { kind -> kind to ObjectTypes.ALL.filter { it.group == kind } }
            .filter { it.second.isNotEmpty() }
    }
    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 560.dp, maxHeight = 520.dp) { _, _ ->
            Column(
                modifier = Modifier.fillMaxSize().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AeroHeaderWithCloseButton(title = "CREATE OBJECT", tag = "TRIGGER & MARKER", onDismissRequest = dismiss)
                val typeListState = rememberLazyListState()
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = typeListState,
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for ((kind, defs) in grouped) {
                            item(key = "header-${kind.name}") {
                                Text(
                                    text = readI18n("mapeditor.group.${kind.name.lowercase()}"),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            items(defs, key = { "def-${it.id}" }) { def ->
                                val color = Color.fromArgb(ObjectTypes.color(def.type, def.fixedName.orEmpty()))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) {
                                            onSelect(def.type)
                                            dismiss()
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.size(10.dp).background(color))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = readI18n("mapeditor.type.${def.id}"),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = readI18n("mapeditor.typeDesc.${def.id}"),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (def.triggersLayerOnly) {
                                        AeroBadge(text = "TRIGGERS", color = MaterialTheme.colorScheme.secondary)
                                    }
                                }
                            }
                        }
                    }
                    EditorLazyVerticalScrollbar(typeListState, Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }
}

@Composable
internal fun TeamColorStrip(
    selectedTeam: String,
    onSelect: (String) -> Unit,
    allowNone: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (swatch in CLIENT_TEAM_SWATCHES) {
            if (!allowNone && swatch.value == "none") continue
            val active = selectedTeam.equals(swatch.value, true)
            val color = Color(swatch.colorArgb.toInt())
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .background(color.copy(alpha = if (active) 0.92f else 0.42f))
                    .border(if (active) 2.dp else 1.dp, if (active) Color.White else color)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onSelect(swatch.value) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = swatch.shortLabel,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (active) Color.Black else Color.White,
                )
            }
        }
    }
}

/**
 * Team selector supporting Rusted Warfare's full team range (-1 neutral, 0..99, optional none/unset)
 * with 1-tap quick swatches for common teams plus stepper buttons and direct numeric input.
 */
@Composable
internal fun TeamSelectorField(
    label: String,
    value: String,
    allowUnset: Boolean = true,
    allowNone: Boolean = true,
    compact: Boolean = false,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    var draft by remember(value) { mutableStateOf(value) }
    val swatchColor = teamSwatchColor(value)

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                if (value.isNotBlank()) {
                    Box(Modifier.size(8.dp).background(swatchColor))
                }
                Text(label, fontSize = 11.sp, color = colors.onSurfaceVariant)
            }
            Text(
                text = if (value.isBlank()) readI18n("mapeditor.common.unset") else teamLabel(value),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                color = if (value.isBlank()) colors.onSurfaceVariant else colors.primary,
            )
        }

        TeamColorStrip(
            selectedTeam = value,
            allowNone = allowNone,
            onSelect = {
                draft = it
                onValueChange(it)
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            EditorButton(
                text = "-",
                height = 38.dp,
                onClick = {
                    val next = stepTeamValue(value, -1)
                    draft = next
                    onValueChange(next)
                },
            )
            AeroTextField(
                value = draft,
                onValueChange = { raw ->
                    draft = raw
                    parseTeamValue(raw, allowNone = allowNone, allowUnset = allowUnset)?.let(onValueChange)
                },
                placeholder = "-1..99",
                modifier = Modifier.weight(1f),
            )
            EditorButton(
                text = "+",
                height = 38.dp,
                onClick = {
                    val next = stepTeamValue(value, 1)
                    draft = next
                    onValueChange(next)
                },
            )
            if (allowUnset && value.isNotEmpty()) {
                EditorButton(
                    text = readI18n("mapeditor.common.clear"),
                    height = 38.dp,
                    onClick = {
                        draft = ""
                        onValueChange("")
                    },
                )
            }
        }
    }
}

/** Renders a live native unit sprite via [UnitTypeIconBridge] (supports mod units + team color), falling back to official atlas. */
@Composable
internal fun LiveUnitIcon(
    state: EditorState,
    unitName: String,
    team: String?,
    cache: HashMap<String, ImageBitmap?>,
    size: Dp,
) {
    val teamId = team?.toIntOrNull() ?: -1
    val liveBitmap by produceState<ImageBitmap?>(null, unitName, teamId) {
        val loader = UnitTypeIconBridge.loadUnitTypeIcon ?: return@produceState
        var attempts = 0
        while (value == null && attempts++ < 8) {
            value = loader(unitName, teamId)
            if (value == null) delay(120L)
        }
    }
    val bmp = liveBitmap
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = unitName,
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.None,
            modifier = Modifier
                .size(size)
                .background(Color(0xFF161C24))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        )
    } else {
        UnitThumbnail(state, unitName, team, cache, size)
    }
}

@Composable
internal fun UnitThumbnail(
    state: EditorState,
    unitName: String,
    team: String?,
    cache: HashMap<String, ImageBitmap?>,
    size: Dp,
) {
    val tile = remember(unitName, team) { runCatching { state.services.units.find(unitName, team) }.getOrNull() }
    val bitmap = tile?.let {
        cache.getOrPut(it.tileset.image.lowercase()) {
            state.services.unitAtlas(it.tileset.image)?.let { raster -> imageBitmapFromArgb(raster.width, raster.height, raster.pixels) }
        }
    }
    if (tile == null || bitmap == null) {
        Box(
            Modifier.size(size).background(Color(0xFF1D242E)).border(1.dp, MaterialTheme.colorScheme.outlineVariant),
            contentAlignment = Alignment.Center,
        ) {
            Text("?", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val src = tile.tileset.sourceRect(tile.localId)
    Canvas(Modifier.size(size).background(Color(0xFF161C24)).border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))) {
        if (src[0] + src[2] <= bitmap.width && src[1] + src[3] <= bitmap.height) {
            drawImage(
                bitmap,
                IntOffset(src[0], src[1]),
                IntSize(src[2], src[3]),
                IntOffset.Zero,
                IntSize(this.size.width.toInt(), this.size.height.toInt()),
                filterQuality = FilterQuality.None,
            )
        }
    }
}

/** Selected object inspector with unified unit editing, typed trigger fields, spawnUnits builder, and delete/duplicate actions. */
@Composable
fun ObjectInspectorPanel(
    state: EditorState,
    modifier: Modifier = Modifier,
    embedded: Boolean = false,
) {
    state.structureRevision
    val colors = MaterialTheme.colorScheme
    val obj = state.selectedObject()
    val groupIndex = state.activeObjectGroupIndex
    var showFullInspector by remember { mutableStateOf(false) }

    val body: @Composable () -> Unit = {
        Column(
            modifier = if (embedded) Modifier.fillMaxSize() else Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!embedded) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AeroHeader(title = "INSPECTOR", tag = "PROPERTIES", modifier = Modifier.weight(1f))
                    if (obj != null) {
                        AeroBadge(text = "#${obj.id}", color = colors.primary)
                        EditorButton(
                            text = "+",
                            accentColor = Color(0xFF4CE8FF),
                            height = 24.dp,
                            onClick = { showFullInspector = true },
                        )
                        EditorButton(
                            text = readI18n("mapeditor.object.duplicate"),
                            height = 24.dp,
                            onClick = { state.duplicateSelectedObject() },
                        )
                        EditorButton(
                            text = readI18n("mapeditor.common.delete"),
                            isDanger = true,
                            height = 24.dp,
                            onClick = { state.deleteSelectedObject() },
                        )
                    }
                }
                AeroDivider()
            } else if (obj != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AeroBadge(text = "#${obj.id}", color = colors.primary)
                    Text(
                        text = obj.name.ifBlank { ObjectTypes.effectiveType(obj).ifBlank { "#${obj.id}" } },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    EditorButton(
                        text = "+",
                        accentColor = Color(0xFF4CE8FF),
                        height = 26.dp,
                        onClick = { showFullInspector = true },
                    )
                    EditorButton(
                        text = readI18n("mapeditor.object.duplicate"),
                        height = 26.dp,
                        onClick = { state.duplicateSelectedObject() },
                    )
                    EditorButton(
                        text = readI18n("mapeditor.common.delete"),
                        isDanger = true,
                        height = 26.dp,
                        onClick = { state.deleteSelectedObject() },
                    )
                }
                AeroDivider()
            }

            if (obj == null) {
                Text(
                    text = readI18n("mapeditor.inspector.none"),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            } else {
                val stacked = remember(state.structureRevision, state.selectedObjectId, state.lastPickedCandidates) {
                    state.overlappingObjectsForSelection()
                }
                if (stacked.size > 1) {
                    OverlappingObjectSelector(
                        state = state,
                        stacked = stacked,
                        selectedId = obj.id,
                    )
                }
                ObjectInspectorBody(state, groupIndex, obj, Modifier.fillMaxWidth().weight(1f))
            }
        }
    }

    if (embedded) {
        Box(modifier) { body() }
    } else {
        AeroPanel(modifier, borderColor = colors.outlineVariant) { body() }
    }

    if (showFullInspector && obj != null) {
        AnimatedDialog(onDismissRequest = { showFullInspector = false }) { dismiss ->
            ResponsiveDialogPanel(maxWidth = 680.dp, maxHeight = 620.dp) { _, _ ->
                Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AeroHeaderWithCloseButton(
                        title = "OBJECT INSPECTOR",
                        tag = "#${obj.id} ${obj.name.ifBlank { ObjectTypes.effectiveType(obj) }}",
                        onDismissRequest = dismiss,
                    )
                    AeroDivider()
                    ObjectInspectorBody(state, groupIndex, obj, Modifier.fillMaxWidth().weight(1f), expandAllSections = true)
                }
            }
        }
    }
}

private data class ExpandedPropertyPrompt(
    val title: String,
    val initialValue: String,
    val isIdList: Boolean,
    val onApply: (String) -> Unit,
)

@Composable
private fun OverlappingObjectSelector(
    state: EditorState,
    stacked: List<Pair<Int, TmxObject>>,
    selectedId: Int,
) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(true) }
    val scroll = rememberScrollState()
    val useNestedScroll = stacked.size > 4
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceVariant.copy(alpha = 0.24f))
            .border(1.dp, colors.primary.copy(alpha = 0.45f))
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { expanded = !expanded },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (expanded) "▾" else "▸",
                fontSize = 11.sp,
                color = colors.primary,
            )
            Text(
                text = readI18n("mapeditor.inspector.stackedHere"),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            AeroBadge(text = "${stacked.size}", color = colors.primary)
        }
        if (expanded) {
            Box(
                modifier = if (useNestedScroll) {
                    Modifier.fillMaxWidth().heightIn(max = 132.dp)
                } else {
                    Modifier.fillMaxWidth()
                },
            ) {
                Column(
                    modifier = if (useNestedScroll) {
                        Modifier.fillMaxWidth().padding(end = 10.dp).verticalScroll(scroll)
                    } else {
                        Modifier.fillMaxWidth()
                    },
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    for ((grpIdx, item) in stacked) {
                        val isSel = item.id == selectedId
                        val effType = ObjectTypes.effectiveType(item)
                        val propId = item.properties["id"]?.takeIf { it.isNotBlank() }
                        val title = when {
                            item.name.isNotBlank() -> item.name
                            propId != null && effType.isNotBlank() -> "$effType#$propId"
                            propId != null -> "#$propId"
                            effType.isNotBlank() -> effType
                            else -> "#${item.id}"
                        }
                        val swatch = Color.fromArgb(ObjectTypes.color(effType, item.name))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (isSel) colors.primary.copy(alpha = 0.18f) else colors.surface.copy(alpha = 0.35f))
                                .border(if (isSel) 1.5.dp else 1.dp, if (isSel) colors.primary else colors.outlineVariant.copy(alpha = 0.5f))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { state.select(grpIdx, item.id) }
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(8.dp).background(swatch))
                            Text(
                                text = "#${item.id} $title",
                                fontSize = 11.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (effType.isNotBlank()) {
                                AeroBadge(text = effType, color = swatch)
                            }
                        }
                    }
                }
                if (useNestedScroll) {
                    EditorVerticalScrollbar(scroll, Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }
}

@Composable
private fun ObjectInspectorBody(
    state: EditorState,
    groupIndex: Int,
    obj: TmxObject,
    modifier: Modifier,
    expandAllSections: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    var unitPickerField by remember { mutableStateOf<FieldDef?>(null) }
    var pickingUnitHeader by remember { mutableStateOf(false) }
    var spawnUnitsField by remember { mutableStateOf<FieldDef?>(null) }
    var expandedPrompt by remember { mutableStateOf<ExpandedPropertyPrompt?>(null) }
    var colorPrompt by remember { mutableStateOf<ColorPickerPrompt?>(null) }
    var newPropKey by remember { mutableStateOf("") }
    var newPropVal by remember { mutableStateOf("") }
    val unitBitmaps = remember(state) { HashMap<String, ImageBitmap?>() }

    val pointNames = remember(state.structureRevision, state.map) {
        val names = ArrayList<String>()
        names += ""
        state.map?.allLeafLayers()?.filterIsInstance<TmxObjectGroup>()?.forEach { g ->
            g.objects.filter { it.type.equals("point", true) && it.name.isNotBlank() }.forEach { names += it.name }
        }
        names.distinct()
    }

    fun edit(merge: String? = null, block: (TmxObject) -> Unit) {
        state.updateObject(groupIndex, obj.id, mergeKey = merge, mutate = block)
    }

    val effectiveType = ObjectTypes.effectiveType(obj)

    Box(modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(end = 10.dp).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Unified unit preview & quick switcher for both sandbox-saved and directly placed units
            if (obj.isUnit) {
                val unitName = obj.properties["customUnit"]?.takeIf { it.isNotBlank() }
                    ?: obj.properties["unit"]?.takeIf { it.isNotBlank() }
                    ?: ""
                val teamProp = obj.properties["team"].orEmpty()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.primary.copy(alpha = 0.08f))
                        .border(1.dp, colors.primary.copy(alpha = 0.45f))
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (unitName.isNotBlank()) {
                        LiveUnitIcon(state, unitName, teamProp, unitBitmaps, 36.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = unitName.ifBlank { readI18n("mapeditor.type.unit") },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (teamProp.isNotBlank()) teamLabel(teamProp) else readI18n("mapeditor.common.unset"),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    EditorButton(
                        text = readI18n("mapeditor.unit.pick"),
                        selected = true,
                        height = 28.dp,
                        onClick = { pickingUnitHeader = true },
                    )
                }
            }

            // Basic identity
            InspectorTextField(
                label = readI18n("mapeditor.inspector.name"),
                value = obj.name,
                onValueChange = { v -> edit("name") { it.name = v } },
            )

            val typeOptions = remember { ObjectTypes.ALL }
            val currentTypeIdx = typeOptions.indexOfFirst { it.type == effectiveType }.coerceAtLeast(0)
            AeroDropdownMenu(
                label = readI18n("mapeditor.inspector.type"),
                items = typeOptions.map { readI18n("mapeditor.type.${it.id}") },
                selectedIndex = currentTypeIdx,
                onItemSelected = { idx ->
                    val chosen = typeOptions[idx]
                    edit("type") {
                        if (chosen.fixedName != null) {
                            it.name = chosen.fixedName
                            it.type = ""
                        } else {
                            it.type = chosen.type
                        }
                        if (chosen.point) {
                            it.clearShapes()
                            it.point = true
                            it.width = 0.0
                            it.height = 0.0
                        } else if (it.point) {
                            it.point = false
                            if (it.width <= 0.0) it.width = 40.0
                            if (it.height <= 0.0) it.height = 40.0
                        }
                        for ((k, v) in chosen.defaults) if (k !in it.properties) it.properties[k] = v
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            // Shape selector (Tiled 1.x compatible: Rectangle / Ellipse / Point / Polygon / Polyline / Text)
            if (obj.gid == null) {
                val shapeKeys = remember { listOf("rect", "ellipse", "point", "polygon", "polyline", "text") }
                val currentShapeIdx = when {
                    obj.isPolygon -> 3
                    obj.isPolyline -> 4
                    obj.isText -> 5
                    obj.point -> 2
                    obj.ellipse -> 1
                    else -> 0
                }
                AeroDropdownMenu(
                    label = readI18n("mapeditor.inspector.shape"),
                    items = shapeKeys.map { readI18n("mapeditor.shape.$it") },
                    selectedIndex = currentShapeIdx,
                    onItemSelected = { idx ->
                        if (idx == currentShapeIdx) return@AeroDropdownMenu
                        edit("shape") {
                            val refW = it.width.takeIf { v -> v > 0.0 } ?: 40.0
                            val refH = it.height.takeIf { v -> v > 0.0 } ?: 40.0
                            it.clearShapes()
                            when (idx) {
                                0 -> { it.width = refW; it.height = refH }
                                1 -> { it.ellipse = true; it.width = refW; it.height = refH }
                                2 -> { it.point = true; it.width = 0.0; it.height = 0.0 }
                                3 -> {
                                    it.width = 0.0; it.height = 0.0
                                    it.polygon = mutableListOf(
                                        TmxPoint(0.0, 0.0),
                                        TmxPoint(refW, 0.0),
                                        TmxPoint(refW, refH),
                                        TmxPoint(0.0, refH),
                                    )
                                }
                                4 -> {
                                    it.width = 0.0; it.height = 0.0
                                    it.polyline = mutableListOf(
                                        TmxPoint(0.0, 0.0),
                                        TmxPoint(refW, refH),
                                    )
                                }
                                5 -> {
                                    it.width = refW.coerceAtLeast(80.0); it.height = refH.coerceAtLeast(24.0)
                                    it.text = TmxText(text = it.name.ifBlank { "Text" }, pixelSize = 16, color = "#ffffff")
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Geometry
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                InspectorNumberField("X", obj.x, Modifier.weight(1f)) { v -> edit("x") { it.x = v } }
                InspectorNumberField("Y", obj.y, Modifier.weight(1f)) { v -> edit("y") { it.y = v } }
            }
            if (!obj.point && !obj.hasVertices) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    InspectorNumberField("W", obj.width, Modifier.weight(1f)) { v -> edit("w") { it.width = v.coerceAtLeast(0.0) } }
                    InspectorNumberField("H", obj.height, Modifier.weight(1f)) { v -> edit("h") { it.height = v.coerceAtLeast(0.0) } }
                }
            }
            val verts = obj.vertices()
            if (verts != null) {
                var vertsExpanded by remember(obj.id) { mutableStateOf(verts.size <= 12) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surfaceVariant.copy(alpha = 0.25f))
                        .border(1.dp, colors.outlineVariant.copy(alpha = 0.6f))
                        .padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${if (vertsExpanded) "▾" else "▸"} ${readI18n("mapeditor.inspector.vertices", verts.size)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.primary,
                            modifier = Modifier
                                .weight(1f)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { vertsExpanded = !vertsExpanded },
                        )
                        EditorButton(
                            text = "+ ${readI18n("mapeditor.inspector.addVertex")}",
                            height = 22.dp,
                            onClick = {
                                vertsExpanded = true
                                edit("add-vertex") { target ->
                                    val list = target.vertices() ?: return@edit
                                    val last = list.lastOrNull() ?: TmxPoint(0.0, 0.0)
                                    list += TmxPoint(last.x + 20.0, last.y)
                                }
                            },
                        )
                    }
                    if (vertsExpanded) {
                        val vertScroll = rememberScrollState()
                        val useNestedVertScroll = verts.size > 4
                        Box(
                            modifier = if (useNestedVertScroll) {
                                Modifier.fillMaxWidth().heightIn(max = 180.dp)
                            } else {
                                Modifier.fillMaxWidth()
                            },
                        ) {
                            Column(
                                modifier = if (useNestedVertScroll) {
                                    Modifier.fillMaxWidth().padding(end = 10.dp).verticalScroll(vertScroll)
                                } else {
                                    Modifier.fillMaxWidth()
                                },
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                verts.forEachIndexed { vIdx, pt ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.Bottom,
                                    ) {
                                        Text(
                                            text = "#$vIdx",
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = colors.onSurfaceVariant,
                                            modifier = Modifier.padding(bottom = 11.dp),
                                        )
                                        InspectorNumberField("dx", pt.x, Modifier.weight(1f)) { nx ->
                                            edit("vx-$vIdx") { t -> t.vertices()?.let { if (vIdx in it.indices) it[vIdx] = TmxPoint(nx, it[vIdx].y) } }
                                        }
                                        InspectorNumberField("dy", pt.y, Modifier.weight(1f)) { ny ->
                                            edit("vy-$vIdx") { t -> t.vertices()?.let { if (vIdx in it.indices) it[vIdx] = TmxPoint(it[vIdx].x, ny) } }
                                        }
                                        EditorButton(
                                            text = "×",
                                            isDanger = true,
                                            enabled = verts.size > (if (obj.isPolygon) 3 else 2),
                                            height = 38.dp,
                                            onClick = {
                                                edit("del-vertex") { t ->
                                                    t.vertices()?.let { if (vIdx in it.indices) it.removeAt(vIdx) }
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                            if (useNestedVertScroll) {
                                EditorVerticalScrollbar(vertScroll, Modifier.align(Alignment.CenterEnd))
                            }
                        }
                    }
                }
            }
            obj.text?.let { textObj ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surfaceVariant.copy(alpha = 0.25f))
                        .border(1.dp, colors.outlineVariant.copy(alpha = 0.6f))
                        .padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    InspectorTextField(
                        label = readI18n("mapeditor.inspector.textContent"),
                        value = textObj.text,
                        onValueChange = { v -> edit("text-body") { it.text?.text = v } },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        InspectorNumberField("px", (textObj.pixelSize ?: 16).toDouble(), Modifier.weight(1f)) { v ->
                            edit("text-px") { it.text?.pixelSize = v.toInt().coerceIn(6, 128) }
                        }
                        Box(Modifier.weight(1f)) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(readI18n("mapeditor.inspector.textColor"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ColorSwatchButton(
                                        value = textObj.color.orEmpty(),
                                        size = 38.dp,
                                        onClick = {
                                            colorPrompt = ColorPickerPrompt(
                                                title = readI18n("mapeditor.inspector.textColor"),
                                                initialValue = textObj.color.orEmpty(),
                                                onApply = { picked -> edit("text-color") { it.text?.color = picked.trim().takeIf(String::isNotEmpty) } },
                                            )
                                        },
                                    )
                                    AeroTextField(
                                        value = textObj.color.orEmpty(),
                                        onValueChange = { v -> edit("text-color") { it.text?.color = v.trim().takeIf(String::isNotEmpty) } },
                                        placeholder = "#RRGGBB",
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        EditorButton(
                            text = "B",
                            selected = textObj.bold,
                            height = 24.dp,
                            onClick = { edit("text-bold") { it.text?.bold = !(it.text?.bold ?: false) } },
                        )
                        EditorButton(
                            text = "I",
                            selected = textObj.italic,
                            height = 24.dp,
                            onClick = { edit("text-italic") { it.text?.italic = !(it.text?.italic ?: false) } },
                        )
                        EditorButton(
                            text = "U",
                            selected = textObj.underline,
                            height = 24.dp,
                            onClick = { edit("text-underline") { it.text?.underline = !(it.text?.underline ?: false) } },
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                var rotText by remember(obj.id, obj.rotation) {
                    mutableStateOf(obj.rotation?.let { TmxSerializer.number(it) }.orEmpty())
                }
                AeroTextField(
                    value = rotText,
                    onValueChange = { raw ->
                        rotText = raw
                        if (raw.isBlank()) edit("rot") { it.rotation = null }
                        else raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.let { d -> edit("rot") { it.rotation = d } }
                    },
                    placeholder = readI18n("mapeditor.inspector.rotationPlaceholder"),
                    modifier = Modifier.weight(1f),
                )
                if (obj.rotation != null) {
                    EditorButton(text = readI18n("mapeditor.common.clear"), height = 38.dp, onClick = { edit("rot") { it.rotation = null } })
                }
            }

            AeroToggleTile(
                label = readI18n("mapeditor.inspector.visible"),
                checked = obj.visible,
                onCheckedChange = { v -> edit("vis") { it.visible = v } },
                modifier = Modifier.fillMaxWidth(),
            )

            // Typed trigger / marker / unit fields (case-insensitive & alias-aware, grouped in collapsible sections)
            val fields = remember(effectiveType, obj.name, state.structureRevision) { ObjectTypes.fieldsFor(obj) }

            @Composable
            fun renderTypedField(field: FieldDef) {
                val value = field.readValue(obj.properties)
                val label = readI18n("mapeditor.field.${field.labelKey}")
                val setProp: (String) -> Unit = { next ->
                    edit("prop-${field.key}") { field.writeValue(it.properties, next) }
                }
                when (field.type) {
                    FieldType.BOOL -> {
                        AeroToggleTile(
                            label = label,
                            checked = value.equals("true", true),
                            onCheckedChange = { checked -> setProp(if (checked) "true" else "") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    FieldType.ENUM -> {
                        val opts = if (value.isNotEmpty() && value !in field.options) field.options + value else field.options
                        val idx = opts.indexOf(value).coerceAtLeast(0)
                        AeroDropdownMenu(
                            label = label,
                            items = opts.map { it.ifEmpty { readI18n("mapeditor.common.unset") } },
                            selectedIndex = idx,
                            onItemSelected = { setProp(opts[it]) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    FieldType.TEAM -> {
                        TeamSelectorField(
                            label = label,
                            value = value,
                            allowUnset = true,
                            allowNone = true,
                            onValueChange = setProp,
                        )
                    }
                    FieldType.POINT_ID -> {
                        val opts = if (value.isNotEmpty() && value !in pointNames) pointNames + value else pointNames
                        val idx = opts.indexOf(value).coerceAtLeast(0)
                        AeroDropdownMenu(
                            label = label,
                            items = opts.map { it.ifEmpty { readI18n("mapeditor.common.unset") } },
                            selectedIndex = idx,
                            onItemSelected = { setProp(opts[it]) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    FieldType.UNIT -> {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(label, fontSize = 11.sp, color = colors.onSurfaceVariant)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                AeroTextField(
                                    value = value,
                                    onValueChange = setProp,
                                    placeholder = field.placeholder.ifEmpty { "tank" },
                                    modifier = Modifier.weight(1f),
                                )
                                EditorButton(text = readI18n("mapeditor.unit.pick"), height = 38.dp, onClick = { unitPickerField = field })
                            }
                        }
                    }
                    FieldType.UNIT_LIST -> {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(label, fontSize = 11.sp, color = colors.onSurfaceVariant)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                AeroTextField(
                                    value = value,
                                    onValueChange = setProp,
                                    placeholder = field.placeholder.ifEmpty { "tank*3, heavyTank" },
                                    modifier = Modifier.weight(1f),
                                )
                                EditorButton(text = readI18n("mapeditor.spawnUnits.edit"), height = 38.dp, onClick = { spawnUnitsField = field })
                            }
                        }
                    }
                    FieldType.ID_LIST -> {
                        InspectorExpandableTextField(
                            label = label,
                            value = value,
                            onValueChange = setProp,
                            placeholder = field.placeholder.ifEmpty { "id1, id2, !id3" },
                            onExpand = {
                                expandedPrompt = ExpandedPropertyPrompt(
                                    title = "$label (${field.key})",
                                    initialValue = value,
                                    isIdList = true,
                                    onApply = setProp,
                                )
                            },
                        )
                    }
                    FieldType.TEXT -> {
                        InspectorExpandableTextField(
                            label = label,
                            value = value,
                            onValueChange = setProp,
                            placeholder = field.placeholder,
                            multiline = true,
                            onExpand = {
                                expandedPrompt = ExpandedPropertyPrompt(
                                    title = "$label (${field.key})",
                                    initialValue = value,
                                    isIdList = false,
                                    onApply = setProp,
                                )
                            },
                        )
                    }
                    FieldType.COLOR -> {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(label, fontSize = 11.sp, color = colors.onSurfaceVariant)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ColorSwatchButton(
                                    value = value,
                                    size = 38.dp,
                                    onClick = {
                                        colorPrompt = ColorPickerPrompt(
                                            title = "$label (${field.key})",
                                            initialValue = value,
                                            onApply = setProp,
                                        )
                                    },
                                )
                                AeroTextField(
                                    value = value,
                                    onValueChange = setProp,
                                    placeholder = field.placeholder.ifEmpty { "#RRGGBB" },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    FieldType.STRING -> {
                        InspectorExpandableTextField(
                            label = label,
                            value = value,
                            onValueChange = setProp,
                            placeholder = field.placeholder,
                            onExpand = {
                                expandedPrompt = ExpandedPropertyPrompt(
                                    title = "$label (${field.key})",
                                    initialValue = value,
                                    isIdList = false,
                                    onApply = setProp,
                                )
                            },
                        )
                    }
                    else -> {
                        InspectorTextField(
                            label = label,
                            value = value,
                            onValueChange = setProp,
                            placeholder = field.placeholder,
                        )
                    }
                }
            }

            if (fields.isNotEmpty()) {
                val activationFields = fields.filter { it.key in ObjectTypes.TRIGGER_ACTIVATION_KEYS }
                val messageFields = fields.filter { it.key in ObjectTypes.TRIGGER_MESSAGE_KEYS }
                val specificFields = fields.filter { it.key !in ObjectTypes.TRIGGER_ACTIVATION_KEYS && it.key !in ObjectTypes.TRIGGER_MESSAGE_KEYS }
                val isSplitTrigger = activationFields.isNotEmpty() || messageFields.isNotEmpty()

                if (!isSplitTrigger) {
                    AeroDivider()
                    for (field in fields) renderTypedField(field)
                } else {
                    if (specificFields.isNotEmpty()) {
                        val popSpecific = specificFields.count { it.readValue(obj.properties).isNotEmpty() }
                        var openSpecific by remember(obj.id, expandAllSections) { mutableStateOf(true) }
                        AeroDivider()
                        InspectorSectionHeader(
                            title = readI18n("mapeditor.inspector.sectionSpecific"),
                            populated = popSpecific,
                            total = specificFields.size,
                            expanded = openSpecific,
                            onToggle = { openSpecific = !openSpecific },
                        )
                        if (openSpecific) {
                            for (field in specificFields) renderTypedField(field)
                        }
                    }
                    if (activationFields.isNotEmpty()) {
                        val popAct = activationFields.count { it.readValue(obj.properties).isNotEmpty() }
                        var openAct by remember(obj.id, expandAllSections) { mutableStateOf(expandAllSections || popAct > 0 || specificFields.isEmpty()) }
                        AeroDivider()
                        InspectorSectionHeader(
                            title = readI18n("mapeditor.inspector.sectionActivation"),
                            populated = popAct,
                            total = activationFields.size,
                            expanded = openAct,
                            onToggle = { openAct = !openAct },
                        )
                        if (openAct) {
                            for (field in activationFields) renderTypedField(field)
                        }
                    }
                    if (messageFields.isNotEmpty()) {
                        val popMsg = messageFields.count { it.readValue(obj.properties).isNotEmpty() }
                        var openMsg by remember(obj.id, expandAllSections) { mutableStateOf(expandAllSections || popMsg > 0) }
                        AeroDivider()
                        InspectorSectionHeader(
                            title = readI18n("mapeditor.inspector.sectionMessages"),
                            populated = popMsg,
                            total = messageFields.size,
                            expanded = openMsg,
                            onToggle = { openMsg = !openMsg },
                        )
                        if (openMsg) {
                            for (field in messageFields) renderTypedField(field)
                        }
                    }
                }
            }

            // Custom / extra properties (excluding any keys matched case-insensitively or by alias above)
            val extraKeys = obj.properties.keys.filterNot { k -> fields.any { it.matchesKey(k) } }
            var openCustom by remember(obj.id, expandAllSections) { mutableStateOf(true) }
            AeroDivider()
            InspectorSectionHeader(
                title = readI18n("mapeditor.inspector.customProps"),
                populated = extraKeys.size,
                total = extraKeys.size,
                expanded = openCustom,
                onToggle = { openCustom = !openCustom },
            )
            if (openCustom) {
                val customScroll = rememberScrollState()
                val useNestedCustomScroll = extraKeys.size > 6
                if (extraKeys.isNotEmpty()) {
                    Box(
                        modifier = if (useNestedCustomScroll) {
                            Modifier.fillMaxWidth().heightIn(max = 220.dp)
                        } else {
                            Modifier.fillMaxWidth()
                        },
                    ) {
                        Column(
                            modifier = if (useNestedCustomScroll) {
                                Modifier.fillMaxWidth().padding(end = 10.dp).verticalScroll(customScroll)
                            } else {
                                Modifier.fillMaxWidth()
                            },
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            for (key in extraKeys) {
                                val v = obj.properties[key].orEmpty()
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = key,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(0.4f),
                                    )
                                    if (key.contains("color", ignoreCase = true)) {
                                        ColorSwatchButton(
                                            value = v,
                                            size = 28.dp,
                                            onClick = {
                                                colorPrompt = ColorPickerPrompt(
                                                    title = key,
                                                    initialValue = v,
                                                    onApply = { next -> edit("custom-$key") { it.properties[key] = next } },
                                                )
                                            },
                                        )
                                    }
                                    AeroTextField(
                                        value = v,
                                        onValueChange = { next -> edit("custom-$key") { it.properties[key] = next } },
                                        placeholder = "",
                                        modifier = Modifier.weight(0.6f).heightIn(max = 56.dp),
                                    )
                                    EditorButton(
                                        text = "+",
                                        selected = v.length > 20 || '\n' in v,
                                        accentColor = colors.secondary,
                                        height = 28.dp,
                                        onClick = {
                                            expandedPrompt = ExpandedPropertyPrompt(
                                                title = key,
                                                initialValue = v,
                                                isIdList = false,
                                                onApply = { next -> edit("custom-$key") { it.properties[key] = next } },
                                            )
                                        },
                                    )
                                    EditorButton(
                                        text = "×",
                                        isDanger = true,
                                        onClick = { edit { it.properties.remove(key) } },
                                        height = 28.dp,
                                    )
                                }
                            }
                        }
                        if (useNestedCustomScroll) {
                            EditorVerticalScrollbar(customScroll, Modifier.align(Alignment.CenterEnd))
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                AeroTextField(
                    value = newPropKey,
                    onValueChange = { newPropKey = it },
                    placeholder = readI18n("mapeditor.inspector.keyPlaceholder"),
                    modifier = Modifier.weight(0.45f),
                )
                AeroTextField(
                    value = newPropVal,
                    onValueChange = { newPropVal = it },
                    placeholder = readI18n("mapeditor.inspector.valuePlaceholder"),
                    modifier = Modifier.weight(0.55f),
                )
                EditorButton(
                    text = "+",
                    enabled = newPropKey.isNotBlank(),
                    onClick = {
                        val k = newPropKey.trim()
                        val v = newPropVal
                        edit { it.properties[k] = v }
                        newPropKey = ""
                        newPropVal = ""
                    },
                    height = 38.dp,
                )
            }
        }
        EditorVerticalScrollbar(scroll, Modifier.align(Alignment.CenterEnd))
    }

    if (pickingUnitHeader) {
        UnitPickerDialog(
            state = state,
            onPickEntry = { entry ->
                edit("unit-pick") {
                    if (entry.isCustom) {
                        it.properties["customUnit"] = entry.internalName
                        it.properties.remove("unit")
                    } else {
                        it.properties["unit"] = entry.internalName
                        it.properties.remove("customUnit")
                    }
                    if (it.type.isEmpty()) it.type = "unit"
                }
                pickingUnitHeader = false
            },
            onDismiss = { pickingUnitHeader = false },
        )
    }

    unitPickerField?.let { field ->
        UnitPickerDialog(
            state = state,
            onPick = { unitName ->
                edit("prop-${field.key}") { field.writeValue(it.properties, unitName) }
                unitPickerField = null
            },
            onDismiss = { unitPickerField = null },
        )
    }

    spawnUnitsField?.let { field ->
        SpawnUnitsDialog(
            state = state,
            initialRaw = field.readValue(obj.properties),
            onApply = { raw ->
                edit("prop-${field.key}") { field.writeValue(it.properties, raw.trim()) }
                spawnUnitsField = null
            },
            onDismiss = { spawnUnitsField = null },
        )
    }

    expandedPrompt?.let { active ->
        if (active.isIdList) {
            TriggerIdListDialog(
                state = state,
                title = active.title,
                initialValue = active.initialValue,
                onApply = { next ->
                    active.onApply(next)
                    expandedPrompt = null
                },
                onDismiss = { expandedPrompt = null },
            )
        } else {
            ExpandedTextPropertyDialog(
                title = active.title,
                initialValue = active.initialValue,
                onApply = { next ->
                    active.onApply(next)
                    expandedPrompt = null
                },
                onDismiss = { expandedPrompt = null },
            )
        }
    }

    colorPrompt?.let { active ->
        ColorPickerDialog(
            title = active.title,
            initialValue = active.initialValue,
            onApply = { next ->
                active.onApply(next)
                colorPrompt = null
            },
            onDismiss = { colorPrompt = null },
        )
    }
}

@Composable
private fun InspectorSectionHeader(
    title: String,
    populated: Int,
    total: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceVariant.copy(alpha = 0.28f))
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.55f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onToggle,
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (expanded) "▾" else "▸",
            fontSize = 11.sp,
            color = colors.primary,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold,
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        AeroBadge(
            text = "$populated/$total",
            color = if (populated > 0) colors.primary else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun InspectorExpandableTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    multiline: Boolean = false,
    onExpand: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            val inlineScroll = rememberScrollState()
            val needsNested = multiline && ('\n' in value || value.length > 60)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .then(if (multiline) Modifier.heightIn(max = 76.dp) else Modifier),
            ) {
                Box(
                    modifier = if (needsNested) {
                        Modifier.fillMaxWidth().padding(end = 8.dp).verticalScroll(inlineScroll)
                    } else {
                        Modifier.fillMaxWidth()
                    },
                ) {
                    AeroTextField(
                        value = value,
                        onValueChange = onValueChange,
                        placeholder = placeholder,
                        normalizeInput = if (multiline) { { it } } else { { it.substringAfterLast('\n') } },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (needsNested) {
                    EditorVerticalScrollbar(inlineScroll, Modifier.align(Alignment.CenterEnd))
                }
            }
            EditorButton(
                text = "+",
                selected = value.length > 24 || '\n' in value,
                accentColor = MaterialTheme.colorScheme.secondary,
                height = 38.dp,
                onClick = onExpand,
            )
        }
    }
}

private data class ColorPickerPrompt(
    val title: String,
    val initialValue: String,
    val onApply: (String) -> Unit,
)

@Composable
internal fun ExpandedTextPropertyDialog(
    title: String,
    initialValue: String,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(initialValue) { mutableStateOf(initialValue) }
    val lineCount = remember(draft) { if (draft.isEmpty()) 0 else draft.count { it == '\n' } + 1 }
    val colors = MaterialTheme.colorScheme
    val focusTracker = LocalAeroFocusTracker.current
    val focusToken = remember { Any() }
    var isFocused by remember { mutableStateOf(false) }
    var fieldCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }

    DisposableEffect(focusTracker, focusToken) {
        onDispose { focusTracker?.onBlurred(focusToken) }
    }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 640.dp, maxHeight = 560.dp) { _, _ ->
            Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AeroHeaderWithCloseButton(
                    title = "PROPERTY EDITOR",
                    tag = title.take(36),
                    onDismissRequest = dismiss,
                )
                AeroDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.primary,
                    )
                    AeroBadge(text = "${draft.length} chars · $lineCount L", color = colors.secondary)
                }
                val textScroll = rememberScrollState()
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(colors.surfaceVariant.copy(alpha = 0.35f))
                        .border(
                            width = if (isFocused) 1.5.dp else 1.dp,
                            color = if (isFocused) colors.primary else colors.outlineVariant,
                        )
                        .onGloballyPositioned { coords ->
                            fieldCoordinates = coords
                            if (isFocused && coords.isAttached) {
                                focusTracker?.updateBounds(focusToken, coords.boundsInRoot())
                            }
                        },
                ) {
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = false,
                        textStyle = TextStyle(
                            color = colors.onSurface,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            fontFamily = FontFamily.Monospace,
                        ),
                        cursorBrush = SolidColor(colors.primary),
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(textScroll)
                            .padding(start = 10.dp, top = 10.dp, end = 16.dp, bottom = 10.dp)
                            .onFocusChanged { state ->
                                isFocused = state.isFocused
                                if (state.isFocused) {
                                    val bounds = fieldCoordinates?.takeIf { it.isAttached }?.boundsInRoot()
                                    focusTracker?.onFocused(focusToken, bounds)
                                } else {
                                    focusTracker?.onBlurred(focusToken)
                                }
                            },
                        decorationBox = { innerTextField ->
                            Box(Modifier.fillMaxSize()) {
                                if (draft.isEmpty()) {
                                    Text(
                                        text = readI18n("mapeditor.inspector.valuePlaceholder"),
                                        color = colors.onSurfaceVariant.copy(alpha = 0.6f),
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                innerTextField()
                            }
                        },
                    )
                    EditorVerticalScrollbar(textScroll, Modifier.align(Alignment.CenterEnd))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EditorButton(
                        text = readI18n("mapeditor.common.clear"),
                        isDanger = true,
                        onClick = { draft = "" },
                        height = 30.dp,
                    )
                    Box(Modifier.weight(1f))
                    EditorButton(
                        text = readI18n("mapeditor.common.cancel"),
                        onClick = dismiss,
                        height = 30.dp,
                    )
                    EditorButton(
                        text = readI18n("mapeditor.common.apply"),
                        selected = true,
                        onClick = { onApply(draft) },
                        height = 30.dp,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TriggerIdListDialog(
    state: EditorState,
    title: String,
    initialValue: String,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(initialValue) { mutableStateOf(initialValue) }
    var search by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    val tokens = remember(draft) {
        draft.split(',').map(String::trim).filter(String::isNotEmpty)
    }
    val allTriggers = remember(state.map, state.structureRevision) {
        val out = ArrayList<Triple<String, String, String>>()
        val seen = HashSet<String>()
        state.map?.allLeafLayers()?.filterIsInstance<TmxObjectGroup>()?.forEach { grp ->
            for (o in grp.objects) {
                val triggerId = o.properties["id"]?.trim()?.takeIf(String::isNotEmpty)
                    ?: o.name.trim().takeIf(String::isNotEmpty)
                    ?: o.id.toString()
                if (seen.add(triggerId.lowercase())) {
                    val effType = ObjectTypes.effectiveType(o).ifBlank { grp.name }
                    val detail = o.name.takeIf { it.isNotBlank() && !it.equals(triggerId, true) }
                        ?: o.properties["comment"]?.take(32)
                        ?: ""
                    out += Triple(triggerId, effType, detail)
                }
            }
        }
        out.sortedBy { it.first.lowercase() }
    }
    val filteredTriggers = remember(allTriggers, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) allTriggers else allTriggers.filter {
            q in it.first.lowercase() || q in it.second.lowercase() || q in it.third.lowercase()
        }
    }
    val listState = rememberLazyListState()

    fun setTokens(next: List<String>) {
        draft = next.joinToString(", ")
    }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 620.dp, maxHeight = 580.dp) { _, _ ->
            Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AeroHeaderWithCloseButton(
                    title = "TRIGGER ID LIST",
                    tag = title.take(36),
                    onDismissRequest = dismiss,
                )
                AeroDivider()
                // Unified globally scrollable list: raw expression, selected chips, search bar, and all triggers
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                        contentPadding = PaddingValues(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        item(key = "trigger-raw-expr") {
                            AeroTextField(
                                value = draft,
                                onValueChange = { draft = it },
                                placeholder = "id1, id2, !id3",
                                normalizeInput = { it },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (tokens.isNotEmpty()) {
                            item(key = "trigger-selected-chips") {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = readI18n("mapeditor.inspector.selectedIds", tokens.size),
                                            fontSize = 11.sp,
                                            color = colors.onSurfaceVariant,
                                        )
                                        AeroBadge(text = "${tokens.size}", color = colors.primary)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(colors.surfaceVariant.copy(alpha = 0.2f))
                                            .border(1.dp, colors.outlineVariant.copy(alpha = 0.55f))
                                            .padding(6.dp),
                                    ) {
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            tokens.forEachIndexed { idx, tok ->
                                                val negated = tok.startsWith("!")
                                                Row(
                                                    modifier = Modifier
                                                        .background(if (negated) colors.error.copy(alpha = 0.16f) else colors.primary.copy(alpha = 0.14f))
                                                        .border(1.dp, if (negated) colors.error.copy(alpha = 0.7f) else colors.primary.copy(alpha = 0.7f))
                                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        text = tok,
                                                        fontSize = 11.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                        color = colors.onSurface,
                                                        modifier = Modifier.clickable(
                                                            interactionSource = remember { MutableInteractionSource() },
                                                            indication = null,
                                                        ) {
                                                            val next = tokens.toMutableList()
                                                            next[idx] = if (negated) tok.removePrefix("!") else "!$tok"
                                                            setTokens(next)
                                                        },
                                                    )
                                                    Text(
                                                        text = "×",
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = colors.error,
                                                        modifier = Modifier.clickable(
                                                            interactionSource = remember { MutableInteractionSource() },
                                                            indication = null,
                                                        ) {
                                                            val next = tokens.toMutableList()
                                                            next.removeAt(idx)
                                                            setTokens(next)
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item(key = "trigger-search-bar") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                AeroDivider()
                                AeroTextField(
                                    value = search,
                                    onValueChange = { search = it },
                                    placeholder = readI18n("mapeditor.object.searchPlaceholder"),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        items(filteredTriggers, key = { "trig-${it.first}" }) { (trigId, effType, detail) ->
                            val active = tokens.any { it.removePrefix("!").equals(trigId, ignoreCase = true) }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (active) colors.primary.copy(alpha = 0.12f) else colors.surfaceVariant.copy(alpha = 0.28f))
                                    .border(1.dp, if (active) colors.primary else colors.outlineVariant.copy(alpha = 0.55f))
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = trigId,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (detail.isNotEmpty()) {
                                        Text(
                                            text = detail,
                                            fontSize = 10.sp,
                                            color = colors.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                AeroBadge(text = effType, color = colors.secondary)
                                EditorButton(
                                    text = "+",
                                    height = 24.dp,
                                    selected = active,
                                    onClick = {
                                        if (!active) setTokens(tokens + trigId)
                                    },
                                )
                                EditorButton(
                                    text = "!",
                                    height = 24.dp,
                                    accentColor = colors.error,
                                    onClick = {
                                        val next = tokens.filterNot { it.removePrefix("!").equals(trigId, ignoreCase = true) } + "!$trigId"
                                        setTokens(next)
                                    },
                                )
                            }
                        }
                    }
                    EditorLazyVerticalScrollbar(listState, Modifier.align(Alignment.CenterEnd))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EditorButton(text = readI18n("mapeditor.common.clear"), isDanger = true, onClick = { draft = "" }, height = 30.dp)
                    Box(Modifier.weight(1f))
                    EditorButton(text = readI18n("mapeditor.common.cancel"), onClick = dismiss, height = 30.dp)
                    EditorButton(text = readI18n("mapeditor.common.apply"), selected = true, onClick = { onApply(draft.trim()) }, height = 30.dp)
                }
            }
        }
    }
}

@Composable
private fun InspectorTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    multiline: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AeroTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = placeholder,
            normalizeInput = if (multiline) { { it } } else { { it.substringAfterLast('\n') } },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun InspectorNumberField(
    label: String,
    value: Double,
    modifier: Modifier,
    onValue: (Double) -> Unit,
) {
    var draft by remember(value) { mutableStateOf(TmxSerializer.number(value)) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AeroTextField(
            value = draft,
            onValueChange = { raw ->
                draft = raw
                raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.let(onValue)
            },
            placeholder = "0",
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

internal fun teamLabel(team: String): String = when (team.lowercase()) {
    "-1" -> "-1 (${readI18n("mapeditor.team.neutral")})"
    "none" -> "none (${readI18n("mapeditor.team.none")})"
    else -> readI18n("mapeditor.team.numbered", team)
}

@Composable
internal fun UnitPickerDialog(
    state: EditorState,
    onPick: ((String) -> Unit)? = null,
    onPickEntry: ((ClientUnitEntry) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var search by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("all") }
    var customUnitName by remember { mutableStateOf("") }
    var catalog by remember { mutableStateOf<List<ClientUnitEntry>>(emptyList()) }
    val unitBitmaps = remember(state) { HashMap<String, ImageBitmap?>() }
    LaunchedEffect(Unit) { catalog = LiveClientCatalog.loadUnits() }

    val hasCustomUnits = remember(catalog) { catalog.any { it.isCustom } }
    val categories = remember(hasCustomUnits) {
        if (hasCustomUnits) LIVE_UNIT_CATEGORIES else LIVE_UNIT_CATEGORIES.filterNot { it == "custom" }
    }
    val needle = search.trim().lowercase()
    val filtered = remember(catalog, category, needle) {
        catalog.filter { unit ->
            val catOk = category == "all" || unit.category == category
            val queryOk = needle.isEmpty() ||
                unit.internalName.lowercase().contains(needle) ||
                unit.displayName.lowercase().contains(needle)
            catOk && queryOk
        }
    }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 520.dp, maxHeight = 520.dp) { _, panelHeight ->
            val compactHeight = panelHeight < 420.dp
            val filtersBlock: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AeroTextField(
                        value = search,
                        onValueChange = { search = it },
                        placeholder = readI18n("mapeditor.unit.searchPlaceholder"),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (cat in categories) {
                            EditorButton(
                                text = readI18n("mapeditor.unitCat.$cat"),
                                selected = category == cat,
                                accentColor = if (cat == "custom") colors.secondary else colors.primary,
                                height = 24.dp,
                                onClick = { category = cat },
                            )
                        }
                    }
                }
            }

            Column(
                Modifier.fillMaxSize().padding(if (compactHeight) 10.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 8.dp),
            ) {
                AeroHeaderWithCloseButton(title = "UNIT PICKER", tag = "LOADED UNITS", onDismissRequest = dismiss)
                if (!compactHeight) filtersBlock()
                val pickerListState = rememberLazyListState()
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = pickerListState,
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (compactHeight) {
                            item(key = "unit-picker-search") { filtersBlock() }
                        }
                        itemsIndexed(filtered, key = { idx, it -> "${it.isCustom}-${it.internalName}-$idx" }) { _, unit ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.surfaceVariant.copy(alpha = 0.3f))
                                    .border(1.dp, colors.outlineVariant.copy(alpha = 0.5f))
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) {
                                        onPickEntry?.invoke(unit)
                                        onPick?.invoke(unit.internalName)
                                        dismiss()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LiveUnitIcon(state, unit.internalName, state.placeTeam, unitBitmaps, 26.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(unit.displayName, style = MaterialTheme.typography.bodyMedium)
                                    val meta = buildString {
                                        append(unit.internalName)
                                        if (unit.price > 0) append(" · \$${unit.price}")
                                        unit.maxHp?.let { append(" · HP ${it.toInt()}") }
                                    }
                                    Text(
                                        text = meta,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                AeroBadge(
                                    text = if (unit.isCustom) "MOD" else unit.category.uppercase(),
                                    color = if (unit.isCustom) colors.primary else colors.secondary,
                                )
                            }
                        }
                    }
                    EditorLazyVerticalScrollbar(pickerListState, Modifier.align(Alignment.CenterEnd))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    AeroTextField(
                        value = customUnitName,
                        onValueChange = { customUnitName = it },
                        placeholder = readI18n("mapeditor.unit.customPlaceholder"),
                        modifier = Modifier.weight(1f),
                    )
                    EditorButton(
                        text = readI18n("mapeditor.unit.useCustom"),
                        height = 38.dp,
                        enabled = customUnitName.isNotBlank(),
                        onClick = {
                            val trimmed = customUnitName.trim()
                            val customEntry = ClientUnitEntry(
                                internalName = trimmed,
                                displayName = trimmed,
                                category = "custom",
                                isCustom = true,
                                isBuilding = false,
                            )
                            onPickEntry?.invoke(customEntry)
                            onPick?.invoke(trimmed)
                            dismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun SpawnUnitsDialog(
    state: EditorState,
    initialRaw: String,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var entries by remember(initialRaw) { mutableStateOf(SpawnUnits.parse(initialRaw)) }
    var pickingForAdd by remember { mutableStateOf(false) }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 540.dp, maxHeight = 460.dp) { _, _ ->
            Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AeroHeaderWithCloseButton(title = "SPAWN UNITS", tag = "UNITADD LIST", onDismissRequest = dismiss)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EditorButton(text = readI18n("mapeditor.spawnUnits.addUnit"), onClick = { pickingForAdd = true })
                    EditorButton(
                        text = readI18n("mapeditor.spawnUnits.addBlank"),
                        onClick = { entries = entries + SpawnUnitEntry("tank", 1) },
                    )
                }
                val spawnListState = rememberLazyListState()
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = spawnListState,
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(entries.indices.toList(), key = { "spawn-$it" }) { idx ->
                            val entry = entries[idx]
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                AeroTextField(
                                    value = entry.unit,
                                    onValueChange = { v -> entries = entries.toMutableList().also { it[idx] = entry.copy(unit = v) } },
                                    placeholder = "tank",
                                    modifier = Modifier.weight(0.45f),
                                )
                                AeroTextField(
                                    value = entry.count.toString(),
                                    onValueChange = { v ->
                                        v.trim().toIntOrNull()?.coerceIn(1, 999)?.let { n ->
                                            entries = entries.toMutableList().also { it[idx] = entry.copy(count = n) }
                                        }
                                    },
                                    placeholder = "1",
                                    typeInOnlyInteger = true,
                                    modifier = Modifier.weight(0.2f),
                                )
                                AeroTextField(
                                    value = entry.options,
                                    onValueChange = { v -> entries = entries.toMutableList().also { it[idx] = entry.copy(options = v) } },
                                    placeholder = "gridAlign=true",
                                    modifier = Modifier.weight(0.35f),
                                )
                                EditorButton(
                                    text = "×",
                                    isDanger = true,
                                    height = 38.dp,
                                    onClick = { entries = entries.toMutableList().also { it.removeAt(idx) } },
                                )
                            }
                        }
                    }
                    EditorLazyVerticalScrollbar(spawnListState, Modifier.align(Alignment.CenterEnd))
                }
                Text(
                    text = SpawnUnits.serialize(entries).ifBlank { "(empty)" },
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    EditorButton(text = readI18n("mapeditor.common.cancel"), onClick = dismiss, height = 32.dp)
                    EditorButton(
                        text = readI18n("mapeditor.common.apply"),
                        selected = true,
                        height = 32.dp,
                        onClick = {
                            onApply(SpawnUnits.serialize(entries))
                            dismiss()
                        },
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }

    if (pickingForAdd) {
        UnitPickerDialog(
            state = state,
            onPick = { name ->
                entries = entries + SpawnUnitEntry(name, 1)
                pickingForAdd = false
            },
            onDismiss = { pickingForAdd = false },
        )
    }
}
