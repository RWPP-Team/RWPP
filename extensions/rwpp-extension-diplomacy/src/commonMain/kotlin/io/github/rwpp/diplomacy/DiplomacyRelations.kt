/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

/**
 * Process-wide ceasefire relation table read by the native combat hooks and by territory
 * placement checks. It is replaced atomically whenever the authoritative snapshot changes,
 * so the hot native path performs one array read per team pair.
 *
 * Alliance deliberately does not appear here: an alliance rewrites the native allyTeam instead,
 * which makes the two teams one native team and shares vision. NON_AGGRESSION softens open war
 * into a ceasefire without sharing vision.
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
