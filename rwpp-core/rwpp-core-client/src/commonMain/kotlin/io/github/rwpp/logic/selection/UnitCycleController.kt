/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.selection

/**
 * Pure-Kotlin state machine for Red Alert / C&C-style subgroup and in-subgroup unit cycling:
 * - Next / Previous Subgroup: remembers a mixed selection's unit-type subgroups while stepping
 *   forward/backward so the player can micro each subgroup without losing the rest of the group.
 * - Next / Previous Unit: operates on the active subgroup (whether isolated via subgroup cycling,
 *   box-selected directly, or inferred from a single selected unit's type), preserving any
 *   remembered mixed parent selection so the player can freely interleave subgroup and unit cycling.
 */
internal class UnitCycleController {
    data class UnitEntry<T>(
        val unit: T,
        val id: Long,
        val isBuilding: Boolean,
        val groupKey: Any,
    )

    data class UnitCycleResult<T>(
        val unit: T,
        val index: Int,
        val total: Int,
        val groupKey: Any,
    )

    data class SubgroupCycleResult<T>(
        val units: List<T>,
        val subgroupIndex: Int,
        val subgroupCount: Int,
        val groupKey: Any,
    )

    private var lastMapIdentity: Any? = null
    private var lastTeamId: Int? = null

    private var subgroupParentIds: List<Long> = emptyList()
    private var lastSubgroupSelectionIds: Set<Long> = emptySet()
    private var activeSubgroupIndex: Int = -1

    private var unitCyclePoolIds: List<Long> = emptyList()
    private var lastCycledUnitId: Long? = null

    fun reset() {
        lastMapIdentity = null
        lastTeamId = null
        clearSubgroupState()
        clearUnitCycleState()
    }

    private fun clearSubgroupState() {
        subgroupParentIds = emptyList()
        lastSubgroupSelectionIds = emptySet()
        activeSubgroupIndex = -1
    }

    private fun clearUnitCycleState() {
        unitCyclePoolIds = emptyList()
        lastCycledUnitId = null
    }

    private fun syncContext(mapIdentity: Any?, teamId: Int?) {
        if (mapIdentity !== lastMapIdentity || teamId != lastTeamId) {
            reset()
            lastMapIdentity = mapIdentity
            lastTeamId = teamId
        }
    }

