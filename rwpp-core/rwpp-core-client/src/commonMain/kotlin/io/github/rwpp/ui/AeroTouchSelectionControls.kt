/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.corrodinggames.rts.gameFramework.gui.PromptResult
import io.github.rwpp.AppContext
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.game.audio.GameSound
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroIconButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.config.HudComponentData
import io.github.rwpp.config.HudComponentDataList
import io.github.rwpp.config.Settings
import io.github.rwpp.game.building.BuildingPlanningController
import io.github.rwpp.game.hotkeys.NativeGameHotkeys
import io.github.rwpp.game.hotkeys.NativeTacticalActions
import io.github.rwpp.game.hotkeys.ReverseMoveController
import io.github.rwpp.game.hotkeys.SelectionCameraFollowController
import io.github.rwpp.game.hotkeys.TouchShiftController
import io.github.rwpp.game.hud.NativeTouchControlBounds
import io.github.rwpp.game.hud.NativeTouchHudLayout
import io.github.rwpp.game.hud.TOUCH_PROMPT_CANCEL_HUD_ID
import io.github.rwpp.game.hud.TOUCH_PROMPT_CONFIRM_HUD_ID
import io.github.rwpp.game.hud.TOUCH_PROMPT_REPEAT_HUD_ID
import io.github.rwpp.game.hud.TOUCH_ZOOM_BUTTON_HUD_ID
import io.github.rwpp.graphics.AeroPlacementPromptIcon
import io.github.rwpp.graphics.aeroPlacementPromptIcon
import io.github.rwpp.sound.Sounds
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal const val LEGACY_TOUCH_SELECTION_CONTROLS_HUD_ID = "touch_selection_controls"

