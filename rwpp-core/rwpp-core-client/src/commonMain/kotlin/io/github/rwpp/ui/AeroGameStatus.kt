/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui
import io.github.rwpp.api.ui.core.hudPanelAlpha

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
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
import io.github.rwpp.api.ui.theme.LocalRwppThemeStyle
import io.github.rwpp.config.Settings
import io.github.rwpp.game.hud.*
import io.github.rwpp.game.replay.aeroPresentationTeam
import io.github.rwpp.graphics.AeroAllyText
import io.github.rwpp.graphics.NativeWorldAccess
import io.github.rwpp.graphics.aeroObservingTeam
import io.github.rwpp.graphics.aeroSecondaryResourceTeam
import org.koin.compose.koinInject
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

internal val CreditsPrimaryGreen = Color(0xFF4AFF7A)
internal val CreditsFlashWhiteGreen = Color(0xFFEAFFF2)
internal val CreditsGlowEmerald = Color(0xFF28E864)
internal val CreditsIncomePositive = Color(0xFF8CFFAD)
internal val CreditsIncomeNegative = Color(0xFFFF8282)
internal val CreditsExpenseCoral = Color(0xFFFF987A)

internal data class CreditsCarryFlashProfile(
    val tier: Int,
    val durationMillis: Int,
    val peakScale: Float,
    val glowStrength: Float,
    val shimmerPasses: Int,
    val showStarGlints: Boolean,
)

/**
 * Returns the highest decimal place-value carry tier crossed when credits increase:
 * 0 = none (< 100 boundary), 1 = hundreds (100), 2 = thousands (1,000),
 * 3 = ten-thousands (10,000), 4 = hundred-thousands (100,000), 5 = millions+ (1,000,000).
 */
internal fun creditsCarryTier(previous: Int, current: Int): Int {
    if (previous < 0 || current <= previous) return 0
    return when {
        current / 1_000_000 > previous / 1_000_000 -> 5
        current / 100_000 > previous / 100_000 -> 4
        current / 10_000 > previous / 10_000 -> 3
        current / 1_000 > previous / 1_000 -> 2
        current / 100 > previous / 100 -> 1
        else -> 0
    }
}

internal fun creditsCarryFlashProfile(tier: Int): CreditsCarryFlashProfile = when (tier.coerceIn(1, 5)) {
    1 -> CreditsCarryFlashProfile(tier = 1, durationMillis = 360, peakScale = 1.045f, glowStrength = 0.34f, shimmerPasses = 0, showStarGlints = false)
    2 -> CreditsCarryFlashProfile(tier = 2, durationMillis = 560, peakScale = 1.095f, glowStrength = 0.56f, shimmerPasses = 1, showStarGlints = false)
    3 -> CreditsCarryFlashProfile(tier = 3, durationMillis = 820, peakScale = 1.155f, glowStrength = 0.78f, shimmerPasses = 2, showStarGlints = false)
    4 -> CreditsCarryFlashProfile(tier = 4, durationMillis = 1080, peakScale = 1.215f, glowStrength = 0.92f, shimmerPasses = 2, showStarGlints = true)
    else -> CreditsCarryFlashProfile(tier = 5, durationMillis = 1360, peakScale = 1.275f, glowStrength = 1.00f, shimmerPasses = 3, showStarGlints = true)
}

internal data class CreditsDisplaySnapshot(
    val primaryCredits: Int,
    val primaryIncome: Int,
    val primaryExpense: Int,
    val observing: Boolean,
    val secondaryCredits: Int? = null,
    val secondaryIncome: Int = 0,
    val secondaryExpense: Int = 0,
)

