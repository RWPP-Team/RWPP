/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui
import io.github.rwpp.api.ui.hud.HudViewport
import io.github.rwpp.api.ui.hud.registerHudFrame
import io.github.rwpp.api.game.mode.features
import io.github.rwpp.api.game.mode.gameModes

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.AppContext
import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.event.GlobalEventChannel
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.appKoin
import io.github.rwpp.config.HudComponentData
import io.github.rwpp.config.HudComponentDataList
import io.github.rwpp.config.Settings
import io.github.rwpp.api.ui.event.OnDispose
import io.github.rwpp.api.ui.event.KeyboardEvent
import io.github.rwpp.game.hotkeys.NativeGameHotkeys
import io.github.rwpp.game.hotkeys.ReverseMoveController
import io.github.rwpp.game.hotkeys.SelectionCameraFollowController
import io.github.rwpp.game.hud.AdvancedRally
import io.github.rwpp.game.hud.AeroDamageSignals
import io.github.rwpp.game.hud.EndGameSummarySnapshot
import io.github.rwpp.game.hud.NativeTouchHudLayout
import io.github.rwpp.game.hud.SurvivalWaveHud
import io.github.rwpp.game.hud.SurvivalWavePresentation
import io.github.rwpp.game.hud.SurvivalWaveSampler
import io.github.rwpp.game.hud.TOUCH_PROMPT_CANCEL_HUD_ID
import io.github.rwpp.game.hud.TOUCH_PROMPT_CONFIRM_HUD_ID
import io.github.rwpp.game.hud.TOUCH_PROMPT_REPEAT_HUD_ID
import io.github.rwpp.game.hud.TOUCH_ZOOM_BUTTON_HUD_ID
import io.github.rwpp.game.hud.normalizeHudComponents
import io.github.rwpp.game.hud.sampleEndGameSummary
import io.github.rwpp.game.hud.shouldShowEndGameSummary
import com.corrodinggames.rts.gameFramework.gui.PromptResult
import io.github.rwpp.game.room.nativePauseMenuOptions
import io.github.rwpp.hud.*
import io.github.rwpp.logic.hud.GameUiPauseState
import io.github.rwpp.logic.GameVisualSettings
import io.github.rwpp.logic.hud.NativeHudVisibility
import io.github.rwpp.logic.hud.defaultHudComponents
import io.github.rwpp.logic.hud.REPLAY_CONTROLS_HUD_ID
import io.github.rwpp.api.ui.navigation.LocalScreenNavigator
import io.github.rwpp.api.ui.navigation.PauseMenuActions
import io.github.rwpp.api.ui.navigation.Screen
import io.github.rwpp.sound.Sounds
import io.github.rwpp.api.ui.aero.*
import io.github.rwpp.widget.v2.*
import io.github.rwpp.api.ui.aero.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import org.koin.core.annotation.Single
import com.corrodinggames.rts.game.units.Unit as GameUnit

private const val SANDBOX_HUD_ID = "sandbox_editor"
private const val SURVIVAL_HUD_ID = "survival_wave"

@Single
class GameScreen : Screen {
    val dataListInstance by appKoin.inject<HudComponentDataList>()
    val dataList by lazy {
        dataListInstance
            .hudComponentDataList
            .toMutableStateList()
            .also {
                normalizeHudComponents(it)
                if (appKoin.get<AppContext>().isAndroid()) {
                    if (!dataListInstance.touchControlsInitialized) {
                        val existingIds = it.mapTo(mutableSetOf()) { data -> data.id }
                        for (quick in defaultTouchQuickButtonComponents()) {
                            if (quick.id !in existingIds) {
                                it.add(quick)
                                existingIds.add(quick.id)
                            }
                        }
                        dataListInstance.touchControlsInitialized = true
                    }
                    if (!dataListInstance.touchNativeControlsInitialized) {
                        val existingIds = it.mapTo(mutableSetOf()) { data -> data.id }
                        for (nativeControl in defaultTouchNativeControlComponents()) {
                            if (nativeControl.id !in existingIds) {
                                it.add(nativeControl)
                                existingIds.add(nativeControl.id)
                            }
                        }
                        dataListInstance.touchNativeControlsInitialized = true
                    }
                }
                dataListInstance.hudComponentDataList = it
            }
    }
    var selectedUnits by mutableStateOf<List<GameUnit>>(emptyList(), referentialEqualityPolicy())
    private var selectionEngine: com.corrodinggames.rts.gameFramework.gui.InterfaceEngine? = null
    private var selectionRevision = 0
    var isEditMode by mutableStateOf(false)
    var showPauseMenu by mutableStateOf(false)
    private var boundOriginToken by mutableLongStateOf(0L)

    internal fun bindSession(token: Long) {
        boundOriginToken = token
    }
    internal var sandboxEditorDialogOpen by mutableStateOf(false)
    internal var endGameSummaryOpen by mutableStateOf(false)
    private var survivalWave by mutableStateOf<SurvivalWaveHud?>(null)
    private var saveDialog by mutableStateOf<Boolean?>(null)
    private var hudSettingsRevision by mutableIntStateOf(0)
    private val replayControls = ReplayControlsPresentation()
    private val hideOriginalHud: Boolean
        get() {
            hudSettingsRevision
            return appKoin.get<Settings>().hideOriginalHud
        }

