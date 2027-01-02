/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.rwml.StockTypes

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Tree
import com.corrodinggames.rts.game.units.buildings.Factory
import com.corrodinggames.rts.game.units.custom.CustomTag
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.gameFramework.GameObject
import com.corrodinggames.rts.gameFramework.effects.EffectEmitter
import com.corrodinggames.rts.gameFramework.network.InputNetStream
import com.corrodinggames.rts.gameFramework.network.InputNetStreamMissing
import com.corrodinggames.rts.gameFramework.network.OutputNetStream
import com.corrodinggames.rts.gameFramework.utility.DeferredArrayListChange
import com.corrodinggames.rts.gameFramework.utility.DeferredArrayListChangeType
import io.github.rwpp.api.aoi.accessor.CommandScopeAccess
import io.github.rwpp.api.aoi.accessor.OrderableUnitPathAccess
import io.github.rwpp.api.aoi.client.network.CommandIntent
import io.github.rwpp.api.aoi.client.network.CommandSubmission
import io.github.rwpp.api.aoi.client.network.GroupDelivery
import io.github.rwpp.api.aoi.core.*
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** A native tactical world, without remote AI, global fog discovery or mission simulation. */
class LocalGroupSimulation(private val engine: RWGameEngine, private val projection: NativeProjection) {
    private val workFeedback = NativeRoomFeedback.Guest()

    fun productionProgress(factory: Factory, item: com.corrodinggames.rts.game.units.buildings.BuildQueueItem): Float? =
        projection.handle(factory)?.let { workFeedback.productionProgress(it, factory, item) }

    fun constructionProgress(unit: GameUnit): Float? = projection.handle(unit)?.let(workFeedback::constructionProgress)
    private data class Pending(
        val intent: CommandIntent,
        val submission: CommandSubmission,
        var accepted: Boolean? = null,
        val predictedAt: Long,
    )
    private val pending = LinkedHashMap<Long, Pending>()
    private var lastCheckpoint: NativeStateFrame? = null
    private val finishedShells = LinkedHashMap<Long, Long>()
    private val projectileTicks = java.util.IdentityHashMap<Projectile, Long>()
    private data class GroupAnchor(
        val ref: GroupRef,
        val members: Set<Long>,
        val state: NativeStateFrame,
        val teamCredits: Map<Int, Double>,
        val ordinal: Long,
    )
    private data class PredictionAnchor(val tick: Long, val ordinal: Long, val components: Map<GroupRef, GroupAnchor>)
    private data class BirthOrigin(val parentId: Long, val tick: Long)
    private val groups = LinkedHashMap<GroupRef, SimulationGroup>()
    private val groupByUnit = HashMap<Long, GroupRef>()
    private val anchors = LinkedHashMap<Long, PredictionAnchor>()
    private var predictionOrdinal = 0L
    private val rejectedPredictions = LinkedHashSet<Long>()
    private val journal = java.util.ArrayDeque<GroupDelivery>()
    private val resync = LinkedHashSet<GroupRef>()
    private val awaitingResyncRefs = LinkedHashSet<GroupRef>()
    private val resyncBudget = GroupResyncBudget(maxBatch = WireCodec.MAX_GROUP_RESYNC)
    private val nativeResyncBudget = GroupResyncBudget(
        globalIntervalNanos = NativeRoomGroupStream.RECOVERY_BATCH_INTERVAL_NANOS,
        maxBatch = WireCodec.MAX_GROUP_RESYNC,
    )
    val hasPendingResync: Boolean
        get() = awaitingResyncRefs.isNotEmpty() || resync.isNotEmpty() || locallyLostGroups.isNotEmpty()
    private val authorityTeams = LinkedHashMap<Int, GroupTeamState>()
    private val deferredRollbackDisable = LinkedHashSet<GroupRef>()
    private val birthOrigins = java.util.IdentityHashMap<GameObject, BirthOrigin>()
    private val emitterLineage = EffectEmitterLineage()
    private val localEmitters = java.util.Collections.newSetFromMap(
        java.util.IdentityHashMap<EffectEmitter, Boolean>(),
    )
    private val emitterTicks = java.util.IdentityHashMap<EffectEmitter, Long>()
    private val objectBatch = ArrayList<GameObject>()

    /** Long.compare keeps the ordering free of Kotlin's boxing comparator. */
    private object UpdateOrder : Comparator<GameObject> {
        override fun compare(left: GameObject, right: GameObject): Int = left.id.compareTo(right.id)
    }

    private var productionCommitStarted = false
    private var committingFrame = false
    var retainedCheckpoints = 0L
        private set
    var restoredCheckpoints = 0L
        private set
    var suppressedBirths = 0L
        private set
    var maxAdvanceNanos = 0L
        private set
    var maxCheckpointNanos = 0L
        private set
    var commitP50Nanos = 0L
        private set
    var commitP95Nanos = 0L
        private set
    var commitP99Nanos = 0L
        private set
    var committedFrames = 0L
        private set
    var matchedDigests = 0L
        private set
    var mismatchedDigests = 0L
        private set
    var atomicRestores = 0L
        private set
    var predictionReplays = 0L
        private set
    var birthMissing = 0L
        private set
    private val tickHz get() = SessionMode.simulationTickHz
    var tick = -1L
        private set
    private val commitDurations = LongArray(COMMIT_TIMING_WINDOW)
    private var commitDurationCount = 0
    private var commitDurationCursor = 0
    private var commitsSincePercentiles = 0

    fun predict(intent: CommandIntent, submission: CommandSubmission) {
        pending[submission.sequence] = Pending(intent, submission, predictedAt = tick)
        if (productionCommitStarted && tick >= 0) {
            val anchor = capturePredictionAnchor(intent)
            if (anchor != null) {
                anchors[submission.sequence] = anchor
                issue(intent)
            }
        }
    }
    fun receipts(receipts: List<CommandReceipt>) {
        val rejected = HashSet<Int>()
        receipts.forEach { receipt ->
            pending[receipt.sequence]?.let {
                it.accepted = receipt.accepted
                if (!receipt.accepted) {
                    pending.remove(receipt.sequence)
                    rejected.addAll(it.intent.unitHandles)
                }
            }
        }
        if (rejected.isNotEmpty()) {
            if (productionCommitStarted) {
                receipts.filterNot { it.accepted }.forEach { receipt ->
                    if (anchors.containsKey(receipt.sequence)) rejectedPredictions.add(receipt.sequence)
                }
            }
        }
    }

    /** Consume one reliable authority frame. Returns true after restoring a checkpoint for existing groups. */
    fun commit(delivery: GroupDelivery): Boolean {
        val began = System.nanoTime()
        var committed = false
        try {
            val restoredCheckpoint = commitFrame(delivery)
            committed = true
            return restoredCheckpoint
        } finally {
            val elapsed = System.nanoTime() - began
            maxAdvanceNanos = maxOf(maxAdvanceNanos, elapsed)
            if (committed) recordCommitDuration(elapsed)
        }
    }

    private fun recordCommitDuration(duration: Long) {
        commitDurations[commitDurationCursor] = duration
        commitDurationCursor = (commitDurationCursor + 1) % commitDurations.size
        commitDurationCount = minOf(commitDurationCount + 1, commitDurations.size)
        if (++commitsSincePercentiles < COMMIT_PERCENTILE_INTERVAL) return
        commitsSincePercentiles = 0
        val ordered = commitDurations.copyOf(commitDurationCount)
        ordered.sort()
        fun percentile(fraction: Double): Long {
            val rank = kotlin.math.ceil(fraction * ordered.size).toInt().coerceIn(1, ordered.size)
            return ordered[rank - 1]
        }
        commitP50Nanos = percentile(0.50)
        commitP95Nanos = percentile(0.95)
        commitP99Nanos = percentile(0.99)
    }

