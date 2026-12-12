/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui
import io.github.rwpp.api.ui.core.hudPanelAlpha

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.color.getTeamColor
import io.github.rwpp.api.ui.color.playerNameColor
import io.github.rwpp.config.Settings
import io.github.rwpp.game.hud.*
import io.github.rwpp.game.replay.aeroPresentationTeam
import io.github.rwpp.graphics.AeroAllyText
import io.github.rwpp.graphics.NativeWorldAccess
import io.github.rwpp.graphics.aeroObservingTeam
import io.github.rwpp.graphics.aeroSecondaryResourceTeam
import org.koin.compose.koinInject

@Composable
internal fun GameScreen.AeroGameTelemetry() {
    val settings = koinInject<Settings>()
    var status by remember { mutableStateOf(AnnotatedString("")) }
    var credits by remember { mutableStateOf(AnnotatedString("")) }
    var creditsScale by remember { mutableFloatStateOf(1f) }
    var resources by remember { mutableStateOf(emptyList<AeroResourceHudLine>()) }
    var lastTelemetrySampleAt by remember { mutableLongStateOf(Long.MIN_VALUE) }
    val resourceSampler = remember { NativeAeroResourceHudSampler() }
    val accent = MaterialTheme.colorScheme.primary
    OnGameUpdate {
        val engine = GameEngine.getInstance()
        creditsScale = settings.hudCreditsScale.coerceIn(0.75f, 2f)
        val now = System.currentTimeMillis()
        if (settings.hudCustomResources) {
            resourceSampler.sample(engine, now)?.let { resources = it }
        } else if (resources.isNotEmpty()) resources = emptyList()
        if (lastTelemetrySampleAt == Long.MIN_VALUE || now - lastTelemetrySampleAt >= 200L) {
            lastTelemetrySampleAt = now
            val team = aeroPresentationTeam(engine)
            if (team == null) {
                if (status.isNotEmpty()) status = AnnotatedString("")
                if (credits.isNotEmpty()) credits = AnnotatedString("")
            } else {
                val seconds = engine.gameTimeMillis / 1000
                val resource = com.corrodinggames.rts.game.units.custom.resources.CustomResource.CREDITS
                val ping =
                    if (io.github.rwpp.appKoin.get<io.github.rwpp.api.game.Game>().state.multiplayer) team.ping else 0
                val clock = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
                val fps = if (engine.settings.showFps) (engine as NativeWorldAccess).rwppFramesPerSecond() else 0
                val unitsCurrent = team.unitCaches.unitCapCount
                val unitsMax = team.unitsMax
                val ui = engine.interfaceEngine
                val selectedControllable = runCatching { ui.getFirstControllableSelectedUnit() }.getOrNull()
                val controllable = selectedControllable != null &&
                        runCatching { ui.canPlayerControlUnit(selectedControllable) }.getOrDefault(false)
                // Native paints the controlled teammate's block with resourceTextPaintAlt.
                val secondary = aeroSecondaryResourceTeam(engine, team, selectedControllable, controllable)
                val primaryColor = if (aeroObservingTeam(engine)) AeroAllyText else accent
                val nextCredits = buildAnnotatedString {
                    withStyle(SpanStyle(color = primaryColor)) {
                        append(
                            aeroCreditsText(
                                team.credits.toInt(), team.getResourceAmount(resource),
                                team.getNegativeResourceAmount(resource)
                            )
                        )
                    }
                    if (secondary != null) {
                        append('\n')
                        withStyle(SpanStyle(color = AeroAllyText)) {
                            append(
                                aeroCreditsText(
                                    secondary.credits.toInt(), secondary.getResourceAmount(resource),
                                    secondary.getNegativeResourceAmount(resource)
                                )
                            )
                        }
                    }
                }
                val nextStatus = buildAnnotatedString {
                    if (engine.settings.showFps) {
                        append("$fps FPS  ·  ")
                        withStyle(SpanStyle(color = pingColor(ping))) { append(if (ping >= 0) "$ping ms" else "— ms") }
                        append("  ·  ")
                    }
                    append(clock)
                    append("  ·  ")
                    append("$unitsCurrent/$unitsMax")
                    HoldFireAction.state(engine, selectedUnits)?.statusKey?.let { key ->
                        append('\n')
                        append(readI18n(key))
                    }
                }
                if (nextCredits != credits) credits = nextCredits
                if (nextStatus != status) status = nextStatus
            }
        }
    }
    val horizontal = settings.hudCustomResourcesLayout == "horizontal"
    val resourcesAbove = settings.hudCustomResourcesPosition == "above"
    Column(
        modifier = Modifier.testTag("rwpp.hud.telemetry"),
        horizontalAlignment = androidx.compose.ui.Alignment.End,
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        if (resourcesAbove) AeroCustomResourceHud(resources, horizontal)
        if (credits.isNotEmpty()) {
            Text(
                credits,
                Modifier.background(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = hudPanelAlpha(0.18f)))
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                textAlign = TextAlign.End,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.sp * creditsScale,
                    shadow = androidx.compose.ui.graphics.Shadow(Color.Black, androidx.compose.ui.geometry.Offset(1f, 1f), 3f),
                ),
            )
        }
        Text(
            status.takeIf { it.isNotEmpty() } ?: AnnotatedString(readI18n("rwpp.hud.telemetry.placeholder")),
            Modifier.background(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = hudPanelAlpha(0.18f)))
                .padding(horizontal = 6.dp, vertical = 3.dp),
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodySmall.copy(
                shadow = androidx.compose.ui.graphics.Shadow(
                    Color.Black,
                    androidx.compose.ui.geometry.Offset(1f, 1f),
                    3f
                )
            )
        )
        if (!resourcesAbove) AeroCustomResourceHud(resources, horizontal)
    }
}

