/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.rules

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/**
 * Compact coarse boolean grid describing cells where building placement (and optionally movement)
 * is restricted for a specific team. Pure data replicated from host to remote clients so placement
 * previews and local rules stay responsive without requiring any guest-side gameplay extension.
 */
data class SyncedAreaGrid(
    val cellSize: Float,
    val columns: Int,
    val rows: Int,
    /** Row-major byte mask (0 = allowed, non-zero = blocked). */
    val blockedCells: ByteArray,
    val blocksMovement: Boolean = false,
) {
    private val invCellSize: Float = 1f / cellSize
    private val maskHash: Int = blockedCells.contentHashCode()

    init {
        require(cellSize.isFinite() && cellSize > 0f) { "Invalid cellSize: $cellSize" }
        require(columns in 1..MAX_DIMENSION && rows in 1..MAX_DIMENSION) { "Invalid grid size: ${columns}x$rows" }
        require(blockedCells.size == columns * rows) { "blockedCells size mismatch" }
    }

    fun isBlockedAt(col: Int, row: Int): Boolean {
        if (col < 0 || col >= columns || row < 0 || row >= rows) return false
        return blockedCells[row * columns + col].toInt() != 0
    }

    /** World-space footprint; touching an edge is not an overlap. */
    fun blocksBuilding(left: Float, top: Float, right: Float, bottom: Float): Boolean {
        if (right <= left || bottom <= top) return false
        val startCol = floor(left * invCellSize).toInt().coerceIn(0, columns - 1)
        val endCol = (ceil(right * invCellSize).toInt() - 1).coerceIn(0, columns - 1)
        val startRow = floor(top * invCellSize).toInt().coerceIn(0, rows - 1)
        val endRow = (ceil(bottom * invCellSize).toInt() - 1).coerceIn(0, rows - 1)
        if (endCol < startCol || endRow < startRow) return false
        val cells = blockedCells
        val cols = columns
        for (row in startRow..endRow) {
            val base = row * cols
            for (col in startCol..endCol) {
                if (cells[base + col].toInt() != 0) return true
            }
        }
        return false
    }

    /** Blocks entering a restricted cell while allowing units already inside to move out. */
    fun blocksMovement(fromX: Float, fromY: Float, toX: Float, toY: Float): Boolean {
        if (!blocksMovement) return false
        val inv = invCellSize
        val startCol = floor(fromX * inv).toInt()
        val startRow = floor(fromY * inv).toInt()
        val endCol = floor(toX * inv).toInt()
        val endRow = floor(toY * inv).toInt()
        // Fast path: 95%+ of per-tick unit steps stay inside the same coarse cell.
        if (startCol == endCol && startRow == endRow) return false
        if (isBlockedAt(startCol, startRow)) return false
        // Fast path for adjacent single-cell step (covers almost all remaining steps).
        val dc = endCol - startCol
        val dr = endRow - startRow
        if (dc >= -1 && dc <= 1 && dr >= -1 && dr <= 1) {
            return isBlockedAt(endCol, endRow)
        }
        val dx = toX - fromX
        val dy = toY - fromY
        val distance = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        val steps = max(1, ceil(distance * inv * 2f).toInt()).coerceAtMost(256)
        val stepInv = 1f / steps
        for (step in 1..steps) {
            val t = step * stepInv
            val x = fromX + dx * t
            val y = fromY + dy * t
            if (isBlockedAt(floor(x * inv).toInt(), floor(y * inv).toInt())) return true
        }
        return false
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SyncedAreaGrid) return false
        return maskHash == other.maskHash &&
            cellSize == other.cellSize &&
            columns == other.columns &&
            rows == other.rows &&
            blocksMovement == other.blocksMovement &&
            blockedCells.contentEquals(other.blockedCells)
    }

    override fun hashCode(): Int {
        var result = cellSize.hashCode()
        result = 31 * result + columns
        result = 31 * result + rows
        result = 31 * result + blocksMovement.hashCode()
        result = 31 * result + maskHash
        return result
    }

    companion object {
        const val MAX_DIMENSION = 4_096
    }
}

/**
 * Pure-data simulation rule hints published by a host-authoritative mode and replicated to peers.
 * Contains no gameplay-mode concepts — only generic ceasefire team pairs and a per-team area grid.
 */
data class SyncedRoomRulesState(
    val ceasefirePairs: List<Pair<Int, Int>> = emptyList(),
    val areaGrid: SyncedAreaGrid? = null,
)

