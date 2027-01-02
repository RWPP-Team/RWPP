/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui
import io.github.rwpp.api.ui.aero.AeroButton
import io.github.rwpp.api.ui.core.AeroUiSettings
import io.github.rwpp.api.ui.core.WindowManager
import io.github.rwpp.api.ui.core.hudPanelAlpha
import io.github.rwpp.api.ui.hud.isHudSecondaryPress
import io.github.rwpp.api.ui.theme.LocalRwppThemeClock
import io.github.rwpp.api.ui.theme.LocalRwppThemeStyle
import io.github.rwpp.api.ui.theme.ThemeControlDrawContext
import io.github.rwpp.api.ui.theme.ThemePanelDrawContext
import io.github.rwpp.api.ui.theme.ThemeScrollbarDrawContext


import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import io.github.rwpp.game.camera.CameraConsole
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.actions.ActionType
import com.corrodinggames.rts.game.units.actions.IndirectedAction
import com.corrodinggames.rts.game.units.actions.SpecialAction
import com.corrodinggames.rts.game.units.actions.SpecialActionCategory
import com.corrodinggames.rts.game.units.actions.UnitInfoBox
import com.corrodinggames.rts.game.units.actions.UnitTypeInfo
import com.corrodinggames.rts.game.units.custom.price.CustomPrice
import com.corrodinggames.rts.game.units.custom.resources.CustomResource
import com.corrodinggames.rts.game.units.custom.resources.StoredResource
import com.corrodinggames.rts.game.units.custom.resources.StoredResources
import com.corrodinggames.rts.gameFramework.CommonUtils
import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.InputControllerButton
import com.corrodinggames.rts.gameFramework.gui.BattleInterface
import com.corrodinggames.rts.gameFramework.gui.InterfaceEngine
import com.corrodinggames.rts.gameFramework.localization.LocaleEngine
import com.corrodinggames.rts.gameFramework.render.BitmapOrTexture
import io.github.rwml.api.Platform
import io.github.rwml.api.Rwml
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.game.hud.*
import io.github.rwpp.game.hotkeys.NativeGameHotkeys
import io.github.rwpp.game.sandbox.sandboxNativeEditorActionsAllowed
import io.github.rwpp.generated.Res
import io.github.rwpp.generated.group_30
import io.github.rwpp.graphics.ActionImages
import io.github.rwpp.logic.hud.GameUiPauseState
import io.github.rwpp.logic.hud.NativeHudVisibility
import io.github.rwpp.api.ui.aero.AeroIconButton
import org.jetbrains.compose.resources.painterResource
import kotlin.math.roundToInt

internal data class CommandButton(
    val label: String, val heightScale: Float = 1f, val columns: Int = -1,
    val enabled: Boolean = true, val progress: Float = 0f, val queued: Int = 0,
    val cooldown: Float = 0f,
    val image: ImageBitmap? = null, val info: () -> CommandInfo = { CommandInfo(label, "") },
    val activate: (Boolean) -> Unit = {}, val showInfo: Boolean = true,
    val glyph: HudActionGlyph? = null,
    val canAdd: Boolean = enabled,
    val clickSound: io.github.rwpp.api.game.audio.GameSound? = io.github.rwpp.sound.Sounds.select,
    val identity: String = label,
    val dimmed: Boolean = !enabled,
    val hotkey: String = "",
    /** Native action-bar appearance inputs; see BattleInterface.renderActionBar. */
    val category: SpecialActionCategory = SpecialActionCategory.none,
    val techLevel: Int = 1,
    /** BattleInterface.isSpecialActionUsableBySelection: affordable for at least one selected owner. */
    val usable: Boolean = false,
    /** BattleInterface.isSpecialActionUsable: the pulsing hint, not an affordability check. */
    val flash: Boolean = false,
    val active: Boolean = false,
    val demoBlocked: Boolean = false,
    val pendingProduction: Int = 0,
    val opensBuildingPlacement: Boolean = false,
    val opensTouchQueue: Boolean = false,
    /** Minimum economy to keep every eligible factory producing this unit; null hides it. */
    val economy: FactoryEconomy? = null,
    val shortages: CommandCostShortages = CommandCostShortages.None,
    val statusNotice: HudActionStatusNotice? = null,
    val restricted: Boolean = false,
)

internal enum class HudActionGlyph { WAYPOINT, COMPACT_ORDER, RALLY, UPGRADE }
internal data class CommandFrame(
    val title: String = "", val health: Float = 0f,
    val shield: Float = 0f, val count: Int = 0, val buttons: List<CommandButton> = emptyList(),
    val info: () -> CommandInfo = { CommandInfo(title, "") }
)

/** Callback lambdas are fresh snapshots, but must not force a static canvas to redraw each tick. */
internal fun sameCommandVisuals(a: CommandFrame, b: CommandFrame): Boolean =
    a.title == b.title && a.health == b.health && a.shield == b.shield && a.count == b.count &&
            a.buttons.size == b.buttons.size && a.buttons.indices.all { index ->
        val x = a.buttons[index]
        val y = b.buttons[index]
        x.label == y.label && x.heightScale == y.heightScale && x.columns == y.columns &&
                x.enabled == y.enabled && x.progress == y.progress && x.cooldown == y.cooldown && x.queued == y.queued && x.image === y.image &&
                x.showInfo == y.showInfo && x.glyph == y.glyph && x.canAdd == y.canAdd &&
                x.identity == y.identity && x.clickSound === y.clickSound && x.dimmed == y.dimmed &&
                x.hotkey == y.hotkey && x.category == y.category && x.techLevel == y.techLevel &&
                x.usable == y.usable && x.flash == y.flash && x.active == y.active &&
                x.demoBlocked == y.demoBlocked && x.pendingProduction == y.pendingProduction &&
                x.opensBuildingPlacement == y.opensBuildingPlacement && x.opensTouchQueue == y.opensTouchQueue &&
                x.economy == y.economy && x.shortages == y.shortages && x.statusNotice == y.statusNotice &&
                x.restricted == y.restricted
    }

internal data class CommandTooltipInlineIcon(
    val texture: BitmapOrTexture,
    val textureId: Int = texture.id,
    val textureVersion: Int = texture.version,
    val aspectRatio: Float = tooltipIconAspectRatio(texture),
)

internal fun tooltipIconAspectRatio(texture: BitmapOrTexture): Float {
    val width = texture.width.coerceAtLeast(1)
    val height = texture.height.coerceAtLeast(1)
    return (width.toFloat() / height.toFloat()).coerceIn(0.5f, 3f)
}

internal data class CommandInfo(
    val title: String,
    val text: AnnotatedString,
    val inlineIcons: Map<String, CommandTooltipInlineIcon> = emptyMap(),
) {
    constructor(title: String, text: String) : this(title, AnnotatedString(text))
}

internal data class CommandTooltip(
    val anchor: Rect,
    val title: String,
    val text: AnnotatedString,
    val pointerY: Float? = null,
    val placementPreview: Boolean = false,
    val inlineIcons: Map<String, CommandTooltipInlineIcon> = emptyMap(),
) {
    constructor(anchor: Rect, title: String, text: String, pointerY: Float? = null) :
        this(anchor, title, AnnotatedString(text), pointerY)
}

internal data class CommandCostShortages(
    val upfront: Set<CustomResource>,
    val streaming: Set<CustomResource>,
) {
    companion object {
        val None = CommandCostShortages(emptySet(), emptySet())
    }
}

internal data class HudActionStatusNotice(
    val text: String,
    val demoBlocked: Boolean = false,
)

private val shortageColor = Color(0xffff6262)

private fun hudLockedFallbackText(): String =
    runCatching { readI18n("rwpp.hud.tooltip.locked") }
        .getOrNull()?.takeIf { it.isNotBlank() && it != "rwpp.hud.tooltip.locked" }
        ?: "Locked"

private fun resolveHudActionLock(
    action: SpecialAction,
    command: SpecialAction,
    source: com.corrodinggames.rts.game.units.Unit?,
    selection: List<com.corrodinggames.rts.game.units.Unit>,
    ui: InterfaceEngine?,
): Pair<Boolean, String?> {
    if (action is IndirectedAction) {
        val target = action.targetUnit ?: return false to null
        val locked = runCatching { action.isNoCostForUnit(target) }.getOrDefault(false)
        val reason = runCatching { action.getLockedReason(target) }.getOrNull()
        return locked to reason
    }
    val actionId = action.storedActionId
    var matched = 0
    var anyUnlocked = false
    var firstReason: String? = null
    for (unit in selection) {
        if (unit !is OrderableUnit) continue
        val controllable = ui == null || runCatching { ui.canPlayerControlUnit(unit) }.getOrDefault(false)
        if (!controllable) continue
        val owned = runCatching { unit.getSpecialAction(actionId) }.getOrNull() ?: continue
        matched++
        val unitLocked = runCatching { owned.isNoCostForUnit(unit) }.getOrDefault(false)
        if (!unitLocked) {
            anyUnlocked = true
        } else if (firstReason == null) {
            firstReason = runCatching { owned.getLockedReason(unit) }.getOrNull()
        }
    }
    if (matched > 0) return (!anyUnlocked) to firstReason
    val owner = source ?: return false to null
    val owned = runCatching { owner.getSpecialAction(actionId) }.getOrNull() ?: command
    val ownerLocked = runCatching { owned.isNoCostForUnit(owner) }.getOrDefault(false)
    val ownerReason = if (ownerLocked) runCatching { owned.getLockedReason(owner) }.getOrNull() else null
    return ownerLocked to ownerReason
}

/**
 * Mirrors InterfaceEngine.drawSpecialActionTooltip status resolution so modded lock messages
 * (isLockedMessage / isLockedAltMessage / isLockedAlt2Message), cooldowns and resource errors
 * render in the Aero tooltip, placement card and touch queue panel.
 */
internal fun hudActionStatusNotice(
    action: SpecialAction,
    source: com.corrodinggames.rts.game.units.Unit?,
    selection: List<com.corrodinggames.rts.game.units.Unit> = listOfNotNull(source),
    usable: Boolean = false,
    demoBlocked: Boolean = runCatching { BattleInterface.isSpecialActionDemoBlocked(action) }.getOrDefault(false),
    cooldownMillis: Float = hudActionCooldownMillisForSelection(action),
): HudActionStatusNotice? {
    val wrapped = action as? IndirectedAction
    val command = wrapped?.wrappedAction ?: action
    if (command === HoldFireAction || (command is UnitInfoBox && command.showTeamInfo)) return null
    if (demoBlocked) {
        val demoMessage = runCatching { LocaleEngine.getString("gui.notAvailableInDemoText") }
            .getOrNull()?.trim()?.takeIf(String::isNotEmpty) ?: hudLockedFallbackText()
        return HudActionStatusNotice(demoMessage, demoBlocked = true)
    }
    if (usable) return null

    val ui = runCatching { GameEngine.getInstance()?.interfaceEngine }.getOrNull()
    val (locked, lockedReason) = resolveHudActionLock(action, command, source, selection, ui)
    if (locked) {
        val text = if (lockedReason != null) {
            lockedReason.trim().takeIf(String::isNotEmpty)
        } else {
            hudLockedFallbackText()
        }
        if (text != null) return HudActionStatusNotice(text)
    } else if (lockedReason != null) {
        lockedReason.trim().takeIf(String::isNotEmpty)?.let { return HudActionStatusNotice(it) }
    }

    if (cooldownMillis.isFinite() && cooldownMillis > 0f) {
        val formatted = runCatching { CommonUtils.formatSeconds(cooldownMillis / 1000f) }
            .getOrNull()?.trim()?.takeIf(String::isNotEmpty)
        if (formatted != null) return HudActionStatusNotice(formatted)
    }

    if (command.actionCategory != SpecialActionCategory.infoOnlyStockpile && ui != null) {
        val resourceError = runCatching { ui.getSpecialActionResourceError(action) }.getOrNull()
        if (resourceError != null) {
            val text = runCatching { LocaleEngine.getString("gui.notEnoughResources") }
                .getOrNull()?.trim()?.takeIf(String::isNotEmpty)
            if (text != null) return HudActionStatusNotice(text)
        }
    }
    return null
}

