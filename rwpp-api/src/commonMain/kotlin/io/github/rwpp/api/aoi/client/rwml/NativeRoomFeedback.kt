package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.units.buildings.BuildQueueItem
import com.corrodinggames.rts.game.units.buildings.Factory
import io.github.rwpp.api.aoi.accessor.FactoryAccess
import io.github.rwpp.api.aoi.core.GroupCombatContact
import io.github.rwpp.api.aoi.core.GroupFeedback
import io.github.rwpp.api.aoi.core.GroupTick
import io.github.rwpp.api.aoi.core.GroupWorkUpdate
import io.github.rwpp.api.aoi.rwml.RwGameAdapter
import kotlin.math.abs

internal const val WORK_PROGRESS_TOLERANCE = 1f / 32_768f

/** An authority anchor followed by committed native steps of a constant work rate. */
internal class NativeWorkRate(initial: Float) {
    var progress = initial
        private set
    var rate = 0f
        private set
    private var lastObserved = initial

    fun observe(observed: Float, step: Float): Boolean {
        advance(step)
        val movement = observed - lastObserved
        lastObserved = observed
        val observedRate = when {
            movement < 0f -> 0f
            step == 0f -> if (movement == 0f) rate else 0f
            else -> (movement / step).takeIf { it in 0f..1f } ?: 0f
        }
        if (abs(progress - observed) <= WORK_PROGRESS_TOLERANCE &&
            (observedRate == 0f) == (rate == 0f) && abs(observedRate - rate) <= RATE_TOLERANCE
        ) return false

        anchor(observed, observedRate)
        return true
    }

    fun advance(step: Float) {
        progress = (progress + rate * step).coerceAtMost(1f)
    }

    fun anchor(value: Float, speed: Float) {
        progress = value
        rate = speed
    }

    private companion object {
        const val RATE_TOLERANCE = 0.000001f
    }
}

/** Only changes in work rate, lifecycle and direct combat contacts travel with group inputs. */
internal object NativeRoomFeedback {
    private data class Work(val handle: Int, val order: Int?, val state: NativeWorkRate)

    class Peer {
        private var contacts = emptySet<Int>()
        private val construction = HashMap<Long, Work>()
        private val production = HashMap<Long, Work>()

        fun sample(
            adapter: RwGameAdapter,
            team: Int,
            identities: Map<Long, Int>,
            step: Float,
            reset: Boolean,
        ): GroupFeedback? {
            if (reset) {
                contacts = emptySet()
                construction.clear()
                production.clear()
            }
            val contactUpdates = ArrayList<GroupCombatContact>()
            val authorized = adapter.guestCombatContacts(team)
            val nextContacts = if (authorized.isEmpty()) emptySet() else authorized.mapNotNullTo(HashSet(), identities::get)
            if (nextContacts != contacts) {
                for (handle in nextContacts) if (handle !in contacts) contactUpdates += GroupCombatContact(handle, true)
                for (handle in contacts) {
                    if (handle !in nextContacts) contactUpdates += GroupCombatContact(handle, false)
                }
                contacts = nextContacts
            }

            val updates = ArrayList<GroupWorkUpdate>()
            val activeConstruction = HashSet<Long>()
            val activeProduction = HashSet<Long>()
            for (unit in adapter.nativeRoomWorkUnits()) {
                val handle = identities[unit.id] ?: continue
                val owned = unit.team?.teamId == team
                val progress = unit.buildProgress
                if (progress in 0f..<1f && (owned || adapter.canSeeNativeRoomUnit(unit, team))) {
                    activeConstruction.add(unit.id)
                    observe(construction, updates, unit.id, handle, null, progress, step)
                }
                val factory = if (owned) unit as? Factory else null
                val item = factory?.queuedItems?.firstOrNull() as? BuildQueueItem ?: continue
                val queue = (factory as? FactoryAccess)?.veilBuildQueue() ?: continue
                val produced = if (factory.currentQueuedItem === item) queue.buildProgress else item.progress
                if (!produced.isFinite()) continue
                activeProduction.add(unit.id)
                observe(production, updates, unit.id, handle, orderKey(factory, item), produced.coerceIn(0f, 1f), step)
            }

            val completed = construction.entries.iterator()
            while (completed.hasNext()) {
                val (id, previous) = completed.next()
                if (id in activeConstruction) continue
                completed.remove()
                if (identities[id] != previous.handle) continue
                val unit = adapter.nativeRoomUnit(id)
                val confirmed = unit != null && unit.buildProgress >= 1f &&
                    (unit.team?.teamId == team || adapter.canSeeNativeRoomUnit(unit, team))
                val value = if (confirmed) 1f else previous.state.progress
                updates += GroupWorkUpdate(previous.handle, value, 0f, finished = true)
            }
            val stopped = production.entries.iterator()
            while (stopped.hasNext()) {
                val (id, previous) = stopped.next()
                if (id in activeProduction) continue
                stopped.remove()
                if (identities[id] == previous.handle) {
                    updates += GroupWorkUpdate(previous.handle, 0f, 0f, previous.order, finished = true)
                }
            }
            return if (updates.isEmpty() && contactUpdates.isEmpty()) null else GroupFeedback(updates, contactUpdates)
        }

