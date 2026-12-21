/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import com.corrodinggames.rts.game.units.EditorUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.game.sandbox.SandboxSelectionSummary
import io.github.rwpp.game.sandbox.sandboxSelectionSummary
import io.github.rwpp.game.sandbox.sandboxNativeEditorActionsAllowed
import io.github.rwpp.game.sandbox.sandboxUnitDataUiAllowed
import com.corrodinggames.rts.game.units.Unit as GameUnit

/**
 * Sandbox-only controls live in their own HUD component instead of being pinned inside the
 * command console. The component is registered only for the sandbox mode, so the HUD editor list
 * does not offer it in normal battles.
 */
@Composable
internal fun GameScreen.SandboxEditorHud() {
    val source = remember { SandboxEditorSnapshotSource() }
    var snapshot by remember { mutableStateOf<SandboxSelectionSummary?>(null) }
    OnGameUpdate {
        val next = source.update(GameEngine.getInstance(), selectedUnits)
        if (next !== snapshot) snapshot = next
    }
    val engine = GameEngine.getInstance()
    val localSandbox = sandboxUnitDataUiAllowed(engine)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (localSandbox || (sandboxNativeEditorActionsAllowed(engine) && selectedUnits.any { it is EditorUnit })) {
            SandboxEditorActions(showMapEditor = localSandbox)
        }
        snapshot?.let { SandboxUnitEditorControls(it) { open -> sandboxEditorDialogOpen = open } }
    }
}

/** OnGameUpdate already holds gameUpdateLock. Sample the live selection there, without
 * queuing work that might resolve every ID again after the selection has changed. */
private class SandboxEditorSnapshotSource {
    private var previousSelection: List<GameUnit>? = null
    private var lastSampleAt = 0L
    private var summary: SandboxSelectionSummary? = null

    fun update(engine: GameEngine, selection: List<GameUnit>): SandboxSelectionSummary? {
        if (selection.isEmpty() || !sandboxUnitDataUiAllowed(engine)) {
            previousSelection = null
            summary = null
            return null
        }
        // GameScreen publishes a new list only when membership or order changes.
        val now = System.nanoTime()
        if (selection !== previousSelection || now - lastSampleAt >= 200_000_000L) {
            previousSelection = selection
            lastSampleAt = now
            val next = sandboxSelectionSummary(selection)
            if (next != summary) summary = next
        }
        return summary
    }
}
