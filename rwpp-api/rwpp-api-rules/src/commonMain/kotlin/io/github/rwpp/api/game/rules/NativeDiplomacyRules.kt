/*
* Copyright 2023-2026 RWPP contributors
* Licensed under the Apache License, Version 2.0 (the "License");
* you may not use this file except in compliance with the License.
* You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
*/
package io.github.rwpp.api.game.rules

import com.corrodinggames.rts.game.units.Unit as GameUnit

/**
 * Host-owned rules that soften native hostility and restrict construction.
 *
 * Optional extensions provide these rules to the API's native hooks. Without a provider,
 * the game uses its native hostility and placement checks.
 */
object NativeDiplomacyRules {
    /** True when [left] and [right] agreed to a ceasefire but are not native allies. */
    @Volatile
    var ceasefire: ((left: Int, right: Int) -> Boolean)? = null

    fun blocksCombat(attacker: GameUnit?, target: GameUnit?): Boolean {
        val rule = ceasefire ?: return false
        val left = attacker?.team ?: return false
        val right = target?.team ?: return false
        return left !== right && rule(left.teamId, right.teamId)
    }

    fun clear() { ceasefire = null }
}
