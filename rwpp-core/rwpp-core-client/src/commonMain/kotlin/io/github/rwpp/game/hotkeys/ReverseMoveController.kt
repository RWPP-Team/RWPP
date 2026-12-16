/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.hotkeys

import android.graphics.Color
import android.graphics.Point
import com.corrodinggames.rts.game.units.CommandType
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.UnitTypeInterface
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.AttackMoveAction
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.effects.EffectType
import com.corrodinggames.rts.gameFramework.effects.Priority
import com.corrodinggames.rts.gameFramework.sound.SoundEngine
import io.github.rwpp.api.game.impl.ReverseMoveProtocol
import io.github.rwpp.api.game.impl.RwppCommandOperation
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.game.camera.roomMapEdges
import io.github.rwpp.game.camera.wrapMapPosition
import io.github.rwpp.game.graphics.AeroOrderClicks
import io.github.rwpp.game.minimap.AeroMinimapOrders
import io.github.rwpp.logic.movement.VanillaReverseMovePlanner
import io.github.rwpp.logic.movement.VanillaReverseUnit
import io.github.rwpp.sound.Sounds

/**
 * Ground-targeting special action matching native `AttackMoveAction` input routing (confirm click
 * issues reverse move, holding the reverse hotkey also accepts normal order-click, Shift keeps
 * armed and queues waypoints, cancel click / Esc / repeat hotkey dismisses).
 */
internal object ReverseMoveAction : AttackMoveAction() {
    override fun getUnitType(): UnitTypeInterface? = null

    override fun compareTo(other: Any?): Int = a(other as? SpecialAction)

    override fun getDisplayName(): String = readI18n("rwpp.hotkeys.action.rwppReverseMove")

    override fun getDisplayDescription(): String = readI18n("rwpp.tactical.reverseMoveDescription")
}

internal object ReverseMoveController {
    @Volatile
    private var issuedWhileHotkeyHeld = false

    fun resetState() {
        issuedWhileHotkeyHeld = false
    }

    fun isActive(engine: GameEngine? = GameEngine.getInstance()): Boolean =
        engine?.interfaceEngine?.activeSpecialAction === ReverseMoveAction

    fun canControlReverseMoveUnit(engine: GameEngine, unit: OrderableUnit): Boolean =
        !unit.dead && !unit.removed && unit.transportedBy == null && !unit.isBuilding &&
            unit.moveSpeed > 0f && unit.canReceiveOrders() && engine.interfaceEngine.canPlayerControlUnit(unit)

    fun hasEligibleSelection(engine: GameEngine): Boolean =
        engine.interfaceEngine.selectedUnits.filterIsInstance<OrderableUnit>()
            .any { canControlReverseMoveUnit(engine, it) }

    fun desktopConfirmButton(engine: GameEngine = GameEngine.getInstance()): Int {
        val override = MouseControlPreferencesController.confirmButton(ActionType.attackMove.name)
        return override ?: if (engine.settings.mousePlacement == 2) 2 else 1
    }

    fun desktopOrderButton(engine: GameEngine = GameEngine.getInstance()): Int {
        val nativeOrders = MouseControlPreferencesController.nativeMouseOrders(engine.settings.mouseOrders)
        return when (nativeOrders) {
            1 -> 2
            2 -> 1
            else -> desktopConfirmButton(engine)
        }
    }

    fun toggleTargeting(engine: GameEngine = GameEngine.getInstance()): Boolean {
        if (isActive(engine)) {
            cancelTargeting(engine)
            return false
        }
        return beginTargeting(engine)
    }

    fun cancelTargeting(engine: GameEngine = GameEngine.getInstance()): Boolean {
        issuedWhileHotkeyHeld = false
        if (!isActive(engine)) return false
        engine.interfaceEngine.cancelActiveAction()
        runCatching { Sounds.playSound(Sounds.cancel) }
        return true
    }

    fun onHotkeyReleased(engine: GameEngine = GameEngine.getInstance()) {
        if (!issuedWhileHotkeyHeld) return
        issuedWhileHotkeyHeld = false
        val ui = engine.interfaceEngine ?: return
        if (ui.activeSpecialAction === ReverseMoveAction && !ui.isShiftKeyDown(engine)) {
            ui.cancelActiveAction()
        }
    }

    fun beginTargeting(engine: GameEngine = GameEngine.getInstance()): Boolean {
        if (engine.map == null || engine.replayEngine.isPlayingReplay || engine.playerTeam?.isSpectator != false) {
            return false
        }
        val ui = engine.interfaceEngine
        if (!hasEligibleSelection(engine)) {
            runCatching {
                ui.showScreenMessage(readI18n("rwpp.tactical.reverseMoveNoUnits"), 35)
                Sounds.playSound(Sounds.cancel)
            }
            return false
        }
        issuedWhileHotkeyHeld = false
        ui.cancelActiveAction()
        ui.specialActionSourceUnit = null
        ui.activeSpecialAction = ReverseMoveAction
        runCatching { Sounds.playSound(Sounds.select) }
        return true
    }

