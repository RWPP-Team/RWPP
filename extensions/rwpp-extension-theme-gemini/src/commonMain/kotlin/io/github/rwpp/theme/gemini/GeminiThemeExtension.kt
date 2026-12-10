/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.theme.gemini

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwml.api.Extension
import io.github.rwml.api.ExtensionContext
import io.github.rwml.api.Rwml
import io.github.rwml.api.i18n.Messages
import io.github.rwpp.api.event.EventOwner
import io.github.rwpp.api.logging.logger
import io.github.rwpp.api.ui.theme.OctagonCutShape
import io.github.rwpp.api.ui.theme.RwppAmbientStyle
import io.github.rwpp.api.ui.theme.RwppButtonStyle
import io.github.rwpp.api.ui.theme.RwppDialogTransitionKind
import io.github.rwpp.api.ui.theme.RwppHeaderStyle
import io.github.rwpp.api.ui.theme.RwppInputStyle
import io.github.rwpp.api.ui.theme.RwppListCardStyle
import io.github.rwpp.api.ui.theme.RwppNavigationStyle
import io.github.rwpp.api.ui.theme.RwppPanelStyle
import io.github.rwpp.api.ui.theme.RwppSceneTransitionKind
import io.github.rwpp.api.ui.theme.RwppScrollbarStyle
import io.github.rwpp.api.ui.theme.RwppSliderStyle
import io.github.rwpp.api.ui.theme.RwppThemeDefinition
import io.github.rwpp.api.ui.theme.RwppThemeRegistry
import io.github.rwpp.api.ui.theme.RwppThemeShapes
import io.github.rwpp.api.ui.theme.RwppThemeStyle
import io.github.rwpp.api.ui.theme.RwppToggleStyle
import io.github.rwpp.api.ui.theme.RwppTransitionStyle
import io.github.rwpp.api.ui.theme.RwppTypographyStyle
import io.github.rwpp.api.ui.theme.ThemeAmbientDrawContext
import io.github.rwpp.api.ui.theme.ThemeControlDrawContext
import io.github.rwpp.api.ui.theme.ThemeDividerDrawContext
import io.github.rwpp.api.ui.theme.ThemeHeaderDrawContext
import io.github.rwpp.api.ui.theme.ThemePanelDrawContext
import io.github.rwpp.api.ui.theme.ThemeScrollbarDrawContext
import io.github.rwpp.api.ui.theme.ThemeSliderDrawContext
import io.github.rwpp.api.ui.theme.ThemeToggleDrawContext
import io.github.rwpp.api.ui.theme.ThemeTransitionDrawContext
import java.util.Locale
import java.util.Properties
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val log = logger()

object GeminiThemeSpec {
    const val EXTENSION_ID = "io.github.rwpp.theme.gemini"
    const val THEME_ID = "Gemini Starlight"

    // Starry · Magical · Moon · Sparkling Gemini palette
    val DeepNightTop = Color(0xFF151C42)
    val DeepNightBottom = Color(0xFF0A0E24)
    val NebulaIndigo = Color(0xFF1B2352)
    val StarlightSapphire = Color(0xFF7CC2FF)
    val AstralCyan = Color(0xFF8EF0FF)
    val ArcaneViolet = Color(0xFFC49BFF)
    val MoonlitGold = Color(0xFFFFE391)
    val MoonSilver = Color(0xFFF3F6FF)
    val StardustLavender = Color(0xFFC1CAEE)
    val EclipseRose = Color(0xFFFF6E9E)

    val colorScheme = darkColorScheme(
        primary = StarlightSapphire,
        onPrimary = Color(0xFF071029),
        primaryContainer = Color(0xFF28428A),
        onPrimaryContainer = MoonSilver,
        secondary = ArcaneViolet,
        onSecondary = Color(0xFF140B29),
        secondaryContainer = Color(0xFF452E7A),
        onSecondaryContainer = Color(0xFFF5EEFF),
        tertiary = MoonlitGold,
        onTertiary = Color(0xFF241A05),
        tertiaryContainer = Color(0xFF5D481A),
        onTertiaryContainer = Color(0xFFFFF7DC),
        background = Color(0xFF0B0F24),
        onBackground = MoonSilver,
        surface = Color(0xFF101633),
        onSurface = MoonSilver,
        surfaceVariant = Color(0xFF1D254D),
        onSurfaceVariant = StardustLavender,
        surfaceContainerLowest = DeepNightBottom,
        surfaceContainerLow = Color(0xFF101531),
        surfaceContainer = Color(0xFF171E42),
        surfaceContainerHigh = DeepNightTop,
        surfaceContainerHighest = Color(0xFF232D5E),
        outline = Color(0xFF7D93D6),
        outlineVariant = Color(0xFF424E8A),
        inversePrimary = Color(0xFF3E65B8),
        error = EclipseRose,
        onError = Color(0xFF2A0514),
        errorContainer = Color(0xFF6B1E3D),
        onErrorContainer = Color(0xFFFFE8F0),
    )

