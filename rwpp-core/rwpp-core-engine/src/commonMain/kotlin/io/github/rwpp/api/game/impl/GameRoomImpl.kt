/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.Connection
import com.corrodinggames.rts.gameFramework.network.GameSetup
import com.corrodinggames.rts.gameFramework.network.GameSetupMapType
import com.corrodinggames.rts.gameFramework.network.TeamLayout
import io.github.rwpp.api.ApiRuntime
import io.github.rwpp.api.aoi.api.i18n.AoiText
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import io.github.rwpp.api.State
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.command.CommandText
import io.github.rwpp.api.event.GameEventPublisher
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.GameRoom
import io.github.rwpp.api.game.GameState
import io.github.rwpp.api.game.RoomOption
import io.github.rwpp.api.game.RwppRoomRules
import io.github.rwpp.api.game.map.GameMap
import io.github.rwpp.api.game.map.MapEdges
import io.github.rwpp.api.game.map.NativeMapEdges
import io.github.rwpp.api.game.map.MapNames
import io.github.rwpp.api.game.map.NetworkMap
import io.github.rwpp.api.game.mode.GameModeSession
import io.github.rwpp.api.game.mode.ModeCapableRoom
import io.github.rwpp.api.game.mode.RoomFeatureSession
import io.github.rwpp.api.game.mode.GameModes
import io.github.rwpp.api.game.mode.GameSpeedMode
import io.github.rwpp.api.game.mode.MapTransformMode
import io.github.rwpp.api.game.mode.GameMode
import io.github.rwpp.api.game.mode.combinedRoomRules
import io.github.rwpp.api.game.mode.supportsVisibilityFiltering
import io.github.rwpp.api.game.team.TeamMode
import io.github.rwpp.api.map.XMLMap
import io.github.rwpp.api.net.packets.GamePacket
import io.github.rwpp.api.net.packets.ModTransferHost
import io.github.rwpp.api.net.sendPacketToClient
import io.github.rwpp.api.net.isRcnRoomQuery
import io.github.rwpp.api.util.Reflect
import kotlinx.coroutines.launch
import org.koin.core.annotation.Single
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import io.github.rwpp.api.game.RwppRoomOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared room behavior over the engine's network API.
 *
 * Server/proxy setup, map selection, room messages, and network commands use the native engine API.
 */
@Single(binds = [GameRoom::class])
class GameRoomImpl : GameRoom, ModeCapableRoom {
    private val engine get() = GameEngine.getInstance()
    private val network get() = engine.networkEngine
    private val setup get() = network.gameSetup
    private val game get() = appKoin.get<Game>()

    private fun updateSetup(change: (GameSetup) -> Unit) {
        when {
            network.isServer -> {
                val current = network.gameSetup
                change(current)
                setupRevision.incrementAndGet()
                network.applyChangedSetup(current)
            }

            network.proxyController -> {
                val pending = network.getChangeableSetup()
                change(pending)
                setupRevision.incrementAndGet()
                network.applyChangedSetup(pending)
            }
        }
    }

    override var maxPlayerCount: Int
        get() = Team.maxTeamId
        set(value) {
            if (isHost && maxPlayerCount != value) Team.setMaxTeamId(value, true)
        }

    override val isHost: Boolean get() = network.isServer
    override val isHostServer: Boolean get() = network.proxyController
    override val localPlayer: Team get() = network.localTeam ?: engine.playerTeam ?: Team.blankPlayer

    override var sharedControl: Boolean
        get() = setup.sharedControl
        set(value) = updateSetup { it.sharedControl = value }

    private data class SelectedMapCacheEntry(
        val sessionToken: Long,
        val catalogRevision: Long,
        val type: GameSetupMapType,
        val mapName: String?,
        val currentPath: String?,
        val map: GameMap,
    )

    @Volatile
    private var selectedMapCache: SelectedMapCacheEntry? = null

    private data class CommittedSessionSnapshot(
        val token: Long = 0L,
        val options: RwppRoomOptions = RwppRoomOptions(),
    )

    private val pendingStateLock = Any()
    private val cancelledPendingTokens = HashSet<Long>()

    @Volatile
    private var committedSessionSnapshot = CommittedSessionSnapshot()

    @Volatile
    private var lastSubmittedToken: Long = 0L

    @Volatile
    private var activePendingSessionToken: Long = 0L

    @Volatile
    private var lastFailedSessionToken: Long = 0L

    @Volatile
    private var screenTeardownBlocked = false

    override val sessionToken: Long get() = committedSessionSnapshot.token
    override val lastSubmittedSessionToken: Long get() = lastSubmittedToken
    override val pendingSessionToken: Long get() = activePendingSessionToken
    override val isSessionPending: Boolean get() = activePendingSessionToken > 0L
    override val failedSessionToken: Long get() = lastFailedSessionToken