/** Individual Android HUD quick action buttons, each independently positionable in the HUD editor. */
internal enum class TouchQuickButton(
    val hudId: String,
    val displayNameKey: String,
    val labelKey: String,
    val descriptionKey: String,
    val icon: ImageVector,
    val defaultRelativeX: Float,
    val defaultRelativeY: Float,
) {
    FOLLOW(
        hudId = "touch_btn_follow",
        displayNameKey = "rwpp.hud.component.touchBtn.follow",
        labelKey = "rwpp.hud.touchControls.followShort",
        descriptionKey = "rwpp.hud.touchControls.followSelection",
        icon = Icons.Default.Person,
        defaultRelativeX = 0.02f,
        defaultRelativeY = 0.60f,
    ),
    SELECT_ALL(
        hudId = "touch_btn_select_all",
        displayNameKey = "rwpp.hud.component.touchBtn.selectAll",
        labelKey = "rwpp.hud.touchControls.selectAllShort",
        descriptionKey = "rwpp.hud.touchControls.selectAll",
        icon = Icons.Default.Check,
        defaultRelativeX = 0.10f,
        defaultRelativeY = 0.60f,
    ),
    SAME_TYPE(
        hudId = "touch_btn_same_type",
        displayNameKey = "rwpp.hud.component.touchBtn.sameType",
        labelKey = "rwpp.hud.touchControls.sameTypeShort",
        descriptionKey = "rwpp.hud.touchControls.selectSameType",
        icon = Icons.Default.Refresh,
        defaultRelativeX = 0.18f,
        defaultRelativeY = 0.60f,
    ),
    BUILDER_TYPES(
        hudId = "touch_btn_builder_types",
        displayNameKey = "rwpp.hud.component.touchBtn.builderTypes",
        labelKey = "rwpp.hud.touchControls.builderTypesShort",
        descriptionKey = "rwpp.hud.touchControls.builderTypes",
        icon = Icons.Default.Settings,
        defaultRelativeX = 0.26f,
        defaultRelativeY = 0.60f,
    ),
    LOW_HEALTH(
        hudId = "touch_btn_low_health",
        displayNameKey = "rwpp.hud.component.touchBtn.lowHealth",
        labelKey = "rwpp.tactical.lowHealthShort",
        descriptionKey = "rwpp.tactical.lowHealth",
        icon = Icons.Default.Favorite,
        defaultRelativeX = 0.34f,
        defaultRelativeY = 0.60f,
    ),
    AUTO_LOAD(
        hudId = "touch_btn_auto_load",
        displayNameKey = "rwpp.hud.component.touchBtn.autoLoad",
        labelKey = "rwpp.tactical.autoLoadShort",
        descriptionKey = "rwpp.tactical.autoLoad",
        icon = Icons.Default.ArrowDropDown,
        defaultRelativeX = 0.02f,
        defaultRelativeY = 0.78f,
    ),
    PLANNING_TOGGLE(
        hudId = "touch_btn_planning_toggle",
        displayNameKey = "rwpp.hud.component.touchBtn.planningToggle",
        labelKey = "rwpp.planning.toggleShort",
        descriptionKey = "rwpp.planning.toggle",
        icon = Icons.Default.Build,
        defaultRelativeX = 0.10f,
        defaultRelativeY = 0.78f,
    ),
    SELECT_BLUEPRINT(
        hudId = "touch_btn_select_blueprint",
        displayNameKey = "rwpp.hud.component.touchBtn.selectBlueprint",
        labelKey = "rwpp.planning.selectBlueprintShort",
        descriptionKey = "rwpp.planning.selectBlueprint",
        icon = Icons.Default.Create,
        defaultRelativeX = 0.18f,
        defaultRelativeY = 0.78f,
    ),
    RECLAIM(
        hudId = "touch_btn_reclaim",
        displayNameKey = "rwpp.hud.component.touchBtn.reclaim",
        labelKey = "rwpp.planning.reclaimShort",
        descriptionKey = "rwpp.planning.reclaim",
        icon = Icons.Default.Delete,
        defaultRelativeX = 0.26f,
        defaultRelativeY = 0.78f,
    ),
    REVERSE_MOVE(
        hudId = "touch_btn_reverse_move",
        displayNameKey = "rwpp.hud.component.touchBtn.reverseMove",
        labelKey = "rwpp.tactical.reverseMoveShort",
        descriptionKey = "rwpp.hotkeys.action.rwppReverseMove",
        icon = Icons.Default.KeyboardArrowLeft,
        defaultRelativeX = 0.34f,
        defaultRelativeY = 0.78f,
    ),
    PREVIOUS_UNIT(
        hudId = "touch_btn_previous_unit",
        displayNameKey = "rwpp.hud.component.touchBtn.previousUnit",
        labelKey = "rwpp.hud.touchControls.previousUnitShort",
        descriptionKey = "rwpp.hotkeys.action.rwppPreviousUnit",
        icon = TouchGlyphPrevUnit,
        defaultRelativeX = 0.42f,
        defaultRelativeY = 0.60f,
    ),
    NEXT_UNIT(
        hudId = "touch_btn_next_unit",
        displayNameKey = "rwpp.hud.component.touchBtn.nextUnit",
        labelKey = "rwpp.hud.touchControls.nextUnitShort",
        descriptionKey = "rwpp.hotkeys.action.rwppNextUnit",
        icon = TouchGlyphNextUnit,
        defaultRelativeX = 0.50f,
        defaultRelativeY = 0.60f,
    ),
    PREVIOUS_SUBGROUP(
        hudId = "touch_btn_previous_subgroup",
        displayNameKey = "rwpp.hud.component.touchBtn.previousSubgroup",
        labelKey = "rwpp.hud.touchControls.previousSubgroupShort",
        descriptionKey = "rwpp.hotkeys.action.rwppPreviousSubgroup",
        icon = TouchGlyphPrevSubgroup,
        defaultRelativeX = 0.58f,
        defaultRelativeY = 0.60f,
    ),
    NEXT_SUBGROUP(
        hudId = "touch_btn_next_subgroup",
        displayNameKey = "rwpp.hud.component.touchBtn.nextSubgroup",
        labelKey = "rwpp.hud.touchControls.nextSubgroupShort",
        descriptionKey = "rwpp.hotkeys.action.rwppNextSubgroup",
        icon = TouchGlyphNextSubgroup,
        defaultRelativeX = 0.66f,
        defaultRelativeY = 0.60f,
    ),
    QUEUE_SHIFT(
        hudId = "touch_btn_shift",
        displayNameKey = "rwpp.hud.component.touchBtn.shift",
        labelKey = "rwpp.hud.touchControls.shiftShort",
        descriptionKey = "rwpp.hud.touchControls.shift",
        icon = TouchGlyphShift,
        defaultRelativeX = 0.42f,
        defaultRelativeY = 0.78f,
    ),
    STOP(
        hudId = "touch_btn_stop",
        displayNameKey = "rwpp.hud.component.touchBtn.stop",
        labelKey = "rwpp.hud.touchControls.stopShort",
        descriptionKey = "rwpp.hud.touchControls.stop",
        icon = TouchGlyphStop,
        defaultRelativeX = 0.50f,
        defaultRelativeY = 0.78f,
    );

    companion object {
        val byHudId: Map<String, TouchQuickButton> = entries.associateBy(TouchQuickButton::hudId)
        val allHudIds: Set<String> = byHudId.keys
        val extendedHudButtons: List<TouchQuickButton> = listOf(
            REVERSE_MOVE,
            PREVIOUS_UNIT,
            NEXT_UNIT,
            PREVIOUS_SUBGROUP,
            NEXT_SUBGROUP,
            QUEUE_SHIFT,
            STOP,
        )
    }
}