    private fun commitFrame(delivery: GroupDelivery): Boolean {
        val frame = delivery.frame
        if (delivery.reset) resetCommittedTimeline()
        applyStepDelta(frame)
        emitterLineage.acceptBirths(frame.tick, frame.births)
        if (!productionCommitStarted) {
            var restoredCheckpoint = false
            projection.authoritySnapshot(delivery.snapshot, delivery.checkpoint)
            ClientUnitSpatialOrder.prepare(engine)
            tick = frame.tick
            engine.simulationTick = frame.tick.toInt()
            engine.gameTimeMillis = frame.timeMillis
            engine.randomSeed = frame.randomSeed
            groups.clear()
            installGroupDefinitions(frame.groups)
            delivery.checkpoint?.let { checkpoint ->
                val covered = checkpoint.checkpointGroups(frame.groups)
                val ids = frame.groups.filter { it.ref in covered }.flatMapTo(HashSet()) { it.members }
                if (ids.isNotEmpty()) {
                    val unitStates = checkpoint.objects.filterNot { it.projectile }
                        .filter { projection.unit(it.handle)?.id in ids }
                    val restored = restoreSelective(
                        NativeStateFrame(
                            checkpoint.tick,
                            unitStates + checkpoint.objects.filter { it.projectile },
                            checkpoint.timeMillis,
                            checkpoint.randomSeed,
                        ),
                        ids,
                        includeAllProjectiles = delivery.reset && delivery.snapshot.player?.observer == true,
                    )
                    if (!restored) {
                        covered.forEach { ref ->
                            disabledGroups.add(ref)
                            resync.add(ref)
                            awaitingResyncRefs.add(ref)
                        }
                    } else {
                        restoredCheckpoint = true
                    }
                }
            }
            val coveredRefs = delivery.checkpoint?.checkpointGroups(frame.groups).orEmpty()
            frame.groups.filterNot { it.ref in coveredRefs }.forEach { group ->
                disabledGroups.add(group.ref)
                resync.add(group.ref)
                awaitingResyncRefs.add(group.ref)
            }
            lastCheckpoint = delivery.checkpoint
            productionCommitStarted = true
            applyServerTeams(delivery, replaceShadow = true)
            journal.addLast(delivery)
            trimJournal()
            if (SessionMode.nativeGuest) workFeedback.commit(frame, projection, delivery.reset)
            compareDigests(frame)
            committedFrames++
            return restoredCheckpoint
        }

        require(tick < Long.MAX_VALUE && frame.tick == tick + 1L) {
            "Expected committed tick ${tick + 1}, got ${frame.tick}"
        }
        val priorGroups = groups
        val topologyChanged = frame.groups.isNotEmpty() || frame.retired.isNotEmpty()
        val supersededGroups = LinkedHashSet<GroupRef>()
        val nextGroups = if (topologyChanged) LinkedHashMap(priorGroups).apply {
            frame.retired.forEach(::remove)
            frame.groups.forEach { changed ->
                keys.filter { it.id == changed.ref.id && it != changed.ref }.forEach { old ->
                    remove(old)
                    supersededGroups.add(old)
                }
                put(changed.ref, changed)
            }
        } else priorGroups
        val changedGroups = frame.groups.filter { next ->
            val old = priorGroups[next.ref]
            old == null || old.members != next.members
        }.mapTo(LinkedHashSet()) { it.ref }
        val selectedRollbackWork = selectRollbackWork(delivery, priorGroups, nextGroups)
        val rollbackPlan = isolateSafeRollbackWork(selectedRollbackWork, delivery, nextGroups)
        val rollbackWork = rollbackPlan.work
        val predictedSequencesThisFrame = if (delivery.playerId >= 0) {
            rollbackWork.flatMapTo(HashSet()) { it.sequences }
        } else {
            emptySet()
        }
        val replayRefs = rollbackWork.flatMapTo(LinkedHashSet()) { it.anchors.keys }
        val normalMemberIds = priorGroups.values.asSequence()
            .filter {
                it.ref !in replayRefs && (it.ref !in disabledGroups || it.ref in rollbackPlan.deferDisable)
            }
            .flatMap { it.members.asSequence() }
            .toMutableSet()
        // Components are the authority's simulation partition. Keep every admitted object in
        // the ordinary pass; the member filter is used only to isolate a component rollback.
        val normalUnits = projection.registeredUnits().filterIsInstance<OrderableUnit>()
        val admittedIds = normalUnits.mapTo(HashSet()) { it.id }
        val allCommittedIds = normalMemberIds.apply {
            addAll(
                admittedIds.filter { id ->
                    val ref = groupByUnit[id]
                    ref == null || (ref !in replayRefs && (ref !in disabledGroups || ref in rollbackPlan.deferDisable))
                },
            )
        }
        val commandReplayIds = rollbackWork.flatMapTo(HashSet()) { work ->
            work.anchors.values.flatMap { it.members }
        }
        engine.gameTimeMillis = frame.timeMillis
        engine.randomSeed = frame.randomSeed
        ClientUnitSpatialOrder.prepare(engine)
        // Native command issue belongs to the old simulation tick, after the authoritative
        // clock has advanced and before objects consume this frame.
        engine.simulationTick = tick.toInt()
        val commandsToIssue = frame.commands.filter { command ->
            !(command.playerId == delivery.playerId && command.sequence in predictedSequencesThisFrame) &&
                command.unitIds.none { it in commandReplayIds } && command.unitIds.none { id ->
                    groupByUnit[id]?.let {
                        it in replayRefs || (it in disabledGroups && it !in rollbackPlan.deferDisable)
                    } == true
                }
        }
        val speculativePaths = if (SessionMode.nativeGuest && anchors.isNotEmpty()) buildSet {
            for ((sequence, order) in pending) {
                if ((order.intent.kind != CommandKind.MOVE && order.intent.kind != CommandKind.REVERSE_MOVE) ||
                    order.intent.queued || sequence !in anchors ||
                    sequence in rejectedPredictions || sequence in predictedSequencesThisFrame
                ) continue
                for (handle in order.intent.unitHandles) {
                    val id = projection.unit(handle)?.id ?: continue
                    val group = groupByUnit[id] ?: continue
                    if (id in allCommittedIds && group !in disabledGroups) add(id)
                }
            }
        } else emptySet()
        CommittedPaths.beginFrame(frame.paths, frame.tick, normalUnits, speculativePaths)
        NativeBirthOrder.beginFrame(frame.births, frame.tick)
        committingFrame = true
        try {
            commandsToIssue.forEach { issueAuthority(it, delivery) }
            frame.commands.filter { command ->
                command.playerId == delivery.playerId && command.sequence in pending &&
                    command.sequence !in anchors && command.sequence !in predictedSequencesThisFrame
            }.forEach { command ->
                pending.remove(command.sequence)
                rejectedPredictions.remove(command.sequence)
            }
            CommittedPaths.prepareForUpdate()
            tick = frame.tick
            engine.simulationTick = frame.tick.toInt()
            Team.updateAllTeamCaches(frame.stepDelta)
            simulateObjects(allCommittedIds)
            updateGlobalFrame(allCommittedIds, frame.stepDelta)
        } finally {
            committingFrame = false
            birthMissing += NativeBirthOrder.missingCount.toLong()
            NativeBirthOrder.endFrame()
            CommittedPaths.endFrame()
        }

        // Incompatible rollbacks still receive this frame's complete command dispatch and
        // ordinary simulation. Stop them only after that pass while a whole-component baseline
        // is requested.
        disabledGroups.addAll(rollbackPlan.deferDisable)

        // The complete projection arrives only after the previous component set has consumed
        // its last tick. New epochs are then adopted and restored as whole components.
        val currentBirths = if (SessionMode.nativeGuest) frame.births.associateBy { it.simulationId } else emptyMap()
        projection.authoritySnapshot(delivery.snapshot, delivery.checkpoint) { unit ->
            val birth = currentBirths[unit.id]
            val origin = birthOrigins[unit]
            birth != null && origin?.tick == frame.tick && origin.parentId == birth.parentId
        }
        lastCheckpoint = delivery.checkpoint ?: lastCheckpoint
        journal.addLast(delivery)
        trimJournal()
        val checkpointRefs = delivery.checkpoint?.checkpointGroups(nextGroups.values.toList()).orEmpty()
        val restoredRefs = LinkedHashSet<GroupRef>()
        var restoredCheckpoint = false
        val reissueAfterCorrection = LinkedHashSet<Long>()
        val continuedBirthGroups = if (currentBirths.isNotEmpty()) {
            val live = projection.registeredUnits().filterNot { it.dead || it.removed }.associateBy { it.id }
            changedGroups.filterTo(HashSet()) { ref ->
                val members = nextGroups.getValue(ref).members
                members.any { it in currentBirths && groupByUnit[it] == null } && members.all { id ->
                    val unit = live[id] ?: return@all false
                    val previous = groupByUnit[id]
                    if (previous == null) {
                        val origin = birthOrigins[unit]
                        origin?.tick == frame.tick && currentBirths[id]?.parentId == origin.parentId
                    } else {
                        id in allCommittedIds && previous !in disabledGroups && previous !in awaitingResyncRefs &&
                            previous !in resync && id !in commandReplayIds
                    }
                }
            }
        } else emptySet()
        retainedCheckpoints += checkpointRefs.count { it in continuedBirthGroups }
        val coveredActive = checkpointRefs.filter { it in nextGroups.keys && it !in continuedBirthGroups }
        val restoresExistingTopology = coveredActive.any { it !in changedGroups }
        if (coveredActive.isNotEmpty()) {
            val coveredMembers = coveredActive.flatMapTo(HashSet()) { nextGroups.getValue(it).members }
            val relevant = delivery.checkpoint!!.objects.filter { state ->
                if (state.projectile) true else projection.unit(state.handle)?.id in coveredMembers
            }
            if (restoreSelective(
                    NativeStateFrame(frame.tick, relevant, frame.timeMillis, frame.randomSeed),
                    coveredMembers,
                    includeAllProjectiles = delivery.reset &&
                        (!SessionMode.visibilityRestricted || delivery.snapshot.player?.observer == true),
                )
            ) {
                restoredCheckpoint = restoresExistingTopology
                restoredRefs.addAll(coveredActive)
                reissueAfterCorrection.addAll(coveredMembers)
                awaitingResyncRefs.removeAll(coveredActive.toSet())
                resync.removeAll(coveredActive.toSet())
                coveredActive.forEach(::clearRecoveryBudget)
            } else {
                coveredActive.forEach { ref ->
                    disabledGroups.add(ref)
                    resync.add(ref)
                    awaitingResyncRefs.add(ref)
                }
            }
        }
        val locallyReusable = if (changedGroups.isEmpty()) emptySet() else {
            val unsafePreviousRefs = LinkedHashSet<GroupRef>().apply {
                addAll(disabledGroups)
                // A checksum discrepancy alone can keep simulating through a split or merge.
                if (!SessionMode.nativeGuest) addAll(resync)
                addAll(awaitingResyncRefs)
                addAll(deferredRollbackDisable)
                anchors.forEach { (sequence, anchor) ->
                    // Keep existing admitted units moving while a short native move prediction
                    // crosses a split or merge. The host supplies the new baseline with its reply.
                    val intent = pending[sequence]?.intent
                    val canContinue = SessionMode.nativeGuest &&
                        (intent?.kind == CommandKind.MOVE || intent?.kind == CommandKind.REVERSE_MOVE) && !intent.queued &&
                        frame.tick - anchor.tick <= MAX_TOPOLOGY_PREDICTION_TICKS &&
                        anchor.components.values.none { it.teamCredits.isNotEmpty() }
                    if (!canContinue) anchor.components.values.forEach { component ->
                        component.members.mapNotNullTo(this, groupByUnit::get)
                    }
                }
                rollbackWork.forEach { addAll(it.anchors.keys) }
            }
            GroupTopologyContinuity.reusableGroups(
                changedGroups.map(nextGroups::getValue),
                priorGroups.values,
                projection.registeredUnits().filterNot { it.dead || it.removed }.mapTo(HashSet()) { it.id },
                unsafePreviousRefs,
            ) - checkpointRefs
        }
        changedGroups.filterNot { it in restoredRefs || it in locallyReusable || it in continuedBirthGroups }.forEach { ref ->
            disabledGroups.add(ref)
            resync.add(ref)
            awaitingResyncRefs.add(ref)
        }
        disabledGroups.removeAll(restoredRefs)

        // A prediction anchor is valid only while the exact component epoch and membership
        // remain stable. Replay each affected component without touching any other group.
        rollbackWork.forEach { work ->
            val restoredWorkRefs = work.anchors.keys intersect restoredRefs
            if (restoredWorkRefs.isNotEmpty() && restoredWorkRefs.size != work.anchors.size) {
                work.anchors.keys.forEach { ref ->
                    disabledGroups.add(ref)
                    resync.add(ref)
                    awaitingResyncRefs.add(ref)
                }
                work.sequences.forEach(anchors::remove)
                work.consumeSequences.forEach { sequence ->
                    pending.remove(sequence)
                    rejectedPredictions.remove(sequence)
                }
                return@forEach
            }
            if (restoredWorkRefs.isNotEmpty()) {
                work.sequences.forEach(anchors::remove)
                work.consumeSequences.forEach { sequence ->
                    pending.remove(sequence)
                    rejectedPredictions.remove(sequence)
                }
                val restoredMembers = work.anchors.values.filter { it.ref in restoredRefs }
                    .flatMapTo(HashSet()) { it.members }
                reissueAfterCorrection.addAll(restoredMembers)
                return@forEach
            }
            val earliest = work.anchors.values.minWithOrNull(
                compareBy<GroupAnchor> { it.state.tick }.thenBy { it.ordinal },
            ) ?: return@forEach
            if (tick - earliest.state.tick > MAX_JOURNAL_TICKS ||
                journal.none { it.frame.tick == earliest.state.tick + 1L }
            ) {
                work.anchors.keys.forEach { ref ->
                    resync.add(ref)
                    awaitingResyncRefs.add(ref)
                    disabledGroups.add(ref)
                }
                work.sequences.forEach { sequence ->
                    pending.remove(sequence)
                    anchors.remove(sequence)
                    rejectedPredictions.remove(sequence)
                }
                return@forEach
            }
            var restored = true
            val rollbackMembers = work.anchors.values.flatMapTo(LinkedHashSet()) { it.members }
            val unitsBeforeRestore = projection.registeredUnits().associateBy { it.id }
            val presentationPositions = rollbackMembers.mapNotNull { id ->
                unitsBeforeRestore[id]?.let { id to (it.x to it.y) }
            }.toMap()
            work.anchors.values.forEach { anchor ->
                removeBornAfter(anchor)
            }
            val anchorTicks = work.anchors.values.map { it.state.tick }.toSet()
            val anchorOrdinals = work.anchors.values.map { it.ordinal }.toSet()
            val mergedBaseline = if (anchorTicks.size == 1 && anchorOrdinals.size == 1) {
                combineAnchorStates(work.anchors.values.toList())
            } else {
                null
            }
            if (mergedBaseline == null || !restoreSelective(mergedBaseline, rollbackMembers, smooth = false)) {
                restored = false
            }
            if (!restored) {
                work.anchors.keys.forEach { ref ->
                    resync.add(ref)
                    awaitingResyncRefs.add(ref)
                    disabledGroups.add(ref)
                }
                work.sequences.forEach { sequence ->
                    pending.remove(sequence)
                    anchors.remove(sequence)
                    rejectedPredictions.remove(sequence)
                }
                return@forEach
            }
            restoreEarliestTeamCredits(work.anchors.values)
            CommittedPaths.rewind()
            val memberIds = work.anchors.values.flatMapTo(LinkedHashSet()) { it.members }
            val frames = journal.filter { it.frame.tick > earliest.state.tick && it.frame.tick <= tick }
            val latestTick = tick
            frames.forEach { replayDelivery ->
                if (replayDelivery.frame.tick < latestTick) {
                    ReplayPresentation.suppress { replayComponentFrame(replayDelivery, memberIds) }
                } else {
                    replayComponentFrame(replayDelivery, memberIds)
                }
            }
            projection.rebindNativeBirths()
            val unitsAfterReplay = projection.registeredUnits().associateBy { it.id }
            memberIds.forEach { id ->
                val unit = unitsAfterReplay[id] ?: return@forEach
                val previous = presentationPositions[id] ?: return@forEach
                RenderCorrections.correct(unit, previous.first, previous.second)
            }
            predictionReplays += frames.size.toLong()
            // Keep the shared timeline at the latest authoritative frame. Component replay only
            // changes its own native objects and never rewinds another component's clock.
            engine.simulationTick = tick.toInt()
            engine.gameTimeMillis = frame.timeMillis
            engine.randomSeed = frame.randomSeed
            work.sequences.forEach(anchors::remove)
            work.consumeSequences.forEach { sequence ->
                pending.remove(sequence)
                rejectedPredictions.remove(sequence)
            }
            reissueAfterCorrection.addAll(memberIds)
        }

        if (topologyChanged) installGroupDefinitions(nextGroups.values)
        (frame.retired + supersededGroups).forEach { retired ->
            disabledGroups.remove(retired)
            resync.remove(retired)
            awaitingResyncRefs.remove(retired)
            clearRecoveryBudget(retired)
        }
        applyServerTeams(delivery)
        if (rollbackWork.isNotEmpty()) authorityTeams.values.forEach(::applyTeamState)
        if (reissueAfterCorrection.isNotEmpty()) reissuePending(reissueAfterCorrection)
        if (SessionMode.nativeGuest) discardUnadmittedBirths()
        pruneBirthLineage()
        NativeObstacleCosts.flush(engine)
        if (SessionMode.nativeGuest) workFeedback.commit(frame, projection, delivery.reset)
        if (SessionMode.nativeGuest) {
            val predicted = if (anchors.isEmpty()) emptySet() else anchors.keys.flatMapTo(HashSet()) {
                pending[it]?.intent?.unitHandles.orEmpty()
            }
            projection.reconcileSamples(predicted)
            refreshLostGroups()
        }
        compareDigests(frame)
        NativeUnitAccounting.reconcile(engine)
        committedFrames++
        return restoredCheckpoint
    }