    private val setupRevision = AtomicLong(0L)

    internal fun beginPendingSession(token: Long) = synchronized(pendingStateLock) {
        lastSubmittedToken = token
        activePendingSessionToken = token
        lastFailedSessionToken = 0L
    }

    internal fun markPendingSessionFailed(token: Long) = synchronized(pendingStateLock) {
        if (activePendingSessionToken == token) {
            lastFailedSessionToken = token
        }
    }

    internal fun endPendingSession(token: Long) = synchronized(pendingStateLock) {
        cancelledPendingTokens.remove(token)
        if (activePendingSessionToken == token) {
            activePendingSessionToken = 0L
        }
    }

    override fun claimLocalSession(): Long {
        val token = RoomSessionLifecycle.beginSession()
        commitSession(token, RwppRoomOptions())
        return token
    }

    internal suspend fun ensureScreenTeardownClear(): Boolean {
        if (!screenTeardownBlocked) return true
        val closed = GamePlatform.closeGameScreenAndAwait { true }
        if (closed) {
            screenTeardownBlocked = false
        }
        return closed
    }

    internal fun retireActiveSession() {
        val defaultOptions = RwppRoomOptions()
        synchronized(pendingStateLock) {
            committedSessionSnapshot = CommittedSessionSnapshot(0L, defaultOptions)
        }
        setupRevision.incrementAndGet()
        pendingProtectedStart?.cancel()
        pendingProtectedStart = null
        selectedMapCache = null
        setSessionRwppOptions(defaultOptions)
    }

    internal fun commitSession(token: Long, options: RwppRoomOptions? = null): Boolean {
        val effectiveOptions = options ?: roomOptions.value
        val wasExclusive: Boolean
        val committed = synchronized(pendingStateLock) {
            if (cancelledPendingTokens.remove(token)) {
                if (activePendingSessionToken == token) activePendingSessionToken = 0L
                return false
            }
            pendingProtectedStart?.cancel()
            pendingProtectedStart = null
            selectedMapCache = null
            wasExclusive = roomOptions.value.exclusive
            if (options != null) {
                roomOptions.value = effectiveOptions
                NativeMapEdges.edges = effectiveOptions.mapEdges
            }
            setupRevision.incrementAndGet()
            if (activePendingSessionToken == token) {
                activePendingSessionToken = 0L
            }
            committedSessionSnapshot = CommittedSessionSnapshot(token, effectiveOptions)
            true
        }
        if (!committed) return false
        if (options != null && !wasExclusive && effectiveOptions.exclusive && network.isServer && !network.gameStarted) {
            gameModes.applyDefaultModes()
        }
        return true
    }

    internal fun clearCommittedSession(expectedToken: Long) {
        if (committedSessionSnapshot.token == expectedToken) {
            retireActiveSession()
        }
    }

    override val randomSeed: Int get() = setup.randomSeed
    override val mapType: GameSetupMapType get() = setup.mapType ?: GameSetupMapType.skirmishMap

    override var selectedMap: GameMap
        get() {
            val type = setup.mapType ?: GameSetupMapType.skirmishMap
            val currentPath = network.currentGameMapPath
            val configuredName = setup.mapName
            val activeSession = committedSessionSnapshot.token
            val catalogRev = (game as? GameImpl)?.currentMapCatalogRevision() ?: 0L
            selectedMapCache?.takeIf {
                it.sessionToken == activeSession &&
                    it.catalogRevision == catalogRev &&
                    it.type == type &&
                    it.mapName == configuredName &&
                    it.currentPath == currentPath
            }?.let { return it.map }
            // A received setup is authoritative even when that map is unavailable locally.
            val resolved = game.resolveSetupMap(type, configuredName, currentPath)
            if (resolved !is NetworkMap && committedSessionSnapshot.token == activeSession) {
                val postCatalogRev = (game as? GameImpl)?.currentMapCatalogRevision() ?: 0L
                if (postCatalogRev == catalogRev) {
                    selectedMapCache = SelectedMapCacheEntry(
                        activeSession, catalogRev, type, configuredName, currentPath, resolved
                    )
                }
            }
            return resolved
        }
        set(value) {
            if (!isHost && !isHostServer) return
            val configuredName = value.mapName + value.getMapSuffix()
            val previousGenerated = generatedSelection
            val previousPath = network.currentGameMapPath
            val previousMapName = network.mapName
            val previousSetupType = setup.mapType
            val previousSetupName = setup.mapName
            try {
                restoreGeneratedMapSelection()
                updateSetup {
                    it.mapType = value.mapType
                    it.mapName = configuredName
                    network.currentGameMapPath = value.enginePath
                    val catalogRev = (game as? GameImpl)?.currentMapCatalogRevision() ?: 0L
                    selectedMapCache = if (value !is NetworkMap) {
                        SelectedMapCacheEntry(
                            committedSessionSnapshot.token, catalogRev, value.mapType, configuredName, value.enginePath, value
                        )
                    } else {
                        null
                    }
                }
            } catch (failure: Throwable) {
                generatedSelection = previousGenerated
                network.currentGameMapPath = previousPath
                network.mapName = previousMapName
                if (network.isServer) {
                    setup.mapType = previousSetupType
                    setup.mapName = previousSetupName
                }
                selectedMapCache = null
                throw failure
            }
        }

