/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.ai.AI
import com.corrodinggames.rts.game.units.UnitType
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.network.GameSetupMapType
import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.State
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.GameEventPublisher
import io.github.rwpp.api.game.*
import io.github.rwpp.api.game.map.GameMap
import io.github.rwpp.api.game.map.Mission
import io.github.rwpp.api.game.map.MissionType
import io.github.rwpp.api.game.map.NetworkMap
import io.github.rwpp.api.game.map.Replay
import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.world.GameWorld
import io.github.rwpp.api.game.world.GameWorlds
import io.github.rwpp.api.gameVersion
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.net.HostedRoomSnapshot
import io.github.rwpp.api.net.rcnRoomCode
import io.github.rwpp.api.net.Net
import io.github.rwpp.api.net.RoomListProtocol
import io.github.rwpp.api.net.RoomPublicationStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import org.koin.core.annotation.Single
import java.util.concurrent.atomic.AtomicLong

/** The shared game service. Native file and screen operations are implemented by the API source sets. */
@Single(binds = [Game::class])
class GameImpl(
    override val gameRoom: GameRoom,
    override val world: GameWorld,
) : Game {
    init {
        GameWorlds.register(world)
    }
    override var state: GameState = GameState()
    private val publicationStatus = MutableStateFlow<RoomPublicationStatus?>(null)
    override val roomPublicationStatus: Flow<RoomPublicationStatus?> get() = publicationStatus
    private val hostSequence = AtomicLong()
    private val publicationLock = Any()
    @Volatile private var publicationJob: Job? = null

    private data class SetupMapLookupKey(
        val type: GameSetupMapType,
        val mapName: String?,
        val currentMapPath: String?,
    )

    private var missionsCache: List<Mission>? = null
    private var mapsCache: List<GameMap>? = null
    private var mapsByType: Map<GameSetupMapType, List<GameMap>> = emptyMap()
    private var mapsLookupIndex: RoomMapCatalogIndex? = null
    private val directSetupMapCache = LinkedHashMap<SetupMapLookupKey, GameMap>(16, 0.75f, true)
    private var replaysCache: List<Replay>? = null
    private val catalogLock = Any()
    private var mapCatalogGeneration = 0L
    private var replayCatalogGeneration = 0L

    /** The latest answer provided by the game's native question dialog. */
    override var questionAnswer: String? = null
        private set

    override suspend fun load(context: LoadingContext) {
        context.message("Preparing game interface…")
        GamePlatform.initializeMap()
    }

    override fun startNewMissionGame(difficulty: Int, mission: Mission) {
        stopRoomPublication()
        val path = "maps/${mission.type.pathName()}/${mission.mapName}${mission.getMapSuffix()}"
        RoomSessionLifecycle.submitTransition { token, isCurrent ->
            if (!isCurrent()) return@submitTransition
            val roomImpl = gameRoom as? GameRoomImpl
            if (roomImpl != null && !roomImpl.ensureScreenTeardownClear()) {
                logger().error("Cannot start mission ${mission.name}: prior game screen teardown did not finish")
                return@submitTransition
            }
            onMain { roomImpl?.retireActiveSession() }
            onIo {
                GameEngine.getInstance().networkEngine.disconnect("starting singleplayer")
            }
            var supersededAfterLoad = false
            onMain {
                if (!isCurrent()) return@onMain
                val engine = GameEngine.getInstance()
                val previousMap = engine.map
                try {
                    engine.alertText = null
                    state.multiplayer = false
                    state.replay = false
                    state.sandbox = false
                    engine.settings.aiDifficulty = difficulty
                    val completed = commitLocalSessionForLoad(
                        commit = { roomImpl?.commitSession(token, RwppRoomOptions()) != false },
                        clear = { roomImpl?.clearCommittedSession(token) },
                        load = {
                            GamePlatform.loadMission(path, sandbox = false)
                            val loadedMap = engine.map
                            check(
                                loadedMap != null &&
                                    loadedMap.groundLayer != null &&
                                    (loadedMap !== previousMap || engine.currentMapPath == path)
                            ) {
                                engine.alertText?.takeIf(String::isNotBlank) ?: "Failed to load map: ${mission.name}"
                            }
                            true
                        },
                        succeeded = { it },
                    ) ?: return@onMain
                    if (!completed) return@onMain
                    if (!isCurrent()) {
                        supersededAfterLoad = true
                        return@onMain
                    }
                    state.state = State.Playing
                    GamePlatform.openGameScreenIf { isCurrent() && roomImpl?.sessionToken == token }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    logger().error("Could not start mission ${mission.name}", failure)
                    if (isCurrent()) {
                        state.state = State.Menu
                        runCatching {
                            engine.showMessageBox(
                                "Failed to start game",
                                failure.message?.takeIf(String::isNotBlank) ?: failure.javaClass.simpleName,
                            )
                        }
                    }
                }
            }
            if (supersededAfterLoad) {
                onIo { GameEngine.getInstance().networkEngine.disconnect("mission superseded") }
                onMain { (gameRoom as? GameRoomImpl)?.clearCommittedSession(token) }
            }
        }
    }

    override fun playtestMapDirectory(): String = GamePlatform.generatedMapDirectory

    override fun startPlaytestMap(mapPath: String, sandbox: Boolean) {
        stopRoomPublication()
        RoomSessionLifecycle.submitTransition { token, isCurrent ->
            if (!isCurrent()) return@submitTransition
            val roomImpl = gameRoom as? GameRoomImpl
            if (roomImpl != null && !roomImpl.ensureScreenTeardownClear()) {
                logger().error("Cannot start playtest map $mapPath: prior game screen teardown did not finish")
                return@submitTransition
            }
            onMain { roomImpl?.retireActiveSession() }
            onIo {
                GameEngine.getInstance().networkEngine.disconnect("starting map editor playtest")
            }
            var supersededAfterLoad = false
            onMain {
                if (!isCurrent()) return@onMain
                val engine = GameEngine.getInstance()
                val previousMap = engine.map
                try {
                    engine.alertText = null
                    state.multiplayer = false
                    state.replay = false
                    state.sandbox = sandbox
                    val completed = commitLocalSessionForLoad(
                        commit = { roomImpl?.commitSession(token, RwppRoomOptions()) != false },
                        clear = { roomImpl?.clearCommittedSession(token) },
                        load = {
                            GamePlatform.loadMission(mapPath, sandbox = sandbox)
                            val loadedMap = engine.map
                            check(
                                loadedMap != null &&
                                    loadedMap.groundLayer != null &&
                                    (loadedMap !== previousMap || engine.currentMapPath == mapPath)
                            ) {
                                engine.alertText?.takeIf(String::isNotBlank) ?: "Failed to load map: $mapPath"
                            }
                            if (sandbox) {
                                engine.gameSpeed = 0f
                                for (team in Team.getTeams()) {
                                    if (team is AI) {
                                        team.aiDelayTimer = Float.MAX_VALUE
                                    }
                                }
                            }
                            true
                        },
                        succeeded = { it },
                    ) ?: return@onMain
                    if (!completed) return@onMain
                    if (!isCurrent()) {
                        supersededAfterLoad = true
                        return@onMain
                    }
                    state.state = State.Playing
                    GamePlatform.openGameScreenIf { isCurrent() && roomImpl?.sessionToken == token }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    logger().error("Could not start playtest map $mapPath", failure)
                    if (isCurrent()) {
                        state.state = State.Menu
                        runCatching {
                            engine.showMessageBox(
                                "Failed to start game",
                                failure.message?.takeIf(String::isNotBlank) ?: failure.javaClass.simpleName,
                            )
                        }
                    }
                }
            }
            if (supersededAfterLoad) {
                onIo { GameEngine.getInstance().networkEngine.disconnect("playtest superseded") }
                onMain { (gameRoom as? GameRoomImpl)?.clearCommittedSession(token) }
            }
        }
    }

    override fun hostStartWithPasswordAndMods(isPublic: Boolean, password: String?, useMods: Boolean) =
        startHostedRoom(isPublic, password, useMods, RwppRoomOptions(), null)

    override fun hostStartWithPasswordAndMods(
        isPublic: Boolean, password: String?, useMods: Boolean, protocol: RoomListProtocol,
    ) = startHostedRoom(isPublic, password, useMods, RwppRoomOptions(), protocol)

    override fun hostStartWithPasswordAndMods(
        isPublic: Boolean,
        password: String?,
        useMods: Boolean,
        rwppOptions: RwppRoomOptions,
        protocol: RoomListProtocol?,
    ) = startHostedRoom(isPublic, password, useMods, rwppOptions, protocol)

    private fun startHostedRoom(
        isPublic: Boolean,
        password: String?,
        useMods: Boolean,
        rwppOptions: RwppRoomOptions,
        protocol: RoomListProtocol?,
    ) {
        require(!rwppOptions.localOnly) { "A network room cannot use local-only options" }
        val hostId = stopRoomPublication()
        val roomImpl = gameRoom as? GameRoomImpl
        RoomSessionLifecycle.submitTransition(
            onSubmitted = { token -> roomImpl?.beginPendingSession(token) },
        ) { token, isCurrent ->
            try {
                if (!isCurrent() || hostSequence.get() != hostId) return@submitTransition
                if (roomImpl != null && !roomImpl.ensureScreenTeardownClear()) {
                    roomImpl.markPendingSessionFailed(token)
                    logger().error("Cannot host room: prior game screen teardown did not finish")
                    return@submitTransition
                }
                onMain { roomImpl?.retireActiveSession() }
                onIo {
                    GameEngine.getInstance().networkEngine.disconnect("starting new")
                }
                var retirePartialServer = false
                onMain {
                    if (!isCurrent() || hostSequence.get() != hostId) return@onMain
                    val engine = GameEngine.getInstance()
                    val network = engine.networkEngine
                    try {
                        engine.debugEditorMode = false
                        network.sandboxMode = false
                        engine.interfaceEngine?.clearDebugEditorUnit()
                        GamePlatform.initializeMap(force = true)
                        network.serverPassword = password
                        network.modsEnabled = useMods
                        network.serverVisible = isPublic && protocol == null
                        if (!network.startServer(false)) {
                            network.serverPassword = null
                            network.serverVisible = false
                            roomImpl?.retireActiveSession()
                            roomImpl?.markPendingSessionFailed(token)
                            return@onMain
                        }
                        if (!isCurrent() || hostSequence.get() != hostId ||
                            roomImpl?.commitSession(token, rwppOptions) == false
                        ) {
                            retirePartialServer = true
                            return@onMain
                        }
                        if (isPublic && protocol != null) {
                            synchronized(publicationLock) {
                                if (isCurrent() && hostSequence.get() == hostId) {
                                    publicationStatus.value = RoomPublicationStatus.Connecting
                                    publicationJob = GameScope.launch { publishHostedRoom(network, hostId, protocol) }
                                }
                            }
                        }
                        state.state = State.Menu
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Throwable) {
                        retirePartialServer = network.networked || network.isServer
                        network.serverPassword = null
                        network.serverVisible = false
                        roomImpl?.retireActiveSession()
                        roomImpl?.markPendingSessionFailed(token)
                        logger().error("Could not host multiplayer room", failure)
                    }
                }
                if (retirePartialServer) {
                    onIo { GameEngine.getInstance().networkEngine.disconnect("host retired") }
                    onMain {
                        val network = GameEngine.getInstance().networkEngine
                        network.serverPassword = null
                        network.serverVisible = false
                        roomImpl?.retireActiveSession()
                    }
                }
            } finally {
                onMain {
                    roomImpl?.endPendingSession(token)
                    GameEventPublisher.refreshUi()
                }
            }
        }
    }

    private fun stopRoomPublication(): Long = synchronized(publicationLock) {
        val hostId = hostSequence.incrementAndGet()
        publicationJob?.cancel()
        publicationJob = null
        publicationStatus.value = null
        hostId
    }

    override fun publishRcnRoom(protocol: RoomListProtocol) {
        val network = GameEngine.getInstance().networkEngine
        val hostId = stopRoomPublication()
        val relayRoom = rcnRoomCode(network.relayServerAddress)
        if (!network.usingRelayServer || relayRoom == null || !isDirectoryHost(network, hostId, relayRoom)) {
            synchronized(publicationLock) {
                if (hostSequence.get() == hostId) publicationStatus.value = RoomPublicationStatus.RegistrationRejected
            }
            return
        }
        synchronized(publicationLock) {
            if (hostSequence.get() == hostId) {
                publicationStatus.value = RoomPublicationStatus.Connecting
                publicationJob = GameScope.launch { publishHostedRoom(network, hostId, protocol, relayRoom) }
            }
        }
    }

    private fun isDirectoryHost(network: NetworkEngine, hostId: Long, relayRoom: String?): Boolean =
        hostSequence.get() == hostId && GameEngine.getInstance()?.networkEngine === network &&
            network.networked && network.isServer && !network.singlePlayerServer &&
            if (relayRoom == null) !network.usingRelayServer
            else network.usingRelayServer && rcnRoomCode(network.relayServerAddress) == relayRoom

    private suspend fun publishHostedRoom(network: NetworkEngine, hostId: Long, protocol: RoomListProtocol,
                                          relayRoom: String? = null) = coroutineScope {
        val publication = launch {
            try {
                val snapshot: suspend () -> HostedRoomSnapshot? = {
                    withContext(GameMainDispatcher) {
                        if (!isDirectoryHost(network, hostId, relayRoom) || network.gameStarted || gameRoom.lockedRoom) {
                            null
                        } else {
                            val capacity = gameRoom.maxPlayerCount.coerceIn(1, 100)
                            HostedRoomSnapshot(network.networkPort, gameVersion, gameRoom.localPlayer.name.orEmpty(),
                                gameRoom.displayMapName, gameRoom.getPlayers().size.coerceIn(1, capacity), capacity,
                                !network.serverPassword.isNullOrEmpty(), relayRoom)
                        }
                    }
                }
                val http = appKoin.get<Net>().client
                val updates = if (relayRoom == null) protocol.publish(http, snapshot) else protocol.publishRelay(http, snapshot)
                updates.collect { if (hostSequence.get() == hostId) publicationStatus.value = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (hostSequence.get() == hostId) publicationStatus.value = RoomPublicationStatus.RegistrationRejected
                logger().warn("Room directory publication failed", failure)
            }
        }
        try {
            while (isDirectoryHost(network, hostId, relayRoom)) delay(1_000.milliseconds)
        } finally {
            publication.cancel()
            if (hostSequence.get() == hostId) publicationStatus.value = null
        }
    }

    override fun hostNewSinglePlayer(sandbox: Boolean) {
        val hostId = stopRoomPublication()
        val roomImpl = gameRoom as? GameRoomImpl
        RoomSessionLifecycle.submitTransition(
            onSubmitted = { token -> roomImpl?.beginPendingSession(token) },
        ) { token, isCurrent ->
            try {
                if (!isCurrent() || hostSequence.get() != hostId) return@submitTransition
                if (roomImpl != null && !roomImpl.ensureScreenTeardownClear()) {
                    roomImpl.markPendingSessionFailed(token)
                    logger().error("Cannot prepare single-player room: prior game screen teardown did not finish")
                    return@submitTransition
                }
                onMain { roomImpl?.retireActiveSession() }
                onIo {
                    GameEngine.getInstance().networkEngine.disconnect("starting singleplayer")
                }
                var retirePartialServer = false
                onMain {
                    if (!isCurrent() || hostSequence.get() != hostId) return@onMain
                    val engine = GameEngine.getInstance()
                    val network = engine.networkEngine
                    try {
                        engine.debugEditorMode = false
                        engine.interfaceEngine?.clearDebugEditorUnit()
                        Team.clearAllTeams()
                        val player = com.corrodinggames.rts.game.Player(0)
                        player.name = engine.settings.lastNetworkPlayerName ?: "Player"
                        player.allyTeam = 0
                        engine.playerTeam = player
                        network.playerName = player.name
                        network.modsEnabled = true
                        check(if (sandbox) network.startSandboxMode() else network.startSingleplayerServer()) {
                            "Could not create the single-player room"
                        }
                        setTeamUnitCapHostGame(engine.settings.teamUnitCapHostedGame)
                        GamePlatform.initializeMap(force = true)
                        network.gameSetup.aiDifficulty = engine.settings.aiDifficulty
                        network.localTeam = player
                        network.addAIToGame()
                        if (!isCurrent() || hostSequence.get() != hostId ||
                            roomImpl?.commitSession(token, RwppRoomOptions(exclusive = true, localOnly = true)) == false
                        ) {
                            retirePartialServer = true
                            return@onMain
                        }
                        state.multiplayer = false
                        state.sandbox = sandbox
                        state.replay = false
                        state.gameOver = false
                        state.defeatedPlayerSet.clear()
                        // Preparing a room must not load a map or publish gameplay entry.
                        state.state = State.Menu
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Throwable) {
                        retirePartialServer = network.networked || network.isServer
                        roomImpl?.retireActiveSession()
                        roomImpl?.markPendingSessionFailed(token)
                        logger().error("Could not prepare a single-player room", failure)
                    }
                }
                if (retirePartialServer) {
                    onIo { GameEngine.getInstance().networkEngine.disconnect("singleplayer host retired") }
                    onMain { roomImpl?.retireActiveSession() }
                }
            } finally {
                onMain {
                    roomImpl?.endPendingSession(token)
                    GameEventPublisher.refreshUi()
                }
            }
        }
    }

    override fun setUserName(name: String) {
        GameEngine.getInstance().networkEngine.sanitiseAndStorePlayerName(name)
    }

    override suspend fun directJoinServer(
        address: String,
        uuid: String?,
        context: LoadingContext,
    ): Result<String> {
        stopRoomPublication()
        val roomImpl = gameRoom as? GameRoomImpl
        return RoomSessionLifecycle.runOrdered { token, isCurrent ->
            if (!isCurrent()) return@runOrdered Result.failure(CancellationException("Join superseded"))
            if (roomImpl != null && !roomImpl.ensureScreenTeardownClear()) {
                return@runOrdered Result.failure(IllegalStateException("Previous game screen teardown did not finish"))
            }
            val prepared = onMain {
                if (!isCurrent()) return@onMain false
                roomImpl?.retireActiveSession()
                true
            }
            if (!prepared) return@runOrdered Result.failure(CancellationException("Join superseded"))
            onIo {
                val network = GameEngine.getInstance().networkEngine
                if (network.networked || network.isServer) {
                    network.disconnect("joining server")
                }
            }
            val readyToJoin = onMain {
                if (!isCurrent()) return@onMain false
                val engine = GameEngine.getInstance()
                engine.networkEngine.sandboxMode = false
                engine.debugEditorMode = false
                engine.interfaceEngine?.clearDebugEditorUnit()
                GamePlatform.initializeMap()
                true
            }
            if (!readyToJoin) return@runOrdered Result.failure(CancellationException("Join superseded"))
            val result = GamePlatform.directJoinServer(address, uuid, context)
            if (result.isSuccess) {
                var superseded = false
                onMain {
                    if (isCurrent()) {
                        roomImpl?.commitSession(token)
                    } else {
                        superseded = true
                    }
                }
                if (superseded) {
                    onIo { GameEngine.getInstance().networkEngine.disconnect("join superseded") }
                    onMain { roomImpl?.clearCommittedSession(token) }
                    return@runOrdered Result.failure(CancellationException("Join superseded"))
                }
            } else {
                onMain { roomImpl?.retireActiveSession() }
            }
            result
        }
    }

    override fun cancelJoinServer() = GamePlatform.cancelJoinServer()

    override fun completeJoinServer() = GamePlatform.completeJoinServer()

    override fun onQuestionCallback(option: String) {
        questionAnswer = option
    }

    override fun takeQuestionAnswer(): String? = questionAnswer.also { questionAnswer = null }

    override fun setTeamUnitCapHostGame(cap: Int) {
        val engine = GameEngine.getInstance()
        val network = engine.networkEngine
        when (roomUnitCapTarget(network.networked, network.singlePlayerServer, network.isServer)) {
            RoomUnitCapTarget.SinglePlayerHost -> {
                // Native loadMap initializes local skirmishes from this setting before it checks
                // network caps. A single-player server therefore needs the hosted-room value here.
                engine.settings.teamUnitCapSinglePlayer = cap
                network.teamUnitCap = cap
                network.teamUnitCapMax = cap
                engine.unitsMaxDefault = cap
                engine.unitsMaxCap = cap
            }

            RoomUnitCapTarget.MultiplayerHost -> {
                network.teamUnitCap = cap
                network.teamUnitCapMax = cap
                engine.unitsMaxCap = cap
            }

            RoomUnitCapTarget.None -> Unit
        }
    }

    override fun getAllMissionTypes(): List<MissionType> =
        listOf(MissionType.Normal, MissionType.Challenge, MissionType.Survival)

    override fun getAllMissions(): List<Mission> = missionsCache ?: GamePlatform.getAllMissions(getAllMissionTypes())
        .also { missionsCache = it }

    override fun getMissionsByType(type: MissionType): List<Mission> = getAllMissions().filter { it.type == type }

    override fun getMissionPages(type: MissionType, pageSize: Int): Flow<CatalogPage<Mission>> {
        require(pageSize > 0) { "pageSize must be greater than zero" }
        return flow {
            val cached = missionsCache?.filter { it.type == type }
            if (cached != null) {
                var pageIndex = 0
                for (start in cached.indices step pageSize) {
                    currentCoroutineContext().ensureActive()
                    val end = (start + pageSize).coerceAtMost(cached.size)
                    emit(CatalogPage(pageIndex++, cached.subList(start, end).toList()))
                }
            } else {
                GamePlatform.getMissionPages(listOf(type), pageSize).collect { emit(it) }
            }
        }.flowOn(Dispatchers.IO).buffer(1)
    }

    internal fun currentMapCatalogRevision(): Long = synchronized(catalogLock) { mapCatalogGeneration }

    override fun getAllMaps(flush: Boolean): List<GameMap> {
        if (flush) invalidateMapCatalog()
        val generation = synchronized(catalogLock) {
            mapsCache?.let { return it }
            mapCatalogGeneration
        }
        val maps = GamePlatform.getAllMaps()
        val flattened = maps.values.flatten()
        synchronized(catalogLock) {
            if (generation == mapCatalogGeneration && mapsCache == null) {
                mapsByType = maps
                mapsCache = flattened
                mapsLookupIndex = RoomMapCatalogIndex(flattened)
                directSetupMapCache.clear()
                mapCatalogGeneration++
            }
        }
        return flattened
    }

    override fun invalidateMapCatalog() {
        synchronized(catalogLock) {
            mapsCache = null
            mapsByType = emptyMap()
            mapsLookupIndex = null
            directSetupMapCache.clear()
            mapCatalogGeneration++
        }
        io.github.rwpp.api.game.map.MapPreviewGenerationService.clearCaches()
    }

    override fun resolveSetupMap(
        type: GameSetupMapType,
        mapName: String?,
        currentMapPath: String?,
    ): GameMap {
        val lookupKey = SetupMapLookupKey(type, mapName, currentMapPath)
        repeat(2) { attempt ->
            val generation = synchronized(catalogLock) {
                if (mapsCache != null) {
                    mapsLookupIndex?.find(type, mapName, currentMapPath)?.let { return it }
                }
                directSetupMapCache[lookupKey]?.let { return it }
                mapCatalogGeneration
            }
            val directMaps = GamePlatform.getDirectSetupMaps(type, mapName, currentMapPath)
            val resolved = resolveRoomMap(directMaps, type, mapName, currentMapPath)
            val currentGeneration = synchronized(catalogLock) {
                if (generation == mapCatalogGeneration) {
                    if (resolved !is NetworkMap) {
                        directSetupMapCache[lookupKey] = resolved
                        if (directSetupMapCache.size > 32) {
                            val oldest = directSetupMapCache.entries.iterator().next().key
                            directSetupMapCache.remove(oldest)
                        }
                    }
                }
                mapCatalogGeneration
            }
            if (currentGeneration == generation || attempt == 1) return resolved
        }
        return NetworkMap(mapName?.takeIf(String::isNotBlank) ?: currentMapPath.orEmpty(), type)
    }

    override fun getMapPages(
        pageSize: Int,
        refresh: Boolean,
        mapType: GameSetupMapType?,
    ): Flow<CatalogPage<GameMap>> {
        require(pageSize > 0) { "pageSize must be greater than zero" }
        return flow {
            if (refresh) invalidateMapCatalog()
            val generation = synchronized(catalogLock) { mapCatalogGeneration }
            val cached = synchronized(catalogLock) { mapsCache }
            if (cached != null) {
                val matching = if (mapType == null) cached else cached.filter { it.mapType == mapType }
                var pageIndex = 0
                for (start in matching.indices step pageSize) {
                    currentCoroutineContext().ensureActive()
                    val end = (start + pageSize).coerceAtMost(matching.size)
                    emit(CatalogPage(pageIndex++, matching.subList(start, end).toList()))
                }
                return@flow
            }

            val collected = if (mapType == null) ArrayList<GameMap>() else null
            GamePlatform.getMapPages(pageSize, mapType).collect { page ->
                currentCoroutineContext().ensureActive()
                collected?.addAll(page.items)
                emit(page)
            }
            if (collected != null) {
                synchronized(catalogLock) {
                    if (generation == mapCatalogGeneration && mapsCache == null) {
                        mapsCache = collected.toList()
                        mapsByType = collected.groupBy { it.mapType }
                        mapsLookupIndex = RoomMapCatalogIndex(collected)
                        directSetupMapCache.clear()
                        mapCatalogGeneration++
                    }
                }
            }
        }.flowOn(Dispatchers.IO).buffer(1)
    }

    override fun getAllMapsByMapType(mapType: GameSetupMapType): List<GameMap> {
        if (mapsCache == null) getAllMaps()
        return mapsByType[mapType].orEmpty()
    }

    override fun getStartingUnitOptions(): List<Pair<Int, String>> {
        val network = GameEngine.getInstance().networkEngine
        return network.startingUnitOptions.mapNotNull { option ->
            (option as? Int)?.let { it to network.getStartingUnitsName(it) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun getAllUnitTypes(): List<UnitTypeInterface> = UnitType.allTypes as List<UnitTypeInterface>

    override fun getAllReplays(): List<Replay> {
        val generation = synchronized(catalogLock) {
            replayCatalogGeneration++
            replaysCache = null
            replayCatalogGeneration
        }
        val replays = GamePlatform.getAllReplays()
        synchronized(catalogLock) {
            if (generation == replayCatalogGeneration) replaysCache = replays
        }
        return replays
    }

    override fun getReplayPages(pageSize: Int, refresh: Boolean): Flow<CatalogPage<Replay>> {
        require(pageSize > 0) { "pageSize must be greater than zero" }
        return flow {
            val generation = synchronized(catalogLock) {
                if (refresh) {
                    replaysCache = null
                    replayCatalogGeneration++
                }
                replayCatalogGeneration
            }
            val cached = synchronized(catalogLock) { replaysCache }
            if (cached != null) {
                var pageIndex = 0
                for (start in cached.indices step pageSize) {
                    currentCoroutineContext().ensureActive()
                    val end = (start + pageSize).coerceAtMost(cached.size)
                    emit(CatalogPage(pageIndex++, cached.subList(start, end).toList()))
                }
                return@flow
            }

            val collected = ArrayList<Replay>()
            GamePlatform.getReplayPages(pageSize).collect { page ->
                currentCoroutineContext().ensureActive()
                collected.addAll(page.items)
                emit(page)
            }
            synchronized(catalogLock) {
                if (generation == replayCatalogGeneration && replaysCache == null) {
                    replaysCache = collected.toList()
                }
            }
        }.flowOn(Dispatchers.IO).buffer(1)
    }

    override fun getReplay(name: String): Replay? = GamePlatform.getReplay(name)

    override fun watchReplay(replay: Replay) {
        stopRoomPublication()
        val roomImpl = gameRoom as? GameRoomImpl
        RoomSessionLifecycle.submitTransition { token, isCurrent ->
            if (!isCurrent()) return@submitTransition
            if (roomImpl != null && !roomImpl.ensureScreenTeardownClear()) {
                logger().error("Cannot watch replay ${replay.name}: prior game screen teardown did not finish")
                return@submitTransition
            }
            onMain { roomImpl?.retireActiveSession() }
            onIo {
                val network = GameEngine.getInstance().networkEngine
                if (network.networked || network.isServer) {
                    network.disconnect("watching replay")
                }
            }
            var supersededAfterLoad = false
            onMain {
                if (!isCurrent()) return@onMain
                val engine = GameEngine.getInstance()
                engine.networkEngine.sandboxMode = false
                engine.debugEditorMode = false
                engine.interfaceEngine?.clearDebugEditorUnit()
                val loaded = commitLocalSessionForLoad(
                    commit = { roomImpl?.commitSession(token, RwppRoomOptions()) != false },
                    clear = { roomImpl?.clearCommittedSession(token) },
                    load = {
                        try {
                            engine.replayEngine.loadReplay(replay.name)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Throwable) {
                            logger().warn("Could not load replay ${replay.name}", failure)
                            false
                        }
                    },
                    succeeded = { it },
                ) ?: return@onMain
                if (!loaded) {
                    logger().warn("Could not load replay ${replay.name}")
                    return@onMain
                }
                if (isCurrent()) {
                    GamePlatform.openGameScreenIf { isCurrent() && roomImpl?.sessionToken == token }
                } else {
                    supersededAfterLoad = true
                }
            }
            if (supersededAfterLoad) {
                onIo { GameEngine.getInstance().networkEngine.disconnect("replay superseded") }
                onMain { roomImpl?.clearCommittedSession(token) }
            }
        }
    }

    override fun isGameCouldContinue(): Boolean {
        val engine = GameEngine.getInstance()
        val path = engine.currentMapPath
        return engine.gameLoopActive && !engine.gameEnded && (path == null || !path.startsWith("maps/menu_background/"))
    }

    override fun continueGame() {
        if (!isGameCouldContinue()) return
        val roomImpl = gameRoom as? GameRoomImpl
        val expectedToken = roomImpl?.sessionToken ?: 0L
        RoomSessionLifecycle.submitTransition { token, isCurrent ->
            if (roomImpl != null && !roomImpl.ensureScreenTeardownClear()) return@submitTransition
            onMain {
                if (!isCurrent() || !isGameCouldContinue()) return@onMain
                if (roomImpl != null && roomImpl.sessionToken != expectedToken) return@onMain
                val activeToken = if (roomImpl != null && expectedToken == 0L) {
                    if (!roomImpl.commitSession(token, RwppRoomOptions())) return@onMain
                    token
                } else {
                    expectedToken
                }
                NativeGameLifecycle.onResume()
                state.state = State.Playing
                GamePlatform.openGameScreenIf {
                    isCurrent() && (roomImpl == null || roomImpl.sessionToken == activeToken)
                }
            }
        }
    }

    private companion object {
        const val DEFAULT_SKIRMISH_MAP = "maps/skirmish/[z;p10]Crossing Large (10p).tmx"
    }
}

internal enum class RoomUnitCapTarget { SinglePlayerHost, MultiplayerHost, None }

internal fun roomUnitCapTarget(
    networked: Boolean,
    singlePlayerServer: Boolean,
    isServer: Boolean,
): RoomUnitCapTarget = when {
    !networked || !isServer -> RoomUnitCapTarget.None
    singlePlayerServer -> RoomUnitCapTarget.SinglePlayerHost
    else -> RoomUnitCapTarget.MultiplayerHost
}

internal inline fun <T> commitLocalSessionForLoad(
    commit: () -> Boolean,
    clear: () -> Unit,
    load: () -> T,
    succeeded: (T) -> Boolean,
): T? {
    if (!commit()) return null
    val result = try {
        load()
    } catch (failure: Throwable) {
        clear()
        throw failure
    }
    if (!succeeded(result)) {
        clear()
    }
    return result
}
