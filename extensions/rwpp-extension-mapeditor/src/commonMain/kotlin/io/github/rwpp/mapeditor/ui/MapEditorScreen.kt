/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/App.vue), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.ui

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
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.mapeditor.platform.exportMapPreview
import io.github.rwpp.api.ui.aero.AeroBadge
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AnimatedDialog
import io.github.rwpp.api.ui.core.LocalWindowManager
import io.github.rwpp.api.ui.core.WindowManager
import io.github.rwpp.api.ui.platform.BackHandler
import io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle
import io.github.rwpp.mapeditor.editor.EditorServices
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.editor.Tool
import io.github.rwpp.mapeditor.editor.UnitPreset
import io.github.rwpp.mapeditor.game.AutoTileEngine
import io.github.rwpp.mapeditor.game.NewMapOptions
import io.github.rwpp.mapeditor.game.ObjectTypes
import io.github.rwpp.mapeditor.game.Severity
import io.github.rwpp.mapeditor.game.ShapeKind
import io.github.rwpp.mapeditor.game.SymmetryMode
import io.github.rwpp.mapeditor.platform.chooseFileToOpen
import io.github.rwpp.mapeditor.platform.chooseFileToSave
import io.github.rwpp.mapeditor.platform.exportViaPlatformDocument
import io.github.rwpp.mapeditor.platform.isAndroidPlatform
import io.github.rwpp.mapeditor.platform.releaseImportedFile
import io.github.rwpp.mapeditor.tmx.TmxSerializer
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class PendingImport(val name: String, val bytes: ByteArray)