    override var displayMapName: String
        get() = MapNames.getPrettyMapName(setup.mapName)
        set(value) = updateSetup { it.mapName = value }

    override var startingCredits: Int
        get() = setup.startingCredits
        set(value) = updateSetup { it.startingCredits = value }

    override var startingUnits: Int
        get() = setup.startingUnits
        set(value) = updateSetup { it.startingUnits = value }

    override var fogMode: Int
        get() = setup.fogMode
        set(value) = updateSetup { it.fogMode = value }

    override var revealedMap: Boolean
        get() = setup.revealedMap
        set(value) = updateSetup { it.revealedMap = value }

    override var aiDifficulty: Int
        get() = setup.aiDifficulty
        set(value) = updateSetup { it.aiDifficulty = value }

    override var incomeMultiplier: Float
        get() = setup.incomeMultiplier
        set(value) = updateSetup { it.incomeMultiplier = value }

    override var noNukes: Boolean
        get() = setup.noNukes
        set(value) = updateSetup { it.noNukes = value }

    override var allowSpectators: Boolean
        get() = setup.allowSpectators
        set(value) = updateSetup { it.allowSpectators = value }

    override var lockedRoom: Boolean
        get() = setup.lockedRoom
        set(value) {
            updateSetup { it.lockedRoom = value }
            if (isHost && value) sendSystemMessage("Room has been locked. Players can no longer join.")
        }

    override var teamLock: Boolean
        get() = setup.teamsLocked
        set(value) = updateSetup { it.teamsLocked = value }

    override var teamMode: TeamMode? = null
    override val gameModes: GameModeSession = appKoin.get<GameModes>().newSession(this).also {
        ApiRuntime.extensionContext.own(it)
    }

    override val features = RoomFeatureSession(this)

    private val roomOptions = MutableStateFlow(RwppRoomOptions())
    override val rwppOptions = roomOptions.asStateFlow()

    internal fun setSessionRwppOptions(options: RwppRoomOptions) {
        val wasExclusive = roomOptions.value.exclusive
        roomOptions.value = options
        val currentSnapshot = committedSessionSnapshot
        if (currentSnapshot.token != 0L) {
            committedSessionSnapshot = currentSnapshot.copy(options = options)
        }
        NativeMapEdges.edges = options.mapEdges
        if (!wasExclusive && options.exclusive && network.isServer && !network.gameStarted) {
            gameModes.applyDefaultModes()
        }
    }

    override fun onActiveModesChanged(modes: List<GameMode>) = updateSpecialRoomRules(modes)

    internal fun updateSpecialRoomRules(active: List<GameMode>) {
        val options = roomOptions.value
        if (!network.isServer) return
        if (options.exclusive) {
            // Mode-derived rules must not erase extension-owned fields set through updateRwppRules.
            val previous = options.rules
            val rules = combinedRoomRules(active).copy(
                diplomacyEnabled = previous.diplomacyEnabled,
                alliancesEnabled = previous.alliancesEnabled,
                allianceDissolveEnabled = previous.allianceDissolveEnabled,
                teamCapMode = previous.teamCapMode,
                teamCapTeams = previous.teamCapTeams,
                teamIncomeNumerator = previous.teamIncomeNumerator,
                teamIncomeDenominator = previous.teamIncomeDenominator,
                vassalEconomyGapPercent = previous.vassalEconomyGapPercent,
            )
            if (options.rules != rules) setSessionRwppOptions(options.copy(rules = rules))
        }
        RwppRoomProtocol.broadcastOptions(network)
    }

    override fun updateRwppRules(transform: (RwppRoomRules) -> RwppRoomRules) {
        check(network.isServer && !network.gameStarted) { "Only the room host can change rules before the match starts" }
        val options = roomOptions.value
        check(options.exclusive) { "Custom rules require an RWPP exclusive room" }
        val next = transform(options.rules)
        if (next == options.rules) return
        setSessionRwppOptions(options.copy(rules = next))
        RwppRoomProtocol.broadcastOptions(network)
    }

