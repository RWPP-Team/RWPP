/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game

import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.gameFramework.network.GameSetupMapType
import io.github.rwpp.api.game.map.GameMap
import io.github.rwpp.api.game.map.Mission
import io.github.rwpp.api.game.map.MissionType
import io.github.rwpp.api.game.map.Replay
import io.github.rwpp.api.game.sandbox.SandboxEditor
import io.github.rwpp.api.game.sandbox.SandboxEditors
import io.github.rwpp.api.game.world.GameWorld
import io.github.rwpp.api.game.world.GameWorlds
import io.github.rwpp.api.net.RoomListProtocol
import io.github.rwpp.api.net.RoomPublicationStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** The game service exposed by the host extension. */
interface Game {
    val gameRoom: GameRoom
    var state: GameState

    /** The sandbox editor API service when provided by the active runtime. */
    val sandboxEditor: SandboxEditor? get() = SandboxEditors.current

    /** The world mutation API service for spawning effects, projectiles, and editing terrain. */
    val world: GameWorld? get() = GameWorlds.current

    /** The latest answer supplied to the game's question callback, if one is pending. */
    val questionAnswer: String?

    fun startNewMissionGame(difficulty: Int, mission: Mission)
    suspend fun load(context: LoadingContext)
    fun hostStartWithPasswordAndMods(isPublic: Boolean, password: String?, useMods: Boolean)

    /** Hosts directly and shares public rooms through the supplied directory. */
    fun hostStartWithPasswordAndMods(isPublic: Boolean, password: String?, useMods: Boolean, protocol: RoomListProtocol) {
        throw UnsupportedOperationException("Direct directory hosting is unavailable")
    }

    /** Hosts a native room with the supplied RWPP settings and optional direct directory. */
    fun hostStartWithPasswordAndMods(
        isPublic: Boolean,
        password: String?,
        useMods: Boolean,
        rwppOptions: RwppRoomOptions,
        protocol: RoomListProtocol? = null,
    ) {
        require(!rwppOptions.exclusive) { "RWPP exclusive hosting is unavailable" }
        if (protocol == null) hostStartWithPasswordAndMods(isPublic, password, useMods)
        else hostStartWithPasswordAndMods(isPublic, password, useMods, protocol)
    }

    val roomPublicationStatus: Flow<RoomPublicationStatus?> get() = flowOf(null)
    fun publishRcnRoom(protocol: RoomListProtocol) {}
    fun hostNewSinglePlayer(sandbox: Boolean)
    fun setUserName(name: String)

    /**
     * Joins a remote room and returns success only after the native room handshake completes.
     * The caller must invoke [completeJoinServer] when it commits navigation into the room, or
     * [cancelJoinServer] if it abandons the join.
     */
    suspend fun directJoinServer(address: String, uuid: String?, context: LoadingContext): Result<String>
    fun cancelJoinServer()

    /** Commits a successful join when the caller is ready to navigate into the room. */
    fun completeJoinServer(): Boolean = false
    fun onQuestionCallback(option: String)

    /** Returns and clears the pending callback answer so a native prompt consumes it only once. */
    fun takeQuestionAnswer(): String?

    /** Applies the room cap on its authoritative host, including local skirmish rooms. */
    fun setTeamUnitCapHostGame(cap: Int)
    fun getAllMissionTypes(): List<MissionType>
    fun getAllMissions(): List<Mission>
    fun getMissionsByType(type: MissionType): List<Mission>
    fun getMissionPages(type: MissionType, pageSize: Int = 64): Flow<CatalogPage<Mission>>
    fun getAllMaps(flush: Boolean = false): List<GameMap>
    fun getAllMapsByMapType(mapType: GameSetupMapType): List<GameMap>

    /** Invalidates the complete map catalog without enumerating map or save files. */
    fun invalidateMapCatalog()

    /** Resolves the authoritative room map from the complete cache or its direct local path. */
    fun resolveSetupMap(type: GameSetupMapType, mapName: String?, currentMapPath: String?): GameMap

    /**
     * Enumerates maps in bounded batches. A type filter only enumerates that category and never
     * replaces the complete cache with a partial result. [refresh] invalidates the full cache first.
     */
    fun getMapPages(
        pageSize: Int = 64,
        refresh: Boolean = false,
        mapType: GameSetupMapType? = null,
    ): Flow<CatalogPage<GameMap>>

    fun getStartingUnitOptions(): List<Pair<Int, String>>
    fun getAllUnitTypes(): List<UnitTypeInterface>
    fun getAllReplays(): List<Replay>
    fun getReplayPages(pageSize: Int = 64, refresh: Boolean = false): Flow<CatalogPage<Replay>>

    /** Resolves an exact replay filename without enumerating the replay catalog. */
    fun getReplay(name: String): Replay?
    fun watchReplay(replay: Replay)
    fun isGameCouldContinue(): Boolean
    fun continueGame()

    /** Starts a local single-player or sandbox playtest match directly on the TMX map at [mapPath]. */
    fun startPlaytestMap(mapPath: String, sandbox: Boolean = true) {
        throw UnsupportedOperationException("Playtest launch is unavailable")
    }

    /** Directory where temporary playtest TMX maps may be staged for the native map loader. */
    fun playtestMapDirectory(): String = "mods/maps"
}
