/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.game.hud

import android.graphics.PointF
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.map.Map as NativeMap
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit as GameUnit
import com.corrodinggames.rts.game.units.actions.ActionId
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.IndirectedAction
import com.corrodinggames.rts.game.units.actions.QueueUnitAction
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.game.units.actions.SpecialActionCategory
import com.corrodinggames.rts.game.units.buildings.AntiNukeLauncher
import com.corrodinggames.rts.game.units.buildings.BuildQueueItem
import com.corrodinggames.rts.game.units.buildings.FactoryInterface
import com.corrodinggames.rts.game.units.buildings.NukeLauncher
import com.corrodinggames.rts.game.units.custom.actions.ExtraAction
import com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBooleanGameFunctions.AmmoIncludingQueuedBoolean
import com.corrodinggames.rts.game.units.custom.price.CustomPrice
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import io.github.rwpp.api.config.ConfigIO
import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.events.LocalCommandTransportEvent
import io.github.rwpp.api.game.impl.RwppCommandOperation
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.logging.logger
import io.github.rwpp.appKoin
import io.github.rwpp.logic.GameVisualSettings
import io.github.rwpp.mixin.building.NativeBuildingPlanningCommandAccess
import kotlinx.coroutines.launch

/** Local intent only. Each accepted order is sent through the ordinary native command controller. */
internal object OverflowProductionQueue {
    private const val LIMIT = 256
    // Vanilla can discard client commands without an echo during its 10-second rate-limit window.
    private const val ECHO_RECHECK_NANOS = 12_000_000_000L
    // Waiting orders are restorable only while the same map, team and a fresh snapshot match.
    private const val RECOVERY_AGE_MILLIS = 12 * 60 * 60 * 1000L
    private const val SNAPSHOT_SCHEMA = 1
    private val RECOVERY_ACTION_TOKEN = Regex("[A-Za-z0-9_.,+\\-@]+")

    private val pending = linkedMapOf<OrderableUnit, ArrayDeque<ActionId>>()
    private var map: NativeMap? = null
    private var team: Team? = null
    private var dirty = false
    private class Dispatch(
        val owners: List<OrderableUnit>,
        val actionId: ActionId,
        val command: CommandControllerCommand,
    ) {
        val ownerIds = owners.mapTo(HashSet()) { it.id }
        var executing: CommandControllerCommand? = null
        val queuedBefore = IntArray(owners.size)
        var recheckAt: Long? = null
        var confirmation: PointF? = null
        var projected = false
        val cancelled = HashSet<OrderableUnit>()
    }

    private class ReadyBatch(val action: SpecialAction) {
        val owners = mutableListOf<OrderableUnit>()
    }

    private val inFlight = linkedMapOf<ActionId, Dispatch>()
    private var confirmationSequence = 0
    private var updating = false
    private var nextUpdateAt = 0L
    private val updateTask = Runnable {
        val engine = GameEngine.getInstance() ?: return@Runnable
        synchronized(engine.gameUpdateLock) { update(engine) }
    }

    private val enhanced get() = GameVisualSettings.get()?.enhancedReinforceTroops == true
    private val enabled get() = GameVisualSettings.get()?.overflowProductionQueue == true

    fun canAdd(action: SpecialAction, units: List<GameUnit>, nativeAvailable: Boolean, unlocked: Boolean): Boolean {
        if (!manages(action)) return nativeAvailable
        val stockpile = stockpileAction(action) != null
        if (!stockpile && nativeAvailable) return true
        if (!unlocked) return false
        val enhancedProduction = enhanced
        return owners(action, units).any { owner ->
            val owned = resolveQueueAction(owner, action.storedActionId) ?: return@any false
            if (stockpile) {
                hasStockpileRoom(owner, owned) && canEnqueueStockpile(admission(owner, owned), canWaitForStockpile(owner))
            } else {
                canEnqueue(admission(owner, owned), enhancedProduction)
            }
        }
    }

    fun pendingCount(action: SpecialAction, units: List<GameUnit>): Int {
        if (pending.isEmpty() || !manages(action)) return 0
        return owners(action, units).sumOf { owner -> pending[owner]?.count { it == action.storedActionId } ?: 0 }
    }

