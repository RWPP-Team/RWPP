/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.host

import io.github.rwpp.api.aoi.core.GroupRef

/** Per-connection server budget for client-requested automatic group recovery. */
internal class GroupRecoveryBudget(
    private val globalIntervalNanos: Long = 5_000_000_000L,
    private val firstComponentNanos: Long = 10_000_000_000L,
    private val maxComponentNanos: Long = 120_000_000_000L,
    private val resetAfterQuietNanos: Long = 120_000_000_000L,
    private val maxBatch: Int = 120,
) {
    private data class Retry(var attempts: Int = 0, var nextAllowedAt: Long = Long.MIN_VALUE, var lastServedAt: Long)

    private val retries = HashMap<GroupRef, Retry>()
    private var lastBatchAt = Long.MIN_VALUE
    private var fullAttempts = 0
    private var fullNextAllowedAt = Long.MIN_VALUE
    private var lastFullServedAt = Long.MIN_VALUE

    init {
        require(globalIntervalNanos > 0 && firstComponentNanos > 0)
        require(maxComponentNanos >= firstComponentNanos && resetAfterQuietNanos > 0 && maxBatch > 0)
    }

    fun isRateLimited(ref: GroupRef, nowNanos: Long): Boolean {
        if (isGlobalRateLimited(nowNanos)) return true
        val retry = retries[ref] ?: return false
        if (retry.lastServedAt != Long.MIN_VALUE && elapsed(nowNanos, retry.lastServedAt, resetAfterQuietNanos)) {
            retries.remove(ref)
            return false
        }
        return retry.nextAllowedAt != Long.MIN_VALUE && nowNanos < retry.nextAllowedAt
    }

    fun eligible(refs: Collection<GroupRef>, nowNanos: Long): List<GroupRef> {
        if (isGlobalRateLimited(nowNanos)) return emptyList()
        return refs.distinct().filterNot { isRateLimited(it, nowNanos) }.take(maxBatch)
    }

    /** Full restores share the connection-wide batch budget and add their own increasing backoff. */
    fun canServeFull(nowNanos: Long): Boolean {
        if (isGlobalRateLimited(nowNanos)) return false
        if (lastFullServedAt != Long.MIN_VALUE && elapsed(nowNanos, lastFullServedAt, resetAfterQuietNanos)) {
            resetFullRetry()
            return true
        }
        return fullNextAllowedAt == Long.MIN_VALUE || nowNanos >= fullNextAllowedAt
    }

    fun markServed(refs: Collection<GroupRef>, nowNanos: Long) {
        val served = refs.distinct()
        if (served.isEmpty()) return
        lastBatchAt = nowNanos
        markComponentsServed(served, nowNanos)
    }

    /** Record components covered by a full checkpoint without changing its shared batch timestamp. */
    fun markComponentsServed(refs: Collection<GroupRef>, nowNanos: Long) {
        val served = refs.distinct()
        if (served.isEmpty()) return
        served.forEach { ref ->
            val retry = retries.getOrPut(ref) { Retry(lastServedAt = Long.MIN_VALUE) }
            if (retry.lastServedAt != Long.MIN_VALUE &&
                elapsed(nowNanos, retry.lastServedAt, resetAfterQuietNanos)
            ) {
                retry.attempts = 0
            }
            retry.attempts = (retry.attempts + 1).coerceAtMost(31)
            val multiplier = 1L shl (retry.attempts - 1).coerceAtMost(30)
            val delay = if (firstComponentNanos > maxComponentNanos / multiplier) {
                maxComponentNanos
            } else {
                minOf(maxComponentNanos, firstComponentNanos * multiplier)
            }
            retry.nextAllowedAt = saturatingAdd(nowNanos, delay)
            retry.lastServedAt = nowNanos
        }
    }

    fun markFullServed(nowNanos: Long) {
        lastBatchAt = nowNanos
        if (lastFullServedAt != Long.MIN_VALUE && elapsed(nowNanos, lastFullServedAt, resetAfterQuietNanos)) {
            resetFullRetry()
        }
        fullAttempts = (fullAttempts + 1).coerceAtMost(31)
        val multiplier = 1L shl (fullAttempts - 1).coerceAtMost(30)
        val delay = if (firstComponentNanos > maxComponentNanos / multiplier) {
            maxComponentNanos
        } else {
            minOf(maxComponentNanos, firstComponentNanos * multiplier)
        }
        fullNextAllowedAt = saturatingAdd(nowNanos, delay)
        lastFullServedAt = nowNanos
    }

    fun isGlobalRateLimited(nowNanos: Long): Boolean =
        lastBatchAt != Long.MIN_VALUE && !elapsed(nowNanos, lastBatchAt, globalIntervalNanos)

    fun retain(current: Set<GroupRef>) {
        retries.keys.removeIf { it !in current }
    }

    fun clear(ref: GroupRef) {
        retries.remove(ref)
    }

    fun clearAll() {
        retries.clear()
        lastBatchAt = Long.MIN_VALUE
        resetFullRetry()
    }

    private fun resetFullRetry() {
        fullAttempts = 0
        fullNextAllowedAt = Long.MIN_VALUE
        lastFullServedAt = Long.MIN_VALUE
    }

    private fun elapsed(now: Long, then: Long, duration: Long): Boolean = now >= then && now - then >= duration

    private fun saturatingAdd(value: Long, delta: Long): Long =
        if (value > Long.MAX_VALUE - delta) Long.MAX_VALUE else value + delta
}
