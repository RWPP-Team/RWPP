/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.selection

/**
 * Pure-Kotlin state machine for Red Alert / C&C-style unit and subgroup cycling:
 * - Next / Previous Unit: cycles controllable mobile units (falling back to buildings if none),
 *   wrapping deterministically in unit-ID order.
 * - Next / Previous Subgroup: remembers a mixed selection's unit-type subgroups while cycling
 *   forward/backward so the player can micro each subgroup without losing the rest of the group,
 *   resetting automatically whenever the player manually changes selection.
 */
internal class UnitCycleController {
    data class UnitEntry<T>(
        val unit: T,
        val id: Long,
        val isBuilding: Boolean,
        val groupKey: Any,
    )

    private var lastMapIdentity: Any? = null
    private var lastTeamId: Int? = null
    private var lastCycledUnitId: Long? = null

    private var subgroupParentIds: List<Long> = emptyList()
    private var lastSubgroupSelectionIds: Set<Long> = emptySet()
    private var activeSubgroupIndex: Int = -1

    fun reset() {
        lastMapIdentity = null
        lastTeamId = null
        lastCycledUnitId = null
        clearSubgroupState()
    }

    private fun clearSubgroupState() {
        subgroupParentIds = emptyList()
        lastSubgroupSelectionIds = emptySet()
        activeSubgroupIndex = -1
    }

    private fun syncContext(mapIdentity: Any?, teamId: Int?) {
        if (mapIdentity !== lastMapIdentity || teamId != lastTeamId) {
            reset()
            lastMapIdentity = mapIdentity
            lastTeamId = teamId
        }
    }

    /**
     * Picks the next or previous controllable unit to focus.
     * Prefers non-building units when any exist; otherwise cycles buildings.
     */
    fun <T> cycleUnit(
        mapIdentity: Any?,
        teamId: Int?,
        candidates: List<UnitEntry<T>>,
        selectedIds: Set<Long>,
        forward: Boolean,
    ): T? {
        syncContext(mapIdentity, teamId)
        clearSubgroupState()
        if (candidates.isEmpty()) return null

        val mobile = candidates.filter { !it.isBuilding }
        val pool = (if (mobile.isNotEmpty()) mobile else candidates).sortedBy { it.id }
        val indexById = HashMap<Long, Int>(pool.size)
        pool.forEachIndexed { idx, entry -> indexById[entry.id] = idx }

        val anchorId = selectedIds.singleOrNull()?.takeIf { it in indexById }
            ?: lastCycledUnitId?.takeIf { it in indexById }
        val targetIndex = if (anchorId == null) {
            if (forward) 0 else pool.lastIndex
        } else {
            val currentIndex = indexById.getValue(anchorId)
            val step = if (forward) 1 else -1
            (currentIndex + step + pool.size) % pool.size
        }
        val target = pool[targetIndex]
        lastCycledUnitId = target.id
        return target.unit
    }

    /**
     * Cycles to the next or previous unit-type subgroup within the current (or remembered parent)
     * mixed selection. Returns `null` if fewer than 2 subgroups are available.
     */
    fun <T> cycleSubgroup(
        mapIdentity: Any?,
        teamId: Int?,
        allControllable: List<UnitEntry<T>>,
        currentSelection: List<UnitEntry<T>>,
        forward: Boolean,
    ): List<T>? {
        syncContext(mapIdentity, teamId)
        if (currentSelection.isEmpty()) {
            clearSubgroupState()
            return null
        }

        val currentIds = currentSelection.mapTo(HashSet(currentSelection.size)) { it.id }
        val currentGroups = groupInOrder(currentSelection)

        val entriesById = HashMap<Long, UnitEntry<T>>(allControllable.size)
        allControllable.forEach { entriesById[it.id] = it }

        val continuingRememberedPool =
            subgroupParentIds.isNotEmpty() &&
                currentGroups.size <= 1 &&
                currentIds == lastSubgroupSelectionIds

        val poolEntries: List<UnitEntry<T>>
        val nextIndex: Int

        if (continuingRememberedPool) {
            poolEntries = subgroupParentIds.mapNotNull { entriesById[it] }
            val groups = groupInOrder(poolEntries)
            if (groups.size < 2) {
                clearSubgroupState()
                return null
            }
            val currentGroupKey = currentSelection.first().groupKey
            val currentGroupIdx = groups.indexOfFirst { it.first == currentGroupKey }
                .takeIf { it >= 0 }
                ?: activeSubgroupIndex.coerceIn(0, groups.lastIndex)
            val step = if (forward) 1 else -1
            nextIndex = (currentGroupIdx + step + groups.size) % groups.size
            val chosen = groups[nextIndex].second
            subgroupParentIds = poolEntries.map { it.id }
            activeSubgroupIndex = nextIndex
            lastSubgroupSelectionIds = chosen.mapTo(HashSet(chosen.size)) { it.id }
            return chosen.map { it.unit }
        }

        if (currentGroups.size < 2) {
            clearSubgroupState()
            return null
        }

        poolEntries = currentSelection
        nextIndex = if (forward) 0 else currentGroups.lastIndex
        val chosen = currentGroups[nextIndex].second
        subgroupParentIds = poolEntries.map { it.id }
        activeSubgroupIndex = nextIndex
        lastSubgroupSelectionIds = chosen.mapTo(HashSet(chosen.size)) { it.id }
        return chosen.map { it.unit }
    }

    private fun <T> groupInOrder(entries: List<UnitEntry<T>>): List<Pair<Any, List<UnitEntry<T>>>> {
        val grouped = LinkedHashMap<Any, MutableList<UnitEntry<T>>>()
        for (entry in entries) {
            grouped.getOrPut(entry.groupKey) { ArrayList() }.add(entry)
        }
        return grouped.entries.map { (key, list) -> key to list.sortedBy { it.id } }
    }
}