    val availableTemplates: MutableMap<String, HudComponentTemplate> = mutableStateMapOf(
        "quick_selection" to HudComponentTemplate(
            readI18n("rwpp.hud.quickSelect.title"),
            300f,
            68f
        ) { AeroQuickSelectionPanel() },
        "unit_groups" to HudComponentTemplate(readI18n("rwpp.hud.groups.title"), 360f, 56f) { AeroGroupsPanel() },
        "observer_statistics" to HudComponentTemplate(
            readI18n("rwpp.observer.statistics"), 268f, 480f, compactHeight = true,
            mode = HudComponentMode.OBSERVER,
        ) { AeroObserverStatistics(visible = !showPauseMenu && (hideOriginalHud || isEditMode)) },
        REPLAY_CONTROLS_HUD_ID to HudComponentTemplate(
            readI18n("rwpp.replay.controls"), 236f, 340f, compactHeight = true,
            mode = HudComponentMode.OBSERVER,
        ) { AeroReplayControls(replayControls, visible = !showPauseMenu || isEditMode) },
        "telemetry" to HudComponentTemplate(
            readI18n("rwpp.hud.template.telemetry"),
            // Mod resource rows share this readout. The height cap must leave room for them,
            // otherwise the compact template clips every row below the credit line.
            420f,
            260f,
            compactHeight = true,
            compactWidth = true
        ) { AeroGameTelemetry() },
        "chat" to HudComponentTemplate(
            readI18n("rwpp.hud.template.chat"),
            330f,
            120f,
            compactHeight = true,
            compactWidth = true
        ) { AeroGameMessages(false) },
        "events" to HudComponentTemplate(
            readI18n("rwpp.hud.template.events"),
            330f,
            120f,
            compactHeight = true,
            compactWidth = true
        ) { AeroGameMessages(true) },
        "hud_console_vertical" to HudComponentTemplate(
            readI18n("rwpp.hud.template.commandConsole"),
            240f,
            720f,
            fillHeight = true
        ) {
            AeroCommandConsole()
        },
        SANDBOX_HUD_ID to HudComponentTemplate(
            readI18n("rwpp.hud.component.sandboxEditor"),
            340f,
            160f,
            compactHeight = true,
            mode = HudComponentMode.SANDBOX,
        ) { SandboxEditorHud() },
        SURVIVAL_HUD_ID to HudComponentTemplate(
            readI18n("rwpp.survival.hud"), 290f, 180f,
            compactHeight = true, mode = HudComponentMode.SURVIVAL,
        ) { AeroSurvivalHud(survivalWave, isEditMode) },
    ).apply {
        if (appKoin.get<AppContext>().isAndroid()) {
            for (button in TouchQuickButton.entries) {
                put(
                    button.hudId,
                    HudComponentTemplate(
                        readI18n(button.displayNameKey),
                        60f,
                        76f,
                        compactHeight = true,
                        compactWidth = true,
                    ) { AeroTouchQuickButton(button) }
                )
            }
            put(
                TOUCH_ZOOM_BUTTON_HUD_ID,
                HudComponentTemplate(
                    readI18n("rwpp.hud.component.touchZoom"),
                    48f,
                    54f,
                    compactHeight = true,
                    compactWidth = true,
                ) { AeroTouchZoomControlAnchor(isEditMode) }
            )
            put(
                TOUCH_PROMPT_CONFIRM_HUD_ID,
                HudComponentTemplate(
                    readI18n("rwpp.hud.component.touchPromptConfirm"),
                    60f,
                    60f,
                    compactHeight = true,
                    compactWidth = true,
                ) { AeroTouchPromptControlAnchor(PromptResult.yes, isEditMode) }
            )
            put(
                TOUCH_PROMPT_CANCEL_HUD_ID,
                HudComponentTemplate(
                    readI18n("rwpp.hud.component.touchPromptCancel"),
                    60f,
                    60f,
                    compactHeight = true,
                    compactWidth = true,
                ) { AeroTouchPromptControlAnchor(PromptResult.no, isEditMode) }
            )
            put(
                TOUCH_PROMPT_REPEAT_HUD_ID,
                HudComponentTemplate(
                    readI18n("rwpp.hud.component.touchPromptRepeat"),
                    60f,
                    60f,
                    compactHeight = true,
                    compactWidth = true,
                ) { AeroTouchPromptControlAnchor(PromptResult.more, isEditMode) }
            )
        }
    }

    fun setOriginalHudHidden(hidden: Boolean, persist: Boolean = true) {
        appKoin.get<Settings>().hideOriginalHud = hidden
        hudSettingsRevision++
        NativeHudVisibility.update()
        if (hidden) {
            val existingIds = dataList.map { it.id }.toSet()
            dataList.addAll(defaultHudComponents().filterNot { it.id in existingIds })
        }
        if (persist) appKoin.get<io.github.rwpp.api.config.ConfigIO>().saveAllConfig()
    }

    internal fun openTouchPauseMenu(): Boolean {
        GameEngine.getInstance()?.interfaceEngine?.pauseMenuOpen = false
        if (!isEditMode && saveDialog == null) showPauseMenu = true
        return true
    }

    private fun isSelectionUnchanged(current: List<GameUnit>, engineList: List<GameUnit>): Boolean {
        if (current.size != engineList.size) return false
        for (i in current.indices) {
            if (current[i] !== engineList[i]) return false
        }
        return true
    }

    @Composable
    override fun Content() {
        val android = appKoin.get<AppContext>().isAndroid()
        HudViewport { GameContent(android) }
    }

