/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.selection

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

internal data class SmoothedCameraPosition(val x: Float, val y: Float)

/**
 * Analytical critically-damped spring smoother for selection-group camera follow.
 *
 * Unlike per-tick teleporting (`centerCameraOn`), this integrates in real frame time with zero
 * overshoot, filters out high-frequency unit separation jitter, uses a screen-pixel hysteresis
 * deadzone to eliminate `(int)(cameraWorldX * zoomScale)` truncation flicker, and handles
 * periodic connected-map seams via shortest wrapped deltas.
 */
internal class SelectionCameraSmoother(
    private val trackingSmoothTimeSeconds: Float = DEFAULT_TRACKING_SMOOTH_TIME_SECONDS,
    private val transitionSmoothTimeSeconds: Float = DEFAULT_TRANSITION_SMOOTH_TIME_SECONDS,
) {
    private var initialized = false
    private var x = 0f
    private var y = 0f
    private var vx = 0f
    private var vy = 0f
    private var settled = false
    private var lastZoom = 0f
    private var lastStepNanos = 0L

    val isSettled: Boolean get() = settled

    fun reset() {
        initialized = false
        x = 0f
        y = 0f
        vx = 0f
        vy = 0f
        settled = false
        lastZoom = 0f
        lastStepNanos = 0L
    }

    /** Clears elapsed-time continuity (e.g. while a pause dialog blocks camera updates). */
    fun pauseTiming() {
        lastStepNanos = 0L
        vx = 0f
        vy = 0f
    }

    fun stepRealtime(
        currentX: Float,
        currentY: Float,
        targetX: Float,
        targetY: Float,
        nowNanos: Long,
        zoom: Float = 1f,
        periodX: Float = 0f,
        periodY: Float = 0f,
    ): SmoothedCameraPosition {
        val dt = if (lastStepNanos == 0L || nowNanos <= lastStepNanos) {
            DEFAULT_INITIAL_DT_SECONDS
        } else {
            ((nowNanos - lastStepNanos) / 1_000_000_000.0).toFloat()
        }
        lastStepNanos = nowNanos
        return step(currentX, currentY, targetX, targetY, dt, zoom, periodX, periodY)
    }

    fun step(
        currentX: Float,
        currentY: Float,
        targetX: Float,
        targetY: Float,
        dtSeconds: Float,
        zoom: Float = 1f,
        periodX: Float = 0f,
        periodY: Float = 0f,
    ): SmoothedCameraPosition {
        if (!targetX.isFinite() || !targetY.isFinite()) {
            return SmoothedCameraPosition(currentX, currentY)
        }
        val safeZoom = zoom.takeIf { it.isFinite() && it > 0.05f } ?: 1f
        val safeCurrentX = if (currentX.isFinite()) currentX else targetX
        val safeCurrentY = if (currentY.isFinite()) currentY else targetY

        if (!initialized || !x.isFinite() || !y.isFinite()) {
            x = safeCurrentX
            y = safeCurrentY
            vx = 0f
            vy = 0f
            settled = false
            lastZoom = safeZoom
            initialized = true
        } else if (abs(safeZoom - lastZoom) > 1e-4f) {
            // Native zoom adjusts cameraWorldX/Y around the zoom pivot; resync smoothly from there.
            x = safeCurrentX
            y = safeCurrentY
            vx = 0f
            vy = 0f
            settled = false
            lastZoom = safeZoom
        }

        val dx = shortestPeriodicDelta(x - targetX, periodX)
        val dy = shortestPeriodicDelta(y - targetY, periodY)
        val distance = hypot(dx, dy)
        val enterDeadzone = SETTLE_ENTER_SCREEN_PX / safeZoom
        val exitDeadzone = SETTLE_EXIT_SCREEN_PX / safeZoom
        val settleMaxSpeed = SETTLE_MAX_SPEED_SCREEN_PX / safeZoom

        if (settled) {
            if (distance <= exitDeadzone) {
                vx = 0f
                vy = 0f
                return SmoothedCameraPosition(x, y)
            }
            settled = false
        } else if (distance <= enterDeadzone && hypot(vx, vy) <= settleMaxSpeed) {
            vx = 0f
            vy = 0f
            settled = true
            return SmoothedCameraPosition(x, y)
        }

        val dt = if (dtSeconds.isFinite()) dtSeconds.coerceIn(MIN_DT_SECONDS, MAX_DT_SECONDS) else DEFAULT_INITIAL_DT_SECONDS
        val transitionWeight = ((distance - TRANSITION_START_WORLD_PX) / TRANSITION_SPAN_WORLD_PX).coerceIn(0f, 1f)
        val smoothTime = (trackingSmoothTimeSeconds +
            (transitionSmoothTimeSeconds - trackingSmoothTimeSeconds) * transitionWeight)
            .coerceAtLeast(0.02f)

        val omega = 2f / smoothTime
        val decay = exp((-omega * dt).toDouble()).toFloat()
        val tempX = (vx + omega * dx) * dt
        val tempY = (vy + omega * dy) * dt
        vx = (vx - omega * tempX) * decay
        vy = (vy - omega * tempY) * decay
        x = wrapPeriodic(targetX + (dx + tempX) * decay, periodX)
        y = wrapPeriodic(targetY + (dy + tempY) * decay, periodY)
        return SmoothedCameraPosition(x, y)
    }

    companion object {
        const val DEFAULT_TRACKING_SMOOTH_TIME_SECONDS = 0.095f
        const val DEFAULT_TRANSITION_SMOOTH_TIME_SECONDS = 0.145f
        private const val TRANSITION_START_WORLD_PX = 60f
        private const val TRANSITION_SPAN_WORLD_PX = 200f
        private const val SETTLE_ENTER_SCREEN_PX = 0.55f
        private const val SETTLE_EXIT_SCREEN_PX = 1.45f
        private const val SETTLE_MAX_SPEED_SCREEN_PX = 8f
        private const val MIN_DT_SECONDS = 0.0005f
        private const val MAX_DT_SECONDS = 0.05f
        private const val DEFAULT_INITIAL_DT_SECONDS = 1f / 60f

        internal fun shortestPeriodicDelta(delta: Float, period: Float): Float {
            if (!period.isFinite() || period <= 0f) return delta
            var wrapped = delta % period
            if (wrapped > period / 2f) wrapped -= period
            if (wrapped < -period / 2f) wrapped += period
            return wrapped
        }

        internal fun wrapPeriodic(position: Float, period: Float): Float {
            if (!period.isFinite() || period <= 0f) return position
            val mod = position % period
            return if (mod >= 0f) mod else (mod + period).let { if (it < period) it else 0f }
        }
    }
}
