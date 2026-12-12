/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.game.impl

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.ai.AI
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit as NativeUnit
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.aoi.api.runtime.ProtectedSessionBridge
import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.game.rules.ScheduledSimMutation
import io.github.rwpp.api.game.rules.SyncedSimMutation
import io.github.rwpp.api.game.rules.SyncedSimulationMutations
import io.github.rwpp.api.game.rules.TeamAllianceEntry
import io.github.rwpp.api.logging.logger
import kotlin.math.min
import kotlinx.coroutines.launch

private val simMutLog = logger()

/**
 * Deterministic lockstep scheduler & executor for host-authoritative [SyncedSimMutation]s.
 *
 * - In **lockstep multiplayer** (Direct & RCN), host mutations are assigned `targetTick = max(network.nextBlockingFrame, engine.simulationTick + 1)`
 *   at the start of `updateAllGame(F)` and broadcast over [ExtensionDataProtocol] *before* the next
 *   native Packet 10 unlocks that frame on guests. Both host and every RWPP guest execute the exact
 *   same mutation at the start of `targetTick`, avoiding desyncs and resync waits.
 * - In **AOI / FilteredSync** sessions, the host executes immediately and broadcasts `targetTick = -1`
 *   so AOI guests update native team alliance/shared-control metadata immediately on the game thread.
 * - In **singleplayer / sandbox**, mutations apply immediately on the game thread even when paused.
 */
object SyncedSimulationExecutor {
    private const val MAX_QUEUED_MUTATIONS = 256
    private val lock = Any()

    private val pendingHostMutations = ArrayDeque<SyncedSimMutation>()
    private val scheduled = ArrayList<ScheduledSimMutation>()
    private val allianceOverrides = LinkedHashMap<Int, TeamAllianceEntry>()
    private var nextSequence = 1L
    private var lastObservedResyncCount = -1
    private var lastAppliedRemoteSeq = 0L

    @Volatile
    internal var onHostBroadcast: ((ScheduledSimMutation) -> Unit)? = null

    @Volatile
    internal var mutationApplierOverride: ((GameEngine, SyncedSimMutation, Boolean) -> Unit)? = null

    fun install() {
        SyncedSimulationMutations.onHostEnqueue = ::enqueueHost
    }

    fun clearMatchState() {
        synchronized(lock) {
            pendingHostMutations.clear()
            scheduled.clear()
            allianceOverrides.clear()
            nextSequence = 1L
            lastObservedResyncCount = -1
            lastAppliedRemoteSeq = 0L
        }
    }

    /** Called by host-authoritative extensions (from any thread) to request a synced mutation. */
    fun enqueueHost(mutation: SyncedSimMutation) {
        synchronized(lock) {
            if (pendingHostMutations.size >= MAX_QUEUED_MUTATIONS) {
                simMutLog.warn("Dropping excess host simulation mutation (queue limit reached): {}", mutation)
                return
            }
            pendingHostMutations.addLast(mutation)
        }
        // In singleplayer/sandbox (even while paused), apply on the game thread right away instead
        // of waiting for the next unpaused tick.
        val engine = GameEngine.getInstance()
        val network = engine?.networkEngine
        if (engine != null && (network == null || !network.networked)) {
            GameScope.launch(GameMainDispatcher) {
                val current = GameEngine.getInstance() ?: return@launch
                if (current.networkEngine?.networked == true) return@launch
                drainSingleplayerImmediate(current)
            }
        }
    }

    /** Called by [ExtensionDataProtocol] when an authoritative host sends a [ScheduledSimMutation]. */
    fun receiveRemote(message: ScheduledSimMutation) {
        val isAoiGuest = ProtectedSessionBridge.current.nativeGuest
        if (isAoiGuest || message.targetTick < 0) {
            val accepted = synchronized(lock) {
                if (message.sequence <= lastAppliedRemoteSeq) false
                else {
                    lastAppliedRemoteSeq = message.sequence
                    true
                }
            }
            if (!accepted) return
            GameScope.launch(GameMainDispatcher) {
                val engine = GameEngine.getInstance() ?: return@launch
                runCatching { applyMutation(engine, message.mutation, isAoiGuest = isAoiGuest) }
                    .onFailure { simMutLog.warn("Failed to apply immediate synced simulation mutation", it) }
            }
            return
        }

        synchronized(lock) {
            if (message.sequence <= lastAppliedRemoteSeq) return
            if (scheduled.any { it.sequence == message.sequence }) return
            if (scheduled.size >= MAX_QUEUED_MUTATIONS) {
                simMutLog.warn("Dropping remote simulation mutation seq={} (queue full)", message.sequence)
                return
            }
            insertSortedLocked(message)
        }
    }

    /**
     * Snapshot payload for late-negotiated peers: returns any still-pending future lockstep mutations
     * plus (in AOI sessions) the latest host alliance overrides.
     */
    fun snapshotMessagesForPeer(currentTick: Int): List<ScheduledSimMutation> = synchronized(lock) {
        val out = ArrayList<ScheduledSimMutation>()
        if (ProtectedSessionBridge.current.nativeHost && allianceOverrides.isNotEmpty()) {
            out += ScheduledSimMutation(
                targetTick = -1,
                sequence = nextSequence++,
                mutation = SyncedSimMutation.SetTeamAlliances(allianceOverrides.values.toList()),
            )
        }
        for (item in scheduled) {
            if (item.targetTick > currentTick) out += item
        }
        out
    }