internal fun hudPerformanceLabel(showFps: Boolean, fps: Int, ping: Int): String =
    if (showFps) "$fps FPS  ·  ${ping.coerceAtLeast(0)} ms  ·  " else ""

/** Same shape as the native credit entry: amount, then the income/expense deltas. */
internal fun aeroCreditsText(credits: Int, income: Int, expense: Int): String = buildString {
    append('$').append(credits).append(' ')
    append('(')
    if (income >= 0) append('+')
    append(income).append(')')
    if (expense != 0) append('(').append(expense).append(')')
}

internal fun pingColor(ping: Int): Color = when {
    ping < 0 -> Color(0xffb0bec5)
    ping <= 100 -> Color(0xff72dc91)
    ping <= 400 -> Color(0xffffd166)
    else -> Color(0xffff6b6b)
}

@Composable
internal fun GameScreen.AeroGameMessages(events: Boolean) {
    val settings = koinInject<Settings>()
    var messages by remember { mutableStateOf<List<AnnotatedString>>(emptyList()) }
    var lastSample by remember { mutableLongStateOf(0L) }
    val displayCache = remember { NativeHudMessageDisplayCache<AnnotatedString>() }
    val nativeSampler = remember { NativeHudMessageSampler() }
    OnGameUpdate {
        val now = System.currentTimeMillis()
        if (now - lastSample >= if (events) 50L else 16L) {
            lastSample = now
            val showTeam = !events && settings.hudChatShowTeam
            val showSpawn = !events && settings.hudChatShowSpawn
            val showTimestamp = !events && settings.hudChatShowTimestamp
            val nextMessages = displayCache.update(
                rows = nativeSampler.sample(events, now, showTeam, showTimestamp, showSpawn),
                nextPresentationKey = (if (showTeam) 1 else 0) or
                        (if (showTimestamp) 2 else 0) or
                        (if (showSpawn) 4 else 0),
                revealProgress = { line ->
                    nativeHudMessageRevealCharacterCount(line, showTeam, showTimestamp, showSpawn)
                },
            ) { line ->
                if (!line.isChatMessage) {
                    AnnotatedString(line.text)
                } else {
                    hudTypedText(
                        hudChatLine(
                            line.sender, line.text, line.senderColor, line.teamLetter, line.timestamp,
                            showTeam, showTimestamp, line.messageColor,
                            showSpawn = showSpawn, spawnLabel = line.spawnLabel,
                            spawnSlot = line.spawnSlot, teamSlot = line.teamSlot,
                        ),
                        line.ageMillis,
                        line.revealMillisPerCharacter,
                    )
                }
            }
            if (nextMessages !== messages) messages = nextMessages
        }
    }
    val motion = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(messages) {
        if (events && settings.hudAnimations && messages.isNotEmpty()) {
            motion.snapTo(0f); motion.animateTo(1f, androidx.compose.animation.core.tween(180))
        } else motion.snapTo(1f)
    }
    val visible = messages.isNotEmpty() || isEditMode
    val alpha by androidx.compose.animation.core.animateFloatAsState(
        if (visible) 1f else 0f,
        androidx.compose.animation.core.tween(if (settings.hudAnimations) 180 else 0)
    )
    var retained by remember { mutableStateOf<List<AnnotatedString>>(emptyList()) }
    if (messages.isNotEmpty()) retained = messages
    val text = rememberTextMeasurer()
    val color = MaterialTheme.colorScheme.onSurface
    val content = if (isEditMode && messages.isEmpty()) listOf(
        AnnotatedString(
            readI18n(if (events) "rwpp.hud.events.placeholder" else "rwpp.hud.chat.placeholder"),
        )
    ) else retained
    BoxWithConstraints(Modifier.widthIn(max = 330.dp)) {
        val width = with(androidx.compose.ui.platform.LocalDensity.current) { maxWidth.roundToPx() }
        val paragraph = text.measure(
            buildAnnotatedString { content.forEachIndexed { i, line -> if (i > 0) append("\n"); append(line) } },
            TextStyle(
                color = color, fontSize = 12.sp,
                shadow = androidx.compose.ui.graphics.Shadow(
                    Color.Black,
                    androidx.compose.ui.geometry.Offset(1f, 1f),
                    3f
                )
            ),
            maxLines = 8, constraints = androidx.compose.ui.unit.Constraints(maxWidth = width.coerceAtLeast(1))
        )
        val density = androidx.compose.ui.platform.LocalDensity.current
        val height = with(density) { paragraph.size.height.toDp() }
        val measuredWidth = with(density) { paragraph.size.width.toDp() }
        androidx.compose.foundation.Canvas(
            Modifier.width(measuredWidth)
                .height(if (visible || alpha > 0f) height else 0.dp).clipToBounds()
                .then(if (events && visible) Modifier.clickable { GameEngine.getInstance().interfaceEngine.warLogInterface.jumpToOldestEntry() } else Modifier)) {
            // Incoming chat changes its first line; do not bounce the entire history block.
            val shift = if (events) (1f - motion.value) * 6.dp.toPx() else 0f
            withTransform({ translate(0f, shift) }) {
                drawText(paragraph, alpha = alpha)
            }
        }
    }
}