    val style = RwppThemeStyle(
        shapes = RwppThemeShapes(
            panel = OctagonCutShape(16f),
            dialog = OctagonCutShape(14f),
            menuButton = OctagonCutShape(10f),
            button = OctagonCutShape(9f),
            control = OctagonCutShape(7f),
            compact = RoundedCornerShape(4.dp),
            badge = RoundedCornerShape(8.dp),
        ),
        panel = RwppPanelStyle(
            borderWidth = 1.25.dp,
            topAlpha = 0.86f,
            bottomAlpha = 0.94f,
            surfaceTopColor = DeepNightTop,
            surfaceBottomColor = DeepNightBottom,
            borderBrush = { accent ->
                Brush.linearGradient(
                    colors = listOf(
                        accent,
                        ArcaneViolet,
                        MoonlitGold.copy(alpha = 0.92f),
                        AstralCyan,
                        accent,
                    )
                )
            },
            backgroundPainter = { ctx -> drawGeminiPanelNebula(ctx) },
            foregroundPainter = { ctx -> drawGeminiPanelFiligree(ctx) },
            animated = true,
        ),
        button = RwppButtonStyle(
            borderWidth = 1.25.dp,
            hoverScale = 1.025f,
            pressScale = 0.96f,
            showLeftAccentBar = true,
            showTrailingIndicatorDot = false,
            hoverTextColor = MoonSilver,
            pressTextColor = MoonlitGold,
            menuButtonBackgroundPainter = { ctx -> drawGeminiButtonBackground(ctx) },
            buttonBackgroundPainter = { ctx -> drawGeminiButtonBackground(ctx) },
            iconButtonBackgroundPainter = { ctx -> drawGeminiButtonBackground(ctx) },
            foregroundOverlayPainter = { ctx -> drawGeminiButtonSparkles(ctx) },
            animated = true,
        ),
        header = RwppHeaderStyle(
            showLeadingBar = false,
            letterSpacing = 2.4.sp,
            leadingEmblemWidth = 16.dp,
            leadingEmblemHeight = 16.dp,
            leadingEmblemPainter = { ctx -> drawGeminiHeaderStar(ctx) },
            dividerHeight = 6.dp,
            dividerPainter = { ctx -> drawGeminiConstellationDivider(ctx) },
        ),
        typography = RwppTypographyStyle(
            useMonospaceControls = false,
            displayLetterSpacing = 5.sp,
        ),
        transition = RwppTransitionStyle(
            dialogEffect = RwppDialogTransitionKind.CELESTIAL_BLOOM,
            sceneEffect = RwppSceneTransitionKind.STARLIGHT_VEIL,
            dialogOverlayPainter = { ctx -> drawGeminiDialogMagicCircle(ctx) },
            sceneOverlayPainter = { ctx -> drawGeminiSceneStarlightVeil(ctx) },
        ),
        ambient = RwppAmbientStyle(
            backdropPainter = { ctx -> drawGeminiCelestialSky(ctx) },
            animated = true,
            alphaOverWallpaper = 0.55f,
        ),
        sounds = GeminiStarlightSounds.soundStyle,
        input = RwppInputStyle(
            borderWidth = 1.25.dp,
            showBracketedLabel = false,
            showFocusAccentBar = false,
            backgroundPainter = { ctx -> drawGeminiInputBackground(ctx) },
            foregroundPainter = { ctx -> drawGeminiInputOverlay(ctx) },
            animated = true,
        ),
        toggle = RwppToggleStyle(
            borderWidth = 1.25.dp,
            indicatorSize = 18.dp,
            backgroundPainter = { ctx -> drawGeminiToggleBackground(ctx) },
            foregroundPainter = { ctx -> drawGeminiToggleOverlay(ctx) },
            indicatorPainter = { ctx -> drawGeminiCheckboxIndicator(ctx) },
            animated = true,
        ),
        slider = RwppSliderStyle(
            borderWidth = 1.25.dp,
            trackHeight = 24.dp,
            thumbWidth = 14.dp,
            trackPainter = { ctx -> drawGeminiSliderTrack(ctx) },
            thumbPainter = { ctx -> drawGeminiSliderThumb(ctx) },
            animated = true,
        ),
        navigation = RwppNavigationStyle(
            containerBorderWidth = 1.25.dp,
            tabBorderWidth = 1.25.dp,
            showSelectedUnderline = false,
            selectedTextColor = MoonSilver,
            hoverTextColor = MoonlitGold,
            containerBackgroundPainter = { ctx -> drawGeminiNavContainerBackground(ctx) },
            containerForegroundPainter = { ctx -> drawGeminiNavContainerOverlay(ctx) },
            tabBackgroundPainter = { ctx -> drawGeminiTabBackground(ctx) },
            tabForegroundPainter = { ctx -> drawGeminiTabOverlay(ctx) },
            animated = true,
        ),
        scrollbar = RwppScrollbarStyle(
            thumbThickness = 9.dp,
            borderWidth = 1.dp,
            showCenterCore = false,
            thumbShape = RoundedCornerShape(4.dp),
            trackPainter = { ctx -> drawGeminiScrollbarTrack(ctx) },
            thumbPainter = { ctx -> drawGeminiScrollbarThumb(ctx) },
            animated = true,
        ),
        listCard = RwppListCardStyle(
            borderWidth = 1.dp,
            hoverScale = 1.008f,
            pressScale = 0.992f,
            showLeftAccentBar = false,
            headerBackgroundPainter = { ctx -> drawGeminiListHeader(ctx) },
            backgroundPainter = { ctx -> drawGeminiListCardBackground(ctx) },
            foregroundPainter = { ctx -> drawGeminiListCardForeground(ctx) },
            animated = true,
        ),
    )

    val definition = RwppThemeDefinition(
        id = THEME_ID,
        colorScheme = colorScheme,
        displayName = "Gemini Starlight",
        displayNameKey = "rwpp.theme.gemini.name",
        description = "Midnight nebula, waxing crescent moon, arcane filigree, and sparkling Gemini starlight.",
        descriptionKey = "rwpp.theme.gemini.description",
        author = "RWPP contributors",
        extensionId = EXTENSION_ID,
        style = style,
        previewColors = listOf(
            StarlightSapphire,
            ArcaneViolet,
            MoonlitGold,
            AstralCyan,
            DeepNightTop,
        ),
    )
}

/** Draws a luminous 4-point Gemini star (✦) with optional outer halo glow. */
private fun DrawScope.drawFourPointStar(
    center: Offset,
    outerRadius: Float,
    color: Color,
    innerRatio: Float = 0.24f,
    glowAlpha: Float = 0.32f,
) {
    if (outerRadius <= 0.5f) return
    if (glowAlpha > 0.01f) {
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(color.copy(alpha = glowAlpha), Color.Transparent),
                center = center,
                radius = outerRadius * 2.1f,
            ),
            radius = outerRadius * 2.1f,
            center = center,
        )
    }
    val inner = outerRadius * innerRatio
    val path = Path().apply {
        moveTo(center.x, center.y - outerRadius)
        quadraticTo(center.x + inner * 0.45f, center.y - inner * 0.45f, center.x + outerRadius, center.y)
        quadraticTo(center.x + inner * 0.45f, center.y + inner * 0.45f, center.x, center.y + outerRadius)
        quadraticTo(center.x - inner * 0.45f, center.y + inner * 0.45f, center.x - outerRadius, center.y)
        quadraticTo(center.x - inner * 0.45f, center.y - inner * 0.45f, center.x, center.y - outerRadius)
        close()
    }
    drawPath(path = path, color = color)
}