private fun buildCreditsAnnotatedString(
    snapshot: CreditsDisplaySnapshot,
    enhanced: Boolean,
    normalAccent: Color,
    flashIntensity: Float,
    carryTier: Int,
): AnnotatedString = buildAnnotatedString {
    if (!enhanced) {
        val primaryColor = if (snapshot.observing) AeroAllyText else normalAccent
        withStyle(SpanStyle(color = primaryColor)) {
            append(
                aeroCreditsText(
                    snapshot.primaryCredits,
                    snapshot.primaryIncome,
                    snapshot.primaryExpense,
                )
            )
        }
        if (snapshot.secondaryCredits != null) {
            append('\n')
            withStyle(SpanStyle(color = AeroAllyText)) {
                append(
                    aeroCreditsText(
                        snapshot.secondaryCredits,
                        snapshot.secondaryIncome,
                        snapshot.secondaryExpense,
                    )
                )
            }
        }
        return@buildAnnotatedString
    }
    val basePrimary = if (snapshot.observing) AeroAllyText else CreditsPrimaryGreen
    val flashBlend = (flashIntensity * (0.58f + 0.09f * carryTier)).coerceIn(0f, 1f)
    val amountColor = lerp(basePrimary, CreditsFlashWhiteGreen, flashBlend)
    val incomeColor = if (snapshot.observing) {
        AeroAllyText
    } else if (snapshot.primaryIncome >= 0) {
        lerp(CreditsIncomePositive, CreditsFlashWhiteGreen, flashBlend * 0.45f)
    } else {
        CreditsIncomeNegative
    }
    withStyle(SpanStyle(color = amountColor, fontWeight = FontWeight.ExtraBold)) {
        append("$${snapshot.primaryCredits}")
    }
    append(" ")
    withStyle(SpanStyle(color = incomeColor, fontWeight = FontWeight.SemiBold)) {
        val sign = if (snapshot.primaryIncome >= 0) "+" else ""
        append("($sign${snapshot.primaryIncome})")
    }
    if (snapshot.primaryExpense != 0) {
        withStyle(
            SpanStyle(
                color = if (snapshot.observing) AeroAllyText else CreditsExpenseCoral,
                fontWeight = FontWeight.SemiBold,
            )
        ) {
            append("(${snapshot.primaryExpense})")
        }
    }
    if (snapshot.secondaryCredits != null) {
        append('\n')
        withStyle(SpanStyle(color = AeroAllyText, fontWeight = FontWeight.SemiBold)) {
            append(
                aeroCreditsText(
                    snapshot.secondaryCredits,
                    snapshot.secondaryIncome,
                    snapshot.secondaryExpense,
                )
            )
        }
    }
}