    /** Runs at HEAD of `RWGameEngine.updateAllGame(F)` before checksums, commands, caches, and fog. */
    fun beforeTick(engine: GameEngine) {
        val network = engine.networkEngine
        val tick = engine.simulationTick

        // Discard already-baked mutations if a client just loaded an authoritative resync save.
        if (network != null && network.networked && !network.isServer) {
            val resyncs = network.resyncCount
            synchronized(lock) {
                if (lastObservedResyncCount >= 0 && resyncs != lastObservedResyncCount) {
                    val dropped = scheduled.removeAll { it.targetTick in 0..tick }
                    if (dropped) {
                        simMutLog.info("Cleared stale scheduled mutations <= tick {} after resync #{}", tick, resyncs)
                    }
                }
                lastObservedResyncCount = resyncs
            }
        }

        // Host: schedule or immediately execute queued host mutations.
        if (network == null || !network.networked || network.isServer) {
            val drained: List<SyncedSimMutation> = synchronized(lock) {
                if (pendingHostMutations.isEmpty()) emptyList()
                else ArrayList<SyncedSimMutation>(pendingHostMutations.size).also { list ->
                    while (pendingHostMutations.isNotEmpty()) list += pendingHostMutations.removeFirst()
                }
            }
            if (drained.isNotEmpty()) {
                val isAoiHost = ProtectedSessionBridge.current.nativeHost
                val isLockstepHost = network != null && network.networked && network.gameStarted && !isAoiHost
                if (!isLockstepHost) {
                    val broadcasts = if (isAoiHost) ArrayList<ScheduledSimMutation>(drained.size) else null
                    for (mutation in drained) {
                        recordOverrides(mutation)
                        runCatching { applyMutation(engine, mutation, isAoiGuest = false) }
                            .onFailure { simMutLog.warn("Failed to apply host simulation mutation", it) }
                        if (broadcasts != null) {
                            val seq = synchronized(lock) { nextSequence++ }
                            broadcasts += ScheduledSimMutation(targetTick = -1, sequence = seq, mutation = mutation)
                        }
                    }
                    broadcasts?.forEach { msg -> onHostBroadcast?.invoke(msg) }
                } else {
                    val targetTick = maxOf(network.nextBlockingFrame, tick + 1)
                    val toBroadcast = ArrayList<ScheduledSimMutation>(drained.size)
                    synchronized(lock) {
                        for (mutation in drained) {
                            recordOverridesLocked(mutation)
                            val item = ScheduledSimMutation(targetTick = targetTick, sequence = nextSequence++, mutation = mutation)
                            insertSortedLocked(item)
                            toBroadcast += item
                        }
                    }
                    val broadcaster = onHostBroadcast
                    if (broadcaster != null) {
                        for (item in toBroadcast) broadcaster.invoke(item)
                    }
                }
            }
        }

        // Execute all mutations due at or before this tick in strict (targetTick, sequence) order.
        val due: List<ScheduledSimMutation> = synchronized(lock) {
            if (scheduled.isEmpty() || scheduled[0].targetTick > tick) {
                emptyList()
            } else {
                val ready = ArrayList<ScheduledSimMutation>()
                val iterator = scheduled.iterator()
                while (iterator.hasNext()) {
                    val item = iterator.next()
                    if (item.targetTick > tick) break
                    iterator.remove()
                    ready += item
                    if (network != null && !network.isServer && item.sequence > lastAppliedRemoteSeq) {
                        lastAppliedRemoteSeq = item.sequence
                    }
                }
                ready
            }
        }
        for (item in due) {
            runCatching { applyMutation(engine, item.mutation, isAoiGuest = false) }
                .onFailure { simMutLog.warn("Failed to apply scheduled mutation seq={} at tick {}", item.sequence, tick, it) }
        }
    }

    private fun drainSingleplayerImmediate(engine: GameEngine) {
        val drained = synchronized(lock) {
            if (pendingHostMutations.isEmpty()) emptyList()
            else ArrayList<SyncedSimMutation>(pendingHostMutations.size).also { list ->
                while (pendingHostMutations.isNotEmpty()) list += pendingHostMutations.removeFirst()
            }
        }
        for (mutation in drained) {
            runCatching { applyMutation(engine, mutation, isAoiGuest = false) }
                .onFailure { simMutLog.warn("Failed to apply singleplayer simulation mutation", it) }
        }
    }

    private fun recordOverrides(mutation: SyncedSimMutation) = synchronized(lock) {
        recordOverridesLocked(mutation)
    }

    private fun recordOverridesLocked(mutation: SyncedSimMutation) {
        if (mutation is SyncedSimMutation.SetTeamAlliances) {
            for (entry in mutation.entries) {
                allianceOverrides[entry.teamId] = entry
            }
        }
    }

