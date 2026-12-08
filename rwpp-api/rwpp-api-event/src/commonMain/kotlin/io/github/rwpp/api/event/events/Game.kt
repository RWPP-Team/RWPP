/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.event.events

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.State
import io.github.rwpp.api.event.AbstractEvent

sealed class GameEvent : AbstractEvent()

class RefreshUIEvent : GameEvent()

/**
 * Event that is fired when the game is loaded.
 */
class GameLoadedEvent(val engine: GameEngine? = null) : GameEvent()

/** Event emitted when the application is leaving the game. */
class QuitGameEvent : GameEvent()

/** Event emitted when gameplay returns to the main menu. */
class ReturnMainMenuEvent : GameEvent()

/**
 * Event that is fired when the game is started.
 */
class StartGameEvent : GameEvent()

/**
 * Event that is fired when the game is resumed.
 */
class ResumeGameEvent(val engine: GameEngine? = null) : GameEvent()

/**
 * Event that is fired when hosting a multiplayer game.
 */
class HostGameEvent : GameEvent()

/**
 * Event that is fired when the local player starts hosting a singleplayer game.
 */
class HostSinglePlayerGameEvent : GameEvent()

/**
 * Event that is fired when the game is over.
 */
class GameOverEvent(val gameTime: Int, val winTeam: Int) : GameEvent()

/**
 * Event that is fired when the map changes.
 */
class MapChangedEvent(val mapName: String) : GameEvent()

class StateChangedEvent(val state: State) : GameEvent()