/**
 * Registry bridging host-authoritative extensions to local [NativeDiplomacyRules] and [AreaRestrictions]
 * across both the host (all teams) and extension-less remote guests (replicated via core engine protocol).
 *
 * Per-tick simulation queries ([AreaRestrictions.blocksBuilding] / [AreaRestrictions.blocksMovement] /
 * [NativeDiplomacyRules.ceasefire]) read a lock-free immutable snapshot for zero contention at 20+ players.
 */
object SyncedRoomRules {
    private const val MATRIX_SIZE = 64

    private class RuntimeSnapshot(
        val hasHosted: Boolean = false,
        val ceasefireMatrix: BooleanArray? = null,
        val hostedPublicGrid: SyncedAreaGrid? = null,
        val hostedGridsFast: Array<SyncedAreaGrid?> = arrayOfNulls(MATRIX_SIZE),
        val hostedGridsOverflow: Map<Int, SyncedAreaGrid> = emptyMap(),
        val remoteGrid: SyncedAreaGrid? = null,
    ) {
        fun gridFor(team: Int, localTeamProvider: () -> Int): SyncedAreaGrid? = if (hasHosted) {
            val priv = if (team in 0 until MATRIX_SIZE) hostedGridsFast[team] else hostedGridsOverflow[team]
            priv ?: hostedPublicGrid
        } else if (team == localTeamProvider()) {
            remoteGrid
        } else {
            null
        }
    }

    private val lock = Any()
    private var hostedPublic: SyncedRoomRulesState? = null
    private val hostedPrivate = HashMap<Int, SyncedRoomRulesState>()
    private var remoteState: SyncedRoomRulesState? = null
    private var areaRegistration: AutoCloseable? = null

    @Volatile
    private var snapshot: RuntimeSnapshot = RuntimeSnapshot()

    /** Internal engine bridge hooks wired by the core runtime. */
    @Volatile
    var localTeamIdProvider: () -> Int = { 0 }

    @Volatile
    var onHostPublish: ((targetTeamId: Int?, resolveForTeam: (Int) -> SyncedRoomRulesState?) -> Unit)? = null

    fun publishForTeam(state: SyncedRoomRulesState?, teamId: Int? = null) {
        val changed = synchronized(lock) {
            if (teamId == null) {
                if (hostedPublic == state) return
                hostedPublic = state
            } else {
                val prev = hostedPrivate[teamId]
                if (prev == state) return
                if (state == null) hostedPrivate.remove(teamId) else hostedPrivate[teamId] = state
            }
            rebuildSnapshotLocked()
            true
        }
        if (!changed) return
        onHostPublish?.invoke(teamId) { peerTeam ->
            synchronized(lock) { effectiveHostedLocked(peerTeam) }
        }
    }

    /**
     * Atomically updates all teams in a single lock acquisition and single ceasefire-matrix rebuild,
     * avoiding O(N) redundant hook rebuilds in 20+ player matches.
     */
    fun publishBatch(ceasefirePairs: List<Pair<Int, Int>>, gridsByTeam: Map<Int, SyncedAreaGrid?>) {
        val changedTeams = ArrayList<Int>()
        var publicChanged = false
        val basePublic = SyncedRoomRulesState(ceasefirePairs, areaGrid = null)
        synchronized(lock) {
            if (hostedPublic != basePublic) {
                hostedPublic = basePublic
                publicChanged = true
            }
            // Remove stale private entries for teams no longer having a custom grid.
            val staleKeys = hostedPrivate.keys.filter { it !in gridsByTeam || gridsByTeam[it] == null }
            for (k in staleKeys) {
                hostedPrivate.remove(k)
                changedTeams += k
            }
            for ((teamId, grid) in gridsByTeam) {
                if (grid == null) continue
                val next = SyncedRoomRulesState(ceasefirePairs, grid)
                if (hostedPrivate[teamId] != next) {
                    hostedPrivate[teamId] = next
                    changedTeams += teamId
                }
            }
            if (!publicChanged && changedTeams.isEmpty()) return
            rebuildSnapshotLocked()
        }
        val publisher = onHostPublish ?: return
        if (publicChanged) {
            publisher.invoke(null) { peerTeam ->
                synchronized(lock) { effectiveHostedLocked(peerTeam) }
            }
        } else {
            for (teamId in changedTeams) {
                publisher.invoke(teamId) { peerTeam ->
                    synchronized(lock) { effectiveHostedLocked(peerTeam) }
                }
            }
        }
    }