    @Composable
    private fun GameContent(android: Boolean) {
        val game = koinInject<Game>()
        val uiScope = rememberCoroutineScope()
        val navigator = LocalScreenNavigator.current
        var interfaceHidden by remember { mutableStateOf(false) }
        val hotkeySettings = remember { appKoin.get<Settings>() }
        SideEffect { NativeHudVisibility.hidden = hideOriginalHud }
        var showPerformance by remember { mutableStateOf(hotkeySettings.showPerformanceUsage) }
        var blueprintLibraryOpen by remember { mutableStateOf(false) }
        var endGameSummary by remember { mutableStateOf<EndGameSummarySnapshot?>(null) }
        var endGameMapRef by remember { mutableStateOf<Any?>(null) }
        var matchEndedCanReopen by remember { mutableStateOf(false) }
        val endGameUiState = remember { EndGameSummaryUiState() }
        val endGameOverlayVisible = endGameSummary != null && !showPauseMenu && !isEditMode &&
            saveDialog == null && !interfaceHidden && !UI.showPlayerList &&
            UI.briefing == null && !sandboxEditorDialogOpen && !isShowSendMessageDialog
        val hotkeysBlocked =
            rememberUpdatedState(
                showPauseMenu || isEditMode || saveDialog != null || UI.showPlayerList || blueprintLibraryOpen ||
                        UI.briefing != null || sandboxEditorDialogOpen || endGameOverlayVisible
            )
        DisposableEffect(endGameOverlayVisible) {
            endGameSummaryOpen = endGameOverlayVisible
            onDispose { endGameSummaryOpen = false }
        }
        // A destroyed gameplay screen must not leave the engine paused; the flag also decides
        // whether the native mouse may be released while a Compose screen owns the window.
        DisposableEffect(showPauseMenu, isEditMode, saveDialog, blueprintLibraryOpen, sandboxEditorDialogOpen) {
            GameUiPauseState.blocked = showPauseMenu || isEditMode || saveDialog != null ||
                    blueprintLibraryOpen || sandboxEditorDialogOpen
            onDispose { GameUiPauseState.blocked = false }
        }
        DisposableEffect(hotkeySettings) {
            // Poll native input on the dispatcher owner without allocating a coroutine from the
            // display-frame callback. The settings/state snapshots remain live across recomposes.
            val updateHotkeys = Runnable {
                NativeGameHotkeys.update(hotkeySettings, hotkeysBlocked.value || isShowSendMessageDialog)
            }
            GameMainDispatcher.addUpdateTask(updateHotkeys)
            onDispose {
                GameMainDispatcher.removeUpdateTask(updateHotkeys)
                GameScope.launch {
                    io.github.rwpp.game.hotkeys.NativeTacticalActions.reset()
                    io.github.rwpp.game.hotkeys.NativeGameHotkeys.resetSelectionState()
                }
            }
        }
        var hudMode by remember { mutableStateOf(HudComponentMode.ALWAYS) }
        var sandboxHudSeeded by remember { mutableStateOf(false) }
        val survivalSampler = remember { SurvivalWaveSampler() }
        var spawnMarkers by remember { mutableStateOf(emptyList<SurvivalScreenMarker>()) }
        var waveAtSpawn by remember { mutableStateOf(false) }
        var spawnTextScale by remember { mutableFloatStateOf(1f) }
        var placementAction by remember { mutableStateOf<SpecialAction?>(null, referentialEqualityPolicy()) }
        var placementSource by remember { mutableStateOf<GameUnit?>(null, referentialEqualityPolicy()) }
        var placementTooltip by remember { mutableStateOf<CommandTooltip?>(null) }
        var placementShortages by remember { mutableStateOf(CommandCostShortages.None) }
        var placementNotice by remember { mutableStateOf<HudActionStatusNotice?>(null) }
        var reverseMoveActive by remember { mutableStateOf(false) }
        var reverseMoveConfirmLeft by remember { mutableStateOf(true) }
        var reverseMoveHotkey by remember { mutableStateOf("F") }
        OnGameUpdate {
            showPerformance = hotkeySettings.showPerformanceUsage
            val engine = GameEngine.getInstance()
            val nextReverseActive = ReverseMoveController.isActive(engine)
            if (reverseMoveActive != nextReverseActive) reverseMoveActive = nextReverseActive
            if (nextReverseActive && !android) {
                val nextConfirmLeft = ReverseMoveController.desktopConfirmButton(engine) != 2
                if (reverseMoveConfirmLeft != nextConfirmLeft) reverseMoveConfirmLeft = nextConfirmLeft
                val nextKey = NativeGameHotkeys.reverseMoveBindingLabel()
                if (reverseMoveHotkey != nextKey) reverseMoveHotkey = nextKey
            }
            AdvancedRally.refresh(engine)
            interfaceHidden = engine.cameraScrollActive
            NativeHudVisibility.update()
            val endVisible = shouldShowEndGameSummary(
                engine.victoryScreenShown,
                engine.defeatScreenShown,
                engine.skipEndGamePopup,
            )
            val endedAndDismissed = (engine.victoryScreenShown || engine.defeatScreenShown) && engine.skipEndGamePopup
            if (matchEndedCanReopen != endedAndDismissed) matchEndedCanReopen = endedAndDismissed
            if (endVisible) {
                if (endGameSummary == null || endGameMapRef !== engine.map) {
                    endGameSummary = sampleEndGameSummary(engine)
                    endGameMapRef = engine.map
                    endGameUiState.reset()
                }
            } else {
                if (endGameSummary != null) endGameSummary = null
                if (endGameMapRef !== engine.map) endGameMapRef = engine.map
            }
            if (android && hideOriginalHud && engine.interfaceEngine.pauseMenuOpen) {
                engine.interfaceEngine.pauseMenuOpen = false
                openTouchPauseMenu()
            }
            survivalWave = survivalSampler.sample(engine)
            if (survivalWave != null && !dataListInstance.survivalHudInitialized) {
                if (dataList.none { it.id == SURVIVAL_HUD_ID }) {
                    dataList.add(HudComponentData(SURVIVAL_HUD_ID, 0f, 0f, relativeX = 0.46f, relativeY = 0.02f))
                }
                dataListInstance.survivalHudInitialized = true
            }
            waveAtSpawn = hotkeySettings.showSurvivalWaveAtSpawn
            spawnMarkers = if (hotkeySettings.showSurvivalSpawnPoints && survivalWave?.units?.isNotEmpty() == true) {
                spawnTextScale = GameVisualSettings.mapTextScale(engine.zoomScale)
                val width = engine.screenWidth
                val height = engine.screenHeight
                survivalSampler.spawnMarkers(engine).mapNotNull { marker ->
                    val x = (marker.position.x - engine.cameraRenderX) * engine.zoomScale / width
                    val y = (marker.position.y - engine.cameraRenderY) * engine.zoomScale / height
                    if (x in 0f..1f && y in 0f..1f) SurvivalScreenMarker(Offset(x, y), marker.status) else null
                }
            } else emptyList()
            @Suppress("UNCHECKED_CAST")
            val selectionUi = engine.interfaceEngine
            val engineUnits = selectionUi.selectedUnits as List<GameUnit>
            if (selectionEngine !== selectionUi || selectionRevision != selectionUi.selectionChangeCounter ||
                selectedUnits.size != engineUnits.size
            ) {
                selectionEngine = selectionUi
                selectionRevision = selectionUi.selectionChangeCounter
                if (!isSelectionUnchanged(selectedUnits, engineUnits)) {
                    selectedUnits = engineUnits.toList()
                    CommandHover.clear()
                }
            }
            if (android) {
                val ui = engine.interfaceEngine
                val action = ui.activeSpecialAction?.takeIf {
                    hideOriginalHud && it.actionType == ActionType.placeBuilding
                }
                val source = action?.let { ui.specialActionSourceUnit ?: selectedUnits.firstOrNull() }
                val shortages = action?.let { hudActionCostShortages(it, source) } ?: CommandCostShortages.None
                val notice = action?.let {
                    hudActionStatusNotice(
                        it,
                        source,
                        selectedUnits,
                        usable = io.github.rwpp.game.hud.hudActionAffordableForSelection(it, selectedUnits),
                    )
                }
                if (action !== placementAction || source !== placementSource ||
                    shortages != placementShortages || notice != placementNotice
                ) {
                    placementTooltip = action?.let {
                        val info = hudActionInfo(it, source, shortages, statusNotice = notice)
                        CommandTooltip(Rect.Zero, info.title, info.text, inlineIcons = info.inlineIcons)
                    }
                    placementAction = action
                    placementSource = source
                    placementShortages = shortages
                    placementNotice = notice
                    CommandHover.clearPlacementPreview()
                }
            }
            // Only the components that belong to the running session are offered in the editor,
            // so the list cannot mix observer, sandbox and ordinary battle modules.
            val nextMode = when {
                io.github.rwpp.game.sandbox.sandboxUnitDataUiAllowed(engine) -> HudComponentMode.SANDBOX
                engine.replayEngine.isPlayingReplay || io.github.rwpp.game.hud.isAeroLiveObserver(engine) ->
                    HudComponentMode.OBSERVER

                io.github.rwpp.game.sandbox.sandboxNativeEditorActionsAllowed(engine) -> HudComponentMode.SANDBOX
                else -> HudComponentMode.ALWAYS
            }
            if (nextMode != hudMode) hudMode = nextMode
            if (nextMode == HudComponentMode.SANDBOX && !sandboxHudSeeded) {
                sandboxHudSeeded = true
                if (dataList.none { it.id == SANDBOX_HUD_ID }) {
                    dataList.add(HudComponentData(SANDBOX_HUD_ID, 0f, 0f, relativeX = 0.02f, relativeY = 0.62f))
                }
            }
        }
        val inSurvival = survivalWave != null
        val featureSession = appKoin.get<Game>().gameRoom.features
        // Collect ONLY active surface keys at GameScreen root so content refreshes (power balance,
        // notifications, selection) NEVER recompose GameScreen or HudEditor. Normal matches stay empty.
        val extensionSurfaceKeys by io.github.rwpp.api.extension.ExtensionSurfaces.surfaceKeys.collectAsState()
        var openExtensionSurface by remember { mutableStateOf<io.github.rwpp.api.extension.ExtensionSurfaceKey?>(null) }
        LaunchedEffect(extensionSurfaceKeys) {
            val activeKey = openExtensionSurface
            if (activeKey != null && activeKey !in extensionSurfaceKeys) {
                openExtensionSurface = null
            }
        }
        LaunchedEffect(selectedUnits, extensionSurfaceKeys) {
            if (!io.github.rwpp.api.extension.SelectionObserver.hasObservers) return@LaunchedEffect
            val viewer = GameEngine.getInstance()?.playerTeam
            val viewerId = viewer?.teamId ?: -1
            val external = selectedUnits.singleOrNull()?.takeIf {
                !it.dead && viewer != null && it.team !== viewer &&
                    it.team?.teamId?.let { id -> id >= 0 } == true && it.isVisibleToTeam(viewer)
            }
            var ownedCount = 0
            var left = Float.MAX_VALUE
            var top = Float.MAX_VALUE
            var right = -Float.MAX_VALUE
            var bottom = -Float.MAX_VALUE
            for (unit in selectedUnits) {
                if (unit.dead || unit.team?.teamId != viewerId) continue
                ownedCount++
                left = minOf(left, unit.x)
                top = minOf(top, unit.y)
                right = maxOf(right, unit.x)
                bottom = maxOf(bottom, unit.y)
            }
            io.github.rwpp.api.extension.SelectionObserver.report(
                io.github.rwpp.api.extension.LocalSelectionSnapshot(
                    primaryExternalUnit = external,
                    ownedUnitCount = ownedCount,
                    ownedLeft = if (ownedCount > 0) left - 32f else 0f,
                    ownedTop = if (ownedCount > 0) top - 32f else 0f,
                    ownedRight = if (ownedCount > 0) right + 32f else 0f,
                    ownedBottom = if (ownedCount > 0) bottom + 32f else 0f,
                    primaryExternalUnitId = external?.id ?: 0L,
                )
            )
        }
        val surfaceTemplates = remember(extensionSurfaceKeys) {
            extensionSurfaceKeys.associate { surfaceKey ->
                val hudId = extensionSurfaceHudId(surfaceKey)
                val initial = io.github.rwpp.api.extension.ExtensionSurfaces.surfaces.value[surfaceKey]
                val label = initial?.let { resolveSurfaceText(it.hudLabelKey, it.hudLabel) } ?: surfaceKey.id
                hudId to HudComponentTemplate(label, 250f, 340f, compactHeight = true) {
                    val live = io.github.rwpp.api.extension.ExtensionSurfaces.surfaces.collectAsState().value[surfaceKey]
                    if (live != null) {
                        ExtensionSurfaceHudWidget(
                            key = surfaceKey,
                            surface = live,
                            selectedUnit = selectedUnits.singleOrNull(),
                            editing = isEditMode,
                            visible = !showPauseMenu,
                            onOpenDialog = { openExtensionSurface = surfaceKey },
                        )
                    }
                }
            }
        }
        val surfaceHudSeeded = remember { mutableStateListOf<String>() }
        LaunchedEffect(extensionSurfaceKeys) {
            var offsetIndex = 0
            for (surfaceKey in extensionSurfaceKeys) {
                val hudId = extensionSurfaceHudId(surfaceKey)
                if (hudId !in surfaceHudSeeded) {
                    surfaceHudSeeded.add(hudId)
                    if (dataList.none { it.id == hudId }) {
                        dataList.add(HudComponentData(hudId, 0f, 0f, relativeX = 0.35f, relativeY = 0.08f + offsetIndex * 0.08f))
                    }
                    offsetIndex++
                }
            }
        }
        val hasDiplomacy = extensionSurfaceKeys.isEmpty() &&
            featureSession?.boards?.collectAsState()?.value?.keys?.any { it.isDiplomacyBoard() } == true
        val diplomacyTemplates = remember(featureSession, hasDiplomacy) {
            if (featureSession != null && hasDiplomacy) mapOf(
                DIPLOMACY_ACTIONS_ID to HudComponentTemplate(diplomacyHudLabel(), 260f, 335f, compactHeight = true) {
                    DiplomacyHud(featureSession, selectedUnits.singleOrNull(), isEditMode, !showPauseMenu)
                },
            ) else emptyMap()
        }
        LaunchedEffect(hasDiplomacy) {
            if (hasDiplomacy && !dataListInstance.diplomacyHudInitialized) {
                if (dataList.none { it.id == DIPLOMACY_ACTIONS_ID }) {
                    dataList.add(HudComponentData(DIPLOMACY_ACTIONS_ID, 0f, 0f, relativeX = 0.35f, relativeY = 0.09f))
                }
                dataListInstance.diplomacyHudInitialized = true
            }
        }
        val activeTemplates = remember(hudMode, inSurvival, diplomacyTemplates, surfaceTemplates) {
            availableTemplates.filterValues {
                it.mode == HudComponentMode.ALWAYS || it.mode == hudMode ||
                        (inSurvival && it.mode == HudComponentMode.SURVIVAL)
            } + diplomacyTemplates + surfaceTemplates
        }
        val replaceNativeWaveText = inSurvival && dataList.any { it.id == SURVIVAL_HUD_ID }
        DisposableEffect(replaceNativeWaveText) {
            SurvivalWavePresentation.replacesNativeText = replaceNativeWaveText
            onDispose { SurvivalWavePresentation.replacesNativeText = false }
        }

        LaunchedEffect(Unit) {
            // Release menu wallpaper/map preview bitmaps once entering gameplay.
            io.github.rwpp.api.ui.coil.RwppImageLoader.clearMemoryCache()
        }

        DisposableEffect(Unit) {
            onDispose {
                SelectionCameraFollowController.stop()
                survivalWave = null
                isEditMode = false
                endGameSummaryOpen = false
                val leavingGame = this@GameScreen !in navigator.backStack
                if (leavingGame) showPauseMenu = false
                // Settings opened from the pause menu covers this screen while the match keeps
                // rendering behind it. Only hand the HUD back to native when the match screen
                // actually leaves; otherwise the native factory panel reappears under Settings.
                if (leavingGame) {
                    NativeHudVisibility.hidden = false
                    NativeHudVisibility.aeroSelection = false
                    NativeHudVisibility.aeroBars = false
                    NativeHudVisibility.aeroOrders = false
                    NativeHudVisibility.aeroRallyPoints = false
                    NativeTouchHudLayout.clearAll()
                    io.github.rwpp.graphics.ActionImages.clear()
                    io.github.rwpp.api.extension.WorldGraphicsBridge.trimMemory(aggressive = false)
                }
                AeroDamageSignals.enabled = false
                AeroDamageSignals.clear()
                CommandPointer.inPanel = false
            }
        }

        LaunchedEffect(showPauseMenu) {
            if (showPauseMenu) HudQueuePopupTouch.dismiss()
        }

        GlobalEventChannel.filter(KeyboardEvent::class).OnDispose {
            subscribeAlways { e ->
                uiScope.launch {
                    if (e.keyEvent.key == Key.F8 && e.keyEvent.type == KeyEventType.KeyDown) {
                        if (!showPauseMenu && !isEditMode && !interfaceHidden && !isShowSendMessageDialog &&
                            !UI.showPlayerList && UI.briefing == null && !sandboxEditorDialogOpen
                        ) {
                            val currentSurfaces = io.github.rwpp.api.extension.ExtensionSurfaces.surfaces.value
                            val targetKey = currentSurfaces.entries.firstOrNull { it.value.dialog != null }?.key
                            if (targetKey != null) {
                                openExtensionSurface = if (openExtensionSurface == targetKey) null else targetKey
                            }
                        }
                        return@launch
                    }
                    if (e.keyEvent.key == Key.Escape && e.keyEvent.type == KeyEventType.KeyDown) {
                        if (openExtensionSurface != null) {
                            openExtensionSurface = null
                            return@launch
                        }
                        if (UI.showPlayerList || UI.briefing != null || sandboxEditorDialogOpen) return@launch
                        val rallyEditor = AdvancedRally.draft?.editor
                        if (rallyEditor != null && !showPauseMenu && !isEditMode && !interfaceHidden) {
                            GameScope.launch {
                                GameEngine.getInstance()?.let { AdvancedRally.edit(it, rallyEditor, AdvancedRally.Edit.CANCEL) }
                            }
                            return@launch
                        }
                        if (reverseMoveActive && !showPauseMenu && !isEditMode && !interfaceHidden) {
                            GameScope.launch {
                                GameEngine.getInstance()?.let { ReverseMoveController.cancelTargeting(it) }
                            }
                            return@launch
                        }
                        if (interfaceHidden) {
                            GameScope.launch {
                                GameEngine.getInstance().cameraScrollActive = false
                            }
                        } else if (isEditMode) {
                            // The HUD editor owns its save/discard decision.
                            return@launch
                        } else if (saveDialog != null) saveDialog = null
                        else showPauseMenu = !showPauseMenu
                    }
                }
            }
        }

        val components = dataList.map { data ->
            key(data.instanceId) { remember { HudComponentState(data) } }
        }
        if (!interfaceHidden) {
            TerritoryHighlightOverlay(visible = !showPauseMenu && !isEditMode)
            AeroWorldEffects()
            if (!showPauseMenu && !isEditMode) {
                AeroSurvivalSpawns(spawnMarkers, survivalWave.takeIf { waveAtSpawn }, spawnTextScale)
            }
            HudEditor(
                components,
                isEditMode,
                { isEditMode = it },
                { dataList.add(it) },
                { dataList.remove(it.data) },
                activeTemplates,
                onSaveConfig = { appKoin.get<io.github.rwpp.api.config.ConfigIO>().saveAllConfig() },
                onImportLayout = { imported ->
                    dataList.clear()
                    dataList.addAll(imported)
                },
                layoutComponentIds = availableTemplates.keys + DIPLOMACY_ACTIONS_ID + surfaceTemplates.keys,
            )

            if (!showPauseMenu && !isEditMode && saveDialog == null) {
                CommandTooltipLayer(
                    topCentered = android,
                    placementTooltip = placementTooltip.takeIf { hideOriginalHud },
                )
            }

        }

        if (hideOriginalHud && !showPauseMenu && !isEditMode && !interfaceHidden) Box(Modifier.fillMaxSize()) {
            AeroIconButton(
                rememberVectorPainter(Icons.Default.Menu), { showPauseMenu = true },
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                contentDescription = readI18n("rwpp.common.menu"), size = 32.dp, iconSize = 18.dp,
                animated = appKoin.get<Settings>().hudAnimations
            )
        }

        AeroReplayControlRuntime(replayControls)

        if (!showPauseMenu && !isEditMode && !interfaceHidden) {
            if (featureSession != null) RoomFeatureOverlay(featureSession)
        }
        ExtensionSurfaceModalDialog(
            key = openExtensionSurface,
            onDismiss = { openExtensionSurface = null },
        )

        DeveloperPerformanceOverlay(showPerformance && !showPauseMenu && !interfaceHidden)
        BuildingPlanningFrame(visible = !showPauseMenu && !isEditMode && !interfaceHidden)
        if (reverseMoveActive && !showPauseMenu && !isEditMode && !interfaceHidden && !isShowSendMessageDialog) {
            ReverseMoveTargetingBanner(
                android = android,
                confirmLeft = reverseMoveConfirmLeft,
                hotkey = reverseMoveHotkey,
                onCancel = {
                    GameScope.launch {
                        GameEngine.getInstance()?.let { ReverseMoveController.cancelTargeting(it) }
                    }
                },
            )
        }
        if (!showPauseMenu && !isEditMode && !interfaceHidden && !isShowSendMessageDialog) AdvancedRallyControls()
        BlueprintPlacementToolbar(
            visible = !showPauseMenu && !isEditMode && !interfaceHidden,
            libraryOpen = blueprintLibraryOpen,
            onLibraryOpenChanged = { blueprintLibraryOpen = it },
        )

        // showImportantScreenMessage and friends are painted by the Aero HUD while the native one is hidden.
        AeroScreenMessage(visible = hideOriginalHud && !showPauseMenu && !isEditMode && !interfaceHidden)
        if (android) SmartSelectionExtraBuilderTypePickerHost(hotkeySettings)

        val boundSessionToken = boundOriginToken
        val exitMatch: () -> Unit = {
            showPauseMenu = false
            endGameSummary = null
            val exitToken = boundSessionToken.takeIf { it > 0L }
                ?: boundOriginToken.takeIf { it > 0L }
                ?: game.gameRoom.sessionToken
            if (exitToken > 0L) {
                game.gameRoom.disconnectIfSession(exitToken)
            } else {
                game.gameRoom.disconnect()
            }
        }
        AeroEndGameSummaryOverlay(
            visible = endGameOverlayVisible,
            snapshot = endGameSummary,
            uiState = endGameUiState,
            onKeepPlaying = {
                endGameSummary = null
                GameScope.launch {
                    GameEngine.getInstance()?.skipEndGamePopup = true
                }
            },
            onFinishGame = exitMatch,
            onNextMission = {
                endGameSummary = null
                GameScope.launch {
                    GameEngine.getInstance()?.let { eng ->
                        eng.skipEndGamePopup = true
                        eng.loadingScreenVisible = true
                    }
                }
            },
            onReturnToBattleroom = {
                endGameSummary = null
                GameScope.launch {
                    val eng = GameEngine.getInstance()
                    if (nativePauseMenuOptions(eng).returnRoom) {
                        eng.skipEndGamePopup = true
                        eng.networkEngine.scheduleReturnToBattleroomSoon()
                    }
                }
            },
            onOpenPauseMenu = {
                showPauseMenu = true
            },
        )
        AnimatedVisibility(
            visible = showPauseMenu,
            enter = fadeIn(animationSpec = tween(200)),
            exit = fadeOut(animationSpec = tween(150)),
        ) {
            PauseMenuOverlay(
                canReopenEndGameSummary = matchEndedCanReopen,
                onReopenEndGameSummary = {
                    showPauseMenu = false
                    GameScope.launch {
                        GameEngine.getInstance()?.skipEndGamePopup = false
                    }
                },
                onSave = { saveDialog = false },
                onLoad = { saveDialog = true },
                onResume = {
                    showPauseMenu = false
                },
                onEditMode = {
                    isEditMode = true
                    showPauseMenu = false
                },
                onSettings = {
                    navigator.push<SettingsScreen>("RWPP")
                },
                onExit = exitMatch
            )
        }
        saveDialog?.let { load ->
            GameSaveDialog(load, onDismiss = { saveDialog = null }, onLoaded = { loadedToken ->
                bindSession(loadedToken)
                saveDialog = null
                showPauseMenu = false
            })
        }
    }

