/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.game.hotkeys

import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.GameObject
import com.corrodinggames.rts.gameFramework.InputController
import com.corrodinggames.rts.gameFramework.InputControllerButton
import com.corrodinggames.rts.gameFramework.InputControllerInputType
import com.corrodinggames.rts.gameFramework.InputControllerKeyInput
import com.corrodinggames.rts.gameFramework.gui.BattleInterface
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.config.Settings
import io.github.rwpp.game.audio.WorldSoundscapeEngine
import io.github.rwpp.game.building.BuildingPlanningController
import io.github.rwpp.game.hud.HoldFireAction
import io.github.rwpp.game.hud.isAeroLiveObserver
import io.github.rwpp.logic.hotkeys.HotkeyConflictReport
import io.github.rwpp.logic.hotkeys.canonicalHotkeyChord
import io.github.rwpp.logic.hotkeys.detectHotkeyConflicts
import io.github.rwpp.logic.hotkeys.hotkeyBindingSlots
import io.github.rwpp.logic.hotkeys.hotkeyEditableSlots
import io.github.rwpp.logic.hotkeys.normalizedHotkeyBindings
import io.github.rwpp.logic.hotkeys.validHotkeyBindings
import io.github.rwpp.logic.selection.SameTypeSelectionTracker
import io.github.rwpp.logic.selection.UnitCycleController
import io.github.rwpp.sound.Sounds
import com.corrodinggames.rts.game.units.Unit as GameUnit

/** Native controller ownership and unit actions; Compose state is supplied by the UI caller. */
internal object NativeGameHotkeys {
    private var owner: InputController? = null
    private var applied: Map<String, String>? = null
    private lateinit var sameTypeButton: InputControllerButton
    private lateinit var followSelectionButton: InputControllerButton
    private lateinit var lowHealthButton: InputControllerButton
    private lateinit var autoLoadButton: InputControllerButton
    private lateinit var buildingPlanningButton: InputControllerButton
    private lateinit var reclaimSelectionButton: InputControllerButton
    private lateinit var holdFireButton: InputControllerButton
    private lateinit var reverseMoveButton: InputControllerButton
    private lateinit var nextUnitButton: InputControllerButton
    private lateinit var previousUnitButton: InputControllerButton
    private lateinit var nextSubgroupButton: InputControllerButton
    private lateinit var previousSubgroupButton: InputControllerButton
    private val suppressedNativeDefaults = linkedMapOf<String, List<InputControllerInputType>>()
    private var reverseMoveWasHeld = false
    private val sameTypeSelectionTracker = SameTypeSelectionTracker()
    private val unitCycleController = UnitCycleController()
    private val nativeSelectionButtonDown = HashMap<InputControllerButton, Boolean>(40)
    private var pendingNativeNotice: PendingNativeSelectionNotice? = null

    private enum class NativeSelectionKind {
        DESELECT,
        WHOLE_ARMY,
        COMMAND_CENTER,
        CYCLE_BUILDERS,
        CYCLE_EXTRACTORS,
        CYCLE_FABRICATORS,
        CYCLE_LAND_FACTORIES,
        CYCLE_AIR_FACTORIES,
        SELECT_GROUP,
        CREATE_GROUP,
        ADD_GROUP,
    }

    private data class PendingNativeSelectionNotice(
        val kind: NativeSelectionKind,
        val keyBadge: String,
        val groupNumber: Int = 0,
        val previousSelectedCount: Int = 0,
    )

    private val nativeKeyCodeByName: Map<String, Int> by lazy {
        // Read native key constants without initializing the controller or platform logger.
        buildMap {
            Class.forName($$"com.corrodinggames.rts.gameFramework.utility.SlickToAndroidKeycodes$AndroidCodes")
                .fields.forEach { field ->
                    val code = runCatching { field.getInt(null) }.getOrNull() ?: return@forEach
                    if (code == 0) return@forEach
                    val name = field.name.replace("KEYCODE_", "").replace("KEY_", "")
                        .replace("NUMPAD_", "NUMPAD").replace("NUM_", "NUMPAD")
                    put(name, code)
                }
        }
    }

    private val nativeKeyNames: Set<String>
        get() = nativeKeyCodeByName.keys

    fun buttons(): List<InputControllerButton> {
        return buttons(GameEngine.getInstance().inputController)
    }