/** Draws a waxing crescent moon with soft lunar bloom. */
private fun DrawScope.drawCrescentMoon(
    center: Offset,
    radius: Float,
    moonColor: Color,
    cutoutColor: Color,
    haloAlpha: Float,
) {
    if (radius <= 1f) return
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                moonColor.copy(alpha = haloAlpha),
                GeminiThemeSpec.ArcaneViolet.copy(alpha = haloAlpha * 0.45f),
                Color.Transparent,
            ),
            center = center,
            radius = radius * 2.6f,
        ),
        radius = radius * 2.6f,
        center = center,
    )
    drawCircle(color = moonColor, radius = radius, center = center)
    drawCircle(
        color = cutoutColor,
        radius = radius * 0.84f,
        center = Offset(center.x + radius * 0.42f, center.y - radius * 0.14f),
    )
}

private fun DrawScope.drawGeminiPanelNebula(ctx: ThemePanelDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 8f || h < 8f) return
    val phase = ctx.timeSeconds
    val driftX = if (ctx.animationsEnabled) sin(phase * 0.55f) * w * 0.04f else 0f
    val driftY = if (ctx.animationsEnabled) cos(phase * 0.42f) * h * 0.04f else 0f

    // Top-right sapphire & violet astral mist.
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.22f * ctx.alpha),
                GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.12f * ctx.alpha),
                Color.Transparent,
            ),
            center = Offset(w * 0.84f + driftX, h * 0.14f + driftY),
            radius = maxOf(w, h) * 0.62f,
        )
    )
    // Bottom-left moonlit cyan aurora.
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                GeminiThemeSpec.AstralCyan.copy(alpha = 0.14f * ctx.alpha),
                GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.07f * ctx.alpha),
                Color.Transparent,
            ),
            center = Offset(w * 0.15f - driftX, h * 0.88f - driftY),
            radius = maxOf(w, h) * 0.55f,
        )
    )
}

private fun DrawScope.drawGeminiPanelFiligree(ctx: ThemePanelDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 44f || h < 32f) return

    val phase = ctx.timeSeconds
    val inset = 4.dp.toPx()
    val cut = 11.dp.toPx().coerceAtMost(minOf(w, h) * 0.25f)

    // Inner arcane octagonal hairline frame.
    val innerPath = Path().apply {
        moveTo(inset + cut, inset)
        lineTo(w - inset - cut, inset)
        lineTo(w - inset, inset + cut)
        lineTo(w - inset, h - inset - cut)
        lineTo(w - inset - cut, h - inset)
        lineTo(inset + cut, h - inset)
        lineTo(inset, h - inset - cut)
        lineTo(inset, inset + cut)
        close()
    }
    drawPath(
        path = innerPath,
        brush = Brush.linearGradient(
            colors = listOf(
                GeminiThemeSpec.MoonlitGold.copy(alpha = 0.26f * ctx.alpha),
                GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.18f * ctx.alpha),
                GeminiThemeSpec.AstralCyan.copy(alpha = 0.24f * ctx.alpha),
            )
        ),
        style = Stroke(width = 0.8.dp.toPx()),
    )

    // Twinkling corner 4-point Gemini sparkles.
    val sparkleBase = 4.2.dp.toPx()
    val corners = listOf(
        Offset(inset + cut * 0.45f, inset + cut * 0.45f) to 0.0f,
        Offset(w - inset - cut * 0.45f, inset + cut * 0.45f) to 1.6f,
        Offset(inset + cut * 0.45f, h - inset - cut * 0.45f) to 3.1f,
        Offset(w - inset - cut * 0.45f, h - inset - cut * 0.45f) to 4.7f,
    )
    for ((pos, offsetPhase) in corners) {
        val twinkle = if (ctx.animationsEnabled) 0.65f + 0.35f * sin(phase * 2.1f + offsetPhase) else 0.85f
        val starColor = if (offsetPhase < 2f) GeminiThemeSpec.MoonlitGold else GeminiThemeSpec.AstralCyan
        drawFourPointStar(
            center = pos,
            outerRadius = sparkleBase * twinkle,
            color = starColor.copy(alpha = 0.85f * twinkle * ctx.alpha),
            glowAlpha = 0.28f * twinkle * ctx.alpha,
        )
    }

    // Subtle waxing crescent moon emblem in upper-right corner of roomy panels.
    if (w >= 180.dp.toPx() && h >= 100.dp.toPx()) {
        val moonRadius = 7.dp.toPx()
        val moonCenter = Offset(w - 22.dp.toPx(), 18.dp.toPx())
        val pulse = if (ctx.animationsEnabled) 0.82f + 0.18f * sin(phase * 1.4f) else 0.9f
        drawCrescentMoon(
            center = moonCenter,
            radius = moonRadius,
            moonColor = GeminiThemeSpec.MoonlitGold.copy(alpha = 0.72f * pulse * ctx.alpha),
            cutoutColor = GeminiThemeSpec.DeepNightTop.copy(alpha = 0.96f),
            haloAlpha = 0.28f * pulse * ctx.alpha,
        )
        drawFourPointStar(
            center = Offset(moonCenter.x - moonRadius * 1.45f, moonCenter.y - moonRadius * 0.45f),
            outerRadius = 2.6.dp.toPx() * pulse,
            color = GeminiThemeSpec.MoonSilver.copy(alpha = 0.82f * pulse * ctx.alpha),
            glowAlpha = 0.22f * pulse,
        )
    }
}

private fun DrawScope.drawGeminiButtonBackground(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return

    val topColor = when {
        ctx.isDanger && ctx.isPressed -> Color(0xFF7B2148)
        ctx.isDanger && ctx.isHovered -> Color(0xFF5A1D3B)
        ctx.isDanger -> Color(0xFF331428)
        ctx.isPressed -> Color(0xFF354596)
        ctx.isHovered -> Color(0xFF25326E)
        else -> Color(0xFF171E44).copy(alpha = 0.82f)
    }
    val bottomColor = when {
        ctx.isDanger -> Color(0xFF1F0B1A)
        ctx.isPressed -> Color(0xFF212B66)
        ctx.isHovered -> Color(0xFF161D4A)
        else -> Color(0xFF0E1330).copy(alpha = 0.88f)
    }

    drawRect(
        brush = Brush.linearGradient(
            colors = listOf(topColor, bottomColor),
            start = Offset.Zero,
            end = Offset(w, h),
        )
    )

    if (ctx.isHovered || ctx.isPressed) {
        val shimmerShift = if (ctx.animationsEnabled) ((ctx.timeSeconds * 0.55f) % 1.4f) - 0.2f else 0.5f
        val shimmerCenter = Offset(w * shimmerShift, h * 0.5f)
        val glowColor = if (ctx.isDanger) GeminiThemeSpec.EclipseRose else GeminiThemeSpec.StarlightSapphire
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    GeminiThemeSpec.MoonlitGold.copy(alpha = if (ctx.isPressed) 0.34f else 0.20f),
                    glowColor.copy(alpha = if (ctx.isPressed) 0.30f else 0.18f),
                    GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.14f),
                    Color.Transparent,
                ),
                center = shimmerCenter,
                radius = maxOf(w * 0.55f, 36f),
            )
        )
    }
}