private enum class TouchDrawer { TILESETS, LAYERS, OBJECTS, INSPECTOR }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MapEditorScreen(
    services: EditorServices,
    onClose: () -> Unit,
    forceTouchLayout: Boolean? = null,
    onRegionsMeasured: ((toolbar: Rect, canvas: Rect, statusBar: Rect) -> Unit)? = null,
) {
    val state = remember(services) { services.getOrCreateState() }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val windowManager = LocalWindowManager.current

    var toolbarBounds by remember { mutableStateOf(Rect.Zero) }
    var canvasBounds by remember { mutableStateOf(Rect.Zero) }
    var statusBounds by remember { mutableStateOf(Rect.Zero) }
    fun publishBounds() { onRegionsMeasured?.invoke(toolbarBounds, canvasBounds, statusBounds) }

    var showNewDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showValidationDialog by remember { mutableStateOf(false) }
    var showSurvivalDialog by remember { mutableStateOf(false) }
    var showSandboxDataDialog by remember { mutableStateOf(false) }
    var showSpecialToolsDialog by remember { mutableStateOf(false) }
    var showMacroDialog by remember { mutableStateOf(false) }
    var showGameMapsDialog by remember { mutableStateOf(false) }
    var showTouchMenuDialog by remember { mutableStateOf(false) }
    var showUnitPickerDialog by remember { mutableStateOf(false) }
    var activeTouchDrawer by remember { mutableStateOf<TouchDrawer?>(null) }

    var pendingImport by remember { mutableStateOf<PendingImport?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var confirmAction by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var draftPrompt by remember { mutableStateOf<EditorState.DraftInfo?>(null) }
    var showLeftSidebar by remember { mutableStateOf(true) }
    var showRightSidebar by remember { mutableStateOf(true) }

    val pendingSync by services.playtest.pendingSync.collectAsState()

    fun reportError(failure: Throwable) {
        val (key, args) = EditorState.describeError(failure)
        errorMessage = readI18n(key, *args.toTypedArray())
    }

    fun guardDirty(action: () -> Unit) {
        if (!state.dirty) action() else confirmAction = readI18n("mapeditor.confirm.discardMessage") to action
    }

    fun runAsync(block: suspend () -> Unit) {
        if (state.loading) return
        scope.launch {
            state.loading = true
            try {
                block()
            } catch (failure: Throwable) {
                reportError(failure)
            } finally {
                state.loading = false
            }
        }
    }

    // Boot only when no map is loaded yet (returning from a live playtest keeps the map intact!).
    LaunchedEffect(state) {
        if (state.map == null) {
            val existingDraft = state.draftInfo()
            runAsync {
                val doc = state.prepareNewMap(NewMapOptions(width = 60, height = 60))
                state.loadDocument(doc)
            }
            if (existingDraft != null) draftPrompt = existingDraft
        }
    }

    // Apply sandbox edits synced back from a live playtest.
    LaunchedEffect(pendingSync) {
        if (pendingSync != null) {
            val synced = services.playtest.consumePendingSync() ?: return@LaunchedEffect
            runAsync {
                val doc = state.prepareOpenBytes(synced.bytes, synced.name, synced.file?.parentFile, synced.file)
                state.loadDocument(doc)
                state.markDraftRestored()
                state.setStatus("mapeditor.status.syncedFromSandbox", synced.name)
            }
        }
    }

    // Periodic draft auto-save every 30 seconds while dirty.
    LaunchedEffect(state) {
        while (true) {
            delay(30_000L)
            if (state.dirty && !state.loading) state.saveDraft()
        }
    }

    fun saveAsInternal() {
        if (state.map == null) return
        runAsync {
            val suggested = state.fileName.let { if (it.endsWith(".tmx", true)) it else "$it.tmx" }
            if (isAndroidPlatform()) {
                val bytes = withContext(Dispatchers.IO) { state.serialize(optimizeEmbedded = true).toByteArray(Charsets.UTF_8) }
                val exported = exportViaPlatformDocument(suggested, bytes).getOrThrow()
                if (exported) {
                    state.setStatus("mapeditor.status.saved", suggested)
                    state.deleteDraft()
                }
                return@runAsync
            }
            val defaultDir = state.file?.parentFile ?: services.customMapDirectory.apply { mkdirs() }
            val chosen = chooseFileToSave(readI18n("mapeditor.dialog.saveTitle"), defaultDir, suggested) ?: return@runAsync
            val target = if (chosen.name.endsWith(".tmx", true)) chosen else File(chosen.parentFile, "${chosen.name}.tmx")
            state.saveTo(target)
        }
    }

    val actions = remember(state, services) {
        object : EditorActions {
            override fun newMap() = guardDirty { showNewDialog = true }

            override fun open() {
                guardDirty {
                    runAsync {
                        val defaultDir = state.file?.parentFile ?: services.customMapDirectory.takeIf(File::isDirectory) ?: services.gameRoot
                        val chosen = chooseFileToOpen(readI18n("mapeditor.dialog.openTitle"), defaultDir, listOf("tmx", "xml"))
                            ?: return@runAsync
                        try {
                            val doc = if (isAndroidPlatform()) {
                                val bytes = withContext(Dispatchers.IO) { chosen.readBytes() }
                                state.prepareOpenBytes(bytes, chosen.name, chosen.parentFile, file = null)
                            } else {
                                state.prepareOpen(chosen)
                            }
                            state.loadDocument(doc)
                            state.deleteDraft()
                            state.setStatus("mapeditor.status.opened", chosen.name)
                        } finally {
                            if (isAndroidPlatform()) releaseImportedFile(chosen)
                        }
                    }
                }
            }

            override fun openGameMap() = guardDirty { showGameMapsDialog = true }

            override fun save() {
                if (state.map == null) return
                val currentFile = state.file
                if (currentFile == null || isAndroidPlatform()) saveAsInternal() else runAsync { state.saveTo(currentFile) }
            }

            override fun saveAs() = saveAsInternal()
            override fun exportPreview() {
                if (state.map == null) return
                runAsync {
                    val suggested = "${File(state.fileName).nameWithoutExtension}_map.png"
                    val target = if (isAndroidPlatform()) null else {
                        val chosen = chooseFileToSave(
                            readI18n("mapeditor.dialog.exportPreviewTitle"),
                            state.file?.parentFile ?: services.customMapDirectory.apply { mkdirs() },
                            suggested,
                        ) ?: return@runAsync
                        if (chosen.name.endsWith(".png", true)) chosen else File(chosen.parentFile, "${chosen.name}.png")
                    }
                    val renderer = TileRenderer(state)
                    try {
                        if (exportMapPreview(suggested, target, renderer::renderPreview)) {
                            state.setStatus("mapeditor.status.previewExported", target?.absolutePath ?: suggested)
                        }
                    } finally {
                        renderer.dispose()
                    }
                }
            }
            override fun openSettings() { if (state.map != null) showSettingsDialog = true }
            override fun openValidation() { if (state.map != null) showValidationDialog = true }
            override fun toggleSurvival() { if (state.map != null) showSurvivalDialog = !showSurvivalDialog }
            override fun openSandboxData() { if (state.map != null) showSandboxDataDialog = true }
            override fun openSpecialTools() { if (state.map != null) showSpecialToolsDialog = true }
            override fun openMacroEditor() { if (state.map != null) showMacroDialog = true }

            override fun launchPlaytest(sandbox: Boolean) {
                if (state.map == null) return
                runAsync {
                    services.playtest.launch(state, sandbox).getOrThrow()
                    state.setStatus(if (sandbox) "mapeditor.status.launchedSandbox" else "mapeditor.status.launchedPlaytest")
                }
            }

            override fun importTileset() {
                if (state.map == null) return
                runAsync {
                    val chosen = chooseFileToOpen(
                        readI18n("mapeditor.tileset.importTitle"),
                        state.file?.parentFile ?: services.gameRoot,
                        listOf("png", "tsx"),
                    ) ?: return@runAsync
                    try {
                        val bytes = withContext(Dispatchers.IO) { chosen.readBytes() }
                        if (chosen.name.endsWith(".tsx", ignoreCase = true)) {
                            state.importCustomTsxTileset(chosen, bytes)
                        } else {
                            pendingImport = PendingImport(chosen.name, bytes)
                        }
                    } finally {
                        if (isAndroidPlatform()) releaseImportedFile(chosen)
                    }
                }
            }

            override fun attachTilesetImage(tilesetIndex: Int) {
                if (state.map == null) return
                runAsync {
                    val chosen = chooseFileToOpen(readI18n("mapeditor.tileset.attachTitle"), state.file?.parentFile ?: services.gameRoot, listOf("png"))
                        ?: return@runAsync
                    try {
                        val bytes = withContext(Dispatchers.IO) { chosen.readBytes() }
                        state.attachImage(tilesetIndex, bytes)
                    } finally {
                        if (isAndroidPlatform()) releaseImportedFile(chosen)
                    }
                }
            }

            override fun exportTilesetTsx(tilesetIndex: Int) {
                val tileset = state.map?.tilesets?.getOrNull(tilesetIndex) ?: return
                runAsync {
                    val baseName = tileset.name.ifBlank { "tileset" }.replace(Regex("[^A-Za-z0-9_.-]+"), "_")
                    val suggested = "$baseName.tsx"
                    if (isAndroidPlatform()) {
                        val tsxText = withContext(Dispatchers.IO) {
                            TmxSerializer.serializeTsx(tileset, includeEmbeddedPng = !tileset.builtin)
                        }
                        val exported = exportViaPlatformDocument(suggested, tsxText.toByteArray(Charsets.UTF_8)).getOrThrow()
                        if (exported) state.setStatus("mapeditor.status.tilesetExported", suggested)
                    } else {
                        val target = chooseFileToSave(
                            readI18n("mapeditor.tileset.exportTsxTitle"),
                            state.file?.parentFile ?: services.tilesetLibrary.libraryDirectory,
                            suggested,
                        ) ?: return@runAsync
                        withContext(Dispatchers.IO) {
                            state.exportTilesetTsx(tilesetIndex, target, includeEmbeddedPng = !tileset.builtin)
                        }
                    }
                }
            }

            override fun exportTilesetPng(tilesetIndex: Int) {
                val tileset = state.map?.tilesets?.getOrNull(tilesetIndex) ?: return
                runAsync {
                    val pngBytes = withContext(Dispatchers.IO) { state.extractTilesetPngBytes(tilesetIndex) }
                    if (pngBytes == null) {
                        state.setStatus("mapeditor.status.imageInvalid", error = true)
                        return@runAsync
                    }
                    val baseName = tileset.name.ifBlank { "tileset" }.replace(Regex("[^A-Za-z0-9_.-]+"), "_")
                    val suggested = "$baseName.png"
                    if (isAndroidPlatform()) {
                        val exported = exportViaPlatformDocument(suggested, pngBytes).getOrThrow()
                        if (exported) state.setStatus("mapeditor.status.tilesetExported", suggested)
                    } else {
                        val target = chooseFileToSave(
                            readI18n("mapeditor.tileset.exportPngTitle"),
                            state.file?.parentFile ?: services.tilesetLibrary.libraryDirectory,
                            suggested,
                        ) ?: return@runAsync
                        withContext(Dispatchers.IO) {
                            target.parentFile?.mkdirs()
                            target.writeBytes(pngBytes)
                        }
                        state.setStatus("mapeditor.status.tilesetExported", target.name)
                    }
                }
            }

            override fun attachImageLayerImage(layerIndex: Int) {
                if (state.map == null) return
                runAsync {
                    val chosen = chooseFileToOpen(
                        readI18n("mapeditor.layer.pickImageTitle"),
                        state.file?.parentFile ?: services.gameRoot,
                        listOf("png", "jpg", "jpeg", "bmp", "webp"),
                    ) ?: return@runAsync
                    try {
                        val bytes = withContext(Dispatchers.IO) { chosen.readBytes() }
                        val mapDir = state.file?.absoluteFile?.parentFile
                        val sourcePath = mapDir?.let { dir ->
                            runCatching { chosen.absoluteFile.relativeTo(dir).invariantSeparatorsPath }.getOrNull()
                        }?.takeIf { !it.startsWith("../..") } ?: chosen.name
                        state.attachImageLayerImage(layerIndex, sourcePath, bytes, embed = isAndroidPlatform())
                    } finally {
                        if (isAndroidPlatform()) releaseImportedFile(chosen)
                    }
                }
            }

            override fun requestClose() {
                guardDirty {
                    state.deleteDraft()
                    services.activeState = null
                    onClose()
                }
            }
        }
    }

    val anyDialogOpen = showNewDialog || showSettingsDialog || showValidationDialog || showSurvivalDialog ||
        showSandboxDataDialog || showSpecialToolsDialog || showMacroDialog || showGameMapsDialog ||
        showTouchMenuDialog || showUnitPickerDialog ||
        pendingImport != null || errorMessage != null || confirmAction != null || draftPrompt != null

    BackHandler(enabled = !anyDialogOpen) {
        if (activeTouchDrawer != null) activeTouchDrawer = null else actions.requestClose()
    }

    val errorCount = state.issues.count { it.severity == Severity.ERROR }
    val warnCount = state.issues.count { it.severity == Severity.WARN }

    CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
        BoxWithConstraints(Modifier.fillMaxSize().background(colors.background.copy(alpha = 1f))) {
            // Use the single-canvas + slide-over drawer workspace on phones, Small windows, and
            // compact desktop windows (e.g. 800×600) where a 3-column layout would crush panels.
            val isTouchLayout = forceTouchLayout ?: (
                isAndroidPlatform() ||
                    windowManager == WindowManager.Small ||
                    maxWidth < 980.dp ||
                    maxHeight < 620.dp
                )
            if (isTouchLayout) {
                TouchEditorWorkspace(
                    state = state,
                    actions = actions,
                    errorCount = errorCount,
                    warnCount = warnCount,
                    activeDrawer = activeTouchDrawer,
                    onDrawerChange = { activeTouchDrawer = it },
                    onOpenMenu = { showTouchMenuDialog = true },
                    onOpenUnitPicker = { showUnitPickerDialog = true },
                    onToolbarMeasured = { toolbarBounds = it; publishBounds() },
                    onCanvasMeasured = { canvasBounds = it; publishBounds() },
                    onBottomMeasured = { statusBounds = it; publishBounds() },
                )
            } else {
                DesktopEditorWorkspace(
                    state = state,
                    actions = actions,
                    errorCount = errorCount,
                    warnCount = warnCount,
                    showSurvivalDialog = showSurvivalDialog,
                    showSandboxDataDialog = showSandboxDataDialog,
                    showLeftSidebar = showLeftSidebar,
                    showRightSidebar = showRightSidebar,
                    onToggleLeft = { showLeftSidebar = !showLeftSidebar },
                    onToggleRight = { showRightSidebar = !showRightSidebar },
                    onOpenUnitPicker = { showUnitPickerDialog = true },
                    onToolbarMeasured = { toolbarBounds = it; publishBounds() },
                    onCanvasMeasured = { canvasBounds = it; publishBounds() },
                    onStatusMeasured = { statusBounds = it; publishBounds() },
                )
            }
        }
    }

    if (showTouchMenuDialog) {
        TouchActionsMenuDialog(
            state = state,
            actions = actions,
            errorCount = errorCount,
            warnCount = warnCount,
            onDismiss = { showTouchMenuDialog = false },
        )
    }

    if (showUnitPickerDialog) {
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
                showUnitPickerDialog = false
            },
            onDismiss = { showUnitPickerDialog = false },
        )
    }

    if (showNewDialog) {
        NewMapDialog(
            state = state,
            onCreate = { opts ->
                showNewDialog = false
                runAsync {
                    val doc = state.prepareNewMap(opts)
                    state.loadDocument(doc)
                    state.deleteDraft()
                    state.setStatus("mapeditor.status.created", opts.width, opts.height)
                }
            },
            onDismiss = { showNewDialog = false },
        )
    }

    if (showSettingsDialog) {
        MapSettingsDialog(state = state, onDismiss = { showSettingsDialog = false })
    }

    if (showValidationDialog) {
        ValidationDialog(state = state, onDismiss = { showValidationDialog = false })
    }

    if (showSurvivalDialog) {
        SurvivalTimelineDialog(state = state, onDismiss = { showSurvivalDialog = false })
    }

    if (showSpecialToolsDialog) {
        SpecialToolsDialog(state = state, onDismiss = { showSpecialToolsDialog = false })
    }

    if (showMacroDialog) {
        MacroBrushDialog(state = state, onDismiss = { showMacroDialog = false })
    }

    if (showSandboxDataDialog) {
        SandboxDataDialog(
            state = state,
            onLaunchSandboxTest = { actions.launchPlaytest(sandbox = true) },
            onPullSandboxMap = {
                runAsync {
                    val base = state.serialize(optimizeEmbedded = false).toByteArray(Charsets.UTF_8)
                    val synced = services.playtest.pullSandboxMap(base).getOrThrow()
                    val doc = state.prepareOpenBytes(synced, state.fileName, state.file?.parentFile, state.file)
                    state.loadDocument(doc)
                    state.markDraftRestored()
                    state.setStatus("mapeditor.status.syncedFromSandbox", state.fileName)
                }
            },
            onDismiss = { showSandboxDataDialog = false },
        )
    }

    if (showGameMapsDialog) {
        GameMapBrowserDialog(
            state = state,
            onOpenEntry = { entry ->
                showGameMapsDialog = false
                runAsync {
                    val backing = entry.backingFile
                    val doc = if (!entry.isOfficial && !isAndroidPlatform() && backing != null && backing.isFile) {
                        state.prepareOpen(backing)
                    } else {
                        val bytes = withContext(Dispatchers.IO) { entry.readBytes() }
                        state.prepareOpenBytes(bytes, entry.fileName, backing?.parentFile, file = null)
                    }
                    state.loadDocument(doc)
                    state.deleteDraft()
                    state.setStatus("mapeditor.status.opened", entry.fileName)
                }
            },
            onDismiss = { showGameMapsDialog = false },
        )
    }

    pendingImport?.let { imp ->
        ImportTilesetDialog(
            fileName = imp.name,
            defaultTileWidth = state.map?.tileWidth ?: 20,
            defaultTileHeight = state.map?.tileHeight ?: 20,
            onConfirm = { name, tw, th, spacing, margin ->
                state.importCustomTileset(name, imp.bytes, tw, th, spacing, margin)
                pendingImport = null
            },
            onDismiss = { pendingImport = null },
        )
    }

    confirmAction?.let { (message, action) ->
        ConfirmDialog(
            title = "UNSAVED CHANGES",
            message = message,
            confirmText = readI18n("mapeditor.confirm.discard"),
            isDanger = true,
            onConfirm = {
                confirmAction = null
                action()
            },
            onDismiss = { confirmAction = null },
        )
    }

    draftPrompt?.let { draft ->
        ConfirmDialog(
            title = "DRAFT RECOVERY",
            message = readI18n("mapeditor.draft.prompt", draft.name),
            confirmText = readI18n("mapeditor.draft.restore"),
            onConfirm = {
                draftPrompt = null
                runAsync {
                    val doc = state.prepareDraft() ?: return@runAsync
                    state.loadDocument(doc)
                    state.markDraftRestored()
                    state.setStatus("mapeditor.draft.restored", draft.name)
                }
            },
            onDismiss = {
                draftPrompt = null
                state.deleteDraft()
            },
        )
    }

    errorMessage?.let { msg ->
        ErrorAlertDialog(message = msg, onDismiss = { errorMessage = null })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesktopEditorWorkspace(
    state: EditorState,
    actions: EditorActions,
    errorCount: Int,
    warnCount: Int,
    showSurvivalDialog: Boolean,
    showSandboxDataDialog: Boolean,
    showLeftSidebar: Boolean,
    showRightSidebar: Boolean,
    onToggleLeft: () -> Unit,
    onToggleRight: () -> Unit,
    onOpenUnitPicker: () -> Unit,
    onToolbarMeasured: (Rect) -> Unit,
    onCanvasMeasured: (Rect) -> Unit,
    onStatusMeasured: (Rect) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxSize().padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Top toolbar
        AeroPanel(
            Modifier.fillMaxWidth().onGloballyPositioned { onToolbarMeasured(it.boundsInRoot()) },
            borderColor = colors.primary,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AeroBadge(text = "TMX EDITOR", color = colors.primary)
                    Text(
                        text = (if (state.dirty) "● " else "") + state.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.CenterVertically).padding(end = 4.dp),
                    )

                    EditorButton(text = readI18n("mapeditor.action.new"), onClick = actions::newMap)
                    EditorButton(text = readI18n("mapeditor.action.open"), onClick = actions::open)
                    EditorButton(text = readI18n("mapeditor.action.gameMaps"), onClick = actions::openGameMap)
                    EditorButton(text = readI18n("mapeditor.action.save"), onClick = actions::save, enabled = state.map != null)
                    EditorButton(text = readI18n("mapeditor.action.saveAs"), onClick = actions::saveAs, enabled = state.map != null)
                    EditorButton(text = readI18n("mapeditor.action.exportPreview"), onClick = actions::exportPreview, enabled = state.map != null && !state.loading)

                    EditorButton(text = readI18n("mapeditor.action.undo"), icon = EditorIcons.Undo, onClick = state::undo, enabled = state.canUndo)
                    EditorButton(text = readI18n("mapeditor.action.redo"), icon = EditorIcons.Redo, onClick = state::redo, enabled = state.canRedo)

                    // Direct in-game live playtest & sandbox data integration
                    EditorButton(
                        text = readI18n("mapeditor.action.playtest"),
                        icon = EditorIcons.Play,
                        onClick = { actions.launchPlaytest(sandbox = false) },
                        enabled = state.map != null,
                        selected = true,
                        accentColor = Color(0xFF39D98A),
                    )
                    EditorButton(
                        text = readI18n("mapeditor.action.sandboxTest"),
                        icon = EditorIcons.Sandbox,
                        onClick = { actions.launchPlaytest(sandbox = true) },
                        enabled = state.map != null,
                        selected = true,
                        accentColor = Color(0xFF56B4FF),
                    )
                    EditorButton(
                        text = readI18n("mapeditor.action.sandboxData"),
                        icon = EditorIcons.SandboxData,
                        onClick = actions::openSandboxData,
                        enabled = state.map != null,
                        selected = showSandboxDataDialog,
                        accentColor = colors.secondary,
                    )

                    EditorButton(
                        text = readI18n("mapeditor.action.survival"),
                        icon = EditorIcons.Survival,
                        onClick = actions::toggleSurvival,
                        enabled = state.map != null,
                        selected = showSurvivalDialog,
                        accentColor = colors.secondary,
                    )
                    EditorButton(
                        text = readI18n("mapeditor.action.specialTools"),
                        icon = EditorIcons.AutoTile,
                        onClick = actions::openSpecialTools,
                        enabled = state.map != null,
                        accentColor = Color(0xFFF0B840),
                    )
                    EditorButton(text = readI18n("mapeditor.action.settings"), onClick = actions::openSettings, enabled = state.map != null)

                    val valColor = when {
                        errorCount > 0 -> colors.error
                        warnCount > 0 -> Color(0xFFF0B840)
                        else -> colors.primary
                    }
                    EditorButton(
                        text = readI18n("mapeditor.action.validation", errorCount, warnCount),
                        onClick = actions::openValidation,
                        enabled = state.map != null,
                        selected = errorCount > 0 || warnCount > 0,
                        accentColor = valColor,
                    )

                    EditorButton(
                        text = readI18n("mapeditor.action.exit"),
                        isDanger = true,
                        onClick = actions::requestClose,
                    )
                }

                AeroDivider()

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (tool in Tool.entries) {
                        EditorButton(
                            text = "${readI18n("mapeditor.tool.${tool.key}")} (${tool.shortcut})",
                            icon = EditorIcons.forTool(tool),
                            onClick = {
                                state.tool = tool
                                if (tool == Tool.UNIT && state.unitPreset == null) onOpenUnitPicker()
                            },
                            selected = state.tool == tool,
                            accentColor = colors.primary,
                            height = 26.dp,
                        )
                    }

                    EditorButton(text = readI18n("mapeditor.view.grid"), icon = EditorIcons.Grid, onClick = { state.showGrid = !state.showGrid }, selected = state.showGrid, accentColor = colors.secondary, height = 26.dp)
                    EditorButton(text = readI18n("mapeditor.view.objects"), icon = EditorIcons.ObjectTool, onClick = { state.showObjects = !state.showObjects }, selected = state.showObjects, accentColor = colors.secondary, height = 26.dp)
                    EditorButton(text = readI18n("mapeditor.view.minimap"), icon = EditorIcons.Minimap, onClick = { state.showMinimap = !state.showMinimap }, selected = state.showMinimap, accentColor = colors.secondary, height = 26.dp)
                    EditorButton(text = readI18n("mapeditor.view.fit"), icon = EditorIcons.Fit, onClick = state::fitToView, enabled = state.map != null, height = 26.dp)
                    EditorButton(text = readI18n("mapeditor.view.leftPanel"), onClick = onToggleLeft, selected = showLeftSidebar, accentColor = colors.secondary, height = 26.dp)
                    EditorButton(text = readI18n("mapeditor.view.rightPanel"), onClick = onToggleRight, selected = showRightSidebar, accentColor = colors.secondary, height = 26.dp)
                }

                // Fixed-height contextual secondary toolbar for every tool (never shifts workspace layout on tool switch).
                AeroDivider()
                ToolOptionsStrip(
                    state = state,
                    onOpenMacroEditor = actions::openMacroEditor,
                    onOpenUnitPicker = onOpenUnitPicker,
                    compact = false,
                    modifier = Modifier.fillMaxWidth().height(26.dp),
                )
            }
        }

        // Main 3-column workspace
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (showLeftSidebar) {
                Column(
                    modifier = Modifier.width(260.dp).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TilesetPanel(state, actions, Modifier.fillMaxWidth().weight(1.2f))
                    LayerPanel(state, Modifier.fillMaxWidth().weight(1f), actions = actions)
                }
            }

            MapCanvas(
                state = state,
                actions = actions,
                modifier = Modifier.weight(1f).fillMaxHeight().onGloballyPositioned { onCanvasMeasured(it.boundsInRoot()) },
            )

            if (showRightSidebar) {
                RightEditorSidebar(
                    state = state,
                    modifier = Modifier.width(284.dp).fillMaxHeight(),
                )
            }
        }

        // Bottom status bar (isolated composable so hover/zoom ticks never recompose the workspace)
        DesktopStatusBar(state = state, onStatusMeasured = onStatusMeasured)
    }
}

