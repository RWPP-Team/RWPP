/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.rules

/** Target alliance assignment for a single native team slot. */
data class TeamAllianceEntry(
    val teamId: Int,
    val allyTeam: Int,
    val explicitAllyTeam: Boolean,
)

/**
 * Pure-data simulation mutation requested by a host-authoritative mode and replicated so host and
 * every RWPP guest execute it deterministically without waiting for a desync resync save.
 */
sealed interface SyncedSimMutation {
    data class SetTeamAlliances(val entries: List<TeamAllianceEntry>) : SyncedSimMutation

    data class TransferCredits(
        val fromTeam: Int,
        val toTeam: Int,
        val amount: Double,
    ) : SyncedSimMutation

    data class TransferUnitsInArea(
        val fromTeam: Int,
        val toTeam: Int,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) : SyncedSimMutation

    data class SetSharedControl(
        val teamId: Int,
        val enabled: Boolean,
    ) : SyncedSimMutation

    data class SetTeamFrozen(
        val teamId: Int,
        val frozen: Boolean,
    ) : SyncedSimMutation
}

/**
 * A [SyncedSimMutation] bound to a lockstep simulation tick (`targetTick >= 0`) or immediate
 * application (`targetTick < 0`, used in non-lockstep / AOI sessions).
 */
data class ScheduledSimMutation(
    val targetTick: Int,
    val sequence: Long,
    val mutation: SyncedSimMutation,
)

/**
 * Host-to-engine bridge for lockstep-synchronized simulation mutations.
 *
 * Host-authoritative extensions enqueue mutations through [enqueue]; `rwpp-core-engine` schedules
 * them on the upcoming native lockstep frame (`nextBlockingFrame`), broadcasts them to all RWPP
 * peers before that frame is released, and executes them identically at the start of that tick.
 */
object SyncedSimulationMutations {
    /** Wired by `rwpp-core-engine` at startup. */
    @Volatile
    var onHostEnqueue: ((SyncedSimMutation) -> Unit)? = null

    /** Enqueues a host-authoritative simulation mutation. Returns `true` if handled by the engine bridge. */
    fun enqueue(mutation: SyncedSimMutation): Boolean {
        val handler = onHostEnqueue ?: return false
        handler.invoke(mutation)
        return true
    }
}
