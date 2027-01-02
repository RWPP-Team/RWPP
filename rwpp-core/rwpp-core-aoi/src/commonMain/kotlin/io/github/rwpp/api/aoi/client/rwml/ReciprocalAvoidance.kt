/*
 * Copyright 2023-2026 RWPP contributors
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */
package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.rwml.nativeStages
import kotlin.math.sqrt

/**
 * Reciprocal velocity constraints for non-holonomic units. Project the closing
 * velocity onto a conservative supporting plane along the line of centres.
 * Two ordered sweeps give each participant half the correction. The steering
 * code limits it to a forward turn and braking; the engine owns actual motion.
 *
 * All coordinates and velocities are in 1/64 world units. Keep integer division,
 * truncation and pair order identical to NativeBroadphaseJni.projectPairs.
 */
internal class ReciprocalAvoidance {
    private var pairs = IntArray(7 * 128)
    private var changes = IntArray(0)
    private var count = 0
    private var logged = false

    fun begin(units: Int) {
        if (changes.size < 2 * units) changes = IntArray(2 * units + 128)
        count = 0
    }

    fun add(i: Int, j: Int, dx: Float, dy: Float, vx: Float, vy: Float, clearance: Float) {
        if (count >= 65536) return
        val k = count++ * 7
        if (k == pairs.size) pairs = pairs.copyOf(2 * k)
        pairs[k] = i
        pairs[k + 1] = j
        pairs[k + 2] = (dx * 64).toInt().coerceIn(-4096, 4096)
        pairs[k + 3] = (dy * 64).toInt().coerceIn(-4096, 4096)
        pairs[k + 4] = (vx * 64).toInt().coerceIn(-4096, 4096)
        pairs[k + 5] = (vy * 64).toInt().coerceIn(-4096, 4096)
        pairs[k + 6] = (clearance * 64).toInt().coerceIn(1, 4096)
    }

    fun solve(units: Int, diagnostics: Boolean) {
        if (count == 0) return
        val native = nativeStages?.project(pairs, count, changes, units) == true
        if (!native) project(pairs, count, changes, units)
        if (diagnostics && !logged) {
            println("RWPP avoidance native=$native units=$units pairs=$count")
            logged = true
        }
    }

    fun x(i: Int) = if (count == 0 || i < 0) 0f else changes[2 * i] / 64f
    fun y(i: Int) = if (count == 0 || i < 0) 0f else changes[2 * i + 1] / 64f

    companion object {
        fun project(pairs: IntArray, count: Int, out: IntArray, units: Int) {
            out.fill(0, 0, units * 2)
            repeat(2) {
                for (k in 0 until count * 7 step 7) {
                    val i = 2 * pairs[k]
                    val j = 2 * pairs[k + 1]
                    val x = pairs[k + 2]
                    val y = pairs[k + 3]
                    val d2 = x * x + y * y
                    if (d2 < 64) continue
                    val d = sqrt(d2.toDouble()).toInt()
                    val excess = x * (pairs[k + 4] + out[i] - out[j]) +
                        y * (pairs[k + 5] + out[i + 1] - out[j + 1]) - d * (d - pairs[k + 6]) / 12
                    if (excess <= 0) continue
                    for (axis in 0..1) {
                        val delta = (excess.toLong() * (if (axis == 0) x else y) / (2 * d2)).toInt()
                        out[i + axis] = (out[i + axis] - delta).coerceIn(-64, 64)
                        out[j + axis] = (out[j + axis] + delta).coerceIn(-64, 64)
                    }
                }
            }
        }
    }
}