private fun DrawScope.drawGeminiButtonSparkles(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 24f || h < 16f) return

    val phase = ctx.timeSeconds
    // Delicate top lunar-silver highlight line.
    drawLine(
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.Transparent,
                GeminiThemeSpec.MoonSilver.copy(alpha = if (ctx.isHovered) 0.55f else 0.18f),
                GeminiThemeSpec.MoonlitGold.copy(alpha = if (ctx.isHovered) 0.65f else 0.15f),
                Color.Transparent,
            )
        ),
        start = Offset(w * 0.08f, 1.dp.toPx()),
        end = Offset(w * 0.92f, 1.dp.toPx()),
        strokeWidth = 1.dp.toPx(),
    )

    // Sparkling 4-point Gemini stars on hover/press.
    if (ctx.isHovered || ctx.isPressed) {
        val pulse = if (ctx.animationsEnabled) 0.72f + 0.28f * sin(phase * 4.5f) else 1f
        val mainColor = if (ctx.isPressed) GeminiThemeSpec.MoonlitGold else GeminiThemeSpec.AstralCyan
        drawFourPointStar(
            center = Offset(w - 14.dp.toPx(), h * 0.5f),
            outerRadius = (if (ctx.isPressed) 6.5.dp else 5.2.dp).toPx() * pulse,
            color = mainColor.copy(alpha = 0.95f),
            glowAlpha = 0.45f,
        )
        drawFourPointStar(
            center = Offset(w - 23.dp.toPx(), h * 0.28f),
            outerRadius = 2.8.dp.toPx() * (1.25f - pulse * 0.3f),
            color = GeminiThemeSpec.MoonlitGold.copy(alpha = 0.85f),
            glowAlpha = 0.30f,
        )
    }
}

private fun DrawScope.drawGeminiHeaderStar(ctx: ThemeHeaderDrawContext) {
    val center = Offset(size.width * 0.5f, size.height * 0.5f)
    val pulse = if (ctx.animationsEnabled) 0.86f + 0.14f * sin(ctx.timeSeconds * 2.4f) else 0.95f
    val radius = minOf(size.width, size.height) * 0.48f * pulse
    drawFourPointStar(
        center = center,
        outerRadius = radius,
        color = ctx.tertiaryColor,
        glowAlpha = 0.42f,
    )
    drawFourPointStar(
        center = center,
        outerRadius = radius * 0.52f,
        color = GeminiThemeSpec.MoonSilver,
        glowAlpha = 0.15f,
    )
}

private fun DrawScope.drawGeminiConstellationDivider(ctx: ThemeDividerDrawContext) {
    val w = size.width
    val midY = size.height * 0.5f
    if (w < 8f) return

    drawLine(
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.Transparent,
                ctx.accentColor.copy(alpha = 0.65f),
                ctx.secondaryColor.copy(alpha = 0.85f),
                ctx.tertiaryColor.copy(alpha = 0.95f),
                ctx.secondaryColor.copy(alpha = 0.85f),
                ctx.accentColor.copy(alpha = 0.65f),
                Color.Transparent,
            )
        ),
        start = Offset(0f, midY),
        end = Offset(w, midY),
        strokeWidth = 1.dp.toPx(),
    )

    val pulse = if (ctx.animationsEnabled) 0.8f + 0.2f * sin(ctx.timeSeconds * 2.6f) else 0.9f
    drawFourPointStar(
        center = Offset(w * 0.5f, midY),
        outerRadius = 3.2.dp.toPx() * pulse,
        color = ctx.tertiaryColor,
        glowAlpha = 0.35f,
    )
}

private fun DrawScope.drawGeminiDialogMagicCircle(ctx: ThemeTransitionDrawContext) {
    val w = size.width
    val h = size.height
    val center = Offset(w * 0.5f, h * 0.5f)
    val maxR = minOf(w, h) * 0.48f
    val p = ctx.progress.coerceIn(0f, 1f)
    if (p <= 0.01f || maxR <= 4f) return

    // Soft lunar-starlight bloom.
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                GeminiThemeSpec.MoonlitGold.copy(alpha = 0.35f * p),
                ctx.primaryColor.copy(alpha = 0.28f * p),
                ctx.secondaryColor.copy(alpha = 0.18f * p),
                Color.Transparent,
            ),
            center = center,
            radius = maxOf(w, h) * 0.65f,
        ),
        blendMode = BlendMode.Screen,
    )

    // Expanding dashed arcane ring + 4 orbital Gemini stars.
    val ringR = maxR * (0.55f + 0.42f * ctx.timeSeconds)
    drawCircle(
        color = GeminiThemeSpec.MoonlitGold.copy(alpha = 0.55f * p),
        radius = ringR,
        center = center,
        style = Stroke(
            width = 1.5.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 6.dp.toPx())),
        ),
    )
    for (i in 0 until 4) {
        val angle = (i * PI * 0.5 + ctx.timeSeconds * 1.1).toFloat()
        val pos = Offset(center.x + cos(angle) * ringR, center.y + sin(angle) * ringR)
        drawFourPointStar(
            center = pos,
            outerRadius = 6.dp.toPx() * p,
            color = GeminiThemeSpec.MoonSilver.copy(alpha = 0.9f * p),
            glowAlpha = 0.4f * p,
        )
    }
}

