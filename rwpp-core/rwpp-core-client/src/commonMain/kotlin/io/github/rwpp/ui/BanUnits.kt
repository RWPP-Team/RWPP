/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corrodinggames.rts.game.units.MovementType
import com.corrodinggames.rts.game.units.UnitTypeInterface
import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.api.game.Game
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.logging.logger
import io.github.rwpp.sound.Sounds
import io.github.rwpp.api.ui.aero.*
import io.github.rwpp.widget.v2.*
import io.github.rwpp.api.ui.aero.*
import io.github.rwpp.api.ui.scrollbar.LazyColumnScrollbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

internal data class RoomUnitProfile(val id: String, val name: String, val movement: MovementType)

internal fun snapshotRoomUnitProfiles(types: Iterable<UnitTypeInterface?>): List<RoomUnitProfile> {
    val profiles = LinkedHashMap<String, RoomUnitProfile>()
    for (type in types) {
        if (type == null) continue
        val id = runCatching { type.internalName }.getOrNull()?.trim()?.removePrefix("u_").orEmpty()
        if (id.isBlank()) continue
        // Stock movement types are obtained from shared unit templates; a template may be unavailable.
        val movement = runCatching { type.movementType }.getOrNull() ?: MovementType.NONE
        val previous = profiles[id]
        if (previous != null && (previous.movement != MovementType.NONE || movement == MovementType.NONE)) continue
        val name = runCatching { type.displayName }.getOrNull()?.takeIf(String::isNotBlank) ?: id
        profiles[id] = RoomUnitProfile(id, name, movement)
    }
    return profiles.values.toList()
}

@Composable
internal fun rememberRoomUnitProfiles(game: Game, retry: Int = 0): State<Result<List<RoomUnitProfile>>?> =
    produceState(null, game, retry) {
        value = null
        value = try {
            Result.success(withContext(GameMainDispatcher) { snapshotRoomUnitProfiles(game.getAllUnitTypes().toList()) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger().warn("Could not read room unit profiles", failure)
            Result.failure(failure)
        }
    }

@Composable
internal fun RoomUnitRestrictionPicker(
    game: Game,
    recycling: Boolean,
    selectedIds: Set<String>,
    onBack: () -> Unit,
    onApply: (Set<String>) -> Unit,
) {
    var selected by remember(selectedIds) { mutableStateOf(selectedIds) }
    var filter by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(emptySet<MovementType>()) }
    var retry by remember { mutableIntStateOf(0) }
    val catalog by rememberRoomUnitProfiles(game, retry)
    val groups = remember(catalog, filter, recycling) {
        val profiles = catalog?.getOrNull().orEmpty()
        val choices = if (recycling) {
            profiles.map { it.copy(id = it.id.lowercase()) }.distinctBy(RoomUnitProfile::id)
        } else profiles
        choices.filter { it.name.contains(filter, ignoreCase = true) || it.id.contains(filter, ignoreCase = true) }
            .groupBy(RoomUnitProfile::movement)
    }
    val listState = rememberLazyListState()

    Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                AeroHeader(
                    title = if (recycling) "RECYCLING UNIT RESTRICTIONS" else "TACTICAL UNIT RESTRICTIONS",
                    tag = "${if (recycling) "DISABLED" else "BANNED"}: ${selected.size}",
                    color = MaterialTheme.colorScheme.error,
                )
            }
            AeroIconButton(
                painter = rememberVectorPainter(Icons.Default.Close),
                size = 32.dp,
                iconSize = 16.dp,
                isDanger = true,
                clickSound = Sounds.closePopup,
                onClick = onBack,
            )
        }
        AeroTextField(
            value = filter,
            onValueChange = { filter = it },
            placeholder = readI18n("rwpp.units.filter"),
            modifier = Modifier.fillMaxWidth(),
            leadingIcon = {
                Icon(Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp))
            },
        )
        AeroDivider()
        when {
            catalog == null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            catalog?.isFailure == true -> Column(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                Text(readI18n("rwpp.units.catalogUnavailable"))
                AeroButton(readI18n("rwpp.units.retryCatalog"), onClick = { retry++ })
            }
            else -> LazyColumnScrollbar(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for ((type, units) in groups) {
                        item(key = "header_${type.name}") {
                            val checked = units.all { it.id in selected }
                            AeroBanUnitHeader(
                                title = readI18n("rwpp.units.movementType.${type.name.lowercase()}"),
                                countText = readI18n("rwpp.units.count", units.size),
                                isExpanded = type in expanded,
                                isChecked = checked,
                                onToggleAll = {
                                    val ids = units.map(RoomUnitProfile::id)
                                    selected = if (checked) selected - ids.toSet() else selected + ids
                                },
                                onHeaderClick = { expanded = if (type in expanded) expanded - type else expanded + type },
                            )
                        }
                        if (type in expanded) {
                            items(units, key = { "unit_${it.id}" }) { unit ->
                                AeroBanUnitCard(unit, unit.id in selected, onCheckedChange = { checked ->
                                    selected = if (checked) selected + unit.id else selected - unit.id
                                })
                            }
                        }
                    }
                }
            }
        }
        AeroDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AeroButton(
                text = readI18n("rwpp.common.resetAll"),
                isDanger = true,
                modifier = Modifier.weight(1f),
                onClick = { onApply(emptySet()) },
            )
            AeroButton(
                text = readI18n("rwpp.units.applyRestrictions"),
                modifier = Modifier.weight(1f),
                onClick = { onApply(selected) },
            )
        }
    }
}

@Composable
private fun AeroBanUnitHeader(
    title: String,
    countText: String,
    isExpanded: Boolean,
    isChecked: Boolean,
    onToggleAll: () -> Unit,
    onHeaderClick: () -> Unit
) {
    AeroPanel(
        borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth().clickable { onHeaderClick() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )

                Text(
                    text = title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontFamily = FontFamily.Monospace
                )

                AeroBadge(
                    text = countText,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            AeroToggleTile(
                label = readI18n(if (isChecked) "rwpp.units.allowAll" else "rwpp.units.banAll"),
                checked = isChecked,
                onCheckedChange = { onToggleAll() }
            )
        }
    }
}

@Composable
private fun AeroBanUnitCard(
    unit: RoomUnitProfile,
    isChecked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    AeroPanel(
        borderColor = if (isChecked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant.copy(
            alpha = 0.4f
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, top = 2.dp, bottom = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = unit.name,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isChecked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "ID: ${unit.id}",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace
                )
            }

            AeroToggleTile(
                label = readI18n(if (isChecked) "rwpp.units.banned" else "rwpp.units.active"),
                checked = isChecked,
                onCheckedChange = onCheckedChange
            )
        }
    }
}