internal fun resolveChatSpawnSlot(spawnLabel: String?, explicitSlot: Int? = null): Int? =
    explicitSlot ?: when {
        spawnLabel.isNullOrBlank() -> null
        spawnLabel.equals("S", ignoreCase = true) -> -3
        else -> spawnLabel.toIntOrNull()?.minus(1)
    }

internal fun resolveChatTeamSlot(teamLetter: String?, explicitSlot: Int? = null): Int? =
    explicitSlot ?: when {
        teamLetter.isNullOrBlank() -> null
        teamLetter.equals("S", ignoreCase = true) -> -3
        teamLetter.length == 1 && teamLetter[0] in 'A'..'Z' -> teamLetter[0] - 'A'
        else -> teamLetter.toIntOrNull()?.minus(1)
    }

internal fun chatBadgeColor(slot: Int?): Color {
    if (slot == null || slot == -3) return Color.Gray
    val base = getTeamColor(slot)
    return playerNameColor(base.toArgb(), Color.Black, Color.White)
}

internal fun AnnotatedString.Builder.appendChatIdentityTag(
    spawnLabel: String?,
    teamLetter: String?,
    showSpawn: Boolean,
    showTeam: Boolean,
    spawnSlot: Int? = null,
    teamSlot: Int? = null,
) {
    val spawn = spawnLabel?.takeIf { showSpawn && it.isNotBlank() }
    val team = teamLetter?.takeIf { showTeam && it.isNotBlank() }
    if (spawn == null && team == null) return
    append("[")
    when {
        spawn != null && team != null && spawn == "S" && team == "S" -> {
            withStyle(SpanStyle(color = chatBadgeColor(-3), fontWeight = FontWeight.Bold)) {
                append("S")
            }
        }
        spawn != null && team != null -> {
            withStyle(SpanStyle(color = chatBadgeColor(resolveChatSpawnSlot(spawn, spawnSlot)), fontWeight = FontWeight.Bold)) {
                append(spawn)
            }
            append("-")
            withStyle(SpanStyle(color = chatBadgeColor(resolveChatTeamSlot(team, teamSlot)), fontWeight = FontWeight.Bold)) {
                append(team)
            }
        }
        spawn != null -> {
            withStyle(SpanStyle(color = chatBadgeColor(resolveChatSpawnSlot(spawn, spawnSlot)), fontWeight = FontWeight.Bold)) {
                append(spawn)
            }
        }
        team != null -> {
            withStyle(SpanStyle(color = chatBadgeColor(resolveChatTeamSlot(team, teamSlot)), fontWeight = FontWeight.Bold)) {
                append(team)
            }
        }
    }
    append("] ")
}

/** Keep the native message color; optional metadata must not recolor its body. */
internal fun hudChatLine(
    name: String, message: String, color: Int, team: String?, timestamp: String,
    showTeam: Boolean, showTimestamp: Boolean, messageColor: Int? = null,
    showSpawn: Boolean = false, spawnLabel: String? = null,
    spawnSlot: Int? = null, teamSlot: Int? = null,
): AnnotatedString = buildAnnotatedString {
    if (showTimestamp && timestamp.isNotBlank()) append("[$timestamp] ")
    appendChatIdentityTag(spawnLabel, team, showSpawn, showTeam, spawnSlot, teamSlot)
    if (name.isNotBlank()) {
        withStyle(SpanStyle(color = Color(color), fontWeight = FontWeight.Bold)) { append(name) }
        append(": ")
    }
    if (messageColor == null) append(message)
    else withStyle(SpanStyle(color = Color(messageColor))) { append(message) }
}

/** Native reveal intervals apply to the complete rendered line, including optional metadata. */
internal fun hudTypedText(line: AnnotatedString, ageMillis: Long, msPerChar: Int): AnnotatedString =
    if (msPerChar <= 0) line else line.subSequence(
        0,
        (ageMillis.coerceAtLeast(0) / msPerChar).coerceAtMost(line.length.toLong()).toInt()
    )
