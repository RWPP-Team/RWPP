/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.game.RwppRoomOptions
import io.github.rwpp.api.game.map.MapEdges
import io.github.rwpp.api.game.mode.*
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.*
import io.github.rwpp.widget.v2.*
import io.github.rwpp.api.ui.aero.*

internal val configuredRoomModeIds = setOf(BanUnitsMode.ID, GameSpeedMode.ID, RecyclingRulesMode.ID)

private val builtInModeLabels = mapOf(
    SkirmishGameMode.ID to "rwpp.multiplayer.room.modeSkirmish",
    SurvivalGameMode.ID to "rwpp.multiplayer.room.modeSurvival",
    "rwpp:connected-map-horizontal" to "rwpp.multiplayer.room.connected-map-horizontal",
    "rwpp:connected-map-vertical" to "rwpp.multiplayer.room.connected-map-vertical",
    "rwpp:connected-map-both" to "rwpp.multiplayer.room.connected-map-both",
    DisableHoldFireMode.ID to "rwpp.multiplayer.room.disableHoldFire",
    DisableSurrenderMode.ID to "rwpp.multiplayer.room.disableSurrender",
    BanUnitsMode.ID to "rwpp.multiplayer.room.banUnits",
    GameSpeedMode.ID to "rwpp.multiplayer.room.gameSpeed",
    RecyclingRulesMode.ID to "rwpp.multiplayer.room.modeRecyclingRules",
    "rwpp:diplomacy" to "rwpp.multiplayer.room.modeDiplomacy",
)

private fun modeName(id: String, fallback: String = id): String =
    builtInModeLabels[id]?.let { readI18n(it) } ?: fallback

private fun modeName(mode: GameMode): String = modeName(mode.id, mode.displayName)

internal fun gameModeFailureMessage(failure: Throwable, catalog: List<GameMode>): String {
    fun label(id: String) = modeName(id, catalog.firstOrNull { it.id == id }?.displayName ?: id)
    return when (failure) {
        is MissingGameModeException -> readI18n("rwpp.multiplayer.room.modeMissing", label(failure.modeId))
        is GameModeAuthorityException -> readI18n("rwpp.multiplayer.room.modeNeedsRwpp")
        is GameModeConflictException if failure.modeIds.size == 2 ->
            readI18n("rwpp.multiplayer.room.modeConflict", label(failure.modeIds[0]), label(failure.modeIds[1]))

        else -> failure.cause?.message ?: failure.message.orEmpty()
    }
}

