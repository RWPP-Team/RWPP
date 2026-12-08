/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("USELESS_CAST")

package io.github.rwpp.api.aoi.rwml

import com.corrodinggames.rts.gameFramework.GameObject
import io.github.rwpp.api.game.map.NativeMapEdges
import java.util.Collections
import java.util.IdentityHashMap

/** Gives existing objects a stable ID-ordered update pass while retaining native newborn updates. */
object ServerObjectStep {
    private val seen = Collections.newSetFromMap(IdentityHashMap<GameObject, Boolean>())
    private val ordered = ArrayList<GameObject>()
    private var mainStarted = false

    fun beginFrame() {
        seen.clear()
        ordered.clear()
        mainStarted = false
    }

    fun update(obj: GameObject, delta: Float) {
        if (obj.removed || obj.id <= 0) return

        if (!mainStarted) {
            mainStarted = true
            collectOrdered(obj)
            for (item in ordered) updateOnce(item, delta)
            return
        }

        updateOnce(obj, delta)
    }

    /** One pass over the live object list; the reused buffer avoids a per-frame copy chain. */
    private fun collectOrdered(trigger: GameObject) {
        val objects = GameObject.fastGameObjectList
        val items = objects.items()
        val size = objects.size
        ordered.clear()
        var present = false
        for (index in 0 until size) {
            val candidate = items[index] as? GameObject ?: continue
            if (candidate.removed || candidate.id <= 0) continue
            if (candidate === trigger) present = true
            ordered.add(candidate)
        }
        if (!present) ordered.add(trigger)
        ordered.sortWith(UpdateOrder)
    }

    private fun updateOnce(obj: GameObject, delta: Float) {
        if (obj.removed || obj.id <= 0 || !seen.add(obj)) return
        ServerBirthOrder.enterParent(obj.id)
        try {
            NativeMapEdges.update(obj, delta)
        } finally {
            ServerBirthOrder.exitParent()
        }
    }

    /** Long.compare keeps the ordering free of Kotlin's boxing comparator. */
    private object UpdateOrder : Comparator<GameObject> {
        override fun compare(left: GameObject, right: GameObject): Int = left.id.compareTo(right.id)
    }
}