private val TouchGlyphPrevUnit: ImageVector by lazy {
    ImageVector.Builder("TouchGlyphPrevUnit", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.4f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(15f, 6f)
            lineTo(9f, 12f)
            lineTo(15f, 18f)
        }
    }.build()
}

private val TouchGlyphNextUnit: ImageVector by lazy {
    ImageVector.Builder("TouchGlyphNextUnit", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.4f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(9f, 6f)
            lineTo(15f, 12f)
            lineTo(9f, 18f)
        }
    }.build()
}

private val TouchGlyphPrevSubgroup: ImageVector by lazy {
    ImageVector.Builder("TouchGlyphPrevSubgroup", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(11.5f, 6.5f)
            lineTo(6f, 12f)
            lineTo(11.5f, 17.5f)
            moveTo(18f, 6.5f)
            lineTo(12.5f, 12f)
            lineTo(18f, 17.5f)
        }
    }.build()
}

private val TouchGlyphNextSubgroup: ImageVector by lazy {
    ImageVector.Builder("TouchGlyphNextSubgroup", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(6f, 6.5f)
            lineTo(11.5f, 12f)
            lineTo(6f, 17.5f)
            moveTo(12.5f, 6.5f)
            lineTo(18f, 12f)
            lineTo(12.5f, 17.5f)
        }
    }.build()
}

private val TouchGlyphShift: ImageVector by lazy {
    ImageVector.Builder("TouchGlyphShift", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.1f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 4.5f)
            lineTo(19f, 12f)
            lineTo(15f, 12f)
            lineTo(15f, 19.5f)
            lineTo(9f, 19.5f)
            lineTo(9f, 12f)
            lineTo(5f, 12f)
            close()
        }
    }.build()
}

private val TouchGlyphStop: ImageVector by lazy {
    ImageVector.Builder("TouchGlyphStop", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(6.5f, 6.5f)
            lineTo(17.5f, 6.5f)
            lineTo(17.5f, 17.5f)
            lineTo(6.5f, 17.5f)
            close()
        }
    }.build()
}

internal fun defaultTouchQuickButtonComponents(): List<HudComponentData> =
    TouchQuickButton.entries.map(::touchQuickButtonComponentData)