/** Compare amounts against the action's owner, independently of unlocks and production capacity. */
internal fun hudActionCostShortages(
    action: SpecialAction,
    source: com.corrodinggames.rts.game.units.Unit?,
): CommandCostShortages {
    val wrapped = action as? IndirectedAction
    val command = wrapped?.wrappedAction ?: action
    val owner = wrapped?.targetUnit ?: source ?: return CommandCostShortages.None
    val team = owner.team ?: return CommandCostShortages.None
    if (command.actionCategory == SpecialActionCategory.infoOnlyStockpile) return CommandCostShortages.None

    val upfront = buildSet {
        command.customPrice?.forEachCostAmount { resource, amount ->
            if (resource === CustomResource.CREDITS) {
                if (!team.canAfford(amount) || !team.canAffordIncludingPending(amount.toInt())) add(resource)
            } else if (resource.getAmount(owner) < amount) add(resource)
        }
    }
    val streaming = buildSet {
        command.secondaryPrice?.forEachCostAmount { resource, amount ->
            if (resource.getAmount(owner) < amount) add(resource)
        }
    }
    return if (upfront.isEmpty() && streaming.isEmpty()) CommandCostShortages.None
    else CommandCostShortages(upfront, streaming)
}

internal fun hudActionInfo(
    action: SpecialAction,
    source: com.corrodinggames.rts.game.units.Unit?,
    shortages: CommandCostShortages,
    economy: FactoryEconomy? = null,
    statusNotice: HudActionStatusNotice? = null,
): CommandInfo {
    val wrapped = action as? IndirectedAction
    val command = wrapped?.wrappedAction ?: action
    val owner = wrapped?.targetUnit ?: source
    if (command is UnitInfoBox && command.showTeamInfo) {
        val details = owner?.team?.let { team ->
            val engine = GameEngine.getInstance()
            if (engine?.playerTeam == null) team.name.orEmpty()
            else engine.interfaceEngine.battleInterface.getTeamInfoText(team).trimEnd()
        }.orEmpty()
        return CommandInfo(readI18n("rwpp.hud.tooltip.unitOwner"), details)
    }
    val title = if (command === HoldFireAction) readI18n("rwpp.hud.holdFire.enable")
    else command.getTooltipTitle(owner).orEmpty()
    if (statusNotice?.demoBlocked == true) {
        return CommandInfo(title, statusNotice.text)
    }
    val showsPrice = command.actionCategory != SpecialActionCategory.infoOnlyStockpile
    val inlineIcons = LinkedHashMap<String, CommandTooltipInlineIcon>()
    val price = if (showsPrice) command.customPrice?.tooltipCostText(shortages.upfront, inlineIcons) else null
    val streaming = if (showsPrice) command.secondaryPrice?.tooltipCostText(shortages.streaming, inlineIcons) else null
    val text = buildAnnotatedString {
        if (price != null) appendTooltipCost("rwpp.hud.tooltip.cost", price)
        if (streaming != null) appendTooltipCost("rwpp.hud.tooltip.streamingCost", streaming)
        statusNotice?.text?.takeIf(String::isNotBlank)?.let { notice ->
            if (length > 0) append('\n')
            val start = length
            append(notice)
            addStyle(SpanStyle(color = shortageColor), start, length)
        }
        economy?.let { readI18n("rwpp.hud.tooltip.factoryEconomy", it.perMinute, it.factories) }
            ?.takeIf(String::isNotBlank)?.let {
                if (length > 0) append('\n')
                append(it)
            }
        BattleInterface.getSpecialActionQueueTimeText(action, false)
            ?.takeIf(String::isNotBlank)?.let {
                if (length > 0) append('\n')
                append(it)
            }
        owner?.takeIf { command is UnitTypeInfo }?.let { unit ->
            appendUnitInfoStatsRichText(
                unit,
                BattleInterface.getUnitInfoStatsText(unit, false, true, false),
                inlineIcons,
            )
        }
        command.getDisplayDescriptionForUnit(owner)
            ?.takeIf(String::isNotBlank)?.let {
                if (length > 0) append('\n')
                append(it)
            }
    }
    return CommandInfo(title, text, if (inlineIcons.isEmpty()) emptyMap() else inlineIcons)
}

private inline fun CustomPrice.forEachCostAmount(consume: (CustomResource, Double) -> Unit) {
    if (credits > 0) consume(CustomResource.CREDITS, credits.toDouble())
    if (energy > 0) consume(CustomResource.ENERGY, energy.toDouble())
    if (hp > 0) consume(CustomResource.HP, hp.toDouble())
    if (shield > 0) consume(CustomResource.SHIELD, shield.toDouble())
    if (ammo > 0) consume(CustomResource.AMMO, ammo.toDouble())
    if (!customResources.isEmpty) for (value in customResources.values) {
        val entry = value as? StoredResource ?: continue
        if (entry.amount > 0) consume(entry.resource, entry.amount)
    }
}

private fun AnnotatedString.Builder.appendResourceAmountRichText(
    resource: CustomResource,
    amount: Double,
    shortage: Boolean,
    inlineIcons: MutableMap<String, CommandTooltipInlineIcon>,
) {
    val icon = resource.getIconImage()
    val showIcon = icon != null && resource.iconImageUseInText
    if (showIcon) {
        val iconId = "res_${inlineIcons.size}"
        inlineIcons[iconId] = CommandTooltipInlineIcon(icon)
        appendInlineContent(iconId, "\uFFFD")
    }
    val textStart = length
    append(resource.formatAmountWithLabel(amount, false, showIcon))
    val textColor = when {
        shortage -> shortageColor
        resource.displayColorUseInText -> resource.getDisplayColor()?.let(::Color)
        else -> null
    }
    if (textColor != null && length > textStart) {
        addStyle(SpanStyle(color = textColor), textStart, length)
    }
}

internal fun CustomPrice.tooltipCostText(
    shortages: Set<CustomResource>,
    inlineIcons: MutableMap<String, CommandTooltipInlineIcon> = LinkedHashMap(),
): AnnotatedString? = buildAnnotatedString {
    forEachCostAmount { resource, amount ->
        if (length > 0) append(" | ")
        appendResourceAmountRichText(resource, amount, resource in shortages, inlineIcons)
    }
}.takeIf { it.isNotEmpty() }

private fun StoredResources.hasTextIcons(): Boolean {
    if (isEmpty) return false
    for (value in values) {
        val entry = value as? StoredResource ?: continue
        if (entry.amount > 0 && entry.resource.getIconImage() != null && entry.resource.iconImageUseInText) return true
    }
    return false
}

internal fun AnnotatedString.Builder.appendUnitInfoStatsRichText(
    unit: com.corrodinggames.rts.game.units.Unit,
    statsText: String?,
    inlineIcons: MutableMap<String, CommandTooltipInlineIcon>,
) {
    val raw = statsText?.takeIf(String::isNotBlank) ?: return
    if (length > 0) append('\n')
    val stored = runCatching { unit.storedResources }.getOrNull()
    if (stored == null || !stored.hasTextIcons()) {
        append(raw)
        return
    }
    val plainStored = runCatching { stored.getDisplayText(true, true, 10, true, false) }.getOrNull().orEmpty()
    val prefix = when {
        plainStored.isEmpty() -> null
        raw.endsWith("$plainStored\n") -> raw.removeSuffix("$plainStored\n")
        raw.endsWith(plainStored) -> raw.removeSuffix(plainStored)
        else -> null
    }
    if (prefix == null) {
        append(raw)
        return
    }
    append(prefix)
    var rendered = 0
    for (value in stored.values) {
        val entry = value as? StoredResource ?: continue
        if (entry.amount <= 0.0 || rendered >= 10) continue
        if (rendered > 0) append('\n')
        appendResourceAmountRichText(entry.resource, entry.amount, shortage = false, inlineIcons = inlineIcons)
        rendered++
    }
    if (raw.endsWith("$plainStored\n")) append('\n')
}

private fun AnnotatedString.Builder.appendTooltipCost(key: String, cost: AnnotatedString) {
    if (length > 0) append('\n')
    val label = readI18n(key, "\uFFFC")
    append(label.substringBefore('\uFFFC'))
    append(cost)
    append(label.substringAfter('\uFFFC', ""))
}

internal fun commandButtonCaption(label: String, creditsShort: Boolean): AnnotatedString = buildAnnotatedString {
    append(label)
    val priceStart = label.lastIndexOf('\n') + 1
    if (creditsShort && priceStart > 0 && label.getOrNull(priceStart) == '$') {
        addStyle(SpanStyle(color = shortageColor), priceStart, length)
    }
}
internal object CommandPointer {
    var inPanel = false
}

internal object CommandHover {
    val current = mutableStateOf<CommandTooltip?>(null)
    var touchCardBounds = Rect.Zero

    fun touchDown(point: Offset) {
        if (!touchCardBounds.contains(point)) clear()
    }

    fun clearPlacementPreview() {
        if (current.value?.placementPreview == true) clear()
    }

    fun clear() {
        current.value = null
    }
}

/** Hover bookkeeping for the information HUD; kept out of composition state to avoid redraw churn. */
internal class CommandHoverState {
    var frame: CommandFrame? = null
    var target = -2
    var point: Offset? = null
    var mouse = false
}

/** A draw-phase snapshot; native image requests use only buttons currently in the viewport. */
internal class CommandVisibility {
    @Volatile
    var ids: Set<String> = emptySet()
    var hoveredId: String? = null
}

internal class CommandGeometry {
    var frame = CommandFrame()
    var rects: List<HudActionRect> = emptyList()
    var scroll by mutableFloatStateOf(0f)
    var top = 0f
    var width = 0f
    var height = 0f
    var contentHeight = 0f
    var scrollbarHitWidth = 0f
    private var layoutSizes: List<HudActionSize> = emptyList()
    private var layoutRowHeight = 0
    private var layoutGap = 0
    private var layoutScrollbar = 0f

    fun updateLayout(next: CommandFrame, width: Float, height: Float, top: Float, rowHeight: Int, gap: Int, scrollbar: Float) {
        frame = next
        if (this.width == width && this.height == height && this.top == top && layoutRowHeight == rowHeight &&
            layoutGap == gap && layoutScrollbar == scrollbar && layoutSizes.size == next.buttons.size && next.buttons.indices.all {
                layoutSizes[it].heightScale == next.buttons[it].heightScale && layoutSizes[it].columns == next.buttons[it].columns
            }
        ) return
        this.width = width
        this.height = height
        this.top = top
        layoutRowHeight = rowHeight
        layoutGap = gap
        layoutScrollbar = scrollbar
        layoutSizes = next.buttons.map { HudActionSize(it.heightScale, it.columns) }
        val fullWidth = nativeHudActionLayout(width.toInt(), rowHeight, 2, layoutSizes, gap)
        val needsScrollbar = fullWidth.any { it.y + it.height > height - top }
        scrollbarHitWidth = if (needsScrollbar) scrollbar else 0f
        rects = if (needsScrollbar) nativeHudActionLayout(
            (width - scrollbar).roundToInt().coerceAtLeast(1), rowHeight, 2, layoutSizes, gap,
        ) else fullWidth
        contentHeight = (rects.maxOfOrNull { it.y + it.height } ?: 0).toFloat()
    }
    val offset get() = scroll.coerceIn(0f, (contentHeight - (height - top)).coerceAtLeast(0f))
    fun hit(point: Offset): Int? {
        if (point.y !in top..<height) return null
        val y = point.y - top + offset
        return rects.indexOfFirst { point.x >= it.x && point.x < it.x + it.width && y >= it.y && y < it.y + it.height }
            .takeIf { it >= 0 }
    }

    fun moveScroll(delta: Float) {
        scroll = (offset + delta).coerceIn(0f, (contentHeight - (height - top)).coerceAtLeast(0f))
    }

    fun scrollbar(minThumbHeight: Float): CommandScrollbar? {
        val trackHeight = (height - top).coerceAtLeast(0f)
        if (trackHeight <= 0f || contentHeight <= trackHeight) return null
        val thumbHeight = (trackHeight * trackHeight / contentHeight)
            .coerceAtLeast(minThumbHeight.coerceAtMost(trackHeight / 2f))
        val maxOffset = (contentHeight - trackHeight).coerceAtLeast(0f)
        val thumbTravel = (trackHeight - thumbHeight).coerceAtLeast(0f)
        val thumbTop = top + if (maxOffset > 0f) thumbTravel * offset / maxOffset else 0f
        return CommandScrollbar(top, trackHeight, thumbTop, thumbHeight, maxOffset)
    }

    fun scrollbarGrabOffset(point: Offset, minThumbHeight: Float): Float? {
        if (point.x < width - scrollbarHitWidth || hit(point) != null) return null
        val scrollbar = scrollbar(minThumbHeight) ?: return null
        if (point.y < scrollbar.trackTop || point.y > scrollbar.trackTop + scrollbar.trackHeight) return null
        return if (point.y in scrollbar.thumbTop..(scrollbar.thumbTop + scrollbar.thumbHeight)) {
            point.y - scrollbar.thumbTop
        } else scrollbar.thumbHeight / 2f
    }