    /** Overload kept internal so JVM regressions can exercise ordering against a native controller fixture. */
    internal fun buttons(input: InputController): List<InputControllerButton> {
        if (owner !== input) {
            owner = input
            sameTypeButton = input.createConfigurableButton("RWPP Same Type").apply { addKeyBinding("T") }
            followSelectionButton =
                input.createConfigurableButton("RWPP Follow Selection").apply { addKeyBinding("CTRL+F") }
            lowHealthButton = input.createConfigurableButton("RWPP Low Health").apply { addKeyBinding("ALT+H") }
            autoLoadButton = input.createConfigurableButton("RWPP Auto Load").apply { addKeyBinding("ALT+L") }
            buildingPlanningButton =
                input.createConfigurableButton("RWPP Building Planning").apply { addKeyBinding("ALT+B") }
            reclaimSelectionButton =
                input.createConfigurableButton("RWPP Reclaim Selection").apply { addKeyBinding("ALT+R") }
            holdFireButton = input.createConfigurableButton("RWPP Hold Fire").apply { addKeyBinding("ALT+F") }
            reverseMoveButton = input.createConfigurableButton("RWPP Reverse Move").apply { addKeyBinding("F") }
            nextUnitButton = input.createConfigurableButton("RWPP Next Unit").apply { addKeyBinding("PERIOD") }
            previousUnitButton = input.createConfigurableButton("RWPP Previous Unit").apply { addKeyBinding("COMMA") }
            nextSubgroupButton = input.createConfigurableButton("RWPP Next Subgroup").apply { addKeyBinding("TAB") }
            previousSubgroupButton =
                input.createConfigurableButton("RWPP Previous Subgroup").apply { addKeyBinding("SHIFT+TAB") }
            placeBeforeControlGroupBlock(
                input, listOf(
                    sameTypeButton, nextUnitButton, previousUnitButton, nextSubgroupButton, previousSubgroupButton,
                    followSelectionButton,
                    lowHealthButton, autoLoadButton, buildingPlanningButton, reclaimSelectionButton,
                    holdFireButton, reverseMoveButton
                )
            )
            applied = null
            suppressedNativeDefaults.clear()
            reverseMoveWasHeld = false
            nativeSelectionButtonDown.clear()
            pendingNativeNotice = null
        }
        val listed = input.allButtons.filterIsInstance<InputControllerButton>().filter { it.configurable && !it.isHeader }
        val unitShortcuts = input.unitActionButtons + input.createGroupButtons +
                input.selectGroupButtons + input.addGroupToSelectionButtons
        return (listed - unitShortcuts.toSet()) + unitShortcuts.filter { it in listed }
    }

    fun holdFireBinding(input: InputController): InputControllerButton {
        if (owner !== input) buttons(input)
        return holdFireButton
    }

    fun isReverseMoveHeld(): Boolean =
        owner != null && ::reverseMoveButton.isInitialized && reverseMoveButton.isDown

    fun reverseMoveBindingLabel(): String {
        if (owner == null || !::reverseMoveButton.isInitialized) return "F"
        return reverseMoveButton.bindingLabel
            ?.takeIf { it.isNotBlank() && !it.substringAfterLast('+').equals("UNKNOWN", ignoreCase = true) }
            ?: "F"
    }

    fun apply(settings: Settings) {
        apply(GameEngine.getInstance().inputController, settings)
    }

    /** Preserve native bindings too: removing an override from Settings does not reset its button. */
    fun captureBindings(): () -> Unit = captureBindings(GameEngine.getInstance().inputController)

    internal fun captureBindings(input: InputController): () -> Unit {
        val bindings = buttons(input).associateWith { it.inputBindings.toList() }
        val suppressedSnapshot = suppressedNativeDefaults.mapValues { it.value.toList() }
        return {
            bindings.forEach { (button, original) ->
                button.inputBindings.clear()
                button.inputBindings.addAll(original)
            }
            applied = null
            suppressedNativeDefaults.clear()
            suppressedNativeDefaults.putAll(suppressedSnapshot)
        }
    }

    /** Native-controller overload allows deterministic tests without initializing the game singleton. */
    internal fun apply(input: InputController, settings: Settings) {
        migrateLegacyHotkeyDefaults(settings)
        // Avoid walking the complete native button list every game frame. The list only needs
        // rebuilding when the engine replaces its controller or the user changes bindings.
        if (owner === input && applied == settings.hotkeyBindings) return
        val buttons = buttons(input)
        buttons.forEach { button ->
            settings.hotkeyBindings[button.settingsKey]?.takeIf(::validNativeHotkeyBindings)?.let { value ->
                button.inputBindings.clear()
                normalizedHotkeyBindings(value).split(',').filter(String::isNotBlank)
                    .forEach { button.addKeyBinding(it) }
            }
        }
        reconcileBuiltInDefaultCollisions(input, settings)
        applied = settings.hotkeyBindings.toMap()
    }