@Composable
internal fun RoomModeChoices(
    catalog: List<GameMode>,
    selected: List<GameMode>,
    selection: GameModeSelection?,
    preview: (List<GameMode>) -> Result<GameModeSelection>,
    onSelect: (List<GameMode>) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val selectable = catalog.filterNot { it.id in configuredRoomModeIds }
    val bases = selectable.filter { it.kind == GameModeKind.BASE }
    val requested = selected.mapTo(HashSet(), GameMode::id)
    val active = selection?.effective.orEmpty().mapTo(HashSet(), GameMode::id)
    val modifiers = selectable.filter { it.kind == GameModeKind.MODIFIER }
    val groups = modifiers.filter { it.exclusiveGroup != null }.groupBy { it.exclusiveGroup.orEmpty() }
    fun label(id: String) = modeName(id, catalog.firstOrNull { it.id == id }?.displayName ?: id)

    @Composable
    fun choice(label: String, modes: List<GameMode>, emptyLabel: String, names: List<String>) {
        val ids = modes.mapTo(HashSet(), GameMode::id)
        val current = modes.firstOrNull { it.id in requested || it.id in active }
        val retained = selected.filterNot { it.id in ids }
        val alternatives = listOf(null) + modes
        val drafts = alternatives.map { retained + listOfNotNull(it) }
        val results = drafts.map(preview)
        val enabled = alternatives.mapIndexed { index, option ->
            when {
                option?.id == current?.id -> false
                option != null -> results[index].isSuccess
                selection == null -> true
                else -> results[index].getOrNull()?.effective?.none { it.id in ids } == true
            }
        }
        AeroSettingDropDown(
            label = label,
            items = listOf(emptyLabel) + names,
            selectedIndex = modes.indexOf(current) + 1,
            enabled = enabled.any { it },
            isItemEnabled = enabled::get,
            onItemSelected = { index, _ -> onSelect(drafts[index]) },
        )
        if (current != null) {
            ModeRelationships(current, catalog, selection, current.id in requested)
        } else if (enabled.none { it }) {
            results.drop(1).firstNotNullOfOrNull { it.exceptionOrNull() }
                ?.let { ModeNote(gameModeFailureMessage(it, catalog)) }
        }
    }

    AeroSettingGroup(title = "GAME MODES") {
        choice(
            readI18n("rwpp.multiplayer.room.modeBaseRules"), bases,
            readI18n("rwpp.multiplayer.room.gameModeFromMap"), bases.map(::modeName),
        )
        for ((id, group) in groups) {
            val modes = if (id == "rwpp:map-edges") group.sortedBy { builtInModeLabels.keys.indexOf(it.id) } else group
            val groupLabel = if (id == "rwpp:map-edges") readI18n("rwpp.multiplayer.room.connected-map")
                else group.firstNotNullOfOrNull(GameMode::exclusiveGroupLabel) ?: id
            val names = modes.map { mode ->
                if (id == "rwpp:map-edges") builtInModeLabels[mode.id]?.let { readI18n("$it.option") } ?: mode.exclusiveOptionLabel
                else mode.exclusiveOptionLabel
            }
            choice(groupLabel, modes, readI18n("rwpp.common.off"), names)
        }
        for (mode in modifiers.filter { it.exclusiveGroup == null }) {
            val picked = mode.id in requested
            val checked = picked || mode.id in active
            val next = if (checked) selected.filterNot { it.id == mode.id } else selected + mode
            val result = preview(next)
            val canToggle = if (checked) {
                picked && (selection == null || result.getOrNull()?.effective?.none { it.id == mode.id } == true)
            } else result.isSuccess
            AeroSettingRow(label(mode.id)) {
                AeroToggleTile(
                    label = "",
                    checked = checked,
                    enabled = canToggle,
                    onCheckedChange = { onSelect(next) },
                )
            }
            ModeRelationships(mode, catalog, selection, picked)
            if (!checked && !canToggle) result.exceptionOrNull()?.let {
                ModeNote(gameModeFailureMessage(it, catalog))
            }
        }
        content()
    }
}

@Composable
private fun ModeRelationships(
    mode: GameMode,
    catalog: List<GameMode>,
    selection: GameModeSelection?,
    selected: Boolean,
) {
    fun label(id: String) = modeName(id, catalog.firstOrNull { it.id == id }?.displayName ?: id)
    if (mode.requires.isNotEmpty()) {
        ModeNote(readI18n("rwpp.multiplayer.room.modeRequires", mode.requires.sorted().joinToString { label(it) }))
    }
    val dependents = selection?.requiredBy(mode.id).orEmpty()
    if (!selected && dependents.isNotEmpty()) {
        ModeNote(readI18n("rwpp.multiplayer.room.modeAutoRequired", dependents.joinToString { modeName(it) }))
    }
}