    fun dragScrollbar(pointerY: Float, grabOffset: Float, minThumbHeight: Float) {
        val scrollbar = scrollbar(minThumbHeight) ?: return
        val travel = (scrollbar.trackHeight - scrollbar.thumbHeight).coerceAtLeast(0f)
        if (travel <= 0f || scrollbar.maxOffset <= 0f) {
            scroll = 0f
            return
        }
        val thumbTop = (pointerY - grabOffset - scrollbar.trackTop).coerceIn(0f, travel)
        scroll = (thumbTop / travel * scrollbar.maxOffset).coerceIn(0f, scrollbar.maxOffset)
    }

    fun visibleIds(): Set<String> = rects.indices.asSequence().filter { index ->
        val rect = rects[index]
        val y = top + rect.y - offset
        y + rect.height > top && y < height
    }.mapNotNull { frame.buttons.getOrNull(it)?.identity }.toSet()
}

internal data class CommandScrollbar(
    val trackTop: Float,
    val trackHeight: Float,
    val thumbTop: Float,
    val thumbHeight: Float,
    val maxOffset: Float,
)

private class HudActionCallbacks(
    val action: SpecialAction,
    val primary: com.corrodinggames.rts.game.units.Unit?,
    val primaryType: com.corrodinggames.rts.game.units.UnitTypeInterface?,
    val selection: List<com.corrodinggames.rts.game.units.Unit>,
    val identity: String,
    val source: () -> com.corrodinggames.rts.game.units.Unit?,
    val activate: (Boolean) -> Unit,
    val activateSalvo: (Boolean) -> Unit,
) {
    val salvoIdentity = "$identity:salvo"
    val layoutButton = CommandButton(
        label = "", heightScale = action.buttonWidthScale, columns = action.buttonColumnSpan,
        enabled = false, identity = identity, activate = activate, showInfo = false,
        opensBuildingPlacement = action.actionType == ActionType.placeBuilding,
    )
    val salvoLayoutButton = layoutButton.copy(identity = salvoIdentity, activate = activateSalvo)
    private var cachedPrice = Int.MIN_VALUE
    private var cachedLabel = ""
    private var cachedDisplayName: String? = null
    private var cachedTooltipTitle: String? = null
    private var lastNameSampleAtNanos = Long.MIN_VALUE
    var glyph: HudActionGlyph? = null
        private set

    fun label(price: Int, nowNanos: Long): String {
        val priceChanged = price != cachedPrice
        val isEditorToggle = action is com.corrodinggames.rts.game.units.actions.EditorActionButton
        val sampleDue = isEditorToggle || hudActionLabelSampleDue(lastNameSampleAtNanos, nowNanos)
        if (priceChanged || sampleDue) {
            val owner = source()
            val displayName = if (action.actionType == ActionType.infoOnly) action.displayNameWithCount
            else hudActionLabelForUnit(action, owner)
            val tooltipTitle = if (action.actionType == ActionType.placeBuilding) ""
            else owner?.let { action.getTooltipTitle(it) }.orEmpty()
            if (displayName != cachedDisplayName || tooltipTitle != cachedTooltipTitle) {
                cachedDisplayName = displayName
                cachedTooltipTitle = tooltipTitle
                glyph = action.aeroCommandGlyph(displayName, tooltipTitle)
            }
            cachedPrice = price
            cachedLabel = displayName + if (price > 0) $$"\n$$${price}" else ""
            if (sampleDue) lastNameSampleAtNanos = nowNanos
        }
        return cachedLabel
    }
}

internal fun hudActionLabelSampleDue(lastSampleAtNanos: Long, nowNanos: Long): Boolean =
    lastSampleAtNanos == Long.MIN_VALUE || nowNanos - lastSampleAtNanos >= 250_000_000L

internal fun mayReuseCommandButton(callbacksReplaced: Boolean, visualsMatch: Boolean): Boolean =
    !callbacksReplaced && visualsMatch

/** Reuses callbacks and buttons privately, publishing a detached read-only list only on change. */
private class CommandButtonFrameBuilder {
    private val callbacks = ArrayList<HudActionCallbacks>()
    private val buttonScratch = ArrayList<CommandButton>()
    private var published: List<CommandButton> = emptyList()
    private val economy = FactoryEconomySampler()
    private var hotkeyActions: List<SpecialAction>? = null
    private var hotkeySelection: List<com.corrodinggames.rts.game.units.Unit>? = null
    private var nextHotkeyRefresh = 0L
    private var nextVisualRefresh = 0L
    private var visibleActions: Set<String>? = null
    private var queuePanelIdentity: String? = null
    private var hotkeys: List<CommandHotkey> = emptyList()

    fun pollHotkeys(engine: GameEngine, selection: List<com.corrodinggames.rts.game.units.Unit>,
                    actions: List<SpecialAction>, now: Long) {
        if (hotkeyActions !== actions || hotkeySelection !== selection || now >= nextHotkeyRefresh) {
            hotkeys = commandHotkeys(engine, actions)
            hotkeyActions = actions
            hotkeySelection = selection
            nextHotkeyRefresh = now + 100_000_000L
        }
        activateCommandHotkeys(hotkeys, actions, selection)
    }

    fun visualsDue(now: Long, selectionSize: Int, changed: Boolean, visibleIds: Set<String>, queueIdentity: String?): Boolean {
        if (!changed && now < nextVisualRefresh && visibleActions == visibleIds && queuePanelIdentity == queueIdentity) {
            return false
        }
        nextVisualRefresh = now + if (selectionSize >= 80) 83_333_333L else 33_333_333L
        visibleActions = visibleIds
        queuePanelIdentity = queueIdentity
        return true
    }

    fun build(
        engine: GameEngine,
        primary: com.corrodinggames.rts.game.units.Unit?,
        selection: List<com.corrodinggames.rts.game.units.Unit>,
        actions: List<SpecialAction>,
        touch: Boolean,
        productionSelection: HudProductionSelection,
        visibility: CommandVisibility,
        displayedImages: MutableMap<String, ImageBitmap>,
    ): List<CommandButton> {
        while (callbacks.size > actions.size) callbacks.removeAt(callbacks.lastIndex)
        buttonScratch.clear()
        val nowNanos = System.nanoTime()
        val showEconomy = io.github.rwpp.logic.GameVisualSettings.get()?.showFactoryEconomy ?: true
        economy.beginFrame(if (showEconomy) primary else null, nowNanos)
        val primaryType = primary?.unitTypeInterface
        val visibleIds = visibility.ids
        val productionId = productionSelection.identity
        val allowSalvo = !engine.replayEngine.isPlayingReplay && !isAeroLiveObserver(engine)
        val roomRules = hudRoomRules()
        for (index in actions.indices) {
            val action = actions[index]
            var callbacksForAction = callbacks.getOrNull(index)
            var callbacksReplaced = false
            if (callbacksForAction == null || callbacksForAction.action !== action ||
                callbacksForAction.primary !== primary || callbacksForAction.primaryType !== primaryType ||
                callbacksForAction.selection !== selection
            ) {
                val created = createCallbacks(action, primary, selection, touch, productionSelection)
                callbacksForAction = created
                callbacksReplaced = true
                if (index < callbacks.size) callbacks[index] = created else callbacks.add(created)
            }
            val actionCallbacks = callbacksForAction

            val identity = actionCallbacks.identity
            val showSalvo = allowSalvo && TargetedSalvo.supports(engine.interfaceEngine, action, selection)
            val visible = identity in visibleIds || showSalvo && actionCallbacks.salvoIdentity in visibleIds
            if (!visible && identity != productionId) {
                buttonScratch.add(actionCallbacks.layoutButton)
                if (showSalvo) buttonScratch.add(actionCallbacks.salvoLayoutButton)
                continue
            }
            // Native resolves permission and affordability across the whole selection. Asking only
            // the primary unit disables an upgrade that another selected unit can perform, which is
            // why a mixed level selection could not upgrade from the mouse but still did from keys.
            val unlocked = hudActionUnlockedForSelection(action, selection)
            val available = hudActionAvailableNow(engine, action, unlocked)
            val queued = if (action.actionType == ActionType.placeBuilding) 0
            else selection.sumOf { hudActionCountForUnit(action, it, true) }
            val pending = OverflowProductionQueue.pendingCount(action, selection)
            val holdFire = if (action === HoldFireAction) HoldFireAction.state(engine, selection) else null
            val restricted = isHudActionRestricted(action, roomRules, holdFire)
            val label = if (action === HoldFireAction) HoldFireAction.buttonLabel(holdFire)
            else actionCallbacks.label(action.priceValue, nowNanos)
            val glyph = actionCallbacks.glyph
            val owner = actionCallbacks.source()
            val shortages = hudActionCostShortages(action, owner)
            val image = if (owner != null && glyph == null && visible) {
                ActionImages.load(action, owner, visible = true)?.also { displayedImages[identity] = it }
                    ?: displayedImages[identity]
            } else null
            val queuePanel = !restricted && hudUsesTouchQueuePanel(
                touch, action.actionType, action.hasPersistentTooltip(),
                touch && hudActionQueueEntry(action, selection),
            )
            val canAdd = !restricted && OverflowProductionQueue.canAdd(action, selection, available, unlocked)
            val enabled = !restricted && (canAdd || pending > 0 || queuePanel && queued > 0 ||
                    action.actionType == ActionType.placeBuilding && unlocked)
            val nativeProgress = hudActionProgressForSelection(action, selection)
            val progress = nativeProgress.coerceIn(0f, 1f)
            val cooldown = hudActionCooldownForSelection(action, nativeProgress)
            val showInfo = action.actionType != ActionType.infoOnly || action is UnitTypeInfo || action is UnitInfoBox
            val clickSound = if (queuePanel || usesNativeActionFeedback(action.actionType)) null else io.github.rwpp.sound.Sounds.select
            val dimmed = restricted || !available || action.isDimmedInActionBar
            // renderActionBar paints the surface from isSpecialActionUsableBySelection and only the
            // border pulse from isSpecialActionUsable. Using the pulse as "usable" turned every
            // unaffordable action red.
            val usable = hudActionAffordableForSelection(action, selection)
            // Only visible, undimmed actions can show the native blinking hint.
            val flash = visible && !restricted && !dimmed &&
                    runCatching { engine.interfaceEngine.isSpecialActionUsable(action) }.getOrDefault(false)
            val category = action.actionCategory
            val salvoActive = TargetedSalvo.isActive(engine.interfaceEngine, action)
            val active = holdFire == HoldFireState.ON ||
                    engine.interfaceEngine.activeSpecialAction === action && !salvoActive
            val demoBlocked = BattleInterface.isSpecialActionDemoBlocked(action)
            // Lock reasons and cooldown text only appear in tooltips and the touch queue.
            // Keep sampling the hovered button so an open tooltip tracks native changes.
            val trackNotice = touch || visibility.hoveredId == identity ||
                    showSalvo && visibility.hoveredId == actionCallbacks.salvoIdentity
            val statusNotice = if (trackNotice) hudActionStatusNotice(
                action, owner, selection, usable = usable, demoBlocked = demoBlocked,
            ) else null
            val techLevel = action.unitType?.techLevel ?: action.techLevel
            val economyValue = economy.sample(action)
            fun resolveInfo(): CommandInfo {
                // Pointer entry can precede the next native update.
                val notice = statusNotice ?: if (!touch && (!usable || demoBlocked)) {
                    hudActionStatusNotice(action, owner, selection, usable, demoBlocked)
                } else null
                return hudActionInfo(action, owner, shortages, economyValue, notice)
            }
            val old = published.getOrNull(buttonScratch.size)
            val hotkey = hotkeys.getOrNull(index)?.button?.getBindingLabel()
                ?.takeUnless { it.substringAfterLast('+').equals("UNKNOWN", ignoreCase = true) }.orEmpty()
            buttonScratch.add(
                if (old != null && mayReuseCommandButton(
                        callbacksReplaced,
                        sameCommandButtonVisuals(
                            old, label, action.buttonWidthScale, action.buttonColumnSpan, enabled, progress, queued,
                            image, showInfo, glyph, canAdd, clickSound, identity, dimmed, hotkey,
                            category, techLevel, usable, flash, active, demoBlocked, cooldown, pending,
                            action.actionType == ActionType.placeBuilding, queuePanel, economyValue, shortages,
                            statusNotice, restricted,
                        ),
                    )
                ) old else CommandButton(
                    label = label,
                    heightScale = action.buttonWidthScale,
                    columns = action.buttonColumnSpan,
                    enabled = enabled,
                    progress = progress,
                    cooldown = cooldown,
                    queued = queued,
                    image = image,
                    info = { resolveInfo() },
                    activate = actionCallbacks.activate,
                    showInfo = showInfo,
                    glyph = glyph,
                    canAdd = canAdd,
                    identity = identity,
                    clickSound = clickSound,
                    dimmed = dimmed,
                    hotkey = hotkey,
                    category = category,
                    techLevel = techLevel,
                    usable = usable,
                    flash = flash,
                    active = active,
                    demoBlocked = demoBlocked,
                    pendingProduction = pending,
                    opensBuildingPlacement = action.actionType == ActionType.placeBuilding,
                    opensTouchQueue = queuePanel,
                    economy = economyValue,
                    shortages = shortages,
                    statusNotice = statusNotice,
                    restricted = restricted,
                )
            )
            if (showSalvo) {
                val salvoLabel = readI18n("rwpp.hud.targetedSalvo", label)
                val salvo = buttonScratch.last().copy(
                    label = salvoLabel,
                    identity = actionCallbacks.salvoIdentity,
                    hotkey = "",
                    info = {
                        val details = resolveInfo()
                        details.copy(title = readI18n("rwpp.hud.targetedSalvo", details.title))
                    },
                    activate = actionCallbacks.activateSalvo,
                    active = salvoActive,
                    opensTouchQueue = false,
                )
                val previous = published.getOrNull(buttonScratch.size)
                buttonScratch.add(if (previous == salvo) previous else salvo)
            }
        }
        if (published.size == buttonScratch.size && published.indices.all { published[it] === buttonScratch[it] }) {
            return published
        }
        // Never expose the mutable scratch list to Compose; this copy is immutable by ownership.
        published = ArrayList(buttonScratch)
        return published
    }