    /** A read-only snapshot of waiting orders for the current selection. Caller holds the game update lock. */
    fun selectedWaitingOrders(engine: GameEngine, selection: List<GameUnit>): Map<String, Int> {
        if ((!enabled && !enhanced) || map !== engine.map || team !== engine.playerTeam ||
            pending.isEmpty() || selection.isEmpty()
        ) return emptyMap()
        val counts = linkedMapOf<String, Int>()
        for ((owner, requests) in pending) {
            if (owner !in selection || !canControl(engine, owner)) continue
            for ((id, count) in requests.groupingBy { it }.eachCount()) {
                val action = resolveQueueAction(owner, id) ?: continue
                if (!manages(action)) continue
                val name = action.unitType?.displayName
                    ?: action.getDisplayNameForUnit(owner).takeIf { it.isNotBlank() } ?: continue
                counts[name] = (counts[name] ?: 0) + count
            }
        }
        return counts
    }

    fun pendingCountForFactory(unit: GameUnit): Int =
        if ((!enabled && !enhanced) || unit !is OrderableUnit) 0 else pending[unit]?.size ?: 0

    internal fun canEnqueue(state: Admission, enhancedProduction: Boolean): Boolean =
        when (state) {
            Admission.Resources -> true
            Admission.Ready, Admission.Waiting -> enhancedProduction
            Admission.Blocked -> false
        }

    internal fun canEnqueueStockpile(state: Admission, waitingEnabled: Boolean): Boolean =
        state == Admission.Ready || waitingEnabled && canEnqueue(state, enhancedProduction = true)

    internal fun canSubmitNextOrder(enhancedProduction: Boolean, nativeQueueEmpty: Boolean): Boolean =
        !enhancedProduction || nativeQueueEmpty

    private fun canWaitForStockpile(owner: OrderableUnit): Boolean =
        enabled || enhanced && (pending[owner]?.isNotEmpty() == true || !(owner as FactoryInterface).isQueueEmpty)

    fun enqueue(engine: GameEngine, action: SpecialAction, units: List<OrderableUnit>): Boolean {
        if (!manages(action) || !syncSession(engine)) return false
        val enhancedProduction = enhanced
        val stockpile = stockpileAction(action) != null
        val assignOne = action.isUnitSpecificAction
        val candidates = owners(action, units).filter { canControl(engine, it) }.mapNotNull { owner ->
            val owned = resolveQueueAction(owner, action.storedActionId) ?: return@mapNotNull null
            if (stockpile && !hasStockpileRoom(owner, owned)) return@mapNotNull null
            owner to admission(owner, owned)
        }
        val ready = !stockpile && !enhancedProduction && candidates.any { it.second == Admission.Ready }
        val waiting = candidates.filter { (owner, state) ->
            if (stockpile) canEnqueueStockpile(state, canWaitForStockpile(owner)) else canEnqueue(state, enhancedProduction)
        }.map { it.first }
        if (stockpile && waiting.isEmpty()) return true
        if (waiting.isEmpty() || assignOne && ready) return false
        val ui = engine.interfaceEngine
        val batch = hudQueueBatch(action.canQueueMultiple(), ui.isShiftKeyDown(engine), ui.isCtrlKeyDown(engine))
        val nativeLoads = if (assignOne) waiting.associateWith { owner ->
            val factory = owner as FactoryInterface
            if (enhancedProduction) {
                factory.queuedItems?.sumOf { (it as BuildQueueItem).buildCount } ?: 0
            } else {
                factory.getTotalQueuedCount(true)
            }
        } else emptyMap()
        var full = false
        repeat(batch) {
            val recipients = if (assignOne) {
                listOf(waiting.minWith(compareBy({
                    (pending[it]?.size ?: 0) + nativeLoads.getValue(it)
                }, { it.id })))
            } else waiting
            for (owner in recipients) {
                val id = action.storedActionId
                val queue = pending.getOrPut(owner) { ArrayDeque() }
                // A non-repeatable action can occupy at most one future slot on this unit.
                if (!stockpile && !action.canQueueMultiple() && id in queue) continue
                if (queue.size == LIMIT) full = true else queue.addLast(id)
            }
        }
        if (full) ui.showImportantScreenMessage(readI18n("rwpp.production.pendingFull"))
        markChanged()
        ui.activeSpecialAction = null
        if (ready) {
            // A mixed group click issues the affordable portion now. Deferred owners must
            // appear only in their waiting queues, even if their funds change before execution.
            val affordable = candidates.filter { it.second == Admission.Ready }.map { it.first }
            val commands = List(batch) {
                val command = ui.playerCommandQueued
                affordable.forEach(command::addUnit)
                command.setActionId(action.actionId)
                ui.queueExtraActionOrder(action, null, null, command)
                command
            }
            RwppCommandOperation.Production.track(commands)
        }
        // Restart the deferred-order pump whenever orders were just enqueued. Without this the
        // update loop never runs for a fresh order, so it waits in `pending` forever. The loop
        // stops itself once `pending` drains, so re-arming is idempotent.
        if (!updating && pending.isNotEmpty()) {
            updating = true
            GameMainDispatcher.addUpdateTask(updateTask)
        }
        return true
    }