    private fun insertSortedLocked(item: ScheduledSimMutation) {
        var idx = scheduled.size
        while (idx > 0) {
            val prev = scheduled[idx - 1]
            if (prev.targetTick < item.targetTick ||
                (prev.targetTick == item.targetTick && prev.sequence <= item.sequence)
            ) {
                break
            }
            idx--
        }
        scheduled.add(idx, item)
    }

    internal fun applyMutation(engine: GameEngine, mutation: SyncedSimMutation, isAoiGuest: Boolean) {
        mutationApplierOverride?.let {
            it.invoke(engine, mutation, isAoiGuest)
            return
        }
        when (mutation) {
            is SyncedSimMutation.SetTeamAlliances -> applyTeamAlliances(engine, mutation.entries)
            is SyncedSimMutation.TransferCredits -> {
                if (!isAoiGuest) applyCreditTransfer(mutation.fromTeam, mutation.toTeam, mutation.amount)
            }
            is SyncedSimMutation.TransferUnitsInArea -> {
                if (!isAoiGuest) applyUnitAreaTransfer(mutation)
            }
            is SyncedSimMutation.SetSharedControl -> applySharedControl(engine, mutation.teamId, mutation.enabled)
            is SyncedSimMutation.SetTeamFrozen -> {
                if (!isAoiGuest) applyTeamFrozen(engine, mutation.teamId, mutation.frozen)
            }
        }
    }

    private fun getTeamSafe(id: Int): Team? {
        if (id < 0 || id >= Team.totalTeamSlots) return null
        return Team.getTeam(id)
    }

    private fun applyTeamAlliances(engine: GameEngine, entries: List<TeamAllianceEntry>) {
        if (entries.isEmpty()) return
        var anyChanged = false
        for (entry in entries) {
            val team = getTeamSafe(entry.teamId) ?: continue
            if (team.allyTeam != entry.allyTeam || team.explicitAllyTeam != entry.explicitAllyTeam) {
                team.allyTeam = entry.allyTeam
                team.explicitAllyTeam = entry.explicitAllyTeam
                anyChanged = true
            }
        }
        if (!anyChanged) return

        // Deterministically drop active hostile targets & attack orders between newly allied units.
        val units = NativeUnit.unitList
        for (i in 0 until units.size) {
            val unit = units[i] as? OrderableUnit ?: continue
            if (unit.dead) continue
            val unitTeam = unit.team ?: continue
            val currentTarget = unit.attackTarget
            if (currentTarget != null) {
                val targetTeam = currentTarget.team
                if (targetTeam != null && unitTeam.isSameTeam(targetTeam)) {
                    unit.attackTarget = null
                }
            }
            val wp = unit.currentWaypoint
            if (wp != null && wp.type == WaypointType.attack) {
                val wpTeam = wp.targetUnit?.team
                if (wpTeam != null && unitTeam.isSameTeam(wpTeam)) {
                    unit.clearWaypoints()
                }
            }
        }

        runCatching { Team.rebuildTeamList() }
        val network = engine.networkEngine
        if (network != null && network.isServer) {
            runCatching { network.updateTeamStatuses() }
        }
    }

    private fun applyCreditTransfer(fromTeam: Int, toTeam: Int, amount: Double) {
        if (!amount.isFinite() || amount <= 0.0) return
        val source = getTeamSafe(fromTeam) ?: return
        val target = getTeamSafe(toTeam) ?: return
        val paid = min(amount, source.credits).coerceAtLeast(0.0)
        source.credits -= paid
        target.credits += paid
    }

    private fun applyUnitAreaTransfer(op: SyncedSimMutation.TransferUnitsInArea) {
        val target = getTeamSafe(op.toTeam) ?: return
        val units = NativeUnit.unitList
        for (i in 0 until units.size) {
            val unit = units[i] as? NativeUnit ?: continue
            if (unit.dead || unit.team?.teamId != op.fromTeam) continue
            if (unit.x < op.left || unit.x > op.right || unit.y < op.top || unit.y > op.bottom) continue
            unit.setTeam(target)
        }
    }

    private fun applySharedControl(engine: GameEngine, teamId: Int, enabled: Boolean) {
        val team = getTeamSafe(teamId) ?: return
        team.sharedControlEnabled = enabled
        val network = engine.networkEngine
        if (network != null && network.isServer) {
            runCatching {
                network.markPlayerListDirty()
                network.updateTeamStatuses()
            }
        }
    }

    private fun applyTeamFrozen(engine: GameEngine, teamId: Int, frozen: Boolean) {
        val team = getTeamSafe(teamId) ?: return
        if (team is AI) {
            team.aiUpdatePaused = frozen
        }
        if (frozen) {
            engine.commandController?.localPendingCommands?.removeAll { command ->
                (command as? CommandControllerCommand)?.team?.teamId == teamId
            }
            val units = NativeUnit.unitList
            for (i in 0 until units.size) {
                val unit = units[i] as? OrderableUnit ?: continue
                if (unit.dead || unit.team?.teamId != teamId) continue
                unit.clearWaypoints()
            }
        }
    }
}
