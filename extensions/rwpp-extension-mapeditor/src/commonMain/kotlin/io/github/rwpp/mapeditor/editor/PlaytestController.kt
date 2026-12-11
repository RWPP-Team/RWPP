/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.rwpp.api.State
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.Listener
import io.github.rwpp.api.event.events.StateChangedEvent
import io.github.rwpp.api.game.sandbox.SandboxEditors
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.ui.aero.AeroButton
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AeroTextField
import io.github.rwpp.api.ui.core.RenderThreadBridge
import io.github.rwpp.api.ui.navigation.PauseMenuAction
import io.github.rwpp.api.ui.navigation.PauseMenuActions
import io.github.rwpp.mapeditor.game.LiveClientCatalog
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val log = logger()

/**
 * Coordinates 1-click live playtesting from the Map Editor and bidirectional sync with RWPP's
 * in-game Sandbox Editor via the Esc pause menu ([PauseMenuActions]) and [SandboxEditors].
 */
class PlaytestController : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var stateSubscription: Listener<StateChangedEvent>? = null
    private val pauseMenuHandles = mutableListOf<AutoCloseable>()

    @Volatile
    private var activePlaytest = false

    @Volatile
    private var activeSandbox = false

    @Volatile
    private var sandboxDefaultsApplied = false

    @Volatile
    private var sourceTmxBytes: ByteArray? = null

    @Volatile
    private var sourceFile: File? = null

    @Volatile
    private var sourceName: String = "untitled.tmx"

    /** Synced TMX exported back from a live sandbox playtest; consumed by MapEditorScreen on return. */
    private val _pendingSync = MutableStateFlow<SyncedPlaytestMap?>(null)
    val pendingSync: StateFlow<SyncedPlaytestMap?> = _pendingSync.asStateFlow()

    data class SyncedPlaytestMap(val bytes: ByteArray, val file: File?, val name: String)

    fun install() {
        if (stateSubscription != null) return
        stateSubscription = GlobalEventChannel.filter(StateChangedEvent::class).subscribeAlways { event ->
            if (event.state == State.Menu && activePlaytest) {
                activePlaytest = false
                sandboxDefaultsApplied = false
                clearPauseMenuActions()
            } else if (event.state == State.Playing && activePlaytest) {
                registerPauseMenuActions()
                if (activeSandbox && !sandboxDefaultsApplied) {
                    sandboxDefaultsApplied = true
                    applySandboxEntryDefaults()
                }
            }
        }
    }

    /** Ensures in-game sandbox edit starts paused with all AIs frozen (and EditorUnit synced). */
    private fun applySandboxEntryDefaults() {
        scope.launch {
            val editor = SandboxEditors.current ?: return@launch
            runCatching {
                editor.setPaused(true)
                editor.setAllAiFrozen(true)
            }.onFailure { log.warn("Failed to apply default sandbox pause/AI freeze", it) }
        }
    }

    /** Stages the current TMX map and immediately starts a live single-player or sandbox test match. */
    suspend fun launch(state: EditorState, sandbox: Boolean): Result<Unit> {
        val game = LiveClientCatalog.resolveGame()
            ?: return Result.failure(IllegalStateException("Game runtime is unavailable"))
        if (state.map == null) return Result.failure(IllegalStateException("No map loaded"))
        val tmxText = state.serialize(optimizeEmbedded = false)
        val bytes = tmxText.toByteArray(Charsets.UTF_8)
        val stagedFile = withContext(Dispatchers.IO) {
            val dir = File(game.playtestMapDirectory()).apply { mkdirs() }
            val file = File(dir, PLAYTEST_FILENAME)
            file.writeBytes(bytes)
            file
        }
        sourceTmxBytes = bytes
        sourceFile = state.file
        sourceName = state.fileName
        activePlaytest = true
        activeSandbox = sandbox
        sandboxDefaultsApplied = false
        install()
        registerPauseMenuActions()
        game.startPlaytestMap(stagedFile.absolutePath, sandbox = sandbox)
        return Result.success(Unit)
    }

    private fun registerPauseMenuActions() {
        clearPauseMenuActions()
        if (!activePlaytest) return
        if (activeSandbox) {
            pauseMenuHandles += PauseMenuActions.register(
                PauseMenuAction(
                    id = "io.github.rwpp.mapeditor.sync_return",
                    title = { readI18n("mapeditor.playtest.syncAndReturn") },
                    subtitle = "MAP EDITOR SANDBOX",
                    accentColor = Color(0xFF39D98A),
                    onClick = { syncAndReturnToEditor() },
                ),
            )
            pauseMenuHandles += PauseMenuActions.register(
                PauseMenuAction(
                    id = "io.github.rwpp.mapeditor.save_rwsave",
                    title = { readI18n("mapeditor.sandbox.saveRwSave") },
                    subtitle = "RWSAVE SNAPSHOT",
                    accentColor = Color(0xFFF0B840),
                    onClick = { openRwSaveDialog(unitDataWarning = false, offerTmxFallback = false) },
                ),
            )
        }
        pauseMenuHandles += PauseMenuActions.register(
            PauseMenuAction(
                id = "io.github.rwpp.mapeditor.return",
                title = { readI18n("mapeditor.playtest.returnToEditor") },
                subtitle = "MAP EDITOR",
                accentColor = Color(0xFF56B4FF),
                onClick = { returnToEditorOnRenderThread() },
            ),
        )
    }

    private fun clearPauseMenuActions() {
        pauseMenuHandles.forEach { runCatching { it.close() } }
        pauseMenuHandles.clear()
    }

    /**
     * Safely disconnects and closes the game screen on the LWJGL/Slick render thread (desktop)
     * or main looper (Android) so native Map.loadMap/JavaCanvas.makeCurrent has a valid GL context.
     */
    private fun returnToEditorOnRenderThread() {
        activePlaytest = false
        sandboxDefaultsApplied = false
        clearPauseMenuActions()
        RenderThreadBridge.post {
            runCatching { LiveClientCatalog.resolveGame()?.gameRoom?.disconnect() }
                .onFailure { log.warn("Failed to disconnect back to Map Editor", it) }
        }
    }

    private fun syncAndReturnToEditor() {
        scope.launch {
            val editor = SandboxEditors.current
            val base = sourceTmxBytes
            if (editor == null || base == null) {
                returnToEditorOnRenderThread()
                return@launch
            }
            val hasUnitDataEdits = runCatching { editor.getState().hasUnitDataEdits }.getOrDefault(false)
            if (hasUnitDataEdits && LiveClientCatalog.resolveUi() != null) {
                openRwSaveDialog(unitDataWarning = true, offerTmxFallback = true)
                return@launch
            }
            exportTmxAndReturn()
        }
    }

    private fun exportTmxAndReturn() {
        scope.launch {
            val editor = SandboxEditors.current
            val base = sourceTmxBytes
            if (editor != null && base != null) {
                editor.exportMapTmx(base)
                    .onSuccess { synced ->
                        _pendingSync.value = SyncedPlaytestMap(synced, sourceFile, sourceName)
                        returnToEditorOnRenderThread()
                    }
                    .onFailure { failure ->
                        log.warn("Failed to sync sandbox edits back to Map Editor", failure)
                        LiveClientCatalog.resolveUi()?.showWarning(
                            failure.message ?: readI18n("mapeditor.sandbox.rwsaveFailed"),
                        )
                    }
            } else {
                returnToEditorOnRenderThread()
            }
        }
    }

    private fun defaultRwSaveName(): String {
        val base = sourceName
            .substringBeforeLast('.')
            .replace(Regex("""[\\/:*?"<>|.]"""), "_")
            .trim()
            .ifBlank { "map_sandbox" }
        return "${base}_sandbox".take(80)
    }

    private fun openRwSaveDialog(unitDataWarning: Boolean, offerTmxFallback: Boolean) {
        val ui = LiveClientCatalog.resolveUi() ?: return
        val initialName = defaultRwSaveName()
        ui.showDialog { dismiss ->
            RwSaveRequiredDialog(
                initialSaveName = initialName,
                unitDataWarning = unitDataWarning,
                offerTmxFallback = offerTmxFallback,
                onSaveRwSave = { saveName ->
                    SandboxEditors.current?.saveGameAsRwSave(saveName)
                        ?: Result.failure(IllegalStateException("SandboxEditor is unavailable"))
                },
                onSyncTmxOnly = {
                    dismiss()
                    exportTmxAndReturn()
                },
                onReturnToEditor = {
                    dismiss()
                    returnToEditorOnRenderThread()
                },
                onDismiss = dismiss,
            )
        }
    }

    fun consumePendingSync(): SyncedPlaytestMap? {
        val current = _pendingSync.value ?: return null
        _pendingSync.value = null
        return current
    }

    /** Pulls current live sandbox units & terrain edits patched onto the last playtest TMX. */
    suspend fun pullSandboxMap(fallbackTmx: ByteArray): Result<ByteArray> {
        val editor = SandboxEditors.current
            ?: return Result.failure(IllegalStateException("SandboxEditor is unavailable"))
        val base = sourceTmxBytes ?: fallbackTmx
        return editor.exportMapTmx(base)
    }

    override fun close() {
        activePlaytest = false
        sandboxDefaultsApplied = false
        clearPauseMenuActions()
        runCatching { stateSubscription?.close() }
        stateSubscription = null
        scope.cancel()
    }

    companion object {
        const val PLAYTEST_FILENAME = "_rwpp_editor_playtest.tmx"
    }
}

