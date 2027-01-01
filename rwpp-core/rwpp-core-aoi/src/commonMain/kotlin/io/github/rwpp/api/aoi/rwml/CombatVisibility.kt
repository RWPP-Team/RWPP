package io.github.rwpp.api.aoi.rwml

import io.github.rwpp.api.aoi.core.CombatInterest

/** Share connectivity, never visibility. Only current seeds can admit a component. */
internal fun combatVisibility(
    viewers: Map<Int, Set<Long>>, links: List<Pair<Long, Long>>, valid: Set<Long>,
): Map<Int, Set<Long>> {
    if (viewers.isEmpty()) return emptyMap()
    val backend = nativeStages ?: return viewers.mapValues { CombatInterest.expand(it.value, links, valid) }
    val ids = valid.toLongArray()
    // Keep indices tied to the exact array passed to the native component solver.
    val edges = LongArray(links.size * 2)
    var i = 0
    for ((a, b) in links) {
        edges[i++] = a
        edges[i++] = b
    }
    val roots = backend.components(ids, edges)
    val admitted = BooleanArray(ids.size)
    return viewers.mapValues { (_, seeds) ->
        admitted.fill(false)
        for (index in ids.indices) if (ids[index] in seeds) admitted[roots[index]] = true
        val result = HashSet<Long>(seeds.size)
        for (index in ids.indices) if (admitted[roots[index]]) result.add(ids[index])
        result
    }
}