    private fun createCallbacks(
        action: SpecialAction,
        primary: com.corrodinggames.rts.game.units.Unit?,
        selection: List<com.corrodinggames.rts.game.units.Unit>,
        touch: Boolean,
        productionSelection: HudProductionSelection,
    ): HudActionCallbacks {
        val identity = "${System.identityHashCode(primary)}:${action.actionIdString}"
        val source by lazy(LazyThreadSafetyMode.NONE) {
            when (action) {
                is UnitTypeInfo -> selection.firstOrNull { it.unitTypeInterface === action.unitType }
                is UnitInfoBox -> selection.firstOrNull { it is OrderableUnit } ?: primary
                is IndirectedAction -> action.targetUnit
                else -> selection.firstOrNull {
                    runCatching { it.getSpecialAction(action.storedActionId) === action }.getOrDefault(false)
                }
                    ?: primary
            }
        }
        val activate: (Boolean) -> Unit = { remove ->
            val queuePanel = hudUsesTouchQueuePanel(
                touch, action.actionType, action.hasPersistentTooltip(),
                touch && hudActionQueueEntry(action, selection),
            )
            if (!remove && queuePanel) {
                val repeat = productionSelection.tap(identity)
                if (repeat) executeHudAction(action, selection, false)
                else io.github.rwpp.sound.Sounds.playSound(io.github.rwpp.sound.Sounds.openPopup)
            } else {
                productionSelection.clear()
                executeHudAction(action, selection, remove)
            }
        }
        val activateSalvo: (Boolean) -> Unit = { remove ->
            if (!remove) {
                productionSelection.clear()
                executeHudAction(action, selection, remove = false, salvo = true)
            }
        }
        return HudActionCallbacks(
            action, primary, primary?.unitTypeInterface, selection, identity, { source }, activate, activateSalvo,
        )
    }
}

private fun hudActionAvailableNow(
    engine: GameEngine,
    action: SpecialAction,
    unlocked: Boolean,
): Boolean = action.actionType == ActionType.infoOnly ||
        unlocked && hudActionAvailable(action) {
    engine.interfaceEngine.isSpecialActionAvailable(action, false)
}

/**
 * Native decides the queue panel from a per-unit count. Asking the button's own action about a
 * foreign unit is what crashed on a modded selection, so only owners resolving that action answer.
 */
private fun hudActionQueueEntry(
    action: SpecialAction,
    selection: List<com.corrodinggames.rts.game.units.Unit>,
): Boolean = io.github.rwpp.game.hud.hudActionHasQueueEntry(action, selection)

private fun sameCommandButtonVisuals(
    button: CommandButton,
    label: String,
    heightScale: Float,
    columns: Int,
    enabled: Boolean,
    progress: Float,
    queued: Int,
    image: ImageBitmap?,
    showInfo: Boolean,
    glyph: HudActionGlyph?,
    canAdd: Boolean,
    clickSound: io.github.rwpp.api.game.audio.GameSound?,
    identity: String,
    dimmed: Boolean,
    hotkey: String,
    category: SpecialActionCategory,
    techLevel: Int,
    usable: Boolean,
    flash: Boolean,
    active: Boolean,
    demoBlocked: Boolean,
    cooldown: Float,
    pendingProduction: Int,
    opensBuildingPlacement: Boolean,
    opensTouchQueue: Boolean,
    economy: FactoryEconomy?,
    shortages: CommandCostShortages,
    statusNotice: HudActionStatusNotice?,
    restricted: Boolean,
): Boolean = button.label == label && button.heightScale == heightScale && button.columns == columns &&
        button.enabled == enabled && button.progress == progress && button.cooldown == cooldown && button.queued == queued && button.image === image &&
        button.showInfo == showInfo && button.glyph == glyph && button.canAdd == canAdd &&
        button.clickSound === clickSound && button.identity == identity && button.dimmed == dimmed &&
        button.hotkey == hotkey && button.category == category && button.techLevel == techLevel &&
        button.usable == usable && button.flash == flash && button.active == active &&
        button.demoBlocked == demoBlocked && button.pendingProduction == pendingProduction &&
        button.opensBuildingPlacement == opensBuildingPlacement && button.opensTouchQueue == opensTouchQueue &&
        button.economy == economy && button.shortages == shortages && button.statusNotice == statusNotice &&
        button.restricted == restricted

private data class CommandHotkey(
    val button: InputControllerButton?,
    val nativeHandled: Boolean,
)

/**
 * The native action bar binds the first ten ordinary actions (custom actions and
 * building placements included) to InputController.unitActionButtons. Aero draws
 * its own buttons, so it has to ask the same resolver for the label it would have
 * printed above each key. The counter is reset by the native renderer each frame.
 */
private fun commandHotkeys(engine: GameEngine, actions: List<SpecialAction>): List<CommandHotkey> {
    if (actions.isEmpty() || !GameEngine.isDesktopVersion()) return emptyList()
    return try {
        val battle = engine.interfaceEngine.battleInterface
        val input = engine.inputController
        // InterfaceEngine.update consumes these dedicated buttons itself. Reclaim and
        // rally have no such consumer, so they rely on the replacement action bar.
        val nativeHandled = listOf(
            input.attackMoveButton, input.guardUnitButton, input.patrolButton,
            input.stopButton, input.pingMapButton, input.saveGameButton,
        )
        val allActions = ArrayList(actions)
        battle.resetActionButtonSlots()
        actions.mapIndexed { index, action ->
            val button = if (action === HoldFireAction) NativeGameHotkeys.holdFireBinding(input)
            else runCatching {
                battle.getHotkeyForSpecialAction(action, index, allActions)
            }.getOrNull()
            CommandHotkey(
                button = button,
                nativeHandled = action === HoldFireAction || nativeHandled.any { it === button },
            )
        }
    } catch (_: Throwable) {
        emptyList()
    }
}

/**
 * Native keyboard activation lives inside BattleInterface.renderActionBar, which
 * Aero cancels. Reclaim, rally and custom action buttons have no consumer outside
 * that method, so they must be polled here even though they never occupy one of
 * the ten unitActionButtons slots. Buttons already handled by InterfaceEngine.update
 * are excluded to avoid running the action twice.
 */
private fun activateCommandHotkeys(
    hotkeys: List<CommandHotkey>,
    actions: List<SpecialAction>,
    selection: List<com.corrodinggames.rts.game.units.Unit>,
) {
    if (hotkeys.isEmpty() || !NativeHudVisibility.hidden || !GameEngine.isDesktopVersion()) return
    if (GameUiPauseState.blocked || isShowSendMessageDialog || UI.showPlayerList) return
    val pressed = ArrayList<SpecialAction>(1)
    for (index in hotkeys.indices) {
        val hotkey = hotkeys[index]
        if (index >= actions.size || hotkey.nativeHandled) continue
        if (hotkey.button?.isPressed() == true) pressed += actions[index]
    }
    pressed.forEach { executeHudAction(it, selection) }
}

