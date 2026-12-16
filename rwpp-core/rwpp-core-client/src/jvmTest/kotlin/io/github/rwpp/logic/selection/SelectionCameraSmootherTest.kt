/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.selection

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SelectionCameraSmootherTest {
    @Test
    fun glidesSmoothlyWithoutOvershootOnJumpAndRollover() {
        val smoother = SelectionCameraSmoother()
        var pos = SmoothedCameraPosition(0f, 0f)
        var previousX = 0f
        repeat(60) {
            pos = smoother.step(pos.x, pos.y, targetX = 1_000f, targetY = 500f, dtSeconds = 1f / 60f, zoom = 1f)
            assertTrue(pos.x >= previousX - 1e-4f, "Camera must approach target monotonically without jitter")
            assertTrue(pos.x <= 1_000.01f, "Critically damped spring must not overshoot targetX: ${pos.x}")
            assertTrue(pos.y <= 500.01f, "Critically damped spring must not overshoot targetY: ${pos.y}")
            previousX = pos.x
        }
        assertTrue(abs(pos.x - 1_000f) < 1f, "Should converge close to target after 1s: ${pos.x}")
        assertTrue(abs(pos.y - 500f) < 1f, "Should converge close to target after 1s: ${pos.y}")
    }

    @Test
    fun settlesAndSuppressesSubPixelMicroJitter() {
        val smoother = SelectionCameraSmoother()
        var pos = SmoothedCameraPosition(200f, 300f)
        // Converge onto stationary unit.
        repeat(30) {
            pos = smoother.step(pos.x, pos.y, targetX = 200f, targetY = 300f, dtSeconds = 1f / 60f, zoom = 1f)
        }
        assertTrue(smoother.isSettled)
        val settledPos = pos

        // High-frequency +-1px collision wobble must not shake the camera.
        for (frame in 0 until 20) {
            val wobble = if (frame % 2 == 0) 0.9f else -0.9f
            pos = smoother.step(pos.x, pos.y, targetX = 200f + wobble, targetY = 300f - wobble, dtSeconds = 1f / 60f, zoom = 1f)
            assertEquals(settledPos, pos, "Sub-deadzone wobble should not twitch settled camera")
        }

        // Real unit movement exits the hysteresis deadzone immediately.
        pos = smoother.step(pos.x, pos.y, targetX = 220f, targetY = 300f, dtSeconds = 1f / 60f, zoom = 1f)
        assertFalse(smoother.isSettled)
        assertTrue(pos.x > settledPos.x)
    }

    @Test
    fun highAndLowFrameRatesFollowMatchingTrajectories() {
        val lowFps = SelectionCameraSmoother()
        val highFps = SelectionCameraSmoother()
        var lowPos = SmoothedCameraPosition(0f, 0f)
        var highPos = SmoothedCameraPosition(0f, 0f)

        // Simulate 0.4s of tracking a unit moving at 120 px/s.
        val totalSeconds = 0.4f
        val lowSteps = 24 // 60 FPS
        val highSteps = 96 // 240 FPS
        for (i in 1..lowSteps) {
            val t = i * (totalSeconds / lowSteps)
            lowPos = lowFps.step(lowPos.x, lowPos.y, targetX = 300f + 120f * t, targetY = 100f, dtSeconds = totalSeconds / lowSteps)
        }
        for (i in 1..highSteps) {
            val t = i * (totalSeconds / highSteps)
            highPos = highFps.step(highPos.x, highPos.y, targetX = 300f + 120f * t, targetY = 100f, dtSeconds = totalSeconds / highSteps)
        }
        assertTrue(abs(lowPos.x - highPos.x) < 4f, "60Hz (${lowPos.x}) and 240Hz (${highPos.x}) should match closely")
        assertTrue(abs(lowPos.y - highPos.y) < 1f, "60Hz (${lowPos.y}) and 240Hz (${highPos.y}) should match closely")
    }

    @Test
    fun connectedMapSeamWrapsViaShortestDelta() {
        val smoother = SelectionCameraSmoother()
        var pos = SmoothedCameraPosition(990f, 100f)
        // Target wrapped across the 1000px horizontal seam to x=15 (delta = +25px, not -975px).
        repeat(30) {
            pos = smoother.step(
                pos.x, pos.y, targetX = 15f, targetY = 100f,
                dtSeconds = 1f / 60f, zoom = 1f, periodX = 1_000f, periodY = 0f,
            )
            // Must stay near the seam (either >= 985 or <= 20), never crossing the map middle.
            assertTrue(pos.x >= 985f || pos.x <= 20f, "Camera flew across map instead of crossing seam: ${pos.x}")
        }
        assertTrue(abs(SelectionCameraSmoother.shortestPeriodicDelta(pos.x - 15f, 1_000f)) < 2f)
    }

    @Test
    fun zoomChangeResyncsFromUpdatedNativeCameraOrigin() {
        val smoother = SelectionCameraSmoother()
        val p1 = smoother.step(100f, 100f, targetX = 100f, targetY = 100f, dtSeconds = 1f / 60f, zoom = 1f)
        assertEquals(100f, p1.x)

        // Native zoom pivoted cameraWorldX to 250 while target is 260; next step starts from 250, not 100.
        val p2 = smoother.step(250f, 250f, targetX = 260f, targetY = 260f, dtSeconds = 1f / 60f, zoom = 1.5f)
        assertTrue(p2.x in 250f..260f, "Zoom pivot resync should step smoothly from 250 toward 260, got ${p2.x}")
    }
}