    private data class RollbackWork(
        val anchors: Map<GroupRef, GroupAnchor>,
        val sequences: Set<Long>,
        val consumeSequences: Set<Long>,
    )
    private data class RollbackPlan(val work: List<RollbackWork>, val deferDisable: Set<GroupRef>)

    private val disabledGroups = LinkedHashSet<GroupRef>()
    private val suspectDigests = HashSet<GroupRef>()
    private val locallyLostGroups = LinkedHashSet<GroupRef>()

    private fun refreshLostGroups() {
        locallyLostGroups.clear()
        for (unit in projection.registeredUnits()) {
            if (unit.dead || unit.removed) groupByUnit[unit.id]?.let(locallyLostGroups::add)
        }
    }

    fun drainResync(nowNanos: Long): List<GroupRef> {
        if (!SessionMode.nativeGuest) return resyncBudget.reserve(awaitingResyncRefs + resync, nowNanos)
        val urgent = disabledGroups + locallyLostGroups
        return nativeResyncBudget.reserve(urgent, nowNanos).ifEmpty {
            resyncBudget.reserve(awaitingResyncRefs + resync - urgent, nowNanos)
        }
    }

    private fun clearRecoveryBudget(ref: GroupRef) {
        suspectDigests.remove(ref)
        resyncBudget.clear(ref)
        nativeResyncBudget.clear(ref)
    }

    private fun resetCommittedTimeline() {
        if (SessionMode.nativeGuest) discardUnadmittedBirths()
        pending.clear()
        lastCheckpoint = null
        finishedShells.clear()
        projectileTicks.clear()
        groups.clear()
        groupByUnit.clear()
        anchors.clear()
        predictionOrdinal = 0L
        rejectedPredictions.clear()
        journal.clear()
        resync.clear()
        awaitingResyncRefs.clear()
        resyncBudget.clearAll()
        nativeResyncBudget.clearAll()
        authorityTeams.clear()
        deferredRollbackDisable.clear()
        disabledGroups.clear()
        suspectDigests.clear()
        locallyLostGroups.clear()
        birthOrigins.clear()
        localEmitters.toList().forEach { it.destroy() }
        localEmitters.clear()
        emitterTicks.clear()
        emitterLineage.clear()
        tick = -1L
        productionCommitStarted = false
        NativeBirthOrder.clear()
        CommittedPaths.clear()
        RenderCorrections.clear()
        committedFrames = 0L
        matchedDigests = 0L
        mismatchedDigests = 0L
        retainedCheckpoints = 0L
        restoredCheckpoints = 0L
        suppressedBirths = 0L
        atomicRestores = 0L
        predictionReplays = 0L
        birthMissing = 0L
        resetTimingMetrics()
    }

    private fun resetTimingMetrics() {
        maxAdvanceNanos = 0L
        maxCheckpointNanos = 0L
        commitP50Nanos = 0L
        commitP95Nanos = 0L
        commitP99Nanos = 0L
        commitDurations.fill(0L)
        commitDurationCount = 0
        commitDurationCursor = 0
        commitsSincePercentiles = 0
    }

    private fun installGroupDefinitions(definitions: Collection<SimulationGroup>) {
        groups.clear()
        groupByUnit.clear()
        definitions.sortedBy { it.ref.id }.forEach { group ->
            val component = group.copy(members = group.members.sorted())
            groups[group.ref] = component
            component.members.forEach { id ->
                val previous = groupByUnit.put(id, group.ref)
                require(previous == null) { "Unit $id belongs to multiple committed groups: $previous, ${group.ref}" }
            }
        }
    }