    /** Outcome of a waiting-queue cancellation: local removals plus native commands still owed. */
    internal data class WaitingCancellation(val removed: Int, val nativeCommands: Int)

    /**
     * Cancels waiting requests for [action] across the whole selection with one quota per owner,
     * mirroring the native command fan-out: unit-specific actions (upgrades) clear one request on
     * every selected owner so a single click releases every turret waiting for resources, while
     * multi-queue production spends [batch] per factory. A dispatching head request is marked on
     * its flight instead: the native compensation command cancels exactly one queued item and
     * finishDispatch removes the head entry itself. Quota an owner could not spend on waiting
     * requests but that owner still holds queued for in the native build queue is reported through
     * [WaitingCancellation.nativeCommands] (summed for unit-specific commands, maxed for shared
     * ones, capped at the production operation order limit) so the caller issues the matching
     * removeFromQueue commands.
     */
    fun cancelWaiting(
        engine: GameEngine,
        action: SpecialAction,
        units: List<OrderableUnit>,
        batch: Int,
    ): WaitingCancellation {
        if (!manages(action) || !syncSession(engine) || pending.isEmpty() || batch <= 0) {
            return WaitingCancellation(0, 0)
        }
        val unitSpecific = action.isUnitSpecificAction
        val perOwner = if (unitSpecific) 1 else batch
        val id = action.storedActionId
        var removed = 0
        var nativeCommands = 0
        for (owner in owners(action, units)) {
            var quota = perOwner
            var headInFlight = false
            val queue = pending[owner]
            if (queue != null && queue.firstOrNull() == id) {
                val flight = inFlight[id]?.takeIf { owner in it.owners }
                if (flight != null) {
                    headInFlight = true
                    if (flight.cancelled.add(owner)) {
                        quota--
                        removed++
                    }
                }
            }
            while (quota > 0) {
                val waiting = pending[owner] ?: break
                val index = waiting.indexOfLast { it == id }
                // The dispatching head entry stays for finishDispatch's removeFirst; removing it
                // here would let that pass consume the next unrelated request instead.
                if (index < 0 || index == 0 && headInFlight) break
                waiting.removeAt(index)
                if (waiting.isEmpty()) pending.remove(owner)
                quota--
                removed++
            }
            if (quota > 0 && owner is FactoryInterface) {
                // One unit-specific command cancels a single item on a single owner, so those
                // quotas sum; one shared command cancels one item on every owner, so they take the max.
                val nativeQueued = runCatching { owner.getQueuedCountOf(id, false) }.getOrDefault(0)
                val owed = quota.coerceAtMost(nativeQueued)
                if (owed > 0) {
                    nativeCommands = if (unitSpecific) nativeCommands + owed else maxOf(nativeCommands, owed)
                }
            }
        }
        if (removed > 0) markChanged()
        return WaitingCancellation(removed, minOf(nativeCommands, RwppCommandOperation.Production.maxOrders))
    }

