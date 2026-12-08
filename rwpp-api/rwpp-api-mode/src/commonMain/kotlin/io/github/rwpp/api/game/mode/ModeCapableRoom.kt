/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).
 */

package io.github.rwpp.api.game.mode

import io.github.rwpp.api.game.GameRoom
import io.github.rwpp.api.game.map.MapEdges

/** Implemented by rooms that host composable game modes and room feature boards. */
interface ModeCapableRoom {
    val gameModes: GameModeSession
    val features: RoomFeatureSession?
    fun onActiveModesChanged(modes: List<GameMode>) = Unit
    fun connectMapEdges(edges: MapEdges): AutoCloseable =
        error("This room does not support connected maps")
}

val GameRoom.gameModes: GameModeSession
    get() = (this as ModeCapableRoom).gameModes

val GameRoom.features: RoomFeatureSession?
    get() = (this as? ModeCapableRoom)?.features