    fun update(settings: Settings, blocked: Boolean) {
        val engine = GameEngine.getInstance() ?: return
        synchronized(engine.gameUpdateLock) {
            if (io.github.rwpp.graphics.nativeWorldFrame(engine) == null) {
                BuildingPlanningController.onGameUpdate(true)
                TouchShiftController.reset()
                WorldSoundscapeEngine.reset()
                return
            }
            apply(settings)
            WorldSoundscapeEngine.updateOnGameThread(engine)
            BuildingPlanningController.onGameUpdate(blocked)
            if (!blocked && followSelectionButton.isPressed) toggleFollowSelection(engine, settings)
            SelectionCameraFollowController.updateOnGameThread(
                engine,
                blocked || BuildingPlanningController.ownsIndependentPlanningInput()
            )
            if (blocked) {
                pendingNativeNotice = null
                syncNativeSelectionButtonStates(engine.inputController)
                return
            }
            flushPendingNativeSelectionNotice(engine, settings)
            if (sameTypeButton.isPressed) selectSameType(engine, settings = settings)
            when {
                previousSubgroupButton.isPressed -> cycleSubgroup(engine, forward = false, settings = settings)
                nextSubgroupButton.isPressed -> cycleSubgroup(engine, forward = true, settings = settings)
            }
            when {
                previousUnitButton.isPressed -> cycleUnit(engine, forward = false, settings = settings)
                nextUnitButton.isPressed -> cycleUnit(engine, forward = true, settings = settings)
            }
            if (lowHealthButton.isPressed) {
                selectLowHealth(engine, settings = settings)
            }
            if (autoLoadButton.isPressed) NativeTacticalActions.autoLoad(engine)
            if (buildingPlanningButton.isPressed) BuildingPlanningController.toggleMode()
            if (reclaimSelectionButton.isPressed) BuildingPlanningController.beginReclaimSelection()
            if (GameEngine.isDesktopVersion() && holdFireButton.isPressed) {
                HoldFireAction.toggle(engine, engine.interfaceEngine.selectedUnits)
            }
            if (reverseMoveButton.isPressed) ReverseMoveController.toggleTargeting(engine)
            val reverseHeld = reverseMoveButton.isDown
            if (reverseMoveWasHeld && !reverseHeld) {
                ReverseMoveController.onHotkeyReleased(engine)
            }
            reverseMoveWasHeld = reverseHeld
            pollNativeSelectionHotkeys(engine)
        }
    }

    /** Reuses the native command path for both keyboard and Android HUD controls. */
    fun selectAll(
        engine: GameEngine = GameEngine.getInstance(),
        settings: Settings? = null,
        keyBadgeOverride: String? = null,
    ) {
        val ui = engine.interfaceEngine
        ui.cancelActiveAction()
        ui.clearUnitSelection()
        var count = 0
        GameUnit.unitList.filterIsInstance<OrderableUnit>().filter {
            !it.dead && it.transportedBy == null && ui.canPlayerControlUnit(it)
        }.forEach {
            ui.selectUnit(it)
            count++
        }
        emitSelectionToast(
            engine = engine,
            settings = settings,
            keyBadge = keyBadgeOverride ?: "ALL",
            message = readI18n("rwpp.selection.toast.selectAll", count),
        )
    }

    fun selectLowHealth(
        engine: GameEngine = GameEngine.getInstance(),
        settings: Settings? = null,
        keyBadgeOverride: String? = null,
    ): Int {
        val count = NativeTacticalActions.selectLowHealth(
            engine = engine,
            announceNative = settings != null && !settings.hideOriginalHud,
        )
        val keyBadge = keyBadgeOverride ?: if (::lowHealthButton.isInitialized) {
            buttonBadgeLabel(lowHealthButton, "ALT+H")
        } else "ALT+H"
        emitSelectionToast(
            engine = engine,
            settings = settings,
            keyBadge = keyBadge,
            message = readI18n("rwpp.tactical.lowHealthResult", count),
            mirrorToNative = false,
        )
        return count
    }

