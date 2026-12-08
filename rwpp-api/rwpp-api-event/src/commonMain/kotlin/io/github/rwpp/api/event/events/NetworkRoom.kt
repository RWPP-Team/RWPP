/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.event.events

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.GameSetup
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.event.AbstractEvent

/** A native transport connection was established. */
data class TransportConnectedEvent(val network: NetworkEngine, val address: String?) : AbstractEvent()

/** The local player joined a game after native room setup completed. */
class JoinGameEvent(
    val address: String,
    val network: NetworkEngine? = null,
    val connection: Connection? = null,
    val team: Team? = null,
) : GameEvent()

/** The local player disconnected from the active game session. */
class DisconnectEvent(val reason: String, val network: NetworkEngine? = null) : GameEvent()

/** The native room returned to its battleroom state. */
data class RoomReturnedEvent(val network: NetworkEngine) : AbstractEvent()

/** Server-side setup data was applied to the room. */
data class RoomSetupAppliedEvent(val network: NetworkEngine, val setup: GameSetup) : AbstractEvent()

/** The game is checking the local mod list against requirements supplied by the server. */
class ModCheckEvent(val requiredMods: List<String>) : GameEvent() {
    override val propagateListenerFailures: Boolean
        get() = true
}

/** Native login validation before the server accepts a player. */
class PlayerJoinAttemptEvent(
    val connection: Connection,
    val name: String,
    val protocolVersion: Int,
    val gameVersion: Int,
    val packageName: String?,
    val team: Team?,
) : GameEvent() {
    var rejectionReason: String? = null

    override val propagateListenerFailures: Boolean
        get() = true
}
