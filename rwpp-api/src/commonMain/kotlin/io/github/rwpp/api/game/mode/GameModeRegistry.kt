/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.game.mode

import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.game.GameRoom
import io.github.rwpp.api.game.map.MapEdges
import java.util.concurrent.ConcurrentHashMap

/** Thread-safe registry of definitions used to resolve mode IDs and dependencies. */
class GameModeRegistry {
    private val modes = ConcurrentHashMap<String, GameMode>()

    /** Registers one definition and returns a handle that removes that exact definition. */
    fun register(mode: GameMode, owner: EventOwner? = null): AutoCloseable {
        validateMode(mode)
        if (modes.putIfAbsent(mode.id, mode) != null) throw DuplicateGameModeException(mode.id)
        val registration = AutoCloseable {
            modes.remove(mode.id, mode)
        }
        return if (owner == null) registration else try {
            owner.own(registration)
        } catch (failure: Throwable) {
            registration.close()
            throw failure
        }
    }

    fun get(id: String): GameMode? = modes[id]

    fun all(): List<GameMode> = modes.values.sortedWith(compareBy<GameMode>({ it.order }, { it.id }))

    internal fun validateMode(mode: GameMode) {
        require(validGameModeId(mode.id)) {
            "Game mode IDs must contain 1 to $GAME_MODE_ID_LIMIT characters without whitespace or control characters."
        }
        require(mode.id !in mode.requires) { "Game mode '${mode.id}' cannot require itself." }
        require(mode.id !in mode.conflictsWith) { "Game mode '${mode.id}' cannot conflict with itself." }
        require(mode.requires.none(String::isBlank)) { "Game mode '${mode.id}' has a blank dependency ID." }
        require(mode.conflictsWith.none(String::isBlank)) { "Game mode '${mode.id}' has a blank conflict ID." }
        require(mode.exclusiveGroup?.let(::validGameModeId) != false) { "Game mode '${mode.id}' has an invalid exclusive group." }
    }
}

/** Default registry with the native skirmish and survival base modes. */
object GameModes {
    val registry: GameModeRegistry = GameModeRegistry().apply {
        register(SkirmishGameMode())
        register(SurvivalGameMode())
        register(DisableHoldFireMode)
        register(DisableSurrenderMode)
        register(ConnectedMapMode(MapEdges.Horizontal, "horizontal", "Connected Map (Left/Right)"))
        register(ConnectedMapMode(MapEdges.Vertical, "vertical", "Connected Map (Top/Bottom)"))
        register(ConnectedMapMode(MapEdges.Both, "both", "Connected Map (Both Axes)"))
    }

    /** Registers an extension or application mode in the shared default registry. */
    fun register(mode: GameMode, owner: EventOwner? = null): AutoCloseable = registry.register(mode, owner)

    /** Creates a room-owned session without involving the application Koin container. */
    fun newSession(room: GameRoom): GameModeSession = GameModeSession(room, registry)
}