internal fun defaultExtendedTouchQuickButtonComponents(): List<HudComponentData> =
    TouchQuickButton.extendedHudButtons.map(::touchQuickButtonComponentData)

private fun touchQuickButtonComponentData(button: TouchQuickButton): HudComponentData =
    HudComponentData(
        id = button.hudId,
        xDp = 0f,
        yDp = 0f,
        relativeX = button.defaultRelativeX,
        relativeY = button.defaultRelativeY,
    )

/**
 * Seeds default Android touch buttons once for new layouts and adds newly introduced tactical
 * buttons once for existing Android layouts without restoring buttons a player removed later.
 */
internal fun seedAndroidTouchControls(
    components: MutableList<HudComponentData>,
    config: HudComponentDataList,
) {
    val existingIds = components.mapTo(mutableSetOf()) { it.id }
    if (!config.touchControlsInitialized) {
        for (quick in defaultTouchQuickButtonComponents()) {
            if (quick.id !in existingIds) {
                components.add(quick)
                existingIds.add(quick.id)
            }
        }
        config.touchControlsInitialized = true
        config.touchExtendedControlsInitialized = true
    } else if (!config.touchExtendedControlsInitialized) {
        for (quick in defaultExtendedTouchQuickButtonComponents()) {
            if (quick.id !in existingIds) {
                components.add(quick)
                existingIds.add(quick.id)
            }
        }
        config.touchExtendedControlsInitialized = true
    }
    if (!config.touchNativeControlsInitialized) {
        for (nativeControl in defaultTouchNativeControlComponents()) {
            if (nativeControl.id !in existingIds) {
                components.add(nativeControl)
                existingIds.add(nativeControl.id)
            }
        }
        config.touchNativeControlsInitialized = true
    }
}

internal fun defaultTouchNativeControlComponents(): List<HudComponentData> = listOf(
    HudComponentData(TOUCH_ZOOM_BUTTON_HUD_ID, 0f, 0f, relativeX = 0.02f, relativeY = 0.50f),
    HudComponentData(TOUCH_PROMPT_CONFIRM_HUD_ID, 0f, 0f, relativeX = 0.02f, relativeY = 0.98f),
    HudComponentData(TOUCH_PROMPT_CANCEL_HUD_ID, 0f, 0f, relativeX = 0.11f, relativeY = 0.98f),
    HudComponentData(TOUCH_PROMPT_REPEAT_HUD_ID, 0f, 0f, relativeX = 0.20f, relativeY = 0.98f),
)

/**
 * Expands a saved legacy `touch_selection_controls` panel into individual quick buttons while
 * keeping the player's approximate position and scale.
 */
internal fun splitLegacyTouchSelectionControls(legacy: HudComponentData): List<HudComponentData> {
    val baseRelX = (legacy.relativeX ?: 0.02f).coerceIn(0f, 0.70f)
    val baseRelY = (legacy.relativeY ?: 0.70f).coerceIn(0f, 0.80f)
    val scale = legacy.scale
    return TouchQuickButton.entries.mapIndexed { index, button ->
        val col = index % 4
        val row = index / 4
        HudComponentData(
            id = button.hudId,
            xDp = legacy.xDp + col * 60f * scale,
            yDp = legacy.yDp + row * 76f * scale,
            scale = scale,
            relativeX = (baseRelX + col * 0.08f).coerceIn(0f, 1f),
            relativeY = (baseRelY + row * 0.14f).coerceIn(0f, 1f),
        )
    }
}

