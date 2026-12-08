/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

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

/** Host-anchored progress for HUDs that display an AOI guest's factory queue. */
fun projectedProductionProgress(factory: Factory, item: BuildQueueItem): Float? =
    ProtectedNativeRuntime.productionProgress(factory, item)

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
                for ((handle, progress, rate, orderKey, finished) in feedback.work) {
                    val entries = if (orderKey == null) construction else production
                    entries.remove(handle)
                    if (!finished) {
                        val state = NativeWorkRate(progress).apply { anchor(progress, rate) }
                        entries[handle] = Work(handle, orderKey, state)
                    }
                }
            }

            construction.keys.removeIf { projection.unit(it) == null }
            production.keys.removeIf { projection.unit(it) == null }
        }

        fun constructionProgress(handle: Int): Float? =
            construction[handle]?.state?.progress?.coerceAtMost(Math.nextDown(1f))

        // Cosmetic extrapolation must never advance the native queue or its resource payments.
        fun productionProgress(handle: Int, factory: Factory, item: BuildQueueItem): Float? =
            production[handle]?.takeIf { it.order == orderKey(factory, item) }
                ?.state?.progress?.coerceAtMost(Math.nextDown(1f))
    }

    private fun orderKey(factory: Factory, item: BuildQueueItem): Int =
        31 * (31 * (item.actionId?.id?.hashCode() ?: 0) + item.buildCount) + factory.queuedItems.size
}