@Composable
private fun DesktopStatusBar(
    state: EditorState,
    onStatusMeasured: (Rect) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AeroPanel(
        Modifier.fillMaxWidth().onGloballyPositioned { onStatusMeasured(it.boundsInRoot()) },
        borderColor = colors.outlineVariant,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val statusText = state.status?.let { formatStatusText(it.key, it.args) }
                ?: readI18n("mapeditor.status.ready")
            Text(
                text = statusText,
                fontSize = 11.sp,
                color = if (state.status?.error == true) colors.error else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val map = state.map
            val meta = buildString {
                if (state.hoverTileX >= 0 && state.hoverTileY >= 0) {
                    append("(${state.hoverTileX},${state.hoverTileY}) · ")
                }
                if (map != null) {
                    append("${map.width}×${map.height} (${map.tileWidth}px)")
                    state.activeLayer?.let { append(" · ${it.name}") }
                }
                if (state.symmetryMode != SymmetryMode.NONE) {
                    append(" · ${readI18n("mapeditor.symmetry.${state.symmetryMode.key}")}")
                }
                append(" · ${(state.zoom * 100).roundToInt()}%")
            }
            Text(
                text = meta,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

/**
 * Android / touch-first workspace: full-screen interactive MapCanvas framed by a slim top bar,
 * floating contextual quick-bar (e.g. unit + team swatches), touch-friendly bottom tool dock,
 * and adaptive overlay drawer sheets (bottom half in portrait, right side in landscape).
 */
@Composable
private fun TouchEditorWorkspace(
    state: EditorState,
    actions: EditorActions,
    errorCount: Int,
    warnCount: Int,
    activeDrawer: TouchDrawer?,
    onDrawerChange: (TouchDrawer?) -> Unit,
    onOpenMenu: () -> Unit,
    onOpenUnitPicker: () -> Unit,
    onToolbarMeasured: (Rect) -> Unit,
    onCanvasMeasured: (Rect) -> Unit,
    onBottomMeasured: (Rect) -> Unit,
) {
    val colors = MaterialTheme.colorScheme

    // Keep mobile canvas unobstructed by default; minimap remains toggleable from the touch menu.
    LaunchedEffect(Unit) {
        if (state.showMinimap) state.showMinimap = false
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Slim single-row top bar
        AeroPanel(
            Modifier.fillMaxWidth().onGloballyPositioned { onToolbarMeasured(it.boundsInRoot()) },
            borderColor = colors.primary,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EditorButton(text = readI18n("mapeditor.action.exit"), isDanger = true, height = 30.dp, onClick = actions::requestClose)
                Text(
                    text = (if (state.dirty) "● " else "") + state.fileName,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
                EditorButton(text = readI18n("mapeditor.action.undo"), icon = EditorIcons.Undo, enabled = state.canUndo, height = 30.dp, onClick = state::undo)
                EditorButton(text = readI18n("mapeditor.action.redo"), icon = EditorIcons.Redo, enabled = state.canRedo, height = 30.dp, onClick = state::redo)
                EditorButton(
                    text = readI18n("mapeditor.action.playtest"),
                    icon = EditorIcons.Play,
                    selected = true,
                    accentColor = Color(0xFF39D98A),
                    enabled = state.map != null,
                    height = 30.dp,
                    onClick = { actions.launchPlaytest(sandbox = false) },
                )
                EditorButton(
                    text = readI18n("mapeditor.action.sandboxTest"),
                    icon = EditorIcons.Sandbox,
                    selected = true,
                    accentColor = Color(0xFF56B4FF),
                    enabled = state.map != null,
                    height = 30.dp,
                    onClick = { actions.launchPlaytest(sandbox = true) },
                )
                val valLabel = if (errorCount > 0 || warnCount > 0) "${readI18n("mapeditor.touch.menu")} (${errorCount + warnCount})" else readI18n("mapeditor.touch.menu")
                EditorButton(
                    text = valLabel,
                    icon = EditorIcons.Menu,
                    accentColor = if (errorCount > 0) colors.error else colors.secondary,
                    height = 30.dp,
                    onClick = onOpenMenu,
                )
            }
        }

        // Full-bleed MapCanvas + floating quick strip + overlay drawer
        BoxWithConstraints(
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            val landscape = maxWidth > maxHeight
            MapCanvas(
                state = state,
                actions = actions,
                modifier = Modifier.fillMaxSize().onGloballyPositioned { onCanvasMeasured(it.boundsInRoot()) },
            )

            // Compact status / error pill so compact/Android layout never drops feedback silently
            var visibleStatus by remember { mutableStateOf(state.status) }
            LaunchedEffect(state.status) {
                visibleStatus = state.status
                if (state.status != null) {
                    delay(3500L)
                    if (visibleStatus === state.status) visibleStatus = null
                }
            }
            visibleStatus?.let { statusMsg ->
                if (activeDrawer == null) {
                    AeroPanel(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp),
                        borderColor = if (statusMsg.error) colors.error else colors.outlineVariant,
                    ) {
                        Text(
                            text = formatStatusText(statusMsg.key, statusMsg.args),
                            fontSize = 11.sp,
                            color = if (statusMsg.error) colors.error else colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            // Floating contextual quick pill at bottom-end of canvas
            if (activeDrawer == null) {
                AeroPanel(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp),
                    borderColor = colors.outlineVariant,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val stripWidth = if (landscape) 460.dp else 300.dp
                        when (state.tool) {
                            Tool.OBJECT -> {
                                EditorButton(
                                    text = readI18n("mapeditor.view.snap"),
                                    selected = state.snapObjectsToGrid,
                                    accentColor = colors.secondary,
                                    height = 26.dp,
                                    onClick = { state.setGridSnap(!state.snapObjectsToGrid) },
                                )
                                val sel = state.selectedObject()
                                if (sel != null) {
                                    Text(sel.name.ifBlank { ObjectTypes.effectiveType(sel).ifBlank { "#${sel.id}" } }, fontSize = 11.sp, maxLines = 1)
                                    EditorButton(text = readI18n("mapeditor.touch.inspect"), selected = true, height = 26.dp, onClick = { onDrawerChange(TouchDrawer.INSPECTOR) })
                                    EditorButton(text = readI18n("mapeditor.object.duplicate"), height = 26.dp, onClick = { state.duplicateSelectedObject() })
                                    EditorButton(text = readI18n("mapeditor.common.delete"), isDanger = true, height = 26.dp, onClick = { state.deleteSelectedObject() })
                                } else {
                                    EditorButton(text = readI18n("mapeditor.tab.objects"), height = 26.dp, onClick = { onDrawerChange(TouchDrawer.OBJECTS) })
                                }
                            }
                            Tool.UNIT -> {
                                EditorButton(
                                    text = readI18n("mapeditor.view.snap"),
                                    selected = state.snapObjectsToGrid,
                                    accentColor = colors.secondary,
                                    height = 26.dp,
                                    onClick = { state.setGridSnap(!state.snapObjectsToGrid) },
                                )
                                val unitName = state.unitPreset?.let { it.customUnit ?: it.unit }
                                if (unitName != null) {
                                    LiveUnitIcon(unitName, state.placeTeam, 24.dp)
                                }
                                EditorButton(text = "-", height = 26.dp, onClick = { state.placeTeam = stepTeamValue(state.placeTeam, -1) })
                                Text("T${state.placeTeam}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = teamSwatchColor(state.placeTeam))
                                EditorButton(text = "+", height = 26.dp, onClick = { state.placeTeam = stepTeamValue(state.placeTeam, 1) })
                                EditorButton(
                                    text = unitName ?: readI18n("mapeditor.unit.pick"),
                                    selected = true,
                                    height = 26.dp,
                                    onClick = onOpenUnitPicker,
                                )
                            }
                            else -> {
                                ToolOptionsStrip(
                                    state = state,
                                    onOpenMacroEditor = actions::openMacroEditor,
                                    onOpenUnitPicker = onOpenUnitPicker,
                                    compact = true,
                                    modifier = Modifier.width(stripWidth).height(26.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Adaptive overlay drawer sheet
            if (activeDrawer != null) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.35f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onDrawerChange(null) },
                )
                val sheetModifier = if (landscape) {
                    val sheetW = minOf(maxWidth - 8.dp, (maxWidth * 0.56f).coerceIn(300.dp, 460.dp))
                    Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(sheetW).padding(4.dp)
                } else {
                    val sheetH = minOf(maxHeight - 8.dp, (maxHeight * 0.72f).coerceAtLeast(280.dp))
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(sheetH).padding(4.dp)
                }
                val compactDrawer = maxHeight < 440.dp
                AeroPanel(sheetModifier, borderColor = colors.primary) {
                    Column(
                        Modifier.fillMaxSize().padding(if (compactDrawer) 6.dp else 8.dp),
                        verticalArrangement = Arrangement.spacedBy(if (compactDrawer) 4.dp else 6.dp),
                    ) {
                        AeroHeaderWithCloseButton(
                            title = activeDrawer.name,
                            tag = "PANEL",
                            onDismissRequest = { onDrawerChange(null) },
                        )
                        AeroDivider()
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            when (activeDrawer) {
                                TouchDrawer.TILESETS -> TilesetPanel(state, actions, Modifier.fillMaxSize(), embedded = true)
                                TouchDrawer.LAYERS -> LayerPanel(state, Modifier.fillMaxSize(), embedded = true, actions = actions)
                                TouchDrawer.OBJECTS -> ObjectListSection(state, Modifier.fillMaxSize(), inDrawer = true)
                                TouchDrawer.INSPECTOR -> ObjectInspectorPanel(state, Modifier.fillMaxSize(), embedded = true)
                            }
                        }
                    }
                }
            }
        }

        // Touch-friendly bottom tool + drawer dock
        AeroPanel(
            Modifier.fillMaxWidth().onGloballyPositioned { onBottomMeasured(it.boundsInRoot()) },
            borderColor = colors.outlineVariant,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (tool in Tool.entries) {
                    EditorButton(
                        text = readI18n("mapeditor.tool.${tool.key}"),
                        icon = EditorIcons.forTool(tool),
                        selected = state.tool == tool,
                        accentColor = colors.primary,
                        height = 32.dp,
                        onClick = {
                            state.tool = tool
                            if (tool == Tool.UNIT && state.unitPreset == null) onOpenUnitPicker()
                        },
                    )
                }
                Box(
                    Modifier
                        .padding(horizontal = 3.dp)
                        .width(1.dp)
                        .height(22.dp)
                        .background(colors.outlineVariant),
                )
                EditorButton(
                    text = readI18n("mapeditor.compact.tilesets"),
                    icon = EditorIcons.Tilesets,
                    selected = activeDrawer == TouchDrawer.TILESETS,
                    accentColor = colors.secondary,
                    height = 32.dp,
                    onClick = { onDrawerChange(if (activeDrawer == TouchDrawer.TILESETS) null else TouchDrawer.TILESETS) },
                )
                EditorButton(
                    text = readI18n("mapeditor.compact.layers"),
                    icon = EditorIcons.Layers,
                    selected = activeDrawer == TouchDrawer.LAYERS,
                    accentColor = colors.secondary,
                    height = 32.dp,
                    onClick = { onDrawerChange(if (activeDrawer == TouchDrawer.LAYERS) null else TouchDrawer.LAYERS) },
                )
                EditorButton(
                    text = readI18n("mapeditor.tab.objects"),
                    selected = activeDrawer == TouchDrawer.OBJECTS,
                    accentColor = colors.secondary,
                    height = 32.dp,
                    onClick = { onDrawerChange(if (activeDrawer == TouchDrawer.OBJECTS) null else TouchDrawer.OBJECTS) },
                )
                EditorButton(
                    text = readI18n("mapeditor.touch.inspect"),
                    selected = activeDrawer == TouchDrawer.INSPECTOR,
                    accentColor = colors.secondary,
                    height = 32.dp,
                    onClick = { onDrawerChange(if (activeDrawer == TouchDrawer.INSPECTOR) null else TouchDrawer.INSPECTOR) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TouchActionsMenuDialog(
    state: EditorState,
    actions: EditorActions,
    errorCount: Int,
    warnCount: Int,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 440.dp) { _, _ ->
            Box(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 20.dp).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AeroHeaderWithCloseButton(title = "EDITOR MENU", tag = "FILES & TOOLS", onDismissRequest = dismiss)
                AeroDivider()

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EditorButton(text = readI18n("mapeditor.action.new"), height = 34.dp, onClick = { dismiss(); actions.newMap() })
                    EditorButton(text = readI18n("mapeditor.action.open"), height = 34.dp, onClick = { dismiss(); actions.open() })
                    EditorButton(text = readI18n("mapeditor.action.gameMaps"), height = 34.dp, onClick = { dismiss(); actions.openGameMap() })
                    EditorButton(text = readI18n("mapeditor.action.save"), height = 34.dp, enabled = state.map != null, onClick = { dismiss(); actions.save() })
                    EditorButton(text = readI18n("mapeditor.action.saveAs"), height = 34.dp, enabled = state.map != null, onClick = { dismiss(); actions.saveAs() })
                    EditorButton(text = readI18n("mapeditor.action.exportPreview"), height = 34.dp, enabled = state.map != null && !state.loading, onClick = { dismiss(); actions.exportPreview() })
                }

                AeroDivider()

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EditorButton(text = readI18n("mapeditor.action.specialTools"), selected = true, accentColor = Color(0xFFF0B840), height = 34.dp, enabled = state.map != null, onClick = { dismiss(); actions.openSpecialTools() })
                    EditorButton(text = readI18n("mapeditor.macro.manage"), accentColor = Color(0xFF4CE8FF), height = 34.dp, enabled = state.map != null, onClick = { dismiss(); actions.openMacroEditor() })
                    EditorButton(text = readI18n("mapeditor.action.sandboxData"), selected = true, accentColor = colors.secondary, height = 34.dp, enabled = state.map != null, onClick = { dismiss(); actions.openSandboxData() })
                    EditorButton(text = readI18n("mapeditor.action.survival"), accentColor = colors.secondary, height = 34.dp, enabled = state.map != null, onClick = { dismiss(); actions.toggleSurvival() })
                    EditorButton(text = readI18n("mapeditor.action.settings"), height = 34.dp, enabled = state.map != null, onClick = { dismiss(); actions.openSettings() })
                    EditorButton(
                        text = readI18n("mapeditor.action.validation", errorCount, warnCount),
                        selected = errorCount > 0 || warnCount > 0,
                        accentColor = if (errorCount > 0) colors.error else if (warnCount > 0) Color(0xFFF0B840) else colors.primary,
                        height = 34.dp,
                        enabled = state.map != null,
                        onClick = { dismiss(); actions.openValidation() },
                    )
                }

                AeroDivider()

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EditorButton(text = readI18n("mapeditor.view.grid"), selected = state.showGrid, accentColor = colors.secondary, height = 32.dp, onClick = { state.showGrid = !state.showGrid })
                    EditorButton(
                        text = "${readI18n("mapeditor.symmetry.short")}:${readI18n("mapeditor.symmetry.${state.symmetryMode.key}")}",
                        selected = state.symmetryMode != SymmetryMode.NONE,
                        accentColor = Color(0xFF4CE8FF),
                        height = 32.dp,
                        onClick = {
                            val entries = SymmetryMode.entries
                            state.symmetryMode = entries[(state.symmetryMode.ordinal + 1) % entries.size]
                        },
                    )
                    EditorButton(text = readI18n("mapeditor.view.objects"), selected = state.showObjects, accentColor = colors.secondary, height = 32.dp, onClick = { state.showObjects = !state.showObjects })
                    EditorButton(text = readI18n("mapeditor.view.minimap"), selected = state.showMinimap, accentColor = colors.secondary, height = 32.dp, onClick = { state.showMinimap = !state.showMinimap })
                    EditorButton(text = readI18n("mapeditor.view.fit"), height = 32.dp, enabled = state.map != null, onClick = { state.fitToView(); dismiss() })
                }
            }
            EditorVerticalScrollbar(scroll, Modifier.align(Alignment.CenterEnd).padding(vertical = 6.dp, horizontal = 4.dp))
            }
        }
    }
}

@Composable
private fun StripDivider() {
    Box(
        Modifier
            .padding(horizontal = 2.dp)
            .width(1.dp)
            .height(16.dp)
            .background(MaterialTheme.colorScheme.outlineVariant),
    )
}

@Composable
private fun SymmetryCycleButton(state: EditorState, height: androidx.compose.ui.unit.Dp) {
    EditorButton(
        text = "${readI18n("mapeditor.symmetry.short")}:${readI18n("mapeditor.symmetry.${state.symmetryMode.key}")}",
        selected = state.symmetryMode != SymmetryMode.NONE,
        accentColor = Color(0xFF4CE8FF),
        height = height,
        onClick = {
            val entries = SymmetryMode.entries
            state.symmetryMode = entries[(state.symmetryMode.ordinal + 1) % entries.size]
        },
    )
}

/**
 * Unified, fixed-height contextual secondary toolbar rendered for every active [Tool]
 * so switching tools enriches options without ever shifting workspace layout height.
 */
@Composable
private fun ToolOptionsStrip(
    state: EditorState,
    onOpenMacroEditor: () -> Unit,
    onOpenUnitPicker: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val btnHeight = if (compact) 24.dp else 26.dp

    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (state.tool) {
            Tool.PAN -> {
                Text(readI18n("mapeditor.toolopt.zoom"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                for (pct in listOf(50, 100, 200)) {
                    val target = pct / 100f
                    EditorButton(
                        text = "$pct%",
                        selected = kotlin.math.abs(state.zoom - target) < 0.06f,
                        accentColor = colors.secondary,
                        height = btnHeight,
                        onClick = {
                            if (state.viewportWidth > 0f && state.viewportHeight > 0f && state.zoom > 0f) {
                                state.zoomAt(state.viewportWidth / 2f, state.viewportHeight / 2f, target / state.zoom)
                            }
                        },
                    )
                }
                EditorButton(text = readI18n("mapeditor.view.fit"), icon = EditorIcons.Fit, height = btnHeight, enabled = state.map != null, onClick = state::fitToView)
                StripDivider()
                EditorButton(text = readI18n("mapeditor.view.grid"), selected = state.showGrid, accentColor = colors.secondary, height = btnHeight, onClick = { state.showGrid = !state.showGrid })
                EditorButton(text = readI18n("mapeditor.view.objects"), selected = state.showObjects, accentColor = colors.secondary, height = btnHeight, onClick = { state.showObjects = !state.showObjects })
                EditorButton(text = readI18n("mapeditor.view.minimap"), selected = state.showMinimap, accentColor = colors.secondary, height = btnHeight, onClick = { state.showMinimap = !state.showMinimap })
            }

            Tool.BRUSH -> {
                Text(readI18n("mapeditor.toolopt.size"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                for (s in listOf(1, 2, 3, 5, 7)) {
                    EditorButton(
                        text = "${s}×${s}",
                        selected = state.brushSize == s,
                        accentColor = colors.secondary,
                        height = btnHeight,
                        onClick = { state.brushSize = s },
                    )
                }
                StripDivider()
                EditorButton(text = "↔", onClick = state::flipStampHorizontal, enabled = state.stamp != null, height = btnHeight)
                EditorButton(text = "↕", onClick = state::flipStampVertical, enabled = state.stamp != null, height = btnHeight)
                EditorButton(text = "↻", onClick = state::rotateStampClockwise, enabled = state.stamp != null, height = btnHeight)
                EditorButton(
                    text = readI18n("mapeditor.stamp.random"),
                    selected = state.randomTileMode,
                    accentColor = Color(0xFFF0B840),
                    height = btnHeight,
                    onClick = { state.randomTileMode = !state.randomTileMode },
                )
                StripDivider()
                SymmetryCycleButton(state, btnHeight)
                state.stamp?.let { st ->
                    Text(
                        text = "${st.width}×${st.height}",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }

            Tool.AUTOTILE -> {
                AutoTileControlStrip(
                    state = state,
                    onOpenMacroEditor = onOpenMacroEditor,
                    compact = compact,
                )
            }

            Tool.ERASE -> {
                Text(readI18n("mapeditor.toolopt.size"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                for (s in listOf(1, 2, 3, 5, 7)) {
                    EditorButton(
                        text = "${s}×${s}",
                        selected = state.eraserSize == s,
                        accentColor = colors.error,
                        height = btnHeight,
                        onClick = { state.eraserSize = s },
                    )
                }
                StripDivider()
                SymmetryCycleButton(state, btnHeight)
                state.activeLayer?.let { layer ->
                    StripDivider()
                    Text(
                        text = readI18n("mapeditor.toolopt.targetLayer", layer.name),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.onSurfaceVariant,
                    )
                }
            }

            Tool.RECT -> {
                for (kind in ShapeKind.entries) {
                    EditorButton(
                        text = readI18n("mapeditor.shape.${kind.key}"),
                        selected = state.shapeKind == kind,
                        accentColor = colors.primary,
                        height = btnHeight,
                        onClick = { state.shapeKind = kind },
                    )
                }
                StripDivider()
                EditorButton(
                    text = readI18n("mapeditor.shape.autoTile"),
                    selected = state.shapeUseAutoTile,
                    accentColor = Color(0xFF4CE8FF),
                    height = btnHeight,
                    onClick = { state.shapeUseAutoTile = !state.shapeUseAutoTile },
                )
                EditorButton(
                    text = readI18n("mapeditor.stamp.random"),
                    selected = state.randomTileMode,
                    accentColor = Color(0xFFF0B840),
                    height = btnHeight,
                    onClick = { state.randomTileMode = !state.randomTileMode },
                )
                SymmetryCycleButton(state, btnHeight)
            }

            Tool.FILL -> {
                EditorButton(
                    text = readI18n("mapeditor.stamp.random"),
                    selected = state.randomTileMode,
                    accentColor = Color(0xFFF0B840),
                    height = btnHeight,
                    onClick = { state.randomTileMode = !state.randomTileMode },
                )
                SymmetryCycleButton(state, btnHeight)
                StripDivider()
                EditorButton(text = "↔", onClick = state::flipStampHorizontal, enabled = state.stamp != null, height = btnHeight)
                EditorButton(text = "↕", onClick = state::flipStampVertical, enabled = state.stamp != null, height = btnHeight)
                EditorButton(text = "↻", onClick = state::rotateStampClockwise, enabled = state.stamp != null, height = btnHeight)
                state.stamp?.let { st ->
                    Text(
                        text = readI18n("mapeditor.tileset.stampInfo", st.width, st.height),
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }

            Tool.PICKER -> {
                EditorButton(text = "↔", onClick = state::flipStampHorizontal, enabled = state.stamp != null, height = btnHeight)
                EditorButton(text = "↕", onClick = state::flipStampVertical, enabled = state.stamp != null, height = btnHeight)
                EditorButton(text = "↻", onClick = state::rotateStampClockwise, enabled = state.stamp != null, height = btnHeight)
                StripDivider()
                Text(
                    text = readI18n("mapeditor.toolopt.pickerHint"),
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                )
            }

            Tool.OBJECT -> {
                EditorButton(
                    text = readI18n("mapeditor.view.snap"),
                    selected = state.snapObjectsToGrid,
                    accentColor = colors.secondary,
                    height = btnHeight,
                    onClick = { state.setGridSnap(!state.snapObjectsToGrid) },
                )
                EditorButton(
                    text = readI18n("mapeditor.view.objects"),
                    selected = state.showObjects,
                    accentColor = colors.secondary,
                    height = btnHeight,
                    onClick = { state.showObjects = !state.showObjects },
                )
                EditorButton(
                    text = readI18n("mapeditor.object.alwaysShowName"),
                    selected = state.alwaysShowSelectedObjectName,
                    accentColor = Color(0xFF4CE8FF),
                    height = btnHeight,
                    onClick = { state.updateAlwaysShowSelectedObjectName(!state.alwaysShowSelectedObjectName) },
                )
                Text(
                    text = readI18n("mapeditor.object.labelSizeShort"),
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                )
                EditorButton(
                    text = "-",
                    height = btnHeight,
                    enabled = state.objectLabelFontSize > 8f,
                    onClick = { state.updateObjectLabelFontSize((state.objectLabelFontSize - 2f).coerceAtLeast(8f)) },
                )
                Text(
                    text = "${state.objectLabelFontSize.roundToInt()}sp",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = colors.primary,
                )
                EditorButton(
                    text = "+",
                    height = btnHeight,
                    enabled = state.objectLabelFontSize < 28f,
                    onClick = { state.updateObjectLabelFontSize((state.objectLabelFontSize + 2f).coerceAtMost(28f)) },
                )
                StripDivider()
                val sel = state.selectedObject()
                if (sel != null) {
                    Text(
                        text = "#${sel.id} ${sel.name.ifBlank { ObjectTypes.effectiveType(sel) }}",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.primary,
                        maxLines = 1,
                    )
                    EditorButton(text = readI18n("mapeditor.object.duplicate"), height = btnHeight, onClick = { state.duplicateSelectedObject() })
                    EditorButton(text = readI18n("mapeditor.common.delete"), isDanger = true, height = btnHeight, onClick = { state.deleteSelectedObject() })
                } else if (state.createObjectType != null) {
                    Text(
                        text = readI18n("mapeditor.toolopt.creatingObject", state.createObjectType),
                        fontSize = 11.sp,
                        color = Color(0xFF80FFB0),
                    )
                    EditorButton(text = readI18n("mapeditor.common.cancel"), isDanger = true, height = btnHeight, onClick = { state.createObjectType = null })
                } else {
                    Text(readI18n("mapeditor.toolopt.objectHint"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                }
            }

            Tool.UNIT -> {
                EditorButton(
                    text = readI18n("mapeditor.view.snap"),
                    selected = state.snapObjectsToGrid,
                    accentColor = colors.secondary,
                    height = btnHeight,
                    onClick = { state.setGridSnap(!state.snapObjectsToGrid) },
                )
                SymmetryCycleButton(state, btnHeight)
                StripDivider()
                EditorButton(text = "-", height = btnHeight, onClick = { state.placeTeam = stepTeamValue(state.placeTeam, -1) })
                Text(
                    text = "T${state.placeTeam}",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = teamSwatchColor(state.placeTeam),
                )
                EditorButton(text = "+", height = btnHeight, onClick = { state.placeTeam = stepTeamValue(state.placeTeam, 1) })
                TeamColorStrip(
                    selectedTeam = state.placeTeam,
                    allowNone = false,
                    onSelect = { state.placeTeam = it },
                    modifier = Modifier.width(150.dp),
                )
                val unitName = state.unitPreset?.let { it.customUnit ?: it.unit }
                EditorButton(
                    text = unitName ?: readI18n("mapeditor.unit.pick"),
                    selected = true,
                    height = btnHeight,
                    onClick = onOpenUnitPicker,
                )
            }
        }
    }
}

@Composable
private fun AutoTileControlStrip(
    state: EditorState,
    onOpenMacroEditor: () -> Unit,
    compact: Boolean = false,
) {
    state.macroRevision
    val colors = MaterialTheme.colorScheme
    val activeTs = state.map?.tilesets?.getOrNull(state.activeTilesetIndex)
    val canUseCustomSheet = AutoTileEngine.isCustomAutoTileSheet(activeTs)
    val btnHeight = if (compact) 24.dp else 26.dp
    val presets = state.services.macroStore.presets
    val activeMacro = state.activeMacroPreset()

    // 1. 自定义宏...
    EditorButton(
        text = readI18n("mapeditor.macro.manage"),
        accentColor = Color(0xFFF0B840),
        height = btnHeight,
        onClick = onOpenMacroEditor,
    )

    // 2. 快速笔刷 - 自定义宏 下拉选择
    val modeLabels = buildList {
        add(readI18n("mapeditor.macro.quickMode"))
        for (p in presets) add("★ ${p.name}")
    }
    val selectedModeIdx = if (state.activeMacroId == null) {
        0
    } else {
        (presets.indexOfFirst { it.id == state.activeMacroId } + 1).coerceAtLeast(0)
    }
    CompactEditorDropdown(
        items = modeLabels,
        selectedIndex = selectedModeIdx,
        onItemSelected = { idx ->
            state.activeMacroId = if (idx == 0) null else presets.getOrNull(idx - 1)?.id
        },
        height = btnHeight,
        accentColor = if (activeMacro != null) Color(activeMacro.colorArgb.toInt()) else colors.primary,
        modifier = Modifier.width(if (compact) 115.dp else 138.dp),
    )

    StripDivider()

    // 3. 大小 (1x1, 3x3, 5x5, 7x7) — updates either Quick AutoTile radius or active Macro preset radius!
    val currentRadius = activeMacro?.radius ?: state.autoTileRadius
    Text(readI18n("mapeditor.toolopt.size"), fontSize = 11.sp, color = colors.onSurfaceVariant)
    for (r in 0..3) {
        val side = r * 2 + 1
        EditorButton(
            text = "${side}×${side}",
            selected = currentRadius == r,
            accentColor = colors.secondary,
            height = btnHeight,
            onClick = {
                if (activeMacro != null) {
                    state.services.macroStore.upsert(activeMacro.copy(radius = r))
                    state.notifyMacrosChanged()
                } else {
                    state.autoTileRadius = r
                }
            },
        )
    }

    if (activeMacro == null) {
        StripDivider()

        // 4. 过渡边缘样式
        for (style in AutoTileEdgeStyle.entries) {
            EditorButton(
                text = readI18n("mapeditor.autotile.edge.${style.key}"),
                selected = !state.autoTileUseActiveCustom && state.autoTileEdgeStyle == style,
                accentColor = colors.primary,
                height = btnHeight,
                onClick = {
                    state.autoTileUseActiveCustom = false
                    state.autoTileEdgeStyle = style
                },
            )
        }

        if (canUseCustomSheet) {
            EditorButton(
                text = readI18n("mapeditor.autotile.customSheet"),
                selected = state.autoTileUseActiveCustom,
                accentColor = Color(0xFFF0B840),
                height = btnHeight,
                onClick = { state.autoTileUseActiveCustom = !state.autoTileUseActiveCustom },
            )
        }

        StripDivider()

        // 5. 地形下拉选择（带当前色块预览）
        val terrains = AutoTileEngine.TERRAINS
        val selectedTerrainIdx = terrains.indexOfFirst { it.id == state.autoTileTerrainId }.coerceAtLeast(0)
        val swatch = Color(terrains[selectedTerrainIdx].swatchArgb.toInt())
        Box(Modifier.size(10.dp).background(swatch).border(0.5.dp, Color.White.copy(alpha = 0.7f)))
        CompactEditorDropdown(
            items = terrains.map { readI18n("mapeditor.autotile.terrain.${it.id}") },
            selectedIndex = selectedTerrainIdx,
            onItemSelected = { idx ->
                state.autoTileUseActiveCustom = false
                state.autoTileTerrainId = terrains[idx].id
            },
            height = btnHeight,
            accentColor = swatch,
            modifier = Modifier.width(if (compact) 96.dp else 118.dp),
        )
    } else {
        StripDivider()
        Text(
            text = "${readI18n("mapeditor.macro.shape.${activeMacro.shape.key}")} · ${(activeMacro.density * 100).roundToInt()}%",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = colors.onSurfaceVariant,
        )
    }

    StripDivider()
    SymmetryCycleButton(state, btnHeight)
}