    private fun update(engine: GameEngine) {
        if (!syncSession(engine)) return
        val now = System.nanoTime()
        val controller = engine.commandController
        for (flight in inFlight.values.toList()) {
            val controllable = flight.owners.any { canControl(engine, it) }
            if (controllable && flight.projected) continue
            val recheckAt = flight.recheckAt
            if (controllable && recheckAt != null) {
                if (now >= recheckAt) requestNetworkConfirmation(engine, flight, now)
                continue
            }
            if (controllable && (flight.command in controller.localPendingCommands ||
                    flight.command in controller.networkPendingCommands || flight.command in controller.issuedCommands)
            ) continue
            // A command can disappear before submission. Recheck its original request without
            // treating removal from a native transport queue as a successful purchase.
            finishDispatch(flight) { owner, _ -> canControl(engine, owner) }
            nextUpdateAt = now + 100_000_000L
        }
        if (inFlight.isNotEmpty() || now < nextUpdateAt) return
        nextUpdateAt = now + 100_000_000L
        val enhancedProduction = enhanced
        val waitingEnabled = enabled
        val ready = linkedMapOf<ActionId, ReadyBatch>()
        val factories = pending.entries.iterator()
        scan@ for ((owner, requests) in factories) {
            if (!canControl(engine, owner)) {
                factories.remove()
                markChanged()
                continue
            }
            while (requests.isNotEmpty()) {
                val id = requests.first()
                val action = resolveQueueAction(owner, id)
                if (action == null || !waitingEnabled && stockpileAction(action) == null) {
                    requests.removeFirst()
                    markChanged()
                    continue
                }
                // The displayed item can survive completion or cancellation until the next
                // factory update. Only the authoritative queue determines whether it is idle.
                if (!canSubmitNextOrder(enhancedProduction, (owner as FactoryInterface).isQueueEmpty)) break
                val state = admission(owner, action, useLagHiding = false)
                if (state == Admission.Resources || state == Admission.Waiting) break
                if (state == Admission.Ready) {
                    ready.getOrPut(id) { ReadyBatch(action) }.owners.add(owner)
                    if (!enhancedProduction) break@scan
                    break
                }
                requests.removeFirst()
                markChanged()
            }
            if (requests.isEmpty()) {
                factories.remove()
                markChanged()
            }
        }
        val submitted = ArrayList<CommandControllerCommand>(ready.size)
        for ((id, batch) in ready) {
            submitted.add(dispatch(engine, id, batch) ?: continue)
            // Move submitted factories behind the others for the next pass. If owners share
            // resources, the engine charges each accepted purchase in native command order.
            for (owner in batch.owners) pending.remove(owner)?.let { pending[owner] = it }
        }
        submitted.chunked(RwppCommandOperation.Production.maxOrders).forEach(RwppCommandOperation.Production::track)
        if (dirty) {
            dirty = false
            if (waitingEnabled) persist(engine)
        }
        if (pending.isEmpty()) stopUpdating()
    }

    private fun dispatch(engine: GameEngine, id: ActionId, batch: ReadyBatch): CommandControllerCommand? {
        val ui = engine.interfaceEngine
        val command = ui.playerCommand
        return try {
            batch.owners.forEach(command::addUnit)
            command.setActionId(batch.action.actionId)
            // This flag survives native serialization and only affects movement waypoints.
            // It distinguishes our deferred command from an otherwise identical ordinary order.
            command.cancelDuplicateWaypoint = true
            ui.queueExtraActionOrder(batch.action, null, null, command)
            inFlight[command.actionId] = Dispatch(batch.owners, id, command)
            command
        } catch (failure: Exception) {
            engine.commandController.localPendingCommands.remove(command)
            engine.commandController.networkPendingCommands.remove(command)
            logger().warn("Could not submit a deferred production order", failure)
            null
        }
    }

    fun recordNetworkSend(command: CommandControllerCommand) {
        val flight = inFlight[command.actionId] ?: return
        if (flight.command !== command) return
        val engine = GameEngine.getInstance() ?: return
        if (engine.networkEngine.isServer || !engine.networkEngine.networked) return
        flight.recheckAt = System.nanoTime() + ECHO_RECHECK_NANOS
    }

    private fun requestNetworkConfirmation(engine: GameEngine, flight: Dispatch, now: Long) {
        flight.recheckAt = now + ECHO_RECHECK_NANOS
        val token = flight.confirmation ?: run {
            val sequence = ++confirmationSequence
            PointF((sequence ushr 16).toFloat(), (sequence and 0xffff).toFloat()).also {
                flight.confirmation = it
            }
        }
        // An action command without units is a native no-op. Its echo passes through the same
        // ordered stream as the real order. A time limit alone cannot distinguish loss from delay.
        val command = engine.interfaceEngine.playerCommand
        command.setActionIdAndTarget(flight.command.actionId, token, null)
        command.cancelDuplicateWaypoint = true
    }

