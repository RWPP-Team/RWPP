/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.core.GroupBirth

/** Maps native allocations to the authoritative IDs announced for the current frame. */
object NativeBirthOrder {
    private val parentScope = ThreadLocal.withInitial { ParentStack() }
    private var birthsByOrdinal: Map<Pair<Long, Int>, Long> = emptyMap()
    private val nextOrdinalByParent = HashMap<Long, Int>()

    @Volatile private var active = false

    @Volatile private var frame = 0L

    @Volatile private var traceTick = -1L
    private val groupTraceEnabled = java.lang.Boolean.getBoolean("aoiveil.probe.groupTrace")
    private var missing = 0

    val missingCount: Int
        get() = synchronized(this) { missing }

    fun beginFrame(births: List<GroupBirth>, tick: Long = -1L) {
        val mapping = HashMap<Pair<Long, Int>, Long>(births.size)
        val simulationIds = HashSet<Long>(births.size)
        births.forEach { birth ->
            require(birth.parentId >= 0 && birth.ordinal >= 0 && birth.simulationId > 0)
            require(mapping.put(birth.parentId to birth.ordinal, birth.simulationId) == null)
            require(simulationIds.add(birth.simulationId))
        }
        synchronized(this) {
            frame = Math.addExact(frame, 1L)
            birthsByOrdinal = mapping.toMap()
            nextOrdinalByParent.clear()
            missing = 0
            traceTick = tick
            parentScope.get().reset(frame)
            active = true
        }
        if (groupTraceEnabled) {
            if (births.isEmpty()) println("AOIVEIL_GROUP_TRACE|birth-frame|client|$tick|0")
            births.sortedWith(compareBy<GroupBirth> { it.parentId }.thenBy { it.ordinal }).forEach { birth ->
                println(
                    "AOIVEIL_GROUP_TRACE|birth-expected|client|$tick|${birth.parentId}|${birth.ordinal}|${birth.simulationId}",
                )
            }
        }
    }

    /** Hot path: object updates push a scope without allocating a holder or a lambda. */
    fun enterParent(parentId: Long) {
        require(parentId >= 0)
        parentScope.get().push(parentId)
    }

    fun exitParent() {
        val stack = parentScope.get()
        check(stack.depth > 0)
        stack.pop()
    }

    fun <T> withParent(parentId: Long, block: () -> T): T {
        enterParent(parentId)
        try {
            return block()
        } finally {
            exitParent()
        }
    }

    fun nextId(): Long? = synchronized(this) {
        if (!active) return@synchronized null

        val stack = parentScope.get()
        val parentId = if (stack.frame == frame) stack.peek() else 0L
        val ordinal = nextOrdinalByParent[parentId] ?: 0
        nextOrdinalByParent[parentId] = Math.addExact(ordinal, 1)
        val id = birthsByOrdinal[parentId to ordinal]
        if (id == null) missing = Math.addExact(missing, 1)
        if (groupTraceEnabled) {
            println("AOIVEIL_GROUP_TRACE|birth-consume|client|$traceTick|$parentId|$ordinal|${id ?: "MISSING"}")
            if (id == null) {
                val caller = Throwable().stackTrace.filter { it.className.startsWith("com.corrodinggames.") }
                    .take(5).joinToString(";") { "${it.className}.${it.methodName}" }
                println("AOIVEIL_GROUP_TRACE|birth-missing-caller|client|$traceTick|$parentId|$ordinal|$caller")
            }
        }
        id
    }

    @Synchronized
    fun endFrame() {
        if (groupTraceEnabled) {
            birthsByOrdinal.entries.sortedWith(
                compareBy<Map.Entry<Pair<Long, Int>, Long>> { it.key.first }.thenBy { it.key.second },
            ).forEach { (key, id) ->
                if ((nextOrdinalByParent[key.first] ?: 0) <= key.second) {
                    println("AOIVEIL_GROUP_TRACE|birth-unused|client|$traceTick|${key.first}|${key.second}|$id")
                }
            }
        }
        active = false
        traceTick = -1L
    }

    @Synchronized
    fun clear() {
        frame = Math.addExact(frame, 1L)
        active = false
        traceTick = -1L
        birthsByOrdinal = emptyMap()
        nextOrdinalByParent.clear()
        missing = 0
        parentScope.get().reset(frame)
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
