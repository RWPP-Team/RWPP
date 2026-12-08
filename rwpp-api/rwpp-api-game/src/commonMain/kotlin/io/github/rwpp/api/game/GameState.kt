/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.game

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.State
import io.github.rwpp.api.event.GameEventPublisher
import java.util.concurrent.CopyOnWriteArraySet

class GameState {
    private var sandboxFallback: Boolean = false
    var sandbox: Boolean
        get() = nativeModeOrNull { engine -> engine.networkEngine.sandboxMode || engine.debugEditorMode }
            ?: sandboxFallback
        set(value) {
            sandboxFallback = value
        }

    private var multiplayerFallback: Boolean = false
    var multiplayer: Boolean
        get() = nativeModeOrNull { engine ->
            engine.networkEngine.networked && !engine.networkEngine.singlePlayerServer
        } ?: multiplayerFallback
        set(value) {
            multiplayerFallback = value
        }

    /**
     * ReplayEngine.isPlayingReplay() can remain true after a replay load fails, so this mode is
     * driven by the successful native lifecycle transition rather than the engine's raw flag.
     */
    var replay: Boolean = false
    var gameOver: Boolean = false
    var mods: List<String> = listOf()
    val defeatedPlayerSet = CopyOnWriteArraySet<Team>()
    var state: State = State.Menu
        set(value) {
            if (field == value) return
            field = value
            GameEventPublisher.stateChanged(value)
        }

    fun isPlaying(): Boolean = state == State.Playing
    fun isMenu(): Boolean = state == State.Menu
    fun isPaused(): Boolean = state == State.Paused

    private inline fun nativeModeOrNull(mode: (GameEngine) -> Boolean): Boolean? = runCatching {
        mode(GameEngine.getInstance())
    }.getOrNull()
}