    fun beforeApplication(command: CommandControllerCommand) {
        val flight = inFlight[command.actionId] ?: return
        if (command !== flight.command) {
            val engine = GameEngine.getInstance() ?: return
            if ((!flight.projected && flight.recheckAt == null) || !isLocalDeferredCommand(engine, command)) return
            val target = command.targetPoint
            if (command.unitCount == 0 && target != null) {
                val confirmation = flight.confirmation
                if (confirmation != null && target.x == confirmation.x && target.y == confirmation.y) {
                    // The server skipped the sent order. Clear its local price prediction before retrying.
                    for (owner in flight.owners) {
                        resolveQueueAction(owner, flight.actionId)?.let(owner::dropPendingAction)
                    }
                    finishDispatch(flight) { owner, _ -> canControl(engine, owner) }
                }
                return
            }
            if (target != null || command.unitCount != flight.owners.size ||
                commandOwnerIds(command) != flight.ownerIds
            ) return
        }
        flight.executing = command
        flight.owners.forEachIndexed { index, owner ->
            flight.queuedBefore[index] = (owner as FactoryInterface).getQueuedCountOf(flight.actionId, false)
        }
    }

    fun afterApplication(command: CommandControllerCommand) {
        val flight = inFlight[command.actionId] ?: return
        if (flight.executing !== command) return
        finishApplied(flight)
    }

    fun onTransport(event: LocalCommandTransportEvent) {
        val flight = inFlight[event.command.actionId]?.takeIf { it.command === event.command } ?: return
        when (event.stage) {
            LocalCommandTransportEvent.Stage.Submitted -> {
                flight.projected = true
                flight.owners.forEachIndexed { index, owner ->
                    flight.queuedBefore[index] = (owner as FactoryInterface).getQueuedCountOf(flight.actionId, false)
                }
            }
            LocalCommandTransportEvent.Stage.Accepted -> finishApplied(flight)
            LocalCommandTransportEvent.Stage.Rejected -> finishDispatch(flight) { owner, _ ->
                resolveQueueAction(owner, flight.actionId)?.let { admission(owner, it, useLagHiding = false) }
                    .let { it == Admission.Resources || it == Admission.Waiting || it == Admission.Ready }
            }
        }
    }

    private fun finishApplied(flight: Dispatch) {
        val cancellations = ArrayList<OrderableUnit>()
        finishDispatch(flight) { owner, index ->
            val accepted = (owner as FactoryInterface).getQueuedCountOf(flight.actionId, false) > flight.queuedBefore[index]
            if (accepted && owner in flight.cancelled) cancellations.add(owner)
            val action = if (accepted) null else resolveQueueAction(owner, flight.actionId)
            val state = action?.let { admission(owner, it, useLagHiding = false) }
            state == Admission.Resources || state == Admission.Waiting
        }
        if (cancellations.isNotEmpty()) {
            val ui = GameEngine.getInstance()?.interfaceEngine ?: return
            val command = ui.playerCommand
            cancellations.forEach(command::addUnit)
            command.setActionId(flight.actionId)
            command.removeFromQueue = true
            RwppCommandOperation.Production.track(listOf(command))
        }
    }

    private fun isLocalDeferredCommand(engine: GameEngine, command: CommandControllerCommand): Boolean =
        !command.isReplayCommand && command.cancelDuplicateWaypoint && command.team === engine.playerTeam &&
            command.player === engine.playerTeam && !command.removeFromQueue && command.waypoint == null &&
            !command.hasSystemAction && command.targetUnit == null

    private fun commandOwnerIds(command: CommandControllerCommand): Set<Long>? {
        val access = command as? NativeBuildingPlanningCommandAccess ?: return null
        return buildSet(command.unitCount) {
            access.rwppPlanningCommandUnits().forEach { if (it is OrderableUnit) add(it.id) }
            access.rwppPlanningPendingUnitIds().forEach { if (it is Long) add(it) }
        }
    }

    private inline fun finishDispatch(flight: Dispatch, keepWaiting: (OrderableUnit, Int) -> Boolean) {
        inFlight.remove(flight.command.actionId)
        flight.owners.forEachIndexed { index, owner ->
            if (keepWaiting(owner, index) && owner !in flight.cancelled) return@forEachIndexed
            val queue = pending.remove(owner) ?: return@forEachIndexed
            queue.removeFirst()
            if (queue.isNotEmpty()) pending[owner] = queue
        }
        nextUpdateAt = 0L
        InterfaceEngine.markUiDirty()
    }

    private fun stopUpdating() {
        if (updating) {
            GameMainDispatcher.removeUpdateTask(updateTask)
            updating = false
        }
        nextUpdateAt = 0L
    }

