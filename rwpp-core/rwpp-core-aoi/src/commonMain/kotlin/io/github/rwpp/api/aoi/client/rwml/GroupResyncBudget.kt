/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.core.GroupRef

/** Monotonic wall-clock budget for client automatic recovery requests. */
internal class GroupResyncBudget(
    private val globalIntervalNanos: Long = 5_000_000_000L,
    private val firstRetryNanos: Long = 10_000_000_000L,
    private val maxRetryNanos: Long = 120_000_000_000L,
    private val maxBatch: Int = 120,
) {
    private data class Retry(var attempts: Int = 0, var nextAllowedAt: Long = Long.MIN_VALUE)

    private val retries = HashMap<GroupRef, Retry>()
    private var lastBatchAt = Long.MIN_VALUE

    init {
        require(globalIntervalNanos > 0 && firstRetryNanos > 0 && maxRetryNanos >= firstRetryNanos)
        require(maxBatch > 0)
    }

    /** Reserves one bounded batch; call once per game frame, regardless of simulation tick state. */
    fun reserve(refs: Collection<GroupRef>, nowNanos: Long): List<GroupRef> {
        if (lastBatchAt != Long.MIN_VALUE && !elapsed(nowNanos, lastBatchAt, globalIntervalNanos)) return emptyList()
        val selected = refs.distinct().filter { ref ->
            val retry = retries[ref]
            retry == null || retry.nextAllowedAt == Long.MIN_VALUE || nowNanos >= retry.nextAllowedAt
        }.take(maxBatch)
        if (selected.isEmpty()) return emptyList()

        lastBatchAt = nowNanos
        selected.forEach { ref ->
            val retry = retries.getOrPut(ref) { Retry() }
            retry.attempts = (retry.attempts + 1).coerceAtMost(31)
            val multiplier = 1L shl (retry.attempts - 1).coerceAtMost(30)
            val delay = if (firstRetryNanos > maxRetryNanos / multiplier) {
                maxRetryNanos
            } else {
                minOf(maxRetryNanos, firstRetryNanos * multiplier)
            }
            retry.nextAllowedAt = saturatingAdd(nowNanos, delay)
        }
        return selected
    }

    fun clear(ref: GroupRef) {
        retries.remove(ref)
    }

    fun clearAll() {
        retries.clear()
        lastBatchAt = Long.MIN_VALUE
    }

    private fun elapsed(now: Long, then: Long, duration: Long): Boolean = now >= then && now - then >= duration

    private fun saturatingAdd(value: Long, delta: Long): Long =
        if (value > Long.MAX_VALUE - delta) Long.MAX_VALUE else value + delta
}
