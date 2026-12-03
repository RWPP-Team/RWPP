package io.github.rwpp.api.aoi.core


/** Connected tactical interactions, seeded by own/visible units; unrelated enemy units stay hidden. */
object CombatInterest {
    fun expand(seeds: Set<Long>, links: Iterable<Pair<Long, Long>>, valid: Set<Long>): Set<Long> {
        val adjacency = HashMap<Long, MutableList<Long>>()
        links.forEach { (source, target) ->
            if (source != target && source in valid && target in valid) {
                adjacency.getOrPut(source) { ArrayList() }.add(target)
                adjacency.getOrPut(target) { ArrayList() }.add(source)
            }
        }
        val admitted = seeds.filterTo(HashSet()) { it in valid }
        val pending = java.util.ArrayDeque(admitted)
        // Only connected combat participants inherit admission from a visible seed.
        while (pending.isNotEmpty()) {
            adjacency[pending.removeFirst()]?.forEach {
                if (admitted.add(it)) {
                    pending.addLast(it)
                }
            }
        }
        return admitted
    }
}