private fun DrawScope.drawGeminiSceneStarlightVeil(ctx: ThemeTransitionDrawContext) {
    val w = size.width
    val h = size.height
    val p = ctx.progress.coerceIn(0f, 1f)
    if (p <= 0.01f) return

    val sweepX = w * (0.15f + 0.70f * ctx.timeSeconds)
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                GeminiThemeSpec.MoonlitGold.copy(alpha = 0.26f * p),
                GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.24f * p),
                GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.18f * p),
                Color.Transparent,
            ),
            center = Offset(sweepX, h * 0.42f),
            radius = maxOf(w, h) * 0.72f,
        ),
        blendMode = BlendMode.Screen,
    )

    // Sparkling stardust stars sweeping across the scene transition.
    val sparkleAnchors = listOf(
        Offset(0.18f, 0.24f),
        Offset(0.36f, 0.62f),
        Offset(0.54f, 0.30f),
        Offset(0.71f, 0.58f),
        Offset(0.84f, 0.26f),
        Offset(0.28f, 0.78f),
        Offset(0.64f, 0.80f),
    )
    sparkleAnchors.forEachIndexed { index, anchor ->
        val starCenter = Offset(w * anchor.x, h * anchor.y)
        val radius = (5.dp + (index % 3).dp * 2f).toPx() * p
        val starColor = when (index % 3) {
            0 -> GeminiThemeSpec.MoonlitGold
            1 -> GeminiThemeSpec.AstralCyan
            else -> GeminiThemeSpec.ArcaneViolet
        }
        drawFourPointStar(
            center = starCenter,
            outerRadius = radius,
            color = starColor.copy(alpha = 0.88f * p),
            glowAlpha = 0.42f * p,
        )
    }
}

private val GEMINI_TWIN_STARS: List<Pair<Float, Float>> = listOf(
    0.72f to 0.16f, // Castor
    0.80f to 0.19f, // Pollux
    0.69f to 0.27f,
    0.77f to 0.30f,
    0.66f to 0.38f,
    0.74f to 0.41f,
    0.83f to 0.36f,
)

private val GEMINI_CONSTELLATION_EDGES: List<Pair<Int, Int>> = listOf(
    0 to 1,
    0 to 2,
    1 to 3,
    2 to 3,
    2 to 4,
    3 to 5,
    3 to 6,
)

private val BACKGROUND_STARS: List<Triple<Float, Float, Float>> = listOf(
    Triple(0.06f, 0.12f, 1.0f),
    Triple(0.14f, 0.26f, 0.7f),
    Triple(0.22f, 0.11f, 1.2f),
    Triple(0.31f, 0.21f, 0.8f),
    Triple(0.41f, 0.14f, 1.1f),
    Triple(0.52f, 0.18f, 0.9f),
    Triple(0.61f, 0.09f, 1.0f),
    Triple(0.91f, 0.14f, 1.3f),
    Triple(0.94f, 0.31f, 0.8f),
    Triple(0.09f, 0.56f, 0.9f),
    Triple(0.18f, 0.73f, 1.1f),
    Triple(0.27f, 0.86f, 0.8f),
    Triple(0.45f, 0.82f, 1.0f),
    Triple(0.58f, 0.76f, 0.75f),
    Triple(0.86f, 0.68f, 1.15f),
    Triple(0.92f, 0.84f, 0.95f),
    Triple(0.36f, 0.48f, 0.7f),
    Triple(0.55f, 0.44f, 0.85f),
)

private fun DrawScope.drawGeminiCelestialSky(ctx: ThemeAmbientDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return

    val veilAlpha = if (ctx.hasCustomWallpaper) 0.52f else 0.84f
    val phase = ctx.timeSeconds

    // Midnight-indigo celestial twilight sky gradient.
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(
                Color(0xFF070A1F).copy(alpha = veilAlpha),
                Color(0xFF10163A).copy(alpha = veilAlpha * 0.88f),
                Color(0xFF16133B).copy(alpha = veilAlpha * 0.82f),
            )
        )
    )

    // Twin dreamy nebula clouds (Sapphire & Arcane Violet).
    val sway = if (ctx.animationsEnabled) sin(phase * 0.32f) * w * 0.03f else 0f
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.22f * veilAlpha),
                GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.11f * veilAlpha),
                Color.Transparent,
            ),
            center = Offset(w * 0.78f + sway, h * 0.24f),
            radius = maxOf(w, h) * 0.52f,
        )
    )
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                GeminiThemeSpec.AstralCyan.copy(alpha = 0.16f * veilAlpha),
                GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.08f * veilAlpha),
                Color.Transparent,
            ),
            center = Offset(w * 0.18f - sway, h * 0.78f),
            radius = maxOf(w, h) * 0.48f,
        )
    )

    // Luminous waxing crescent moon in upper-right celestial sky.
    val moonRadius = (minOf(w, h) * 0.055f).coerceIn(22.dp.toPx(), 46.dp.toPx())
    val moonCenter = Offset(w * 0.86f, h * 0.18f)
    val moonPulse = if (ctx.animationsEnabled) 0.86f + 0.14f * sin(phase * 0.9f) else 0.95f
    drawCrescentMoon(
        center = moonCenter,
        radius = moonRadius,
        moonColor = GeminiThemeSpec.MoonlitGold.copy(alpha = 0.78f * moonPulse),
        cutoutColor = Color(0xFF0B102E).copy(alpha = 0.96f),
        haloAlpha = 0.34f * moonPulse,
    )

    // Faint Gemini (双子座) constellation threads connecting Castor & Pollux.
    val starOffsets = GEMINI_TWIN_STARS.map { (fx, fy) -> Offset(w * fx, h * fy) }
    val threadColor = GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.24f)
    for ((a, b) in GEMINI_CONSTELLATION_EDGES) {
        drawLine(
            color = threadColor,
            start = starOffsets[a],
            end = starOffsets[b],
            strokeWidth = 1.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
    starOffsets.forEachIndexed { idx, pos ->
        val twinkle = if (ctx.animationsEnabled) 0.72f + 0.28f * sin(phase * 1.9f + idx * 0.9f) else 0.9f
        val isTwinBright = idx <= 1
        val radius = (if (isTwinBright) 7.dp else 4.dp).toPx() * twinkle
        val color = if (idx == 0) GeminiThemeSpec.AstralCyan else if (idx == 1) GeminiThemeSpec.MoonlitGold else GeminiThemeSpec.MoonSilver
        drawFourPointStar(
            center = pos,
            outerRadius = radius,
            color = color.copy(alpha = (if (isTwinBright) 0.92f else 0.68f) * twinkle),
            glowAlpha = if (isTwinBright) 0.42f * twinkle else 0.22f * twinkle,
        )
    }

    // Drifting twinkling starfield sparkles.
    BACKGROUND_STARS.forEachIndexed { idx, (fx, fy, weight) ->
        val twinkle = if (ctx.animationsEnabled) 0.45f + 0.55f * (0.5f + 0.5f * sin(phase * (1.4f + (idx % 4) * 0.35f) + idx * 1.3f)) else 0.75f
        val pos = Offset(w * fx, h * fy)
        val color = when (idx % 4) {
            0 -> GeminiThemeSpec.MoonlitGold
            1 -> GeminiThemeSpec.AstralCyan
            2 -> GeminiThemeSpec.ArcaneViolet
            else -> GeminiThemeSpec.MoonSilver
        }
        if (idx % 3 == 0) {
            drawFourPointStar(
                center = pos,
                outerRadius = (4.2.dp.toPx() * weight) * twinkle,
                color = color.copy(alpha = 0.78f * twinkle),
                glowAlpha = 0.28f * twinkle,
            )
        } else {
            drawCircle(
                color = color.copy(alpha = 0.72f * twinkle),
                radius = (1.6.dp.toPx() * weight),
                center = pos,
            )
        }
    }
}

private fun DrawScope.drawGeminiInputBackground(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val top = if (ctx.isFocused) Color(0xFF182252) else Color(0xFF0E1330)
    val bottom = if (ctx.isFocused) Color(0xFF11183D) else Color(0xFF090D22)
    drawRect(
        brush = Brush.verticalGradient(colors = listOf(top, bottom), startY = 0f, endY = h),
    )
    if (ctx.isFocused) {
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.16f),
                    GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.08f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.25f, h * 0.5f),
                radius = maxOf(w * 0.6f, 40f),
            )
        )
    }
}

