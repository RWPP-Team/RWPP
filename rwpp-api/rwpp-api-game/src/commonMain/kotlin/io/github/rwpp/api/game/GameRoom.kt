/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.GameSetupMapType
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.game.map.GameMap
import io.github.rwpp.api.game.team.TeamMode
import io.github.rwpp.api.map.XMLMap
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

interface GameRoom {
    var maxPlayerCount: Int
    val isHost: Boolean
    val isHostServer: Boolean
    val localPlayer: Team
    var sharedControl: Boolean
    val randomSeed: Int
    val mapType: GameSetupMapType
    var selectedMap: GameMap
    var displayMapName: String
    var startingCredits: Int
    var startingUnits: Int
    var fogMode: Int
    var revealedMap: Boolean
    var aiDifficulty: Int
    var incomeMultiplier: Float
    var noNukes: Boolean
    var allowSpectators: Boolean
    var lockedRoom: Boolean
    var teamLock: Boolean

    var teamMode: TeamMode?

    /** Host-owned settings, mirrored on compatible guests. */
    val rwppOptions: StateFlow<RwppRoomOptions> get() = ordinaryRwppRoomOptions

    /** Changes the AOI setting in the lobby of an exclusive room. */
    fun setAoiEnabled(enabled: Boolean) {
        throw UnsupportedOperationException("AOI hosting is unavailable")
    }

    /**
     * Updates extension-owned room rules on the authoritative host of an exclusive lobby.
     * The default implementation throws because a room without special rules has nowhere to store them.
     */
    fun updateRwppRules(transform: (RwppRoomRules) -> RwppRoomRules) {
        throw UnsupportedOperationException("This room does not support custom rules")
    }

    fun enableRcnRwppMode() {
        throw UnsupportedOperationException("RWPP relay hosting is unavailable")
    }

    val canConfigureScriptedInputLimit: Boolean get() = false

    /** Enables match-scoped input moderation before this client hosts a networked match. */
    fun setScriptedInputLimit(enabled: Boolean) {
        throw UnsupportedOperationException("Input moderation is unavailable")
    }

    @Deprecated("Use gameModes.replace(GameSpeedMode(multiplier)).")
    var gameSpeed: Float

    @Deprecated("Use gameModes.activate(MapTransformMode(id, transformer)).")
    var gameMapTransformer: ((XMLMap) -> Unit)?
    var option: RoomOption
    val advertisedRoomOptions: StateFlow<RoomOption> get() = defaultAdvertisedRoomOptions

    /** Advertises mod transfer to clients that subsequently join this lobby. */
    fun setModTransferEnabled(enabled: Boolean, allModsSize: Int = 0) {
        throw UnsupportedOperationException("Mod transfer hosting is unavailable")
    }
    val isConnecting: Boolean

    fun getPlayers(): List<Team>
    fun getAllPlayers(): Array<Team?>
    fun getPlayerByClient(client: Connection): Team? = getPlayers().firstOrNull {
        GameEngineAccess.connectionFor(it) === client
    }

    suspend fun roomDetails(): String

    fun sendChatMessage(message: String)
    fun sendSystemMessage(message: String)
    fun sendQuickGameCommand(command: String)

    fun pauseOrResumeGame(pause: Boolean)

    fun sendMessageToPlayer(player: Team?, title: String?, message: String, color: Int = -1)
    fun sendSurrender(player: Team)

    fun spawnUnit(player: Team, unitType: UnitTypeInterface, x: Float, y: Float, size: Int = 0)
    fun syncAllPlayer()

    fun addAI(count: Int = 1)
    fun applyRoomConfig(
        maxPlayerCount: Int,
        sharedControl: Boolean,
        startingCredits: Int,
        startingUnits: Int,
        fogMode: Int,
        aiDifficulty: Int,
        incomeMultiplier: Float,
        noNukes: Boolean,
        allowSpectators: Boolean,
        teamLock: Boolean,
        teamMode: TeamMode?,
    )