@Composable
private fun RwSaveRequiredDialog(
    initialSaveName: String,
    unitDataWarning: Boolean,
    offerTmxFallback: Boolean,
    onSaveRwSave: suspend (String) -> Result<String>,
    onSyncTmxOnly: () -> Unit,
    onReturnToEditor: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var saveName by remember { mutableStateOf(initialSaveName) }
    var busy by remember { mutableStateOf(false) }
    var savedPath by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    AeroPanel(
        modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
        borderColor = if (unitDataWarning) Color(0xFFF0B840) else colors.primary,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AeroHeaderWithCloseButton(
                title = "SAVE AS RWSAVE",
                tag = if (unitDataWarning) "UNIT DATA DETECTED" else "SANDBOX SNAPSHOT",
                onDismissRequest = { if (!busy) onDismiss() },
            )
            AeroDivider()
            Text(
                text = readI18n(
                    if (unitDataWarning) "mapeditor.sandbox.rwsaveRequiredDesc" else "mapeditor.sandbox.rwsaveHint",
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = if (unitDataWarning) Color(0xFFF0B840) else colors.onSurfaceVariant,
            )
            AeroTextField(
                value = saveName,
                onValueChange = {
                    saveName = it
                    errorText = null
                },
                placeholder = readI18n("mapeditor.sandbox.rwsaveName"),
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            if (savedPath != null) {
                Text(
                    text = readI18n("mapeditor.sandbox.rwsaveSaved", savedPath!!),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF39D98A),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF39D98A).copy(alpha = 0.12f))
                        .border(1.dp, Color(0xFF39D98A).copy(alpha = 0.6f))
                        .padding(8.dp),
                )
            }
            if (errorText != null) {
                Text(
                    text = errorText!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                )
            }
            AeroButton(
                text = readI18n("mapeditor.sandbox.saveRwSave"),
                subText = "RWSAVE",
                accentColor = Color(0xFFF0B840),
                enabled = !busy && saveName.isNotBlank(),
                onClick = {
                    busy = true
                    errorText = null
                    scope.launch {
                        onSaveRwSave(saveName)
                            .onSuccess { path -> savedPath = path }
                            .onFailure { err -> errorText = err.message ?: readI18n("mapeditor.sandbox.rwsaveFailed") }
                        busy = false
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (savedPath != null) {
                AeroButton(
                    text = readI18n("mapeditor.playtest.returnToEditor"),
                    subText = "MAP EDITOR",
                    accentColor = colors.primary,
                    enabled = !busy,
                    onClick = onReturnToEditor,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (offerTmxFallback) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AeroButton(
                        text = readI18n("mapeditor.sandbox.syncTmxWithoutStats"),
                        enabled = !busy,
                        isDanger = true,
                        onClick = onSyncTmxOnly,
                        modifier = Modifier.weight(1f),
                    )
                    AeroButton(
                        text = readI18n("mapeditor.common.cancel"),
                        enabled = !busy,
                        onClick = onDismiss,
                        modifier = Modifier.weight(0.55f),
                    )
                }
            }
        }
    }
}