private fun DrawScope.drawGeminiInputOverlay(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 16f || h < 10f) return
    drawLine(
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.Transparent,
                GeminiThemeSpec.MoonSilver.copy(alpha = if (ctx.isFocused) 0.55f else 0.16f),
                GeminiThemeSpec.MoonlitGold.copy(alpha = if (ctx.isFocused) 0.65f else 0.12f),
                Color.Transparent,
            )
        ),
        start = Offset(w * 0.06f, 1.dp.toPx()),
        end = Offset(w * 0.94f, 1.dp.toPx()),
        strokeWidth = 1.dp.toPx(),
    )
    if (ctx.isFocused) {
        val pulse = if (ctx.animationsEnabled) 0.78f + 0.22f * sin(ctx.timeSeconds * 3.4f) else 0.95f
        drawFourPointStar(
            center = Offset(w - 10.dp.toPx(), h * 0.5f),
            outerRadius = 4.dp.toPx() * pulse,
            color = GeminiThemeSpec.MoonlitGold.copy(alpha = 0.85f),
            glowAlpha = 0.35f,
        )
    }
}

private fun DrawScope.drawGeminiToggleBackground(ctx: ThemeToggleDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val top = when {
        ctx.isPressed -> Color(0xFF344496)
        ctx.checked && ctx.isHovered -> Color(0xFF28367A)
        ctx.checked -> Color(0xFF1E2960)
        ctx.isHovered -> Color(0xFF1A2250)
        else -> Color(0xFF111636).copy(alpha = 0.85f)
    }
    val bottom = when {
        ctx.checked -> Color(0xFF131940)
        else -> Color(0xFF0A0E26).copy(alpha = 0.90f)
    }
    drawRect(
        brush = Brush.linearGradient(colors = listOf(top, bottom), start = Offset.Zero, end = Offset(w, h)),
    )
    if (ctx.checked || ctx.isHovered) {
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    GeminiThemeSpec.ArcaneViolet.copy(alpha = if (ctx.checked) 0.22f else 0.12f),
                    GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.10f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.85f, h * 0.5f),
                radius = maxOf(w * 0.5f, 32f),
            )
        )
    }
}

private fun DrawScope.drawGeminiToggleOverlay(ctx: ThemeToggleDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 16f || h < 10f) return
    drawLine(
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.Transparent,
                GeminiThemeSpec.MoonSilver.copy(alpha = if (ctx.checked || ctx.isHovered) 0.45f else 0.14f),
                GeminiThemeSpec.MoonlitGold.copy(alpha = if (ctx.checked) 0.55f else 0.10f),
                Color.Transparent,
            )
        ),
        start = Offset(w * 0.08f, 1.dp.toPx()),
        end = Offset(w * 0.92f, 1.dp.toPx()),
        strokeWidth = 1.dp.toPx(),
    )
}

private fun DrawScope.drawGeminiCheckboxIndicator(ctx: ThemeToggleDrawContext) {
    val w = size.width
    val h = size.height
    val cx = w * 0.5f
    val cy = h * 0.5f
    val r = minOf(w, h) * 0.46f
    val diamond = Path().apply {
        moveTo(cx, cy - r)
        lineTo(cx + r, cy)
        lineTo(cx, cy + r)
        lineTo(cx - r, cy)
        close()
    }
    drawPath(
        path = diamond,
        brush = Brush.verticalGradient(
            colors = if (ctx.checked) {
                listOf(Color(0xFF354A9E), Color(0xFF232C6E))
            } else {
                listOf(Color(0xFF0E1330), Color(0xFF090D22))
            }
        ),
    )
    drawPath(
        path = diamond,
        color = when {
            ctx.checked -> GeminiThemeSpec.MoonlitGold
            ctx.isHovered -> GeminiThemeSpec.StarlightSapphire
            else -> GeminiThemeSpec.StardustLavender.copy(alpha = 0.55f)
        },
        style = Stroke(width = 1.2.dp.toPx()),
    )
    if (ctx.checked) {
        val pulse = if (ctx.animationsEnabled) 0.85f + 0.15f * sin(ctx.timeSeconds * 3.0f) else 0.95f
        drawFourPointStar(
            center = Offset(cx, cy),
            outerRadius = r * 0.72f * pulse,
            color = GeminiThemeSpec.MoonlitGold,
            glowAlpha = 0.45f,
        )
        drawFourPointStar(
            center = Offset(cx, cy),
            outerRadius = r * 0.36f,
            color = GeminiThemeSpec.MoonSilver,
            glowAlpha = 0.15f,
        )
    }
}