    override fun connectMapEdges(edges: MapEdges): AutoCloseable {
        val options = roomOptions.value
        check(isHost && options.exclusive && !network.gameStarted)
        // AOI filtering cannot see the far side of a seam, so the two options are exclusive.
        check(!options.aoiEnabled) { AoiText.text("veil.nativeRoom.connectedMapConflict") }
        check(edges != MapEdges.Closed && options.mapEdges == MapEdges.Closed)
        setSessionRwppOptions(options.copy(mapEdges = edges))
        return AutoCloseable {
            val current = roomOptions.value
            if (current.mapEdges == edges) {
                setSessionRwppOptions(current.copy(mapEdges = MapEdges.Closed))
            }
        }
    }

    override fun setAoiEnabled(enabled: Boolean) {
        check(network.isServer && network.networked && !network.singlePlayerServer && !network.gameStarted) {
            "Only the room host can change AOI before the match starts"
        }
        val options = roomOptions.value
        check(options.exclusive) { "AOI requires an RWPP exclusive room" }
        check(!enabled || options.mapEdges == MapEdges.Closed) {
            AoiText.text("veil.nativeRoom.connectedMapConflict")
        }
        if (options.aoiEnabled == enabled) return
        if (enabled) validateVisibilityRules()
        pendingProtectedStart?.cancel()
        setSessionRwppOptions(options.copy(aoiEnabled = enabled))
        RwppRoomProtocol.broadcastOptions(network)
    }

    override fun enableRcnRwppMode() {
        check(network.networked && network.isServer && network.usingRelayServer && !network.gameStarted &&
            io.github.rwpp.api.net.rcnRoomCode(network.relayServerAddress) != null)
        val options = roomOptions.value
        if (options.exclusive) return
        setSessionRwppOptions(options.copy(exclusive = true))
        RwppRoomProtocol.negotiateRelayPeers(network)
    }

    override val canConfigureScriptedInputLimit: Boolean
        get() = network.isServer && network.networked && !network.singlePlayerServer && !network.gameStarted

    override fun setScriptedInputLimit(enabled: Boolean) {
        check(canConfigureScriptedInputLimit) {
            "Only the room host can change input moderation before the match starts"
        }
        val options = roomOptions.value
        if (options.limitScriptedInput == enabled) return
        setSessionRwppOptions(options.copy(limitScriptedInput = enabled))
        RwppRoomProtocol.broadcastOptions(network)
    }

    private fun validateVisibilityRules() {
        check(!network.modsEnabled || (engine.modManager.enabledMods.isEmpty() && !ProtectedSessionBridge.current.hasMods(network))) {
            AoiText.text("veil.nativeRoom.visibilityVanillaOnly")
        }
        check(gameModes.activeModes.all { it.supportsVisibilityFiltering() }) {
            AoiText.text("veil.nativeRoom.visibilitySkirmishOnly")
        }
    }

    fun validateVisibilityStart() {
        validateVisibilityRules()
        check(setup.mapType != GameSetupMapType.savedGame) { AoiText.text("veil.nativeRoom.savedGamesUnsupported") }
        ProtectedSessionBridge.current.validateVisibilityMap(selectedMap.openInputStream())
    }

    @Deprecated("Use gameModes.replace(GameSpeedMode(multiplier)).")
    override var gameSpeed: Float
        get() = (gameModes.activeModes.firstOrNull { it.id == GameSpeedMode.ID } as? GameSpeedMode)?.multiplier ?: 1f
        set(value) {
            if (value == 1f) gameModes.deactivate(GameSpeedMode.ID)
            else gameModes.replace(GameSpeedMode(value))
        }

    @Deprecated("Use gameModes.activate(MapTransformMode(id, transformer)).")
    override var gameMapTransformer: ((XMLMap) -> Unit)?
        get() = gameModes.activeModes.filterIsInstance<MapTransformMode>()
            .firstOrNull { it.id == MapTransformMode.LEGACY_ID }?.transformer
        set(value) {
            if (value == null) gameModes.deactivate(MapTransformMode.LEGACY_ID)
            else gameModes.replace(MapTransformMode(MapTransformMode.LEGACY_ID, transformer = value))
        }

    private val advertisedOptions = MutableStateFlow(RoomOption())
    override val advertisedRoomOptions = advertisedOptions.asStateFlow()
    override var option: RoomOption
        get() = withoutRelayModTransfer(advertisedOptions.value)
        set(value) { advertisedOptions.value = withoutRelayModTransfer(value) }

