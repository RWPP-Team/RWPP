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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.game.sandbox.SandboxEditorState
import io.github.rwpp.api.game.sandbox.SandboxEditors
import io.github.rwpp.api.game.sandbox.SandboxUnitField
import io.github.rwpp.api.game.sandbox.SandboxUnitResourceEdit
import io.github.rwpp.api.game.sandbox.SandboxUnitSnapshot
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroBadge
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AeroTabRow
import io.github.rwpp.api.ui.aero.AeroTextField
import io.github.rwpp.api.ui.aero.AnimatedDialog
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.editor.Tool
import io.github.rwpp.mapeditor.editor.UnitPreset
import io.github.rwpp.mapeditor.game.ClientUnitEntry
import io.github.rwpp.mapeditor.game.LiveClientCatalog
import kotlinx.coroutines.launch

/**
 * Integrated Sandbox Data Editor & Unit/Mod Inspector inside the Map Editor.
 * Bridges directly to [SandboxEditors.current] and [LiveClientCatalog].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SandboxDataDialog(
    state: EditorState,
    onLaunchSandboxTest: () -> Unit,
    onPullSandboxMap: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var tab by remember { mutableIntStateOf(0) }
    var catalog by remember { mutableStateOf<List<ClientUnitEntry>>(emptyList()) }
    var sandboxState by remember { mutableStateOf<SandboxEditorState?>(null) }
    var unitSnapshot by remember { mutableStateOf<SandboxUnitSnapshot?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    fun refreshSandbox() {
        scope.launch {
            val editor = SandboxEditors.current
            if (editor != null) {
                sandboxState = runCatching { editor.getState() }.getOrNull()
                unitSnapshot = if (sandboxState?.localSandboxAllowed == true) {
                    runCatching { editor.inspectSelectedUnits() }.getOrNull()
                } else null
            }
        }
    }

    LaunchedEffect(Unit) {
        catalog = LiveClientCatalog.loadUnits()
        refreshSandbox()
    }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 740.dp, maxHeight = 580.dp) { panelWidth, panelHeight ->
            val stacked = panelWidth < 560.dp
            val compactHeight = panelHeight < 480.dp
            Column(Modifier.fillMaxSize().padding(if (compactHeight) 8.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 8.dp)) {
                AeroHeaderWithCloseButton(
                    title = "SANDBOX DATA EDITOR",
                    tag = "LIVE CLIENT BRIDGE",
                    onDismissRequest = dismiss,
                )
                val tabsAndNotice: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AeroTabRow(
                            selectedTabIndex = tab,
                            tabs = listOf(
                                readI18n("mapeditor.sandbox.tabCatalog"),
                                readI18n("mapeditor.sandbox.tabLive"),
                            ),
                            onTabSelected = {
                                tab = it
                                if (it == 1) refreshSandbox()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        AeroDivider()
                        if (!notice.isNullOrBlank()) {
                            Text(notice!!, style = MaterialTheme.typography.bodySmall, color = colors.primary)
                        }
                    }
                }
                if (!compactHeight) tabsAndNotice()

                if (tab == 0) {
                    UnitDataBrowserTab(
                        state = state,
                        catalog = catalog,
                        stacked = stacked,
                        compactHeight = compactHeight,
                        headerContent = if (compactHeight) tabsAndNotice else null,
                        onSelectToPlace = { entry ->
                            state.unitPreset = if (entry.isCustom) {
                                UnitPreset("", customUnit = entry.internalName)
                            } else {
                                UnitPreset(entry.internalName)
                            }
                            state.tool = Tool.UNIT
                            state.setStatus("mapeditor.status.unitSelected", entry.displayName, state.placeTeam)
                            dismiss()
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                } else {
                    val liveScroll = rememberScrollState()
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        Column(Modifier.fillMaxSize().padding(end = 10.dp).verticalScroll(liveScroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (compactHeight) tabsAndNotice()
                            LiveSandboxEditorTab(
                                state = state,
                                sandboxState = sandboxState,
                                snapshot = unitSnapshot,
                                onRefresh = ::refreshSandbox,
                                onLaunchSandboxTest = {
                                    dismiss()
                                    onLaunchSandboxTest()
                                },
                                onPullSandboxMap = {
                                    dismiss()
                                    onPullSandboxMap()
                                },
                                onNotice = { notice = it },
                                scrollable = false,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        EditorVerticalScrollbar(liveScroll, Modifier.align(Alignment.CenterEnd))
                    }
                }
            }
        }
    }
}

@Composable
private fun UnitDataBrowserTab(
    state: EditorState,
    catalog: List<ClientUnitEntry>,
    stacked: Boolean,
    compactHeight: Boolean,
    headerContent: (@Composable () -> Unit)? = null,
    onSelectToPlace: (ClientUnitEntry) -> Unit,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    var search by remember { mutableStateOf("") }
    var onlyMod by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<ClientUnitEntry?>(null) }
    val atlasCache = remember(state) { HashMap<String, ImageBitmap?>() }

    val needle = search.trim().lowercase()
    val filtered = remember(catalog, needle, onlyMod) {
        catalog.filter { entry ->
            (!onlyMod || entry.isCustom) &&
                (needle.isEmpty() || entry.internalName.lowercase().contains(needle) || entry.displayName.lowercase().contains(needle))
        }
    }

    val searchRow: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            AeroTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = readI18n("mapeditor.unit.searchPlaceholder"),
                modifier = Modifier.weight(1f),
            )
            EditorButton(
                text = readI18n("mapeditor.sandbox.onlyMod", catalog.count { it.isCustom }),
                selected = onlyMod,
                accentColor = colors.secondary,
                onClick = { onlyMod = !onlyMod },
            )
        }
    }

    val detailCardContent: @Composable (ClientUnitEntry) -> Unit = { entry ->
        Column(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                LiveUnitIcon(state, entry.internalName, state.placeTeam, atlasCache, 36.dp)
                Column(Modifier.weight(1f)) {
                    Text(entry.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(entry.internalName, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.primary)
                }
            }
            AeroDivider()
            val stats = buildList {
                add(readI18n("mapeditor.sandbox.statPrice") to "${entry.price}")
                add(readI18n("mapeditor.sandbox.statTech") to "T${entry.techLevel}")
                entry.maxHp?.let { add("HP" to "${it.toInt()}") }
                entry.maxShield?.let { add("Shield" to "${it.toInt()}") }
                entry.armour?.let { add("Armour" to "$it") }
                entry.maxAttackRange?.let { add("Range" to "${it.toInt()}") }
                entry.moveSpeed?.let { add("Speed" to "$it") }
                entry.sightRange?.let { add("Sight" to "$it") }
                if (entry.attachmentSlots > 0) add("Attachments" to "${entry.attachmentSlots}")
            }
            for ((k, v) in stats) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(k, fontSize = 11.sp, color = colors.onSurfaceVariant)
                    Text(v, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.onSurface)
                }
            }
            if (entry.description.isNotBlank()) {
                AeroDivider()
                Text(entry.description, fontSize = 11.sp, color = colors.onSurfaceVariant)
            }
            AeroDivider()
            EditorButton(
                text = readI18n("mapeditor.sandbox.selectToPlace"),
                selected = true,
                height = 30.dp,
                onClick = { onSelectToPlace(entry) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (compactHeight) {
        val compactState = rememberLazyListState()
        val entry = selected ?: filtered.firstOrNull()
        Box(modifier) {
            LazyColumn(
                state = compactState,
                modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (headerContent != null) {
                    item(key = "sandbox-hdr") { headerContent() }
                }
                item(key = "sandbox-search") { searchRow() }
                if (entry != null) {
                    item(key = "sandbox-detail") {
                        AeroPanel(Modifier.fillMaxWidth(), borderColor = colors.outlineVariant) {
                            detailCardContent(entry)
                        }
                    }
                }
                itemsIndexed(filtered, key = { idx, it -> "${it.isCustom}-${it.internalName}-$idx" }) { _, itemEntry ->
                    val active = selected?.internalName == itemEntry.internalName
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (active) colors.primary.copy(alpha = 0.2f) else colors.surfaceVariant.copy(alpha = 0.28f))
                            .border(if (active) 1.5.dp else 1.dp, if (active) colors.primary else colors.outlineVariant.copy(alpha = 0.55f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { selected = itemEntry }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LiveUnitIcon(state, itemEntry.internalName, state.placeTeam, atlasCache, 26.dp)
                        Column(Modifier.weight(1f)) {
                            Text(itemEntry.displayName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(itemEntry.internalName, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (itemEntry.isCustom) {
                            AeroBadge(text = "MOD", color = colors.secondary)
                        }
                    }
                }
            }
            EditorLazyVerticalScrollbar(compactState, Modifier.align(Alignment.CenterEnd))
        }
        return
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        searchRow()

        val listPane: @Composable (Modifier) -> Unit = { paneMod ->
            val catalogListState = rememberLazyListState()
            Box(paneMod) {
                LazyColumn(
                    state = catalogListState,
                    modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(filtered, key = { idx, it -> "${it.isCustom}-${it.internalName}-$idx" }) { _, entry ->
                        val active = selected?.internalName == entry.internalName
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (active) colors.primary.copy(alpha = 0.2f) else colors.surfaceVariant.copy(alpha = 0.28f))
                                .border(if (active) 1.5.dp else 1.dp, if (active) colors.primary else colors.outlineVariant.copy(alpha = 0.55f))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { selected = entry }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LiveUnitIcon(state, entry.internalName, state.placeTeam, atlasCache, 26.dp)
                            Column(Modifier.weight(1f)) {
                                Text(entry.displayName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(entry.internalName, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (entry.isCustom) {
                                AeroBadge(text = "MOD", color = colors.secondary)
                            }
                        }
                    }
                }
                EditorLazyVerticalScrollbar(catalogListState, Modifier.align(Alignment.CenterEnd))
            }
        }

        val detailPane: @Composable (Modifier) -> Unit = { paneMod ->
            AeroPanel(paneMod, borderColor = colors.outlineVariant) {
                val entry = selected ?: filtered.firstOrNull()
                if (entry == null) {
                    Text(
                        text = readI18n("mapeditor.sandbox.noUnits"),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                } else {
                    val detailScroll = rememberScrollState()
                    Box(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().padding(end = 10.dp).verticalScroll(detailScroll)) {
                            detailCardContent(entry)
                        }
                        EditorVerticalScrollbar(detailScroll, Modifier.align(Alignment.CenterEnd).padding(vertical = 6.dp))
                    }
                }
            }
        }

        if (stacked) {
            Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listPane(Modifier.weight(1f).fillMaxWidth())
                detailPane(Modifier.weight(1f).fillMaxWidth())
            }
        } else {
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listPane(Modifier.weight(1f).fillMaxHeight())
                detailPane(Modifier.weight(0.9f).fillMaxHeight())
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiveSandboxEditorTab(
    state: EditorState,
    sandboxState: SandboxEditorState?,
    snapshot: SandboxUnitSnapshot?,
    onRefresh: () -> Unit,
    onLaunchSandboxTest: () -> Unit,
    onPullSandboxMap: () -> Unit,
    onNotice: (String) -> Unit,
    scrollable: Boolean = true,
    modifier: Modifier,
) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val editor = SandboxEditors.current
    val liveAllowed = editor != null && sandboxState?.localSandboxAllowed == true
    val defaultSave = remember(state.fileName) {
        val base = state.fileName.substringBeforeLast('.').replace(Regex("""[\\/:*?"<>|.]"""), "_").trim().ifBlank { "map" }
        "${base}_sandbox".take(80)
    }
    var rwSaveName by remember(defaultSave) { mutableStateOf(defaultSave) }
    var savingRwSave by remember { mutableStateOf(false) }

    Column(
        modifier = if (scrollable) modifier.verticalScroll(rememberScrollState()) else modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!liveAllowed) {
            Text(
                text = readI18n("mapeditor.sandbox.notActiveHint"),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EditorButton(
                    text = readI18n("mapeditor.action.sandboxTest"),
                    selected = true,
                    height = 34.dp,
                    onClick = onLaunchSandboxTest,
                )
                EditorButton(
                    text = readI18n("mapeditor.sandbox.refresh"),
                    height = 34.dp,
                    onClick = onRefresh,
                )
            }
            return
        }

        // Simulation toggles
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            EditorButton(
                text = readI18n("mapeditor.sandbox.pullMap"),
                selected = true,
                accentColor = colors.primary,
                onClick = onPullSandboxMap,
            )
            EditorButton(
                text = readI18n("mapeditor.sandbox.triggerDebug"),
                selected = sandboxState.triggerDebugEnabled,
                onClick = {
                    scope.launch {
                        editor.setTriggerDebugEnabled(!sandboxState.triggerDebugEnabled)
                        onRefresh()
                    }
                },
            )
            EditorButton(
                text = readI18n("mapeditor.sandbox.fog"),
                selected = sandboxState.fogOfWarEnabled,
                onClick = {
                    scope.launch {
                        editor.setFogOfWarEnabled(!sandboxState.fogOfWarEnabled)
                        onRefresh()
                    }
                },
            )
            EditorButton(
                text = readI18n("mapeditor.sandbox.freezeAi"),
                selected = sandboxState.allAiFrozen,
                onClick = {
                    scope.launch {
                        editor.setAllAiFrozen(!sandboxState.allAiFrozen)
                        onRefresh()
                    }
                },
            )
            EditorButton(
                text = readI18n("mapeditor.sandbox.forceBuild"),
                selected = sandboxState.forceBuildEnabled,
                onClick = {
                    editor.forceBuildEnabled = !sandboxState.forceBuildEnabled
                    onRefresh()
                },
            )
            EditorButton(
                text = readI18n("mapeditor.sandbox.reloadMods"),
                accentColor = colors.secondary,
                onClick = {
                    scope.launch {
                        val res = editor.reloadMods(activeUnitsOnly = false)
                        onNotice(readI18n(if (res.reloaded) "mapeditor.sandbox.reloadedOk" else "mapeditor.sandbox.reloadedNone"))
                        onRefresh()
                    }
                },
            )
            EditorButton(text = readI18n("mapeditor.sandbox.refresh"), onClick = onRefresh)
        }

        // .rwsave export section (required whenever runtime unit stats/resources/attachments are edited)
        val warnColor = Color(0xFFF0B840)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (sandboxState.hasUnitDataEdits) warnColor.copy(alpha = 0.14f) else colors.surfaceVariant.copy(alpha = 0.25f))
                .border(
                    width = if (sandboxState.hasUnitDataEdits) 1.5.dp else 1.dp,
                    color = if (sandboxState.hasUnitDataEdits) warnColor else colors.outlineVariant.copy(alpha = 0.6f),
                )
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = readI18n(
                    if (sandboxState.hasUnitDataEdits) "mapeditor.sandbox.rwsaveRequiredDesc" else "mapeditor.sandbox.rwsaveHint",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (sandboxState.hasUnitDataEdits) warnColor else colors.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                AeroTextField(
                    value = rwSaveName,
                    onValueChange = { rwSaveName = it },
                    placeholder = readI18n("mapeditor.sandbox.rwsaveName"),
                    enabled = !savingRwSave,
                    modifier = Modifier.weight(1f),
                )
                EditorButton(
                    text = readI18n("mapeditor.sandbox.saveRwSave"),
                    selected = sandboxState.hasUnitDataEdits,
                    accentColor = warnColor,
                    enabled = !savingRwSave && rwSaveName.isNotBlank(),
                    height = 36.dp,
                    onClick = {
                        savingRwSave = true
                        scope.launch {
                            editor.saveGameAsRwSave(rwSaveName)
                                .onSuccess { path -> onNotice(readI18n("mapeditor.sandbox.rwsaveSaved", path)) }
                                .onFailure { err -> onNotice(err.message ?: readI18n("mapeditor.sandbox.rwsaveFailed")) }
                            savingRwSave = false
                        }
                    },
                )
            }
        }

        AeroDivider()

        // Selected live unit data editor
        val target = snapshot?.editTargets?.firstOrNull()
        if (snapshot == null || target == null) {
            Text(
                text = readI18n("mapeditor.sandbox.selectLiveUnitsHint"),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        } else {
            Text(
                text = readI18n("mapeditor.sandbox.editingUnits", target.unitIds.size),
                style = MaterialTheme.typography.titleSmall,
                color = colors.primary,
            )
            val fieldDrafts = remember(snapshot.selectionIds, target.key) {
                mutableStateMapOf<SandboxUnitField, String>().apply {
                    target.dataValues.forEach { put(it.field, formatSandboxFloat(it.value)) }
                }
            }
            val resourceDrafts = remember(snapshot.selectionIds, target.key) {
                mutableStateMapOf<String, String>().apply {
                    target.resources.forEach { put(it.internalName, it.initialValue.toString()) }
                }
            }

            val fieldsScroll = rememberScrollState()
            Box(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
            Column(Modifier.fillMaxWidth().padding(end = 10.dp).verticalScroll(fieldsScroll), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (fv in target.dataValues) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = readI18n(fv.field.labelKey),
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.weight(0.55f),
                        )
                        AeroTextField(
                            value = fieldDrafts[fv.field].orEmpty(),
                            onValueChange = { fieldDrafts[fv.field] = it },
                            placeholder = "",
                            modifier = Modifier.weight(0.45f),
                        )
                    }
                }
                for (res in target.resources) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${res.label} (${res.internalName})",
                            fontSize = 11.sp,
                            color = colors.secondary,
                            modifier = Modifier.weight(0.55f),
                        )
                        AeroTextField(
                            value = resourceDrafts[res.internalName].orEmpty(),
                            onValueChange = { resourceDrafts[res.internalName] = it },
                            placeholder = "0",
                            modifier = Modifier.weight(0.45f),
                        )
                    }
                }
            }
            EditorVerticalScrollbar(fieldsScroll, Modifier.align(Alignment.CenterEnd))
            }

            EditorButton(
                text = readI18n("mapeditor.sandbox.applyUnitData"),
                selected = true,
                height = 32.dp,
                onClick = {
                    scope.launch {
                        val edits = LinkedHashMap<SandboxUnitField, Float>()
                        for (fv in target.dataValues) {
                            val parsed = fieldDrafts[fv.field]?.trim()?.toFloatOrNull() ?: continue
                            if (fv.field.accepts(parsed)) edits[fv.field] = parsed
                        }
                        val resEdits = target.resources.mapNotNull { r ->
                            resourceDrafts[r.internalName]?.trim()?.toDoubleOrNull()?.let { SandboxUnitResourceEdit(r.internalName, it) }
                        }
                        val ok = editor.editUnitData(target.unitIds, edits, resEdits)
                        onNotice(readI18n(if (ok) "mapeditor.sandbox.appliedOk" else "mapeditor.sandbox.appliedFail"))
                        onRefresh()
                    }
                },
            )
        }
    }
}

private fun formatSandboxFloat(value: Float): String =
    if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString()
