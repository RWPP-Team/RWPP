/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.hud

import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.units.AttackMode
import com.corrodinggames.rts.game.units.EditorUnit
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.WaypointType
import com.corrodinggames.rts.game.units.custom.CustomUnit
import com.corrodinggames.rts.gameFramework.CommandControllerCommand
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import io.github.rwpp.logic.hud.GameUiPauseState
import io.github.rwpp.mixin.building.NativeBuildingPlanningCommandAccess
import java.util.IdentityHashMap
import com.corrodinggames.rts.game.units.Unit as NativeUnit

/**
 * Prevents non-attacking units (builders, dropships, hovercrafts, unarmed custom units) from
 * charging into enemy attackers during vanilla Guard orders.
 *
 * Vanilla `OrderableUnit.processGuardFollowWaypoint` checks `canAutoAttackUnit(attacker, true)`
 * without verifying `canAttack()`, so unarmed units sprint toward enemies and even interrupt
 * auto-repair. Issuing a standard `AttackMode.returnFire` command keeps `canAttackUnit` false on
 * every vanilla and RWPP peer while preserving Guard's follow, auto-repair, and build-assist logic
 * with zero simulation divergence and full compatibility with vanilla and AOI protocols (including
 * rooms with DisableHoldFireMode, which only blocks `AttackMode.holdFire`).
 */
internal object SafeGuardController {
    private const val MAX_UNITS_PER_COMMAND = 256
    private const val UPDATE_INTERVAL_MS = 100
    private const val PENDING_GUARD_TIMEOUT_MS = 3_000
    private const val RESTORE_RETRY_MS = 3_000

    private enum class State {
        PENDING_GUARD,
        GUARDING,
        RESTORING,
    }

    private class TrackedGuard(
        var previousMode: AttackMode,
        var state: State,
        var sentAt: Int,
    )

    private var map: Any? = null
    private var team: Team? = null
    private var scannedLoadedWorld = false
    private var nextCheck = 0
    private val tracked = IdentityHashMap<OrderableUnit, TrackedGuard>()

    internal fun hasAttackCapability(unit: OrderableUnit, depth: Int = 0): Boolean {
        if (unit.canAttack()) {
            val turrets = runCatching { unit.turretCount }.getOrDefault(0)
            if (turrets > 0 && (0 until turrets).any { runCatching { unit.turretCanAttack(it) }.getOrDefault(false) }) {
                return true
            }
        }
        if (depth >= 2 || unit !is CustomUnit) return false
        val attached = unit.attachedUnits ?: return false
        for (entry in attached) {
            val child = entry as? OrderableUnit ?: continue
            if (!child.dead && !child.removed && hasAttackCapability(child, depth + 1)) return true
        }
        return false
    }

    internal fun hasGuardWaypoint(unit: OrderableUnit): Boolean {
        val count = unit.waypointCount
        for (index in 0 until count) {
            if (unit.getWaypoint(index)?.type == WaypointType.guard) return true
        }
        return false
    }

    internal fun needsSafeGuardMode(unit: OrderableUnit): Boolean =
        unit !is EditorUnit && !unit.dead && !unit.removed && unit.transportedBy == null &&
            !unit.isBuilding && !hasAttackCapability(unit)

    internal fun resetForTest() {
        tracked.clear()
        map = null
        team = null
        scannedLoadedWorld = false
        nextCheck = 0
    }

    fun beforeOrderGuard(ui: InterfaceEngine, target: NativeUnit?) {
        if (target == null || target.dead || target.removed) return
        val engine = GameEngine.getInstance() ?: return
        if (!syncWorld(engine)) return
        val selected = ui.selectedUnits ?: return
        val now = engine.gameTimeMillis
        val toSuppress = ArrayList<OrderableUnit>()
        for (entry in selected) {
            val unit = entry as? OrderableUnit ?: continue
            if (!unit.selected || !ui.canPlayerControlUnit(unit) || !needsSafeGuardMode(unit)) continue
            val currentMode = unit.attackMode ?: AttackMode.onlyInRange
            if (currentMode == AttackMode.holdFire) continue
            val existing = tracked[unit]
            val previousMode = existing?.previousMode
                ?: currentMode.takeUnless { it == AttackMode.returnFire }
                ?: AttackMode.onlyInRange
            tracked[unit] = TrackedGuard(previousMode, State.PENDING_GUARD, now)
            if (currentMode != AttackMode.returnFire) {
                toSuppress.add(unit)
            }
        }
        if (toSuppress.isEmpty()) return
        for (batch in toSuppress.chunked(MAX_UNITS_PER_COMMAND)) {
            val command = ui.playerCommand
            batch.forEach(command::addUnit)
            command.setAttackMode(AttackMode.returnFire)
        }
    }