    private fun withoutRelayModTransfer(value: RoomOption): RoomOption =
        if (value.canTransferMod && (network.usingRelayServer || NativeGameLifecycle.isRcnConnection() ||
                isRcnRoomQuery(network.queryString))) {
            value.copy(canTransferMod = false, allModsSize = 0)
        } else value

    override fun setModTransferEnabled(enabled: Boolean, allModsSize: Int) {
        val options = rwppOptions.value
        check(network.isServer && network.networked && !network.singlePlayerServer && !network.usingRelayServer &&
                !network.gameStarted && options.exclusive) { CommandText.text("rwpp.room.modTransfer.hostOnly") }
        if (option.canTransferMod == enabled) return
        if (enabled) {
            check(network.modsEnabled) { CommandText.text("rwpp.room.modTransfer.unavailable") }
            require(allModsSize in 0..ModTransferHost.MAX_ROOM_MOD_BYTES)
        } else {
            check(!ModTransferHost.hasPendingTransfers(getPlayers())) { CommandText.text("rwpp.room.modTransfer.active") }
        }
        option = option.copy(canTransferMod = enabled, allModsSize = if (enabled) allModsSize else 0)
    }
    override val isConnecting: Boolean
        get() = network.networked && !network.isServer && network.localTeam == null

    private var pendingProtectedStart: Job? = null
    private var generatedMapIndex = 0

    private data class GeneratedMapSelection(
        val type: GameSetupMapType,
        val name: String?,
        val path: String?,
        val nativeMapName: String?,
        val generatedPath: String,
    )

    private var generatedSelection: GeneratedMapSelection? = null
    private val generatedMaps = mutableListOf<File>()

    override fun getPlayers(): List<Team> =
        Team.getTeamsIncludingSpectators(true).filterIsInstance<Team>()

    override fun getAllPlayers(): Array<Team?> =
        Array(Team.totalTeamSlots) { Team.getTeam(it) }

    override suspend fun roomDetails(): String = network.getGameInfoText()
    override fun sendChatMessage(message: String) = network.sendChatMessage(message)
    override fun sendSystemMessage(message: String) = network.sendSystemMessage(message)
    override fun sendQuickGameCommand(command: String) = network.sendChatCommand(command)

    override fun pauseOrResumeGame(pause: Boolean) {
        if (game.state.multiplayer) {
            when {
                isHost -> network.setGamePaused(pause)
                isHostServer -> if (network.gamePaused != pause) network.sendChatCommand(if (pause) "-pause" else "-unpause")
            }
        } else {
            engine.gamePaused = pause
            engine.paused = pause
            network.gamePaused = pause
        }
    }

    override fun sendMessageToPlayer(player: Team?, title: String?, message: String, color: Int) {
        if (player != null && player != localPlayer) {
            network.getConnectionForTeam(player)?.sendPacketToClient(GamePacket.getChatPacket(title, message, color))
        } else {
            Reflect.call(
                network,
                "receiveChatMessage",
                listOf(Connection::class, Int::class, String::class, String::class),
                listOf(null, color, title, message),
            )
        }
    }

    override fun sendSurrender(player: Team) {
        if (!isHost) return
        if (roomOptions.value.rules.surrenderDisabled) {
            network.sendCommandError(CommandText.text("rwpp.room.rules.surrenderDisabled"), null)
            return
        }
        Reflect.reifiedSet<Team>(player, "surrenderVoted", true)
        val command = engine.commandController.createCommand().apply {
            team = player
            hasSystemAction = true
            systemActionId = 100
        }
        network.queueCommand(command)
    }

    override fun spawnUnit(player: Team, unitType: UnitTypeInterface, x: Float, y: Float, size: Int) {
        if (!isHost) return
        val command = engine.commandController.createCommand().apply {
            team = player
            hasSystemAction = true
            systemActionId = 5
            setBuildWaypoint(x, y, unitType, size)
        }
        network.queueCommand(command)
    }

    override fun syncAllPlayer() {
        if (isHost) GameScope.launch { network.sendResyncSave(false, false, true) }
    }

    override fun addAI(count: Int) {
        repeat(count.coerceAtLeast(0)) {
            if (isHost) {
                if (Team.findFreeTeamId() != -1) network.addAIToGame()
            } else if (isHostServer) {
                sendQuickGameCommand("-addai")
            }
        }
        if (isHost) updateUI()
    }