private fun DrawScope.drawGeminiSliderTrack(ctx: ThemeSliderDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF0A0E26), Color(0xFF151C44)),
            startY = 0f,
            endY = h,
        )
    )
    val startX = if (ctx.isRange) (w * ctx.startFraction).coerceIn(0f, w) else 0f
    val endX = (w * ctx.fraction).coerceIn(startX, w)
    val fillW = (endX - startX).coerceAtLeast(0f)
    if (fillW > 0f) {
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(
                    GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.45f),
                    GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.70f),
                    GeminiThemeSpec.MoonlitGold.copy(alpha = 0.78f),
                ),
                startX = startX,
                endX = endX.coerceAtLeast(startX + 1f),
            ),
            topLeft = Offset(startX, 0f),
            size = Size(fillW, h),
        )
        drawLine(
            brush = Brush.horizontalGradient(
                colors = listOf(
                    GeminiThemeSpec.AstralCyan.copy(alpha = 0.85f),
                    GeminiThemeSpec.MoonlitGold.copy(alpha = 0.95f),
                ),
                startX = startX,
                endX = endX.coerceAtLeast(startX + 1f),
            ),
            start = Offset(startX, h * 0.5f),
            end = Offset(endX, h * 0.5f),
            strokeWidth = 1.5.dp.toPx(),
        )
    }
    val nodes = 8
    val step = w / nodes
    for (i in 1 until nodes) {
        val x = i * step
        val filled = x in startX..endX
        drawCircle(
            color = if (filled) GeminiThemeSpec.MoonSilver.copy(alpha = 0.75f) else GeminiThemeSpec.StardustLavender.copy(alpha = 0.25f),
            radius = if (filled) 1.5.dp.toPx() else 1.dp.toPx(),
            center = Offset(x, h * 0.5f),
        )
    }
}

private fun DrawScope.drawGeminiSliderThumb(ctx: ThemeSliderDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val cx = w * 0.5f
    val cy = h * 0.5f
    val cut = minOf(w, h) * 0.24f
    val facet = Path().apply {
        moveTo(cut, 1f)
        lineTo(w - cut, 1f)
        lineTo(w - 1f, cut)
        lineTo(w - 1f, h - cut)
        lineTo(w - cut, h - 1f)
        lineTo(cut, h - 1f)
        lineTo(1f, h - cut)
        lineTo(1f, cut)
        close()
    }
    drawPath(
        path = facet,
        brush = Brush.verticalGradient(
            colors = listOf(
                if (ctx.isDragging || ctx.isHovered) GeminiThemeSpec.MoonlitGold else GeminiThemeSpec.AstralCyan,
                GeminiThemeSpec.StarlightSapphire,
                GeminiThemeSpec.ArcaneViolet,
            )
        ),
    )
    drawPath(
        path = facet,
        color = GeminiThemeSpec.MoonSilver.copy(alpha = 0.9f),
        style = Stroke(width = 1.dp.toPx()),
    )
    drawFourPointStar(
        center = Offset(cx, cy),
        outerRadius = minOf(w, h) * 0.34f,
        color = Color(0xFF0A0E24),
        glowAlpha = 0f,
    )
}

private fun DrawScope.drawGeminiNavContainerBackground(ctx: ThemePanelDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF0C102B).copy(alpha = 0.92f), Color(0xFF141B42).copy(alpha = 0.92f)),
            startY = 0f,
            endY = h,
        )
    )
}

private fun DrawScope.drawGeminiNavContainerOverlay(ctx: ThemePanelDrawContext) {
    val w = size.width
    if (w < 16f) return
    drawLine(
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.Transparent,
                GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.35f),
                GeminiThemeSpec.MoonlitGold.copy(alpha = 0.45f),
                GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.35f),
                Color.Transparent,
            )
        ),
        start = Offset(w * 0.04f, 1.dp.toPx()),
        end = Offset(w * 0.96f, 1.dp.toPx()),
        strokeWidth = 1.dp.toPx(),
    )
}

private fun DrawScope.drawGeminiTabBackground(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    if (ctx.isSelected || ctx.isPressed) {
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color(0xFF2B3B84),
                    Color(0xFF392978),
                    Color(0xFF1E2960),
                ),
                start = Offset.Zero,
                end = Offset(w, h),
            )
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    GeminiThemeSpec.MoonlitGold.copy(alpha = 0.22f),
                    GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.16f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.5f, h * 0.85f),
                radius = maxOf(w * 0.55f, 32f),
            )
        )
    } else if (ctx.isHovered) {
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF1F2860).copy(alpha = 0.72f), Color(0xFF141B44).copy(alpha = 0.72f)),
            )
        )
    }
}

private fun DrawScope.drawGeminiTabOverlay(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 16f || h < 10f) return
    if (ctx.isSelected) {
        val barY = h - 2.dp.toPx()
        drawLine(
            brush = Brush.horizontalGradient(
                colors = listOf(
                    Color.Transparent,
                    GeminiThemeSpec.AstralCyan,
                    GeminiThemeSpec.MoonlitGold,
                    GeminiThemeSpec.ArcaneViolet,
                    Color.Transparent,
                )
            ),
            start = Offset(w * 0.10f, barY),
            end = Offset(w * 0.90f, barY),
            strokeWidth = 1.8.dp.toPx(),
        )
        val pulse = if (ctx.animationsEnabled) 0.82f + 0.18f * sin(ctx.timeSeconds * 3.0f) else 0.95f
        drawFourPointStar(
            center = Offset(w * 0.5f, barY - 1.dp.toPx()),
            outerRadius = 3.2.dp.toPx() * pulse,
            color = GeminiThemeSpec.MoonlitGold,
            glowAlpha = 0.40f,
        )
    }
}

private fun DrawScope.drawGeminiScrollbarTrack(ctx: ThemeScrollbarDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    drawRect(color = Color(0xFF0A0E26).copy(alpha = 0.62f))
    drawRect(
        color = GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.24f),
        style = Stroke(width = 0.8.dp.toPx()),
    )
}