/** Single independently draggable Android quick action button. */
@Composable
internal fun GameScreen.AeroTouchQuickButton(button: TouchQuickButton) {
    if (!koinInject<AppContext>().isAndroid()) return
    val settings = koinInject<Settings>()
    var active by remember(button) {
        mutableStateOf(
            when (button) {
                TouchQuickButton.FOLLOW -> SelectionCameraFollowController.status.active
                TouchQuickButton.PLANNING_TOGGLE -> BuildingPlanningController.snapshot.enabled
                TouchQuickButton.REVERSE_MOVE -> ReverseMoveController.isActive()
                TouchQuickButton.QUEUE_SHIFT -> TouchShiftController.isActive
                else -> false
            }
        )
    }
    if (button == TouchQuickButton.FOLLOW || button == TouchQuickButton.PLANNING_TOGGLE ||
        button == TouchQuickButton.REVERSE_MOVE || button == TouchQuickButton.QUEUE_SHIFT
    ) {
        OnGameUpdate {
            val next = when (button) {
                TouchQuickButton.FOLLOW -> SelectionCameraFollowController.status.active
                TouchQuickButton.PLANNING_TOGGLE -> BuildingPlanningController.snapshot.enabled
                TouchQuickButton.REVERSE_MOVE -> ReverseMoveController.isActive()
                TouchQuickButton.QUEUE_SHIFT -> TouchShiftController.isActive
                else -> false
            }
            if (active != next) active = next
        }
    }

    AeroPanel {
        Box(modifier = Modifier.padding(4.dp)) {
            TouchSelectionButton(
                icon = rememberVectorPainter(button.icon),
                label = readI18n(button.labelKey),
                description = readI18n(button.descriptionKey),
                active = active,
                clickSound = if (button == TouchQuickButton.QUEUE_SHIFT && active) Sounds.cancel else Sounds.select,
                onClick = {
                    when (button) {
                        TouchQuickButton.FOLLOW -> GameScope.launch {
                            NativeGameHotkeys.toggleFollowSelection(settings = settings, keyBadgeOverride = "FOLLOW")
                        }
                        TouchQuickButton.SELECT_ALL -> GameScope.launch {
                            NativeGameHotkeys.selectAll(settings = settings, keyBadgeOverride = "ALL")
                        }
                        TouchQuickButton.SAME_TYPE -> GameScope.launch {
                            NativeGameHotkeys.selectSameType(settings = settings, keyBadgeOverride = "SAME")
                        }
                        TouchQuickButton.BUILDER_TYPES -> SmartSelectionExtraBuilderTypePickerController.open()
                        TouchQuickButton.LOW_HEALTH -> GameScope.launch {
                            NativeGameHotkeys.selectLowHealth(settings = settings, keyBadgeOverride = "LOW HP")
                        }
                        TouchQuickButton.AUTO_LOAD -> GameScope.launch { NativeTacticalActions.autoLoad() }
                        TouchQuickButton.PLANNING_TOGGLE -> GameScope.launch { BuildingPlanningController.toggleMode() }
                        TouchQuickButton.SELECT_BLUEPRINT -> GameScope.launch { BuildingPlanningController.beginBlueprintSelection() }
                        TouchQuickButton.RECLAIM -> GameScope.launch { BuildingPlanningController.beginReclaimSelection() }
                        TouchQuickButton.REVERSE_MOVE -> GameScope.launch { ReverseMoveController.toggleTargeting() }
                        TouchQuickButton.PREVIOUS_UNIT -> GameScope.launch {
                            NativeGameHotkeys.cycleUnit(forward = false, settings = settings, keyBadgeOverride = "UNIT-")
                        }
                        TouchQuickButton.NEXT_UNIT -> GameScope.launch {
                            NativeGameHotkeys.cycleUnit(forward = true, settings = settings, keyBadgeOverride = "UNIT+")
                        }
                        TouchQuickButton.PREVIOUS_SUBGROUP -> GameScope.launch {
                            NativeGameHotkeys.cycleSubgroup(forward = false, settings = settings, keyBadgeOverride = "GROUP-")
                        }
                        TouchQuickButton.NEXT_SUBGROUP -> GameScope.launch {
                            NativeGameHotkeys.cycleSubgroup(forward = true, settings = settings, keyBadgeOverride = "GROUP+")
                        }
                        TouchQuickButton.QUEUE_SHIFT -> GameScope.launch {
                            TouchShiftController.toggle(settings = settings)
                        }
                        TouchQuickButton.STOP -> GameScope.launch {
                            NativeGameHotkeys.orderStop(settings = settings, keyBadgeOverride = "STOP")
                        }
                    }
                },
            )
        }
    }
}