        private fun observe(
            entries: MutableMap<Long, Work>,
            updates: MutableList<GroupWorkUpdate>,
            id: Long,
            handle: Int,
            order: Int?,
            progress: Float,
            step: Float,
        ) {
            val previous = entries[id]
            if (previous == null || previous.handle != handle || previous.order != order) {
                entries[id] = Work(handle, order, NativeWorkRate(progress))
                updates += GroupWorkUpdate(handle, progress, 0f, order)
            } else if (previous.state.observe(progress, step)) {
                updates += GroupWorkUpdate(handle, progress, previous.state.rate, order)
            }
        }
    }

    class Guest {
        private val construction = HashMap<Int, Work>()
        private val production = HashMap<Int, Work>()

        fun clear() {
            construction.clear()
            production.clear()
        }

        fun commit(frame: GroupTick, projection: NativeProjection, reset: Boolean) {
            if (reset) {
                clear()
                projection.clearCombatContacts()
            } else {
                construction.values.forEach { it.state.advance(frame.stepDelta) }
                production.values.forEach { it.state.advance(frame.stepDelta) }
            }
            frame.feedback?.let { feedback ->
                feedback.contacts.forEach { projection.setCombatContact(it.handle, it.visible) }
                for (update in feedback.work) {
                    val entries = if (update.orderKey == null) construction else production
                    entries.remove(update.handle)
                    if (!update.finished) {
                        val state = NativeWorkRate(update.progress).apply { anchor(update.progress, update.rate) }
                        entries[update.handle] = Work(update.handle, update.orderKey, state)
                    } else if (update.orderKey == null && update.progress == 1f) {
                        projection.unit(update.handle)?.let { if (it.buildProgress != 1f) it.setBuildProgress(1f) }
                    }
                }
            }

            construction.values.removeIf { work ->
                val unit = projection.unit(work.handle) ?: return@removeIf true
                val progress = work.state.progress.coerceAtMost(Math.nextDown(1f))
                if (abs(unit.buildProgress - progress) > WORK_PROGRESS_TOLERANCE) unit.setBuildProgress(progress)
                false
            }
            production.values.removeIf { work ->
                val unit = projection.unit(work.handle) ?: return@removeIf true
                val factory = unit as? Factory ?: return@removeIf true
                val item = factory.queuedItems.firstOrNull() as? BuildQueueItem ?: return@removeIf false
                if (orderKey(factory, item) != work.order) return@removeIf false
                val progress = work.state.progress.coerceAtMost(Math.nextDown(1f))
                if (factory.currentQueuedItem === item) {
                    (factory as? FactoryAccess)?.veilBuildQueue()?.let { queue ->
                        if (abs(queue.buildProgress - progress) > WORK_PROGRESS_TOLERANCE) {
                            queue.buildProgress = progress
                            item.progress = progress
                        }
                    }
                } else if (item.progress >= 0f && abs(item.progress - progress) > WORK_PROGRESS_TOLERANCE) {
                    item.progress = progress
                }
                false
            }
        }
    }

    private fun orderKey(factory: Factory, item: BuildQueueItem): Int =
        31 * (31 * (item.actionId?.id?.hashCode() ?: 0) + item.buildCount) + factory.queuedItems.size
}
