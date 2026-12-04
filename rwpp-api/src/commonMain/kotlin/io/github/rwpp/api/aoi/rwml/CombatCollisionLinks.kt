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
