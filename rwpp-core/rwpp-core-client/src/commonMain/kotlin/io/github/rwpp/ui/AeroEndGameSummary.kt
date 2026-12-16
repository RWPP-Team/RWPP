/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroBadge
import io.github.rwpp.api.ui.aero.AeroButton
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroHeader
import io.github.rwpp.api.ui.aero.AeroIconButton
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.aero.AeroTabRow
import io.github.rwpp.api.ui.aero.AnimatedAlertDialog
import io.github.rwpp.api.ui.core.LocalWindowManager
import io.github.rwpp.api.ui.core.WindowManager
import io.github.rwpp.api.ui.theme.LocalRwppThemeStyle
import io.github.rwpp.game.hud.EndGameAllianceRow
import io.github.rwpp.game.hud.EndGameChartDataset
import io.github.rwpp.game.hud.EndGameChartMetric
import io.github.rwpp.game.hud.EndGameHistorySeries
import io.github.rwpp.game.hud.EndGamePlayerRow
import io.github.rwpp.game.hud.EndGameSummarySnapshot
import io.github.rwpp.game.hud.formatEndGameCompactAxisValue
import io.github.rwpp.game.hud.formatEndGameDuration
import io.github.rwpp.game.hud.formatEndGameKdRatio
import io.github.rwpp.game.hud.formatEndGameMetricValue
import io.github.rwpp.sound.Sounds
import kotlin.math.roundToInt

private val VictoryAccentGreen = Color(0xFF34D399)

internal class EndGameSummaryUiState {
    var selectedTab by mutableIntStateOf(0)
    var scoreboardByAlliance by mutableStateOf(false)
    var selectedMetric by mutableStateOf(EndGameChartMetric.TOTAL_VALUE)
    var relativeScale by mutableStateOf(false)
    var chartByAlliance by mutableStateOf(false)
    var highlightedSeriesKey by mutableStateOf<String?>(null)
    var confirmReturnRoom by mutableStateOf(false)

    fun reset() {
        selectedTab = 0
        scoreboardByAlliance = false
        selectedMetric = EndGameChartMetric.TOTAL_VALUE
        relativeScale = false
        chartByAlliance = false
        highlightedSeriesKey = null
        confirmReturnRoom = false
    }
}

