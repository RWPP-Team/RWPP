/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.diplomacy

/**
 * Process-wide ceasefire relation table read by the native `Team.isEnemy` patch and by territory
 * checks. It is replaced atomically whenever the authoritative snapshot changes, so the hot native
 * path performs one array read per team pair.
 *
 * Alliance deliberately does not appear here: an alliance rewrites the native allyTeam instead,
 * which makes the two teams one native team and shares vision. This table only softens open war
 * into a ceasefire, which must NOT share vision.
 */
internal object DiplomacyRelations {
    @Volatile
    private var nonAggression = BooleanArray(64 * 64)

    fun replace(pacts: List<PactChange>) {
        val table = BooleanArray(64 * 64)
        for (pact in pacts) {
            if (pact.level != PactLevel.NON_AGGRESSION) continue
            val left = pact.left
            val right = pact.right
            if (left !in 0..63 || right !in 0..63) continue
            table[left * 64 + right] = true
            table[right * 64 + left] = true
        }
        nonAggression = table
    }

    /** True when the two teams agreed to a ceasefire but are not native allies. */
    fun ceaseFire(left: Int, right: Int): Boolean {
        if (left !in 0..63 || right !in 0..63) return false
        return nonAggression[left * 64 + right]
    }

    fun clear() {
        nonAggression = BooleanArray(64 * 64)
    }
}