    /**
     * Picks the next or previous unit strictly within the active subgroup:
     * 1. Continuing an active in-subgroup unit cycle -> step within the remembered subgroup pool.
     * 2. Multi-unit mixed selection -> remember full mixed pool for subgroup cycling, activate its
     *    first subgroup, and select the first (forward) or last (backward) unit in that subgroup.
     * 3. Multi-unit homogeneous selection -> step within those selected units (preserving any parent
     *    mixed pool if this selection came from [cycleSubgroup]).
     * 4. Single manually selected unit -> cycle all controllable friendly units of that same type.
     * 5. Empty selection -> pick the first controllable subgroup (mobile preferred, else buildings)
     *    and remember the full pool so subsequent subgroup/unit presses stay coherent.
     */
    fun <T> cycleUnit(
        mapIdentity: Any?,
        teamId: Int?,
        allControllable: List<UnitEntry<T>>,
        currentSelection: List<UnitEntry<T>>,
        forward: Boolean,
    ): UnitCycleResult<T>? {
        syncContext(mapIdentity, teamId)
        if (allControllable.isEmpty()) {
            clearSubgroupState()
            clearUnitCycleState()
            return null
        }

        val entriesById = HashMap<Long, UnitEntry<T>>(allControllable.size)
        allControllable.forEach { entriesById[it.id] = it }
        val step = if (forward) 1 else -1

        // 1. Continuing an active in-subgroup unit cycle (e.g., repeated ',' / '.' presses).
        if (unitCyclePoolIds.isNotEmpty() &&
            currentSelection.size == 1 &&
            currentSelection[0].id == lastCycledUnitId
        ) {
            val livePool = unitCyclePoolIds.mapNotNull { entriesById[it] }
            if (livePool.isNotEmpty()) {
                val currentIdx = livePool.indexOfFirst { it.id == lastCycledUnitId }
                val targetIdx = if (currentIdx >= 0) {
                    (currentIdx + step + livePool.size) % livePool.size
                } else {
                    if (forward) 0 else livePool.lastIndex
                }
                val chosen = livePool[targetIdx]
                unitCyclePoolIds = livePool.map { it.id }
                lastCycledUnitId = chosen.id
                return UnitCycleResult(chosen.unit, targetIdx, livePool.size, chosen.groupKey)
            }
            clearUnitCycleState()
        }

        // 2 & 3. Fresh unit cycle starting from a multi-unit selection.
        if (currentSelection.size >= 2) {
            val currentIds = currentSelection.mapTo(HashSet(currentSelection.size)) { it.id }
            val groups = groupInOrder(currentSelection)
            val subgroupPool: List<UnitEntry<T>>
            if (groups.size >= 2) {
                // Mixed selection: activate subgroup 0 while remembering the full mixed selection for Tab.
                subgroupPool = groups[0].second
                subgroupParentIds = currentSelection.map { it.id }
                activeSubgroupIndex = 0
                lastSubgroupSelectionIds = subgroupPool.mapTo(HashSet(subgroupPool.size)) { it.id }
            } else {
                // Single-type selection: keep remembered parent pool only if we arrived here via cycleSubgroup.
                if (currentIds != lastSubgroupSelectionIds) {
                    clearSubgroupState()
                }
                subgroupPool = groups[0].second
            }
            val targetIdx = if (forward) 0 else subgroupPool.lastIndex
            val chosen = subgroupPool[targetIdx]
            unitCyclePoolIds = subgroupPool.map { it.id }
            lastCycledUnitId = chosen.id
            return UnitCycleResult(chosen.unit, targetIdx, subgroupPool.size, chosen.groupKey)
        }

        // 4. Fresh unit cycle starting from a single manually selected unit -> same-type subgroup.
        if (currentSelection.size == 1) {
            val selected = currentSelection[0]
            if (selected.id !in lastSubgroupSelectionIds) {
                clearSubgroupState()
            }
            val sameTypePool = allControllable
                .filter { it.groupKey == selected.groupKey }
                .sortedBy { it.id }
                .ifEmpty { listOf(selected) }
            val currentIdx = sameTypePool.indexOfFirst { it.id == selected.id }
            val targetIdx = if (currentIdx >= 0) {
                (currentIdx + step + sameTypePool.size) % sameTypePool.size
            } else {
                if (forward) 0 else sameTypePool.lastIndex
            }
            val chosen = sameTypePool[targetIdx]
            unitCyclePoolIds = sameTypePool.map { it.id }
            lastCycledUnitId = chosen.id
            return UnitCycleResult(chosen.unit, targetIdx, sameTypePool.size, chosen.groupKey)
        }

        // 5. Empty selection -> pick first controllable subgroup (mobile preferred, else buildings).
        clearSubgroupState()
        val mobile = allControllable.filter { !it.isBuilding }
        val basePool = (if (mobile.isNotEmpty()) mobile else allControllable).sortedBy { it.id }
        val groups = groupInOrder(basePool)
        val firstSubgroup = groups[0].second
        if (groups.size >= 2) {
            subgroupParentIds = basePool.map { it.id }
            activeSubgroupIndex = 0
            lastSubgroupSelectionIds = firstSubgroup.mapTo(HashSet(firstSubgroup.size)) { it.id }
        }
        val targetIdx = if (forward) 0 else firstSubgroup.lastIndex
        val chosen = firstSubgroup[targetIdx]
        unitCyclePoolIds = firstSubgroup.map { it.id }
        lastCycledUnitId = chosen.id
        return UnitCycleResult(chosen.unit, targetIdx, firstSubgroup.size, chosen.groupKey)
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
    ): SubgroupCycleResult<T>? {
        syncContext(mapIdentity, teamId)
        if (currentSelection.isEmpty()) {
            clearSubgroupState()
            clearUnitCycleState()
            return null
        }

        val currentIds = currentSelection.mapTo(HashSet(currentSelection.size)) { it.id }
        val currentGroups = groupInOrder(currentSelection)

        val entriesById = HashMap<Long, UnitEntry<T>>(allControllable.size)
        allControllable.forEach { entriesById[it.id] = it }

        val continuingFromSubgroup =
            subgroupParentIds.isNotEmpty() &&
                currentGroups.size <= 1 &&
                currentIds == lastSubgroupSelectionIds
        val continuingFromUnitCycle =
            subgroupParentIds.isNotEmpty() &&
                currentIds.size == 1 &&
                currentIds.first() == lastCycledUnitId &&
                lastCycledUnitId in lastSubgroupSelectionIds

        if (continuingFromSubgroup || continuingFromUnitCycle) {
            val poolEntries = subgroupParentIds.mapNotNull { entriesById[it] }
            val groups = groupInOrder(poolEntries)
            if (groups.size < 2) {
                clearSubgroupState()
                clearUnitCycleState()
                return null
            }
            val currentGroupKey = currentSelection.first().groupKey
            val currentGroupIdx = groups.indexOfFirst { it.first == currentGroupKey }
                .takeIf { it >= 0 }
                ?: activeSubgroupIndex.coerceIn(0, groups.lastIndex)
            val step = if (forward) 1 else -1
            val nextIndex = (currentGroupIdx + step + groups.size) % groups.size
            val chosenPair = groups[nextIndex]
            val chosen = chosenPair.second
            subgroupParentIds = poolEntries.map { it.id }
            activeSubgroupIndex = nextIndex
            lastSubgroupSelectionIds = chosen.mapTo(HashSet(chosen.size)) { it.id }
            clearUnitCycleState()
            return SubgroupCycleResult(chosen.map { it.unit }, nextIndex, groups.size, chosenPair.first)
        }

        if (currentGroups.size < 2) {
            clearSubgroupState()
            clearUnitCycleState()
            return null
        }

        val nextIndex = if (forward) 0 else currentGroups.lastIndex
        val chosenPair = currentGroups[nextIndex]
        val chosen = chosenPair.second
        subgroupParentIds = currentSelection.map { it.id }
        activeSubgroupIndex = nextIndex
        lastSubgroupSelectionIds = chosen.mapTo(HashSet(chosen.size)) { it.id }
        clearUnitCycleState()
        return SubgroupCycleResult(chosen.map { it.unit }, nextIndex, currentGroups.size, chosenPair.first)
    }

    private fun <T> groupInOrder(entries: List<UnitEntry<T>>): List<Pair<Any, List<UnitEntry<T>>>> {
        val grouped = LinkedHashMap<Any, MutableList<UnitEntry<T>>>()
        for (entry in entries) {
            grouped.getOrPut(entry.groupKey) { ArrayList() }.add(entry)
        }
        return grouped.entries.map { (key, list) -> key to list.sortedBy { it.id } }
    }
}