    /**
     * Issues a native stop order (`InterfaceEngine.orderStop`) for controllable selected units and
     * cancels any armed targeting mode first so touch players do not accidentally fire a pending order.
     */
    fun orderStop(
        engine: GameEngine = GameEngine.getInstance(),
        settings: Settings? = null,
        keyBadgeOverride: String? = null,
    ): Int {
        if (engine.map == null || engine.replayEngine.isPlayingReplay ||
            engine.playerTeam?.isSpectator != false || isAeroLiveObserver(engine)
        ) {
            return 0
        }
        val ui = engine.interfaceEngine
        val keyBadge = keyBadgeOverride ?: "STOP"
        val hadActiveAction = ui.activeSpecialAction != null
        if (hadActiveAction) {
            ReverseMoveController.resetState()
            ui.cancelActiveAction()
        }
        val controllableCount = ui.selectedUnits.filterIsInstance<OrderableUnit>().count { unit ->
            !unit.dead && !unit.removed && unit.transportedBy == null && ui.canPlayerControlUnit(unit)
        }
        if (controllableCount <= 0) {
            val message = if (hadActiveAction) {
                readI18n("rwpp.selection.toast.stopActionCancelled")
            } else {
                readI18n("rwpp.selection.toast.stopNeedSelection")
            }
            if (!hadActiveAction) runCatching { Sounds.playSound(Sounds.cancel) }
            emitSelectionToast(engine, settings, keyBadge, message)
            return 0
        }
        ui.orderStop()
        emitSelectionToast(
            engine = engine,
            settings = settings,
            keyBadge = keyBadge,
            message = readI18n("rwpp.selection.toast.stopOrdered", controllableCount),
        )
        return controllableCount
    }

    /**
     * Reuses InterfaceEngine.selectAllUnitsOfType for single tap (on-screen) and expands to all
     * matching units across the entire map when triggered twice quickly for the same unit type.
     */
    fun selectSameType(
        engine: GameEngine = GameEngine.getInstance(),
        nowMillis: Long = System.nanoTime() / 1_000_000L,
        settings: Settings? = null,
        keyBadgeOverride: String? = null,
    ) {
        val ui = engine.interfaceEngine
        val keyBadge = keyBadgeOverride ?: if (::sameTypeButton.isInitialized) buttonBadgeLabel(sameTypeButton, "T") else "T"
        val selected = ui.selectedUnits.filterIsInstance<GameUnit>().firstOrNull()
        if (selected == null) {
            emitSelectionToast(
                engine = engine,
                settings = settings,
                keyBadge = keyBadge,
                message = readI18n("rwpp.selection.toast.sameTypeNeedSelection"),
            )
            return
        }
        val expandMapWide = sameTypeSelectionTracker.recordTap(
            mapIdentity = engine.map,
            teamId = selected.team?.teamId,
            unitTypeKey = selected.unitTypeInterface,
            nowMillis = nowMillis,
        )
        val unitName = unitDisplayName(selected)
        if (!expandMapWide) {
            ui.selectAllUnitsOfType(selected)
            val count = ui.selectedUnits.size
            val msg = if (unitName.isNotEmpty()) {
                readI18n("rwpp.selection.toast.sameTypeScreenNamed", unitName, count)
            } else {
                readI18n("rwpp.selection.toast.sameTypeScreen", count)
            }
            emitSelectionToast(engine, settings, keyBadge, msg)
            return
        }
        ui.lastClickedUnit = null
        for (item in GameObject.fastGameObjectList) {
            val candidate = item as? GameUnit ?: continue
            if (candidate.dead || candidate.removed || candidate.transportedBy != null) continue
            if (candidate.team !== selected.team) continue
            if (!BattleInterface.canUnitsShareActions(candidate, selected)) continue
            if (candidate.team !== engine.playerTeam && !candidate.isVisibleToPlayer()) continue
            ui.selectUnit(candidate)
        }
        val count = ui.selectedUnits.size
        val msg = if (unitName.isNotEmpty()) {
            readI18n("rwpp.selection.toast.sameTypeMapNamed", unitName, count)
        } else {
            readI18n("rwpp.selection.toast.sameTypeMap", count)
        }
        emitSelectionToast(engine, settings, keyBadge, msg)
    }

    fun cycleUnit(
        engine: GameEngine = GameEngine.getInstance(),
        forward: Boolean = true,
        settings: Settings? = null,
        keyBadgeOverride: String? = null,
    ) {
        val ui = engine.interfaceEngine
        val keyBadge = keyBadgeOverride ?: when {
            forward && ::nextUnitButton.isInitialized -> buttonBadgeLabel(nextUnitButton, ".")
            !forward && ::previousUnitButton.isInitialized -> buttonBadgeLabel(previousUnitButton, ",")
            forward -> "."
            else -> ","
        }
        val allControllable = collectControllableCycleEntries(engine)
        if (allControllable.isEmpty()) {
            emitSelectionToast(engine, settings, keyBadge, readI18n("rwpp.selection.toast.noControllableUnits"))
            return
        }
        val currentSelection = collectSelectedCycleEntries(ui)
        val result = unitCycleController.cycleUnit(
            mapIdentity = engine.map,
            teamId = engine.playerTeam?.teamId,
            allControllable = allControllable,
            currentSelection = currentSelection,
            forward = forward,
        ) ?: return
        val target = result.unit
        ui.cancelActiveAction()
        ui.clearUnitSelection()
        ui.selectUnit(target)
        engine.centerCameraOn(target.x, target.y)
        val unitName = unitDisplayName(target)
        val key = if (forward) {
            if (unitName.isNotEmpty()) "rwpp.selection.toast.nextUnitNamed" else "rwpp.selection.toast.nextUnit"
        } else {
            if (unitName.isNotEmpty()) "rwpp.selection.toast.previousUnitNamed" else "rwpp.selection.toast.previousUnit"
        }
        val msg = if (unitName.isNotEmpty()) {
            readI18n(key, unitName, result.index + 1, result.total)
        } else {
            readI18n(key, result.index + 1, result.total)
        }
        emitSelectionToast(engine, settings, keyBadge, msg)
    }

