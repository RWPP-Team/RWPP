/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroBadge
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AeroTabRow
import io.github.rwpp.api.ui.aero.AeroTextField
import io.github.rwpp.api.ui.aero.AnimatedDialog
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.game.ClientUnitEntry
import io.github.rwpp.mapeditor.game.LiveClientCatalog
import io.github.rwpp.mapeditor.game.SpawnUnits
import io.github.rwpp.mapeditor.game.Survival
import io.github.rwpp.mapeditor.game.SurvivalWave
import io.github.rwpp.mapeditor.game.TimelineKind
import io.github.rwpp.mapeditor.game.WaveSpawnGroup
import io.github.rwpp.mapeditor.game.WaveUnit
import io.github.rwpp.mapeditor.platform.isAndroidPlatform
import io.github.rwpp.mapeditor.tmx.TmxObject
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.tmxProperties
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private enum class WaveChartMetric { COUNT, THREAT, HP }

private val SERIES_COLORS = listOf(
    Color(0xFF39D98A),
    Color(0xFFF5A623),
    Color(0xFFFF5C8A),
    Color(0xFFA77BFF),
)

/**
 * Mindustry-inspired Survival Wave Editor with real unit icon + count chips, declarative
 * spawn-group wave generator, and an interactive multi-series line chart (Count / Threat / HP).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SurvivalTimelineDialog(
    state: EditorState,
    onDismiss: () -> Unit,
    initialTab: Int = 0,
) {
    state.structureRevision
    val map = state.map ?: return
    val info = remember(state.structureRevision, map) { Survival.mapInfo(map) }
    val events = remember(state.structureRevision, map) { Survival.collectTimeline(map) }
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(initialTab) }
    var metric by remember { mutableStateOf(WaveChartMetric.COUNT) }
    var selectedWaveIndex by remember { mutableIntStateOf(-1) }
    var expandedWaveIndex by remember { mutableIntStateOf(-1) }
    var pickingUnitForWave by remember { mutableIntStateOf(-1) }
    var pickingUnitForGroup by remember { mutableIntStateOf(-1) }

    // Mindustry-style declarative spawn groups
    var genTotalWaves by remember { mutableStateOf("15") }
    var genIntervalSec by remember { mutableStateOf("60") }
    var genWarmupSec by remember { mutableStateOf("30") }
    val spawnGroups = remember {
        mutableStateListOf(
            WaveSpawnGroup(unit = "tank", beginWave = 1, endWave = 15, spacing = 1, baseAmount = 3, scaling = 1.5f, maxAmount = 35),
            WaveSpawnGroup(unit = "helicopter", beginWave = 2, endWave = 15, spacing = 2, baseAmount = 2, scaling = 1f, maxAmount = 20),
            WaveSpawnGroup(unit = "heavyTank", beginWave = 4, endWave = 15, spacing = 2, baseAmount = 2, scaling = 1f, maxAmount = 18),
            WaveSpawnGroup(unit = "megaTank", beginWave = 8, endWave = 15, spacing = 3, baseAmount = 1, scaling = 1f, maxAmount = 10),
        )
    }

    var catalogById by remember { mutableStateOf<Map<String, ClientUnitEntry>>(emptyMap()) }
    val iconCache = remember(state) { HashMap<String, ImageBitmap?>() }
    LaunchedEffect(Unit) {
        catalogById = LiveClientCatalog.loadUnits().associateBy { it.internalName.lowercase() }
    }

    val waveListState = rememberLazyListState()
    val groupListState = rememberLazyListState()
    val spawnListState = rememberLazyListState()
    val compactWaveListState = rememberLazyListState()
    val compactGroupListState = rememberLazyListState()
    val compactSpawnListState = rememberLazyListState()

    val previewWaves = remember(selectedTab, info.waves, spawnGroups.toList(), genTotalWaves, genIntervalSec, genWarmupSec) {
        if (selectedTab == 1) {
            Survival.generateFromGroups(
                groups = spawnGroups.toList(),
                totalWaves = genTotalWaves.toIntOrNull() ?: 15,
                intervalSec = genIntervalSec.toIntOrNull() ?: 60,
                warmupSec = genWarmupSec.toIntOrNull() ?: 30,
            )
        } else {
            info.waves
        }
    }

    fun ensureMapInfo(): Pair<Int, TmxObject> {
        info.mapInfo?.let { return info.triggersIndex to it }
        var triggersIndex = map.layers.indexOfFirst { it is TmxObjectGroup && it.name.equals("triggers", true) }
        if (triggersIndex < 0) {
            state.addObjectGroup("Triggers")
            triggersIndex = map.layers.indexOfFirst { it is TmxObjectGroup && it.name.equals("triggers", true) }
        }
        val created = TmxObject(
            id = map.allocateObjectId(),
            name = "map_info",
            type = "",
            x = 20.0, y = 20.0, width = 60.0, height = 40.0,
            properties = tmxProperties("type" to "survival", "winCondition" to "none", "fog" to "map"),
        )
        state.addObject(triggersIndex, created)
        return triggersIndex to created
    }

    fun writeWaves(waves: List<SurvivalWave>) {
        val (triggersIndex, mapInfo) = ensureMapInfo()
        val text = Survival.serialize(waves)
        state.updateObject(triggersIndex, mapInfo.id, "mapeditor.history.editWaves") { obj ->
            if (text.isBlank()) obj.properties.remove("survivalWaves") else obj.properties["survivalWaves"] = text
        }
    }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 860.dp, maxHeight = 650.dp) { panelWidth, panelHeight ->
            val compactHeight = panelHeight < 600.dp || isAndroidPlatform()
            val compactWidth = panelWidth < 620.dp
            val summaryAndMetricsBar: @Composable () -> Unit = {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AeroBadge(
                        text = if (info.isSurvival) "SURVIVAL" else "NON-SURVIVAL",
                        color = if (info.isSurvival) colors.primary else colors.outline,
                    )
                    Text(
                        text = readI18n(
                            "mapeditor.survival.summary",
                            info.waves.size,
                            events.count { it.kind != TimelineKind.WAVE },
                            info.attackPoints.size,
                            info.survivalTeams.size,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                    if (!info.isSurvival) {
                        EditorButton(
                            text = readI18n("mapeditor.survival.enableSurvival"),
                            selected = true,
                            height = 24.dp,
                            onClick = {
                                val (ti, mi) = ensureMapInfo()
                                state.updateObject(ti, mi.id, "mapeditor.history.editWaves") {
                                    it.properties["type"] = "survival"
                                    if (it.properties["winCondition"].isNullOrBlank()) it.properties["winCondition"] = "none"
                                    if (it.properties["survivalWaves"].isNullOrBlank()) it.properties["survivalWaves"] = Survival.defaultWavesText()
                                }
                            },
                        )
                    }
                    EditorButton(
                        text = readI18n("mapeditor.survival.metricCount"),
                        selected = metric == WaveChartMetric.COUNT,
                        height = 24.dp,
                        onClick = { metric = WaveChartMetric.COUNT },
                    )
                    EditorButton(
                        text = readI18n("mapeditor.survival.metricThreat"),
                        selected = metric == WaveChartMetric.THREAT,
                        height = 24.dp,
                        onClick = { metric = WaveChartMetric.THREAT },
                    )
                    EditorButton(
                        text = readI18n("mapeditor.survival.metricHp"),
                        selected = metric == WaveChartMetric.HP,
                        height = 24.dp,
                        onClick = { metric = WaveChartMetric.HP },
                    )
                }
            }
            val tabsBar: @Composable () -> Unit = {
                AeroTabRow(
                    selectedTabIndex = selectedTab,
                    tabs = listOf(
                        readI18n("mapeditor.survival.wavesTab"),
                        readI18n("mapeditor.survival.groupsTab"),
                        readI18n("mapeditor.survival.spawnsTab"),
                    ),
                    onTabSelected = { selectedTab = it },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            val wavesActionBar: @Composable () -> Unit = {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    EditorButton(
                        text = readI18n("mapeditor.survival.addWave"),
                        selected = true,
                        onClick = {
                            val next = info.waves + SurvivalWave(
                                relativeSec = 60,
                                absoluteSec = (info.waves.lastOrNull()?.absoluteSec ?: 0) + 60,
                                label = "Wave ${info.waves.size + 1}",
                                options = emptyList(),
                                units = listOf(WaveUnit(4, "tank")),
                            )
                            writeWaves(next)
                            selectedWaveIndex = next.lastIndex
                            scope.launch {
                                if (compactHeight) compactWaveListState.animateScrollToItem(next.lastIndex + 4)
                                else waveListState.animateScrollToItem(next.lastIndex)
                            }
                        },
                    )
                    EditorButton(
                        text = readI18n("mapeditor.survival.addDirective"),
                        onClick = {
                            val next = info.waves + SurvivalWave(
                                relativeSec = null,
                                absoluteSec = info.waves.lastOrNull()?.absoluteSec ?: 0,
                                label = "",
                                options = listOf("unlockSpawn"),
                                units = emptyList(),
                            )
                            writeWaves(next)
                            expandedWaveIndex = next.lastIndex
                        },
                    )
                }
            }
            val groupsActionBar: @Composable () -> Unit = {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(readI18n("mapeditor.survival.totalWaves"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                        AeroTextField(genTotalWaves, { genTotalWaves = it }, "", typeInOnlyInteger = true, modifier = Modifier.width(56.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(readI18n("mapeditor.survival.intervalSec"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                        AeroTextField(genIntervalSec, { genIntervalSec = it }, "", typeInOnlyInteger = true, modifier = Modifier.width(56.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(readI18n("mapeditor.survival.warmupSec"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                        AeroTextField(genWarmupSec, { genWarmupSec = it }, "", typeInOnlyInteger = true, modifier = Modifier.width(56.dp))
                    }
                    EditorButton(
                        text = readI18n("mapeditor.survival.addGroup"),
                        height = 32.dp,
                        onClick = {
                            spawnGroups += WaveSpawnGroup(
                                unit = "tank",
                                beginWave = 1,
                                endWave = (genTotalWaves.toIntOrNull() ?: 15),
                                spacing = 1,
                                baseAmount = 2,
                                scaling = 1f,
                                maxAmount = 30,
                            )
                        },
                    )
                    EditorButton(
                        text = readI18n("mapeditor.survival.applyReplace"),
                        selected = true,
                        height = 32.dp,
                        accentColor = Color(0xFF39D98A),
                        onClick = {
                            val generated = Survival.generateFromGroups(
                                groups = spawnGroups.toList(),
                                totalWaves = genTotalWaves.toIntOrNull() ?: 15,
                                intervalSec = genIntervalSec.toIntOrNull() ?: 60,
                                warmupSec = genWarmupSec.toIntOrNull() ?: 30,
                            )
                            writeWaves(generated)
                            selectedTab = 0
                        },
                    )
                    EditorButton(
                        text = readI18n("mapeditor.survival.applyMerge"),
                        selected = true,
                        height = 32.dp,
                        accentColor = Color(0xFF56B4FF),
                        onClick = {
                            val generated = Survival.generateFromGroups(
                                groups = spawnGroups.toList(),
                                totalWaves = genTotalWaves.toIntOrNull() ?: 15,
                                intervalSec = genIntervalSec.toIntOrNull() ?: 60,
                                warmupSec = genWarmupSec.toIntOrNull() ?: 30,
                            )
                            writeWaves(Survival.mergeGeneratedWaves(info.waves, generated))
                            selectedTab = 0
                        },
                    )
                }
            }

            Column(Modifier.fillMaxSize().padding(if (compactHeight) 8.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 8.dp)) {
                AeroHeaderWithCloseButton(
                    title = "SURVIVAL WAVE EDITOR",
                    tag = "WAVES · GROUPS · CURVE",
                    onDismissRequest = dismiss,
                )

                if (compactHeight) {
                    // On short/Android screens keep only the close header pinned; scroll summary,
                    // tabs, action controls, chart and wave/group cards together with a per-tab list state.
                    val spawns = events.filter { it.kind != TimelineKind.WAVE }
                    val activeCompactListState = when (selectedTab) {
                        0 -> compactWaveListState
                        1 -> compactGroupListState
                        else -> compactSpawnListState
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(
                            state = activeCompactListState,
                            modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                            contentPadding = PaddingValues(bottom = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            item(key = "compact-summary") { summaryAndMetricsBar() }
                            item(key = "compact-tabs") {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    tabsBar()
                                    AeroDivider()
                                }
                            }
                            when (selectedTab) {
                                0 -> {
                                    item(key = "compact-waves-actions") { wavesActionBar() }
                                    item(key = "compact-chart-waves") {
                                        WaveCurveChart(
                                            state = state,
                                            waves = previewWaves,
                                            catalogById = catalogById,
                                            iconCache = iconCache,
                                            metric = metric,
                                            selectedWaveIndex = selectedWaveIndex,
                                            isGeneratorPreview = false,
                                            compactHeight = true,
                                            onSelectWave = { idx ->
                                                selectedWaveIndex = idx
                                                if (idx in info.waves.indices) {
                                                    scope.launch { compactWaveListState.animateScrollToItem(idx + 4) }
                                                }
                                            },
                                        )
                                    }
                                    itemsIndexed(info.waves, key = { idx, _ -> "wave-$idx" }) { idx, wave ->
                                        VisualWaveCard(
                                            state = state,
                                            index = idx,
                                            wave = wave,
                                            catalogById = catalogById,
                                            iconCache = iconCache,
                                            selected = selectedWaveIndex == idx,
                                            expanded = expandedWaveIndex == idx,
                                            onSelect = { selectedWaveIndex = idx },
                                            onToggleExpand = { expandedWaveIndex = if (expandedWaveIndex == idx) -1 else idx },
                                            onAddUnit = { pickingUnitForWave = idx },
                                            onClone = {
                                                val clone = wave.copy(
                                                    label = if (wave.label.isNotBlank()) "${wave.label} *" else "Wave ${info.waves.size + 1}",
                                                )
                                                val next = info.waves.toMutableList().also { it.add(idx + 1, clone) }
                                                writeWaves(next)
                                                selectedWaveIndex = idx + 1
                                            },
                                            onUpdateWave = { updated ->
                                                val next = info.waves.toMutableList().also { it[idx] = updated }
                                                writeWaves(next)
                                            },
                                            onDelete = {
                                                val next = info.waves.toMutableList().also { it.removeAt(idx) }
                                                if (expandedWaveIndex == idx) expandedWaveIndex = -1
                                                if (selectedWaveIndex == idx) selectedWaveIndex = -1
                                                writeWaves(next)
                                            },
                                        )
                                    }
                                }
                                1 -> {
                                    item(key = "compact-groups-actions") { groupsActionBar() }
                                    item(key = "compact-chart-groups") {
                                        WaveCurveChart(
                                            state = state,
                                            waves = previewWaves,
                                            catalogById = catalogById,
                                            iconCache = iconCache,
                                            metric = metric,
                                            selectedWaveIndex = selectedWaveIndex,
                                            isGeneratorPreview = true,
                                            compactHeight = true,
                                            onSelectWave = { idx -> selectedWaveIndex = idx },
                                        )
                                    }
                                    itemsIndexed(spawnGroups, key = { idx, g -> "grp-$idx-${g.unit}" }) { idx, group ->
                                        SpawnGroupRuleCard(
                                            state = state,
                                            group = group,
                                            catalogById = catalogById,
                                            iconCache = iconCache,
                                            compactWidth = compactWidth,
                                            onPickUnit = { pickingUnitForGroup = idx },
                                            onChange = { spawnGroups[idx] = it },
                                            onDelete = { spawnGroups.removeAt(idx) },
                                        )
                                    }
                                }
                                else -> {
                                    if (spawns.isEmpty()) {
                                        item(key = "compact-spawns-empty") {
                                            Text(
                                                text = readI18n("mapeditor.survival.noSpawns"),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.onSurfaceVariant,
                                                modifier = Modifier.padding(vertical = 12.dp),
                                            )
                                        }
                                    } else {
                                        itemsIndexed(spawns, key = { idx, ev -> "spawn-${ev.objectId}-$idx" }) { _, ev ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(colors.surfaceVariant.copy(alpha = 0.25f))
                                                    .border(1.dp, colors.outlineVariant)
                                                    .clickable(
                                                        interactionSource = remember { MutableInteractionSource() },
                                                        indication = null,
                                                    ) {
                                                        if (ev.layerIndex != null && ev.objectId != null) {
                                                            state.select(ev.layerIndex, ev.objectId)
                                                            if (ev.x != null && ev.y != null) state.centerOn(ev.x, ev.y)
                                                            dismiss()
                                                        }
                                                    }
                                                    .padding(8.dp),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                AeroBadge(
                                                    text = if (ev.kind == TimelineKind.LINKED) "LINKED" else Survival.formatClock(ev.atSec),
                                                    color = if (ev.kind == TimelineKind.LINKED) colors.secondary else Color(0xFFF08040),
                                                )
                                                Column(Modifier.weight(1f)) {
                                                    Text(ev.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                                    val parsed = SpawnUnits.parse(ev.unitsText)
                                                    if (parsed.isNotEmpty()) {
                                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                            for (entry in parsed.take(6)) {
                                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                                                    LiveUnitIcon(state, entry.unit, ev.team ?: "1", iconCache, 18.dp)
                                                                    Text("×${entry.count} ${entry.unit}", fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                                                }
                                                            }
                                                        }
                                                    } else {
                                                        Text(readI18n("mapeditor.survival.noUnits"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                                                    }
                                                }
                                                Text(readI18n("mapeditor.validation.jump"), fontSize = 11.sp, color = colors.primary)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        EditorLazyVerticalScrollbar(activeCompactListState, Modifier.align(Alignment.CenterEnd))
                    }
                } else {
                    summaryAndMetricsBar()
                    WaveCurveChart(
                        state = state,
                        waves = previewWaves,
                        catalogById = catalogById,
                        iconCache = iconCache,
                        metric = metric,
                        selectedWaveIndex = selectedWaveIndex,
                        isGeneratorPreview = selectedTab == 1,
                        compactHeight = false,
                        onSelectWave = { idx ->
                            selectedWaveIndex = idx
                            if (selectedTab == 0 && idx in info.waves.indices) {
                                scope.launch { waveListState.animateScrollToItem(idx) }
                            }
                        },
                    )
                    tabsBar()
                    AeroDivider()

                    when (selectedTab) {
                        0 -> {
                            wavesActionBar()
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                LazyColumn(
                                    state = waveListState,
                                    modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                                    contentPadding = PaddingValues(bottom = 24.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    itemsIndexed(info.waves, key = { idx, _ -> "wave-$idx" }) { idx, wave ->
                                        VisualWaveCard(
                                            state = state,
                                            index = idx,
                                            wave = wave,
                                            catalogById = catalogById,
                                            iconCache = iconCache,
                                            selected = selectedWaveIndex == idx,
                                            expanded = expandedWaveIndex == idx,
                                            onSelect = { selectedWaveIndex = idx },
                                            onToggleExpand = { expandedWaveIndex = if (expandedWaveIndex == idx) -1 else idx },
                                            onAddUnit = { pickingUnitForWave = idx },
                                            onClone = {
                                                val clone = wave.copy(
                                                    label = if (wave.label.isNotBlank()) "${wave.label} *" else "Wave ${info.waves.size + 1}",
                                                )
                                                val next = info.waves.toMutableList().also { it.add(idx + 1, clone) }
                                                writeWaves(next)
                                                selectedWaveIndex = idx + 1
                                            },
                                            onUpdateWave = { updated ->
                                                val next = info.waves.toMutableList().also { it[idx] = updated }
                                                writeWaves(next)
                                            },
                                            onDelete = {
                                                val next = info.waves.toMutableList().also { it.removeAt(idx) }
                                                if (expandedWaveIndex == idx) expandedWaveIndex = -1
                                                if (selectedWaveIndex == idx) selectedWaveIndex = -1
                                                writeWaves(next)
                                            },
                                        )
                                    }
                                }
                                EditorLazyVerticalScrollbar(waveListState, Modifier.align(Alignment.CenterEnd))
                            }
                        }

                        1 -> {
                            groupsActionBar()
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                LazyColumn(
                                    state = groupListState,
                                    modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                                    contentPadding = PaddingValues(bottom = 24.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    itemsIndexed(spawnGroups, key = { idx, g -> "grp-$idx-${g.unit}" }) { idx, group ->
                                        SpawnGroupRuleCard(
                                            state = state,
                                            group = group,
                                            catalogById = catalogById,
                                            iconCache = iconCache,
                                            compactWidth = compactWidth,
                                            onPickUnit = { pickingUnitForGroup = idx },
                                            onChange = { spawnGroups[idx] = it },
                                            onDelete = { spawnGroups.removeAt(idx) },
                                        )
                                    }
                                }
                                EditorLazyVerticalScrollbar(groupListState, Modifier.align(Alignment.CenterEnd))
                            }
                        }

                        else -> {
                            val spawns = events.filter { it.kind != TimelineKind.WAVE }
                            if (spawns.isEmpty()) {
                                Text(
                                    text = readI18n("mapeditor.survival.noSpawns"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp),
                                )
                            } else {
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    LazyColumn(
                                        state = spawnListState,
                                        modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        itemsIndexed(spawns, key = { idx, ev -> "spawn-${ev.objectId}-$idx" }) { _, ev ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(colors.surfaceVariant.copy(alpha = 0.25f))
                                                    .border(1.dp, colors.outlineVariant)
                                                    .clickable(
                                                        interactionSource = remember { MutableInteractionSource() },
                                                        indication = null,
                                                    ) {
                                                        if (ev.layerIndex != null && ev.objectId != null) {
                                                            state.select(ev.layerIndex, ev.objectId)
                                                            if (ev.x != null && ev.y != null) state.centerOn(ev.x, ev.y)
                                                            dismiss()
                                                        }
                                                    }
                                                    .padding(8.dp),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                AeroBadge(
                                                    text = if (ev.kind == TimelineKind.LINKED) "LINKED" else Survival.formatClock(ev.atSec),
                                                    color = if (ev.kind == TimelineKind.LINKED) colors.secondary else Color(0xFFF08040),
                                                )
                                                Column(Modifier.weight(1f)) {
                                                    Text(ev.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                                    val parsed = SpawnUnits.parse(ev.unitsText)
                                                    if (parsed.isNotEmpty()) {
                                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                            for (entry in parsed.take(6)) {
                                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                                                    LiveUnitIcon(state, entry.unit, ev.team ?: "1", iconCache, 18.dp)
                                                                    Text("×${entry.count} ${entry.unit}", fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                                                }
                                                            }
                                                        }
                                                    } else {
                                                        Text(readI18n("mapeditor.survival.noUnits"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                                                    }
                                                }
                                                Text(readI18n("mapeditor.validation.jump"), fontSize = 11.sp, color = colors.primary)
                                            }
                                        }
                                    }
                                    EditorLazyVerticalScrollbar(spawnListState, Modifier.align(Alignment.CenterEnd))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (pickingUnitForWave >= 0 && pickingUnitForWave in info.waves.indices) {
        UnitPickerDialog(
            state = state,
            onPick = { unitName ->
                val idx = pickingUnitForWave
                val wave = info.waves[idx]
                val existingIdx = wave.units.indexOfFirst { it.unit.equals(unitName, true) }
                val nextUnits = wave.units.toMutableList()
                if (existingIdx >= 0) {
                    val cur = nextUnits[existingIdx]
                    nextUnits[existingIdx] = cur.copy(count = (cur.count + 2).coerceAtMost(999))
                } else {
                    nextUnits += WaveUnit(2, unitName)
                }
                val next = info.waves.toMutableList().also {
                    it[idx] = wave.copy(units = nextUnits, errorKey = null)
                }
                writeWaves(next)
                pickingUnitForWave = -1
            },
            onDismiss = { pickingUnitForWave = -1 },
        )
    }

    if (pickingUnitForGroup >= 0 && pickingUnitForGroup in spawnGroups.indices) {
        UnitPickerDialog(
            state = state,
            onPick = { unitName ->
                val idx = pickingUnitForGroup
                spawnGroups[idx] = spawnGroups[idx].copy(unit = unitName)
                pickingUnitForGroup = -1
            },
            onDismiss = { pickingUnitForGroup = -1 },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WaveCurveChart(
    state: EditorState,
    waves: List<SurvivalWave>,
    catalogById: Map<String, ClientUnitEntry>,
    iconCache: HashMap<String, ImageBitmap?>,
    metric: WaveChartMetric,
    selectedWaveIndex: Int,
    isGeneratorPreview: Boolean,
    compactHeight: Boolean = false,
    onSelectWave: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    fun unitWeight(unitName: String): Float {
        val entry = catalogById[unitName.lowercase()]
        return when (metric) {
            WaveChartMetric.COUNT -> 1f
            WaveChartMetric.THREAT -> (entry?.price?.takeIf { it > 0 } ?: 450).toFloat()
            WaveChartMetric.HP -> entry?.maxHp?.takeIf { it > 0f } ?: 350f
        }
    }

    val totals = remember(waves, catalogById, metric) {
        waves.map { wave -> wave.units.sumOf { (it.count * unitWeight(it.unit)).toDouble() }.toFloat() }
    }
    val topUnits = remember(waves, catalogById, metric) {
        val sums = LinkedHashMap<String, Float>()
        for (w in waves) {
            for (u in w.units) {
                sums[u.unit] = (sums[u.unit] ?: 0f) + u.count * unitWeight(u.unit)
            }
        }
        sums.entries.sortedByDescending { it.value }.take(SERIES_COLORS.size).map { it.key }
    }
    val maxVal = remember(totals) { max(1f, totals.maxOrNull() ?: 1f) }
    val peakTotal = totals.maxOrNull()?.roundToInt() ?: 0
    val sumAll = totals.sum().roundToInt()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0E131A))
            .border(1.dp, colors.outlineVariant)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                AeroBadge(
                    text = if (isGeneratorPreview) "GENERATOR PREVIEW" else "WAVE CURVE",
                    color = if (isGeneratorPreview) Color(0xFF39D98A) else colors.primary,
                )
                Text(
                    text = readI18n("mapeditor.survival.chartStats", waves.size, peakTotal, sumAll),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = colors.onSurfaceVariant,
                )
            }
            if (selectedWaveIndex in waves.indices) {
                val w = waves[selectedWaveIndex]
                Text(
                    text = "#${selectedWaveIndex + 1} (${Survival.formatClock(w.absoluteSec.toDouble())}) · ${totals[selectedWaveIndex].roundToInt()}",
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = colors.primary,
                )
            }
        }

        Box(Modifier.fillMaxWidth().height(if (compactHeight) 74.dp else 120.dp)) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(waves.size) {
                        detectTapGestures { offset ->
                            if (waves.isNotEmpty()) {
                                val padL = 36f
                                val padR = 12f
                                val plotW = (size.width - padL - padR).coerceAtLeast(1f)
                                val frac = ((offset.x - padL) / plotW).coerceIn(0f, 1f)
                                val idx = if (waves.size == 1) 0 else (frac * (waves.size - 1)).roundToInt().coerceIn(0, waves.lastIndex)
                                onSelectWave(idx)
                            }
                        }
                    },
            ) {
                val padL = 36f
                val padR = 12f
                val padT = 10f
                val padB = 18f
                val plotW = (size.width - padL - padR).coerceAtLeast(1f)
                val plotH = (size.height - padT - padB).coerceAtLeast(1f)

                // Horizontal gridlines
                for (step in 0..3) {
                    val y = padT + plotH * (step / 3f)
                    drawLine(
                        color = Color(0x28FFFFFF),
                        start = Offset(padL, y),
                        end = Offset(padL + plotW, y),
                        strokeWidth = 1f,
                    )
                }

                if (waves.isEmpty()) return@Canvas

                fun xFor(index: Int): Float =
                    if (waves.size == 1) padL + plotW / 2f else padL + plotW * (index.toFloat() / (waves.size - 1).toFloat())

                fun yFor(value: Float): Float =
                    padT + plotH * (1f - (value / maxVal).coerceIn(0f, 1f))

                // Per-unit overlay curves (top 4 units)
                topUnits.forEachIndexed { seriesIdx, unitName ->
                    val lineColor = SERIES_COLORS[seriesIdx % SERIES_COLORS.size]
                    val path = Path()
                    waves.forEachIndexed { idx, wave ->
                        val v = wave.units.filter { it.unit.equals(unitName, true) }
                            .sumOf { (it.count * unitWeight(it.unit)).toDouble() }.toFloat()
                        val pt = Offset(xFor(idx), yFor(v))
                        if (idx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
                    }
                    drawPath(
                        path = path,
                        color = lineColor.copy(alpha = 0.72f),
                        style = Stroke(width = 1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }

                // Total curve + soft Aero area fill
                val linePath = Path()
                val areaPath = Path()
                totals.forEachIndexed { idx, value ->
                    val px = xFor(idx)
                    val py = yFor(value)
                    if (idx == 0) {
                        linePath.moveTo(px, py)
                        areaPath.moveTo(px, padT + plotH)
                        areaPath.lineTo(px, py)
                    } else {
                        linePath.lineTo(px, py)
                        areaPath.lineTo(px, py)
                    }
                }
                areaPath.lineTo(xFor(totals.lastIndex), padT + plotH)
                areaPath.close()

                drawPath(areaPath, color = colors.primary.copy(alpha = 0.16f))
                drawPath(
                    path = linePath,
                    color = colors.primary,
                    style = Stroke(width = 2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )

                // Points & selected wave marker
                totals.forEachIndexed { idx, value ->
                    val cx = xFor(idx)
                    val cy = yFor(value)
                    val sel = idx == selectedWaveIndex
                    if (sel) {
                        drawLine(
                            color = colors.primary.copy(alpha = 0.55f),
                            start = Offset(cx, padT),
                            end = Offset(cx, padT + plotH),
                            strokeWidth = 1.5f,
                        )
                    }
                    drawCircle(
                        color = if (sel) Color.White else colors.primary,
                        radius = if (sel) 5f else 3f,
                        center = Offset(cx, cy),
                    )
                }
            }

            // Y-axis max / mid / 0 labels
            Column(
                modifier = Modifier.align(Alignment.CenterStart).fillMaxHeight().padding(top = 4.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(formatCompactNum(maxVal), fontSize = 9.sp, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant)
                Text(formatCompactNum(maxVal / 2f), fontSize = 9.sp, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant)
                Text("0", fontSize = 9.sp, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant)
            }
        }

        // Legend with real unit icons
        if (topUnits.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.size(10.dp, 3.dp).background(colors.primary))
                    Text(readI18n("mapeditor.survival.legendTotal"), fontSize = 10.sp, color = colors.onSurface)
                }
                topUnits.forEachIndexed { idx, unitName ->
                    val c = SERIES_COLORS[idx % SERIES_COLORS.size]
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(10.dp, 3.dp).background(c))
                        LiveUnitIcon(state, unitName, "1", iconCache, 15.dp)
                        Text(
                            text = catalogById[unitName.lowercase()]?.displayName ?: unitName,
                            fontSize = 10.sp,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualWaveCard(
    state: EditorState,
    index: Int,
    wave: SurvivalWave,
    catalogById: Map<String, ClientUnitEntry>,
    iconCache: HashMap<String, ImageBitmap?>,
    selected: Boolean,
    expanded: Boolean,
    onSelect: () -> Unit,
    onToggleExpand: () -> Unit,
    onAddUnit: () -> Unit,
    onClone: () -> Unit,
    onUpdateWave: (SurvivalWave) -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                when {
                    wave.errorKey != null -> colors.error.copy(alpha = 0.14f)
                    selected -> colors.primary.copy(alpha = 0.14f)
                    else -> colors.surfaceVariant.copy(alpha = 0.24f)
                },
            )
            .border(if (selected || expanded) 1.5.dp else 1.dp, if (selected || expanded) colors.primary else colors.outlineVariant)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onSelect)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AeroBadge(text = "#${index + 1}", color = if (selected) colors.primary else colors.secondary)
            AeroBadge(text = Survival.formatClock(wave.absoluteSec.toDouble()), color = colors.primary)
            Text(
                text = if (wave.errorKey != null) wave.raw else {
                    val rel = if (wave.relativeSec == null) "!" else "+${Survival.formatRelativeTime(wave.relativeSec)}"
                    val opts = if (wave.options.isNotEmpty()) " [${wave.options.joinToString(",")}]" else ""
                    "$rel ${wave.label}$opts".trim()
                },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = if (wave.errorKey != null) colors.error else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (wave.relativeSec != null) {
                EditorButton(text = readI18n("mapeditor.spawnUnits.addUnit"), height = 24.dp, onClick = onAddUnit)
            }
            EditorButton(text = readI18n("mapeditor.survival.cloneWave"), height = 24.dp, onClick = onClone)
            EditorButton(
                text = readI18n(if (expanded) "mapeditor.common.done" else "mapeditor.common.edit"),
                selected = expanded,
                height = 24.dp,
                onClick = onToggleExpand,
            )
            EditorButton(text = "×", isDanger = true, height = 24.dp, onClick = onDelete)
        }

        // Visual Unit Icon + Count steppers right inside the wave card!
        if (wave.units.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                wave.units.forEachIndexed { uIdx, unit ->
                    val displayName = catalogById[unit.unit.lowercase()]?.displayName ?: unit.unit
                    Row(
                        modifier = Modifier
                            .background(Color(0xFF141B24))
                            .border(1.dp, colors.outlineVariant.copy(alpha = 0.8f))
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LiveUnitIcon(state, unit.unit, "1", iconCache, 24.dp)
                        Column {
                            Text(displayName, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("×${unit.count}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.primary, fontWeight = FontWeight.Bold)
                        }
                        EditorButton(
                            text = "-1",
                            height = 22.dp,
                            contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp),
                            onClick = {
                                val nextUnits = wave.units.toMutableList()
                                if (unit.count <= 1) nextUnits.removeAt(uIdx) else nextUnits[uIdx] = unit.copy(count = unit.count - 1)
                                onUpdateWave(wave.copy(units = nextUnits, errorKey = null))
                            },
                        )
                        EditorButton(
                            text = "+1",
                            height = 22.dp,
                            contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp),
                            onClick = {
                                val nextUnits = wave.units.toMutableList().also { it[uIdx] = unit.copy(count = (unit.count + 1).coerceAtMost(999)) }
                                onUpdateWave(wave.copy(units = nextUnits, errorKey = null))
                            },
                        )
                        EditorButton(
                            text = "+5",
                            height = 22.dp,
                            contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp),
                            onClick = {
                                val nextUnits = wave.units.toMutableList().also { it[uIdx] = unit.copy(count = (unit.count + 5).coerceAtMost(999)) }
                                onUpdateWave(wave.copy(units = nextUnits, errorKey = null))
                            },
                        )
                        EditorButton(
                            text = "×",
                            isDanger = true,
                            height = 22.dp,
                            contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp),
                            onClick = {
                                val nextUnits = wave.units.toMutableList().also { it.removeAt(uIdx) }
                                onUpdateWave(wave.copy(units = nextUnits, errorKey = null))
                            },
                        )
                    }
                }
            }
        }

        if (expanded) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                if (wave.relativeSec != null) {
                    var secDraft by remember(index, wave.relativeSec) { mutableStateOf(wave.relativeSec.toString()) }
                    Text("+s", fontSize = 11.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(bottom = 11.dp))
                    AeroTextField(
                        value = secDraft,
                        onValueChange = { raw ->
                            secDraft = raw
                            raw.toIntOrNull()?.coerceAtLeast(0)?.let { s ->
                                onUpdateWave(wave.copy(relativeSec = s, errorKey = null))
                            }
                        },
                        placeholder = "",
                        typeInOnlyInteger = true,
                        modifier = Modifier.width(74.dp),
                    )
                    AeroTextField(
                        value = wave.label,
                        onValueChange = { lbl -> onUpdateWave(wave.copy(label = lbl, errorKey = null)) },
                        placeholder = readI18n("mapeditor.survival.labelPlaceholder"),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (opt in Survival.WAVE_OPTIONS) {
                    val active = opt in wave.options
                    EditorButton(
                        text = opt,
                        selected = active,
                        height = 22.dp,
                        onClick = {
                            val nextOpts = if (active) wave.options - opt else wave.options + opt
                            onUpdateWave(wave.copy(options = nextOpts, errorKey = null))
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpawnGroupRuleCard(
    state: EditorState,
    group: WaveSpawnGroup,
    catalogById: Map<String, ClientUnitEntry>,
    iconCache: HashMap<String, ImageBitmap?>,
    compactWidth: Boolean,
    onPickUnit: () -> Unit,
    onChange: (WaveSpawnGroup) -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val displayName = catalogById[group.unit.lowercase()]?.displayName ?: group.unit
    val unitPickerBox: @Composable (Modifier) -> Unit = { boxMod ->
        Row(
            modifier = boxMod
                .background(Color(0xFF131A22))
                .border(1.dp, colors.primary.copy(alpha = 0.7f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onPickUnit)
                .padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiveUnitIcon(state, group.unit, "1", iconCache, 28.dp)
            Column(Modifier.weight(1f)) {
                Text(displayName, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(group.unit, fontSize = 9.sp, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    val fieldsFlow: @Composable (Modifier) -> Unit = { flowMod ->
        FlowRow(
            modifier = flowMod,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            SmallIntField(readI18n("mapeditor.survival.beginWave"), group.beginWave) { onChange(group.copy(beginWave = it.coerceIn(1, 200))) }
            SmallIntField(readI18n("mapeditor.survival.endWave"), group.endWave) { onChange(group.copy(endWave = it.coerceIn(1, 200))) }
            SmallIntField(readI18n("mapeditor.survival.spacing"), group.spacing) { onChange(group.copy(spacing = it.coerceIn(1, 50))) }
            SmallIntField(readI18n("mapeditor.survival.baseAmount"), group.baseAmount) { onChange(group.copy(baseAmount = it.coerceIn(1, 500))) }
            SmallFloatField(readI18n("mapeditor.survival.scaling"), group.scaling) { onChange(group.copy(scaling = it.coerceIn(0f, 100f))) }
            SmallIntField(readI18n("mapeditor.survival.maxAmount"), group.maxAmount) { onChange(group.copy(maxAmount = it.coerceIn(1, 999))) }
        }
    }

    if (compactWidth) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surfaceVariant.copy(alpha = 0.25f))
                .border(1.dp, colors.outlineVariant)
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                unitPickerBox(Modifier.weight(1f))
                EditorButton(text = "×", isDanger = true, height = 28.dp, onClick = onDelete)
            }
            fieldsFlow(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surfaceVariant.copy(alpha = 0.25f))
                .border(1.dp, colors.outlineVariant)
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            unitPickerBox(Modifier.width(160.dp))
            fieldsFlow(Modifier.weight(1f))
            EditorButton(text = "×", isDanger = true, height = 28.dp, onClick = onDelete)
        }
    }
}

@Composable
private fun SmallIntField(label: String, value: Int, onChange: (Int) -> Unit) {
    var draft by remember(value) { mutableStateOf(value.toString()) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AeroTextField(
            value = draft,
            onValueChange = { raw ->
                draft = raw
                raw.toIntOrNull()?.let(onChange)
            },
            placeholder = "",
            typeInOnlyInteger = true,
            modifier = Modifier.width(50.dp),
        )
    }
}

@Composable
private fun SmallFloatField(label: String, value: Float, onChange: (Float) -> Unit) {
    val formatted = if (value == value.toInt().toFloat()) value.toInt().toString() else value.toString()
    var draft by remember(formatted) { mutableStateOf(formatted) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AeroTextField(
            value = draft,
            onValueChange = { raw ->
                draft = raw
                raw.toFloatOrNull()?.let(onChange)
            },
            placeholder = "",
            modifier = Modifier.width(52.dp),
        )
    }
}

private fun formatCompactNum(v: Float): String = when {
    v >= 1_000_000f -> "${(v / 100_000f).roundToInt() / 10f}M"
    v >= 10_000f -> "${(v / 1_000f).roundToInt()}k"
    v >= 1_000f -> "${(v / 100f).roundToInt() / 10f}k"
    else -> v.roundToInt().toString()
}