    private fun markChanged() {
        dirty = true
    }

    /** Flushes waiting orders to persistent storage; the disconnect path may run on a network thread. */
    fun persistForDisconnect() {
        val engine = GameEngine.getInstance() ?: return
        if (!enabled || pending.isEmpty()) return
        GameScope.launch { synchronized(engine.gameUpdateLock) { persist(engine) } }
    }

    /** Schedules one reconnect recovery pass on the game thread. Idempotent and self-guarding. */
    fun scheduleRestore() {
        val engine = GameEngine.getInstance() ?: return
        GameScope.launch { synchronized(engine.gameUpdateLock) { attemptRestoreLocked(engine) } }
    }

    /**
     * Restores waiting orders recorded before a reconnect, a reconnect resync, or a restart.
     * Caller holds the game update lock. The snapshot is kept when the loaded map does not
     * match (the menu background also fires a map load) and consumed only once orders were
     * actually restored; entries whose factory no longer exists, changed team, or lost the
     * action are dropped instead of restored.
     */
    private fun attemptRestoreLocked(engine: GameEngine) {
        if (!enabled) return
        // Reconnect recovery is only meaningful for networked matches. Sandbox/single-player
        // reloads must start clean, so never restore (nor report) waiting orders there.
        if (!engine.networkEngine.networked) return
        // Unit references captured before the resync are stale; rebind the session first.
        syncSession(engine)
        if (!enabled || pending.isNotEmpty()) return
        val currentTeam = engine.playerTeam ?: return
        val snapshot = parseSnapshot(PendingOrderStore.read() ?: return) ?: run {
            PendingOrderStore.clear()
            return
        }
        // A mismatched map (such as the menu background) keeps the snapshot for the real reload.
        if (snapshot.mapPath != engine.currentMapPath || snapshot.teamId != currentTeam.teamId) return
        if (System.currentTimeMillis() - snapshot.writtenAt > RECOVERY_AGE_MILLIS) {
            PendingOrderStore.clear()
            return
        }
        val byId = HashMap<Long, GameUnit>()
        for (item in GameUnit.getNewUnits()) {
            val unit = item as? GameUnit ?: continue
            if (!unit.removed) byId[unit.id] = unit
        }
        for ((unitId, tokens) in snapshot.entries) {
            val owner = byId[unitId] as? OrderableUnit ?: continue
            if (owner !is FactoryInterface || owner.dead || owner.removed) continue
            if (owner.team !== currentTeam || !canControl(engine, owner)) continue
            val queue = ArrayDeque<ActionId>()
            for (token in tokens) {
                val id = ActionId.getOrCreate(token)
                val action = resolveQueueAction(owner, id) ?: continue
                if (stockpileAction(action) == null && !action.canQueueMultiple() && id in queue) continue
                queue.addLast(id)
            }
            if (queue.isNotEmpty()) pending[owner] = queue
        }
        PendingOrderStore.clear()
        if (pending.isNotEmpty()) {
            // Keep the restored orders restorable across a second reconnect.
            persist(engine)
            if (!updating) {
                updating = true
                GameMainDispatcher.addUpdateTask(updateTask)
            }
            engine.interfaceEngine.showImportantScreenMessage(
                readI18n("rwpp.production.pendingRestored", pending.values.sumOf { it.size })
            )
            InterfaceEngine.markUiDirty()
        }
    }

    /** Serialises the waiting orders so a reconnect or restart can restore them. Caller holds the game update lock. */
    private fun persist(engine: GameEngine) {
        if (pending.isEmpty()) return
        val team = pending.keys.firstOrNull()?.team ?: return
        val mapPath = engine.currentMapPath ?: return
        val body = buildString {
            appendLine(SNAPSHOT_SCHEMA)
            appendLine(mapPath)
            appendLine(team.teamId)
            appendLine(System.currentTimeMillis())
            appendLine(pending.size)
            for ((owner, requests) in pending) {
                append(owner.id)
                for (id in requests) append(' ').append(id.getId())
                appendLine()
            }
        }
        PendingOrderStore.write(body)
    }

    internal class RecoverySnapshot(
        internal val mapPath: String,
        internal val teamId: Int,
        internal val writtenAt: Long,
        internal val entries: List<Pair<Long, List<String>>>,
    )

