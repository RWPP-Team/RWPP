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
                network.applyChangedSetup(current)
            }

            network.proxyController -> {
                val pending = network.getChangeableSetup()
                change(pending)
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

    override val randomSeed: Int get() = setup.randomSeed
    override val mapType: GameSetupMapType get() = setup.mapType

    override var selectedMap: GameMap
        get() {
            val currentPath = network.currentGameMapPath
            val configuredName = setup.mapName
            // A received setup is authoritative even when that map is unavailable locally.
            return game.resolveSetupMap(setup.mapType, configuredName, currentPath)
        }
        set(value) {
            if (!isHost && !isHostServer) return
            restoreGeneratedMapSelection()
            updateSetup {
                it.mapType = value.mapType
                it.mapName = value.mapName + value.getMapSuffix()
            }
            network.currentGameMapPath = value.enginePath
            updateUI()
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
        val wasConnecting = isConnecting
        network.disconnect(reason)
        if (wasConnecting) {
            game.state = GameState()
            GameEventPublisher.stateChanged(State.Menu)
        }
        engine.interfaceEngine.pauseMenuOpen = false
        GamePlatform.closeGameScreen()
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
        val options = rwppOptions.value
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
            val protectedMods = options.hybridSync && ProtectedSessionBridge.current.hasMods(network)
            if (options.hybridSync && (protectedTerrain || protectedMods)) {
                val hostNetwork = network
                val mapPath = selectedPath
                val originalPath = source.enginePath
                val modeSnapshot = gameModes.activeModes
                val job = GameScope.launch(start = CoroutineStart.LAZY) {
                    var started = false
                    var preparingMods = protectedMods
                    try {
                        ProtectedSessionBridge.current.prepareUnitCatalog(hostNetwork)
                        preparingMods = false
                        if (protectedTerrain) {
                            ProtectedSessionBridge.current.prepareRoomMap(hostNetwork, originalPath) { generatedFile?.inputStream() ?: source.openInputStream() }
                        }
                        check(hostNetwork === network && network.currentGameMapPath == mapPath && network.mapName == mapPath &&
                            gameModes.activeModes == modeSnapshot && rwppOptions.value == options &&
                            getPlayers().all(ModTransferHost::isReady)
                        ) {
                            "The map or room settings changed during preparation"
                        }
                        hostNetwork.startGame()
                        started = hostNetwork.gameStarted
                    } catch (failure: TimeoutCancellationException) {
                        sendSystemMessage(AoiText.text(if (preparingMods) "veil.nativeRoom.modCatalogTimeout" else "veil.nativeRoom.terrainTimeout"))
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        sendSystemMessage(AoiText.text(if (preparingMods) "veil.nativeRoom.modCatalogFailure" else "veil.nativeRoom.terrainFailure", failure.message))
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