    override fun applyRoomConfig(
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
    ) {
        if (isHost || isHostServer) {
            this.maxPlayerCount = maxPlayerCount
            updateSetup {
                it.sharedControl = sharedControl
                it.startingCredits = startingCredits
                it.startingUnits = startingUnits
                it.fogMode = fogMode
                it.aiDifficulty = aiDifficulty
                it.incomeMultiplier = incomeMultiplier
                it.noNukes = noNukes
                it.allowSpectators = allowSpectators
                it.teamsLocked = teamLock
            }
        }
        if (this.teamMode != teamMode) {
            this.teamMode = teamMode
            when (teamMode?.name) {
                "2t" -> network.overrideTeamLayout(TeamLayout.layout_2sides)
                "3t" -> network.overrideTeamLayout(TeamLayout.layout_3sides)
                "FFA" -> network.overrideTeamLayout(TeamLayout.layout_ffa)
                "spectators" -> network.overrideTeamLayout(TeamLayout.layout_spectators)
                null -> Unit
                else -> teamMode.onInit(this)
            }
        }
        updateUI()
    }

    override fun remainingPlayersCount(): Int = Team.countRemainingPlayers()

    override fun kickPlayer(player: Team) {
        if (isHost) network.kickTeamAndAttachedPlayer(player)
    }

    internal fun resetRuntimeState() {
        pendingProtectedStart?.cancel()
        pendingProtectedStart = null
        option = RoomOption()
        setSessionRwppOptions(RwppRoomOptions())
        try {
            gameModes.clear()
        } finally {
            selectedMapCache = null
            restoreGeneratedMapSelection()
            generatedMaps.forEach { it.delete() }
            generatedMaps.clear()
            teamMode = null
        }
    }

    /** Restore the lobby source, so a second match does not transform an already transformed map. */
    internal fun restoreGeneratedMapSelection() {
        val original = generatedSelection ?: return
        generatedSelection = null
        if (network.currentGameMapPath == original.generatedPath || setup.mapName == original.generatedPath) {
            updateSetup {
                it.mapType = original.type
                it.mapName = original.name
            }
            network.currentGameMapPath = original.path
            network.mapName = original.nativeMapName
        }
    }

    override fun disconnect(reason: String) {
        disconnectUnscopedAsync(reason)
    }

    override fun disconnectAsync(reason: String) {
        disconnectUnscopedAsync(reason)
    }

    override fun cancelPendingSession(expectedPendingToken: Long, reason: String): Boolean {
        if (expectedPendingToken <= 0L) return false
        // Atomically check pending state against commitSession(): if expectedPendingToken already
        // committed or was superseded, this is a no-op and returns false so the caller keeps the committed room open.
        val cancelled = synchronized(pendingStateLock) {
            if (activePendingSessionToken != expectedPendingToken) return false
            activePendingSessionToken = 0L
            cancelledPendingTokens.add(expectedPendingToken)
            true
        }
        if (cancelled) {
            RoomSessionLifecycle.cancelIfCurrent(expectedPendingToken)
        }
        return cancelled
    }

    override fun disconnectIfSession(expectedSessionToken: Long, reason: String) {
        if (expectedSessionToken <= 0L) return
        val wasConnecting = isConnecting
        val wasInGame = game.state.state == State.Playing || game.state.state == State.Paused
        RoomSessionLifecycle.submitScopedAction {
            val matched = onMain {
                if (committedSessionSnapshot.token != expectedSessionToken) return@onMain false
                retireActiveSession()
                engine.interfaceEngine.pauseMenuOpen = false
                true
            }
            if (!matched) return@submitScopedAction
            // Do NOT advance startup generation here: a replacement transition may already be
            // queued behind this scoped leave and must remain current once teardown completes.
            performDisconnectTeardown(
                resetMenuIfNoReplacement = { RoomSessionLifecycle.isCurrent(expectedSessionToken) },
                wasConnecting = wasConnecting,
                wasInGame = wasInGame,
                reason = reason,
            )
        }
    }

    override fun disconnectIfConnection(connection: Connection?, reason: String) {
        if (connection == null) return
        if (GamePlatform.cancelJoinIfConnection(connection)) return
        val wasConnecting = isConnecting
        val wasInGame = game.state.state == State.Playing || game.state.state == State.Paused
        RoomSessionLifecycle.submitScopedAction {
            val matchedToken = onMain {
                val activeToken = committedSessionSnapshot.token
                if (activeToken == 0L || !network.connections.contains(connection)) return@onMain 0L
                retireActiveSession()
                engine.interfaceEngine.pauseMenuOpen = false
                activeToken
            }
            if (matchedToken == 0L) return@submitScopedAction
            performDisconnectTeardown(
                resetMenuIfNoReplacement = { RoomSessionLifecycle.isCurrent(matchedToken) },
                wasConnecting = wasConnecting,
                wasInGame = wasInGame,
                reason = reason,
            )
        }
    }