    internal fun parseSnapshot(raw: String): RecoverySnapshot? {
        val lines = raw.lineSequence().iterator()
        fun nextLine(): String? = if (lines.hasNext()) lines.next() else null
        if (nextLine() != SNAPSHOT_SCHEMA.toString()) return null
        val mapPath = nextLine() ?: return null
        val teamId = nextLine()?.toIntOrNull() ?: return null
        val writtenAt = nextLine()?.toLongOrNull() ?: return null
        val count = nextLine()?.toIntOrNull() ?: return null
        if (count !in 1..LIMIT) return null
        val entries = ArrayList<Pair<Long, List<String>>>(count)
        repeat(count) {
            val parts = nextLine()?.split(' ') ?: return null
            val unitId = parts.firstOrNull()?.toLongOrNull() ?: return null
            val tokens = parts.drop(1).filter { it.matches(RECOVERY_ACTION_TOKEN) }
            if (tokens.isNotEmpty()) entries.add(unitId to tokens)
        }
        return RecoverySnapshot(mapPath, teamId, writtenAt, entries)
    }

    private fun clear() {
        stopUpdating()
        pending.clear()
        inFlight.clear()
        map = null
        team = null
    }

    private fun syncSession(engine: GameEngine): Boolean {
        val currentMap = engine.map
        val currentTeam = engine.playerTeam
        val active = (enabled || enhanced) && currentMap != null && currentMap.mapLoaded && currentTeam != null &&
                !engine.replayEngine.isPlayingReplay && !isAeroLiveObserver(engine)
        if (!active || map !== currentMap || team !== currentTeam) {
            // A reconnect resync or a reload replaces the map and every unit reference. Persist
            // the waiting orders before they are dropped so the recovery pass can restore them.
            if (active && enabled && pending.isNotEmpty()) persist(engine)
            clear()
            map = if (active) currentMap else null
            team = if (active) currentTeam else null
        }
        return active
    }

    private fun manages(action: SpecialAction): Boolean =
        (enabled || enhanced && stockpileAction(action) != null) && isProductionAction(action)

    private fun isProductionAction(action: SpecialAction): Boolean =
        (action.actionType == ActionType.none || action.actionType == ActionType.popupQueue) &&
            !isExcludedSpecialProduction(owner = null, action = action)

    /**
     * Legacy hardcoded launchers and special queue actions without a supported ammo limit
     * use their native queues.
     */
    internal fun isExcludedSpecialProduction(owner: OrderableUnit?, action: SpecialAction): Boolean {
        val nativeAction = (action as? IndirectedAction)?.wrappedAction ?: action
        val effectiveOwner = (action as? IndirectedAction)?.targetUnit ?: owner
        if (effectiveOwner is NukeLauncher || effectiveOwner is AntiNukeLauncher) return true
        if (stockpileAction(nativeAction) != null) return false
        return isExcludedSpecialProduction(
            category = runCatching { nativeAction.actionCategory }.getOrNull(),
            producesUnitType = runCatching { nativeAction.unitType != null }.getOrDefault(false),
            canQueueMultiple = runCatching { nativeAction.canQueueMultiple() }.getOrDefault(false),
        )
    }

    internal fun isExcludedSpecialProduction(
        category: SpecialActionCategory?,
        producesUnitType: Boolean,
        canQueueMultiple: Boolean,
    ): Boolean = category == SpecialActionCategory.queueUnit && !producesUnitType && !canQueueMultiple

    private fun stockpileAction(action: SpecialAction): ExtraAction? {
        val nativeAction = (action as? IndirectedAction)?.wrappedAction ?: action
        val extra = nativeAction as? ExtraAction ?: return null
        val config = extra.config
        val limit = config.isActive as? AmmoIncludingQueuedBoolean ?: return null
        return extra.takeIf {
            extra.delayedLinkedUnitType == null && config.allowMultipleInQueue &&
                limit.lessThan > 0f && (config.addResources?.ammo ?: 0) > 0
        }
    }

    private fun hasStockpileRoom(owner: OrderableUnit, action: SpecialAction): Boolean {
        val config = stockpileAction(action)?.config ?: return false
        val limit = config.isActive as AmmoIncludingQueuedBoolean
        val waiting = pending[owner]?.count { it == action.storedActionId } ?: 0
        // The engine's value already includes stockpiled ammo and the native queue.
        return limit.getValue(owner) + waiting * config.addResources.ammo < limit.lessThan
    }