    fun cycleSubgroup(
        engine: GameEngine = GameEngine.getInstance(),
        forward: Boolean = true,
        settings: Settings? = null,
        keyBadgeOverride: String? = null,
    ) {
        val ui = engine.interfaceEngine
        val keyBadge = keyBadgeOverride ?: when {
            forward && ::nextSubgroupButton.isInitialized -> buttonBadgeLabel(nextSubgroupButton, "TAB")
            !forward && ::previousSubgroupButton.isInitialized -> buttonBadgeLabel(previousSubgroupButton, "SHIFT+TAB")
            forward -> "TAB"
            else -> "SHIFT+TAB"
        }
        val allControllable = collectControllableCycleEntries(engine)
        if (allControllable.isEmpty()) {
            emitSelectionToast(engine, settings, keyBadge, readI18n("rwpp.selection.toast.noControllableUnits"))
            return
        }
        val currentSelection = collectSelectedCycleEntries(ui)
        val result = unitCycleController.cycleSubgroup(
            mapIdentity = engine.map,
            teamId = engine.playerTeam?.teamId,
            allControllable = allControllable,
            currentSelection = currentSelection,
            forward = forward,
        )
        if (result == null) {
            emitSelectionToast(engine, settings, keyBadge, readI18n("rwpp.selection.toast.noOtherSubgroup"))
            return
        }
        ui.cancelActiveAction()
        ui.clearUnitSelection()
        result.units.forEach { ui.selectUnit(it) }
        val unitName = result.units.firstOrNull()?.let(::unitDisplayName).orEmpty()
        val key = if (forward) {
            if (unitName.isNotEmpty()) "rwpp.selection.toast.nextSubgroupNamed" else "rwpp.selection.toast.nextSubgroup"
        } else {
            if (unitName.isNotEmpty()) "rwpp.selection.toast.previousSubgroupNamed" else "rwpp.selection.toast.previousSubgroup"
        }
        val msg = if (unitName.isNotEmpty()) {
            readI18n(key, unitName, result.subgroupIndex + 1, result.subgroupCount, result.units.size)
        } else {
            readI18n(key, result.subgroupIndex + 1, result.subgroupCount, result.units.size)
        }
        emitSelectionToast(engine, settings, keyBadge, msg)
    }

    private fun collectSelectedCycleEntries(
        ui: com.corrodinggames.rts.gameFramework.gui.InterfaceEngine,
    ): List<UnitCycleController.UnitEntry<OrderableUnit>> =
        ui.selectedUnits.filterIsInstance<OrderableUnit>().mapNotNull { unit ->
            if (unit.dead || unit.removed || unit.transportedBy != null || !ui.canPlayerControlUnit(unit)) {
                null
            } else {
                UnitCycleController.UnitEntry(
                    unit = unit,
                    id = unit.id,
                    isBuilding = unit.isBuilding,
                    groupKey = unit.unitTypeInterface ?: unit::class.java,
                )
            }
        }

    private fun collectControllableCycleEntries(engine: GameEngine): List<UnitCycleController.UnitEntry<OrderableUnit>> {
        val ui = engine.interfaceEngine
        val entries = ArrayList<UnitCycleController.UnitEntry<OrderableUnit>>()
        for (item in GameUnit.unitList) {
            val unit = item as? OrderableUnit ?: continue
            if (unit.dead || unit.removed || unit.transportedBy != null) continue
            if (!ui.canPlayerControlUnit(unit)) continue
            entries.add(
                UnitCycleController.UnitEntry(
                    unit = unit,
                    id = unit.id,
                    isBuilding = unit.isBuilding,
                    groupKey = unit.unitTypeInterface ?: unit::class.java,
                )
            )
        }
        return entries
    }