    private fun selectRollbackWork(
        delivery: GroupDelivery,
        prior: Map<GroupRef, SimulationGroup>,
        next: Map<GroupRef, SimulationGroup>,
    ): List<RollbackWork> {
        deferredRollbackDisable.clear()
        val matching = if (delivery.playerId >= 0) {
            delivery.frame.commands.filter { it.playerId == delivery.playerId && it.sequence in anchors }
                .mapTo(LinkedHashSet()) { it.sequence }
        } else {
            emptySet()
        }
        val consumeSequences = LinkedHashSet<Long>().apply {
            addAll(matching)
            addAll(rejectedPredictions)
        }
        if (consumeSequences.isEmpty()) return emptyList()
        val candidates = LinkedHashMap<Long, PredictionAnchor>()
        consumeSequences.forEach { sequence -> anchors[sequence]?.let { candidates[sequence] = it } }
        // Rebase every outstanding local prediction that overlaps the correction. Its original
        // anchor includes the prediction itself and would otherwise be restored a second time.
        val refsToRebase = candidates.values.flatMapTo(LinkedHashSet()) { it.components.keys }
        var expanded: Boolean
        do {
            expanded = false
            anchors.forEach { (sequence, prediction) ->
                if (sequence !in candidates && pending[sequence]?.accepted != false &&
                    prediction.components.keys.any { it in refsToRebase }
                ) {
                    candidates[sequence] = prediction
                    if (refsToRebase.addAll(prediction.components.keys)) expanded = true
                }
            }
        } while (expanded)
        if (candidates.isEmpty()) return emptyList()
        val remaining = candidates.entries.map { it.key to it.value }.toMutableList()
        val work = ArrayList<RollbackWork>()
        while (remaining.isNotEmpty()) {
            val candidatesForRefs = ArrayList<Pair<Long, PredictionAnchor>>()
            val refs = LinkedHashSet<GroupRef>()
            candidatesForRefs += remaining.removeAt(0)
            refs += candidatesForRefs.single().second.components.keys
            var expanded: Boolean
            do {
                expanded = false
                val iterator = remaining.iterator()
                while (iterator.hasNext()) {
                    val candidate = iterator.next()
                    if (candidate.second.components.keys.any { it in refs }) {
                        candidatesForRefs += candidate
                        refs += candidate.second.components.keys
                        iterator.remove()
                        expanded = true
                    }
                }
            } while (expanded)
            val compatible = refs.isNotEmpty() && refs.all { ref ->
                val old = prior[ref]
                val current = next[ref]
                old != null && current != null && old.members == current.members &&
                    (groupByUnit.filterValues { it == ref }.keys == old.members.toSet())
            }
            val anchoredTeams = candidatesForRefs.flatMap { it.second.components.values }
                .flatMapTo(LinkedHashSet()) { it.teamCredits.keys }
            val registeredById = projection.registeredUnits().associateBy { it.id }
            val teamsClosed = anchoredTeams.isEmpty() || next.values.all { group ->
                val groupTeams = group.members.mapNotNull { id -> registeredById[id]?.team?.teamId }.toSet()
                groupTeams.none { it in anchoredTeams } || group.ref in refs
            }
            if (!compatible || !teamsClosed) {
                val anchoredMembers = candidatesForRefs.flatMapTo(HashSet()) { (_, prediction) ->
                    prediction.components.values.flatMap { it.members }
                }
                val replacementRefs = next.values.asSequence().filter { group -> group.members.any(anchoredMembers::contains) }
                    .mapTo(LinkedHashSet()) { it.ref }
                replacementRefs.forEach(resync::add)
                replacementRefs.forEach(awaitingResyncRefs::add)
                deferredRollbackDisable.addAll(replacementRefs)
                candidatesForRefs.forEach { (sequence, _) ->
                    anchors.remove(sequence)
                    if (sequence in consumeSequences) pending.remove(sequence)
                    if (sequence in consumeSequences) rejectedPredictions.remove(sequence)
                }
                continue
            }
            // Multiple predictions can overlap components. Collapse them into one atomic
            // rollback; for each component use the earliest pre-prediction baseline.
            val chosen = LinkedHashMap<GroupRef, GroupAnchor>()
            candidatesForRefs.forEach { (_, prediction) ->
                prediction.components.forEach { (ref, anchor) ->
                    val priorAnchor = chosen[ref]
                    if (priorAnchor == null || compareAnchor(anchor, priorAnchor) < 0) chosen[ref] = anchor
                }
            }
            val sequences = candidatesForRefs.mapTo(LinkedHashSet()) { it.first }
            work += RollbackWork(chosen, sequences, sequences.intersect(consumeSequences))
        }
        return coalesceRollbackWorkByTeams(work)
    }

    private fun isolateSafeRollbackWork(
        selected: List<RollbackWork>,
        delivery: GroupDelivery,
        next: Map<GroupRef, SimulationGroup>,
    ): RollbackPlan {
        if (selected.isEmpty()) return RollbackPlan(emptyList(), deferredRollbackDisable.toSet())
        val safe = ArrayList<RollbackWork>()
        val deferDisable = LinkedHashSet<GroupRef>().apply { addAll(deferredRollbackDisable) }
        val nextByUnit = HashMap<Long, GroupRef>()
        next.values.forEach { group -> group.members.forEach { nextByUnit[it] = group.ref } }
        val anchorOrder = compareBy<GroupAnchor> { it.state.tick }.thenBy { it.ordinal }
        val registeredById = projection.registeredUnits().associateBy { it.id }
        for (work in selected) {
            val earliest = work.anchors.values.minWithOrNull(anchorOrder)
            val members = work.anchors.values.flatMapTo(LinkedHashSet()) { it.members }
            val anchorTicks = work.anchors.values.map { it.state.tick }.toSet()
            val anchorOrdinals = work.anchors.values.map { it.ordinal }.toSet()
            val replayFrames = if (earliest == null) {
                emptyList()
            } else {
                (journal.toList() + delivery).filter {
                    it.frame.tick > earliest.state.tick && it.frame.tick <= delivery.frame.tick
                }
            }
            val crossingCommands = replayFrames.asSequence().flatMap { it.frame.commands.asSequence() }
                .filter { command ->
                    command.unitIds.any { it in members } && command.unitIds.any { it !in members }
                }.toList()
            val anchoredTeams = work.anchors.values.flatMapTo(LinkedHashSet()) { it.teamCredits.keys }
            val memberTeams = members.mapNotNullTo(HashSet()) { registeredById[it]?.team?.teamId }
            val economicReplayCommands = replayFrames.asSequence().flatMap { it.frame.commands.asSequence() }
                .filter { command ->
                    command.kind.isEconomicCommand() &&
                        (command.team in memberTeams || command.unitIds.any { it in members })
                }.toList()
            val incompleteEconomicCommands = economicReplayCommands.filter { command ->
                val targetRef = command.targetId?.let { nextByUnit[it] ?: groupByUnit[it] }
                command.team !in anchoredTeams ||
                    command.unitIds.any { it !in members } ||
                    (command.targetId != null && targetRef == null) ||
                    (command.kind.requiresEconomicTarget() && command.targetId == null) ||
                    (targetRef != null && targetRef !in work.anchors.keys) ||
                    (command.kind.requiresEconomicTarget() && targetRef == null)
            }
            if (anchorTicks.size > 1 || anchorOrdinals.size > 1 || crossingCommands.isNotEmpty() ||
                incompleteEconomicCommands.isNotEmpty()
            ) {
                val affectedRefs = LinkedHashSet<GroupRef>().apply { addAll(work.anchors.keys) }
                crossingCommands.flatMap { it.unitIds }.forEach { id ->
                    groupByUnit[id]?.let(affectedRefs::add)
                    nextByUnit[id]?.let(affectedRefs::add)
                }
                val incompleteTeams = incompleteEconomicCommands.mapTo(HashSet()) { it.team }
                next.values.filter { group ->
                    group.members.any { id ->
                        registeredById[id]?.team?.teamId?.let(incompleteTeams::contains) == true
                    }
                }.forEach { affectedRefs.add(it.ref) }
                incompleteEconomicCommands.forEach { command ->
                    command.unitIds.forEach { id ->
                        groupByUnit[id]?.let(affectedRefs::add)
                        nextByUnit[id]?.let(affectedRefs::add)
                    }
                    command.targetId?.let { id ->
                        groupByUnit[id]?.let(affectedRefs::add)
                        nextByUnit[id]?.let(affectedRefs::add)
                    }
                }
                affectedRefs.forEach(resync::add)
                affectedRefs.forEach(awaitingResyncRefs::add)
                deferDisable.addAll(affectedRefs)
                work.sequences.forEach { sequence ->
                    anchors.remove(sequence)
                    if (sequence in work.consumeSequences) {
                        pending.remove(sequence)
                        rejectedPredictions.remove(sequence)
                    }
                }
            } else {
                safe += work
            }
        }
        return RollbackPlan(safe, deferDisable)
    }

    private fun coalesceRollbackWorkByTeams(work: List<RollbackWork>): List<RollbackWork> {
        val merged = ArrayList<RollbackWork>()
        for (candidate in work) {
            var combined = candidate
            var joined: Boolean
            do {
                joined = false
                val iterator = merged.listIterator()
                while (iterator.hasNext()) {
                    val previous = iterator.next()
                    val previousTeams = previous.anchors.values.flatMapTo(HashSet()) { it.teamCredits.keys }
                    val candidateTeams = combined.anchors.values.flatMapTo(HashSet()) { it.teamCredits.keys }
                    if (previousTeams.any { it in candidateTeams }) {
                        combined = mergeRollbackWork(previous, combined)
                        iterator.remove()
                        joined = true
                    }
                }
            } while (joined)
            merged.add(combined)
        }
        return merged
    }

    private fun mergeRollbackWork(first: RollbackWork, second: RollbackWork): RollbackWork {
        val chosen = LinkedHashMap(first.anchors)
        second.anchors.forEach { (ref, anchor) ->
            val prior = chosen[ref]
            if (prior == null || compareAnchor(anchor, prior) < 0) chosen[ref] = anchor
        }
        return RollbackWork(
            chosen,
            LinkedHashSet<Long>().apply {
                addAll(first.sequences)
                addAll(second.sequences)
            },
            LinkedHashSet<Long>().apply {
                addAll(first.consumeSequences)
                addAll(second.consumeSequences)
            },
        )
    }

    private fun compareAnchor(left: GroupAnchor, right: GroupAnchor): Int {
        val tickOrder = left.state.tick.compareTo(right.state.tick)
        return if (tickOrder != 0) tickOrder else left.ordinal.compareTo(right.ordinal)
    }

