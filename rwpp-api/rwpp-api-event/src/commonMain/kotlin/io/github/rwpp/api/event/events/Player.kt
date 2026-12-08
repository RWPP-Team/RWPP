/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.event.events

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.network.Connection
import io.github.rwpp.api.event.AbstractEvent

sealed class PlayerEvent : AbstractEvent()

/**
 * Event that is fired when a player joins the game.
 */
class PlayerJoinEvent(val player: Team, val connection: Connection? = null) : PlayerEvent()

/**
 * Event that is fired when a player leaves the game.
 */
class PlayerLeaveEvent(
    val player: Team?,
    val reason: String,
    val connection: Connection? = null,
) : PlayerEvent()

/**
 * Event that is fired when a player is defeated.
 */
class PlayerDefeatedEvent(val player: Team) : PlayerEvent()