    internal fun resetSelectionState() {
        sameTypeSelectionTracker.reset()
        unitCycleController.reset()
        reverseMoveWasHeld = false
        nativeSelectionButtonDown.clear()
        pendingNativeNotice = null
        TouchShiftController.reset()
        SelectionHotkeyFeedback.clear()
        ReverseMoveController.resetState()
        WorldSoundscapeEngine.reset()
    }

    fun toggleFollowSelection(
        engine: GameEngine = GameEngine.getInstance(),
        settings: Settings? = null,
        keyBadgeOverride: String? = null,
    ) {
        val wasActive = SelectionCameraFollowController.isActive
        SelectionCameraFollowController.toggleOnGameThread(engine)
        val status = SelectionCameraFollowController.status
        val keyBadge = keyBadgeOverride ?: if (::followSelectionButton.isInitialized) {
            buttonBadgeLabel(followSelectionButton, "CTRL+F")
        } else "CTRL+F"
        val msg = when {
            status.active -> readI18n("rwpp.selection.toast.followLocked", status.capturedUnitIds.size)
            wasActive -> readI18n("rwpp.selection.toast.followUnlocked")
            else -> readI18n("rwpp.selection.toast.followNeedSelection")
        }
        emitSelectionToast(engine, settings, keyBadge, msg)
    }

    private fun pollNativeSelectionHotkeys(engine: GameEngine) {
        val input = engine.inputController ?: return
        val prevCount = engine.interfaceEngine.selectedUnits.size
        var triggered: PendingNativeSelectionNotice? = null

        fun watch(button: InputControllerButton?, kind: NativeSelectionKind, fallbackBadge: String, groupNumber: Int = 0) {
            if (button == null) return
            val down = button.isDown
            val wasDown = nativeSelectionButtonDown[button] == true
            nativeSelectionButtonDown[button] = down
            if (down && !wasDown && triggered == null) {
                triggered = PendingNativeSelectionNotice(
                    kind = kind,
                    keyBadge = buttonBadgeLabel(button, if (groupNumber > 0) fallbackBadge + groupNumber else fallbackBadge),
                    groupNumber = groupNumber,
                    previousSelectedCount = prevCount,
                )
            }
        }

        // Check modified group chords (Ctrl+1..9, Shift+1..9) before plain 1..9 so group badges stay exact.
        input.createGroupButtons?.forEachIndexed { idx, btn ->
            watch(btn, NativeSelectionKind.CREATE_GROUP, "CTRL+", groupNumber = idx + 1)
        }
        input.addGroupToSelectionButtons?.forEachIndexed { idx, btn ->
            watch(btn, NativeSelectionKind.ADD_GROUP, "SHIFT+", groupNumber = idx + 1)
        }
        input.selectGroupButtons?.forEachIndexed { idx, btn ->
            watch(btn, NativeSelectionKind.SELECT_GROUP, "", groupNumber = idx + 1)
        }
        watch(input.selectWholeArmyButton, NativeSelectionKind.WHOLE_ARMY, "CTRL+A")
        watch(input.selectCommandCenterButton, NativeSelectionKind.COMMAND_CENTER, "CTRL+C")
        watch(input.cycleBuildersButton, NativeSelectionKind.CYCLE_BUILDERS, "CTRL+B")
        watch(input.cycleExtractorsButton, NativeSelectionKind.CYCLE_EXTRACTORS, "CTRL+E")
        watch(input.cycleUpgradableFabricatorsButton, NativeSelectionKind.CYCLE_FABRICATORS, "CTRL+F")
        watch(input.cycleLandFactoriesButton, NativeSelectionKind.CYCLE_LAND_FACTORIES, "CTRL+L")
        watch(input.cycleAirFactoriesButton, NativeSelectionKind.CYCLE_AIR_FACTORIES, "CTRL+K")
        watch(input.deselectUnitsButton, NativeSelectionKind.DESELECT, "SPACE")

        if (triggered != null) {
            pendingNativeNotice = triggered
        }
    }

    private fun syncNativeSelectionButtonStates(input: InputController?) {
        if (input == null) return
        fun sync(button: InputControllerButton?) {
            if (button != null) nativeSelectionButtonDown[button] = button.isDown
        }
        input.createGroupButtons?.forEach(::sync)
        input.addGroupToSelectionButtons?.forEach(::sync)
        input.selectGroupButtons?.forEach(::sync)
        sync(input.selectWholeArmyButton)
        sync(input.selectCommandCenterButton)
        sync(input.cycleBuildersButton)
        sync(input.cycleExtractorsButton)
        sync(input.cycleUpgradableFabricatorsButton)
        sync(input.cycleLandFactoriesButton)
        sync(input.cycleAirFactoriesButton)
        sync(input.deselectUnitsButton)
    }