@Composable
internal fun AeroEndGameSummaryOverlay(
    visible: Boolean,
    snapshot: EndGameSummarySnapshot?,
    uiState: EndGameSummaryUiState,
    onKeepPlaying: () -> Unit,
    onFinishGame: () -> Unit,
    onNextMission: () -> Unit,
    onReturnToBattleroom: () -> Unit,
    onOpenPauseMenu: () -> Unit,
) {
    val activeSnapshot = snapshot ?: return

    AnimatedAlertDialog(
        visible = visible,
        onDismissRequest = {},
        enableDismiss = false,
        isDanger = activeSnapshot.outcome.isDefeatTone,
    ) {
        EndGameSummaryPanel(
            snapshot = activeSnapshot,
            uiState = uiState,
            onKeepPlaying = onKeepPlaying,
            onFinishGame = onFinishGame,
            onNextMission = onNextMission,
            onRequestReturnRoom = { uiState.confirmReturnRoom = true },
            onOpenPauseMenu = onOpenPauseMenu,
        )
    }

    AnimatedAlertDialog(
        visible = visible && uiState.confirmReturnRoom && activeSnapshot.canReturnToBattleroom,
        onDismissRequest = { uiState.confirmReturnRoom = false },
    ) { dismiss ->
        AeroPanel(Modifier.widthIn(max = 460.dp).fillMaxWidth(0.9f)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AeroHeader(
                    title = "RETURN TO ROOM",
                    tag = "CONFIRMATION",
                )
                Text(
                    text = readI18n("rwpp.ingame.returnRoomNotice"),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 13.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AeroButton(
                        text = readI18n("rwpp.common.confirm"),
                        subText = "CONFIRM",
                        onClick = {
                            uiState.confirmReturnRoom = false
                            dismiss()
                            onReturnToBattleroom()
                        },
                        modifier = Modifier.weight(1f),
                    )
                    AeroButton(
                        text = readI18n("rwpp.common.cancel"),
                        subText = "CANCEL",
                        onClick = {
                            uiState.confirmReturnRoom = false
                            dismiss()
                        },
                        modifier = Modifier.weight(1f),
                        clickSound = Sounds.cancel,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EndGameSummaryPanel(
    snapshot: EndGameSummarySnapshot,
    uiState: EndGameSummaryUiState,
    onKeepPlaying: () -> Unit,
    onFinishGame: () -> Unit,
    onNextMission: () -> Unit,
    onRequestReturnRoom: () -> Unit,
    onOpenPauseMenu: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val windowManager = LocalWindowManager.current
    val accentColor = when {
        snapshot.outcome.isDefeatTone -> colors.error
        snapshot.outcome.isVictoryTone -> colors.primary
        else -> colors.secondary
    }

    val pulseTransition = rememberInfiniteTransition(label = "endGamePulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(1400), RepeatMode.Reverse),
        label = "endGamePulseAlpha",
    )

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        val compact = windowManager == WindowManager.Small ||
            maxWidth < 720.dp ||
            maxHeight < 520.dp

        val panelModifier = if (compact) {
            Modifier
                .fillMaxWidth(0.98f)
                .fillMaxHeight(0.96f)
        } else {
            Modifier
                .widthIn(max = 980.dp)
                .fillMaxWidth(0.92f)
                .heightIn(max = 720.dp)
        }

        AeroPanel(
            modifier = panelModifier,
            borderColor = accentColor.copy(alpha = 0.72f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (compact) 12.dp else 20.dp, vertical = if (compact) 10.dp else 16.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
            ) {
                // Header
                EndGameHeaderBar(
                    snapshot = snapshot,
                    accentColor = accentColor,
                    pulseAlpha = pulseAlpha,
                    compact = compact,
                    onOpenPauseMenu = onOpenPauseMenu,
                )

                // View tabs (Summary vs Graphs)
                if (snapshot.hasHistoryGraphs) {
                    val tabs = listOf(
                        readI18n("rwpp.endGame.tab.summary"),
                        readI18n("rwpp.endGame.tab.graphs"),
                    )
                    AeroTabRow(
                        selectedTabIndex = uiState.selectedTab.coerceIn(0, tabs.lastIndex),
                        tabs = tabs,
                        onTabSelected = { index ->
                            uiState.selectedTab = index
                            Sounds.playSound(Sounds.select)
                        },
                        accentColor = accentColor,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // Main scrollable body
                val bodyScroll = rememberScrollState()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = compact || uiState.selectedTab == 1)
                        .verticalScroll(bodyScroll),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
                ) {
                    if (uiState.selectedTab == 1 && snapshot.hasHistoryGraphs) {
                        EndGameGraphsSection(
                            snapshot = snapshot,
                            uiState = uiState,
                            accentColor = accentColor,
                            compact = compact,
                        )
                    } else {
                        EndGameSummarySection(
                            snapshot = snapshot,
                            uiState = uiState,
                            accentColor = accentColor,
                            compact = compact,
                        )
                    }
                }

                AeroDivider(color = accentColor.copy(alpha = 0.45f))

                // Footer action buttons (always visible & reachable)
                EndGameActionFooter(
                    snapshot = snapshot,
                    accentColor = accentColor,
                    compact = compact,
                    onKeepPlaying = onKeepPlaying,
                    onFinishGame = onFinishGame,
                    onNextMission = onNextMission,
                    onRequestReturnRoom = onRequestReturnRoom,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EndGameHeaderBar(
    snapshot: EndGameSummarySnapshot,
    accentColor: Color,
    pulseAlpha: Float,
    compact: Boolean,
    onOpenPauseMenu: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 4.dp, height = if (compact) 30.dp else 36.dp)
                    .background(accentColor.copy(alpha = pulseAlpha))
            )
            Column(modifier = Modifier.weight(1f)) {
                AeroHeader(
                    title = snapshot.outcome.aeroTitle,
                    tag = if (compact) null else "AFTER_ACTION_REPORT",
                    color = accentColor,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = snapshot.mapDisplayName,
                        color = colors.onSurface,
                        fontSize = if (compact) 12.sp else 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = "· ${readI18n(snapshot.outcome.i18nKey)}",
                        color = accentColor,
                        fontSize = if (compact) 11.sp else 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            AeroIconButton(
                painter = rememberVectorPainter(Icons.Default.Menu),
                onClick = onOpenPauseMenu,
                contentDescription = readI18n("rwpp.common.menu"),
                size = 32.dp,
                iconSize = 18.dp,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AeroBadge(text = snapshot.outcome.badgeText, color = accentColor)
            AeroBadge(text = snapshot.matchKind.badgeText, color = colors.secondary)
            AeroBadge(
                text = "TIME ${formatEndGameDuration(snapshot.durationMillis)}",
                color = colors.primary,
            )
            if (snapshot.survivalWave != null) {
                AeroBadge(
                    text = "WAVE ${snapshot.survivalWave}",
                    color = colors.tertiary,
                )
            }
            if (!snapshot.survivalDifficulty.isNullOrBlank()) {
                AeroBadge(
                    text = snapshot.survivalDifficulty.uppercase(),
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun EndGameSummarySection(
    snapshot: EndGameSummarySnapshot,
    uiState: EndGameSummaryUiState,
    accentColor: Color,
    compact: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val local = snapshot.localPlayer

    if (local != null) {
        val kpiDurationTitle = readI18n("rwpp.matchHistory.duration")
        val kpiDurationValue = formatEndGameDuration(snapshot.durationMillis)
        val kpiDurationDetail = when {
            snapshot.survivalWave != null && !snapshot.survivalDifficulty.isNullOrBlank() ->
                readI18n("rwpp.endGame.survivalWaveDetail", snapshot.survivalWave, snapshot.survivalDifficulty)
            snapshot.survivalWave != null ->
                readI18n("rwpp.endGame.survivalWaveOnly", snapshot.survivalWave)
            else -> snapshot.mapDisplayName
        }

        val kpiKillsTitle = readI18n("rwpp.endGame.destroyed")
        val kpiKillsDetail = readI18n(
            "rwpp.matchHistory.kills.value",
            local.unitsKilled,
            local.buildingsKilled,
            local.experimentalsKilled,
        )

        val kpiLossesTitle = readI18n("rwpp.endGame.lost")
        val kpiLossesDetail = readI18n(
            "rwpp.matchHistory.losses.value",
            local.unitsLost,
            local.buildingsLost,
            local.experimentalsLost,
        )

        val kpiKdTitle = readI18n("rwpp.matchHistory.unitKd")
        val kpiKdValue = formatEndGameKdRatio(local.combatKilled, local.combatLost)
        val kpiKdDetail = "${formatEndGameMetricValue(EndGameChartMetric.INCOME, local.income)} · ${
            formatEndGameMetricValue(EndGameChartMetric.TOTAL_VALUE, local.credits.roundToInt())
        }"

        if (compact) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EndGameKpiCard(
                        badge = "TIME",
                        label = kpiDurationTitle,
                        value = kpiDurationValue,
                        detail = kpiDurationDetail,
                        accent = accentColor,
                        modifier = Modifier.weight(1f),
                    )
                    EndGameKpiCard(
                        badge = "K/D",
                        label = kpiKdTitle,
                        value = kpiKdValue,
                        detail = kpiKdDetail,
                        accent = if (snapshot.outcome.isVictoryTone) VictoryAccentGreen else colors.secondary,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EndGameKpiCard(
                        badge = "KILLS",
                        label = kpiKillsTitle,
                        value = local.totalKilled.toString(),
                        detail = kpiKillsDetail,
                        accent = colors.primary,
                        modifier = Modifier.weight(1f),
                    )
                    EndGameKpiCard(
                        badge = "LOSSES",
                        label = kpiLossesTitle,
                        value = local.totalLost.toString(),
                        detail = kpiLossesDetail,
                        accent = colors.error,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EndGameKpiCard(
                    badge = "TIME",
                    label = kpiDurationTitle,
                    value = kpiDurationValue,
                    detail = kpiDurationDetail,
                    accent = accentColor,
                    modifier = Modifier.weight(1f),
                )
                EndGameKpiCard(
                    badge = "KILLS",
                    label = kpiKillsTitle,
                    value = local.totalKilled.toString(),
                    detail = kpiKillsDetail,
                    accent = colors.primary,
                    modifier = Modifier.weight(1f),
                )
                EndGameKpiCard(
                    badge = "LOSSES",
                    label = kpiLossesTitle,
                    value = local.totalLost.toString(),
                    detail = kpiLossesDetail,
                    accent = colors.error,
                    modifier = Modifier.weight(1f),
                )
                EndGameKpiCard(
                    badge = "K/D",
                    label = kpiKdTitle,
                    value = kpiKdValue,
                    detail = kpiKdDetail,
                    accent = if (snapshot.outcome.isVictoryTone) VictoryAccentGreen else colors.secondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    // Combat Ledger (all players or alliances)
    if (snapshot.players.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "COMBAT LEDGER",
                    color = accentColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 1.2.sp,
                )
                Text(
                    text = readI18n("rwpp.endGame.scoreboard"),
                    color = colors.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
            if (snapshot.hasMultipleAlliances) {
                AeroSegmentedChipPair(
                    leftLabel = readI18n("rwpp.observer.group.player"),
                    rightLabel = readI18n("rwpp.observer.group.allyGroup"),
                    rightSelected = uiState.scoreboardByAlliance,
                    accentColor = accentColor,
                    onSelectRight = {
                        uiState.scoreboardByAlliance = it
                        Sounds.playSound(Sounds.select)
                    },
                )
            }
        }

        if (uiState.scoreboardByAlliance && snapshot.alliances.isNotEmpty()) {
            AllianceScoreboardTable(
                alliances = snapshot.alliances,
                accentColor = accentColor,
                compact = compact,
            )
        } else {
            PlayerScoreboardTable(
                players = snapshot.players,
                accentColor = accentColor,
                compact = compact,
            )
        }
    }
}

@Composable
private fun EndGameKpiCard(
    badge: String,
    label: String,
    value: String,
    detail: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = LocalRwppThemeStyle.current.shapes.compact
    Column(
        modifier = modifier
            .clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.55f))
            .border(1.dp, accent.copy(alpha = 0.35f), shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                color = colors.onSurfaceVariant,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(4.dp))
            AeroBadge(text = badge, color = accent)
        }
        Text(
            text = value,
            color = colors.onSurface,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = detail,
            color = colors.onSurfaceVariant,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PlayerScoreboardTable(
    players: List<EndGamePlayerRow>,
    accentColor: Color,
    compact: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val shape = LocalRwppThemeStyle.current.shapes.compact

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceContainerLowest.copy(alpha = 0.55f))
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.45f), shape)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!compact) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceContainerHigh.copy(alpha = 0.65f))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = readI18n("rwpp.endGame.col.commander"),
                    modifier = Modifier.weight(2.2f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurfaceVariant,
                )
                ScoreColumnHeader(readI18n("rwpp.endGame.col.units"), Modifier.weight(1f))
                ScoreColumnHeader(readI18n("rwpp.endGame.col.buildings"), Modifier.weight(1f))
                ScoreColumnHeader(readI18n("rwpp.endGame.col.experimentals"), Modifier.weight(1f))
                ScoreColumnHeader("K/D", Modifier.weight(0.75f))
                ScoreColumnHeader(readI18n("gui.leaderboard.type.income"), Modifier.weight(0.95f))
            }
        }

        players.forEach { row ->
            val teamColor = Color(row.colorArgb)
            val rowBg = when {
                row.isLocal -> accentColor.copy(alpha = 0.14f)
                row.eliminated -> colors.surfaceVariant.copy(alpha = 0.14f)
                else -> colors.surfaceContainerHigh.copy(alpha = 0.25f)
            }
            if (compact) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(rowBg)
                        .border(
                            width = if (row.isLocal) 1.dp else 0.5.dp,
                            color = if (row.isLocal) accentColor.copy(alpha = 0.55f) else colors.outlineVariant.copy(alpha = 0.25f),
                            shape = shape,
                        )
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(3.dp, 18.dp).background(teamColor))
                        Text(
                            text = row.name,
                            color = if (row.eliminated) colors.onSurfaceVariant else colors.onSurface,
                            fontSize = 12.sp,
                            fontWeight = if (row.isLocal) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        PlayerRowBadges(row, accentColor)
                    }
                    if (!row.isSpectator) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            CompactStatPair(
                                label = readI18n("rwpp.endGame.col.units"),
                                value = "${row.unitsKilled}/${row.unitsLost}",
                            )
                            CompactStatPair(
                                label = readI18n("rwpp.endGame.col.buildings"),
                                value = "${row.buildingsKilled}/${row.buildingsLost}",
                            )
                            CompactStatPair(
                                label = readI18n("rwpp.endGame.col.experimentals"),
                                value = "${row.experimentalsKilled}/${row.experimentalsLost}",
                            )
                            CompactStatPair(
                                label = "K/D",
                                value = formatEndGameKdRatio(row.combatKilled, row.combatLost),
                            )
                            CompactStatPair(
                                label = readI18n("gui.leaderboard.type.income"),
                                value = formatEndGameMetricValue(EndGameChartMetric.INCOME, row.income),
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(rowBg)
                        .border(
                            width = if (row.isLocal) 1.dp else 0.dp,
                            color = if (row.isLocal) accentColor.copy(alpha = 0.5f) else Color.Transparent,
                            shape = shape,
                        )
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(2.2f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(3.dp, 18.dp).background(teamColor))
                        Text(
                            text = row.name,
                            color = if (row.eliminated) colors.onSurfaceVariant else colors.onSurface,
                            fontSize = 12.sp,
                            fontWeight = if (row.isLocal) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        PlayerRowBadges(row, accentColor)
                    }
                    if (row.isSpectator) {
                        Text(
                            text = readI18n("rwpp.matchHistory.observer"),
                            modifier = Modifier.weight(4.7f),
                            textAlign = TextAlign.End,
                            color = colors.onSurfaceVariant,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    } else {
                        ScoreKillLossCell(row.unitsKilled, row.unitsLost, Modifier.weight(1f))
                        ScoreKillLossCell(row.buildingsKilled, row.buildingsLost, Modifier.weight(1f))
                        ScoreKillLossCell(row.experimentalsKilled, row.experimentalsLost, Modifier.weight(1f))
                        Text(
                            text = formatEndGameKdRatio(row.combatKilled, row.combatLost),
                            modifier = Modifier.weight(0.75f),
                            textAlign = TextAlign.End,
                            color = colors.onSurface,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            text = formatEndGameMetricValue(EndGameChartMetric.INCOME, row.income),
                            modifier = Modifier.weight(0.95f),
                            textAlign = TextAlign.End,
                            color = colors.primary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AllianceScoreboardTable(
    alliances: List<EndGameAllianceRow>,
    accentColor: Color,
    compact: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val shape = LocalRwppThemeStyle.current.shapes.compact

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceContainerLowest.copy(alpha = 0.55f))
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.45f), shape)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!compact) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceContainerHigh.copy(alpha = 0.65f))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = readI18n("rwpp.observer.group.allyGroup"),
                    modifier = Modifier.weight(2.2f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurfaceVariant,
                )
                ScoreColumnHeader(readI18n("rwpp.endGame.col.units"), Modifier.weight(1f))
                ScoreColumnHeader(readI18n("rwpp.endGame.col.buildings"), Modifier.weight(1f))
                ScoreColumnHeader(readI18n("rwpp.endGame.col.experimentals"), Modifier.weight(1f))
                ScoreColumnHeader("K/D", Modifier.weight(0.75f))
                ScoreColumnHeader(readI18n("gui.leaderboard.type.income"), Modifier.weight(0.95f))
            }
        }

        alliances.forEach { row ->
            val teamColor = Color(row.colorArgb)
            val title = readI18n("rwpp.ingame.players.team", row.allyLetter, row.memberCount)
            val rowBg = when {
                row.isLocalAlliance -> accentColor.copy(alpha = 0.14f)
                row.eliminated -> colors.surfaceVariant.copy(alpha = 0.14f)
                else -> colors.surfaceContainerHigh.copy(alpha = 0.25f)
            }
            if (compact) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(rowBg)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(3.dp, 18.dp).background(teamColor))
                        Text(
                            text = title,
                            color = colors.onSurface,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        if (row.eliminated) {
                            AeroBadge(text = "OUT", color = colors.error)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        CompactStatPair(readI18n("rwpp.endGame.col.units"), "${row.unitsKilled}/${row.unitsLost}")
                        CompactStatPair(readI18n("rwpp.endGame.col.buildings"), "${row.buildingsKilled}/${row.buildingsLost}")
                        CompactStatPair(readI18n("rwpp.endGame.col.experimentals"), "${row.experimentalsKilled}/${row.experimentalsLost}")
                        CompactStatPair("K/D", formatEndGameKdRatio(row.combatKilled, row.combatLost))
                        CompactStatPair(readI18n("gui.leaderboard.type.income"), formatEndGameMetricValue(EndGameChartMetric.INCOME, row.income))
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(rowBg)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(2.2f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(3.dp, 18.dp).background(teamColor))
                        Text(
                            text = title,
                            color = colors.onSurface,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (row.eliminated) {
                            AeroBadge(text = "OUT", color = colors.error)
                        }
                    }
                    ScoreKillLossCell(row.unitsKilled, row.unitsLost, Modifier.weight(1f))
                    ScoreKillLossCell(row.buildingsKilled, row.buildingsLost, Modifier.weight(1f))
                    ScoreKillLossCell(row.experimentalsKilled, row.experimentalsLost, Modifier.weight(1f))
                    Text(
                        text = formatEndGameKdRatio(row.combatKilled, row.combatLost),
                        modifier = Modifier.weight(0.75f),
                        textAlign = TextAlign.End,
                        color = colors.onSurface,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        text = formatEndGameMetricValue(EndGameChartMetric.INCOME, row.income),
                        modifier = Modifier.weight(0.95f),
                        textAlign = TextAlign.End,
                        color = colors.primary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerRowBadges(row: EndGamePlayerRow, accentColor: Color) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!row.isSpectator) {
            AeroBadge(text = "T-${row.allyLetter}", color = colors.secondary)
        }
        if (row.isLocal) {
            AeroBadge(text = "YOU", color = accentColor)
        }
        if (row.isAI) {
            AeroBadge(text = "AI", color = colors.onSurfaceVariant)
        }
        if (row.isSpectator) {
            AeroBadge(text = "SPEC", color = colors.onSurfaceVariant)
        } else if (row.eliminated) {
            AeroBadge(text = "OUT", color = colors.error)
        }
    }
}

@Composable
private fun ScoreColumnHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        textAlign = TextAlign.End,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ScoreKillLossCell(kills: Int, losses: Int, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = kills.toString(),
            color = if (kills > 0) VictoryAccentGreen else colors.onSurfaceVariant,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            text = "/",
            color = colors.onSurfaceVariant.copy(alpha = 0.6f),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        Text(
            text = losses.toString(),
            color = if (losses > 0) colors.error.copy(alpha = 0.9f) else colors.onSurfaceVariant,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun CompactStatPair(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.Start) {
        Text(text = label, color = colors.onSurfaceVariant, fontSize = 9.sp, maxLines = 1)
        Text(
            text = value,
            color = colors.onSurface,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EndGameGraphsSection(
    snapshot: EndGameSummarySnapshot,
    uiState: EndGameSummaryUiState,
    accentColor: Color,
    compact: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val canGroupByAlliance = snapshot.allianceCharts.values.any { it.hasData } && snapshot.alliances.isNotEmpty()
    val useAlliance = uiState.chartByAlliance && canGroupByAlliance
    val chartMap = if (useAlliance) snapshot.allianceCharts else snapshot.playerCharts
    val dataset = chartMap[uiState.selectedMetric]
        ?: EndGameChartDataset(uiState.selectedMetric, emptyList(), 0, 0, 0, emptyList())

    var scrubTimeMs by remember(dataset) { mutableStateOf<Int?>(null) }

    // Metric buttons + Scale & Grouping toggles
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EndGameChartMetric.entries.forEach { metric ->
                val selected = uiState.selectedMetric == metric
                AeroSelectableChip(
                    label = readI18n(metric.i18nKey),
                    badge = metric.shortBadge,
                    selected = selected,
                    accentColor = accentColor,
                    onClick = {
                        uiState.selectedMetric = metric
                        Sounds.playSound(Sounds.select)
                    },
                )
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AeroSegmentedChipPair(
                leftLabel = readI18n("rwpp.endGame.graph.absolute"),
                rightLabel = readI18n("rwpp.endGame.graph.relative"),
                rightSelected = uiState.relativeScale,
                accentColor = accentColor,
                onSelectRight = {
                    uiState.relativeScale = it
                    Sounds.playSound(Sounds.select)
                },
            )
            if (canGroupByAlliance) {
                AeroSegmentedChipPair(
                    leftLabel = readI18n("rwpp.observer.group.player"),
                    rightLabel = readI18n("rwpp.observer.group.allyGroup"),
                    rightSelected = useAlliance,
                    accentColor = colors.secondary,
                    onSelectRight = {
                        uiState.chartByAlliance = it
                        uiState.highlightedSeriesKey = null
                        Sounds.playSound(Sounds.select)
                    },
                )
            }
        }
    }

    if (!dataset.hasData) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp)
                .background(colors.surfaceContainerLowest.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = readI18n("rwpp.endGame.graph.noData"),
                color = colors.onSurfaceVariant,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        return
    }

    // Scrub readout strip
    val activeTimeMs = scrubTimeMs ?: dataset.maxTimeMs
    val activeSlice = if (uiState.relativeScale) {
        val idx = dataset.sliceIndexAtTime(activeTimeMs)
        dataset.relativeSlices.getOrNull(idx)
    } else null

    val shape = LocalRwppThemeStyle.current.shapes.compact
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.45f))
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.35f), shape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AeroBadge(text = "TELEMETRY", color = accentColor)
            Text(
                text = readI18n(dataset.metric.i18nKey),
                color = colors.onSurface,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = if (scrubTimeMs != null) {
                "T = ${formatEndGameDuration(activeTimeMs.toLong())}"
            } else {
                readI18n("rwpp.endGame.graph.scrubHint", formatEndGameDuration(dataset.maxTimeMs.toLong()))
            },
            color = if (scrubTimeMs != null) accentColor else colors.onSurfaceVariant,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
    }

    // Interactive Chart Canvas with Y/X axis labels
    val chartHeight = if (compact) 210.dp else 280.dp
    val yAxisLabels = remember(dataset, uiState.relativeScale) {
        if (uiState.relativeScale) {
            listOf("100%", "75%", "50%", "25%", "0%")
        } else {
            val minV = dataset.minValue
            val maxV = maxOf(dataset.maxValue, minV + 1)
            val span = maxV - minV
            listOf(
                formatEndGameCompactAxisValue(dataset.metric, maxV),
                formatEndGameCompactAxisValue(dataset.metric, minV + (span * 3) / 4),
                formatEndGameCompactAxisValue(dataset.metric, minV + span / 2),
                formatEndGameCompactAxisValue(dataset.metric, minV + span / 4),
                formatEndGameCompactAxisValue(dataset.metric, minV),
            )
        }
    }

    val xAxisLabels = remember(dataset.maxTimeMs) {
        val total = dataset.maxTimeMs.coerceAtLeast(1)
        listOf(
            formatEndGameDuration(0L),
            formatEndGameDuration(total / 4L),
            formatEndGameDuration(total / 2L),
            formatEndGameDuration((total * 3L) / 4L),
            formatEndGameDuration(total.toLong()),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceContainerLowest.copy(alpha = 0.72f))
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.45f), shape)
            .padding(start = 8.dp, end = 12.dp, top = 10.dp, bottom = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(chartHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.width(if (compact) 46.dp else 56.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                yAxisLabels.forEach { tick ->
                    Text(
                        text = tick,
                        color = colors.onSurfaceVariant,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            EndGameHistoryChartCanvas(
                dataset = dataset,
                relativeScale = uiState.relativeScale,
                highlightedKey = uiState.highlightedSeriesKey,
                scrubTimeMs = scrubTimeMs,
                accentColor = accentColor,
                onScrubTimeChanged = { scrubTimeMs = it },
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = if (compact) 54.dp else 64.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            xAxisLabels.forEach { tick ->
                Text(
                    text = tick,
                    color = colors.onSurfaceVariant,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                )
            }
        }
    }

    // Interactive Legend / Live Value Readout Chips
    val sortedLegendEntries = remember(dataset, activeTimeMs, uiState.relativeScale, activeSlice) {
        dataset.series.mapIndexed { index, series ->
            val value = series.valueAtTime(activeTimeMs)
            val pct = activeSlice?.fractions?.getOrNull(index)?.let { (it * 100f).roundToInt() }
            Triple(series, value, pct)
        }.sortedByDescending { it.second }
    }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        sortedLegendEntries.forEach { (series, value, pct) ->
            val isHighlighted = uiState.highlightedSeriesKey == series.key
            val isDimmed = uiState.highlightedSeriesKey != null && !isHighlighted
            val swatchColor = Color(series.colorArgb)
            val formattedVal = if (uiState.relativeScale && pct != null) {
                "$pct% (${formatEndGameMetricValue(dataset.metric, value)})"
            } else {
                formatEndGameMetricValue(dataset.metric, value)
            }

            Row(
                modifier = Modifier
                    .clip(shape)
                    .background(
                        if (isHighlighted) swatchColor.copy(alpha = 0.22f)
                        else colors.surfaceContainerHigh.copy(alpha = if (isDimmed) 0.2f else 0.5f)
                    )
                    .border(
                        width = if (isHighlighted) 1.5.dp else 1.dp,
                        color = if (isHighlighted) swatchColor else colors.outlineVariant.copy(alpha = if (isDimmed) 0.2f else 0.45f),
                        shape = shape,
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        uiState.highlightedSeriesKey = if (isHighlighted) null else series.key
                        Sounds.playSound(Sounds.select)
                    }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 8.dp, height = 8.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(swatchColor.copy(alpha = if (isDimmed) 0.35f else 1f))
                )
                Text(
                    text = series.label,
                    color = colors.onSurface.copy(alpha = if (isDimmed) 0.45f else 1f),
                    fontSize = 11.sp,
                    fontWeight = if (series.isLocal || isHighlighted) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formattedVal,
                    color = colors.primary.copy(alpha = if (isDimmed) 0.45f else 1f),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun EndGameHistoryChartCanvas(
    dataset: EndGameChartDataset,
    relativeScale: Boolean,
    highlightedKey: String?,
    scrubTimeMs: Int?,
    accentColor: Color,
    onScrubTimeChanged: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    val zeroLineColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.26f)
    val borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f)
    val maxTime = dataset.maxTimeMs.coerceAtLeast(1)

    Canvas(
        modifier = modifier.pointerInput(dataset, maxTime) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    val widthPx = size.width.toFloat().coerceAtLeast(1f)
                    when (event.type) {
                        PointerEventType.Move, PointerEventType.Press -> {
                            val change = event.changes.firstOrNull()
                            if (change != null) {
                                val fraction = (change.position.x / widthPx).coerceIn(0f, 1f)
                                onScrubTimeChanged((fraction * maxTime).roundToInt())
                            }
                        }
                        PointerEventType.Exit -> {
                            onScrubTimeChanged(null)
                        }
                        else -> Unit
                    }
                }
            }
        }
    ) {
        val w = size.width
        val h = size.height
        if (w <= 2f || h <= 2f) return@Canvas

        // Background grid (4 horizontal & 4 vertical intervals)
        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
        for (i in 0..4) {
            val y = h * (i / 4f)
            drawLine(
                color = if (i == 0 || i == 4) borderColor else gridColor,
                start = Offset(0f, y),
                end = Offset(w, y),
                strokeWidth = 1f,
                pathEffect = if (i == 0 || i == 4) null else dashEffect,
            )
        }
        for (i in 0..4) {
            val x = w * (i / 4f)
            drawLine(
                color = if (i == 0 || i == 4) borderColor else gridColor,
                start = Offset(x, 0f),
                end = Offset(x, h),
                strokeWidth = 1f,
                pathEffect = if (i == 0 || i == 4) null else dashEffect,
            )
        }

        if (relativeScale) {
            drawRelativeStackedChart(
                dataset = dataset,
                highlightedKey = highlightedKey,
                width = w,
                height = h,
                maxTime = maxTime,
            )
        } else {
            val minV = dataset.minValue.toFloat()
            val maxV = maxOf(dataset.maxValue.toFloat(), minV + 1f)
            val range = (maxV - minV).coerceAtLeast(1f)

            if (minV < 0f && maxV > 0f) {
                val zeroY = h - ((0f - minV) / range) * h
                drawLine(
                    color = zeroLineColor,
                    start = Offset(0f, zeroY),
                    end = Offset(w, zeroY),
                    strokeWidth = 1.25f,
                )
            }

            // Draw dimmed curves first, then highlighted/local on top
            val orderedSeries = dataset.series.sortedBy { s ->
                when {
                    s.key == highlightedKey -> 2
                    s.isLocal -> 1
                    else -> 0
                }
            }
            for (series in orderedSeries) {
                if (series.points.isEmpty()) continue
                val isFocused = highlightedKey == series.key
                val isDimmed = highlightedKey != null && !isFocused
                val baseColor = Color(series.colorArgb)
                val lineColor = baseColor.copy(alpha = if (isDimmed) 0.22f else 0.96f)
                val strokeWidth = when {
                    isFocused -> 3.0.dp.toPx()
                    series.isLocal && highlightedKey == null -> 2.4.dp.toPx()
                    else -> 1.8.dp.toPx()
                }

                val linePath = buildStepLinePath(series, w, h, maxTime, minV, range)

                // Soft vertical fill under highlighted or local series
                if (isFocused || (highlightedKey == null && series.isLocal && dataset.series.size <= 6)) {
                    val fillPath = Path().apply {
                        addPath(linePath)
                        lineTo(w, h)
                        lineTo(
                            ((series.points.first().timeMs.toFloat() / maxTime) * w).coerceIn(0f, w),
                            h,
                        )
                        close()
                    }
                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                baseColor.copy(alpha = if (isFocused) 0.24f else 0.12f),
                                Color.Transparent,
                            ),
                            startY = 0f,
                            endY = h,
                        ),
                    )
                }

                if (isFocused) {
                    drawPath(
                        path = linePath,
                        color = baseColor.copy(alpha = 0.30f),
                        style = Stroke(width = strokeWidth + 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
                drawPath(
                    path = linePath,
                    color = lineColor,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }

            // Crosshair data markers in absolute mode
            if (scrubTimeMs != null) {
                val cx = ((scrubTimeMs.toFloat() / maxTime) * w).coerceIn(0f, w)
                for (series in orderedSeries) {
                    if (series.points.isEmpty()) continue
                    val isDimmed = highlightedKey != null && highlightedKey != series.key
                    if (isDimmed) continue
                    val v = series.valueAtTime(scrubTimeMs).toFloat()
                    val cy = (h - ((v - minV) / range) * h).coerceIn(0f, h)
                    val color = Color(series.colorArgb)
                    drawCircle(color = Color.Black.copy(alpha = 0.7f), radius = 5.dp.toPx(), center = Offset(cx, cy))
                    drawCircle(color = color, radius = 3.5.dp.toPx(), center = Offset(cx, cy))
                }
            }
        }

        // Crosshair vertical beam
        if (scrubTimeMs != null) {
            val cx = ((scrubTimeMs.toFloat() / maxTime) * w).coerceIn(0f, w)
            drawLine(
                color = accentColor.copy(alpha = 0.85f),
                start = Offset(cx, 0f),
                end = Offset(cx, h),
                strokeWidth = 1.5.dp.toPx(),
            )
        }
    }
}

private fun buildStepLinePath(
    series: EndGameHistorySeries,
    width: Float,
    height: Float,
    maxTime: Int,
    minValue: Float,
    range: Float,
): Path {
    val path = Path()
    val pts = series.points
    if (pts.isEmpty()) return path

    fun xOf(timeMs: Int): Float = ((timeMs.toFloat() / maxTime) * width).coerceIn(0f, width)
    fun yOf(value: Int): Float = (height - ((value.toFloat() - minValue) / range) * height).coerceIn(0f, height)

    val first = pts[0]
    var prevY = yOf(first.value)
    path.moveTo(xOf(first.timeMs), prevY)

    for (i in 1 until pts.size) {
        val pt = pts[i]
        val nx = xOf(pt.timeMs)
        val ny = yOf(pt.value)
        // Step hold then transition (matches native RTS discrete stat ticks cleanly)
        path.lineTo(nx, prevY)
        path.lineTo(nx, ny)
        prevY = ny
    }
    // Extend final value to end of timeline
    path.lineTo(width, prevY)
    return path
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRelativeStackedChart(
    dataset: EndGameChartDataset,
    highlightedKey: String?,
    width: Float,
    height: Float,
    maxTime: Int,
) {
    val slices = dataset.relativeSlices
    if (slices.isEmpty() || dataset.series.isEmpty()) return

    val seriesCount = dataset.series.size
    for (sliceIdx in slices.indices) {
        val slice = slices[sliceIdx]
        val startX = ((slice.timeMs.toFloat() / maxTime) * width).coerceIn(0f, width)
        val endTime = if (sliceIdx + 1 < slices.size) slices[sliceIdx + 1].timeMs else maxTime
        val endX = ((endTime.toFloat() / maxTime) * width).coerceIn(startX, width)
        val segWidth = (endX - startX).coerceAtLeast(1f)

        var yBottom = height
        for (seriesIdx in 0 until seriesCount) {
            val frac = slice.fractions.getOrElse(seriesIdx) { 0f }
            if (frac <= 0f) continue
            val segHeight = (frac * height).coerceAtLeast(0f)
            val yTop = (yBottom - segHeight).coerceAtLeast(0f)
            val series = dataset.series[seriesIdx]
            val isFocused = highlightedKey == series.key
            val isDimmed = highlightedKey != null && !isFocused
            val alpha = when {
                isFocused -> 0.92f
                isDimmed -> 0.22f
                else -> 0.72f
            }
            drawRect(
                color = Color(series.colorArgb).copy(alpha = alpha),
                topLeft = Offset(startX, yTop),
                size = Size(segWidth, yBottom - yTop),
            )
            yBottom = yTop
        }
    }
}

@Composable
private fun AeroSelectableChip(
    label: String,
    badge: String,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = LocalRwppThemeStyle.current.shapes.compact
    Row(
        modifier = Modifier
            .clip(shape)
            .background(
                if (selected) accentColor.copy(alpha = 0.22f)
                else colors.surfaceContainerHigh.copy(alpha = 0.45f)
            )
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) accentColor else colors.outlineVariant.copy(alpha = 0.45f),
                shape = shape,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
        AeroBadge(
            text = badge,
            color = if (selected) accentColor else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun AeroSegmentedChipPair(
    leftLabel: String,
    rightLabel: String,
    rightSelected: Boolean,
    accentColor: Color,
    onSelectRight: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = LocalRwppThemeStyle.current.shapes.compact
    Row(
        modifier = Modifier
            .clip(shape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.45f))
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.45f), shape)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        listOf(false to leftLabel, true to rightLabel).forEach { (isRight, label) ->
            val selected = rightSelected == isRight
            Box(
                modifier = Modifier
                    .clip(shape)
                    .background(if (selected) accentColor.copy(alpha = 0.24f) else Color.Transparent)
                    .border(
                        width = if (selected) 1.dp else 0.dp,
                        color = if (selected) accentColor else Color.Transparent,
                        shape = shape,
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onSelectRight(isRight) }
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            ) {
                Text(
                    text = label,
                    color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun EndGameActionFooter(
    snapshot: EndGameSummarySnapshot,
    accentColor: Color,
    compact: Boolean,
    onKeepPlaying: () -> Unit,
    onFinishGame: () -> Unit,
    onNextMission: () -> Unit,
    onRequestReturnRoom: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val hasNextMission = snapshot.nextCampaignMapPath != null
    val hasReturnRoom = snapshot.canReturnToBattleroom

    if (compact) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (hasNextMission) {
                AeroButton(
                    text = readI18n("rwpp.endGame.nextMission"),
                    subText = "NEXT",
                    accentColor = colors.primary,
                    clickSound = Sounds.select,
                    onClick = onNextMission,
                )
            }
            if (hasReturnRoom) {
                AeroButton(
                    text = readI18n("menus.ingame.multiplayerClose.returnToBattleroom"),
                    subText = "ROOM",
                    accentColor = colors.secondary,
                    clickSound = Sounds.openPopup,
                    onClick = onRequestReturnRoom,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AeroButton(
                    text = readI18n("rwpp.endGame.keepPlaying"),
                    subText = "CONTINUE",
                    accentColor = colors.outlineVariant,
                    clickSound = Sounds.closePopup,
                    onClick = onKeepPlaying,
                    modifier = Modifier.weight(1f),
                )
                AeroButton(
                    text = readI18n("rwpp.endGame.finishGame"),
                    subText = "FINISH",
                    isDanger = !hasNextMission && snapshot.outcome.isDefeatTone,
                    accentColor = if (!hasNextMission) accentColor else colors.outlineVariant,
                    clickSound = Sounds.closePopup,
                    onClick = onFinishGame,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AeroButton(
                text = readI18n("rwpp.endGame.keepPlaying"),
                subText = "CONTINUE",
                accentColor = colors.outlineVariant,
                clickSound = Sounds.closePopup,
                onClick = onKeepPlaying,
                modifier = Modifier.weight(1f),
            )
            if (hasReturnRoom) {
                AeroButton(
                    text = readI18n("menus.ingame.multiplayerClose.returnToBattleroom"),
                    subText = "ROOM",
                    accentColor = colors.secondary,
                    clickSound = Sounds.openPopup,
                    onClick = onRequestReturnRoom,
                    modifier = Modifier.weight(1.15f),
                )
            }
            if (hasNextMission) {
                AeroButton(
                    text = readI18n("rwpp.endGame.nextMission"),
                    subText = "NEXT",
                    accentColor = colors.primary,
                    clickSound = Sounds.select,
                    onClick = onNextMission,
                    modifier = Modifier.weight(1.15f),
                )
            }
            AeroButton(
                text = readI18n("rwpp.endGame.finishGame"),
                subText = "FINISH",
                isDanger = !hasNextMission && snapshot.outcome.isDefeatTone,
                accentColor = if (!hasNextMission) accentColor else colors.outlineVariant,
                clickSound = Sounds.closePopup,
                onClick = onFinishGame,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