    fun hostedSnapshotFor(teamId: Int): SyncedRoomRulesState? = synchronized(lock) {
        effectiveHostedLocked(teamId)
    }

    fun applyRemote(state: SyncedRoomRulesState?) {
        synchronized(lock) {
            if (remoteState == state) return
            remoteState = state
            rebuildSnapshotLocked()
        }
    }

    fun clearPlayer(teamId: Int) {
        synchronized(lock) {
            if (hostedPrivate.remove(teamId) != null) rebuildSnapshotLocked()
        }
    }

    fun clearMatch() {
        val hadHosted = synchronized(lock) {
            val any = hostedPublic != null || hostedPrivate.isNotEmpty()
            hostedPublic = null
            hostedPrivate.clear()
            remoteState = null
            rebuildSnapshotLocked()
            any
        }
        if (hadHosted) {
            onHostPublish?.invoke(null) { null }
        }
    }

    private fun effectiveHostedLocked(teamId: Int): SyncedRoomRulesState? =
        hostedPrivate[teamId] ?: hostedPublic

    private fun rebuildSnapshotLocked() {
        val hasHosted = hostedPublic != null || hostedPrivate.isNotEmpty()
        val hasRemote = remoteState != null
        if (!hasHosted && !hasRemote) {
            snapshot = RuntimeSnapshot()
            NativeDiplomacyRules.clear()
            areaRegistration?.close()
            areaRegistration = null
            return
        }

        // Collect ceasefire pairs into a fast O(1) lookup matrix.
        val matrix = BooleanArray(MATRIX_SIZE * MATRIX_SIZE)
        var anyCeasefire = false
        fun markPairs(pairs: List<Pair<Int, Int>>) {
            for (i in pairs.indices) {
                val pair = pairs[i]
                val a = pair.first
                val b = pair.second
                if (a in 0 until MATRIX_SIZE && b in 0 until MATRIX_SIZE && a != b) {
                    matrix[a * MATRIX_SIZE + b] = true
                    matrix[b * MATRIX_SIZE + a] = true
                    anyCeasefire = true
                }
            }
        }
        if (hasHosted) {
            hostedPublic?.ceasefirePairs?.let(::markPairs)
            for (entry in hostedPrivate.values) markPairs(entry.ceasefirePairs)
        } else {
            remoteState?.ceasefirePairs?.let(::markPairs)
        }

        val fastGrids = arrayOfNulls<SyncedAreaGrid>(MATRIX_SIZE)
        var overflow: HashMap<Int, SyncedAreaGrid>? = null
        var anyAreaGrid = hostedPublic?.areaGrid != null || remoteState?.areaGrid != null
        if (hasHosted) {
            for ((teamId, state) in hostedPrivate) {
                val g = state.areaGrid ?: continue
                anyAreaGrid = true
                if (teamId in 0 until MATRIX_SIZE) fastGrids[teamId] = g
                else {
                    if (overflow == null) overflow = HashMap()
                    overflow[teamId] = g
                }
            }
        }

        val nextSnap = RuntimeSnapshot(
            hasHosted = hasHosted,
            ceasefireMatrix = if (anyCeasefire) matrix else null,
            hostedPublicGrid = hostedPublic?.areaGrid,
            hostedGridsFast = fastGrids,
            hostedGridsOverflow = overflow ?: emptyMap(),
            remoteGrid = remoteState?.areaGrid,
        )
        snapshot = nextSnap

        if (!anyCeasefire) {
            NativeDiplomacyRules.clear()
        } else {
            NativeDiplomacyRules.ceasefire = { left, right ->
                val table = snapshot.ceasefireMatrix
                table != null && left in 0 until MATRIX_SIZE && right in 0 until MATRIX_SIZE &&
                    table[left * MATRIX_SIZE + right]
            }
        }

        if (!anyAreaGrid) {
            areaRegistration?.close()
            areaRegistration = null
        } else if (areaRegistration == null) {
            areaRegistration = AreaRestrictions.register(object : AreaRestrictions.Policy {
                override fun blocksBuilding(team: Int, left: Float, top: Float, right: Float, bottom: Float): Boolean {
                    val grid = snapshot.gridFor(team, localTeamIdProvider) ?: return false
                    return grid.blocksBuilding(left, top, right, bottom)
                }

                override fun blocksMovement(team: Int, fromX: Float, fromY: Float, toX: Float, toY: Float): Boolean {
                    val grid = snapshot.gridFor(team, localTeamIdProvider) ?: return false
                    return grid.blocksMovement(fromX, fromY, toX, toY)
                }
            })
        }
    }
}