    fun orderReverseMove(engine: GameEngine, rawX: Float, rawY: Float, minimapPoint: Point?): Boolean {
        val map = engine.map ?: return false
        if (engine.replayEngine.isPlayingReplay || engine.playerTeam?.isSpectator != false) return false
        if (!rawX.isFinite() || !rawY.isFinite()) return false

        val ui = engine.interfaceEngine
        val units = ui.selectedUnits.filterIsInstance<OrderableUnit>().filter { canControlReverseMoveUnit(engine, it) }
        if (units.isEmpty()) return false

        if (GameEngine.isDesktopVersion() && NativeGameHotkeys.isReverseMoveHeld()) {
            issuedWhileHotkeyHeld = true
        }

        val edges = roomMapEdges(engine)
        val mapWidth = map.pixelWidth
        val mapHeight = map.pixelHeight
        val worldX = if (edges.horizontal) wrapMapPosition(rawX, mapWidth)
            else rawX.coerceIn(0f, (mapWidth - 1f).coerceAtLeast(0f))
        val worldY = if (edges.vertical) wrapMapPosition(rawY, mapHeight)
            else rawY.coerceIn(0f, (mapHeight - 1f).coerceAtLeast(0f))

        if (ReverseMoveProtocol.isForcedReverseAllowedInSession(engine)) {
            val command = ui.playerCommandQueued
            command.cancelDuplicateWaypoint = true
            ReverseMoveProtocol.setReverseMoveWaypoint(command, worldX, worldY)
            units.forEach(command::addUnit)
            RwppCommandOperation.ReverseMove.track(listOf(command))
        } else {
            // Mixed multiplayer room with unmodded vanilla clients: emit only standard vanilla MOVE orders.
            val byId = units.associateBy { it.id }
            val queued = ui.isShiftKeyDown(engine)
            val planned = VanillaReverseMovePlanner.plan(
                units = units.map {
                    VanillaReverseUnit(
                        id = it.id,
                        x = it.x,
                        y = it.y,
                        reverseSpeedPercentage = it.reverseSpeedPercentage,
                        ignoresBody = it.isMoveIgnoringBody,
                    )
                },
                targetX = worldX,
                targetY = worldY,
                mapWidth = mapWidth,
                mapHeight = mapHeight,
                initialQueued = queued,
            )
            for (item in planned) {
                val command = ui.playerCommand
                command.queueOrder = item.queued
                command.cancelDuplicateWaypoint = true
                command.setMoveWaypoint(item.targetX, item.targetY)
                item.unitIds.forEach { id -> byId[id]?.let(command::addUnit) }
            }
        }

        if (!ui.anySelectedUnitSupportsCommand(CommandType.move)) {
            engine.sound.playInterfaceSound(SoundEngine.move, 0.2f)
        }
        spawnOrderEffects(engine, worldX, worldY, minimapPoint)
        return true
    }

    private fun spawnOrderEffects(engine: GameEngine, worldX: Float, worldY: Float, minimapPoint: Point?) {
        val aeroClickEffects = runCatching { appKoin.get<Settings>().aeroOrderClickEffects }.getOrDefault(false)
        if (aeroClickEffects) {
            AeroOrderClicks.add(worldX, worldY, attack = false, reverse = true)
            AeroMinimapOrders.add(worldX, worldY)
            return
        }
        val effectScale = orderEffectScale(engine)
        val ground = engine.effectEngine.spawnEffectMarked(worldX, worldY, 0f, EffectType.custom, true, Priority.critical)
        if (ground != null) {
            ground.frameIndex = 8
            ground.color = Color.rgb(90, 220, 255)
            ground.life = 30f
            ground.lifeMax = ground.life
            ground.fadeOut = true
            ground.alpha = 2f
            ground.scaleFrom = 1.6f * effectScale
            ground.scaleTo = 2.8f * effectScale
            ground.constantScreenSize = true
        }
        if (minimapPoint != null) {
            val mapped = engine.minimap.worldToMinimap(minimapPoint.x.toFloat(), minimapPoint.y.toFloat())
            val marker = engine.effectEngine.spawnEffectMarked(
                mapped.x.toFloat(),
                mapped.y.toFloat(),
                0f,
                EffectType.custom,
                true,
                Priority.critical,
            )
            if (marker != null) {
                marker.drawLayer = 4
                marker.frameIndex = 8
                marker.color = Color.rgb(90, 220, 255)
                marker.life = 35f
                marker.lifeMax = ground?.life ?: 30f
                marker.fadeOut = true
                marker.alpha = 2f
                marker.scaleFrom = 0.7f
                marker.scaleTo = 1.3f
            }
        }
    }

    private fun orderEffectScale(engine: GameEngine): Float {
        var scale = if (GameEngine.isDesktopVersion()) 0.9f else 0.7f
        if (engine.zoomScale < 1f) {
            scale *= engine.zoomScale.coerceAtLeast(0.4f)
        }
        return scale
    }
}
