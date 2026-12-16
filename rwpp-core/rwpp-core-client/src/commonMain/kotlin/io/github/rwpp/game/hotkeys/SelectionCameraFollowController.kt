/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.game.hotkeys

import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.game.camera.overscrollCameraAxis
import io.github.rwpp.game.camera.roomMapEdges
import io.github.rwpp.game.camera.wrapMapPosition
import io.github.rwpp.logic.selection.SelectionCameraSmoother
import io.github.rwpp.logic.selection.SelectionFollowSession
import kotlinx.coroutines.launch
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** Read-only state exposed for Android HUD rendering and native runtime probes. */
data class SelectionCameraFollowStatus(
    val active: Boolean = false,
    val capturedUnitIds: List<Long> = emptyList(),
    val anchorUnitId: Long? = null,
    val anchorTypeId: String? = null,
    val rolloverCount: Int = 0,
    /** Stable diagnostic token describing the current follow lifecycle. */
    val reason: String = "disabled",
)

/** Selection-group camera lock using the native camera positioning API; it never changes unit state. */
object SelectionCameraFollowController {
    @Volatile
    private var publishedStatus = SelectionCameraFollowStatus()
    private var session: SelectionFollowSession<GameUnit>? = null
    private var rollovers = 0
    private var capturedEngine: GameEngine? = null
    private var capturedMap: Any? = null
    private var lastSimulationTick = 0
    private var inputBlocked = false
    private val smoother = SelectionCameraSmoother()

    /** Probeable snapshot with native object IDs and current unit type. */
    val status: SelectionCameraFollowStatus get() = publishedStatus
    val isActive: Boolean get() = publishedStatus.active
    val capturedUnitIds: List<Long> get() = publishedStatus.capturedUnitIds
    val anchorUnitId: Long? get() = publishedStatus.anchorUnitId
    val anchorTypeId: String? get() = publishedStatus.anchorTypeId
    val rolloverCount: Int get() = publishedStatus.rolloverCount

    /** Toggle from UI/probe code. Selection capture and camera changes run on GameMainDispatcher. */
    fun toggle() {
        GameScope.launch { toggleOnGameThread(GameEngine.getInstance()) }
    }

    /** Explicitly releases the locked group from UI/probe code. */
    fun stop() {
        GameScope.launch { stopOnGameThread() }
    }

    internal fun toggleOnGameThread(engine: GameEngine) {
        if (session != null) {
            stopOnGameThread()
            return
        }
        val captured = engine.interfaceEngine.selectedUnits.filterIsInstance<GameUnit>().toList()
        val next = SelectionFollowSession(captured)
        val anchor = next.refreshAnchor(::isAliveFollowTarget)
        if (anchor == null) {
            session = null
            rollovers = 0
            smoother.reset()
            publishedStatus = SelectionCameraFollowStatus(
                capturedUnitIds = captured.map { it.id },
                reason = "no_living_selection",
            )
            return
        }
        session = next
        capturedEngine = engine
        capturedMap = engine.map
        lastSimulationTick = engine.simulationTick
        rollovers = 0
        inputBlocked = false
        smoother.reset()
        publish(next, anchor, active = true, reason = "following")
    }

    /**
     * Called alongside native hotkey polling at frame start to keep follow session state and
     * input-blocking state synchronized. Actual camera motion runs right before world rendering
     * via [stepBeforeRender] so camera movement never lags or sawtooths against simulation ticks.
     */
    internal fun updateOnGameThread(engine: GameEngine, blocked: Boolean) {
        inputBlocked = blocked
        val anchor = refreshSessionAnchor(engine, blocked) ?: return
        if (blocked) {
            smoother.pauseTiming()
            return
        }
        // Keep anchor metadata refreshed immediately even on frames that skip rendering.
        if (engine.skipNextRender) {
            stepCameraTowards(engine, anchor, System.nanoTime())
        }
    }

    /**
     * Called once per rendered frame right before native `drawGame`, after all simulation ticks
     * and AOI guest projections for the current frame have updated unit positions.
     */
    internal fun stepBeforeRender(engine: GameEngine) {
        if (session == null) return
        val anchor = refreshSessionAnchor(engine, inputBlocked) ?: return
        stepCameraTowards(engine, anchor, System.nanoTime())
    }

