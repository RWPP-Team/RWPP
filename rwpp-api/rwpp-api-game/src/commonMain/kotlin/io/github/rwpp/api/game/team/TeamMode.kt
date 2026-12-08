/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.team

import com.corrodinggames.rts.game.Team
import io.github.rwpp.api.game.GameRoom

abstract class TeamMode(val name: String) {
    open val displayName: String get() = name
    abstract fun onPlayerJoin(gameRoom: GameRoom, player: Team)
    abstract fun onInit(gameRoom: GameRoom)
    open fun autoTeamAssign(gameRoom: GameRoom, targetSpawnPoint: Int, player: Team): Int = player.allyTeam
}
