/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.game.mode

import com.corrodinggames.rts.game.Team
import io.github.rwpp.api.appKoin
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.GameRoom
import io.github.rwpp.api.map.XMLMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import org.koin.core.Koin
import org.koin.core.component.KoinComponent

/** A mutually exclusive root ruleset or a composable room modifier. */
enum class GameModeKind { BASE, MODIFIER }

/**
 * A mode definition. Requirements are activated before the mode; conflicts are checked against
 * both active modes and each other, even when only one mode declares a conflict. Independent
 * modes are ordered by [order], then by selection order. Lower values run first.
 */
interface GameMode : KoinComponent {
    override fun getKoin(): Koin = appKoin

    /** Shared game service resolved from the API's Koin container. */
    val game: Game get() = getKoin().get<Game>()

    /** Current room, available without repeating Koin lookup in each mode implementation. */
    val gameRoom: GameRoom get() = game.gameRoom

    /** Shared coroutine scope for work that must run on the game thread. */
    val gameScope: CoroutineScope get() = GameScope

    val id: String
    val displayName: String get() = id
    val kind: GameModeKind get() = GameModeKind.MODIFIER
    val order: Int get() = 0
    val requires: Set<String> get() = emptySet()
    val conflictsWith: Set<String> get() = emptySet()
    /** Modes sharing this group exclude one another. Native base modes are always exclusive. */
    val exclusiveGroup: String? get() = null
    /** An optional localized label for the room's dropdown of alternatives in [exclusiveGroup]. */
    val exclusiveGroupLabel: String? get() = null
    /** An optional compact name for this alternative. [displayName] is used in the room summary. */
    val exclusiveOptionLabel: String get() = displayName

    /** Whether changing or applying this mode requires authority over the room's native game state. */
    val requiresHostAuthority: Boolean get() = false

    val requiresRwppRoom: Boolean get() = false

    /** True when this mode should be activated automatically on newly created compatible rooms. */
    val enabledByDefault: Boolean get() = false

    /** Native `map_info.type` identified by a base mode, if it has one. */
    val nativeMapInfoType: String? get() = null

    /** True when this mode can change a map before the host starts it. */
    val transformsMap: Boolean get() = false

    /** Called once after all required modes have activated. Register cleanup with [context]. */
    fun onEnable(context: GameModeContext) = Unit

    /** Called before this activation's owned resources are released. */
    fun onDisable(context: GameModeContext) = Unit

    /** Validate the final map after all active map transforms have run. */
    fun validateMap(map: XMLMap, context: GameModeContext) = Unit

    /** Apply this mode's map change. The session calls this only on the authoritative host. */
    fun transformMap(map: XMLMap, context: GameModeContext) = Unit

    /** Optional host-editable lobby settings declared by this mode. */
    fun lobbySettings(room: GameRoom): List<ModeLobbySetting<*>> = emptyList()

    /** Optional revision flow signaling the lobby UI to re-read [lobbySettings]. */
    val lobbySettingsRevision: StateFlow<Long>? get() = null
}

/** Resources registered by a mode are closed in reverse order when it is disabled. */
class GameModeContext internal constructor(
    val gameRoom: GameRoom,
    val session: GameModeSession,
    val eventOwner: EventOwner,
) {
    private val matchResources = mutableListOf<AutoCloseable>()

    init { eventOwner.own(AutoCloseable(::releaseMatchResources)) }

    fun <T : AutoCloseable> own(resource: T): T = eventOwner.own(resource)

    /** Closes the resource when the current match returns to its lobby or the mode is disabled. */
    fun <T : AutoCloseable> ownForMatch(resource: T): T {
        synchronized(matchResources) { matchResources.add(resource) }
        return resource
    }

    internal fun releaseMatchResources() {
        val closing = synchronized(matchResources) { matchResources.asReversed().toList().also { matchResources.clear() } }
        for (resource in closing) runCatching { resource.close() }
            .onFailure { io.github.rwpp.api.logging.logger().warn("Could not close a game-mode match resource", it) }
    }

    fun registerRoomFeature(key: RoomFeatureKey, onAction: (Team, String) -> Unit = { _, _ -> }): HostedRoomFeature =
        checkNotNull(gameRoom.features).register(key, eventOwner, onAction)

    fun onClose(action: () -> Unit) {
        eventOwner.own(AutoCloseable(action))
    }
}

open class GameModeException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

class DuplicateGameModeException(id: String) : GameModeException("Game mode '$id' is already active or registered.")

class MissingGameModeException(id: String) : GameModeException("Game mode '$id' is not registered.") {
    val modeId = id
}

class GameModeConflictException @JvmOverloads constructor(message: String, val modeIds: List<String> = emptyList()) :
    GameModeException(message)

class GameModeDependencyException(message: String) : GameModeException(message)

class GameModeAuthorityException(message: String) : GameModeException(message)

