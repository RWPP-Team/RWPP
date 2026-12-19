/*
 * Copyright 2023-2026 RWPP contributors
 * Use of this source code is governed by the RWPP-Team Shield license.
 */

package io.github.rwpp.game

/** Owned by the simulation thread. A sudden drop to critical pressure can bypass a recent soft trim. */
internal class RuntimeHeapPressure {
    enum class Reclaim { NONE, TRIM, CRITICAL }

    private var nextSampleMs = 0L
    private var nextReclaimMs = 0L
    private var lastReclaim = Reclaim.NONE

    fun shouldSample(nowMs: Long): Boolean {
        if (nowMs < nextSampleMs) return false
        nextSampleMs = nowMs + 500
        return true
    }

    fun observe(nowMs: Long, maxBytes: Long, usedBytes: Long): Reclaim {
        if (maxBytes <= 0L || maxBytes == Long.MAX_VALUE) return Reclaim.NONE
        val headroom = maxBytes - usedBytes
        val requested = when {
            headroom < maxOf(12 * MIB, maxBytes / 12) -> Reclaim.CRITICAL
            headroom < maxOf(24 * MIB, maxBytes / 5) -> Reclaim.TRIM
            else -> Reclaim.NONE
        }
        if (requested == Reclaim.NONE || (nowMs < nextReclaimMs && requested <= lastReclaim)) return Reclaim.NONE
        lastReclaim = requested
        nextReclaimMs = nowMs + if (requested == Reclaim.CRITICAL) 20_000 else 8_000
        return requested
    }

    private companion object {
        const val MIB = 1024L * 1024L
    }
}