    override fun selectMapForSession(expectedSessionToken: Long, map: GameMap) {
        if (expectedSessionToken <= 0L) return
        RoomSessionLifecycle.submitScopedAction {
            onMain {
                if (committedSessionSnapshot.token == expectedSessionToken && (isHost || isHostServer)) {
                    selectedMap = map
                }
            }
        }
    }

    override fun startGameForSession(
        expectedSessionToken: Long,
        formatUnreadyMessage: (String) -> String,
    ) {
        if (expectedSessionToken <= 0L) return
        RoomSessionLifecycle.submitScopedAction {
            onMain {
                if (committedSessionSnapshot.token != expectedSessionToken || (!isHost && !isHostServer)) {
                    return@onMain
                }
                val unpreparedPlayers = getPlayers().filterNot(ModTransferHost::isReady)
                if (unpreparedPlayers.isNotEmpty()) {
                    sendSystemMessage(
                        formatUnreadyMessage(unpreparedPlayers.joinToString(", ") { it.name.orEmpty() })
                    )
                } else if (isHostServer) {
                    sendQuickGameCommand("-start")
                } else {
                    startGame()
                }
            }
        }
    }

    private fun disconnectUnscopedAsync(reason: String) {
        val wasConnecting = isConnecting
        val wasInGame = game.state.state == State.Playing || game.state.state == State.Paused
        RoomSessionLifecycle.submitTransition { token, _ ->
            onMain {
                retireActiveSession()
                engine.interfaceEngine.pauseMenuOpen = false
            }
            performDisconnectTeardown(
                resetMenuIfNoReplacement = { RoomSessionLifecycle.isCurrent(token) },
                wasConnecting = wasConnecting,
                wasInGame = wasInGame,
                reason = reason,
            )
        }
    }

    private suspend fun RoomSessionCoordinator.TransitionScope.performDisconnectTeardown(
        resetMenuIfNoReplacement: () -> Boolean,
        wasConnecting: Boolean,
        wasInGame: Boolean,
        reason: String,
    ) {
        try {
            onIo {
                network.disconnect(reason)
            }
        } finally {
            onMain {
                engine.interfaceEngine.pauseMenuOpen = false
                if (wasConnecting && resetMenuIfNoReplacement()) {
                    game.state = GameState()
                    GameEventPublisher.stateChanged(State.Menu)
                }
            }
            if (wasInGame) {
                // Required render-thread teardown for the departing match must complete before
                // any queued subsequent transition can start.
                var closed = GamePlatform.closeGameScreenAndAwait { true }
                if (!closed) {
                    io.github.rwpp.api.logging.logger().warn(
                        "Game screen close did not complete on first attempt; retrying while holding teardown slot"
                    )
                    closed = GamePlatform.closeGameScreenAndAwait { true }
                }
                if (closed) {
                    screenTeardownBlocked = false
                } else {
                    screenTeardownBlocked = true
                    io.github.rwpp.api.logging.logger().error(
                        "Game screen close failed after retry; blocking subsequent gameplay launches until recovered"
                    )
                }
            }
        }
    }

    override fun updateUI() {
        if (!network.isServer || GameEngine.isDedicatedServerPlatform) return
        network.updateAIDifficulty()
        network.markPlayerListDirty()
        network.sendServerInfoToAll()
        network.updateTeamStatuses()
        network.networkCallbacks?.onBattleroomUIUpdate()
    }