    private fun capturePredictionAnchor(intent: CommandIntent): PredictionAnchor? {
        val selectedUnits = intent.unitHandles.mapNotNull(projection::unit)
        if (selectedUnits.size != intent.unitHandles.size || selectedUnits.isEmpty()) return null
        val registeredById = projection.registeredUnits().filterNot { it.dead || it.removed }.associateBy { it.id }
        val ids = selectedUnits.map { it.id }
        if (ids.any { it !in registeredById }) return null
        val refs = ids.mapNotNullTo(LinkedHashSet(), groupByUnit::get)
        if (refs.isEmpty() || ids.any { groupByUnit[it] == null }) return null
        if (refs.any(disabledGroups::contains)) return null

        val economicTeams = LinkedHashSet<Int>()
        if (intent.kind.isEconomicCommand()) {
            selectedUnits.forEach { unit ->
                economicTeams.add(unit.team?.teamId ?: return null)
            }
            intent.targetHandle?.let { handle ->
                val target = projection.unit(handle) ?: return null
                val targetRef = groupByUnit[target.id] ?: return null
                refs.add(targetRef)
            }
        }

        val liveProjectiles = Projectile.allProjectiles.filterIsInstance<Projectile>().filterNot { it.removed }
        var expanded: Boolean
        do {
            expanded = false
            for (ref in refs.toList()) {
                val component = groups[ref] ?: return null
                for (member in component.members) {
                    val unit = registeredById[member] ?: return null
                    val work = inspectEconomicWork(unit)
                    if (work.active) {
                        val teamId = unit.team?.teamId ?: return null
                        if (economicTeams.add(teamId)) expanded = true
                    }
                    for (targetId in work.targetIds) {
                        val targetRef = groupByUnit[targetId] ?: return null
                        if (refs.add(targetRef)) expanded = true
                    }
                }
            }
            if (economicTeams.isNotEmpty()) {
                groups.values.forEach { component ->
                    if (component.ref !in refs && component.members.any { member ->
                            registeredById[member]?.team?.teamId?.let(economicTeams::contains) == true
                        }
                    ) {
                        refs.add(component.ref)
                        expanded = true
                    }
                }
            }
        } while (expanded)

        val creditBaseline = LinkedHashMap<Int, Double>()
        economicTeams.sorted().forEach { teamId ->
            val team = Team.getTeam(teamId) ?: return null
            creditBaseline[teamId] = team.credits
        }
        val allMemberIds = LinkedHashSet<Long>()
        refs.forEach { ref ->
            val members = groups[ref]?.members ?: return null
            allMemberIds.addAll(members)
        }
        if (SessionMode.nativeGuest && anchors.values.any { anchor ->
                anchor.components.values.any { component ->
                    component.ref !in groups && component.members.any(allMemberIds::contains)
                }
            }
        ) return null
        if (allMemberIds.size > MAX_PREDICTION_UNITS) return null
        var estimatedObjects = allMemberIds.size.toLong()
        refs.forEach { ref ->
            val members = groups[ref]?.members ?: return null
            estimatedObjects += liveProjectiles.count { shell ->
                shell.sourceUnit?.id in members || shell.targetUnit?.id in members
            }
        }
        if (estimatedObjects > MAX_PREDICTION_OBJECTS) return null
        val allowedObjects = (registeredById.keys + liveProjectiles.map { it.id }).toSet()
        if (predictionOrdinal == Long.MAX_VALUE) error("Prediction ordinal exhausted")
        val ordinal = ++predictionOrdinal
        val components = LinkedHashMap<GroupRef, GroupAnchor>()
        var capturedObjects = 0L
        var capturedBytes = 0L
        for (ref in refs.sortedWith(compareBy<GroupRef> { it.id }.thenBy { it.epoch })) {
            val component = groups[ref] ?: return null
            val memberIds = component.members.toSet()
            val state = captureComponent(memberIds, registeredById, liveProjectiles, allowedObjects) ?: return null
            capturedObjects += state.objects.size.toLong()
            capturedBytes += state.objects.sumOf { it.bytes.size.toLong() }
            if (capturedObjects > MAX_PREDICTION_OBJECTS || capturedBytes > MAX_PREDICTION_BYTES) return null
            components[ref] = GroupAnchor(ref, memberIds, state, creditBaseline, ordinal)
        }
        return PredictionAnchor(tick, ordinal, components)
    }

    private data class EconomicWork(val active: Boolean, val targetIds: Set<Long>)

    private fun inspectEconomicWork(unit: GameUnit): EconomicWork {
        val targets = LinkedHashSet<Long>()
        var active = unit is Factory && !unit.isQueueEmpty
        val orderable = unit as? OrderableUnit
        if (orderable != null) {
            for (index in 0 until orderable.waypointCount) {
                val waypoint = orderable.getWaypoint(index) ?: continue
                when (waypoint.type?.name) {
                    "build", "repair", "reclaim", "triggerAction", "triggerActionWhenInRange" -> {
                        active = true
                        waypoint.getTargetUnit()?.takeIf { !it.dead && !it.removed }?.id?.let(targets::add)
                    }
                }
            }
        }
        return EconomicWork(active, targets)
    }

    private fun CommandKind.isEconomicCommand(): Boolean = this == CommandKind.BUILD || this == CommandKind.REPAIR ||
        this == CommandKind.RECLAIM || this == CommandKind.ACTION

    private fun CommandKind.requiresEconomicTarget(): Boolean =
        this == CommandKind.REPAIR || this == CommandKind.RECLAIM

    private fun combineAnchorStates(anchors: List<GroupAnchor>): NativeStateFrame? {
        if (anchors.isEmpty()) return null
        val tick = anchors.first().state.tick
        val ordinal = anchors.first().ordinal
        if (anchors.any { it.state.tick != tick || it.ordinal != ordinal }) return null
        val unitStates = LinkedHashMap<Long, NativeObjectState>()
        val shellStates = LinkedHashMap<Long, NativeObjectState>()
        for (anchor in anchors) {
            for (state in anchor.state.objects) {
                val states = if (state.projectile) shellStates else unitStates
                val old = states.putIfAbsent(state.simulationId, state)
                if (old != null && !old.bytes.contentEquals(state.bytes)) return null
            }
        }
        if (unitStates.size != anchors.flatMapTo(HashSet()) { it.members }.size) return null
        val shells = shellStates.values.sortedBy { it.simulationId }.mapIndexed { index, state ->
            state.copy(handle = Int.MIN_VALUE + index)
        }
        val first = anchors.minWithOrNull(compareBy<GroupAnchor> { it.state.tick }.thenBy { it.ordinal }) ?: return null
        return NativeStateFrame(
            tick,
            unitStates.values.sortedBy { it.simulationId } + shells,
            first.state.timeMillis,
            first.state.randomSeed,
        )
    }

    private fun restoreEarliestTeamCredits(anchors: Collection<GroupAnchor>) {
        val chosen = LinkedHashMap<Int, Pair<GroupAnchor, Double>>()
        anchors.sortedWith(compareBy<GroupAnchor> { it.state.tick }.thenBy { it.ordinal }).forEach { anchor ->
            anchor.teamCredits.forEach { (teamId, credits) ->
                val prior = chosen[teamId]
                if (prior == null || compareAnchor(anchor, prior.first) < 0) {
                    chosen[teamId] = anchor to credits
                }
            }
        }
        chosen.forEach { (teamId, value) -> Team.getTeam(teamId)?.credits = value.second }
    }

    private fun captureComponent(
        memberIds: Set<Long>,
        registeredById: Map<Long, GameUnit>,
        liveProjectiles: List<Projectile>,
        allowed: Set<Long>,
    ): NativeStateFrame? {
        val units = memberIds.mapNotNull { registeredById[it]?.takeIf { unit -> !unit.removed } }
        if (units.map { it.id }.toSet() != memberIds) return null
        val shells = liveProjectiles.filter { shell ->
            !shell.removed && (shell.sourceUnit?.id in memberIds || shell.targetUnit?.id in memberIds)
        }
        val objects = units + shells
        val result = ArrayList<NativeObjectState>(objects.size)
        units.forEach { unit ->
            val handle = projection.handle(unit) ?: return null
            result += captureNativeState(unit, handle, StockTypes.wireName(unit.unitTypeInterface), allowed, memberIds)
        }
        shells.forEachIndexed { index, shell ->
            result += captureNativeState(shell, Int.MIN_VALUE + index, "@projectile", allowed, memberIds)
        }
        return NativeStateFrame(tick, result, engine.gameTimeMillis, engine.randomSeed)
    }

    private fun captureNativeState(
        obj: GameObject,
        handle: Int,
        type: String,
        allowed: Set<Long>,
        memberIds: Set<Long>,
    ): NativeObjectState {
        val output = object : OutputNetStream(96) {
            override fun writeGameObject(value: GameObject?) {
                super.writeGameObject(value?.takeIf { it.id in allowed })
            }
            override fun writeGameObjectIfNotRemoved(value: GameObject?) {
                writeGameObject(value?.takeUnless { it.removed })
            }
        }
        obj.write(output)
        val unit = obj as? GameUnit
        return NativeObjectState(
            handle,
            obj.id,
            type,
            obj.x,
            obj.y,
            obj.height,
            (obj as? OrderableUnit)?.let {
                NativeCollisionStateSidecar.append(it, output.toByteArray(), memberIds, engine.simulationTick)
            } ?: output.toByteArray(),
            unit?.let { NativeContinuitySampler.sample(it, engine.gameTimeMillis) },
        )
    }

    private fun NativeStateFrame.checkpointGroups(definitions: List<SimulationGroup>): Set<GroupRef> {
        val present = objects.asSequence().filterNot { it.projectile }
            .mapNotNull { projection.unit(it.handle)?.id }.toSet()
        return definitions.filter { group -> group.members.all { it in present } }.mapTo(LinkedHashSet()) { it.ref }
    }

    private fun restoreSelective(
        frame: NativeStateFrame,
        memberIds: Set<Long>,
        smooth: Boolean = true,
        includeAllProjectiles: Boolean = false,
    ): Boolean {
        val began = System.nanoTime()
        return try {
            restoreSelectiveState(frame, memberIds, smooth, includeAllProjectiles).also { restored ->
                if (restored) restoredCheckpoints++
            }
        } finally {
            maxCheckpointNanos = maxOf(maxCheckpointNanos, System.nanoTime() - began)
        }
    }