/**
 * HUD anchor for the native Android zoom slider button.
 * Renders a matching Aero preview while editing the HUD and stays pass-through during gameplay so
 * the native BattleInterface drag gesture and hit testing operate at the custom position.
 */
@Composable
internal fun AeroTouchZoomControlAnchor(
    isEditMode: Boolean,
    enabled: Boolean = koinInject<AppContext>().isAndroid(),
) {
    if (!enabled) return
    DisposableEffect(Unit) {
        onDispose { NativeTouchHudLayout.updateZoom(null) }
    }
    Box(
        modifier = Modifier
            .size(48.dp, 54.dp)
            .onGloballyPositioned { coords ->
                if (!coords.isAttached) return@onGloballyPositioned
                val rect = coords.boundsInRoot()
                val rootSize = coords.findRootCoordinates().size
                NativeTouchHudLayout.updateZoom(
                    NativeTouchControlBounds(
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom,
                        rootWidth = rootSize.width.toFloat(),
                        rootHeight = rootSize.height.toFloat(),
                    )
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (isEditMode) {
            AeroZoomPreviewArtwork(Modifier.fillMaxSize())
        }
    }
}

/**
 * HUD anchor for one native building/action prompt button (confirm ✓, cancel ×, or repeat +).
 * Renders an Aero preview in HUD edit mode and stays pass-through during gameplay so native
 * InterfaceEngine hit testing and placement animations run at the custom position and scale.
 */
@Composable
internal fun AeroTouchPromptControlAnchor(
    result: PromptResult,
    isEditMode: Boolean,
    enabled: Boolean = koinInject<AppContext>().isAndroid(),
) {
    if (!enabled) return
    DisposableEffect(result) {
        onDispose { NativeTouchHudLayout.updatePrompt(result, null) }
    }
    Box(
        modifier = Modifier
            .size(60.dp)
            .onGloballyPositioned { coords ->
                if (!coords.isAttached) return@onGloballyPositioned
                val rect = coords.boundsInRoot()
                val rootSize = coords.findRootCoordinates().size
                NativeTouchHudLayout.updatePrompt(
                    result,
                    NativeTouchControlBounds(
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom,
                        rootWidth = rootSize.width.toFloat(),
                        rootHeight = rootSize.height.toFloat(),
                    )
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (isEditMode) {
            AeroPlacementPromptPreviewArtwork(aeroPlacementPromptIcon(result), Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun AeroZoomPreviewArtwork(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sx = w / 48f
        val fill = Color(6, 21, 34, 215)
        val line = Color(115, 228, 220, 230)
        val stroke = (1.5f * sx).coerceAtLeast(1f)
        drawRect(fill)
        drawRect(line, style = Stroke(width = stroke))
        drawLine(line, Offset(4f * sx, 3f * sx), Offset(w - 4f * sx, 3f * sx), stroke)
        val cx = w * 0.42f
        val cy = h * 0.43f
        val r = 10f * sx
        drawCircle(line, radius = r, center = Offset(cx, cy), style = Stroke(width = stroke))
        drawLine(line, Offset(cx + r * 0.70f, cy + r * 0.70f), Offset(cx + r * 1.45f, cy + r * 1.45f), stroke)
        drawLine(line, Offset(cx - r * 0.50f, cy), Offset(cx + r * 0.50f, cy), stroke)
        drawLine(line, Offset(cx, cy - r * 0.50f), Offset(cx, cy + r * 0.50f), stroke)
        val ax = w * 0.81f
        drawLine(line, Offset(ax - 3f * sx, 9f * sx), Offset(ax, 6f * sx), stroke)
        drawLine(line, Offset(ax, 6f * sx), Offset(ax + 3f * sx, 9f * sx), stroke)
        drawLine(line, Offset(ax - 3f * sx, h - 9f * sx), Offset(ax, h - 6f * sx), stroke)
        drawLine(line, Offset(ax, h - 6f * sx), Offset(ax + 3f * sx, h - 9f * sx), stroke)
    }
}

@Composable
private fun AeroPlacementPromptPreviewArtwork(
    kind: AeroPlacementPromptIcon,
    modifier: Modifier = Modifier,
) {
    val accent = when (kind) {
        AeroPlacementPromptIcon.CONFIRM -> Color(93, 230, 174, 255)
        AeroPlacementPromptIcon.REPEAT -> Color(82, 202, 245, 255)
        AeroPlacementPromptIcon.CANCEL -> Color(255, 104, 125, 255)
    }
    Canvas(modifier) {
        val side = minOf(size.width, size.height)
        val scale = side / 100f
        drawRect(Color(5, 17, 30, 232))
        val borderStroke = (1.6f * scale).coerceAtLeast(1f)
        drawRect(
            color = accent.copy(alpha = 0.9f),
            topLeft = Offset(borderStroke / 2f, borderStroke / 2f),
            size = Size((size.width - borderStroke).coerceAtLeast(1f), (size.height - borderStroke).coerceAtLeast(1f)),
            style = Stroke(width = borderStroke),
        )
        val glyphStroke = (5f * scale).coerceAtLeast(2f)
        val centerX = size.width * 0.5f
        val centerY = size.height * 0.48f
        val arm = side * 0.18f
        when (kind) {
            AeroPlacementPromptIcon.CONFIRM -> {
                drawLine(accent, Offset(centerX - arm, centerY), Offset(centerX - arm * 0.25f, centerY + arm * 0.72f), glyphStroke, StrokeCap.Round)
                drawLine(accent, Offset(centerX - arm * 0.25f, centerY + arm * 0.72f), Offset(centerX + arm, centerY - arm * 0.72f), glyphStroke, StrokeCap.Round)
            }

            AeroPlacementPromptIcon.REPEAT -> {
                val boxSize = side * 0.24f
                drawRect(
                    accent,
                    topLeft = Offset(centerX - boxSize * 0.72f, centerY - boxSize * 0.55f),
                    size = Size(boxSize, boxSize),
                    style = Stroke(width = glyphStroke),
                )
                drawRect(
                    accent,
                    topLeft = Offset(centerX - boxSize * 0.28f, centerY - boxSize * 0.05f),
                    size = Size(boxSize, boxSize),
                    style = Stroke(width = glyphStroke),
                )
            }

            AeroPlacementPromptIcon.CANCEL -> {
                drawLine(accent, Offset(centerX - arm, centerY - arm), Offset(centerX + arm, centerY + arm), glyphStroke, StrokeCap.Round)
                drawLine(accent, Offset(centerX + arm, centerY - arm), Offset(centerX - arm, centerY + arm), glyphStroke, StrokeCap.Round)
            }
        }
        drawLine(accent, Offset(size.width * 0.17f, size.height * 0.04f), Offset(size.width * 0.83f, size.height * 0.04f), glyphStroke, StrokeCap.Round)
    }
}

@Composable
private fun TouchSelectionButton(
    icon: Painter,
    label: String,
    description: String,
    active: Boolean = false,
    clickSound: GameSound? = Sounds.select,
    onClick: () -> Unit,
) {
    Column(modifier = Modifier.width(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        AeroIconButton(
            painter = icon,
            onClick = onClick,
            contentDescription = description,
            size = 48.dp,
            iconSize = 22.dp,
            forceHover = active,
            accentColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
            clickSound = clickSound,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