/** One stable layout node. Selection changes alter pixels and hit targets, never a button-node tree. */
@Composable
internal fun CommandSurface(
    frame: State<CommandFrame>, modifier: Modifier = Modifier, editing: Boolean = false,
    visibility: CommandVisibility? = null,
    plannerOwnsBlank: () -> Boolean = io.github.rwpp.game.building.BuildingPlanningController::wantsDesktopMouse,
    placementActive: () -> Boolean = { false },
    touch: Boolean = false,
    productionSelection: HudProductionSelection? = null,
    visible: Boolean = true,
    buttonHeightScale: Float = 1f,
) {
    val geometry = remember(visible) { CommandGeometry() }
    // Keep visible captions and shortcuts together even on densely packed mod action grids.
    val text = rememberTextMeasurer(cacheSize = 128)
    val colors = MaterialTheme.colorScheme
    val themeStyle = LocalRwppThemeStyle.current
    val themeClock = LocalRwppThemeClock.current
    val themeAnimations = AeroUiSettings.animationsEnabled
    val unavailableImageFilter = remember {
        ColorFilter.colorMatrix(
            ColorMatrix().apply { setToSaturation(0f) }
        )
    }
    var anchor by remember { mutableStateOf(Rect.Zero) }
    val consoleCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    var pressed by remember { mutableStateOf(false) }
    var pressedIndex by remember { mutableIntStateOf(-1) }
    val animations =
        runCatching { io.github.rwpp.appKoin.get<io.github.rwpp.config.Settings>().hudAnimations }.getOrDefault(true)
    var hoveredIndex by remember { mutableIntStateOf(-1) }
    val minimumThumb = if (touch) 32.dp else 18.dp
    val scrollbarWidth = if (touch) 26.dp else 12.dp
    val hoverState = remember(visible) { CommandHoverState() }

    fun tooltip(point: Offset, info: CommandInfo, placementPreview: Boolean = false): CommandTooltip {
        val y = consoleCoordinates[0]?.takeIf { it.isAttached }?.localToRoot(point)?.y
        return CommandTooltip(anchor, info.title, info.text, y, placementPreview, info.inlineIcons)
    }

    fun hasSelectionInfo(point: Offset): Boolean =
        geometry.frame.count > 0 && point.y in 0f..<geometry.top && point.x in 0f..<geometry.width

    /**
     * Only action buttons and the unit title strip have hover information.
     */
    fun showHoverInfo(point: Offset, force: Boolean = false) {
        if (placementActive()) {
            visibility?.hoveredId = null
            hoverState.frame = null
            CommandHover.clear()
            return
        }
        val currentFrame = frame.value
        val index = geometry.hit(point)
        val button = index?.let(currentFrame.buttons::getOrNull)
        val target = when {
            button?.opensTouchQueue == true && button.identity == HudQueuePopupTouch.selectedIdentity -> -2
            index != null && button?.showInfo == true -> index
            index == null && hasSelectionInfo(point) -> -1
            else -> -2
        }
        if (!force && target == hoverState.target && currentFrame === hoverState.frame) return
        visibility?.hoveredId = if (target >= 0) button?.identity else null
        hoverState.frame = currentFrame
        hoverState.target = target
        hoverState.point = point
        CommandHover.current.value = when {
            target >= 0 -> tooltip(point, currentFrame.buttons[target].info())
            target == -1 -> tooltip(point, currentFrame.info())
            else -> null
        }
    }

    /** An external dismissal must not leave the cache claiming the panel is still shown. */
    fun invalidateHoverInfo() {
        visibility?.hoveredId = null
        hoverState.frame = null
        hoverState.target = -2
    }

    fun leaveHoverInfo() {
        invalidateHoverInfo()
        hoverState.point = null
        hoverState.mouse = false
        CommandHover.clear()
    }

    // A selection change replaces the frame while the pointer rests on the panel.
    LaunchedEffect(visible) {
        if (!visible) {
            pressed = false
            pressedIndex = -1
            hoveredIndex = -1
            return@LaunchedEffect
        }
        snapshotFlow { frame.value }.collect {
            val point = hoverState.point
            if (hoverState.mouse && point != null) showHoverInfo(point, force = true)
        }
    }

    val buttonScale by androidx.compose.animation.core.animateFloatAsState(
        if (pressed) 0.96f else if (hoveredIndex >= 0) 1.02f else 1f,
        if (animations) androidx.compose.animation.core.spring(
            dampingRatio = 0.6f,
            stiffness = 800f
        ) else androidx.compose.animation.core.snap()
    )
    val feedback by androidx.compose.animation.core.animateFloatAsState(
        if (pressed) 0.35f else if (hoveredIndex >= 0) 0.2f else 0f,
        androidx.compose.animation.core.tween(if (animations) 150 else 0)
    )
    // Native pulses the border of a usable action with abs(cos(t)); only mount the infinite
    // transition when a visible action actually flashes so idle gameplay never keeps Compose's
    // frame clock awake at 60Hz.
    val hasFlashingButton by remember(frame) {
        derivedStateOf { frame.value.buttons.any { it.flash && !it.restricted && !it.dimmed } }
    }
    val staticPulseState = remember { mutableFloatStateOf(0f) }
    val borderPulseState: State<Float> = if (visible && animations && hasFlashingButton) {
        val borderPulse = rememberInfiniteTransition(label = "actionBorder")
        borderPulse.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = androidx.compose.animation.core.tween(
                    1000,
                    easing = androidx.compose.animation.core.LinearEasing
                ),
                repeatMode = androidx.compose.animation.core.RepeatMode.Restart,
            ),
            label = "actionBorderPulse",
        )
    } else {
        staticPulseState
    }
    DisposableEffect(productionSelection, visible) {
        onDispose {
            visibility?.ids = emptySet()
            visibility?.hoveredId = null
            CommandHover.clear()
            CommandPointer.inPanel = false
            if (productionSelection != null) HudQueuePopupTouch.dismiss(productionSelection)
        }
    }
    // Keep the text cache and animation state mounted across desktop deselection.
    if (!visible) return
    // A moving minimap viewport must not invalidate the command grid's drawing instructions.
    Canvas(modifier.graphicsLayer().onGloballyPositioned {
        consoleCoordinates[0] = it
        anchor = it.boundsInRoot()
    }
        .pointerInput(editing, minimumThumb, productionSelection) {
            CommandPointer.inPanel = false
            if (editing) return@pointerInput
            awaitPointerEventScope {
                var down: Offset? = null
                var last: Offset? = null
                var dragged = false
                var secondary = false
                var previewedQueue = false
                var pressedIdentity: String? = null
                var passThroughGesture = false
                var scrollbarPointer: PointerId? = null
                var scrollbarGrabOffset = 0f
                val minimumThumbHeight = minimumThumb.toPx()
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = scrollbarPointer
                    if (pointer != null) {
                        val drag = event.changes.firstOrNull { it.id == pointer }
                        if (drag != null) {
                            geometry.dragScrollbar(drag.position.y, scrollbarGrabOffset, minimumThumbHeight)
                            drag.consume()
                            if (!drag.pressed) scrollbarPointer = null
                            continue
                        }
                        scrollbarPointer = null
                    }
                    val change = event.changes.firstOrNull() ?: continue
                    val point = change.position
                    if (passThroughGesture && event.type == PointerEventType.Move) continue
                    if (passThroughGesture && event.type == PointerEventType.Release) {
                        passThroughGesture = false
                        continue
                    }
                    when (event.type) {
                        PointerEventType.Press -> {
                            val actionIndex = geometry.hit(point)
                            val button = actionIndex?.let(geometry.frame.buttons::getOrNull)
                            pressedIdentity = button?.identity
                            val touchPress = change.type != PointerType.Mouse
                            secondary = isHudSecondaryPress(event)
                            previewedQueue = false
                            val grabOffset =
                                if (!secondary && actionIndex == null) {
                                    geometry.scrollbarGrabOffset(point, minimumThumbHeight)
                                } else null
                            passThroughGesture = actionIndex == null && grabOffset == null && plannerOwnsBlank() &&
                                !(touchPress && hasSelectionInfo(point))
                            if (passThroughGesture) {
                                // The blank press belongs to the building planner, but an open queue
                                // panel must still collapse: every click outside the console clears it.
                                HudQueuePopupTouch.dismiss()
                                down = null; last = null; pressed = false; pressedIndex = -1
                                CommandHover.current.value = null
                                invalidateHoverInfo()
                                CommandPointer.inPanel = false
                                continue
                            }
                            if (grabOffset != null) {
                                scrollbarPointer = change.id
                                scrollbarGrabOffset = grabOffset
                                dragged = true
                                pressed = false
                                pressedIndex = -1
                                down = null; last = null
                                HudQueuePopupTouch.dismiss()
                                CommandHover.current.value = null
                                invalidateHoverInfo()
                                geometry.dragScrollbar(point.y, grabOffset, minimumThumbHeight)
                            } else {
                                down = point; last = point; dragged = false
                                pressedIndex = actionIndex ?: -1; pressed = true
                                if (button?.identity != HudQueuePopupTouch.selectedIdentity) HudQueuePopupTouch.dismiss()
                                if (touchPress) {
                                    hoverState.mouse = false
                                    invalidateHoverInfo()
                                    if (secondary || button?.opensTouchQueue == true) {
                                        CommandHover.clear()
                                        if (!secondary && button != null && productionSelection != null &&
                                            productionSelection.identity != button.identity
                                        ) {
                                            HudQueuePopupTouch.open(productionSelection, button.identity) { windowPoint ->
                                                val console = consoleCoordinates[0]?.takeIf { it.isAttached }
                                                console?.windowToLocal(windowPoint)?.let(geometry::hit)
                                                    ?.let { geometry.frame.buttons.getOrNull(it)?.identity }
                                            }
                                            previewedQueue = true
                                        }
                                    } else {
                                        val info = when {
                                            button?.showInfo == true -> button.info()
                                            hasSelectionInfo(point) -> geometry.frame.info()
                                            else -> null
                                        }
                                        CommandHover.current.value = info?.let {
                                            tooltip(point, it, button?.opensBuildingPlacement == true && button.enabled)
                                        }
                                    }
                                } else if (pressedIndex < 0 && !hoverState.mouse) {
                                    CommandHover.current.value = null
                                    invalidateHoverInfo()
                                }
                            }
                            change.consume()
                        }

                        PointerEventType.Move -> {
                            if (down != null) {
                                if (!dragged && (point - down).getDistance() > viewConfiguration.touchSlop) {
                                    dragged = true
                                    HudQueuePopupTouch.dismiss()
                                    CommandHover.current.value = null
                                    invalidateHoverInfo()
                                }
                                if (dragged) geometry.moveScroll((last?.y ?: point.y) - point.y)
                                last = point; change.consume()
                            } else {
                                hoveredIndex = geometry.hit(point) ?: -1; CommandPointer.inPanel = true
                                if (change.type == PointerType.Mouse) {
                                    hoverState.mouse = true
                                    showHoverInfo(point)
                                }
                            }
                        }

                        PointerEventType.Release -> {
                            val touchRelease = change.type != PointerType.Mouse
                            val actionIndex = geometry.hit(point)
                            val button = actionIndex?.let(geometry.frame.buttons::getOrNull)
                            val sameTarget = down != null && !dragged && !change.isConsumed &&
                                actionIndex == pressedIndex.takeIf { it >= 0 } && button?.identity == pressedIdentity
                            var openingPlacement = false
                            var openingQueue = false
                            if (sameTarget && button != null) {
                                openingPlacement = !secondary && button.enabled && button.opensBuildingPlacement
                                openingQueue = !secondary && button.opensTouchQueue
                                if ((!touchRelease && openingPlacement) || openingQueue) {
                                    CommandHover.clear()
                                    invalidateHoverInfo()
                                }
                                if (previewedQueue) {
                                    io.github.rwpp.sound.Sounds.playSound(io.github.rwpp.sound.Sounds.openPopup)
                                } else if (!button.restricted && (button.enabled || secondary || openingQueue)) {
                                    button.clickSound?.let { sound ->
                                        io.github.rwpp.sound.Sounds.playSound(if (secondary) io.github.rwpp.sound.Sounds.cancel else sound)
                                    }
                                    button.activate(secondary)
                                }
                            }
                            if (touchRelease && down != null && (!sameTarget || actionIndex == null && !hasSelectionInfo(point))) {
                                if (previewedQueue) HudQueuePopupTouch.dismiss()
                                CommandHover.clear()
                            }
                            if (!touchRelease && !dragged && !openingPlacement && !openingQueue) {
                                showHoverInfo(point, force = true)
                            }
                            pressed = false
                            down = null; last = null; change.consume()
                        }

                        PointerEventType.Scroll -> {
                            HudQueuePopupTouch.dismiss()
                            val delta = event.changes.sumOf { it.scrollDelta.y.toDouble() }.toFloat()
                            geometry.moveScroll(delta * 32.dp.toPx())
                            CommandHover.current.value = null
                            invalidateHoverInfo()
                            event.changes.forEach { it.consume() }
                        }

                        // Compose turns the first hover Move into Enter; the information HUD must
                        // open on that first event as well, otherwise it still needs a click.
                        PointerEventType.Enter -> {
                            CommandPointer.inPanel = true
                            if (change.type == PointerType.Mouse) {
                                hoverState.mouse = true
                                showHoverInfo(point)
                            }
                        }

                        PointerEventType.Exit -> {
                            hoveredIndex = -1; CommandPointer.inPanel = false
                            if (change.type == PointerType.Mouse) leaveHoverInfo()
                        }
                    }
                }
            }
        }) {
        val snapshot = frame.value
        val themeAnimatedNow = animations && themeAnimations
        val themeTimeSeconds = if (themeAnimatedNow && (themeStyle.panel.animated || themeStyle.button.animated || themeStyle.scrollbar.animated)) {
            themeClock.timeSeconds
        } else 0f
        val panelStyle = themeStyle.panel
        val buttonStyle = themeStyle.button
        val scrollbarStyle = themeStyle.scrollbar
        val hasCustomPanelTheme = panelStyle.backgroundPainter != null || panelStyle.foregroundPainter != null || panelStyle.borderBrush != null
        val hasCustomButtonTheme = buttonStyle.buttonBackgroundPainter != null || buttonStyle.foregroundOverlayPainter != null
        val hasCustomScrollbarTheme = scrollbarStyle.trackPainter != null || scrollbarStyle.thumbPainter != null
        val effectiveScrollbarWidth = if (!touch && hasCustomScrollbarTheme) maxOf(scrollbarWidth.toPx(), 10.dp.toPx()) else scrollbarWidth.toPx()
        geometry.updateLayout(snapshot, size.width, size.height, 4.dp.toPx(), (64.dp * buttonHeightScale).roundToPx(), 4.dp.roundToPx(), effectiveScrollbarWidth)
        visibility?.ids = geometry.visibleIds()

        fun outlinePath(shape: Shape, origin: Offset, extent: Size): Path {
            val outline = shape.createOutline(extent, layoutDirection, this)
            return Path().apply {
                when (outline) {
                    is Outline.Generic -> addPath(outline.path, origin)
                    is Outline.Rounded -> addRoundRect(
                        androidx.compose.ui.geometry.RoundRect(
                            left = origin.x + outline.roundRect.left,
                            top = origin.y + outline.roundRect.top,
                            right = origin.x + outline.roundRect.right,
                            bottom = origin.y + outline.roundRect.bottom,
                            topLeftCornerRadius = outline.roundRect.topLeftCornerRadius,
                            topRightCornerRadius = outline.roundRect.topRightCornerRadius,
                            bottomRightCornerRadius = outline.roundRect.bottomRightCornerRadius,
                            bottomLeftCornerRadius = outline.roundRect.bottomLeftCornerRadius,
                        )
                    )
                    is Outline.Rectangle -> addRect(outline.rect.translate(origin))
                }
            }
        }

        fun withBoundedRegion(origin: Offset, extent: Size, block: DrawScope.() -> Unit) {
            if (extent.width <= 0f || extent.height <= 0f) return
            val prevSize = drawContext.size
            drawContext.canvas.save()
            drawContext.canvas.translate(origin.x, origin.y)
            drawContext.size = extent
            try {
                block()
            } finally {
                drawContext.size = prevSize
                drawContext.canvas.restore()
            }
        }

        val consolePath = outlinePath(themeStyle.shapes.panel, Offset.Zero, size)
        val panelTopAlpha = hudPanelAlpha(panelStyle.topAlpha)
        val panelBottomAlpha = hudPanelAlpha(panelStyle.bottomAlpha)
        val panelDrawCtx = ThemePanelDrawContext(
            borderColor = colors.primary,
            accentColor = colors.primary,
            secondaryColor = colors.secondary,
            tertiaryColor = colors.tertiary,
            surfaceColor = colors.surface,
            alpha = panelBottomAlpha,
            timeSeconds = if (panelStyle.animated && themeAnimatedNow) themeTimeSeconds else 0f,
            animationsEnabled = themeAnimatedNow,
        )
        clipPath(consolePath) {
            drawRect(
                Brush.verticalGradient(
                    listOf(
                        (panelStyle.surfaceTopColor ?: colors.surfaceContainerHigh).copy(alpha = panelTopAlpha),
                        (panelStyle.surfaceBottomColor ?: colors.surfaceContainerLowest).copy(alpha = panelBottomAlpha),
                    ),
                    startY = 0f,
                    endY = size.height,
                )
            )
            panelStyle.backgroundPainter?.invoke(this, panelDrawCtx)
        }
        val panelBorderBrush = panelStyle.borderBrush?.invoke(colors.primary)
        val panelStroke = Stroke(panelStyle.borderWidth.toPx())
        if (panelBorderBrush != null) {
            drawPath(consolePath, panelBorderBrush, style = panelStroke)
        } else {
            drawPath(consolePath, colors.primary.copy(alpha = 0.42f), style = panelStroke)
        }
        if (!hasCustomPanelTheme) {
            val cut = minOf(8.dp.toPx(), size.height / 3f)
            drawLine(
                colors.primary,
                Offset(cut, 0f),
                Offset(minOf(size.width * 0.35f, 40.dp.toPx()), 0f),
                2.dp.toPx(),
            )
        }

        // BattleInterface.renderActionBar paints a translucent solid, then a border that pulses
        // while the action is usable. Reproduced here so a modded action looks the same while
        // still adopting the active RWPP theme's button surface and silhouette.
        fun actionBackground(origin: Offset, extent: Size, button: CommandButton, hovered: Boolean, isPressed: Boolean) {
            if (hasCustomButtonTheme) {
                val bgPainter = buttonStyle.buttonBackgroundPainter
                if (bgPainter != null) {
                    val controlCtx = ThemeControlDrawContext(
                        accentColor = colors.primary,
                        secondaryColor = colors.secondary,
                        tertiaryColor = colors.tertiary,
                        borderColor = if (button.restricted) shortageColor else colors.outline.copy(alpha = 0.55f),
                        surfaceColor = colors.surface,
                        isHovered = hovered && !isPressed,
                        isPressed = isPressed,
                        isSelected = button.active,
                        isDanger = button.restricted,
                        enabled = !button.dimmed && !button.restricted,
                        timeSeconds = if (buttonStyle.animated && themeAnimatedNow) themeTimeSeconds else 0f,
                        animationsEnabled = themeAnimatedNow,
                    )
                    withBoundedRegion(origin, extent) {
                        bgPainter.invoke(this, controlCtx)
                    }
                    // Keep action buttons subtly darker when unaffordable/dimmed or highlighted when active.
                    if (button.restricted) {
                        drawRect(Color(150, 22, 28, 155), origin, extent)
                        return
                    }
                    val usable = button.usable || button.category == SpecialActionCategory.infoOnlyStockpile
                    when {
                        button.demoBlocked -> drawRect(Color(180, 90, 90, 95), origin, extent)
                        !usable -> drawRect(Color(140, 48, 48, 82), origin, extent)
                        button.active -> drawRect(Color(75, 200, 110, 72), origin, extent)
                        button.dimmed -> drawRect(Color.Black.copy(alpha = 0.34f), origin, extent)
                    }
                    return
                }
            }
            if (button.restricted) {
                drawRect(Color(145, 25, 30, 180), origin, extent)
                return
            }
            val usable = button.usable || button.category == SpecialActionCategory.infoOnlyStockpile
            var fill = when {
                button.demoBlocked -> Color(180, 100, 100, 100)
                button.cooldown > 0f -> Color(100, 100, 100, 70)
                usable -> Color(100, 100, 100, 70)
                else -> Color(170, 100, 100, 50)
            }
            if (hovered) fill = Color(100, 100, 200, 80)
            if (button.active) fill = Color(100, 200, 100, 80)
            if (button.dimmed) fill = fill.copy(alpha = fill.alpha * 0.7f)
            drawRect(fill, origin, extent)
        }

        fun actionBorder(path: Path, button: CommandButton, hovered: Boolean, isPressed: Boolean) {
            // Only the hint pulse is white and animated. Affordability selects the fill, never the
            // border, exactly as renderActionBar keeps var53 and var58 separate.
            val color = when {
                button.restricted -> shortageColor
                button.dimmed -> Color(155, 155, 155, 50)
                button.flash -> {
                    val pulse = kotlin.math.abs(kotlin.math.cos(borderPulseState.value * kotlin.math.PI.toFloat()))
                    Color(255, 255, 255, (100 + 150 * pulse).toInt().coerceIn(0, 255))
                }
                hasCustomButtonTheme && (hovered || isPressed || button.active) -> colors.primary.copy(alpha = 0.78f)
                hasCustomButtonTheme -> colors.outline.copy(alpha = 0.42f)
                else -> Color(0, 0, 0, 100)
            }
            val width = if (hasCustomButtonTheme) buttonStyle.borderWidth.toPx().coerceAtMost(1.5.dp.toPx()) else 1.dp.toPx()
            drawPath(path, color, style = Stroke(width))
        }

        fun actionCaptionColor(button: CommandButton, fallback: Color): Color {
            val usable = button.usable || button.category == SpecialActionCategory.infoOnlyStockpile
            return when {
                button.restricted -> shortageColor
                button.category == SpecialActionCategory.rally -> Color.White
                button.category == SpecialActionCategory.upgrade ||
                        button.category == SpecialActionCategory.action ->
                    if (usable) Color(39, 202, 189) else Color(19, 101, 94)

                button.category == SpecialActionCategory.queueUnit && button.techLevel > 1 ->
                    if (usable) Color(235, 240, 30) else Color(117, 120, 15)

                button.category == SpecialActionCategory.infoOnly ||
                        button.category == SpecialActionCategory.infoOnlyNoBox ||
                        button.category == SpecialActionCategory.infoOnlyStockpile ->
                    Color(255, 255, 255, 155)

                !usable -> Color(0, 100, 0)
                else -> fallback
            }
        }

        fun label(
            value: AnnotatedString,
            position: Offset,
            width: Float,
            height: Float,
            font: Int = 11,
            color: Color = colors.onSurface
        ) {
            drawText(
                text, value, topLeft = position, size = Size(width.coerceAtLeast(1f), height.coerceAtLeast(1f)),
                style = TextStyle(
                    color = color, fontSize = font.sp,
                    shadow = Shadow(Color.Black.copy(alpha = 0.85f), Offset(1f, 1f), if (touch) 2f else 0f)
                ),
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
        clipRect(0f, geometry.top, size.width, size.height) {
            geometry.rects.forEachIndexed { i, r ->
                val y = geometry.top + r.y - geometry.offset
                if (y + r.height < geometry.top || y > size.height) return@forEachIndexed
                val button = snapshot.buttons[i]
                val origin = Offset(r.x.toFloat(), y)
                val extent = Size(r.width.toFloat(), r.height.toFloat())
                val cut = minOf(8.dp.toPx(), extent.height / 3)
                val buttonPath = outlinePath(themeStyle.shapes.control, origin, extent)
                clipPath(buttonPath) {
                    val isButtonPressed = pressed && i == pressedIndex
                    val isButtonHovered = !pressed && i == hoveredIndex
                    val activeFeedback = isButtonPressed || isButtonHovered
                    withTransform({
                        if (activeFeedback) scale(
                            buttonScale,
                            buttonScale,
                            origin + Offset(extent.width / 2f, extent.height / 2f)
                        )
                    }) {
                        actionBackground(origin, extent, button, isButtonHovered, isButtonPressed)
                        if (button.cooldown > 0f) {
                            val remainingWidth = extent.width * button.cooldown.coerceIn(0f, 1f)
                            // The native remaining-time ratio decreases to zero. Keep the red fill
                            // confined to that width instead of tinting the whole disabled button.
                            drawRect(Color(170, 35, 35, 115), origin, Size(remainingWidth, extent.height))
                            drawLine(
                                Color(235, 100, 100, 190), origin + Offset(remainingWidth, 0f),
                                origin + Offset(remainingWidth, extent.height), 1.dp.toPx()
                            )
                        }
                        if (button.queued > 0) {
                            // Keep an accent outline so a queued count stays readable against any theme fill.
                            drawPath(buttonPath, colors.primary.copy(alpha = 0.78f), style = Stroke(1.25.dp.toPx()))
                        }
                        val compactOrder = button.glyph == HudActionGlyph.COMPACT_ORDER
                        if (!compactOrder && button.glyph != null) {
                            drawHudActionGlyph(button.glyph, origin, extent)
                        } else button.image?.let { image ->
                            // The caption overlays the sprite; short native action rows must not reserve
                            // nearly their entire height for text and squeeze the unit down to a few pixels.
                            val scale = minOf(
                                (extent.width - 8.dp.toPx()).coerceAtLeast(1f) / image.width,
                                (extent.height - 8.dp.toPx()).coerceAtLeast(1f) / image.height
                            )
                            val w = (image.width * scale).toInt().coerceAtLeast(1)
                            val h = (image.height * scale).toInt().coerceAtLeast(1)
                            drawImage(
                                image,
                                dstOffset = IntOffset(r.x + (r.width - w) / 2, (y + (extent.height - h) / 2f).toInt()),
                                dstSize = IntSize(w, h),
                                alpha = if (!button.dimmed) 1f else 0.4f,
                                colorFilter = if (button.dimmed) unavailableImageFilter else null
                            )
                        }
                        if (button.progress > 0) {
                            val progress = button.progress.coerceIn(0f, 1f)
                            drawRect(
                                colors.primary.copy(alpha = 0.23f),
                                origin + Offset(0f, extent.height * (1f - progress)),
                                Size(extent.width, extent.height * progress)
                            )
                            drawRect(
                                colors.primary, origin + Offset(0f, extent.height - 2.dp.toPx()),
                                Size(extent.width * progress, 2.dp.toPx())
                            )
                        }
                        if (activeFeedback && !button.restricted) drawRect(colors.primary.copy(alpha = feedback * if (hasCustomButtonTheme) 0.55f else 1f), origin, extent)
                        buttonStyle.foregroundOverlayPainter?.let { overlay ->
                            val overlayCtx = ThemeControlDrawContext(
                                accentColor = colors.primary,
                                secondaryColor = colors.secondary,
                                tertiaryColor = colors.tertiary,
                                borderColor = if (button.restricted) shortageColor else colors.outline.copy(alpha = 0.55f),
                                surfaceColor = colors.surface,
                                isHovered = isButtonHovered,
                                isPressed = isButtonPressed,
                                isSelected = button.active,
                                isDanger = button.restricted,
                                enabled = !button.dimmed && !button.restricted,
                                timeSeconds = if (buttonStyle.animated && themeAnimatedNow) themeTimeSeconds else 0f,
                                animationsEnabled = themeAnimatedNow,
                            )
                            withBoundedRegion(origin, extent) {
                                overlay.invoke(this, overlayCtx)
                            }
                        }
                        actionBorder(buttonPath, button, isButtonHovered, isButtonPressed)
                        if (button.restricted) {
                            val corner = origin + Offset(extent.width - 14.dp.toPx(), 5.dp.toPx())
                            val side = 8.dp.toPx()
                            drawLine(shortageColor, corner, corner + Offset(side, side), 2.dp.toPx())
                            drawLine(shortageColor, corner + Offset(side, 0f), corner + Offset(0f, side), 2.dp.toPx())
                        }
                        var economyReserved = 0f
                        button.economy?.let { economy ->
                            // Same square-cut chip language as the queue badge: dark translucent
                            // fill with the accent outline, so it reads on any unit sprite. It sits
                            // in the bottom-right, clear of the cut corner and the progress strip.
                            val layout = text.measure(
                                AnnotatedString(
                                    readI18n("rwpp.hud.factoryEconomy.badge", economy.perMinute, economy.factories)
                                ),
                                style = TextStyle(
                                    color = colors.primary, fontSize = 10.sp,
                                ),
                                maxLines = 1
                            )
                            val padding = 3.dp.toPx()
                            val chipWidth = layout.size.width + padding * 2
                            val chipHeight = layout.size.height + 2.dp.toPx()
                            val right = origin.x + extent.width - cut - 2.dp.toPx()
                            val left = (right - chipWidth).coerceAtLeast(origin.x + 2.dp.toPx())
                            val top = origin.y + extent.height - 4.dp.toPx() - chipHeight
                            drawRect(Color.Black.copy(alpha = 0.55f), Offset(left, top), Size(right - left, chipHeight))
                            drawRect(
                                colors.primary.copy(alpha = 0.75f), Offset(left, top), Size(right - left, chipHeight),
                                style = Stroke(1.dp.toPx())
                            )
                            drawText(layout, topLeft = Offset(left + padding, top + 1.dp.toPx()))
                            economyReserved = origin.x + extent.width - left
                        }
                        val captionHeight = minOf(30.dp.toPx(), extent.height - 4.dp.toPx())
                        if (compactOrder) {
                            drawCompactOrder(
                                button, origin, extent, text,
                                actionCaptionColor(button, if (button.dimmed) colors.onSurfaceVariant else colors.onSurface),
                            )
                        } else if (button.label.isNotEmpty()) label(
                            commandButtonCaption(button.label, CustomResource.CREDITS in button.shortages.upfront),
                            origin + Offset(6.dp.toPx(), extent.height - captionHeight),
                            // The caption shares the bottom edge with the economy chip.
                            (extent.width - 12.dp.toPx() - economyReserved).coerceAtLeast(1f),
                            captionHeight,
                            color = actionCaptionColor(
                                button,
                                if (!button.dimmed) colors.onSurface else colors.onSurfaceVariant,
                            )
                        )
                        val queueBadge = when {
                            button.queued > 0 && button.pendingProduction > 0 -> "${button.queued} +${button.pendingProduction}"
                            button.pendingProduction > 0 -> "+${button.pendingProduction}"
                            button.queued > 0 -> button.queued.toString()
                            else -> null
                        }
                        val badgeLayout = queueBadge?.let {
                            text.measure(
                                it, style = TextStyle(
                                    color = if (button.pendingProduction > 0) Color(0xffffcb74) else colors.onPrimary,
                                    fontSize = 10.sp,
                                ), maxLines = 1,
                            )
                        }
                        val badgeWidth = badgeLayout?.let { maxOf(28.dp.toPx(), it.size.width + 8.dp.toPx()) } ?: 0f
                        if (!compactOrder && button.hotkey.isNotBlank()) {
                            val layout = text.measure(
                                AnnotatedString(button.hotkey),
                                style = TextStyle(color = Color(0xff8cf59a), fontSize = 10.sp),
                                maxLines = 1
                            )
                            drawText(layout, topLeft = origin + Offset(2.dp.toPx(), 3.dp.toPx()))
                        }
                        if (badgeLayout != null) {
                            val badge = origin + Offset(extent.width - badgeWidth - 6.dp.toPx(), 4.dp.toPx())
                            val badgeHeight = badgeLayout.size.height + 2.dp.toPx()
                            val badgeSize = Size(badgeWidth, badgeHeight)
                            val pending = button.pendingProduction > 0
                            drawRect(if (pending) Color(0xff13232d) else colors.primary, badge, badgeSize)
                            if (pending) drawRect(Color(0xffffcb74), badge, badgeSize, style = Stroke(1.dp.toPx()))
                            drawText(
                                badgeLayout,
                                topLeft = badge + Offset(4.dp.toPx(), (badgeHeight - badgeLayout.size.height) / 2)
                            )
                        }
                    }
                }
            }
        }
        geometry.scrollbar(minimumThumb.toPx())?.let { scrollbar ->
            val barWidth = when {
                hasCustomScrollbarTheme -> (if (touch) 8.dp else 6.dp).toPx()
                touch -> 4.dp.toPx()
                else -> 2.dp.toPx()
            }
            val barX = size.width - if (touch) (geometry.scrollbarHitWidth + barWidth) / 2f else (barWidth + 2.dp.toPx())
            if (hasCustomScrollbarTheme) {
                val trackCtx = ThemeScrollbarDrawContext(
                    accentColor = colors.primary,
                    secondaryColor = colors.secondary,
                    tertiaryColor = colors.tertiary,
                    borderColor = colors.outlineVariant.copy(alpha = 0.55f),
                    surfaceColor = colors.surface,
                    isVertical = true,
                    isHighlighted = false,
                    isSelected = false,
                    timeSeconds = if (scrollbarStyle.animated && themeAnimatedNow) themeTimeSeconds else 0f,
                    animationsEnabled = themeAnimatedNow,
                )
                scrollbarStyle.trackPainter?.let { painter ->
                    withBoundedRegion(Offset(barX, scrollbar.trackTop), Size(barWidth, scrollbar.trackHeight)) {
                        painter.invoke(this, trackCtx)
                    }
                } ?: drawRect(
                    colors.outlineVariant.copy(alpha = 0.35f),
                    Offset(barX, scrollbar.trackTop),
                    Size(barWidth, scrollbar.trackHeight)
                )
                scrollbarStyle.thumbPainter?.let { painter ->
                    val thumbOrigin = Offset(barX, scrollbar.thumbTop)
                    val thumbSize = Size(barWidth, scrollbar.thumbHeight)
                    val thumbShape = scrollbarStyle.thumbShape ?: themeStyle.shapes.compact
                    clipPath(outlinePath(thumbShape, thumbOrigin, thumbSize)) {
                        withBoundedRegion(thumbOrigin, thumbSize) {
                            painter.invoke(this, trackCtx.copy(isHighlighted = true))
                        }
                    }
                } ?: drawRect(
                    colors.primary.copy(alpha = 0.9f),
                    Offset(barX, scrollbar.thumbTop),
                    Size(barWidth, scrollbar.thumbHeight)
                )
            } else {
                drawRect(
                    colors.outlineVariant.copy(alpha = 0.35f),
                    Offset(barX, scrollbar.trackTop),
                    Size(barWidth, scrollbar.trackHeight)
                )
                drawRect(
                    colors.primary.copy(alpha = 0.9f),
                    Offset(barX, scrollbar.thumbTop),
                    Size(barWidth, scrollbar.thumbHeight)
                )
            }
        }
        panelStyle.foregroundPainter?.let { fg ->
            clipPath(consolePath) {
                fg.invoke(this, panelDrawCtx.copy(alpha = panelBottomAlpha * 0.85f))
            }
        }
    }
}

@Composable
internal fun GameScreen.AeroCommandConsole() {
    val model = remember { mutableStateOf(CommandFrame(title = readI18n("rwpp.hud.standby"))) }
    var commands by remember { mutableStateOf(emptyList<SpecialAction>(), referentialEqualityPolicy()) }
    val target = selectedUnits.firstOrNull()
    val touch = io.github.rwpp.appKoin.get<io.github.rwpp.AppContext>().isAndroid()
    val productionSelection = remember { HudProductionSelection() }
    val queueAction = productionSelection.identity?.let { selectedId ->
        commands.firstOrNull { selectedId == "${System.identityHashCode(target)}:${it.actionIdString}" }
    }
    var showPingPicker by remember { mutableStateOf(false) }
    LaunchedEffect(target) {
        HudQueuePopupTouch.dismiss(productionSelection)
        showPingPicker = false
        CommandHover.clear()
    }
    val frameSelection = remember { arrayOf<List<com.corrodinggames.rts.game.units.Unit>>(emptyList()) }
    val visibility = remember { CommandVisibility() }
    val displayedImages = remember { HashMap<String, ImageBitmap>() }
    val imageTarget = remember { arrayOfNulls<com.corrodinggames.rts.game.units.Unit>(1) }
    val buttonFrameBuilder = remember { CommandButtonFrameBuilder() }
    val settings = remember { io.github.rwpp.appKoin.get<io.github.rwpp.config.Settings>() }
    var buttonHeightScale by remember { mutableFloatStateOf(1f) }
    val standbyTitle = remember { readI18n("rwpp.hud.standby") }
    val cachedFrameTitle = remember { arrayOf(standbyTitle) }
    val cachedTitlePrimary = remember { arrayOfNulls<com.corrodinggames.rts.game.units.Unit>(1) }
    val cachedTitleType = remember { arrayOfNulls<com.corrodinggames.rts.game.units.UnitTypeInterface>(1) }
    val cachedFrameInfo = remember { arrayOf({ CommandInfo(standbyTitle, "") }) }
    val cachedInfoPrimary = remember { arrayOfNulls<com.corrodinggames.rts.game.units.Unit>(1) }
    OnGameUpdate {
        val engine = GameEngine.getInstance()
        buttonHeightScale = settings.commandButtonHeightScale.takeIf { it.isFinite() }?.coerceIn(0.75f, 1.75f) ?: 1f
        val selection = selectedUnits
        val primary = selection.firstOrNull()
        if (imageTarget[0] !== primary) {
            displayedImages.clear()
            imageTarget[0] = primary
        }
        val visibleIds = visibility.ids
        val selectionChanged = frameSelection[0] !== selection
        if (selectionChanged) frameSelection[0] = selection
        val nextCommands = if (!sandboxNativeEditorActionsAllowed(engine) &&
            selection.any { it is com.corrodinggames.rts.game.units.EditorUnit }
        ) emptyList() else primary?.let { NativeHudActions.selection(it, selection) } ?: emptyList()
        val actionsChanged =
            commands.size != nextCommands.size || commands.indices.any { commands[it] !== nextCommands[it] }
        if (actionsChanged) commands = nextCommands
        val commandActions = if (actionsChanged) nextCommands else commands
        val now = System.nanoTime()
        buttonFrameBuilder.pollHotkeys(engine, selection, commandActions, now)
        if (!buttonFrameBuilder.visualsDue(now, selection.size, selectionChanged || actionsChanged,
                visibleIds, productionSelection.identity)
        ) return@OnGameUpdate
        displayedImages.keys.retainAll(visibleIds)

        // Sandbox unit editing is its own HUD component; the console only draws command buttons.
        val primaryType = primary?.unitTypeInterface
        val title =
            if (primary === cachedTitlePrimary[0] && primaryType === cachedTitleType[0]) cachedFrameTitle[0] else {
                cachedTitlePrimary[0] = primary
                cachedTitleType[0] = primaryType
                (primaryType?.displayName ?: standbyTitle).also { cachedFrameTitle[0] = it }
            }
        val infoChanged = primary !== cachedInfoPrimary[0]
        if (infoChanged) {
            cachedInfoPrimary[0] = primary
            cachedFrameInfo[0] = {
                if (primary == null) CommandInfo(standbyTitle, "")
                else {
                    val inlineIcons = LinkedHashMap<String, CommandTooltipInlineIcon>()
                    val description = primary.unitTypeInterface.displayDescription.orEmpty()
                    val stats = BattleInterface.getUnitInfoStatsText(primary, false, true, false)
                    val text = buildAnnotatedString {
                        if (description.isNotEmpty()) append(description)
                        appendUnitInfoStatsRichText(primary, stats, inlineIcons)
                    }
                    CommandInfo(
                        primary.unitTypeInterface.displayName,
                        text,
                        if (inlineIcons.isEmpty()) emptyMap() else inlineIcons,
                    )
                }
            }
        }
        val nextButtons = buttonFrameBuilder.build(
            engine, primary, selection, commandActions, touch, productionSelection,
            visibility, displayedImages,
        )
        val health = primary?.let { unitHealthRatio(it.hp, it.maxHp) } ?: 0f
        val shield = primary?.let { unitHealthRatio(it.shield, it.maxShield) } ?: 0f
        val currentFrame = model.value
        if (actionsChanged || selectionChanged || infoChanged || title != currentFrame.title ||
            health != currentFrame.health || shield != currentFrame.shield || selection.size != currentFrame.count ||
            nextButtons !== currentFrame.buttons
        ) {
            model.value = CommandFrame(title, health, shield, selection.size, nextButtons, cachedFrameInfo[0])
        }
    }
    DisposableEffect(Unit) {
        onDispose { CameraConsole.clear() }
    }
    Column(Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
        val bounds = coordinates.boundsInRoot()
        CameraConsole.update(bounds.left, bounds.right, coordinates.findRootCoordinates().size.width.toFloat())
    }.padding(6.dp)) {
        // Leave room for the divider, the command grid inset and one row of actions on tall maps.
        AeroMinimap(
            reservedControlsHeight = 74.dp,
            compactAndroid = touch && io.github.rwpp.api.ui.core.LocalWindowManager.current == WindowManager.Small,
        )
        Spacer(Modifier.height(6.dp))
        val showCommands = target != null || isEditMode
        if (touch && showCommands && target !is com.corrodinggames.rts.game.units.EditorUnit) {
            AeroButton(
                readI18n("rwpp.hud.selection.clearAll"),
                onClick = NativeHudGroups::clearSelection, modifier = Modifier.fillMaxWidth(),
                clickSound = io.github.rwpp.sound.Sounds.cancel
            )
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (!touch || showCommands) {
                CommandSurface(model, Modifier.fillMaxSize(), isEditMode, visibility, placementActive = {
                    GameEngine.getInstance()?.interfaceEngine?.activeSpecialAction?.actionType == ActionType.placeBuilding
                }, touch = touch, productionSelection = productionSelection.takeIf { touch }, visible = showCommands,
                    buttonHeightScale = buttonHeightScale)
                val queueButton = productionSelection.identity?.let { identity ->
                    model.value.buttons.firstOrNull { it.identity == identity && it.opensTouchQueue }
                }?.takeUnless { isEditMode || showPauseMenu }
                if (queueButton != null) {
                    TouchQueuePopup(
                        queueButton,
                        onAdd = { queueAction?.let { executeHudAction(it, selectedUnits, false) } },
                        onRemove = { queueAction?.let { executeHudAction(it, selectedUnits, true) } },
                    )
                } else if (productionSelection.identity != null) {
                    SideEffect { HudQueuePopupTouch.dismiss(productionSelection) }
                }
            }
            if (!showCommands) {
                if (showPingPicker) {
                    HudMapPingPicker(
                        onDismiss = { showPingPicker = false },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AeroButton(
                            readI18n("rwpp.hud.shortcuts.chat"),
                            onClick = { isSendingTeamChat = false; showSendMessageDialog() },
                            modifier = Modifier.weight(1f),
                            clickSound = io.github.rwpp.sound.Sounds.openPopup
                        )
                        AeroButton(
                            readI18n("rwpp.hud.shortcuts.ping"), onClick = { showPingPicker = true },
                            modifier = Modifier.weight(1f), clickSound = io.github.rwpp.sound.Sounds.select
                        )
                    }
                }
            }
        }
    }
}

