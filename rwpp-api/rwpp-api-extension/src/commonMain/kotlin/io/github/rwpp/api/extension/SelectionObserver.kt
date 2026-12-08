/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.extension

import com.corrodinggames.rts.game.units.Unit as GameUnit
import java.util.concurrent.CopyOnWriteArrayList

/** Snapshot of a player's active map selection, shared generically with extensions. */
data class LocalSelectionSnapshot(
    val primaryExternalUnit: GameUnit? = null,
    val ownedUnitCount: Int = 0,
    val ownedLeft: Float = 0f,
    val ownedTop: Float = 0f,
    val ownedRight: Float = 0f,
    val ownedBottom: Float = 0f,
    val primaryExternalUnitId: Long = primaryExternalUnit?.id ?: 0L,
) {
    val hasOwnedBounds: Boolean
        get() = ownedUnitCount > 0 && ownedRight > ownedLeft && ownedBottom > ownedTop
}

/** Generic local and remote player selection observation hub for extensions. */
object SelectionObserver {
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(LocalSelectionSnapshot) -> Unit>()
    private val teamListeners = CopyOnWriteArrayList<(teamId: Int, LocalSelectionSnapshot) -> Unit>()
    private val remoteByTeam = HashMap<Int, LocalSelectionSnapshot>()

    /** Internal engine bridge hooks wired by the core runtime. */
    @Volatile
    var localTeamIdProvider: () -> Int = { 0 }

    @Volatile
    var onLocalReported: ((LocalSelectionSnapshot) -> Unit)? = null

    /** Optional gate wired by the core engine so guests skip selection scanning when no extension surface is active. */
    @Volatile
    var remoteSyncNeededProvider: () -> Boolean = { false }

    /** Fast lock-free check: false in normal matches with no active mode listening to selection. */
    val hasObservers: Boolean
        get() = listeners.isNotEmpty() || teamListeners.isNotEmpty() || remoteSyncNeededProvider()

    @Volatile
    var latest: LocalSelectionSnapshot = LocalSelectionSnapshot()
        private set

    fun register(listener: (LocalSelectionSnapshot) -> Unit): AutoCloseable {
        listeners.add(listener)
        return AutoCloseable { listeners.remove(listener) }
    }

    /** Registers a listener notified whenever the local player OR any remote guest updates their selection. */
    fun registerForTeam(listener: (teamId: Int, LocalSelectionSnapshot) -> Unit): AutoCloseable {
        teamListeners.add(listener)
        return AutoCloseable { teamListeners.remove(listener) }
    }

    /** Returns the latest selection snapshot for [teamId] (local player or remote guest). */
    fun forTeam(teamId: Int): LocalSelectionSnapshot {
        if (teamId == localTeamIdProvider()) return latest
        return synchronized(lock) { remoteByTeam[teamId] } ?: LocalSelectionSnapshot()
    }

    fun report(snapshot: LocalSelectionSnapshot) {
        latest = snapshot
        for (listener in listeners) listener(snapshot)
        val localTeam = localTeamIdProvider()
        for (listener in teamListeners) listener(localTeam, snapshot)
        onLocalReported?.invoke(snapshot)
    }

    /** Records a sanitized selection snapshot received from a remote guest on the host. */
    fun reportRemote(teamId: Int, snapshot: LocalSelectionSnapshot) {
        synchronized(lock) { remoteByTeam[teamId] = snapshot }
        for (listener in teamListeners) listener(teamId, snapshot)
    }

    fun clearTeam(teamId: Int) {
        synchronized(lock) { remoteByTeam.remove(teamId) }
    }

    fun clearRemote() {
        synchronized(lock) { remoteByTeam.clear() }
    }

    fun clear() {
        latest = LocalSelectionSnapshot()
        synchronized(lock) { remoteByTeam.clear() }
    }
}