    private fun flushPendingNativeSelectionNotice(engine: GameEngine, settings: Settings) {
        val pending = pendingNativeNotice ?: return
        pendingNativeNotice = null
        val selected = engine.interfaceEngine.selectedUnits.filterIsInstance<GameUnit>()
        val count = selected.size
        val firstName = selected.firstOrNull()?.let(::unitDisplayName).orEmpty()
        val msg = when (pending.kind) {
            NativeSelectionKind.DESELECT -> {
                if (pending.previousSelectedCount <= 0) return
                readI18n("rwpp.selection.toast.deselect")
            }
            NativeSelectionKind.WHOLE_ARMY -> readI18n("rwpp.selection.toast.wholeArmy", count)
            NativeSelectionKind.COMMAND_CENTER -> readI18n("rwpp.selection.toast.commandCenter", count)
            NativeSelectionKind.CYCLE_BUILDERS -> formatCycleCategoryToast("rwpp.hotkeys.action.cycleBuilders", firstName, count)
            NativeSelectionKind.CYCLE_EXTRACTORS -> formatCycleCategoryToast("rwpp.hotkeys.action.cycleExtractors", firstName, count)
            NativeSelectionKind.CYCLE_FABRICATORS -> formatCycleCategoryToast("rwpp.hotkeys.action.cycleUpgradableFabricators", firstName, count)
            NativeSelectionKind.CYCLE_LAND_FACTORIES -> formatCycleCategoryToast("rwpp.hotkeys.action.cycleLandFactories", firstName, count)
            NativeSelectionKind.CYCLE_AIR_FACTORIES -> formatCycleCategoryToast("rwpp.hotkeys.action.cycleAirFactories", firstName, count)
            NativeSelectionKind.SELECT_GROUP -> readI18n("rwpp.selection.toast.selectGroup", pending.groupNumber, count)
            NativeSelectionKind.CREATE_GROUP -> readI18n("rwpp.selection.toast.createGroup", pending.groupNumber, count)
            NativeSelectionKind.ADD_GROUP -> readI18n("rwpp.selection.toast.addGroup", pending.groupNumber, count)
        }
        emitSelectionToast(engine, settings, pending.keyBadge, msg)
    }

    private fun formatCycleCategoryToast(actionKey: String, unitName: String, count: Int): String {
        val action = readI18n(actionKey)
        return when {
            count <= 0 -> readI18n("rwpp.selection.toast.categoryEmpty", action)
            unitName.isNotEmpty() -> readI18n("rwpp.selection.toast.categoryNamed", action, unitName)
            else -> action
        }
    }

    private fun emitSelectionToast(
        engine: GameEngine,
        settings: Settings?,
        keyBadge: String,
        message: String,
        mirrorToNative: Boolean = true,
    ) {
        if (settings?.hideOriginalHud == true && settings.showHotkeyHints) {
            SelectionHotkeyFeedback.publish(keyBadge, message)
        }
        if (mirrorToNative && settings != null && !settings.hideOriginalHud) {
            runCatching { engine.interfaceEngine.showScreenMessage(message, 75) }
        }
    }

    private fun buttonBadgeLabel(button: InputControllerButton, fallback: String): String {
        val raw = runCatching { button.bindingLabel }.getOrNull()
            ?.takeIf { it.isNotBlank() && !it.substringAfterLast('+').equals("UNKNOWN", ignoreCase = true) }
            ?: return fallback
        return when (raw.uppercase()) {
            "PERIOD" -> "."
            "COMMA" -> ","
            else -> raw.uppercase()
        }
    }

    private fun unitDisplayName(unit: GameUnit): String =
        runCatching { unit.unitTypeInterface?.displayName }.getOrNull()?.trim().orEmpty()

    fun validNativeHotkeyBindings(value: String): Boolean =
        validHotkeyBindings(value, nativeKeyNames)

    fun bindingSlots(labels: List<String>): List<String> =
        hotkeyBindingSlots(labels, ::validNativeHotkeyBindings)

    fun editableBindingSlots(labels: List<String>): List<String> =
        hotkeyEditableSlots(labels, ::validNativeHotkeyBindings)

    fun canonicalNativeHotkeyChord(binding: String): String {
        val chord = canonicalHotkeyChord(binding)
        if (chord.isBlank()) return ""
        val parts = chord.split('+')
        var modifierMask = 0
        for (index in 0 until parts.lastIndex) {
            when (parts[index]) {
                "CTRL" -> modifierMask = modifierMask or 1
                "SHIFT" -> modifierMask = modifierMask or 2
                "ALT" -> modifierMask = modifierMask or 4
            }
        }
        val keyCode = nativeKeyCodeByName[parts.last()]
        return when {
            keyCode == 0 -> ""
            keyCode != null -> "$modifierMask:$keyCode"
            else -> chord
        }
    }

