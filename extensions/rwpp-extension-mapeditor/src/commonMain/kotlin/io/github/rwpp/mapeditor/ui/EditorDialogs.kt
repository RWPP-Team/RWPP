/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (NewMapDialog, MapSettingsDialog, ValidationPanel, SurvivalTimeline), Apache License 2.0.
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.corrodinggames.rts.gameFramework.network.GameSetupMapType
import io.github.rwpp.api.game.map.normalizeGameMapPath
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroBadge
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroDropdownMenu
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AeroTabRow
import io.github.rwpp.api.ui.aero.AeroTextField
import io.github.rwpp.api.ui.aero.AeroToggleTile
import io.github.rwpp.api.ui.aero.AnimatedDialog
import io.github.rwpp.mapeditor.game.LiveClientCatalog
import io.github.rwpp.mapeditor.platform.isAndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.game.BuiltinTilesets
import io.github.rwpp.mapeditor.game.MapFactory
import io.github.rwpp.mapeditor.game.NewMapOptions
import io.github.rwpp.mapeditor.game.Severity
import io.github.rwpp.mapeditor.game.Survival
import io.github.rwpp.mapeditor.game.SurvivalWave
import io.github.rwpp.mapeditor.game.TimelineKind
import io.github.rwpp.mapeditor.game.WaveUnit
import io.github.rwpp.mapeditor.tmx.TmxObject
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.tmxProperties
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewMapDialog(
    state: EditorState,
    onCreate: (NewMapOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    val builtins = state.services.builtins
    val terrainChoices = remember(builtins.tsxPaths) {
        builtins.tsxPaths.filter { BuiltinTilesets.groupOf(it) == "terrain" }.ifEmpty { listOf("terrain/Long Grass.tsx") }
    }
    var widthText by remember { mutableStateOf("80") }
    var heightText by remember { mutableStateOf("80") }
    val mapTypes = listOf("skirmish", "mission", "survival", "challenge")
    var mapTypeIndex by remember { mutableIntStateOf(0) }
    var terrainIndex by remember {
        mutableIntStateOf(terrainChoices.indexOfFirst { it.contains("Long Grass", true) }.coerceAtLeast(0))
    }

    val width = widthText.toIntOrNull()
    val height = heightText.toIntOrNull()
    val valid = width != null && height != null && width in 1..MapFactory.MAX_DIMENSION && height in 1..MapFactory.MAX_DIMENSION

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 460.dp) { _, _ ->
            val scroll = rememberScrollState()
            Box(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 22.dp).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AeroHeaderWithCloseButton(title = "NEW MAP", tag = "CREATE TMX", onDismissRequest = dismiss)
                AeroDivider()

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (preset in listOf(40, 80, 120, 200)) {
                        EditorButton(text = "${preset}×${preset}", onClick = {
                            widthText = preset.toString()
                            heightText = preset.toString()
                        })
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(readI18n("mapeditor.dialog.width"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AeroTextField(
                            value = widthText,
                            onValueChange = { widthText = it },
                            placeholder = "80",
                            typeInOnlyInteger = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(readI18n("mapeditor.dialog.height"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AeroTextField(
                            value = heightText,
                            onValueChange = { heightText = it },
                            placeholder = "80",
                            typeInOnlyInteger = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                AeroDropdownMenu(
                    label = readI18n("mapeditor.dialog.mapType"),
                    items = mapTypes.map { readI18n("mapeditor.mapType.$it") },
                    selectedIndex = mapTypeIndex,
                    onItemSelected = { mapTypeIndex = it },
                    modifier = Modifier.fillMaxWidth(),
                )

                AeroDropdownMenu(
                    label = readI18n("mapeditor.dialog.groundTerrain"),
                    items = terrainChoices.map { builtins.displayName(it) },
                    selectedIndex = terrainIndex,
                    onItemSelected = { terrainIndex = it },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (!valid) {
                    Text(
                        text = readI18n("mapeditor.dialog.sizeRange", MapFactory.MAX_DIMENSION),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    EditorButton(text = readI18n("mapeditor.common.cancel"), onClick = dismiss, height = 32.dp)
                    EditorButton(
                        text = readI18n("mapeditor.dialog.create"),
                        enabled = valid,
                        selected = true,
                        height = 32.dp,
                        onClick = {
                            onCreate(
                                NewMapOptions(
                                    width = width!!,
                                    height = height!!,
                                    groundTsx = terrainChoices[terrainIndex],
                                    mapType = mapTypes[mapTypeIndex],
                                ),
                            )
                            dismiss()
                        },
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            EditorVerticalScrollbar(scroll, Modifier.align(Alignment.CenterEnd).padding(vertical = 8.dp, horizontal = 4.dp))
            }
        }
    }
}

@Composable
fun MapSettingsDialog(
    state: EditorState,
    onDismiss: () -> Unit,
) {
    state.structureRevision
    val map = state.map ?: return
    var widthText by remember(map) { mutableStateOf(map.width.toString()) }
    var heightText by remember(map) { mutableStateOf(map.height.toString()) }
    var newKey by remember { mutableStateOf("") }
    var newValue by remember { mutableStateOf("") }
    var expandedPropKey by remember { mutableStateOf<String?>(null) }
    var colorPropKey by remember { mutableStateOf<String?>(null) }

    val width = widthText.toIntOrNull()
    val height = heightText.toIntOrNull()
    val validSize = width != null && height != null && width in 1..MapFactory.MAX_DIMENSION && height in 1..MapFactory.MAX_DIMENSION

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 500.dp, maxHeight = 520.dp) { _, panelHeight ->
            val compactHeight = panelHeight < 460.dp
            val settingsListState = rememberLazyListState()
            Column(Modifier.fillMaxSize().padding(if (compactHeight) 10.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 8.dp)) {
                AeroHeaderWithCloseButton(title = "MAP SETTINGS", tag = "DIMENSIONS & PROPS", onDismissRequest = dismiss)
                AeroDivider()

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = settingsListState,
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "settings-resize") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(readI18n("mapeditor.dialog.width"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        AeroTextField(widthText, { widthText = it }, "80", Modifier.fillMaxWidth(), typeInOnlyInteger = true)
                                    }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(readI18n("mapeditor.dialog.height"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        AeroTextField(heightText, { heightText = it }, "80", Modifier.fillMaxWidth(), typeInOnlyInteger = true)
                                    }
                                    EditorButton(
                                        text = readI18n("mapeditor.settings.resize"),
                                        enabled = validSize && (width != map.width || height != map.height),
                                        selected = true,
                                        height = 36.dp,
                                        onClick = { state.resizeMap(width!!, height!!) },
                                    )
                                }

                                Text(
                                    text = readI18n("mapeditor.settings.tileSizeInfo", map.tileWidth, map.tileHeight, map.pixelWidth, map.pixelHeight),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )

                                AeroDivider()
                                Text(readI18n("mapeditor.settings.mapProps"), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }

                        items(map.properties.keys.toList(), key = { "prop-$it" }) { key ->
                            val v = map.properties[key].orEmpty()
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = key,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(0.38f),
                                )
                                if (key.contains("color", ignoreCase = true)) {
                                    ColorSwatchButton(
                                        value = v,
                                        size = 34.dp,
                                        onClick = { colorPropKey = key },
                                    )
                                }
                                AeroTextField(
                                    value = v,
                                    onValueChange = { state.setMapProperty(key, it) },
                                    placeholder = "",
                                    modifier = Modifier.weight(0.62f),
                                )
                                EditorButton(
                                    text = "+",
                                    selected = v.length > 20 || '\n' in v,
                                    accentColor = MaterialTheme.colorScheme.secondary,
                                    height = 34.dp,
                                    onClick = { expandedPropKey = key },
                                )
                                EditorButton(text = "×", isDanger = true, height = 34.dp, onClick = { state.setMapProperty(key, null) })
                            }
                        }

                        item(key = "settings-add-prop") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                                AeroTextField(newKey, { newKey = it }, readI18n("mapeditor.inspector.keyPlaceholder"), Modifier.weight(0.4f))
                                AeroTextField(newValue, { newValue = it }, readI18n("mapeditor.inspector.valuePlaceholder"), Modifier.weight(0.6f))
                                EditorButton(
                                    text = "+",
                                    height = 38.dp,
                                    enabled = newKey.isNotBlank(),
                                    onClick = {
                                        state.setMapProperty(newKey.trim(), newValue)
                                        newKey = ""
                                        newValue = ""
                                    },
                                )
                            }
                        }
                    }
                    EditorLazyVerticalScrollbar(settingsListState, Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }

    expandedPropKey?.let { key ->
        ExpandedTextPropertyDialog(
            title = key,
            initialValue = map.properties[key].orEmpty(),
            onApply = { next ->
                state.setMapProperty(key, next)
                expandedPropKey = null
            },
            onDismiss = { expandedPropKey = null },
        )
    }

    colorPropKey?.let { key ->
        ColorPickerDialog(
            title = key,
            initialValue = map.properties[key].orEmpty(),
            onApply = { next ->
                state.setMapProperty(key, next)
                colorPropKey = null
            },
            onDismiss = { colorPropKey = null },
        )
    }
}

@Composable
fun ValidationDialog(
    state: EditorState,
    onDismiss: () -> Unit,
) {
    val issues = state.issues
    val colors = MaterialTheme.colorScheme

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 580.dp, maxHeight = 500.dp) { _, _ ->
            Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AeroHeaderWithCloseButton(title = "VALIDATION", tag = "MAP CHECK", onDismissRequest = dismiss)
                AeroDivider()
                if (issues.isEmpty()) {
                    Text(
                        text = readI18n("mapeditor.validation.ok"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.primary,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    val issuesListState = rememberLazyListState()
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(state = issuesListState, modifier = Modifier.fillMaxSize().padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(issues, key = { it.id }) { issue ->
                            val badgeColor = when (issue.severity) {
                                Severity.ERROR -> colors.error
                                Severity.WARN -> Color(0xFFF0B840)
                                Severity.INFO -> colors.secondary
                            }
                            val clickable = issue.layerIndex != null || issue.objectId != null || issue.tileX != null
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(badgeColor.copy(alpha = 0.1f))
                                    .border(1.dp, badgeColor.copy(alpha = 0.6f))
                                    .clickable(
                                        enabled = clickable,
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) {
                                        state.focusIssue(issue)
                                        dismiss()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AeroBadge(text = issue.severity.name, color = badgeColor)
                                Column(Modifier.weight(1f)) {
                                    Text(formatIssueMessage(issue), style = MaterialTheme.typography.bodySmall, color = colors.onSurface)
                                    val loc = buildList {
                                        if (issue.tileX != null && issue.tileY != null) add("(${issue.tileX}, ${issue.tileY})")
                                        if (issue.objectId != null) add("#${issue.objectId}")
                                    }.joinToString(" · ")
                                    if (loc.isNotEmpty()) {
                                        Text(loc, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant)
                                    }
                                }
                                if (clickable) {
                                    Text(readI18n("mapeditor.validation.jump"), fontSize = 11.sp, color = colors.primary)
                                }
                            }
                        }
                    }
                    EditorLazyVerticalScrollbar(issuesListState, Modifier.align(Alignment.CenterEnd))
                    }
                }
            }
        }
    }
}

/** One game map entry resolvable on both desktop filesystems and Android APK/SD storage. */
data class GameMapBrowserEntry(
    val key: String,
    val fileName: String,
    val displayName: String,
    val subtitle: String,
    val isOfficial: Boolean,
    val backingFile: File? = null,
    val readBytes: () -> ByteArray,
)

private fun loadGameMapCatalog(state: EditorState): Pair<List<GameMapBrowserEntry>, List<GameMapBrowserEntry>> {
    val customByKey = LinkedHashMap<String, GameMapBrowserEntry>()
    val officialByKey = LinkedHashMap<String, GameMapBrowserEntry>()

    fun addCustomFile(file: File, rootLabel: String? = null) {
        if (!file.isFile || !file.name.endsWith(".tmx", ignoreCase = true)) return
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath).replace('\\', '/').lowercase()
        val dedupeKey = "file:${file.name.lowercase()}"
        if (canonical in customByKey || dedupeKey in customByKey) return
        val entry = GameMapBrowserEntry(
            key = "custom-file:$canonical",
            fileName = file.name,
            displayName = file.name,
            subtitle = rootLabel ?: file.parentFile?.name.orEmpty(),
            isOfficial = false,
            backingFile = file,
            readBytes = { file.readBytes() },
        )
        customByKey[canonical] = entry
        customByKey[dedupeKey] = entry
    }

    // 1. Desktop / configured custom map directory first (preserves direct backingFile for EDIT on JVM).
    val customDir = state.services.customMapDirectory
    if (customDir.isDirectory) {
        customDir.walkTopDown().maxDepth(3)
            .filter { it.isFile && it.name.endsWith(".tmx", ignoreCase = true) }
            .forEach { addCustomFile(it) }
    }

    // 2. Live Game catalog (works identically on Android APK assets, SD custom maps, mod maps, and Desktop).
    val game = LiveClientCatalog.resolveGame()
    if (game != null) {
        runCatching {
            val playtestDir = File(game.playtestMapDirectory())
            if (playtestDir.isDirectory) {
                playtestDir.walkTopDown().maxDepth(2)
                    .filter { it.isFile && it.name.endsWith(".tmx", ignoreCase = true) }
                    .forEach { addCustomFile(it, playtestDir.name) }
            }
        }
        runCatching {
            for (gmap in game.getAllMapsByMapType(GameSetupMapType.customMap)) {
                val normPath = normalizeGameMapPath(gmap.enginePath)
                if (!normPath.endsWith(".tmx", ignoreCase = true)) continue
                val fileName = normPath.substringAfterLast('/').ifBlank { "${gmap.mapName}.tmx" }
                val fileDedupe = "file:${fileName.lowercase()}"
                val pathKey = "custom-game:${normPath.lowercase()}"
                if (fileDedupe in customByKey || pathKey in customByKey) continue
                val parentLabel = normPath.substringBeforeLast('/', "").substringAfterLast('/').ifBlank { "custom" }
                val pretty = gmap.displayName().ifBlank { fileName }
                val entry = GameMapBrowserEntry(
                    key = pathKey,
                    fileName = fileName,
                    displayName = if (pretty.equals(fileName.removeSuffix(".tmx"), ignoreCase = true)) fileName else "$pretty ($fileName)",
                    subtitle = parentLabel,
                    isOfficial = false,
                    backingFile = null,
                    readBytes = { gmap.openInputStream().use { it.readBytes() } },
                )
                customByKey[pathKey] = entry
                customByKey[fileDedupe] = entry
            }
        }
        runCatching {
            for (gmap in game.getAllMapsByMapType(GameSetupMapType.skirmishMap)) {
                val normPath = normalizeGameMapPath(gmap.enginePath)
                if (!normPath.endsWith(".tmx", ignoreCase = true)) continue
                val relKey = normPath.substringAfter("maps/", normPath).lowercase()
                if (relKey in officialByKey) continue
                val fileName = normPath.substringAfterLast('/').ifBlank { "${gmap.mapName}.tmx" }
                val folder = normPath.substringBeforeLast('/', "skirmish").substringAfterLast('/')
                val pretty = gmap.displayName().ifBlank { fileName }
                officialByKey[relKey] = GameMapBrowserEntry(
                    key = "official-skirmish:$relKey",
                    fileName = fileName,
                    displayName = if (pretty.equals(fileName.removeSuffix(".tmx"), ignoreCase = true)) fileName else "$pretty ($fileName)",
                    subtitle = folder,
                    isOfficial = true,
                    backingFile = null,
                    readBytes = { gmap.openInputStream().use { it.readBytes() } },
                )
            }
        }
        runCatching {
            for (mission in game.getAllMissions()) {
                val normPath = normalizeGameMapPath(mission.enginePath)
                if (!normPath.endsWith(".tmx", ignoreCase = true)) continue
                val relKey = normPath.substringAfter("maps/", normPath).lowercase()
                if (relKey in officialByKey) continue
                val fileName = normPath.substringAfterLast('/').ifBlank { "${mission.mapName}.tmx" }
                val pretty = mission.displayName().ifBlank { fileName }
                officialByKey[relKey] = GameMapBrowserEntry(
                    key = "official-mission:$relKey",
                    fileName = fileName,
                    displayName = if (pretty.equals(fileName.removeSuffix(".tmx"), ignoreCase = true)) fileName else "$pretty ($fileName)",
                    subtitle = mission.type.pathName(),
                    isOfficial = true,
                    backingFile = null,
                    readBytes = { mission.openInputStream().use { it.readBytes() } },
                )
            }
        }
    }

    // 3. Android common external map directories fallback (in case custom maps live on SD outside Game catalog).
    if (isAndroidPlatform()) {
        for (path in listOf(
            "/sdcard/rustedWarfare/maps",
            "/sdcard/rusted_warfare_maps",
            "/sdcard/rustedWarfare/mods/maps",
        )) {
            val dir = File(path)
            if (dir.isDirectory) {
                runCatching {
                    dir.walkTopDown().maxDepth(3)
                        .filter { it.isFile && it.name.endsWith(".tmx", ignoreCase = true) }
                        .forEach { addCustomFile(it) }
                }
            }
        }
    }

    // 4. Desktop install `assets/maps` fallback & supplement.
    val officialDir = File(state.services.gameRoot, "assets/maps")
    if (officialDir.isDirectory) {
        officialDir.walkTopDown().maxDepth(3)
            .filter { it.isFile && it.name.endsWith(".tmx", ignoreCase = true) }
            .forEach { file ->
                val rel = file.relativeTo(officialDir).invariantSeparatorsPath
                val relKey = rel.lowercase()
                if (relKey in officialByKey) return@forEach
                officialByKey[relKey] = GameMapBrowserEntry(
                    key = "official-file:$relKey",
                    fileName = file.name,
                    displayName = file.name,
                    subtitle = file.parentFile?.name.orEmpty(),
                    isOfficial = true,
                    backingFile = file,
                    readBytes = { file.readBytes() },
                )
            }
    }

    val customList = customByKey.values.distinctBy { it.key }
        .sortedBy { it.displayName.lowercase() }
    val officialList = officialByKey.values.distinctBy { it.key }
        .sortedWith(compareBy({ it.subtitle.lowercase() }, { it.displayName.lowercase() }))
    return customList to officialList
}

/** Quick browser for opening custom maps or official game maps (cross-platform JVM + Android). */
@Composable
fun GameMapBrowserDialog(
    state: EditorState,
    onOpenEntry: (GameMapBrowserEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var customMaps by remember { mutableStateOf<List<GameMapBrowserEntry>>(emptyList()) }
    var officialMaps by remember { mutableStateOf<List<GameMapBrowserEntry>>(emptyList()) }

    LaunchedEffect(state.services.gameRoot) {
        loading = true
        val (custom, official) = withContext(Dispatchers.IO) { loadGameMapCatalog(state) }
        customMaps = custom
        officialMaps = official
        // If custom tab is empty on initial open but official maps exist, stay on user's tab unless untouched.
        loading = false
    }

    val currentList = if (tab == 0) customMaps else officialMaps
    val needle = search.trim().lowercase()
    val filtered = currentList.filter { entry ->
        needle.isEmpty() ||
            entry.displayName.lowercase().contains(needle) ||
            entry.fileName.lowercase().contains(needle) ||
            entry.subtitle.lowercase().contains(needle)
    }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 580.dp, maxHeight = 520.dp) { _, panelHeight ->
            val compactHeight = panelHeight < 460.dp
            val filterHeader: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AeroTabRow(
                        selectedTabIndex = tab,
                        tabs = listOf(
                            "${readI18n("mapeditor.browser.custom")} (${customMaps.size})",
                            "${readI18n("mapeditor.browser.official")} (${officialMaps.size})",
                        ),
                        onTabSelected = { tab = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    AeroTextField(
                        value = search,
                        onValueChange = { search = it },
                        placeholder = readI18n("mapeditor.browser.searchPlaceholder"),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    AeroDivider()
                }
            }
            Column(Modifier.fillMaxSize().padding(if (compactHeight) 10.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 8.dp)) {
                AeroHeaderWithCloseButton(title = "GAME MAPS", tag = "OPEN TMX", onDismissRequest = dismiss)
                if (!compactHeight) filterHeader()
                val mapListState = rememberLazyListState()
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = mapListState,
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                        contentPadding = PaddingValues(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (compactHeight) {
                            item(key = "browser-filters") { filterHeader() }
                        }
                        if (loading) {
                            item(key = "browser-loading") {
                                Text(
                                    text = "...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp),
                                )
                            }
                        } else if (filtered.isEmpty()) {
                            item(key = "browser-empty") {
                                Text(
                                    text = readI18n("mapeditor.browser.empty"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp),
                                )
                            }
                        } else {
                            items(filtered, key = { it.key }) { entry ->
                                val openAsCopy = entry.isOfficial || entry.backingFile == null || isAndroidPlatform()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) {
                                            onOpenEntry(entry)
                                            dismiss()
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = entry.displayName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = entry.subtitle,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    AeroBadge(
                                        text = if (openAsCopy) "COPY" else "EDIT",
                                        color = if (openAsCopy) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                    EditorLazyVerticalScrollbar(mapListState, Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }
}

@Composable
fun ImportTilesetDialog(
    fileName: String,
    defaultTileWidth: Int,
    defaultTileHeight: Int,
    onConfirm: (name: String, tileWidth: Int, tileHeight: Int, spacing: Int, margin: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(fileName) { mutableStateOf(fileName.substringBeforeLast('.').ifBlank { "custom" }) }
    var tw by remember { mutableStateOf(defaultTileWidth.toString()) }
    var th by remember { mutableStateOf(defaultTileHeight.toString()) }
    var spacing by remember { mutableStateOf("0") }
    var margin by remember { mutableStateOf("0") }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 440.dp) { _, _ ->
            Column(Modifier.fillMaxWidth().padding(14.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AeroHeaderWithCloseButton(title = "IMPORT TILESET", tag = "CUSTOM PNG / TSX", onDismissRequest = dismiss)
                Text(fileName, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(readI18n("mapeditor.tileset.customName"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    AeroTextField(name, { name = it }, "custom", Modifier.fillMaxWidth())
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(readI18n("mapeditor.tileset.tileW"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AeroTextField(tw, { tw = it }, "20", Modifier.fillMaxWidth(), typeInOnlyInteger = true)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(readI18n("mapeditor.tileset.tileH"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AeroTextField(th, { th = it }, "20", Modifier.fillMaxWidth(), typeInOnlyInteger = true)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(readI18n("mapeditor.tileset.spacing"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AeroTextField(spacing, { spacing = it }, "0", Modifier.fillMaxWidth(), typeInOnlyInteger = true)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(readI18n("mapeditor.tileset.margin"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AeroTextField(margin, { margin = it }, "0", Modifier.fillMaxWidth(), typeInOnlyInteger = true)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    EditorButton(text = readI18n("mapeditor.common.cancel"), onClick = dismiss, height = 32.dp)
                    EditorButton(
                        text = readI18n("mapeditor.common.confirm"),
                        selected = true,
                        height = 32.dp,
                        onClick = {
                            onConfirm(
                                name.trim().ifBlank { fileName.substringBeforeLast('.').ifBlank { "custom" } },
                                tw.toIntOrNull()?.coerceIn(1, 512) ?: 20,
                                th.toIntOrNull()?.coerceIn(1, 512) ?: 20,
                                spacing.toIntOrNull()?.coerceIn(0, 64) ?: 0,
                                margin.toIntOrNull()?.coerceIn(0, 64) ?: 0,
                            )
                            dismiss()
                        },
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    isDanger: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AnimatedDialog(onDismissRequest = onDismiss, isDanger = isDanger) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 420.dp, borderColor = if (isDanger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) { _, _ ->
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AeroHeaderWithCloseButton(title = title, tag = "CONFIRM", onDismissRequest = dismiss)
                Box(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    EditorButton(text = readI18n("mapeditor.common.cancel"), onClick = dismiss, height = 32.dp)
                    EditorButton(
                        text = confirmText,
                        isDanger = isDanger,
                        selected = true,
                        height = 32.dp,
                        onClick = {
                            onConfirm()
                            dismiss()
                        },
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun ErrorAlertDialog(
    message: String,
    onDismiss: () -> Unit,
) {
    AnimatedDialog(onDismissRequest = onDismiss, isDanger = true) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 460.dp, borderColor = MaterialTheme.colorScheme.error) { _, _ ->
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AeroHeaderWithCloseButton(title = "ERROR", tag = "TMX EDITOR", color = MaterialTheme.colorScheme.error, onDismissRequest = dismiss)
                Box(Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    EditorButton(text = readI18n("mapeditor.common.confirm"), selected = true, height = 32.dp, onClick = dismiss)
                }
            }
        }
    }
}