@Composable
private fun ModeNote(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun RenderModeLobbySetting(setting: ModeLobbySetting<*>) {
    fun resolveLabel(key: String?, fallback: String): String {
        if (key == null) return fallback
        val localized = runCatching { readI18n(key) }.getOrNull()
        return localized?.takeIf { it.isNotBlank() && it != key } ?: fallback
    }
    val label = resolveLabel(setting.labelKey, setting.label)
    when (setting) {
        is ModeLobbySetting.Toggle -> {
            val current = setting.read()
            AeroSettingRow(label) {
                AeroToggleTile(
                    label = "",
                    checked = current,
                    onCheckedChange = { setting.write(it) },
                )
            }
        }
        is ModeLobbySetting.Choice -> {
            val items = setting.options.mapIndexed { idx, fallback ->
                resolveLabel(setting.optionKeys.getOrNull(idx), fallback)
            }
            val selected = setting.read().coerceIn(0, (items.size - 1).coerceAtLeast(0))
            AeroSettingDropDown(
                label = label,
                items = items,
                selectedIndex = selected,
                onItemSelected = { index, _ -> setting.write(index) },
            )
        }
        is ModeLobbySetting.Slider -> {
            val current = setting.read().coerceIn(setting.min, setting.max)
            AeroSettingSlider(
                label = label,
                value = current,
                onValueChange = { raw ->
                    val stepped = if (setting.step > 0f) {
                        val steps = ((raw - setting.min) / setting.step).let { kotlin.math.round(it) }
                        (setting.min + steps * setting.step).coerceIn(setting.min, setting.max)
                    } else raw.coerceIn(setting.min, setting.max)
                    setting.write(stepped)
                },
                valueRange = setting.min..setting.max,
                valueFormat = setting.formatValue,
            )
        }
    }
}

@Composable
internal fun RoomRulesDialog(
    visible: Boolean,
    options: RwppRoomOptions,
    modes: List<RoomGameMode>,
    game: Game,
    onDismiss: () -> Unit,
) = AnimatedAlertDialog(visible, onDismissRequest = onDismiss) { dismiss ->
    val rules = options.rules
    val unitProfiles = if (rules.bannedUnits.isNotEmpty() || rules.recyclingDisabledUnits.isNotEmpty()) {
        rememberRoomUnitProfiles(game).value?.getOrNull().orEmpty()
    } else emptyList()
    val units = remember(unitProfiles) { unitProfiles.associate { it.id to it.name } }
    val recyclingNames = remember(unitProfiles) {
        unitProfiles.associate { it.id.lowercase() to it.name }
    }
    val generalRules = buildList {
        if (options.aoiEnabled) add(readI18n("rwpp.multiplayer.room.visibilityProtection"))
        if (options.limitScriptedInput) add(readI18n("rwpp.multiplayer.room.limitScriptedInput"))
        if (modes.none { it.id.startsWith("rwpp:connected-map-") }) {
            when (options.mapEdges) {
                MapEdges.Closed -> Unit
                MapEdges.Horizontal -> add(modeName("rwpp:connected-map-horizontal"))
                MapEdges.Vertical -> add(modeName("rwpp:connected-map-vertical"))
                MapEdges.Both -> add(modeName("rwpp:connected-map-both"))
            }
        }
        if (rules.gameSpeed != 1f) add(readI18n("rwpp.multiplayer.room.ruleSpeed", rules.gameSpeed))
        if (rules.holdFireDisabled) add(readI18n("rwpp.multiplayer.room.disableHoldFire"))
        if (rules.surrenderDisabled) add(readI18n("rwpp.multiplayer.room.disableSurrender"))
        if (rules.recyclingDisabled) add(readI18n("rwpp.multiplayer.room.disableRecycling"))
    }

    AeroPanel(Modifier.widthIn(max = 640.dp).fillMaxWidth(0.94f).fillMaxHeight(0.78f)) {
        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AeroHeaderWithCloseButton("ROOM RULES", onDismissRequest = dismiss)
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val describedModes = modes.filterNot { it.id in configuredRoomModeIds ||
                    it.id == DisableHoldFireMode.ID || it.id == DisableSurrenderMode.ID }
                if (describedModes.isNotEmpty()) {
                    item { Text(readI18n("rwpp.multiplayer.room.gameMode"), color = MaterialTheme.colorScheme.primary) }
                    items(describedModes, key = { it.id }) { mode ->
                        val name = modeName(mode.id, mode.displayName)
                        Text(if (mode.automatic) readI18n("rwpp.multiplayer.room.modeAutomatic", name) else name)
                    }
                }
                items(generalRules) { Text(it) }
                if (rules.bannedUnits.isNotEmpty()) {
                    item { Text(readI18n("rwpp.multiplayer.room.banUnits"), color = MaterialTheme.colorScheme.primary) }
                    items(rules.bannedUnits.sorted()) { Text(units[it] ?: it) }
                }
                if (rules.recyclingDisabledUnits.isNotEmpty() && !rules.recyclingDisabled) {
                    item { Text(readI18n("rwpp.multiplayer.room.recyclingUnits"), color = MaterialTheme.colorScheme.primary) }
                    items(rules.recyclingDisabledUnits.sorted()) { Text(recyclingNames[it] ?: it) }
                }
                if (describedModes.isEmpty() && generalRules.isEmpty() &&
                    rules.bannedUnits.isEmpty() && rules.recyclingDisabledUnits.isEmpty()
                ) item { ModeNote(readI18n("rwpp.multiplayer.room.modeNoSpecialRules")) }
            }
        }
    }
}