    private fun restoreSelectiveState(
        frame: NativeStateFrame,
        memberIds: Set<Long>,
        smooth: Boolean,
        includeAllProjectiles: Boolean,
    ): Boolean {
        if (memberIds.isEmpty()) return false
        val unitStates = frame.objects.filterNot { it.projectile }
        if (unitStates.size != memberIds.size) return false
        val currentObjects = GameObject.fastGameObjectList.toList().filterIsInstance<GameObject>()
        val currentById = currentObjects.associateBy { it.id }
        val unitsById = LinkedHashMap<Long, GameUnit>()
        val unitObjectsByHandle = LinkedHashMap<Int, GameUnit>()
        for ((handle, simulationId) in unitStates) {
            val unit = projection.unit(handle)
                ?: currentById[simulationId] as? GameUnit
                ?: return false
            if (simulationId !in memberIds || unit.id != simulationId ||
                unitsById.put(simulationId, unit) != null
            ) {
                return false
            }
            unitObjectsByHandle[handle] = unit
        }
        if (unitsById.keys != memberIds) return false
        val collisionStates = HashMap<Long, NativeCollisionStateSidecar.State>()
        for (state in unitStates) {
            if (unitObjectsByHandle.getValue(state.handle) !is OrderableUnit) continue
            val collision = NativeCollisionStateSidecar.read(state.bytes, state.simulationId, memberIds)
                ?: return false
            if (collision.neighbors.any { (id, _) -> id !in unitsById } ||
                (collision.lastCollisionUnitId != 0L && collision.lastCollisionUnitId !in unitsById)
            ) {
                return false
            }
            collisionStates[state.simulationId] = collision
        }
        val oldPositions = if (smooth) {
            unitsById.mapValues { (_, unit) -> unit.x to unit.y }
        } else {
            emptyMap()
        }

        val shellStates = frame.objects.filter { it.projectile }
            .filter { includeAllProjectiles || shellStateBelongsTo(it, memberIds, currentById) }
        val savedShellIds = shellStates.mapTo(HashSet()) { it.simulationId }
        Projectile.allProjectiles.filterIsInstance<Projectile>().filter { shell ->
            !shell.removed && shell.id !in savedShellIds &&
                (includeAllProjectiles || shell.sourceUnit?.id in memberIds || shell.targetUnit?.id in memberIds)
        }.forEach(::removeNativeObject)

        val byId = currentObjects.associateBy { it.id }.toMutableMap()
        val restoreObjects = LinkedHashMap<Int, GameObject>()
        for ((handle, simulationId) in unitStates.sortedBy { it.simulationId }) {
            val unit = unitObjectsByHandle.getValue(handle)
            restoreObjects[handle] = unit
            byId[simulationId] = unit
        }
        for ((handle, simulationId) in shellStates.sortedBy { it.simulationId }) {
            val shell = currentObjects.firstOrNull { it.id == simulationId } as? Projectile
                ?: Projectile(false)
            shell.id = simulationId
            restoreObjects[handle] = shell
            byId[simulationId] = shell
        }
        GameObject.processNewObjects()
        // Rebuild after allocating missing projectiles so cross-references can resolve to every
        // admitted unit and shell, including objects outside the restored component.
        GameObject.fastGameObjectList.toList().filterIsInstance<GameObject>().forEach { byId[it.id] = it }
        val sharedQueries = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<com.corrodinggames.rts.gameFramework.path.Path, Boolean>(),
        )
        for (item in GameUnit.unitList) {
            val unit = item as? OrderableUnit ?: continue
            if (unit.removed || unit.id in memberIds) continue
            (unit as OrderableUnitPathAccess).veilPendingPath()?.let(sharedQueries::add)
        }
        frame.objects.sortedWith(compareBy<NativeObjectState> { it.projectile }.thenBy { it.simulationId })
            .forEach { state ->
                val obj = restoreObjects[state.handle] ?: return@forEach
                if (obj is GameUnit) {
                    Team.removeUnitFromCache(obj)
                    if (obj is OrderableUnit) {
                        val access = obj as OrderableUnitPathAccess
                        access.veilPendingPath()?.let {
                            NativePathMaintenance.abandon(engine.pathEngine, it, sharedQueries)
                        }
                        access.veilSetPendingPath(null)
                        obj.flowFieldFollower = null
                        obj.clearPathAndCollisionState()
                    }
                }
                val input = object : InputNetStream(state.bytes) {
                    override fun readGameObject(type: Class<*>): GameObject? =
                        byId[readLong()]?.takeIf(type::isInstance)
                    override fun readUnit(): GameUnit? = byId[readLong()] as? GameUnit
                    override fun readUnit(missing: InputNetStreamMissing): GameUnit? = readUnit()
                    override fun readOrderableUnit(): OrderableUnit? = byId[readLong()] as? OrderableUnit
                }.apply {
                    setVersion(96)
                    setProtocolVersion(176)
                }
                when (obj) {
                    is GameUnit -> obj.read(input)
                    is Projectile -> obj.read(input)
                    else -> error("Unsupported committed native object: ${obj.javaClass.name}")
                }
                obj.x = state.x
                obj.y = state.y
                obj.height = state.height
                if (obj is Projectile) projectileTicks.putIfAbsent(obj, frame.tick - 1L)
                if (obj is GameUnit) {
                    obj.unitAIDisabled = false
                    if (!obj.dead && !obj.removed) Team.addUnitToCache(obj)
                    engine.unitGeoIndex.updateUnitBucket(obj)
                    NativeObstacleCosts.observe(engine, obj)
                }
                if (obj is OrderableUnit) {
                    val collision = collisionStates[state.simulationId]
                        ?: error("Missing native collision sidecar for unit ${state.simulationId}")
                    check(NativeCollisionStateSidecar.restore(obj, collision, byId)) {
                        "Could not restore native collision sidecar for unit ${state.simulationId}"
                    }
                }
            }
        GameObject.processNewObjects()
        engine.unitGeoIndex.updateStaleUnitBuckets()
        NativeObstacleCosts.synchronize(engine)
        oldPositions.forEach { (id, position) ->
            RenderCorrections.correct(unitsById.getValue(id), position.first, position.second)
        }
        atomicRestores++
        return true
    }

    private fun shellStateBelongsTo(
        state: NativeObjectState,
        memberIds: Set<Long>,
        currentById: Map<Long, GameObject>,
    ): Boolean {
        val current = currentById[state.simulationId] as? Projectile
        if (current != null) {
            return current.sourceUnit?.id in memberIds || current.targetUnit?.id in memberIds
        }
        val probe = Projectile(true)
        probe.id = state.simulationId
        val input = object : InputNetStream(state.bytes) {
            override fun readGameObject(type: Class<*>): GameObject? = currentById[readLong()]?.takeIf(type::isInstance)
            override fun readUnit(): GameUnit? = currentById[readLong()] as? GameUnit
            override fun readUnit(missing: InputNetStreamMissing): GameUnit? = readUnit()
            override fun readOrderableUnit(): OrderableUnit? = currentById[readLong()] as? OrderableUnit
        }.apply {
            setVersion(96)
            setProtocolVersion(176)
        }
        probe.read(input)
        return probe.sourceUnit?.id in memberIds || probe.targetUnit?.id in memberIds
    }

    private fun removeNativeObject(obj: GameObject) {
        when (obj) {
            is GameUnit -> {
                Team.removeUnitFromCache(obj)
                obj.killAndRemove()
                NativeObstacleCosts.forget(obj)
            }

            is Projectile -> obj.destroy()

            else -> obj.destroy()
        }
        birthOrigins.remove(obj)
        if (obj is EffectEmitter) {
            localEmitters.remove(obj)
            emitterTicks.remove(obj)
        }
    }

    private fun discardUnadmittedBirths() {
        // Admission and component replay have completed. Units missing from the projection
        // have no command handle, even when native simulation gave them a provisional ID.
        val discarded = birthOrigins.keys.filterIsInstance<GameUnit>().filter { projection.handle(it) == null }
        if (discarded.isEmpty()) return
        discarded.forEach(::removeNativeObject)
        suppressedBirths += discarded.size
        GameObject.processNewObjects()
        engine.unitGeoIndex.updateStaleUnitBuckets()
    }

    private fun removeBornAfter(anchor: GroupAnchor) {
        val memberIds = anchor.members
        val anchorTick = anchor.state.tick
        val anchorIds = anchor.state.objects.mapTo(HashSet()) { it.simulationId }
        val live = GameObject.fastGameObjectList.toList().filterIsInstance<GameObject>()
        val removeIds = LinkedHashSet<Long>()
        var changed: Boolean
        do {
            changed = false
            journal.filter { it.frame.tick > anchorTick }.forEach { delivery ->
                delivery.frame.births.forEach { birth ->
                    if (birth.parentId in memberIds || birth.parentId in removeIds) {
                        if (removeIds.add(birth.simulationId)) changed = true
                    }
                }
            }
            birthOrigins.forEach { (obj, origin) ->
                if (origin.tick >= anchorTick && obj.id !in anchorIds &&
                    (origin.parentId in memberIds || origin.parentId in removeIds)
                ) {
                    if (removeIds.add(obj.id)) changed = true
                }
            }
        } while (changed)
        live.filter { it.id in removeIds }.forEach(::removeNativeObject)
    }

    /** One pass over the live object list into a reused buffer; no per-frame copy chain. */
    private fun collectSimulated(unitIds: Set<Long>, replay: Boolean): ArrayList<GameObject> {
        val buffer = objectBatch
        buffer.clear()
        val source = GameObject.fastGameObjectList
        val items: Array<out GameObject?> = source.items()
        for (index in source.indices) {
            val obj = items[index] ?: continue
            val keep = when (obj) {
                is GameUnit -> obj.id in unitIds || (!replay && obj is Tree)

                is Projectile ->
                    obj.sourceUnit?.id in unitIds || obj.targetUnit?.id in unitIds ||
                        (!replay && obj in projectileTicks)

                is EffectEmitter -> obj in localEmitters && (!replay || emitterBelongsTo(obj, unitIds))

                else -> false
            }
            if (keep) buffer.add(obj)
        }
        buffer.sortWith(UpdateOrder)
        return buffer
    }

    private fun simulateObjects(unitIds: MutableSet<Long>, replay: Boolean = false) {
        GameUnit.getNewUnits()
        val nativeObjects = GameObject.getNewObjects()
        CommittedPaths.snapshotPendingPathOwners()
        val batch = collectSimulated(unitIds, replay)
        val bornThisFrame = LinkedHashSet<Long>()
        for (obj in batch) {
            if (obj.removed) continue
            val parent = obj.id
            if (parent >= 0L) {
                NativeBirthOrder.enterParent(parent)
                try {
                    updateObject(obj, nativeObjects.changes, replay)
                } finally {
                    NativeBirthOrder.exitParent()
                }
            } else {
                updateObject(obj, nativeObjects.changes, replay)
            }
        }
        val activeParents = HashSet<Long>(unitIds)
        for (obj in batch) activeParents.add(obj.id)
        val changesAtRootEnd = nativeObjects.changes.size
        val newborns = (0 until changesAtRootEnd).mapNotNull { index ->
            val change = nativeObjects.changes[index] as DeferredArrayListChange
            if (change.type != DeferredArrayListChangeType.add) {
                null
            } else {
                change.`object` as? GameObject
            }
        }.filter { child ->
            !child.removed && (child is GameUnit || child is Projectile || child is EffectEmitter) &&
                (!replay || birthOrigins[child]?.parentId in activeParents)
        }.distinctBy { it.id }.sortedBy { it.id }
        newborns.forEach { child ->
            val parent = child.id
            if (parent >= 0L) {
                NativeBirthOrder.enterParent(parent)
                try {
                    updateObject(child, nativeObjects.changes, replay)
                } finally {
                    NativeBirthOrder.exitParent()
                }
            } else {
                updateObject(child, nativeObjects.changes, replay)
            }
            activeParents.add(child.id)
            if (child is GameUnit && birthOrigins[child]?.parentId in unitIds) bornThisFrame.add(child.id)
        }
        // These units already received their one birth-frame update above; add them to the
        // component scope for collision/event work without running a second update this frame.
        unitIds.addAll(bornThisFrame)
        // Match the native deferred-change pass: root-batch additions update once afterward;
        // objects created by that newborn pass are published now and stepped next committed tick.
        GameObject.processNewObjects()
        localEmitters.removeIf { it.removed }
        emitterTicks.keys.removeIf { it.removed }
        if (replay) {
            projectileTicks.keys.removeIf { it.removed }
        } else {
            projectileTicks.keys.removeIf { it.removed }
            finishedShells.entries.removeIf { it.value < tick }
            while (finishedShells.size > 8192) finishedShells.remove(finishedShells.keys.first())
        }
    }

    private fun applyStepDelta(frame: GroupTick) {
        engine.lastDeltaSpeed = frame.stepDelta
        engine.PENDING_float_I = frame.stepDelta + 2f
    }

    private fun updateGlobalFrame(unitIds: Set<Long>, stepDelta: Float) {
        ScopedGroupPostStep.updateCollisions(engine, unitIds)
        CustomUnit.PENDING_s(stepDelta)
        val hadCustomEvents = CustomUnit.unitEventQueue.size > 0
        ScopedGroupPostStep.processCustomEvents(unitIds, stepDelta)
        GameObject.processNewObjects()
        if (hadCustomEvents) {
            NativeObstacleCosts.synchronize(engine)
        } else {
            NativeObstacleCosts.synchronizeIfUnitCountChanged(engine)
        }
        NativeObstacleCosts.flush(engine)
        engine.groupController.update(stepDelta)
        NativePathMaintenance.deferUnfinished(engine.pathEngine)
        engine.pathEngine.update(stepDelta)
    }

    private fun replayComponentFrame(delivery: GroupDelivery, memberIds: MutableSet<Long>) {
        val frame = delivery.frame
        applyStepDelta(frame)
        emitterLineage.acceptBirths(frame.tick, frame.births)
        engine.gameTimeMillis = frame.timeMillis
        engine.randomSeed = frame.randomSeed
        engine.simulationTick = (frame.tick - 1L).toInt()
        tick = frame.tick
        val units = projection.registeredUnits().filterIsInstance<OrderableUnit>().filter { it.id in memberIds }
        CommittedPaths.beginFrame(frame.paths, frame.tick, units)
        NativeBirthOrder.beginFrame(frame.births, frame.tick)
        try {
            frame.commands.filter { command -> command.unitIds.any { it in memberIds } }
                .forEach { issueAuthority(it, delivery, recordReplay = false) }
            CommittedPaths.prepareForUpdate()
            engine.simulationTick = frame.tick.toInt()
            simulateObjects(memberIds, replay = true)
            ScopedGroupPostStep.updateCollisions(engine, memberIds)
            ScopedGroupPostStep.processCustomEvents(memberIds, frame.stepDelta)
            GameObject.processNewObjects()
            applyServerTeams(delivery, updateShadow = false)
            projection.rebindNativeBirths()
            NativeObstacleCosts.synchronize(engine)
        } finally {
            birthMissing += NativeBirthOrder.missingCount.toLong()
            NativeBirthOrder.endFrame()
            CommittedPaths.endFrame()
        }
    }

    private fun issueAuthority(command: GroupCommand, delivery: GroupDelivery, recordReplay: Boolean = true) {
        if (command.unitIds.isEmpty() || command.unitIds.distinct().size != command.unitIds.size) return
        val parentId = command.unitIds.minOrNull() ?: return
        val allUnits = projection.registeredUnits().filterIsInstance<OrderableUnit>().associateBy { it.id }
        val selected = command.unitIds.mapNotNull(allUnits::get)
        if (selected.size != command.unitIds.size ||
            selected.any {
                it.removed || it.dead || !NativeTeamControl.mayControl(Team.getTeam(command.team), it.team)
            }
        ) {
            return
        }
        val allowedObjects = GameObject.fastGameObjectList.toList().filterIsInstance<GameObject>()
            .filter { obj ->
                (obj is GameUnit && allUnits.containsKey(obj.id)) ||
                    (
                        obj is Projectile && !obj.removed &&
                            (obj.sourceUnit?.id in allUnits.keys || obj.targetUnit?.id in allUnits.keys)
                        )
            }.associateBy { it.id }
        val before = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<GameObject, Boolean>(),
        ).apply { addAll(GameObject.fastGameObjectList.toList().filterIsInstance<GameObject>()) }
        SessionMode.predictCommand {
            val native = engine.commandController.createCommand()
            val bytes = command.nativeBytes
            if (bytes != null) {
                val input = object : InputNetStream(bytes) {
                    override fun readGameObject(type: Class<*>): GameObject? =
                        allowedObjects[readLong()]?.takeIf(type::isInstance)
                    override fun readUnit(): GameUnit? = allowedObjects[readLong()] as? GameUnit
                    override fun readUnit(missing: InputNetStreamMissing): GameUnit? = readUnit()
                    override fun readOrderableUnit(): OrderableUnit? = allowedObjects[readLong()] as? OrderableUnit
                }.apply {
                    setVersion(96)
                    setProtocolVersion(176)
                }
                native.read(input)
                native.resolvePendingUnitIds()
                val resolved =
                    ((native as CommandScopeAccess).veilUnits() as List<*>).filterIsInstance<OrderableUnit>()
                if (native.team?.teamId != command.team || resolved.map { it.id } != command.unitIds ||
                    resolved.any { !NativeTeamControl.mayControl(native.team, it.team) }
                ) {
                    return@predictCommand
                }
                ((native as CommandScopeAccess).veilCachedPaths() as? MutableCollection<*>)?.clear()
                if (!native.rebuildAllowedTeamMask()) return@predictCommand
                native.applyQueuedActionBookkeeping()
                if (recordReplay) {
                }
                NativeBirthOrder.withParent(parentId) { native.issueCommand() }
                return@predictCommand
            }
            native.team = Team.getTeam(command.team) ?: return@predictCommand
            native.player = native.team
            selected.forEach(native::addUnit)
            val target = command.targetId?.let { targetId -> allUnits[targetId] }
            if (command.targetId != null && target == null) return@predictCommand
            if (!NativeOrders.configure(
                    native,
                    command.kind,
                    command.x,
                    command.y,
                    target,
                    command.actionId,
                    selected,
                    command.queued,
                    command.cancel,
                    command.attackMode,
                    command.finishNonBuild,
                    command.cancelDuplicate,
                ) || !native.rebuildAllowedTeamMask()
            ) {
                return@predictCommand
            }
            native.applyQueuedActionBookkeeping()
            if (recordReplay) {
            }
            NativeBirthOrder.withParent(parentId) { native.issueCommand() }
        }
        captureIssuedBirths(parentId, before)
    }

    private fun applyServerTeams(
        delivery: GroupDelivery,
        replaceShadow: Boolean = false,
        updateShadow: Boolean = true,
    ) {
        if (replaceShadow && updateShadow) authorityTeams.clear()
        val teams = delivery.frame.teams
        if (teams.isNotEmpty()) {
            teams.forEach { state ->
                if (updateShadow) authorityTeams[state.team] = state
                applyTeamState(state)
            }
        } else if (!SessionMode.nativeGuest || replaceShadow) {
            delivery.snapshot.player?.let { player ->
                if (updateShadow) {
                    val previous = authorityTeams[player.team]
                    authorityTeams[player.team] = GroupTeamState(player.team, player.credits, previous?.rules)
                }
                Team.getTeam(player.team)?.credits = player.credits
            }
        }
    }

    private fun applyTeamState(state: GroupTeamState) {
        val team = Team.getTeam(state.team) ?: return
        team.credits = state.credits
        if (!SessionMode.visibilityRestricted) state.rules?.let { rules ->
            val stream = InputNetStream(rules.nativeState).apply {
                setVersion(96)
                setProtocolVersion(176)
            }
            team.allyTeam = rules.allyTeam
            val resources = team.getStoredResources()
            // The native empty encoding is a no-op on read, so clear the previous snapshot first.
            resources.clear()
            resources.read(stream)
            team.setTeamTags(CustomTag.read(stream))
        }
    }

    private fun compareDigests(frame: GroupTick) {
        if (frame.digests.isEmpty()) return
        val byId = projection.registeredUnits().associateBy { it.id }
        for ((ref, hash) in frame.digests) {
            val group = groups[ref]
            if (group == null) {
                if (GroupDigestSampler.traceEnabled()) {
                    println(
                        "AOIVEIL_GROUP_TRACE|digest-skip|client|${frame.tick}|${ref.id}|${ref.epoch}|" +
                            "NO_GROUP|${hash}",
                    )
                }
                continue
            }
            if (ref in disabledGroups) {
                if (GroupDigestSampler.traceEnabled()) {
                    println(
                        "AOIVEIL_GROUP_TRACE|digest-skip|client|${frame.tick}|${ref.id}|${ref.epoch}|" +
                            "DISABLED|${hash}",
                    )
                }
                continue
            }
            val hasPendingPrediction = pending.values.any { pendingOrder ->
                pendingOrder.accepted != false && pendingOrder.intent.unitHandles.any { handle ->
                    projection.unit(handle)?.id?.let(group.members::contains) == true
                }
            }
            if (hasPendingPrediction) {
                if (GroupDigestSampler.traceEnabled()) {
                    println(
                        "AOIVEIL_GROUP_TRACE|digest-skip|client|${frame.tick}|${ref.id}|${ref.epoch}|" +
                            "PENDING_PREDICTION|${hash}",
                    )
                }
                continue
            }
            val sampled = group.members.mapNotNull { id ->
                byId[id]?.let { unit -> unit to GroupDigestSampler.sampleDigest(unit, frame.timeMillis) }
            }
            val localHash = GroupChecksums.hash(group.ref, sampled.map { it.second })
            if (GroupDigestSampler.traceEnabled()) {
                println(
                    "AOIVEIL_GROUP_TRACE|digest|client|${frame.tick}|${group.ref.id}|${group.ref.epoch}|" +
                        "${hash}|$localHash|${sampled.size}/${group.members.size}",
                )
                sampled.sortedBy { it.second.id }.forEach { (unit, memberDigest) ->
                    println(
                        "AOIVEIL_GROUP_TRACE|member|client|${frame.tick}|${group.ref.id}|${group.ref.epoch}|" +
                            GroupDigestSampler.traceRow(unit, memberDigest),
                    )
                }
                if (sampled.size != group.members.size) {
                    val present = sampled.mapTo(HashSet()) { it.second.id }
                    group.members.filterNot(present::contains).forEach { missingId ->
                        println(
                            "AOIVEIL_GROUP_TRACE|member-missing|client|${frame.tick}|" +
                                "${group.ref.id}|${group.ref.epoch}|$missingId",
                        )
                    }
                }
            }
            if (sampled.size != group.members.size || localHash != hash) {
                mismatchedDigests++
                if (group.ref !in awaitingResyncRefs && group.ref !in locallyLostGroups &&
                    (!SessionMode.nativeGuest || sampled.size != group.members.size || !suspectDigests.add(group.ref))
                ) resync.add(group.ref)
            } else {
                matchedDigests++
                resync.remove(group.ref)
                awaitingResyncRefs.remove(group.ref)
                clearRecoveryBudget(group.ref)
            }
        }
    }

    private fun reissuePending(memberIds: Set<Long>) {
        pending.entries.toList().forEach { (sequence, order) ->
            if (order.accepted == false ||
                order.intent.unitHandles.none { handle -> projection.unit(handle)?.id in memberIds }
            ) {
                return@forEach
            }
            val anchor = capturePredictionAnchor(order.intent)
            if (anchor == null) {
                anchors.remove(sequence)
            } else {
                anchors[sequence] = anchor
                issue(order.intent)
            }
        }
    }

    private fun trimJournal() {
        while (journal.size > MAX_JOURNAL_TICKS) journal.removeFirst()
        val earliest = journal.firstOrNull()?.frame?.tick ?: tick
        anchors.values.filter { anchor ->
            anchor.tick < earliest || (SessionMode.nativeGuest && tick - anchor.tick > MAX_TOPOLOGY_PREDICTION_TICKS &&
                anchor.components.keys.any { it !in groups })
        }.forEach { anchor ->
            // Resolve the live descendants of a timed-out anchor, including groups created by a split.
            val currentRefs = anchor.components.values.flatMapTo(HashSet()) { component ->
                component.members.mapNotNull(groupByUnit::get)
            }
            currentRefs.forEach { ref ->
                disabledGroups.add(ref)
                if (ref !in awaitingResyncRefs) resync.add(ref)
                awaitingResyncRefs.add(ref)
            }
        }
    }

    private fun captureIssuedBirths(parentId: Long, before: Set<GameObject>) {
        GameObject.fastGameObjectList.toList().filterIsInstance<GameObject>().forEach { obj ->
            if (obj !in before && !obj.removed) {
                birthOrigins[obj] = BirthOrigin(parentId, tick)
                if (obj is EffectEmitter) localEmitters.add(obj)
                if (obj is GameUnit) NativeObstacleCosts.observe(engine, obj)
            }
        }
    }
    private fun updateObject(
        obj: GameObject,
        changes: com.corrodinggames.rts.gameFramework.utility.FastArrayList,
        force: Boolean = false,
    ) {
        if (!force && obj is Projectile && (projectileTicks[obj] ?: Long.MIN_VALUE) >= tick) return
        // Presentation already at the current frame must not advance twice. Recreated emitters
        // replay historical ticks with particle creation suppressed by ReplayPresentation.
        if (obj is EffectEmitter && (emitterTicks[obj] ?: Long.MIN_VALUE) >= tick) return
        val before = changes.size
        io.github.rwpp.api.game.map.NativeMapEdges.update(obj, engine.lastDeltaSpeed)
        if (obj is GameUnit) NativeObstacleCosts.observe(engine, obj)
        if (obj is OrderableUnit) CommittedPaths.refreshPendingPath(obj)
        for (index in before until changes.size) {
            val change = changes[index] as DeferredArrayListChange
            if (change.type != DeferredArrayListChangeType.add) continue
            val child = change.`object` as? GameObject ?: continue
            if (!child.removed) {
                birthOrigins[child] = BirthOrigin(obj.id, tick)
                if (child is EffectEmitter) localEmitters.add(child)
                if (child is GameUnit) NativeObstacleCosts.observe(engine, child)
                if (child is OrderableUnit) CommittedPaths.refreshPendingPath(child)
            }
        }
        if (obj is Projectile) {
            projectileTicks[obj] = tick
            if (obj.removed && obj.id > 0) finishedShells[obj.id] = tick + tickHz * 5
        }
        if (obj is EffectEmitter) emitterTicks[obj] = tick
    }

    private fun emitterBelongsTo(emitter: EffectEmitter, members: Set<Long>): Boolean {
        val root = members.firstOrNull { it > 0 } ?: return false
        if (emitterLineage.allow(root, members, emitter.id, tick)) return true
        val origin = birthOrigins[emitter] ?: return false
        return origin.tick <= tick && (
            origin.parentId in members ||
                emitterLineage.allow(root, members, origin.parentId, tick)
            )
    }

    private fun pruneBirthLineage() {
        val live = GameObject.fastGameObjectList.toList().filterIsInstance<GameObject>().filterNot { it.removed }
        val stale = emitterLineage.retire(groupByUnit.keys, live.mapTo(HashSet()) { it.id })
        live.filterIsInstance<GameUnit>().filter { unit ->
            unit.id > 0 && unit.id in stale && unit !is Tree && projection.handle(unit) == null
        }.forEach(::removeNativeObject)
        birthOrigins.keys.removeIf { it.removed }
        // Already-created native smoke/fire is a local visual at its last known position.
        // Let it finish naturally after a source dies or leaves; it receives no remote updates.
    }

    private fun issue(intent: CommandIntent) {
        val units = intent.unitHandles.mapNotNull { projection.unit(it) as? OrderableUnit }
        if (units.size != intent.unitHandles.size ||
            units.any { it.removed || it.dead || !NativeTeamControl.mayControl(engine.playerTeam, it.team) }
        ) {
            return
        }
        val target = intent.targetHandle?.let(projection::unit)
        val parentId = units.minOf { it.id }
        val before = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<GameObject, Boolean>(),
        ).apply { addAll(GameObject.fastGameObjectList.toList().filterIsInstance<GameObject>()) }
        SessionMode.predictCommand {
            val command = engine.commandController.createCommand()
            command.team = engine.playerTeam
            command.player = engine.playerTeam
            units.forEach(command::addUnit)
            val configured = NativeOrders.configure(
                command, intent.kind, intent.x, intent.y, target, intent.actionId,
                units, intent.queued, intent.cancel, intent.attackMode,
                intent.finishNonBuild, intent.cancelDuplicate,
            )
            if (configured && command.rebuildAllowedTeamMask()) {
                command.applyQueuedActionBookkeeping()
                withBirthParent(parentId) { command.issueCommand() }
            }
        }
        captureIssuedBirths(parentId, before)
    }

    private fun <T> withBirthParent(parentId: Long, block: () -> T): T =
        if (parentId >= 0L) NativeBirthOrder.withParent(parentId, block) else block()

    fun clear() {
        resetCommittedTimeline()
        pending.clear()
        finishedShells.clear()
        projectileTicks.clear()
        lastCheckpoint = null
        retainedCheckpoints = 0
        restoredCheckpoints = 0
        suppressedBirths = 0
        resetTimingMetrics()
        committedFrames = 0
        matchedDigests = 0
        mismatchedDigests = 0
        atomicRestores = 0
        predictionReplays = 0
        birthMissing = 0
        tick = -1
    }

    private companion object {
        const val MAX_JOURNAL_TICKS = 120
        const val MAX_TOPOLOGY_PREDICTION_TICKS = 8L
        const val MAX_PREDICTION_UNITS = 4096
        const val MAX_PREDICTION_OBJECTS = 8192
        const val MAX_PREDICTION_BYTES = 8 * 1024 * 1024L
        const val COMMIT_TIMING_WINDOW = 2048
        const val COMMIT_PERCENTILE_INTERVAL = 60
    }
}