    internal enum class Admission { Ready, Resources, Waiting, Blocked }

    internal data class AdmissionInput(
        val unlocked: Boolean,
        val builtAndNotTransported: Boolean,
        val factorySpeedPositive: Boolean,
        val overTransportCapacity: Boolean,
        val unitCapReached: Boolean,
        val affordable: Boolean,
        val onlyResourceShortage: Boolean,
    ) {
        val productionReady: Boolean get() =
            builtAndNotTransported && factorySpeedPositive && !overTransportCapacity && !unitCapReached
    }

    internal fun classify(input: AdmissionInput): Admission = when {
        !input.unlocked -> Admission.Blocked
        !input.productionReady -> Admission.Waiting
        input.affordable -> Admission.Ready
        input.onlyResourceShortage -> Admission.Resources
        else -> Admission.Blocked
    }

    private fun admission(owner: OrderableUnit, action: SpecialAction, useLagHiding: Boolean = true): Admission = runCatching {
        val team = owner.team ?: return@runCatching Admission.Blocked
        val queueable = action.canQueueMultiple()
        val input = AdmissionInput(
            unlocked = hudActionUnlocked(action, owner),
            builtAndNotTransported = owner.isBuiltAndNotTransported,
            factorySpeedPositive = owner.nanoFactorySpeed > 0f,
            overTransportCapacity = queueable && (owner as FactoryInterface).isOverTransportCapacity,
            unitCapReached = queueable && team.unitCapCount >= team.unitsMax,
            affordable = false,
            onlyResourceShortage = false,
        )
        if (!input.unlocked || !input.productionReady) return@runCatching classify(input)
        val affordable = action.canAffordForUnit(owner, useLagHiding)
        classify(input.copy(affordable = affordable, onlyResourceShortage = !affordable &&
            ProductionPriceProbe.hasOnlyResourceShortage(action, owner, useLagHiding)))
    }.getOrDefault(Admission.Blocked)

    private fun owners(action: SpecialAction, units: List<GameUnit>): List<OrderableUnit> {
        val selection = if (action is IndirectedAction) listOf(action.targetUnit) else units
        return selection.filterIsInstance<OrderableUnit>().filter {
            it is FactoryInterface && !it.dead && !it.removed && resolveQueueAction(it, action.storedActionId) != null
        }
    }

    private fun canControl(engine: GameEngine, owner: OrderableUnit): Boolean =
        !owner.dead && !owner.removed && owner.team != null && engine.interfaceEngine.canPlayerControlUnit(owner)

    private fun resolveQueueAction(owner: OrderableUnit, id: ActionId): SpecialAction? =
        runCatching {
            owner.getSpecialAction(id)?.takeIf {
                it is QueueUnitAction &&
                    isProductionAction(it) &&
                    !isExcludedSpecialProduction(owner, it) &&
                    it.getCountForUnit(owner, false) >= 0
            }
        }.getOrNull()
}

/** Reusable persistence for the waiting-order snapshot; platform storage follows the other RWPP configs. */
private object PendingOrderStore {
    private const val GROUP = "io.github.rwpp.game.PendingProductionQueue"
    private const val KEY = "snapshot"

    @Synchronized
    fun write(body: String) {
        runCatching { appKoin.get<ConfigIO>().saveSingleConfig(GROUP, KEY, body) }
            .onFailure { logger().warn("Could not persist waiting production orders", it) }
    }

    @Synchronized
    fun read(): String? = runCatching {
        appKoin.get<ConfigIO>().readSingleConfig(GROUP, KEY)?.takeIf { it.isNotBlank() }
    }.getOrNull()

    @Synchronized
    fun clear() {
        runCatching { appKoin.get<ConfigIO>().saveSingleConfig(GROUP, KEY, "") }
    }
}

/** Recheck native action gates with just the resource amounts waived. No resources are mutated. */
internal object ProductionPriceProbe {
    private val checkingOwner = ThreadLocal<GameUnit>()

    fun hasOnlyResourceShortage(action: SpecialAction, owner: OrderableUnit, useLagHiding: Boolean): Boolean {
        checkingOwner.set(owner)
        return try {
            action.canAffordForUnit(owner, useLagHiding)
        } finally {
            checkingOwner.remove()
        }
    }

    fun allows(price: CustomPrice, owner: GameUnit): Boolean? =
        if (checkingOwner.get() === owner) price.checkFlagRequirements(owner) else null
}