internal fun hudActionGlyph(identity: String): HudActionGlyph? {
    val normalized = identity.lowercase()
    return when {
        "rally" in normalized || "集结" in normalized -> HudActionGlyph.RALLY
        "upgrade" in normalized || "升级" in normalized -> HudActionGlyph.UPGRADE
        "waypoint" in normalized || "patrol" in normalized || "路径点" in normalized || "巡逻" in normalized -> HudActionGlyph.WAYPOINT
        else -> null
    }
}

private fun SpecialAction.aeroCommandGlyph(displayName: String, tooltipTitle: String): HudActionGlyph? =
    when (actionType) {
        ActionType.guardUnit, ActionType.patrol -> HudActionGlyph.COMPACT_ORDER
        else -> hudActionGlyph("$actionIdString ${javaClass.simpleName} $displayName $tooltipTitle")
    }

/** Native patrol and guard rows are only 50–60% tall. Keep the binding first and give the label the remainder. */
private fun DrawScope.drawCompactOrder(
    button: CommandButton, origin: Offset, extent: Size, text: androidx.compose.ui.text.TextMeasurer, color: Color,
) {
    val gap = minOf(4.dp.toPx(), extent.width / 16f)
    val mid = origin.y + extent.height / 2f
    var left = origin.x + gap
    val right = origin.x + extent.width - gap
    if (button.hotkey.isNotBlank()) {
        val key = text.measure(
            button.hotkey, style = TextStyle(color = Color(0xff8cf59a), fontSize = 10.sp),
            constraints = Constraints(maxWidth = (extent.width * 0.4f).toInt()),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        val keyHeight = key.size.height + 2.dp.toPx()
        val keyWidth = key.size.width + 2 * gap
        drawRoundRect(Color.Black.copy(alpha = 0.5f), Offset(left, mid - keyHeight / 2),
            Size(keyWidth, keyHeight), androidx.compose.ui.geometry.CornerRadius(gap))
        drawText(key, topLeft = Offset(left + gap, mid - key.size.height / 2))
        left += keyWidth + gap
    }
    val name = text.measure(
        button.label, style = TextStyle(color = color, fontSize = 11.sp, shadow = Shadow(Color.Black, Offset(1f, 1f), 2f)),
        constraints = Constraints(maxWidth = (right - left).toInt().coerceAtLeast(1)),
        maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    drawText(name, topLeft = Offset(left, mid - name.size.height / 2))
}

private fun DrawScope.drawHudActionGlyph(glyph: HudActionGlyph, origin: Offset, extent: Size) {
    val color = when (glyph) {
        HudActionGlyph.UPGRADE -> Color(0xffffd58a)
        HudActionGlyph.RALLY -> Color(0xff73e4c0)
        HudActionGlyph.WAYPOINT -> Color(0xffa8edff)
        HudActionGlyph.COMPACT_ORDER -> return
    }
    val center = origin + Offset(extent.width / 2f, extent.height * 0.39f)
    val radius = minOf(extent.width, extent.height - 22.dp.toPx()).coerceAtLeast(24.dp.toPx()) * 0.22f
    if (radius < 1f) return
    drawCircle(Color(0xff061522).copy(alpha = 0.66f), radius * 1.8f, center)
    drawCircle(color.copy(alpha = 0.12f), radius * 1.55f, center, style = Stroke(1.5.dp.toPx()))
    val stroke = Stroke(width = maxOf(2.dp.toPx(), radius * 0.19f), cap = StrokeCap.Round)
    when (glyph) {
        HudActionGlyph.UPGRADE -> {
            val head = Path().apply {
                moveTo(center.x - radius * 0.58f, center.y - radius * 0.05f)
                lineTo(center.x, center.y - radius * 0.68f)
                lineTo(center.x + radius * 0.58f, center.y - radius * 0.05f)
            }
            drawPath(head, color, style = stroke)
            drawLine(
                color,
                Offset(center.x, center.y - radius * 0.55f),
                Offset(center.x, center.y + radius * 0.46f),
                stroke.width,
                cap = stroke.cap
            )
            drawLine(
                color.copy(alpha = 0.8f), Offset(center.x - radius * 0.56f, center.y + radius * 0.55f),
                Offset(center.x + radius * 0.56f, center.y + radius * 0.55f), stroke.width
            )
        }
        HudActionGlyph.COMPACT_ORDER -> return
        HudActionGlyph.WAYPOINT -> {
            val route = Path().apply {
                moveTo(center.x - radius * 0.68f, center.y + radius * 0.48f)
                lineTo(center.x - radius * 0.16f, center.y - radius * 0.13f)
                lineTo(center.x + radius * 0.29f, center.y + radius * 0.22f)
                lineTo(center.x + radius * 0.66f, center.y - radius * 0.47f)
            }
            drawCircle(color, radius * 0.15f, Offset(center.x - radius * 0.68f, center.y + radius * 0.48f))
            drawPath(route, color, style = stroke)
            drawLine(
                color, Offset(center.x + radius * 0.66f, center.y - radius * 0.47f),
                Offset(center.x + radius * 0.17f, center.y - radius * 0.44f), stroke.width, cap = stroke.cap
            )
            drawLine(
                color, Offset(center.x + radius * 0.66f, center.y - radius * 0.47f),
                Offset(center.x + radius * 0.63f, center.y + radius * 0.01f), stroke.width, cap = stroke.cap
            )
        }
        else -> {
            // A rally point is a destination marker, distinct from the moving route glyph used by
            // patrol/waypoint actions.
            drawCircle(color.copy(alpha = 0.9f), radius * 0.62f, center, style = Stroke(stroke.width))
            drawCircle(color.copy(alpha = 0.45f), radius * 0.34f, center, style = Stroke(stroke.width * 0.8f))
            drawCircle(color, radius * 0.12f, center)
            drawLine(
                color, Offset(center.x - radius * 0.94f, center.y),
                Offset(center.x - radius * 0.72f, center.y), stroke.width
            )
            drawLine(
                color, Offset(center.x + radius * 0.72f, center.y),
                Offset(center.x + radius * 0.94f, center.y), stroke.width
            )
            drawLine(
                color, Offset(center.x, center.y - radius * 0.94f),
                Offset(center.x, center.y - radius * 0.72f), stroke.width
            )
            drawLine(
                color, Offset(center.x, center.y + radius * 0.72f),
                Offset(center.x, center.y + radius * 0.94f), stroke.width
            )
        }
    }
}

@Composable
internal fun AeroQuickSelectRow() {
    val labels = listOf(
        readI18n("rwpp.hud.quickSelect.allShort"),
        readI18n("rwpp.hud.quickSelect.buildingsShort"),
        readI18n("rwpp.hud.quickSelect.navyShort"),
        readI18n("rwpp.hud.quickSelect.airShort"),
        readI18n("rwpp.hud.quickSelect.landShort"),
    )
    val descriptions = listOf(
        readI18n("rwpp.hud.quickSelect.all"),
        readI18n("rwpp.hud.quickSelect.buildings"),
        readI18n("rwpp.hud.quickSelect.navy"),
        readI18n("rwpp.hud.quickSelect.air"),
        readI18n("rwpp.hud.quickSelect.land"),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        labels.forEachIndexed { index, label ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AeroIconButton(
                    painterResource(Res.drawable.group_30),
                    onClick = { NativeHudGroups.quickSelect(index) },
                    modifier = Modifier.size(28.dp), contentDescription = descriptions[index],
                    size = 28.dp, iconSize = 16.dp,
                )
                androidx.compose.material3.Text(
                    label,
                    fontSize = 9.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AeroUnitGroupRow(groups: List<NativeHudGroup>) {
    Row(
        Modifier.fillMaxWidth().height(42.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        groups.forEach { group ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                androidx.compose.material3.Text(
                    "${group.index + 1} · ${group.count}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 9.sp,
                    maxLines = 1,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    AeroIconButton(
                        painterResource(Res.drawable.group_30),
                        onClick = { NativeHudGroups.select(group.index, addToSelection = false) },
                        modifier = Modifier.size(24.dp),
                        contentDescription = readI18n("rwpp.hud.groups.select", group.index + 1),
                        size = 24.dp,
                        iconSize = 14.dp,
                    )

                    if (Rwml.get().platform() == Platform.ANDROID) {
                        AeroIconButton(
                            rememberVectorPainter(Icons.Default.Add),
                            onClick = { NativeHudGroups.addSelection(group.index, replace = false) },
                            modifier = Modifier.size(24.dp),
                            contentDescription = readI18n("rwpp.hud.groups.add", group.index + 1),
                            size = 24.dp,
                            iconSize = 14.dp,
                        )
                        AeroIconButton(
                            rememberVectorPainter(Icons.Default.Check),
                            onClick = { NativeHudGroups.addSelection(group.index, replace = true) },
                            modifier = Modifier.size(24.dp),
                            contentDescription = readI18n("rwpp.hud.groups.replace", group.index + 1),
                            size = 24.dp,
                            iconSize = 14.dp,
                        )
                        AeroIconButton(
                            rememberVectorPainter(Icons.Default.Close),
                            onClick = { NativeHudGroups.clear(group.index) },
                            modifier = Modifier.size(24.dp),
                            contentDescription = readI18n("rwpp.hud.groups.clear", group.index + 1),
                            size = 24.dp,
                            iconSize = 14.dp,
                            isDanger = true,
                            clickSound = io.github.rwpp.sound.Sounds.cancel,
                        )
                    }
                }
            }
        }
    }
}

/** Independent, draggable HUD component; group commands never consume console space. */
@Composable
internal fun GameScreen.AeroGroupsPanel() {
    val settings = io.github.rwpp.appKoin.get<io.github.rwpp.config.Settings>()
    var groups by remember { mutableStateOf(emptyList<NativeHudGroup>()) }
    OnGameUpdate {
        groups = NativeHudGroups.snapshot(settings.maxDisplayUnitGroupCount)
    }
    if (groups.isNotEmpty()) AeroUnitGroupRow(groups)
}

@Composable
internal fun AeroQuickSelectionPanel() {
    AeroQuickSelectRow()
}
