/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.rwml

import com.corrodinggames.rts.gameFramework.network.NetworkEngine
import io.github.rwpp.api.aoi.core.GroupBirth
import java.util.Collections

/** Records native object IDs in the order they are allocated during one authoritative frame. */
object ServerBirthOrder {
    private val parentStack = ThreadLocal.withInitial { ParentStack() }
    private val births = ArrayList<GroupBirth>()
    private val nextOrdinalByParent = HashMap<Long, Int>()

    @Volatile private var active = false
    val recording get() = active

    @Volatile private var frame = 0L

    @Volatile private var traceTick = -1L
    private val groupTraceEnabled = java.lang.Boolean.getBoolean("aoiveil.probe.groupTrace")

    @Synchronized
    fun beginFrame(tick: Long = -1L) {
        frame = Math.addExact(frame, 1L)
        traceTick = tick
        births.clear()
        nextOrdinalByParent.clear()
        parentStack.get().reset(frame)
        active = true
    }

    fun enterParent(parentId: Long) {
        require(parentId >= 0)
        parentStack.get().push(parentId)
    }

    fun exitParent() {
        val stack = parentStack.get()
        check(stack.depth > 0)
        stack.pop()
    }

    @Synchronized
    fun allocate(network: NetworkEngine): Long {
        val id = network.getNextUnitId()
        if (active) {
            require(id > 0)
            val stack = parentStack.get()
            val parentId = if (stack.frame == frame) stack.peek() else 0L
            val ordinal = nextOrdinalByParent[parentId] ?: 0
            nextOrdinalByParent[parentId] = Math.addExact(ordinal, 1)
            births.add(GroupBirth(parentId, ordinal, id))
            if (groupTraceEnabled) {
                println("AOIVEIL_GROUP_TRACE|birth|server|$traceTick|$parentId|$ordinal|$id")
            }
        }
        return id
    }

    @Synchronized
    fun drain(): List<GroupBirth> {
        active = false
        val result = Collections.unmodifiableList(ArrayList(births))
        if (groupTraceEnabled && result.isEmpty()) {
            println("AOIVEIL_GROUP_TRACE|birth-frame|server|$traceTick|0")
        }
        births.clear()
        nextOrdinalByParent.clear()
        return result
    }

    @Synchronized
    fun clear() {
        frame = Math.addExact(frame, 1L)
        active = false
        traceTick = -1L
        births.clear()
        nextOrdinalByParent.clear()
        parentStack.get().reset(frame)
    }

    /** Primitive stack: pushing a scope must not allocate once per updated object. */
    private class ParentStack {
        var ids = LongArray(32)
        var depth = 0
        var frame = -1L

        fun reset(frame: Long) {
            this.frame = frame
            depth = 0
        }

        fun push(parentId: Long) {
            if (depth == ids.size) ids = ids.copyOf(ids.size * 2)
            ids[depth++] = parentId
        }

        fun pop() {
            depth--
        }

        fun peek(): Long = if (depth == 0) 0L else ids[depth - 1]
    }
}
