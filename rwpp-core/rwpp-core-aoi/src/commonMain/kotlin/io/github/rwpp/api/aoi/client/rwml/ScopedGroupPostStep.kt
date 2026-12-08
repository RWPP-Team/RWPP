/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.RWGameEngine
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Tree
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.game.units.custom.UnitEventRequest
import com.corrodinggames.rts.gameFramework.utility.FastArrayList
import io.github.rwpp.api.aoi.accessor.UnitListAccess
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** Runs post-step work for one replay component without advancing unrelated units. */
internal object ScopedGroupPostStep {
    private val scoped = ArrayList<GameUnit>()
    private val scopedIds = HashSet<Long>()

    @Suppress("CAST_NEVER_SUCCEEDS") // Attached to the native class at load time by @AddInterface.
    fun updateCollisions(engine: RWGameEngine, memberIds: Set<Long>) {
        val list = GameUnit.unitList as UnitListAccess
        val originalItems = list.veilItems()
        val originalSize = list.veilSize()
        val selected = collect(memberIds, originalItems, originalSize)
        val scopedItems = arrayOfNulls<GameUnit>(selected.size.coerceAtLeast(1))
        for (index in selected.indices) scopedItems[index] = selected[index]
        @Suppress("UNCHECKED_CAST")
        val items = scopedItems as Array<GameUnit>
        try {
            list.veilSetItems(items)
            list.veilSetSize(selected.size)
            engine.unitGeoIndex.updateStaleUnitBuckets()
            OrderableUnit.updateAllCollisions(engine.lastDeltaSpeed)
        } finally {
            list.veilSetItems(originalItems)
            list.veilSetSize(originalSize)
        }
    }

    /** One pass over the live unit list; the buffers are reused across components and frames. */
    private fun collect(memberIds: Set<Long>, items: Array<out GameUnit?>, size: Int): ArrayList<GameUnit> {
        val buffer = scoped
        buffer.clear()
        scopedIds.clear()
        for (index in 0 until minOf(size, items.size)) {
            val unit = items[index] ?: continue
            if (unit.removed) continue
            if (unit.id !in memberIds && unit !is Tree) continue
            if (!scopedIds.add(unit.id)) continue
            buffer.add(unit)
        }
        return buffer
    }

    /** Keeps queued callbacks from unrelated components queued for the ordinary frame step. */
    fun processCustomEvents(memberIds: Set<Long>, stepDelta: Float) {
        val originalQueue = CustomUnit.unitEventQueue
        val originalEntries = ArrayList<Any>(originalQueue.size)
        val selected = ArrayList<Any>()
        val selectedIdentity = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<Any, Boolean>(),
        )
        for (index in originalQueue.indices) {
            val request = originalQueue.items()[index] as Any
            originalEntries.add(request)
            if (request is UnitEventRequest && request.customUnit?.id?.let(memberIds::contains) == true) {
                selected.add(request)
                selectedIdentity.add(request)
            }
        }
        CustomUnit.unitEventQueue = FastArrayList(selected)
        try {
            CustomUnit.processAllQueuedEvents(stepDelta, 0)
        } finally {
            val remaining = CustomUnit.unitEventQueue
            val remainingEntries = ArrayList<Any>(remaining.size)
            val remainingIdentity = java.util.Collections.newSetFromMap(
                java.util.IdentityHashMap<Any, Boolean>(),
            )
            for (index in remaining.indices) {
                val request = remaining.items()[index] as Any
                remainingEntries.add(request)
                remainingIdentity.add(request)
            }
            val originalIdentity = java.util.Collections.newSetFromMap(
                java.util.IdentityHashMap<Any, Boolean>(),
            ).apply { addAll(originalEntries) }
            val merged = ArrayList<Any>(originalEntries.size + remainingEntries.size)
            originalEntries.forEach { request ->
                if (request !in selectedIdentity || request in remainingIdentity) merged.add(request)
            }
            remainingEntries.forEach { request ->
                if (request !in originalIdentity) merged.add(request)
            }
            CustomUnit.unitEventQueue = FastArrayList(merged)
        }
    }
}