    fun effectiveBindingSlots(
        buttons: List<InputControllerButton>,
        settings: Settings,
    ): Map<String, List<String>> =
        buttons.associate { button ->
            val raw = settings.hotkeyBindings[button.settingsKey]
                ?.takeIf(::validNativeHotkeyBindings)
                ?.split(',')
                ?: button.inputBindings.indices.map { button.getBindingLabelAt(it) }
            button.settingsKey to editableBindingSlots(raw)
        }

    fun detectConflicts(actionSlots: Map<String, List<String>>): HotkeyConflictReport =
        detectHotkeyConflicts(actionSlots, ::canonicalNativeHotkeyChord)

    internal fun detectConflicts(input: InputController, settings: Settings): HotkeyConflictReport {
        apply(input, settings)
        return detectConflicts(effectiveBindingSlots(buttons(input), settings))
    }

    private fun migrateLegacyHotkeyDefaults(settings: Settings) {
        if (settings.hotkeyBindingsMigrationVersion >= 1) return
        val legacySameType = settings.hotkeyBindings["rwpp_same_type"]
        if (legacySameType != null && normalizedHotkeyBindings(legacySameType) == "CTRL+T") {
            settings.hotkeyBindings += ("rwpp_same_type" to "T")
        }
        settings.hotkeyBindingsMigrationVersion = 1
    }

    private fun activeKeyBindings(button: InputControllerButton): List<InputControllerKeyInput> =
        button.inputBindings.filterIsInstance<InputControllerKeyInput>()
            .filter { it.deviceId == -1 && !it.isKeyboard }

    /**
     * Suppresses only the two built-in RWPP default collisions with untouched vanilla defaults
     * (`send_chat` secondary `T` vs `rwpp_same_type`, and `cycle_upgradable_fabricators` `CTRL+F`
     * vs `rwpp_follow_selection`). Any user-introduced collision is left visible so the hotkeys
     * UI highlights both bindings in red and blocks saving until resolved.
     */
    private fun reconcileBuiltInDefaultCollisions(input: InputController, settings: Settings) {
        reconcileBuiltInDefaultCollision(
            native = input.sendChatButton,
            settings = settings,
            customButton = sameTypeButton,
            builtInChord = "T",
        )
        reconcileBuiltInDefaultCollision(
            native = input.cycleUpgradableFabricatorsButton,
            settings = settings,
            customButton = followSelectionButton,
            builtInChord = "CTRL+F",
        )
    }

    private fun reconcileBuiltInDefaultCollision(
        native: InputControllerButton,
        settings: Settings,
        customButton: InputControllerButton,
        builtInChord: String,
    ) {
        val key = native.settingsKey
        // A binding explicitly saved in RWPP settings is a user choice; leave it alone.
        if (settings.hotkeyBindings.containsKey(key)) {
            suppressedNativeDefaults.remove(key)
            return
        }
        val builtInInput = InputControllerButton().addKeyBinding(builtInChord).getBinding(0) ?: return
        val customUsesBuiltIn = activeKeyBindings(customButton).any { it.matches(builtInInput) }
        val baseline = suppressedNativeDefaults[key] ?: native.inputBindings.filterIsInstance<InputControllerInputType>()
        if (customUsesBuiltIn) {
            val remaining = baseline.filterNot { candidate ->
                candidate is InputControllerKeyInput &&
                    candidate.deviceId == -1 &&
                    !candidate.isKeyboard &&
                    candidate.matches(builtInInput)
            }
            if (remaining.size != baseline.size) {
                if (!suppressedNativeDefaults.containsKey(key)) {
                    suppressedNativeDefaults[key] = baseline.toList()
                }
                native.inputBindings.clear()
                native.inputBindings.addAll(remaining)
            }
        } else if (suppressedNativeDefaults.remove(key) != null) {
            native.inputBindings.clear()
            native.inputBindings.addAll(baseline)
        }
    }

    private fun placeBeforeControlGroupBlock(input: InputController, buttons: List<InputControllerButton>) {
        val nativeButtons = input.allButtons
        buttons.forEach { nativeButtons.remove(it) }
        val groupHeaderIndex = nativeButtons.indexOf(input.unitGroupsHeader)
            .takeIf { it >= 0 } ?: nativeButtons.size
        buttons.forEachIndexed { offset, button -> nativeButtons.add(groupHeaderIndex + offset, button) }
    }
}