    override fun startGame() {
        if (!isHost) {
            if (isHostServer) network.sendChatCommand("-start")
            return
        }
        if (pendingProtectedStart != null) return
        val sessionSnapshot = committedSessionSnapshot
        val options = sessionSnapshot.options
        check(getPlayers().all(ModTransferHost::isReady)) {
            "Cannot start while players are downloading mods"
        }
        restoreGeneratedMapSelection()
        val source = selectedMap
        var selectedPath = source.enginePath
        var generatedFile: File? = null
        try {
            val transformsMap = gameModes.hasMapTransformers
            if (transformsMap) {
                require(source.mapType != GameSetupMapType.savedGame) { "GameMode map transforms require a TMX map, not a saved game." }
            }
            val modeMap = if (gameModes.needsMapInspection && source.mapType != GameSetupMapType.savedGame) {
                source.openInputStream().use(::XMLMap).also(gameModes::transform)
            } else null
            if (transformsMap && modeMap != null) {
                val path =
                    "${GamePlatform.generatedMapDirectory}/generated_${generatedMapIndex++}_${System.nanoTime()}.tmx"
                generatedFile = File(path)
                val file = modeMap.saveToFile(path)
                generatedMaps.add(file)
                generatedSelection = GeneratedMapSelection(
                    setup.mapType, setup.mapName,
                    network.currentGameMapPath, network.mapName, path
                )
                network.currentGameMapPath = path
                selectedPath = path
                updateSetup {
                    it.mapType = GameSetupMapType.customMap
                    it.mapName = path
                }
                updateUI()
            }
            // Native gameplay consumes mapName; currentGameMapPath is only the lobby cache.
            network.currentGameMapPath = selectedPath
            network.mapName = if (setup.mapType == GameSetupMapType.savedGame) null else selectedPath
            if (options.aoiEnabled) {
                runCatching { validateVisibilityStart() }.onFailure {
                    sendSystemMessage(it.message ?: AoiText.text("veil.nativeRoom.visibilitySkirmishOnly"))
                    restoreGeneratedMapSelection()
                    generatedFile?.let { file -> file.delete(); generatedMaps.remove(file) }
                    return
                }
            }
            val protectedTerrain = options.aoiEnabled && setup.mapType == GameSetupMapType.customMap
            val protectedMods = options.aoiEnabled && ProtectedSessionBridge.current.hasMods(network)
            val needsPeerSync = options.hybridSync &&
                !ProtectedSessionBridge.current.peersNegotiated(network, options.aoiEnabled)
            if (options.hybridSync && (needsPeerSync || protectedTerrain || protectedMods)) {
                val hostNetwork = network
                val expectedSetupRevision = setupRevision.get()
                val expectedSetupType = setup.mapType
                val expectedSetupName = setup.mapName
                val expectedPeerConnections = getPlayers().map { it.teamId to network.getConnectionForTeam(it) }.toSet()
                val mapPath = selectedPath
                val expectedMapName = network.mapName
                val originalPath = source.enginePath
                val modeSnapshot = gameModes.activeModes
                val job = GameScope.launch(start = CoroutineStart.LAZY) {
                    var started = false
                    var stage = 0 // 0 = peerSync, 1 = modCatalog, 2 = terrain
                    try {
                        ProtectedSessionBridge.current.preparePeerSync(hostNetwork, options.aoiEnabled)
                        if (protectedMods) {
                            stage = 1
                            ProtectedSessionBridge.current.prepareUnitCatalog(hostNetwork)
                        }
                        if (protectedTerrain) {
                            stage = 2
                            ProtectedSessionBridge.current.prepareRoomMap(hostNetwork, originalPath) { generatedFile?.inputStream() ?: source.openInputStream() }
                        }
                        check(committedSessionSnapshot == sessionSnapshot &&
                            (sessionSnapshot.token == 0L || RoomSessionLifecycle.isCurrent(sessionSnapshot.token)) &&
                            setupRevision.get() == expectedSetupRevision &&
                            setup.mapType == expectedSetupType &&
                            setup.mapName == expectedSetupName &&
                            hostNetwork === network && network.currentGameMapPath == mapPath && network.mapName == expectedMapName &&
                            gameModes.activeModes == modeSnapshot && rwppOptions.value == options &&
                            getPlayers().map { it.teamId to network.getConnectionForTeam(it) }.toSet() == expectedPeerConnections &&
                            getPlayers().all(ModTransferHost::isReady)
                        ) {
                            "The map or room settings changed during preparation"
                        }
                        hostNetwork.startGame()
                        started = hostNetwork.gameStarted
                    } catch (failure: TimeoutCancellationException) {
                        val key = when (stage) {
                            1 -> "veil.nativeRoom.modCatalogTimeout"
                            2 -> "veil.nativeRoom.terrainTimeout"
                            else -> "veil.nativeRoom.syncNotReady"
                        }
                        sendSystemMessage(AoiText.text(key))
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        val message = when (stage) {
                            1 -> AoiText.text("veil.nativeRoom.modCatalogFailure", failure.message)
                            2 -> AoiText.text("veil.nativeRoom.terrainFailure", failure.message)
                            else -> failure.message?.takeIf(String::isNotBlank) ?: AoiText.text("veil.nativeRoom.syncNotReady")
                        }
                        sendSystemMessage(message)
                    } finally {
                        if (pendingProtectedStart === currentCoroutineContext()[Job]) {
                            pendingProtectedStart = null
                            if (!started) {
                                ProtectedSessionBridge.current.resetRoomMaps()
                                ProtectedSessionBridge.current.clearHostUnitCatalog()
                                if (generatedSelection?.generatedPath == mapPath) restoreGeneratedMapSelection()
                                generatedFile?.let { it.delete(); generatedMaps.remove(it) }
                            }
                        }
                    }
                }
                pendingProtectedStart = job
                job.start()
            } else network.startGame()
        } catch (failure: Throwable) {
            restoreGeneratedMapSelection()
            generatedFile?.let { file -> file.delete(); generatedMaps.remove(file) }
            throw failure
        }
    }
}
