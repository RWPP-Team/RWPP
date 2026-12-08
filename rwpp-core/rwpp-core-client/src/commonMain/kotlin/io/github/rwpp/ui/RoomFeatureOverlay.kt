/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.rwpp.api.game.mode.RoomFeatureAction
import io.github.rwpp.api.game.mode.RoomFeatureKey
import io.github.rwpp.api.game.mode.RoomFeatureSession
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.appKoin
import io.github.rwpp.config.Settings
import io.github.rwpp.api.ui.aero.AeroButton
import io.github.rwpp.api.ui.aero.AeroHeader
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AeroToggleTile

internal const val DIPLOMACY_ACTIONS_ID = "diplomacy_actions"

@Composable
internal fun RoomFeatureOverlay(session: RoomFeatureSession) {
    val boards by session.boards.collectAsState()
    if (boards.keys.none { !it.isDiplomacyBoard() }) return
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.TopCenter).padding(top = 44.dp).widthIn(max = 300.dp)
                .heightIn(max = 250.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for ((id, board) in boards) if (!id.isDiplomacyBoard()) key(id) {
                FeaturePanel(session, id, board)
            }
        }
    }
}

@Composable
internal fun DiplomacyHud(session: RoomFeatureSession, selected: com.corrodinggames.rts.game.units.Unit?, editing: Boolean, visible: Boolean) {
    if (!visible && !editing) return
    val boards by session.boards.collectAsState()
    val entry = boards.entries.firstOrNull { it.key.isDiplomacyBoard() } ?: return
    val viewer = com.corrodinggames.rts.gameFramework.GameEngine.getInstance()?.playerTeam
    val unit = selected?.takeIf { !it.dead && viewer != null && it.team !== viewer && it.team?.teamId?.let { id -> id >= 0 } == true && it.isVisibleToTeam(viewer) }
    val reporter = io.github.rwpp.api.extension.DiplomacySelection.report
    androidx.compose.runtime.LaunchedEffect(reporter, unit?.id, unit?.team?.teamId) { reporter?.invoke(unit) }
    val relation = entry.value.rows.singleOrNull()?.takeIf { it.label.toLongOrNull() == unit?.id && unit != null }
    val pending = entry.value.actions.filter { it.id.startsWith("accept_") || it.id.startsWith("reject_") }
    val handover = entry.value.actions.filter { it.id == "handover" || it.id == "diplomacy" || it.id.startsWith("transfer_") || it.id.startsWith("ai_") || it.id.startsWith("page_") }
    val teamId = unit?.team?.teamId
    var expanded by remember(session, unit?.id, teamId) { mutableStateOf(false) }
    val animations = appKoin.get<Settings>().hudAnimations
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (relation != null) Text("${relation.value} · ${localize(relation.valueKey, relation.value)}", color = diplomacyColor(relation.valueKey))
        if (relation != null || editing) AeroToggleTile(diplomacyHudLabel(), expanded || editing, { expanded = it }, enabled = !editing)
        if (!expanded && !editing && (pending.isNotEmpty() || handover.isNotEmpty())) {
            Column(Modifier.heightIn(max = 275.dp).verticalScroll(rememberScrollState())) {
                FeaturePanel(session, entry.key, entry.value.copy(rows = emptyList(), actions = handover + pending,
                    title = if (handover.any { it.id == "diplomacy" }) "AREA HANDOVER" else "DIPLOMACY"), editing)
            }
        }
        AnimatedVisibility((expanded && relation != null) || editing,
            enter = if (animations && !editing) fadeIn() else EnterTransition.None,
            exit = if (animations && !editing) fadeOut() else ExitTransition.None,
        ) {
            Column(Modifier.heightIn(max = 275.dp).verticalScroll(rememberScrollState())) {
                val actions = if (relation != null) entry.value.actions.filter { action ->
                    action in pending || action.id.split('_').getOrNull(1)?.toIntOrNull() == teamId
                } else emptyList()
                FeaturePanel(session, entry.key, entry.value.copy(rows = emptyList(), actions = actions), editing)
            }
        }
    }
}

internal fun diplomacyHudLabel(): String = localize("rwpp.diplomacy.hud.actions", "Diplomacy")

@Composable
private fun FeaturePanel(session: RoomFeatureSession, id: RoomFeatureKey, board: io.github.rwpp.api.game.mode.RoomFeatureBoard, editing: Boolean = false) {
    val diplomacy = id.isDiplomacyBoard()
    AeroPanel {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AeroHeader(board.title, color = if (diplomacy) Color.White else MaterialTheme.colorScheme.primary)
            if (board.notice.isNotEmpty() || board.noticeKey != null) {
                Text(localize(board.noticeKey, board.notice), color = if (diplomacy) Color.White else Color.Unspecified,
                    style = MaterialTheme.typography.bodySmall)
            }
            for (row in board.rows) {
                val label = localize(row.labelKey, row.label)
                val value = localize(row.valueKey, row.value)
                Text("$label  $value", color = if (diplomacy) diplomacyColor(row.labelKey ?: row.valueKey) else Color.Unspecified,
                    style = MaterialTheme.typography.bodySmall)
            }
            for (action in board.actions) key(action.id) {
                val click = { if (!editing) session.requestAction(id, action.id) }
                if (diplomacy) {
                    val color = diplomacyColor(action.labelKey ?: action.id.substringBefore('_'))
                    MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(onSurface = color, onSurfaceVariant = color)) {
                        AeroButton(localizedActionLabel(action), click, accentColor = color, enabled = !editing)
                    }
                } else AeroButton(localizedActionLabel(action), click)
            }
        }
    }
}

private fun diplomacyColor(key: String?): Color = when (key?.substringAfterLast('.')) {
    "accept" -> Color(0xff90f0a6)
    "reject" -> Color(0xffffc09a)
    "war" -> Color(0xffff8994)
    "ceasefire", "nonAggression" -> Color(0xffffd76f)
    "alliance" -> Color(0xff7de8c4)
    "vassalage", "vassal" -> Color(0xffd5acff)
    "economy" -> Color(0xffb9ee78)
    "tribute" -> Color(0xffe9ee91)
    "sharedControl" -> Color(0xff82eaff)
    "transfer", "transferArea", "territory" -> Color(0xff8dbbff)
    "ai", "newAi", "handoverAi" -> Color(0xffa8a8ff)
    "freeze" -> Color(0xffa3d8ff)
    "unfreeze" -> Color(0xffffcc88)
    "operation" -> Color(0xffffa99f)
    else -> Color(0xffe3eefb)
}

private fun localizedActionLabel(action: RoomFeatureAction): String = localize(action.labelKey, action.label)

private fun localize(key: String?, fallback: String): String {
    if (key == null) return fallback
    val localized = runCatching { readI18n(key) }.getOrNull()
    return localized?.takeIf { it.isNotBlank() && it != key } ?: fallback
}

internal fun RoomFeatureKey.isDiplomacyBoard(): Boolean = id == "rwpp:diplomacy-panel"