private fun DrawScope.drawGeminiScrollbarThumb(ctx: ThemeScrollbarDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val colors = if (ctx.isSelected) {
        listOf(GeminiThemeSpec.AstralCyan, GeminiThemeSpec.MoonlitGold, GeminiThemeSpec.ArcaneViolet)
    } else if (ctx.isHighlighted) {
        listOf(GeminiThemeSpec.StarlightSapphire, GeminiThemeSpec.ArcaneViolet, GeminiThemeSpec.MoonlitGold.copy(alpha = 0.85f))
    } else {
        listOf(
            GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.58f),
            GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.62f),
        )
    }
    drawRect(
        brush = if (ctx.isVertical) {
            Brush.verticalGradient(colors = colors, startY = 0f, endY = h)
        } else {
            Brush.horizontalGradient(colors = colors, startX = 0f, endX = w)
        }
    )
    if (ctx.isHighlighted && minOf(w, h) >= 6.dp.toPx()) {
        val pulse = if (ctx.animationsEnabled) 0.80f + 0.20f * sin(ctx.timeSeconds * 3.2f) else 0.95f
        drawFourPointStar(
            center = Offset(w * 0.5f, h * 0.5f),
            outerRadius = (minOf(w, h) * 0.42f) * pulse,
            color = GeminiThemeSpec.MoonSilver,
            glowAlpha = 0.30f,
        )
    }
}

private fun DrawScope.drawGeminiListHeader(ctx: ThemePanelDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    drawRect(
        brush = Brush.linearGradient(
            colors = listOf(
                Color(0xFF1C2454).copy(alpha = 0.94f * ctx.alpha),
                Color(0xFF141B40).copy(alpha = 0.96f * ctx.alpha),
            ),
            start = Offset.Zero,
            end = Offset(w, h),
        )
    )
    drawLine(
        brush = Brush.horizontalGradient(
            colors = listOf(
                GeminiThemeSpec.StarlightSapphire.copy(alpha = 0.40f * ctx.alpha),
                GeminiThemeSpec.MoonlitGold.copy(alpha = 0.55f * ctx.alpha),
                GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.40f * ctx.alpha),
            )
        ),
        start = Offset(0f, h - 0.75f),
        end = Offset(w, h - 0.75f),
        strokeWidth = 1.dp.toPx(),
    )
}

private fun DrawScope.drawGeminiListCardBackground(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return

    val topColor = when {
        ctx.isDanger -> Color(0xFF331428).copy(alpha = 0.88f)
        ctx.isPressed -> Color(0xFF283578).copy(alpha = 0.92f)
        ctx.isSelected -> Color(0xFF232F6B).copy(alpha = 0.90f)
        ctx.isHovered -> Color(0xFF1D2658).copy(alpha = 0.88f)
        else -> Color(0xFF13193C).copy(alpha = 0.84f)
    }
    val bottomColor = when {
        ctx.isDanger -> Color(0xFF1E0B18).copy(alpha = 0.92f)
        ctx.isPressed -> Color(0xFF1A2252).copy(alpha = 0.94f)
        ctx.isSelected -> Color(0xFF151C46).copy(alpha = 0.92f)
        ctx.isHovered -> Color(0xFF12183B).copy(alpha = 0.90f)
        else -> Color(0xFF0C1028).copy(alpha = 0.88f)
    }

    drawRect(
        brush = Brush.linearGradient(
            colors = listOf(topColor, bottomColor),
            start = Offset.Zero,
            end = Offset(w, h),
        )
    )

    if (ctx.isHovered || ctx.isSelected || ctx.isPressed) {
        val glow = if (ctx.isDanger) GeminiThemeSpec.EclipseRose else GeminiThemeSpec.StarlightSapphire
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    glow.copy(alpha = if (ctx.isSelected || ctx.isPressed) 0.20f else 0.13f),
                    GeminiThemeSpec.ArcaneViolet.copy(alpha = 0.08f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.16f, h * 0.5f),
                radius = maxOf(w * 0.45f, 44f),
            )
        )
    }
}

private fun DrawScope.drawGeminiListCardForeground(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 20f || h < 12f) return

    drawLine(
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.Transparent,
                GeminiThemeSpec.MoonSilver.copy(alpha = if (ctx.isHovered || ctx.isSelected) 0.38f else 0.12f),
                GeminiThemeSpec.MoonlitGold.copy(alpha = if (ctx.isSelected) 0.45f else 0.10f),
                Color.Transparent,
            )
        ),
        start = Offset(w * 0.06f, 0.75f),
        end = Offset(w * 0.94f, 0.75f),
        strokeWidth = 0.85.dp.toPx(),
    )

    if (ctx.isHovered || ctx.isSelected || ctx.isPressed) {
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    GeminiThemeSpec.AstralCyan,
                    GeminiThemeSpec.MoonlitGold,
                    GeminiThemeSpec.ArcaneViolet,
                )
            ),
            topLeft = Offset.Zero,
            size = Size(2.5.dp.toPx(), h),
        )
        if (w >= 48.dp.toPx() && h >= 24.dp.toPx()) {
            val pulse = if (ctx.animationsEnabled) 0.78f + 0.22f * sin(ctx.timeSeconds * 3.4f) else 0.92f
            drawFourPointStar(
                center = Offset(w - 10.dp.toPx(), 10.dp.toPx()),
                outerRadius = 3.2.dp.toPx() * pulse,
                color = if (ctx.isSelected) GeminiThemeSpec.MoonlitGold else GeminiThemeSpec.AstralCyan,
                glowAlpha = 0.28f,
            )
        }
    }
}

class GeminiThemeExtension : Extension {
    override fun onLoad(context: ExtensionContext) {
        val owner = EventOwner(context)
        val tables = listOf("en", "zh").associateWith { language ->
            Properties().apply {
                checkNotNull(i18nStream(language)) { "Missing i18n resource for $language" }.use { load(it) }
            }
        }
        owner.own(Rwml.get().ui().messages().register(object : Messages.Source {
            override fun find(locale: Locale, key: String): String? =
                tables[locale.language]?.getProperty(key) ?: tables.getValue("en").getProperty(key)

            override fun keys(locale: Locale): Set<String> = tables.getValue("en").stringPropertyNames()
        }))
        owner.own(RwppThemeRegistry.register(GeminiThemeSpec.definition))
        log.info("Registered theme '${GeminiThemeSpec.THEME_ID}' from ${GeminiThemeSpec.EXTENSION_ID}")
    }

    private fun i18nStream(language: String) =
        GeminiThemeExtension::class.java
            .getResourceAsStream("/i18n/theme_gemini_$language.properties")
            ?.reader(Charsets.UTF_8)
}