@Composable
internal fun GameScreen.AeroGameTelemetry() {
    val settings = koinInject<Settings>()
    var status by remember { mutableStateOf(AnnotatedString("")) }
    var creditsSnapshot by remember { mutableStateOf<CreditsDisplaySnapshot?>(null) }
    var creditsScale by remember { mutableFloatStateOf(1f) }
    var creditsEnhanced by remember { mutableStateOf(settings.hudCreditsFlashEffect) }
    var resources by remember { mutableStateOf(emptyList<AeroResourceHudLine>()) }
    var lastTelemetrySampleAt by remember { mutableLongStateOf(Long.MIN_VALUE) }
    val resourceSampler = remember { NativeAeroResourceHudSampler() }

    // Carry-flash state: tracks team & map identity so match start / team switch never false-triggers.
    var lastCreditsValue by remember { mutableStateOf<Int?>(null) }
    var lastCreditsTeamId by remember { mutableIntStateOf(Int.MIN_VALUE) }
    var lastCreditsMap by remember { mutableStateOf<Any?>(null) }
    var activeCarryTier by remember { mutableIntStateOf(0) }
    var carryFlashNonce by remember { mutableIntStateOf(0) }
    val carryFlashProgress = remember { Animatable(1f) }

    LaunchedEffect(carryFlashNonce, creditsEnhanced) {
        val tier = activeCarryTier
        if (!creditsEnhanced || carryFlashNonce <= 0 || tier <= 0) {
            carryFlashProgress.snapTo(1f)
            return@LaunchedEffect
        }
        val profile = creditsCarryFlashProfile(tier)
        if (!settings.hudAnimations) {
            carryFlashProgress.snapTo(1f)
            return@LaunchedEffect
        }
        carryFlashProgress.snapTo(0f)
        carryFlashProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = profile.durationMillis, easing = LinearEasing),
        )
    }

    OnGameUpdate {
        val engine = GameEngine.getInstance()
        creditsScale = settings.hudCreditsScale.coerceIn(0.75f, 2f)
        val nextEnhanced = settings.hudCreditsFlashEffect
        if (nextEnhanced != creditsEnhanced) creditsEnhanced = nextEnhanced
        val now = System.currentTimeMillis()
        if (settings.hudCustomResources) {
            resourceSampler.sample(engine, now)?.let { resources = it }
        } else if (resources.isNotEmpty()) resources = emptyList()
        if (lastTelemetrySampleAt == Long.MIN_VALUE || now - lastTelemetrySampleAt >= 200L) {
            lastTelemetrySampleAt = now
            val team = aeroPresentationTeam(engine)
            if (team == null) {
                if (status.isNotEmpty()) status = AnnotatedString("")
                if (creditsSnapshot != null) creditsSnapshot = null
                lastCreditsValue = null
                lastCreditsTeamId = Int.MIN_VALUE
                lastCreditsMap = null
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
                val currentCredits = team.credits.toInt()
                val sameContext = lastCreditsTeamId == team.teamId && lastCreditsMap === engine.map
                val previousCredits = if (sameContext) lastCreditsValue else null
                lastCreditsTeamId = team.teamId
                lastCreditsMap = engine.map
                lastCreditsValue = currentCredits
                if (previousCredits != null && nextEnhanced) {
                    val tier = creditsCarryTier(previousCredits, currentCredits)
                    if (tier > 0 && (tier >= activeCarryTier || carryFlashProgress.value >= 0.72f)) {
                        activeCarryTier = tier
                        carryFlashNonce++
                    }
                }
                val nextSnapshot = CreditsDisplaySnapshot(
                    primaryCredits = currentCredits,
                    primaryIncome = team.getResourceAmount(resource),
                    primaryExpense = team.getNegativeResourceAmount(resource),
                    observing = aeroObservingTeam(engine),
                    secondaryCredits = secondary?.credits?.toInt(),
                    secondaryIncome = secondary?.getResourceAmount(resource) ?: 0,
                    secondaryExpense = secondary?.getNegativeResourceAmount(resource) ?: 0,
                )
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
                if (nextSnapshot != creditsSnapshot) creditsSnapshot = nextSnapshot
                if (nextStatus != status) status = nextStatus
            }
        }
    }
    val themeStyle = LocalRwppThemeStyle.current
    val colors = MaterialTheme.colorScheme
    val panelTopBase = themeStyle.panel.surfaceTopColor ?: colors.surfaceContainerHigh
    val panelBottomBase = themeStyle.panel.surfaceBottomColor ?: colors.surfaceContainerLowest
    val creditsShape = themeStyle.shapes.control
    val statusShape = themeStyle.shapes.compact
    val themeBorderBrush = themeStyle.panel.borderBrush?.invoke(colors.primary)
    val horizontal = settings.hudCustomResourcesLayout == "horizontal"
    val resourcesAbove = settings.hudCustomResourcesPosition == "above"
    Column(
        modifier = Modifier.testTag("rwpp.hud.telemetry"),
        horizontalAlignment = androidx.compose.ui.Alignment.End,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (resourcesAbove) AeroCustomResourceHud(resources, horizontal)
        creditsSnapshot?.let { snapshot ->
            if (!creditsEnhanced) {
                val plainCreditsText = buildCreditsAnnotatedString(
                    snapshot = snapshot,
                    enhanced = false,
                    normalAccent = colors.primary,
                    flashIntensity = 0f,
                    carryTier = 0,
                )
                Text(
                    plainCreditsText,
                    Modifier
                        .clip(statusShape)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    panelTopBase.copy(alpha = hudPanelAlpha(0.32f)),
                                    panelBottomBase.copy(alpha = hudPanelAlpha(0.42f)),
                                )
                            )
                        )
                        .then(
                            if (themeBorderBrush != null) Modifier.border(1.dp, themeBorderBrush, statusShape)
                            else Modifier.border(1.dp, colors.primary.copy(alpha = 0.28f), statusShape)
                        )
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    textAlign = TextAlign.End,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.sp * creditsScale,
                        shadow = Shadow(Color.Black, Offset(1f, 1f), 3f),
                    ),
                )
            } else {
                val progress = carryFlashProgress.value.coerceIn(0f, 1f)
                val profile = if (activeCarryTier > 0 && progress < 1f) creditsCarryFlashProfile(activeCarryTier) else null
                // Fast attack (0..0.12), luminous decay with harmonic pulse for higher carry tiers (万位+).
                val rawEnvelope = if (profile != null) {
                    val attack = (progress / 0.12f).coerceIn(0f, 1f)
                    val decay = (1f - progress).pow(1.45f)
                    val harmonic = if (profile.tier >= 3) {
                        val cycles = if (profile.tier >= 5) 3.0 else 2.0
                        0.78f + 0.22f * sin(progress * cycles * 2.0 * PI).toFloat()
                    } else 1f
                    (attack * decay * harmonic).coerceIn(0f, 1f)
                } else 0f
                val scalePop = if (profile != null) {
                    val popCurve = sin((progress.coerceAtMost(0.65f) / 0.65f) * PI).toFloat().coerceIn(0f, 1f)
                    1f + (profile.peakScale - 1f) * popCurve
                } else 1f
                val glowIntensity = (rawEnvelope * (profile?.glowStrength ?: 0f)).coerceIn(0f, 1f)
                val creditsText = buildCreditsAnnotatedString(
                    snapshot = snapshot,
                    enhanced = true,
                    normalAccent = colors.primary,
                    flashIntensity = glowIntensity,
                    carryTier = profile?.tier ?: 0,
                )
                val borderEmerald = lerp(CreditsPrimaryGreen.copy(alpha = 0.58f), CreditsFlashWhiteGreen, glowIntensity)
                val shadowColor = if (glowIntensity > 0.05f) {
                    lerp(Color(0xFF041C0C), CreditsGlowEmerald, glowIntensity * 0.70f)
                } else Color.Black

                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            scaleX = scalePop
                            scaleY = scalePop
                            transformOrigin = TransformOrigin(1f, 0.5f)
                        }
                        .clip(creditsShape)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    lerp(
                                        panelTopBase.copy(alpha = hudPanelAlpha(0.50f)),
                                        Color(0xFF105E2C).copy(alpha = hudPanelAlpha(0.84f)),
                                        glowIntensity * 0.85f,
                                    ),
                                    lerp(
                                        panelBottomBase.copy(alpha = hudPanelAlpha(0.62f)),
                                        Color(0xFF08381A).copy(alpha = hudPanelAlpha(0.88f)),
                                        glowIntensity * 0.72f,
                                    ),
                                )
                            )
                        )
                        .border(
                            width = (1.dp + (glowIntensity * (0.5f + 0.35f * (profile?.tier ?: 0))).dp),
                            color = borderEmerald,
                            shape = creditsShape,
                        )
                        .drawWithContent {
                            // Subtle radiant emerald aura inside the badge.
                            if (glowIntensity > 0.01f && profile != null) {
                                drawRect(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            CreditsFlashWhiteGreen.copy(alpha = 0.42f * glowIntensity),
                                            CreditsGlowEmerald.copy(alpha = 0.26f * glowIntensity),
                                            Color.Transparent,
                                        ),
                                        center = Offset(size.width * 0.5f, size.height * 0.5f),
                                        radius = maxOf(size.width, size.height) * (0.65f + 0.12f * profile.tier),
                                    )
                                )
                            }
                            drawContent()
                            if (glowIntensity > 0.01f && profile != null) {
                                // Sweeping diagonal luminous emerald-white shimmer across the pill (千位+).
                                val passes = profile.shimmerPasses
                                if (passes > 0) {
                                    val sweep = ((progress * passes) % 1f)
                                    val sweepCenterX = -size.width * 0.35f + sweep * size.width * 1.7f
                                    val bandHalf = size.width * (0.14f + 0.03f * profile.tier)
                                    drawRect(
                                        brush = Brush.linearGradient(
                                            colors = listOf(
                                                Color.Transparent,
                                                CreditsFlashWhiteGreen.copy(alpha = 0.54f * glowIntensity),
                                                Color.Transparent,
                                            ),
                                            start = Offset(sweepCenterX - bandHalf, 0f),
                                            end = Offset(sweepCenterX + bandHalf, size.height),
                                        )
                                    )
                                }
                                // Twin star-cross corner glints for 十万位 / 百万位+ milestones.
                                if (profile.showStarGlints) {
                                    val starAlpha = (glowIntensity * 0.95f).coerceIn(0f, 1f)
                                    val r = (4.dp + 1.5.dp * (profile.tier - 3)).toPx() * (0.65f + 0.35f * rawEnvelope)
                                    val stroke = 1.4.dp.toPx()
                                    for (center in listOf(
                                        Offset(size.width - 7.dp.toPx(), 6.dp.toPx()),
                                        Offset(7.dp.toPx(), size.height - 6.dp.toPx()),
                                    )) {
                                        drawLine(CreditsFlashWhiteGreen.copy(alpha = starAlpha), center + Offset(-r, 0f), center + Offset(r, 0f), stroke, StrokeCap.Round)
                                        drawLine(CreditsFlashWhiteGreen.copy(alpha = starAlpha), center + Offset(0f, -r), center + Offset(0f, r), stroke, StrokeCap.Round)
                                        drawCircle(CreditsPrimaryGreen.copy(alpha = starAlpha * 0.65f), r * 0.42f, center)
                                    }
                                }
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        creditsText,
                        textAlign = TextAlign.End,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 14.sp * creditsScale,
                            letterSpacing = 0.35.sp,
                            shadow = Shadow(
                                color = shadowColor,
                                offset = Offset(1f, 1f),
                                blurRadius = 3f + glowIntensity * 8f,
                            ),
                        ),
                    )
                }
            }
        }
        Text(
            status.takeIf { it.isNotEmpty() } ?: AnnotatedString(readI18n("rwpp.hud.telemetry.placeholder")),
            Modifier
                .clip(statusShape)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            panelTopBase.copy(alpha = hudPanelAlpha(0.32f)),
                            panelBottomBase.copy(alpha = hudPanelAlpha(0.42f)),
                        )
                    )
                )
                .then(
                    if (themeBorderBrush != null) Modifier.border(1.dp, themeBorderBrush, statusShape)
                    else Modifier.border(1.dp, colors.primary.copy(alpha = 0.28f), statusShape)
                )
                .padding(horizontal = 6.dp, vertical = 3.dp),
            color = colors.onSurface.copy(alpha = 0.92f),
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodySmall.copy(
                shadow = Shadow(
                    Color.Black,
                    Offset(1f, 1f),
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

internal fun shouldHandleEventHudClick(
    events: Boolean,
    visible: Boolean,
    isEditMode: Boolean,
    eventsLocked: Boolean,
): Boolean = events && visible && !isEditMode && !eventsLocked

@Composable
internal fun GameScreen.AeroGameMessages(events: Boolean) {
    val settings = koinInject<Settings>()
    var messages by remember { mutableStateOf<List<AnnotatedString>>(emptyList()) }
    var lastSample by remember { mutableLongStateOf(0L) }
    val displayCache = remember { NativeHudMessageDisplayCache<AnnotatedString>() }
    val nativeSampler = remember { NativeHudMessageSampler() }
    var eventsLocked by remember { mutableStateOf(settings.hudEventsLocked) }
    LaunchedEffect(events, isEditMode) {
        if (events) eventsLocked = settings.hudEventsLocked
    }
    OnGameUpdate {
        if (events) {
            val locked = settings.hudEventsLocked
            if (locked != eventsLocked) eventsLocked = locked
        }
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
            readI18n(
                when {
                    !events -> "rwpp.hud.chat.placeholder"
                    eventsLocked -> "rwpp.hud.events.placeholderLocked"
                    else -> "rwpp.hud.events.placeholder"
                }
            ),
        )
    ) else retained
    val clickableEvents = shouldHandleEventHudClick(events, visible, isEditMode, eventsLocked)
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
                .then(
                    if (clickableEvents) {
                        Modifier.clickable {
                            if (!settings.hudEventsLocked) {
                                GameEngine.getInstance().interfaceEngine.warLogInterface.jumpToOldestEntry()
                            }
                        }
                    } else Modifier
                )
        ) {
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