    fun update(engine: GameEngine) {
        if (!syncWorld(engine)) return
        if (engine.gamePaused || GameUiPauseState.blocked || engine.interfaceEngine.pauseMenuOpen ||
            engine.networkEngine.shouldGameBePaused()
        ) return
        val now = engine.gameTimeMillis
        if (!scannedLoadedWorld) {
            scannedLoadedWorld = true
            adoptLoadedReturnFireUnits(engine, now)
        }
        if (tracked.isEmpty() || now < nextCheck) return
        nextCheck = now + UPDATE_INTERVAL_MS

        val ui = engine.interfaceEngine
        val toRestore = LinkedHashMap<AttackMode, ArrayList<OrderableUnit>>()
        val toSuppressAgain = ArrayList<OrderableUnit>()
        val iterator = tracked.entries.iterator()
        while (iterator.hasNext()) {
            val (unit, entry) = iterator.next()
            if (unit.dead || unit.removed || unit is EditorUnit || !ui.canPlayerControlUnit(unit)) {
                iterator.remove()
                continue
            }
            if (unit.transportedBy != null) continue
            val currentMode = unit.attackMode ?: AttackMode.onlyInRange
            val canAttackNow = hasAttackCapability(unit)
            val guarding = hasGuardWaypoint(unit)

            if (canAttackNow) {
                if (currentMode == AttackMode.returnFire) {
                    if (entry.state != State.RESTORING || now - entry.sentAt >= RESTORE_RETRY_MS) {
                        val restoreMode = entry.previousMode.takeUnless { it == AttackMode.returnFire }
                            ?: AttackMode.onlyInRange
                        toRestore.getOrPut(restoreMode) { ArrayList() }.add(unit)
                        entry.state = State.RESTORING
                        entry.sentAt = now
                    }
                } else {
                    iterator.remove()
                }
                continue
            }

            if (guarding) {
                if (entry.state == State.RESTORING) {
                    entry.state = State.GUARDING
                    if (currentMode != AttackMode.returnFire && currentMode != AttackMode.holdFire) {
                        toSuppressAgain.add(unit)
                        entry.sentAt = now
                    }
                } else {
                    entry.state = State.GUARDING
                }
                continue
            }

            when (entry.state) {
                State.PENDING_GUARD -> {
                    if (now - entry.sentAt < PENDING_GUARD_TIMEOUT_MS || hasPendingGuardOrder(engine, unit)) continue
                    if (currentMode == AttackMode.returnFire) {
                        val restoreMode = entry.previousMode.takeUnless { it == AttackMode.returnFire }
                            ?: AttackMode.onlyInRange
                        toRestore.getOrPut(restoreMode) { ArrayList() }.add(unit)
                        entry.state = State.RESTORING
                        entry.sentAt = now
                    } else {
                        iterator.remove()
                    }
                }

                State.GUARDING -> {
                    if (hasPendingGuardOrder(engine, unit)) continue
                    if (currentMode == AttackMode.returnFire) {
                        val restoreMode = entry.previousMode.takeUnless { it == AttackMode.returnFire }
                            ?: AttackMode.onlyInRange
                        toRestore.getOrPut(restoreMode) { ArrayList() }.add(unit)
                        entry.state = State.RESTORING
                        entry.sentAt = now
                    } else {
                        iterator.remove()
                    }
                }

                State.RESTORING -> {
                    if (currentMode != AttackMode.returnFire) {
                        iterator.remove()
                    } else if (now - entry.sentAt >= RESTORE_RETRY_MS) {
                        val restoreMode = entry.previousMode.takeUnless { it == AttackMode.returnFire }
                            ?: AttackMode.onlyInRange
                        toRestore.getOrPut(restoreMode) { ArrayList() }.add(unit)
                        entry.sentAt = now
                    }
                }
            }
        }

        for (batch in toSuppressAgain.chunked(MAX_UNITS_PER_COMMAND)) {
            val command = ui.playerCommand
            batch.forEach(command::addUnit)
            command.setAttackMode(AttackMode.returnFire)
        }
        for ((mode, units) in toRestore) {
            for (batch in units.chunked(MAX_UNITS_PER_COMMAND)) {
                val command = ui.playerCommand
                batch.forEach(command::addUnit)
                command.setAttackMode(mode)
            }
        }
    }

    private fun adoptLoadedReturnFireUnits(engine: GameEngine, now: Int) {
        val ui = engine.interfaceEngine
        val units = NativeUnit.unitList ?: return
        for (entry in units) {
            val unit = entry as? OrderableUnit ?: continue
            if (unit.dead || unit.removed || unit is EditorUnit || unit.transportedBy != null) continue
            if (unit.attackMode != AttackMode.returnFire || !ui.canPlayerControlUnit(unit)) continue
            tracked.putIfAbsent(
                unit,
                TrackedGuard(
                    previousMode = AttackMode.onlyInRange,
                    state = State.GUARDING,
                    sentAt = now,
                ),
            )
        }
    }

    private fun syncWorld(engine: GameEngine): Boolean {
        val currentMap = engine.map
        val currentTeam = engine.playerTeam
        val spectatorOrReplay = currentTeam == null || currentTeam.isSpectator ||
            engine.replayEngine.isPlayingReplay || isAeroLiveObserver(engine)
        if (currentMap !== map || currentTeam !== team || spectatorOrReplay) {
            tracked.clear()
            nextCheck = 0
            scannedLoadedWorld = false
            map = currentMap
            team = currentTeam
        }
        return currentMap?.mapLoaded == true && !spectatorOrReplay
    }

    private fun hasPendingGuardOrder(engine: GameEngine, unit: OrderableUnit): Boolean {
        val controller = engine.commandController ?: return false
        return sequenceOf(controller.localPendingCommands, controller.networkPendingCommands, controller.issuedCommands)
            .filterNotNull()
            .flatMap { it.asSequence().filterIsInstance<CommandControllerCommand>() }
            .any { command ->
                val units = command as? NativeBuildingPlanningCommandAccess
                command.waypoint?.type == WaypointType.guard && units != null &&
                    (unit in units.rwppPlanningCommandUnits() || unit.id in units.rwppPlanningPendingUnitIds())
            }
    }
}