    @Composable
    fun OnGameUpdate(onUpdate: () -> Unit) {
        val currentUpdate by rememberUpdatedState(onUpdate)
        DisposableEffect(Unit) {
            val task = Runnable {
                val engine = GameEngine.getInstance() ?: return@Runnable
                synchronized(engine.gameUpdateLock) {
                    if (io.github.rwpp.graphics.nativeWorldFrame(engine) != null) currentUpdate()
                }
            }
            val registration = registerHudFrame(task)
            onDispose { registration.close() }
        }
    }

    @Composable
    fun PauseMenuOverlay(
        modifier: Modifier = Modifier,
        canReopenEndGameSummary: Boolean = false,
        onReopenEndGameSummary: () -> Unit = {},
        onResume: () -> Unit = {},
        onSave: () -> Unit = {},
        onLoad: () -> Unit = {},
        onSettings: () -> Unit = {},
        onEditMode: () -> Unit = {},
        onExit: () -> Unit = {}
    ) {
        val config = koinInject<io.github.rwpp.api.config.ConfigIO>()
        val uiScope = rememberCoroutineScope()
        var isMuteAudio by remember { mutableStateOf(!config.getGameConfig<Boolean>("enableSounds")) }
        var isShowFps by remember { mutableStateOf(config.getGameConfig<Boolean>("showFps")) }
        var masterVolume by remember { mutableFloatStateOf(config.getGameConfig("masterVolume")) }
        var interfaceVolume by remember { mutableFloatStateOf(config.getGameConfig("interfaceVolume")) }

        var options by remember { mutableStateOf(nativePauseMenuOptions(GameEngine.getInstance())) }
        OnGameUpdate { options = nativePauseMenuOptions(GameEngine.getInstance()) }
        var confirmation by remember { mutableStateOf<String?>(null) }
        var exportMapVisible by remember { mutableStateOf(false) }
        if (exportMapVisible) NetworkMapExportDialog(koinInject<Game>()) { exportMapVisible = false }
        AnimatedAlertDialog(confirmation != null, { confirmation = null }) { dismiss ->
            AeroPanel(Modifier.widthIn(max = 460.dp).fillMaxWidth(0.9f)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        readI18n(if (confirmation == "room") "rwpp.ingame.returnRoomNotice" else "rwpp.ingame.surrenderNotice"),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AeroButton(readI18n("rwpp.common.confirm"), onClick = {
                            val action = confirmation
                            dismiss(); onResume()
                            GameScope.launch {
                                val engine = GameEngine.getInstance()
                                val current = nativePauseMenuOptions(engine)
                                if (action == "room" && current.returnRoom) engine.networkEngine.scheduleReturnToBattleroomSoon()
                                else if (action == "surrender" && current.surrender) engine.networkEngine.sendChatMessage(
                                    "-surrender"
                                )
                            }
                        }, modifier = Modifier.weight(1f))
                        AeroButton(
                            readI18n("rwpp.common.cancel"), onClick = dismiss,
                            modifier = Modifier.weight(1f), clickSound = Sounds.cancel
                        )
                    }
                }
            }
        }

        val transition = rememberInfiniteTransition(label = "pulse")
        val alphaPulse by transition.animateFloat(
            initialValue = 0.3f,
            targetValue = 0.8f,
            animationSpec = infiniteRepeatable(tween(1500), RepeatMode.Reverse),
            label = "pulseAlpha"
        )

        val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)

        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.72f)),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val gridSpacing = 40.dp.toPx()
                var x = 0f
                while (x < size.width) {
                    drawLine(
                        color = gridColor,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 1f
                    )
                    x += gridSpacing
                }
            }

            AeroPanel(
                modifier = Modifier
                    .width(380.dp)
                    .wrapContentHeight()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = alphaPulse))
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = readI18n("rwpp.ingame.systemPaused").uppercase(),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 2.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        AeroBadge(text = "ESC")
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = readI18n("rwpp.ingame.missionTime", GameEngine.getInstance().gameTimeMillis / 1000),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Start)
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AeroToggleTile(
                            label = readI18n("rwpp.ingame.muteSound"),
                            checked = isMuteAudio,
                            onCheckedChange = {
                                isMuteAudio = it; config.setGameConfig(
                                "enableSounds",
                                !it
                            ); config.saveAllConfig()
                            },
                            modifier = Modifier.weight(1f)
                        )
                        AeroToggleTile(
                            label = readI18n("rwpp.ingame.showFps"),
                            checked = isShowFps,
                            onCheckedChange = {
                                isShowFps = it; config.setGameConfig(
                                "showFps",
                                it
                            ); config.saveAllConfig()
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    var hideHud by remember { mutableStateOf(appKoin.get<Settings>().hideOriginalHud) }
                    AeroSettingToggle(readI18n("rwpp.ingame.hideNativeHud"), hideHud, onCheckedChange = {
                        hideHud = it
                        setOriginalHudHidden(it)
                    })
                    AeroSettingSlider(
                        value = masterVolume,
                        onValueChange = { masterVolume = it; config.setGameConfig("masterVolume", it) },
                        label = readI18n("rwpp.ingame.masterVolume")
                    )
                    AeroSettingSlider(
                        value = interfaceVolume,
                        onValueChange = { interfaceVolume = it; config.setGameConfig("interfaceVolume", it) },
                        label = readI18n("rwpp.ingame.interfaceVolume")
                    )

                    Spacer(modifier = Modifier.height(16.dp))
                    AeroDivider()
                    Spacer(modifier = Modifier.height(16.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        AeroButton(
                            text = readI18n("rwpp.ingame.continueGame"),
                            subText = readI18n("rwpp.ingame.resume").uppercase(),
                            onClick = onResume,
                            clickSound = Sounds.closePopup,
                            accentColor = MaterialTheme.colorScheme.primary
                        )

                        if (canReopenEndGameSummary) {
                            AeroButton(
                                text = readI18n("rwpp.endGame.reopenSummary"),
                                subText = "SUMMARY",
                                onClick = onReopenEndGameSummary,
                                clickSound = Sounds.openPopup,
                                accentColor = MaterialTheme.colorScheme.secondary,
                            )
                        }

                        val extensionPauseActions by PauseMenuActions.actions.collectAsState()
                        for (extAction in extensionPauseActions) {
                            AeroButton(
                                text = runCatching { extAction.title() }.getOrDefault(extAction.id),
                                subText = extAction.subtitle.uppercase(),
                                onClick = {
                                    onResume()
                                    extAction.onClick()
                                },
                                clickSound = Sounds.closePopup,
                                accentColor = extAction.accentColor ?: MaterialTheme.colorScheme.secondary,
                                isDanger = extAction.isDanger,
                            )
                        }

                        if (options.chat) AeroButton(readI18n("menus.ingame.chat"), onClick = {
                            onResume(); isSendingTeamChat = false; showSendMessageDialog()
                        }, clickSound = Sounds.openPopup)
                        if (options.players) AeroButton(readI18n("menus.ingame.players"), onClick = {
                            onResume()
                            UI.showPlayerList = true
                        }, clickSound = Sounds.openPopup)
                        if (options.returnRoom) AeroButton(
                            readI18n("menus.ingame.multiplayerClose.returnToBattleroom"),
                            onClick = { confirmation = "room" }, clickSound = Sounds.openPopup
                        )
                        if (options.surrender) AeroButton(
                            readI18n("menus.ingame.surrender"),
                            onClick = { confirmation = "surrender" }, isDanger = true, clickSound = Sounds.openPopup
                        )
                        if (options.briefing) AeroButton(readI18n("menus.ingame.briefing"), onClick = {
                            uiScope.launch {
                                val briefing = withContext(GameMainDispatcher) {
                                    GameEngine.getInstance().triggerEngine?.briefingText?.resolve()
                                }
                                briefing?.let(UI::showBriefing)
                                onResume()
                            }
                        }, clickSound = Sounds.openPopup)
                        if (options.hideInterface) AeroButton(readI18n("menus.ingame.hideInterface"), onClick = {
                            GameEngine.getInstance().cameraScrollActive = true; onResume()
                        })

                        if (options.save) {
                            AeroButton(
                                text = readI18n("rwpp.ingame.saveGame"),
                                subText = readI18n("rwpp.common.save").uppercase(),
                                onClick = onSave
                            )
                        }
                        if (options.chat || GameEngine.getInstance().networkEngine.sandboxMode ||
                            GameEngine.getInstance().debugEditorMode
                        ) AeroButton(readI18n("rwpp.mapExport.action"), onClick = {
                            exportMapVisible = true
                        }, clickSound = Sounds.openPopup)
                        if (options.load) {
                            AeroButton(
                                text = readI18n("rwpp.ingame.loadGame"),
                                subText = readI18n("rwpp.common.load").uppercase(),
                                clickSound = Sounds.openPopup,
                                onClick = onLoad
                            )
                        }

                        AeroButton(
                            text = readI18n("rwpp.menu.settings"),
                            subText = readI18n("rwpp.menu.settings").uppercase(),
                            clickSound = Sounds.openPopup,
                            onClick = onSettings
                        )

                        AeroButton(
                            text = readI18n("rwpp.ingame.editMode"),
                            subText = readI18n("rwpp.ingame.editMode").uppercase(),
                            clickSound = Sounds.openPopup,
                            onClick = onEditMode
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        AeroButton(
                            text = readI18n("rwpp.common.exit"),
                            subText = readI18n("rwpp.common.exit").uppercase(),
                            isDanger = true,
                            clickSound = Sounds.closePopup,
                            onClick = onExit
                        )
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    Text(
                        text = "RWPP / AERO HUD",
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    )
                }
            }
        }
    }

}

@Composable
private fun ReverseMoveTargetingBanner(
    android: Boolean,
    confirmLeft: Boolean,
    hotkey: String,
    onCancel: () -> Unit,
) {
    val hint = when {
        android -> readI18n("rwpp.tactical.reverseMoveBanner.touch")
        confirmLeft -> readI18n("rwpp.tactical.reverseMoveBanner.desktopLeft", hotkey)
        else -> readI18n("rwpp.tactical.reverseMoveBanner.desktopRight", hotkey)
    }
    Box(
        modifier = Modifier.fillMaxSize().padding(top = 12.dp, start = 16.dp, end = 16.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AeroPanel(Modifier.widthIn(max = 640.dp)) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AeroBadge(text = "REVERSE")
                Text(
                    text = hint,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f, fill = false),
                )
                AeroIconButton(
                    painter = rememberVectorPainter(Icons.Default.Close),
                    onClick = onCancel,
                    contentDescription = readI18n("rwpp.common.cancel"),
                    size = 26.dp,
                    iconSize = 14.dp,
                    clickSound = Sounds.cancel,
                )
            }
        }
    }
}
