/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.core

import io.github.rwpp.api.aoi.host.GroupRecoveryBudget

/** Sends native inputs for admitted components, with baselines at admission and recovery boundaries. */
class NativeRoomGroupStream(private val engine: EngineAdapter, private val tickHz: Int, private val fullWorld: Boolean = false) {
    class Peer {
        internal var groups = emptyMap<Long, SimulationGroup>()
        internal var teams = emptyMap<Int, GroupTeamState>()
        internal val baseline = HashMap<Int, ByteArray>()
        internal val requested = LinkedHashSet<GroupRef>()
        internal val budget = GroupRecoveryBudget(globalIntervalNanos = RECOVERY_BATCH_INTERVAL_NANOS)
        internal val recentTopology = HashMap<Long, Long>()
        internal val nextAuthorityCheck = HashMap<GroupRef, Long>()
        internal var reset = true
        internal var fullRecovery = false

        fun recover(refs: List<GroupRef>) {
            refs.filterTo(requested) { groups[it.id]?.ref == it }
        }

        fun recoverAll() { fullRecovery = true }

        fun restart() {
            requested.clear()
            reset = true
        }
    }

    private var indexedTick = -1L
    private var indexedGroups = emptyMap<Long, SimulationGroup>()
    private val digests = HashMap<GroupRef, GroupDigest>()

    fun send(
        room: HybridRoom,
        frame: PlayerFrame,
        peer: Peer,
        feedback: (Map<Long, Int>, Float, Boolean) -> GroupFeedback?,
        send: (ByteArray) -> Unit,
    ) {
        val now = System.nanoTime()
        val reset = peer.reset || peer.fullRecovery && peer.budget.canServeFull(now)
        val projection = if (reset) room.resync(frame.playerId) else frame.projection
        if (reset) send(WireCodec.groupReset(room.tick))
        if (projection.full || projection.upserts.isNotEmpty() || projection.forgotten.isNotEmpty() ||
            projection.deltas.isNotEmpty()
        ) WireCodec.encodeProjection(projection).forEach(send)
        val identities = room.identities(frame.playerId)
        val admitted = identities.keys
        val input = engine.groupFrame()
        check(input.tick == room.tick)
        if (input.tick != indexedTick) {
            indexedGroups = input.groups.flatMap { group -> group.members.map { it to group } }.toMap()
            digests.clear()
            indexedTick = input.tick
        }
        val current = admitted.asSequence().mapNotNull(indexedGroups::get).distinctBy { it.ref.id }
            .filter { it.members.all(admitted::contains) }.associateBy { it.ref.id }
        val previous = if (reset) emptyMap() else peer.groups
        val changed = current.values.filter { previous[it.ref.id] != it }
        val retired = previous.values.filter { current[it.ref.id]?.ref != it.ref }.map { it.ref }
        val previousMembers = previous.values.flatMapTo(HashSet()) { it.members }
        val commands = if (reset) emptyList() else input.commands.mapNotNull { engine.projectGroupCommand(it, admitted) }
        val currentRefs = current.values.mapTo(HashSet()) { it.ref }
        peer.budget.retain(currentRefs)
        peer.requested.retainAll(currentRefs)
        val enteredHandles = projection.upserts.mapTo(HashSet()) { it.handle }
        val newGroups = current.values.filter { group ->
            group.members.any { id -> id !in previousMembers || identities[id] in enteredHandles }
        }.mapTo(HashSet()) { it.ref }
        val boundaryGroups = if (reset) emptySet() else predictionBoundaries(
            peer, input.tick, frame.playerId, previous, current, changed, commands,
        )
        val crossings = engine.discontinuousUnits().mapNotNull { id -> indexedGroups[id]?.ref }
        val authoritativeBaselines = newGroups + boundaryGroups + crossings.filter { current[it.id]?.ref == it }
        val recovered = if (reset) emptyList() else peer.budget.eligible(peer.requested - authoritativeBaselines, now)
        val required = if (reset) currentRefs else authoritativeBaselines + recovered
        val checkpointRefs = if (fullWorld) globalCheckpoints(peer, input.tick, current.values, required) else required
        if (reset) peer.baseline.clear()
        if (checkpointRefs.isNotEmpty()) {
            val members = current.values.filter { it.ref in checkpointRefs }.flatMapTo(HashSet()) { it.members }
            val selected = identities.filterKeys(members::contains)
            val state = if (fullWorld) engine.globalCheckpoint(selected, admitted, reset) else engine.nativeCheckpoint(selected)
            NativeStateCodec.encode(state, peer.baseline)
                .forEach { send(WireCodec.encodeNative(it)) }
            peer.requested.removeAll(checkpointRefs)
            peer.budget.markServed(recovered, now)
        }
        val teams = room.teamsFor(admitted)
        val teamStates = if (fullWorld) input.teams else input.teams.filter { it.team in teams }
        val dueDigests = current.values.filter { group ->
            if (fullWorld) {
                input.tick % maxOf(1, tickHz / 4) == 0L
            } else {
                group.ref !in checkpointRefs && input.tick % tickHz == group.ref.id % tickHz
            }
        }
        val unchecked = dueDigests.filter { it.ref !in digests }
        if (unchecked.isNotEmpty()) engine.groupDigests(unchecked).associateByTo(digests) { it.ref }
        val currentDigests = dueDigests.mapNotNull { digests[it.ref] }
        val delivery = input.copy(
            groups = changed,
            retired = retired,
            commands = commands,
            paths = if (reset) emptyList() else input.paths.filter { it.unitId in admitted },
            births = if (reset) emptyList() else engine.projectGroupBirths(input.births, admitted + previousMembers),
            digests = currentDigests,
            teams = teamStates.filter { reset || checkpointRefs.isNotEmpty() || peer.teams[it.team] != it },
            feedback = feedback(identities, input.stepDelta, reset),
        )
        GroupProtocol.encode(delivery).forEach { send(WireCodec.encodeGroup(it)) }
        peer.groups = current
        peer.teams = teamStates.associateBy { it.team }
        if (reset) {
            peer.recentTopology.clear()
            if (peer.fullRecovery) peer.budget.markFullServed(now)
            peer.reset = false
            peer.fullRecovery = false
        }
    }

