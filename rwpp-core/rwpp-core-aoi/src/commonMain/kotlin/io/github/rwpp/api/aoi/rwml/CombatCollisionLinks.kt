/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.rwml

/** Holds transient collision links for simulation topology only, after visibility has been decided. */
internal class CombatCollisionLinks(private val graceTicks: Long = 18L) {
    private val lastContact = HashMap<Pair<Long, Long>, Long>()

    fun update(
        tick: Long,
        contacts: Set<Pair<Long, Long>>,
        valid: Set<Long>,
        sameAudience: (Long, Long) -> Boolean,
    ): Set<Pair<Long, Long>> {
        for (contact in contacts) lastContact[contact] = tick
        lastContact.entries.removeIf { (contact, seenAt) ->
            val (left, right) = contact
            left !in valid || right !in valid || tick - seenAt > graceTicks ||
                (seenAt != tick && !sameAudience(left, right))
        }
        return lastContact.keys
    }

    fun clear() = lastContact.clear()
}