    private fun refreshSessionAnchor(engine: GameEngine, blocked: Boolean): GameUnit? {
        val captured = session ?: return null
        if (capturedEngine !== engine || capturedMap !== engine.map || engine.simulationTick < lastSimulationTick) {
            stopOnGameThread("session_changed")
            return null
        }
        if (blocked) {
            smoother.pauseTiming()
            return null
        }
        lastSimulationTick = engine.simulationTick
        val oldAnchor = captured.currentAnchor
        val anchor = captured.refreshAnchor(::isAliveFollowTarget)
        if (anchor == null) {
            val capturedIds = captured.capturedUnits.map { it.id }
            val finalRollovers = rollovers
            session = null
            capturedEngine = null
            capturedMap = null
            lastSimulationTick = 0
            rollovers = 0
            inputBlocked = false
            smoother.reset()
            publishedStatus = SelectionCameraFollowStatus(
                capturedUnitIds = capturedIds,
                rolloverCount = finalRollovers,
                reason = "no_living_members",
            )
            return null
        }

        val changed = oldAnchor !== anchor
        if (changed && oldAnchor != null) rollovers++
        if (changed) publish(
            captured,
            anchor,
            active = true,
            reason = if (oldAnchor == null) "following" else "anchor_changed"
        )
        return anchor
    }

    private fun stepCameraTowards(engine: GameEngine, anchor: GameUnit, nowNanos: Long) {
        val zoom = engine.zoomScale.takeIf { it.isFinite() && it > 0.05f } ?: 1f
        val rawTargetX = anchor.x - engine.gameAreaWorldWidth / 2f
        val rawTargetY = anchor.y - engine.viewHeight / 2f
        val map = engine.map
        val edges = roomMapEdges(engine)
        val overscrollMargin = runCatching { appKoin.get<Settings>() }.getOrNull()
            ?.takeIf { it.allowCameraOverscroll }
            ?.cameraOverscrollPixels
            ?.coerceIn(0f, 800f)
            ?.div(zoom)
            ?: 0f

        val periodX = if (map != null && edges.horizontal) map.pixelWidth else 0f
        val periodY = if (map != null && edges.vertical) map.pixelHeight else 0f
        val targetX = when {
            map == null -> rawTargetX
            edges.horizontal -> wrapMapPosition(rawTargetX, map.pixelWidth)
            else -> overscrollCameraAxis(rawTargetX, map.pixelWidth, engine.gameAreaWorldWidth, overscrollMargin)
        }
        val targetY = when {
            map == null -> rawTargetY
            edges.vertical -> wrapMapPosition(rawTargetY, map.pixelHeight)
            else -> overscrollCameraAxis(rawTargetY, map.pixelHeight, engine.viewHeight, overscrollMargin)
        }

        // Prevent residual manual pan or native camera follow inertia from fighting smooth follow.
        engine.cameraPanVelocityX = 0f
        engine.cameraPanVelocityY = 0f
        engine.cameraVelocityX = 0f
        engine.cameraVelocityY = 0f

        val next = smoother.stepRealtime(
            currentX = engine.cameraWorldX,
            currentY = engine.cameraWorldY,
            targetX = targetX,
            targetY = targetY,
            nowNanos = nowNanos,
            zoom = zoom,
            periodX = periodX,
            periodY = periodY,
        )
        engine.setCamera(next.x, next.y)
        engine.clampCamera()
    }

    private fun stopOnGameThread(reason: String = "disabled") {
        session = null
        capturedEngine = null
        capturedMap = null
        lastSimulationTick = 0
        rollovers = 0
        inputBlocked = false
        smoother.reset()
        publishedStatus = SelectionCameraFollowStatus(reason = reason)
    }

    private fun isAliveFollowTarget(unit: GameUnit): Boolean =
        !unit.dead && !unit.removed && unit.transportedBy == null

    private fun publish(
        group: SelectionFollowSession<GameUnit>,
        anchor: GameUnit,
        active: Boolean,
        reason: String,
    ) {
        publishedStatus = SelectionCameraFollowStatus(
            active = active,
            capturedUnitIds = group.capturedUnits.map { it.id },
            anchorUnitId = anchor.id,
            anchorTypeId = runCatching { anchor.unitTypeInterface.internalName }.getOrNull(),
            rolloverCount = rollovers,
            reason = reason,
        )
    }
}
