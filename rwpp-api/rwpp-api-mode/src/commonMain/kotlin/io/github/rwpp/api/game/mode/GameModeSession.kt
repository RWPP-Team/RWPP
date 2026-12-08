/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.game.mode

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwml.api.Rwml
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.event.events.DisconnectEvent
import io.github.rwpp.api.game.GameRoom
import io.github.rwpp.api.map.XMLMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One room's active modes and owned runtime resources. Keep this instance for one room session. */
class GameModeSession(
    val gameRoom: GameRoom,
    val registry: GameModeRegistry = GameModes.registry,
) : AutoCloseable {
    private data class ActiveMode(
        val mode: GameMode,
        val context: GameModeContext,
        val activationOrder: Long,
        val automatic: Boolean,
    )

    private val lock = Any()
    private val lifecycleOwner = EventOwner()
    private var activationCounter = 0L
    private val roomModes = MutableStateFlow(emptyList<RoomGameMode>())

    /** Host selection, or the last selection advertised by the current room host. */
    val advertisedModes = roomModes.asStateFlow()

    fun receiveAdvertisedModes(modes: List<RoomGameMode>) {
        if (!gameRoom.isHost) roomModes.value = modes
    }
    private val active = LinkedHashMap<String, ActiveMode>()
    private var closed = false
    private var changing = false
    private var speedEngine: RWGameEngine? = null
    private var originalSpeedMultiplier: Float? = null

    /** Native base recognized from the currently loaded map; recognition does not activate it. */
    var nativeBaseMode: GameMode? = null
        private set

    /** Explicit base mode, or the currently observed native base when no explicit base is active. */
    val baseMode: GameMode?
        get() = synchronized(lock) {
            active.values.firstOrNull { it.mode.kind == GameModeKind.BASE }?.mode ?: nativeBaseMode
        }

    /** Effective native base plus active modifiers, without implicitly activating the base. */
    val effectiveModes: List<GameMode>
        get() = synchronized(lock) {
            val explicit = orderedActive().map(ActiveMode::mode)
            val effectiveBase = explicit.firstOrNull { it.kind == GameModeKind.BASE } ?: nativeBaseMode
            (listOfNotNull(effectiveBase) + explicit.filter { it.kind != GameModeKind.BASE })
                .distinctBy(GameMode::id)
        }

    /** True when this process owns the native simulation (including an offline mission). */
    fun hasNativeAuthority(engine: RWGameEngine? = null): Boolean {
        val nativeEngine = engine ?: runCatching { GameEngine.getInstance() as? RWGameEngine }.getOrNull()
        if (nativeEngine?.replayEngine?.isPlayingReplay == true) return false
        if (nativeEngine == null) return gameRoom.isHost
        return if (nativeEngine.networkEngine.networked) {
            gameRoom.isHost && nativeEngine.networkEngine.isServer
        } else {
            gameRoom.isHost || nativeEngine.isGameRunning
        }
    }

    init {
        GlobalEventChannel.filter(DisconnectEvent::class).subscribeAlways(lifecycleOwner) {
            clear()
        }
    }

    /** Immutable snapshot in dependency and application order. */
    val activeModes: List<GameMode>
        get() = synchronized(lock) { orderedActive().map(ActiveMode::mode) }

    /** Explicit choices, excluding modes that only serve as requirements. */
    val selectedModes: List<GameMode>
        get() = synchronized(lock) { selectedModesLocked() }

    /** True if an explicit active mode will modify the map before host start. */
    val hasMapTransformers: Boolean
        get() = synchronized(lock) { active.values.any { it.mode.transformsMap } }

    val needsMapInspection: Boolean
        get() = synchronized(lock) {
            val modes = active.values.map(ActiveMode::mode)
            modes.any(GameMode::transformsMap) ||
                modes.isNotEmpty() && modes.none { it.kind == GameModeKind.BASE } &&
                registry.all().any { native ->
                    native.nativeMapInfoType != null && modes.any { it.conflictsWithMode(native) }
                }
        }

    /** The built-in room speed multiplier, or 1 when that mode is not active. */
    val gameSpeed: Float
        get() = synchronized(lock) {
            active.values.filter { it.mode is GameSpeedMode }
                .fold(1f) { speed, state -> speed * (state.mode as GameSpeedMode).multiplier }
        }

    /** Resolve a proposed selection without enabling modes or changing the room. */
    fun previewSelection(modes: Collection<GameMode>): GameModeSelection = synchronized(lock) {
        planSelection(modes)
    }

    /** Commit the whole selection. Requirements are enabled first and unused automatic modes are released. */
    fun applySelection(modes: Collection<GameMode>): GameModeSelection = synchronized(lock) {
        checkMutable()
        applySelectionLocked(planSelection(modes))
    }

    /** Activates registered modes marked [GameMode.enabledByDefault] when compatible with the room. */
    fun applyDefaultModes() {
        val candidates = registry.all().filter { it.enabledByDefault }
        if (candidates.isEmpty()) return
        for (mode in candidates) {
            val skip = synchronized(lock) { closed || changing || mode.id in active }
            if (skip) continue
            runCatching { activate(mode) }
        }
    }

    /** Activate a parameterized instance together with its registered requirements. */
    fun activate(mode: GameMode, owner: EventOwner? = null): GameMode = synchronized(lock) {
        checkMutable()
        if (mode.id in active) throw DuplicateGameModeException(mode.id)
        applySelectionLocked(planSelection(selectedModesLocked() + mode))
        ownActivation(mode, owner)
        mode
    }

    fun activate(modeId: String, owner: EventOwner? = null): GameMode = activate(requireRegistered(modeId), owner)

    /** Replace the same ID, or the current explicit choice in the same exclusive slot. */
    fun replace(mode: GameMode, owner: EventOwner? = null): GameMode = synchronized(lock) {
        checkMutable()
        val retained = selectedModesLocked().filterNot { it.id == mode.id || it.sharesExclusiveSlot(mode) }
        applySelectionLocked(planSelection(retained + mode), forceReplace = mode.id)
        ownActivation(mode, owner)
        mode
    }

    fun replace(modeId: String, owner: EventOwner? = null): GameMode = replace(requireRegistered(modeId), owner)

    /** Remove a choice, unless another selected mode still needs it. */
    fun deactivate(modeId: String): Boolean = synchronized(lock) {
        checkMutable()
        if (modeId !in active) return@synchronized false
        val selection = planSelection(selectedModesLocked().filterNot { it.id == modeId })
        if (selection.effective.any { it.id == modeId }) {
            throw GameModeDependencyException(
                "Cannot deactivate '$modeId'; required by " +
                    selection.requiredBy(modeId).joinToString { it.id } + ".",
            )
        }
        applySelectionLocked(selection)
        true
    }

    /** Deactivate every active mode in reverse dependency/order sequence. */
    fun clear() {
        synchronized(lock) {
            if (closed) return
            check(!changing) { "Game modes cannot be cleared recursively from an activation callback." }
            changing = true
            try {
                var failure: Throwable? = null
                orderedActive().asReversed().forEach { state ->
                    active.remove(state.mode.id)
                    failure = failure.append(closeState(state))
                }
                nativeBaseMode = null
                roomModes.value = emptyList()
                try {
                    applyGameSpeed()
                } catch (speedFailure: Throwable) {
                    failure = failure.append(speedFailure)
                }
                publishRoomRules()
                failure?.let {
                    throw GameModeException(
                        "One or more game modes failed to release their resources.",
                        it
                    )
                }
            } finally {
                changing = false
            }
        }
    }

    /**
     * Apply the explicit base and modifier transforms in dependency/priority/activation order.
     * The native host is the only writer; clients keep the map distributed by the game engine.
     */
    fun transform(map: XMLMap) = synchronized(lock) {
        if (!gameRoom.isHost) return@synchronized
        val activeModes = orderedActive()
        val ordered = activeModes.filter { it.mode.transformsMap }
        val explicitBase = activeModes.firstOrNull { it.mode.kind == GameModeKind.BASE }?.mode
        if (explicitBase == null) {
            validateObservedBaseConflicts(
                activeModes.map { it.mode },
                findBaseForNativeType(map.mapInfoObject?.getProperty("type"))
            )
        }
        ordered.forEach { it.mode.transformMap(map, it.context) }
        activeModes.forEach { it.mode.validateMap(map, it.context) }
        if (explicitBase == null) {
            validateObservedBaseConflicts(
                activeModes.map { it.mode },
                findBaseForNativeType(map.mapInfoObject?.getProperty("type"))
            )
        }
    }

    /** Recognize a map's native `map_info.type` without activating or transforming any mode. */
    fun recognizeNativeBase(map: XMLMap): GameMode? = synchronized(lock) {
        val type = map.mapInfoObject?.getProperty("type")
        findBaseForNativeType(type)
    }

    /** Record the already loaded native TriggerEngine mode without changing session activations. */
    fun observeNativeBase(type: String?) = synchronized(lock) {
        nativeBaseMode = findBaseForNativeType(type)
    }

    /** Deactivate resources and remove lifecycle subscriptions when the owning room is destroyed. */
    override fun close() {
        synchronized(lock) {
            if (closed) return
            var failure: Throwable? = null
            try {
                clear()
            } catch (closeFailure: Throwable) {
                failure = closeFailure
            }
            closed = true
            try {
                lifecycleOwner.close()
            } catch (ownerFailure: Throwable) {
                failure = failure.append(ownerFailure)
            }
            failure?.let { throw GameModeException("Could not close the game mode session.", it) }
        }
    }

    private fun selectedModesLocked(): List<GameMode> = active.values.filterNot(ActiveMode::automatic).map(ActiveMode::mode)

    private fun planSelection(modes: Collection<GameMode>): GameModeSelection {
        val selection = resolveGameModeSelection(modes, registry, active.mapValues { it.value.mode }, nativeBaseMode)
        val combined = selection.effective
        val unsupported = combined.filterNot { it.supportsVisibilityFiltering() }
        if (gameRoom.rwppOptions.value.aoiEnabled && unsupported.isNotEmpty()) {
            val message = runCatching {
                Rwml.get()?.ui()?.messages()?.text("veil.nativeRoom.visibilitySkirmishOnly")
            }.getOrNull()?.takeIf { it.isNotBlank() && it != "veil.nativeRoom.visibilitySkirmishOnly" }
                ?: "Visibility filtering is only supported in skirmish matches"
            throw GameModeConflictException(message)
        }
        requireAuthority(combined + active.values.filter { state -> combined.none { it === state.mode } }.map(ActiveMode::mode))
        combinedRoomRules(combined)
        return selection
    }

    private fun applySelectionLocked(selection: GameModeSelection, forceReplace: String? = null): GameModeSelection {
        val before = orderedActive()
        val target = selection.effective.associateBy(GameMode::id)
        val explicit = selection.selected.mapTo(HashSet(), GameMode::id)
        val replaced = HashSet<String>()
        // Dependent resources may hold references to a required mode's previous activation.
        val closing = before.filter { state ->
            val mode = state.mode
            val needsRestart = target[mode.id] !== mode || mode.id == forceReplace || mode.requires.any(replaced::contains)
            if (needsRestart) replaced.add(mode.id)
            needsRestart
        }
        val created = ArrayList<ActiveMode>()
        changing = true
        try {
            var closeFailure: Throwable? = null
            for (state in closing.asReversed()) {
                active.remove(state.mode.id)
                closeFailure = closeFailure.append(closeState(state))
            }
            closeFailure?.let { throw it }
            for (mode in selection.effective) {
                if (mode.id in active) continue
                val state = openState(mode, ++activationCounter, automatic = mode.id !in explicit)
                active[mode.id] = state
                created += state
            }
            if (created.isNotEmpty() || closing.isNotEmpty()) applyGameSpeed()
            val ordered = selection.effective.map { active.getValue(it.id).copy(automatic = it.id !in explicit) }
            active.clear()
            for (state in ordered) active[state.mode.id] = state
        } catch (failure: Throwable) {
            for (state in created.asReversed()) {
                active.remove(state.mode.id)
                failure.addSuppressedSafely(closeState(state))
            }
            for ((mode, _, activationOrder, automatic) in closing) {
                try {
                    check(mode.requires.all(active::containsKey)) {
                        "Could not restore '${mode.id}' because an earlier dependency failed to restore."
                    }
                    active[mode.id] = openState(mode, activationOrder, automatic)
                } catch (restoreFailure: Throwable) {
                    failure.addSuppressedSafely(restoreFailure)
                }
            }
            val restored = before.mapNotNull { active[it.mode.id] }
            active.clear()
            for (state in restored) active[state.mode.id] = state
            failure.addSuppressedSafely(runCatching { applyGameSpeed() }.exceptionOrNull())
            publishRoomRules()
            throw GameModeException("Could not apply the game mode selection.", failure)
        } finally {
            changing = false
        }
        publishRoomRules()
        return selection
    }

    private fun validateObservedBaseConflicts(modes: List<GameMode>, observedBase: GameMode?) {
        if (observedBase == null || modes.any { it.kind == GameModeKind.BASE }) return
        modes.firstOrNull { it.conflictsWithMode(observedBase) }?.let { mode ->
            throw GameModeConflictException(
                "Game mode '${mode.id}' conflicts with the native map mode '${observedBase.id}'.",
                listOf(mode.id, observedBase.id),
            )
        }
    }

    private fun openState(mode: GameMode, activationOrder: Long, automatic: Boolean): ActiveMode {
        val state = ActiveMode(mode, GameModeContext(gameRoom, this, EventOwner()), activationOrder, automatic)
        try {
            mode.onEnable(state.context)
        } catch (failure: Throwable) {
            failure.addSuppressedSafely(closeState(state))
            throw failure
        }
        return state
    }

    private fun closeState(state: ActiveMode): Throwable? {
        var failure: Throwable? = null
        try {
            state.mode.onDisable(state.context)
        } catch (disableFailure: Throwable) {
            failure = failure.append(disableFailure)
        }
        try {
            state.context.eventOwner.close()
        } catch (resourceFailure: Throwable) {
            failure = failure.append(resourceFailure)
        }
        return failure
    }

    private fun orderedActive(): List<ActiveMode> =
        orderGameModes(active.values.map(ActiveMode::mode)).map { active.getValue(it.id) }

    private fun findBaseForNativeType(type: String?): GameMode? {
        if (type.isNullOrBlank()) return null
        return (active.values.map(ActiveMode::mode) + registry.all())
            .distinctBy(GameMode::id)
            .firstOrNull {
                it.kind == GameModeKind.BASE && it.nativeMapInfoType?.equals(
                    type,
                    ignoreCase = true
                ) == true
            }
    }

    private fun requireRegistered(id: String): GameMode = registry.get(id) ?: throw MissingGameModeException(id)

    private fun ownActivation(mode: GameMode, owner: EventOwner?) {
        if (owner == null) return
        val activationOrder = active[mode.id]?.takeIf { it.mode === mode }?.activationOrder ?: return
        try {
            owner.own(AutoCloseable {
                synchronized(lock) {
                    val current = active[mode.id]
                    if (!closed && current?.activationOrder == activationOrder) deactivate(mode.id)
                }
            })
        } catch (failure: Throwable) {
            failure.addSuppressedSafely(runCatching { deactivate(mode.id) }.exceptionOrNull())
            throw failure
        }
    }

    private fun checkMutable() {
        check(!closed) { "Game mode session is closed." }
        check(!changing) { "Game modes cannot be changed recursively from an activation callback." }
    }

    private fun applyGameSpeed() {
        val multipliers = active.values.mapNotNull { (it.mode as? GameSpeedMode)?.multiplier }
        if (multipliers.isEmpty()) {
            val oldEngine = speedEngine
            val oldMultiplier = originalSpeedMultiplier
            if (oldEngine != null && oldMultiplier != null) oldEngine.gameSpeedMultiplier = oldMultiplier
            speedEngine = null
            originalSpeedMultiplier = null
            return
        }

        val engine = runCatching { GameEngine.getInstance() as? RWGameEngine }.getOrNull()
            ?: throw GameModeException("Game speed mode requires an initialized native RWGameEngine.")
        if (!hasNativeAuthority(engine)) {
            throw GameModeAuthorityException("Game speed mode requires authority over the active native simulation.")
        }
        if (speedEngine !== engine) {
            val previousEngine = speedEngine
            val previousMultiplier = originalSpeedMultiplier
            if (previousEngine != null && previousMultiplier != null) {
                previousEngine.gameSpeedMultiplier = previousMultiplier
            }
            speedEngine = engine
            originalSpeedMultiplier = engine.gameSpeedMultiplier
        }
        val product = multipliers.fold(1f) { value, next -> value * next }
        check(product.isFinite()) { "Combined game speed multipliers overflowed." }
        val appliedMultiplier = checkNotNull(originalSpeedMultiplier) * product
        check(appliedMultiplier.isFinite()) { "Applied game speed multiplier must be finite." }
        engine.gameSpeedMultiplier = appliedMultiplier
    }

    private fun requireAuthority(modes: List<GameMode>) {
        val exclusive = modes.firstOrNull { it.requiresRwppRoom }
        if (exclusive != null && (!gameRoom.isHost || !gameRoom.rwppOptions.value.exclusive)) {
            throw GameModeAuthorityException("Game mode '${exclusive.id}' requires an RWPP exclusive room.")
        }
        val protected = modes.firstOrNull { it.requiresHostAuthority } ?: return
        if (!hasNativeAuthority()) {
            throw GameModeAuthorityException(
                "Game mode '${protected.id}' requires authority over the native simulation; clients and replay playback cannot change it.",
            )
        }
    }

    internal fun releaseMatchResources() {
        val contexts = synchronized(lock) {
            nativeBaseMode = null
            active.values.map { it.context }
        }
        contexts.forEach(GameModeContext::releaseMatchResources)
    }

    private fun publishRoomRules() {
        if (!gameRoom.isHost) return
        roomModes.value = orderedActive().map { state ->
            val mode = state.mode
            val name = mode.displayName.filterNot(Char::isISOControl).trim().take(GAME_MODE_NAME_LIMIT)
            RoomGameMode(mode.id, name.ifEmpty { mode.id }, state.automatic)
        }
        (gameRoom as? ModeCapableRoom)?.onActiveModesChanged(active.values.map(ActiveMode::mode))
    }

    private fun Throwable?.append(next: Throwable?): Throwable? {
        if (next == null) return this
        val current = this ?: return next
        if (current !== next) current.addSuppressedSafely(next)
        return current
    }

    private fun Throwable.addSuppressedSafely(next: Throwable?) {
        if (next != null && next !== this) addSuppressed(next)
    }
}