    fun remainingPlayersCount(): Int
    fun kickPlayer(player: Team)
    /** Monotonic identifier of the currently committed room session, or 0 when no session is committed. */
    val sessionToken: Long get() = 0L
    /** Identifier of the most recently submitted host/room startup attempt, or 0 when none. */
    val lastSubmittedSessionToken: Long get() = 0L
    /** Identifier of the currently pending host startup attempt, or 0 when none is pending. */
    val pendingSessionToken: Long get() = 0L
    /** True while a host/room creation transition is still preparing and has not yet committed. */
    val isSessionPending: Boolean get() = pendingSessionToken > 0L
    /** Identifier of the most recent failed host startup attempt, or 0 when cleared/succeeded. */
    val failedSessionToken: Long get() = 0L
    /** Commits a fresh local session token for direct save loads so GameScreen exits remain session-scoped. */
    fun claimLocalSession(): Long = sessionToken
    fun disconnect(reason: String = "excited")
    /** Asynchronously disconnects the room on [GameScope] (`GameMainDispatcher`). */
    fun disconnectAsync(reason: String = "excited") {
        GameScope.launch { disconnect(reason) }
    }
    /**
     * Cancels only the specific pending startup attempt [expectedPendingToken] without disturbing
     * newer transitions. Returns true if cancellation won before commit, or false if the attempt
     * had already committed or been superseded.
     */
    fun cancelPendingSession(expectedPendingToken: Long, reason: String = "cancelled"): Boolean {
        if (expectedPendingToken > 0L && expectedPendingToken == pendingSessionToken) {
            disconnectAsync(reason)
            return true
        }
        return false
    }
    /**
     * Asynchronously disconnects only if [expectedSessionToken] (> 0) still matches the committed
     * room session, without advancing generation or disturbing any replacement session.
     */
    fun disconnectIfSession(expectedSessionToken: Long, reason: String = "excited") {
        if (expectedSessionToken > 0L && expectedSessionToken == sessionToken) {
            disconnectAsync(reason)
        }
    }
    /**
     * Asynchronously cancels an active join or disconnects the committed session only if
     * [connection] still belongs to the active native transport.
     */
    fun disconnectIfConnection(connection: Connection?, reason: String = "excited") {
        if (connection != null) disconnectAsync(reason)
    }
    /** Serializes a host map selection with room lifecycle transitions for [expectedSessionToken]. */
    fun selectMapForSession(expectedSessionToken: Long, map: GameMap) {
        if (expectedSessionToken > 0L && expectedSessionToken == sessionToken) {
            selectedMap = map
        }
    }
    /**
     * Serializes readiness validation and host/proxy game start with room lifecycle transitions
     * for [expectedSessionToken].
     */
    fun startGameForSession(
        expectedSessionToken: Long,
        formatUnreadyMessage: (String) -> String = { "Unready players: $it" },
    ) {
        if (expectedSessionToken > 0L && expectedSessionToken == sessionToken) {
            if (isHostServer) {
                sendQuickGameCommand("-start")
            } else {
                startGame()
            }
        }
    }
    fun updateUI()
    fun startGame()
}

/** The network engine owns the team-to-connection lookup. */
private object GameEngineAccess {
    fun connectionFor(team: Team): Connection? =
        GameEngine.getInstance().networkEngine.getConnectionForTeam(team)
}

const val commandPrefix: String = "/"

/** Runtime bridge installed by the engine command runtime to intercept slash commands locally. */
object RoomCommandHooks {
    @Volatile
    var executeLocalInput: ((room: GameRoom, message: String, title: String) -> Boolean?)? = null
}

fun GameRoom.sendChatMessageOrCommand(message: String, title: String = "RWML") {
    val handler = RoomCommandHooks.executeLocalInput
    if (handler == null || handler(this, message, title) == null) sendChatMessage(message)
}
