/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corrodinggames.rts.game.Team
import com.corrodinggames.rts.game.ai.AI
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.coroutines.GameMainDispatcher
import io.github.rwpp.api.coroutines.GameScope
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.game.room.*
import io.github.rwpp.game.room.AeroPlayerAction.*
import io.github.rwpp.api.ui.color.playerNameColor
import io.github.rwpp.api.ui.aero.AeroButton
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AeroToggleTile
import io.github.rwpp.api.ui.scrollbar.LazyColumnScrollbar
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.*
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun AeroPlayerList(onDismiss: () -> Unit) {
    var roster by remember { mutableStateOf(AeroPlayerRoster()) }
    var pending by remember { mutableStateOf<Pair<Team, AeroPlayerAction>?>(null) }
    val rosterIds = remember { IdentityHashMap<Team, Int>() }
    val nextRosterId = remember { intArrayOf(0) }
    LaunchedEffect(Unit) {
        while (isActive) {
            roster = withContext(GameMainDispatcher) { snapshotAeroPlayers(GameEngine.getInstance()) }
            if (pending?.first?.let { player -> roster.rows.none { it.player === player } } == true || !roster.manage) pending =
                null
            delay(250.milliseconds)
        }
    }

    fun act(row: AeroPlayerRow, action: AeroPlayerAction) {
        GameScope.launch { performAeroPlayerAction(GameEngine.getInstance(), row.player, action) }
    }

    val style = io.github.rwpp.api.ui.theme.LocalRwppThemeStyle.current
    val listCardStyle = style.listCard
    val clock = io.github.rwpp.api.ui.theme.LocalRwppThemeClock.current
    val colors = MaterialTheme.colorScheme
    val animationsEnabled = io.github.rwpp.api.ui.core.AeroUiSettings.animationsEnabled
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodyMedium.fontFamily
    val listState = rememberLazyListState()

    AeroPanel(Modifier.widthIn(max = 900.dp).fillMaxWidth(0.94f).fillMaxHeight(0.85f)) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AeroHeaderWithCloseButton("PLAYERS", onDismissRequest = onDismiss)
            LazyColumnScrollbar(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    groupAeroPlayers(roster.rows).forEach { (ally, players) ->
                        item("team-$ally") {
                            val headerShape = style.shapes.compact
                            val headerPainter = listCardStyle.headerBackgroundPainter
                            val headerCtx = io.github.rwpp.api.ui.theme.ThemePanelDrawContext(
                                borderColor = colors.outlineVariant.copy(alpha = 0.5f),
                                accentColor = colors.primary,
                                secondaryColor = colors.secondary,
                                tertiaryColor = colors.tertiary,
                                surfaceColor = colors.surfaceContainerHigh,
                                alpha = 1f,
                                timeSeconds = if (listCardStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
                                animationsEnabled = animationsEnabled,
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(headerShape)
                                    .then(
                                        if (headerPainter != null) {
                                            Modifier.drawBehind { headerPainter.invoke(this, headerCtx) }
                                        } else {
                                            Modifier.background(colors.surfaceContainerHigh.copy(alpha = 0.85f))
                                        }
                                    )
                                    .border(listCardStyle.borderWidth, colors.outlineVariant.copy(alpha = 0.45f), headerShape)
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    if (ally == -3) readI18n("rwpp.common.spectator") else
                                        readI18n("rwpp.ingame.players.team", Team.getLetterForTeamId(ally), players.size),
                                    color = colors.primary,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = controlFont,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        items(players, key = { rosterIds.getOrPut(it.player) { nextRosterId[0]++ } }) { row ->
                            val rowInteraction = remember { MutableInteractionSource() }
                            val isHovered by rowInteraction.collectIsHoveredAsState()
                            val cardShape = style.shapes.control
                            val cardBorderColor = when {
                                isHovered -> colors.primary.copy(alpha = 0.85f)
                                row.local -> colors.primary.copy(alpha = 0.65f)
                                else -> colors.outlineVariant.copy(alpha = 0.42f)
                            }
                            val cardContext = io.github.rwpp.api.ui.theme.ThemeControlDrawContext(
                                accentColor = colors.primary,
                                secondaryColor = colors.secondary,
                                tertiaryColor = colors.tertiary,
                                borderColor = cardBorderColor,
                                surfaceColor = colors.surfaceContainer,
                                isHovered = isHovered,
                                isPressed = false,
                                isSelected = row.local,
                                timeSeconds = if (listCardStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
                                animationsEnabled = animationsEnabled,
                            )
                            val bgPainter = listCardStyle.backgroundPainter
                            val fgPainter = listCardStyle.foregroundPainter
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(cardShape)
                                    .hoverable(rowInteraction)
                                    .then(
                                        if (bgPainter != null) {
                                            Modifier.drawBehind { bgPainter.invoke(this, cardContext) }
                                        } else {
                                            Modifier.background(
                                                if (row.local) colors.primary.copy(alpha = 0.12f)
                                                else colors.surfaceContainer.copy(alpha = 0.56f)
                                            )
                                        }
                                    )
                                    .then(
                                        if (fgPainter != null) {
                                            Modifier.drawWithContent {
                                                drawContent()
                                                fgPainter.invoke(this, cardContext)
                                            }
                                        } else if (listCardStyle.showLeftAccentBar && (isHovered || row.local)) {
                                            Modifier.drawWithContent {
                                                drawContent()
                                                drawRect(
                                                    color = colors.primary,
                                                    size = Size(3.dp.toPx(), size.height),
                                                )
                                            }
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .border(listCardStyle.borderWidth, cardBorderColor, cardShape)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        Modifier
                                            .size(4.dp, 24.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(Color(row.color))
                                    )
                                    Text(
                                        row.name,
                                        Modifier.weight(1f),
                                        color = playerNameColor(
                                            row.nameColor, colors.surface, colors.onSurface,
                                        ),
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = controlFont,
                                    )
                                    Text(
                                        row.ping,
                                        color = pingColor(row.pingMs),
                                        fontSize = 12.sp,
                                        fontFamily = controlFont,
                                    )
                                }
                                val tags = listOfNotNull(
                                    if (row.local) readI18n("rwpp.ingame.players.you") else null,
                                    if (row.ai) readI18n("rwpp.ingame.players.ai") else null,
                                    if (row.defeated) readI18n("rwpp.ingame.players.defeated") else null,
                                    if (row.shared) readI18n("rwpp.multiplayer.room.sharedControl") else null
                                ).joinToString(" · ")
                                if (tags.isNotEmpty()) {
                                    Text(
                                        tags,
                                        color = colors.onSurfaceVariant,
                                        fontSize = 11.sp,
                                        fontFamily = controlFont,
                                    )
                                }
                                if (!row.local && !row.ai) {
                                    ChatMute.observeRevision()
                                    val muted = ChatMute.isMuted(row.player)
                                    AeroToggleTile(
                                        readI18n("rwpp.chat.mutePlayer"), muted,
                                        { ChatMute.setMuted(row.player, it) })
                                }

                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    if (roster.host && !row.local) {
                                        if (row.ai && row.player is AI) {
                                            val aiPaused = remember(pending) { row.player.aiUpdatePaused }
                                            AeroButton(
                                                readI18n(
                                                    if (aiPaused)
                                                        "rwpp.multiplayer.room.aiResume"
                                                    else "rwpp.multiplayer.room.aiPause"
                                                ), isDanger = true,
                                                onClick = {
                                                    pending = row.player to PAUSE_OR_RESUME_AI
                                                }
                                            )
                                        } else {
                                            AeroButton(
                                                readI18n("rwpp.multiplayer.room.kick"), isDanger = true,
                                                onClick = { pending = row.player to KICK })
                                        }
                                    }

                                    if (roster.host && row.ally != -3 && !row.defeated && !roster.surrenderDisabled) {
                                        AeroButton(
                                            readI18n("menus.ingame.surrender"), isDanger = true,
                                            onClick = { pending = row.player to SURRENDER })
                                    }

                                    if (roster.host || row.local) AeroToggleTile(
                                        readI18n("rwpp.multiplayer.room.sharedControl"), row.shared,
                                        { act(row, SHARED_CONTROL) })
                                }
                            }
                        }
                    }
                }
            }
            pending?.let { (player, action) ->
                val name = roster.rows.firstOrNull { it.player === player }?.name.orEmpty()
                val label =
                    readI18n(
                        when (action) {
                            KICK -> "rwpp.multiplayer.room.kick"
                            SURRENDER -> "menus.ingame.surrender"
                            PAUSE_OR_RESUME_AI -> if ((player as AI).aiUpdatePaused)
                                "rwpp.multiplayer.room.aiResume"
                            else "rwpp.multiplayer.room.aiPause"

                            SHARED_CONTROL -> error("")
                        }
                    )
                Text(readI18n("rwpp.ingame.players.confirm", label, name), color = MaterialTheme.colorScheme.error)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AeroButton(readI18n("rwpp.common.confirm"), isDanger = true, onClick = {
                        pending = null
                        GameScope.launch { performAeroPlayerAction(GameEngine.getInstance(), player, action) }
                    })
                    AeroButton(readI18n("rwpp.common.cancel"), onClick = { pending = null })
                }
            }
        }
    }
}

