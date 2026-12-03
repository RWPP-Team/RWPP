package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.core.GroupRef
import io.github.rwpp.api.aoi.core.SimulationGroup

/** Pure safety check for adopting a server topology change without replacing native state. */
internal object GroupTopologyContinuity {
    fun reusableGroups(
        changed: Collection<SimulationGroup>,
        previous: Collection<SimulationGroup>,
        registeredUnitIds: Set<Long>,
        unsafePreviousRefs: Set<GroupRef>,
    ): Set<GroupRef> {
        val predecessorsByMember = HashMap<Long, MutableSet<GroupRef>>()
        previous.forEach { old ->
            old.members.forEach { member ->
                predecessorsByMember.getOrPut(member) { HashSet() }.add(old.ref)
            }
        }
        val previousMembers = predecessorsByMember.keys
        if (previousMembers.isEmpty()) return emptySet()

        return changed.asSequence()
            .filter { group ->
                group.members.isNotEmpty() && group.members.all { it in previousMembers && it in registeredUnitIds }
            }
            .filter { group ->
                var hasPredecessor = false
                group.members.all { member ->
                    val predecessors = predecessorsByMember[member] ?: return@all false
                    hasPredecessor = true
                    predecessors.none { it in unsafePreviousRefs }
                } && hasPredecessor
            }
            .mapTo(LinkedHashSet()) { it.ref }
    }
}
