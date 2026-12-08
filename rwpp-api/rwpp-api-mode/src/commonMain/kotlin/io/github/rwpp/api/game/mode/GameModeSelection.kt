/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.game.mode

const val GAME_MODE_ID_LIMIT = 128
const val GAME_MODE_NAME_LIMIT = 128
const val GAME_MODE_SELECTION_LIMIT = 128

fun validGameModeId(id: String): Boolean =
    id.length in 1..GAME_MODE_ID_LIMIT && id.none { it.isWhitespace() || it.isISOControl() }

/** The requested modes and their complete dependency-ordered composition. */
data class GameModeSelection(
    val selected: List<GameMode>,
    val effective: List<GameMode>,
) {
    fun requiredBy(modeId: String): List<GameMode> = effective.filter { modeId in it.requires }
}

/** Read-only room information. A guest need not have the extension that contributed a mode. */
data class RoomGameMode(val id: String, val displayName: String, val automatic: Boolean)

internal fun GameMode.sharesExclusiveSlot(other: GameMode): Boolean =
    kind == GameModeKind.BASE && other.kind == GameModeKind.BASE ||
        exclusiveGroup != null && exclusiveGroup == other.exclusiveGroup

internal fun GameMode.conflictsWithMode(other: GameMode): Boolean =
    sharesExclusiveSlot(other) || other.id in conflictsWith || id in other.conflictsWith

internal fun resolveGameModeSelection(
    requested: Collection<GameMode>,
    registry: GameModeRegistry,
    activeDefinitions: Map<String, GameMode>,
    nativeBase: GameMode?,
): GameModeSelection {
    val roots = LinkedHashMap<String, GameMode>()
    for (mode in requested) {
        if (roots.putIfAbsent(mode.id, mode) != null) throw DuplicateGameModeException(mode.id)
    }

    val definitions = LinkedHashMap(roots)
    val pending = ArrayDeque(roots.values)
    while (pending.isNotEmpty()) {
        val mode = pending.removeFirst()
        registry.validateMode(mode)
        for (id in mode.requires.sorted()) {
            if (id in definitions) continue
            val required = activeDefinitions[id] ?: registry.get(id) ?: throw MissingGameModeException(id)
            definitions[id] = required
            pending.addLast(required)
        }
        require(definitions.size <= GAME_MODE_SELECTION_LIMIT) { "Too many game modes are enabled." }
    }

    val candidates = definitions.values.toList()
    for ((index, mode) in candidates.withIndex()) {
        val incompatible = candidates.subList(0, index).firstOrNull(mode::conflictsWithMode)
        if (incompatible != null) throw conflict(mode, incompatible)
    }
    if (nativeBase != null && candidates.none { it.kind == GameModeKind.BASE }) {
        candidates.firstOrNull { it.conflictsWithMode(nativeBase) }?.let { throw conflict(it, nativeBase) }
    }
    return GameModeSelection(roots.values.toList(), orderGameModes(candidates))
}

private fun conflict(first: GameMode, second: GameMode) = GameModeConflictException(
    "Game modes '${first.id}' and '${second.id}' cannot be active together.",
    listOf(first.id, second.id),
)

/** Orders nodes with their prerequisites first, using their input order to resolve ties. */
internal fun orderGameModes(modes: List<GameMode>): List<GameMode> {
    val byId = modes.associateBy(GameMode::id)
    val position = modes.mapIndexed { index, mode -> mode.id to index }.toMap()
    val outgoing = HashMap<String, MutableList<GameMode>>()
    val remaining = modes.associate { mode ->
        val requirements = mode.requires.filter(byId::containsKey)
        for (id in requirements) outgoing.getOrPut(id, ::ArrayList).add(mode)
        mode.id to requirements.size
    }.toMutableMap()
    val ready = java.util.PriorityQueue(compareBy<GameMode>(
        { it.kind != GameModeKind.BASE }, { it.order }, { position.getValue(it.id) },
    ))
    ready.addAll(modes.filter { remaining[it.id] == 0 })
    val ordered = ArrayList<GameMode>(modes.size)
    while (ready.isNotEmpty()) {
        val mode = ready.remove()
        ordered += mode
        for (dependent in outgoing[mode.id].orEmpty()) {
            val missing = remaining.getValue(dependent.id) - 1
            remaining[dependent.id] = missing
            if (missing == 0) ready += dependent
        }
    }
    if (ordered.size != modes.size) {
        val unresolved = modes.map(GameMode::id) - ordered.map(GameMode::id).toSet()
        throw GameModeDependencyException("Game mode dependency cycle involving ${unresolved.joinToString()}.")
    }
    return ordered
}