    private fun globalCheckpoints(
        peer: Peer, tick: Long, groups: Collection<SimulationGroup>, required: Set<GroupRef>,
    ): Set<GroupRef> {
        // Native mods and map triggers can change serialized fields outside the command journal.
        // Rotate whole-component checkpoints while the ordinary command timeline keeps running.
        val interval = (3L * tickHz).coerceAtLeast(1)
        val schedule = peer.nextAuthorityCheck
        schedule.keys.retainAll(groups.mapTo(HashSet()) { it.ref })
        val due = groups.filter { group -> (schedule[group.ref] ?: Long.MAX_VALUE) <= tick && group.ref !in required }
            .sortedBy { schedule.getValue(it.ref) }
        val result = required.toMutableSet()
        var members = 0
        for ((ref, groupMembers, _) in due) {
            if (members > 0 && members + groupMembers.size > GLOBAL_CORRECTION_MEMBERS) break
            result.add(ref)
            members += groupMembers.size
        }
        for (group in groups) {
            if (group.ref in result) {
                val spread = if (group.ref in schedule) 0L else Math.floorMod(group.ref.id, interval)
                schedule[group.ref] = tick + interval + spread
            } else schedule.putIfAbsent(group.ref, tick + interval + Math.floorMod(group.ref.id, interval))
        }
        return result
    }

    private fun predictionBoundaries(
        peer: Peer,
        tick: Long,
        playerId: Int,
        previous: Map<Long, SimulationGroup>,
        current: Map<Long, SimulationGroup>,
        changed: List<SimulationGroup>,
        commands: List<GroupCommand>,
    ): Set<GroupRef> {
        val oldest = tick - PREDICTION_TOPOLOGY_WINDOW
        peer.recentTopology.values.removeIf { it < oldest }
        changed.forEach { group ->
            if (previous[group.ref.id]?.ref != group.ref) {
                group.members.forEach { peer.recentTopology[it] = tick }
            }
        }
        if (peer.recentTopology.isEmpty()) return emptySet()
        val localUnits = commands.asSequence().filter { it.playerId == playerId && it.sequence >= 0 }
            .flatMap { it.unitIds.asSequence() }.toHashSet()
        if (localUnits.isEmpty()) return emptySet()

        // A local order can anchor several groups. If one of them crossed a topology boundary,
        // send the current authority state for the whole order with its journal entry.
        val affected = localUnits.toMutableSet()
        previous.values.filter { group -> group.members.any(localUnits::contains) }
            .forEach { affected.addAll(it.members) }
        val targets = current.values.filter { group -> group.members.any(affected::contains) }
        if (targets.none { group -> group.members.any(peer.recentTopology::containsKey) }) return emptySet()
        return targets.mapTo(HashSet()) { it.ref }
    }

    companion object {
        const val RECOVERY_BATCH_INTERVAL_NANOS = 100_000_000L
        private const val PREDICTION_TOPOLOGY_WINDOW = 12L
        private const val GLOBAL_CORRECTION_MEMBERS = 32
    }
}
