/*
* Copyright 2023-2026 RWPP contributors
* 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
* Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
* https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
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
