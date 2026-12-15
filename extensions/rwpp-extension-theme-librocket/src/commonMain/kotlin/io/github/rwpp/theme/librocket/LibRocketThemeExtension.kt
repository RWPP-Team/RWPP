/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.theme.librocket

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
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
import io.github.rwpp.api.ui.theme.RwppThemeSoundSource
import io.github.rwpp.api.ui.theme.RwppThemeSoundStyle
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
import java.util.Locale
import java.util.Properties

private val log = logger()

object LibRocketThemeSpec {
    const val EXTENSION_ID = "io.github.rwpp.theme.librocket"
    const val THEME_ID = "Vanilla libRocket"

    // Authentic palette sampled from Rusted Warfare's assets/gui/panel2.png, widgets.png, and common.rcss
    val SlatePanelTop = Color(0xFF3E4C56)
    val SlatePanelBottom = Color(0xFF283239)
    val RecessedTrack = Color(0xFF0E1519)
    val OuterArmorRim = Color(0xFF5A6B76)
    val TealHeaderTop = Color(0xFF639A86)
    val TealHeaderBottom = Color(0xFF3E6A5B)
    val RivetHighlight = Color(0xFFDDE8EE)
    val RivetShadow = Color(0xFF1A2429)

    val MilitaryGreenTop = Color(0xFF63AC68)
    val MilitaryGreenMid = Color(0xFF4B8750)
    val MilitaryGreenHoverTop = Color(0xFF77C77C)
    val MilitaryGreenHoverGlow = Color(0xFF83E089)
    val ButtonDarkTop = Color(0xFF313C34)
    val ButtonDarkBottom = Color(0xFF222B25)
    val ClassicRedHover = Color(0xFFFF7A7A)
    val DangerTop = Color(0xFFB74B4B)
    val DangerMid = Color(0xFF842D2D)

    val colorScheme = darkColorScheme(
        primary = MilitaryGreenTop,
        onPrimary = Color(0xFF0A140C),
        primaryContainer = Color(0xFF3B6B40),
        onPrimaryContainer = Color(0xFFF0F8F1),
        secondary = TealHeaderTop,
        onSecondary = Color(0xFF0B1613),
        secondaryContainer = Color(0xFF35594D),
        onSecondaryContainer = Color(0xFFEAF5F1),
        tertiary = Color(0xFFE85A5A),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFF7B2424),
        onTertiaryContainer = Color(0xFFFFE6E6),
        background = Color(0xFF232C33),
        onBackground = Color(0xFFF2F6F8),
        surface = Color(0xFF2C373F),
        onSurface = Color(0xFFF3F7F9),
        surfaceVariant = SlatePanelTop,
        onSurfaceVariant = Color(0xFFC8D5DD),
        surfaceContainerLowest = Color(0xFF1F272D),
        surfaceContainerLow = Color(0xFF28333A),
        surfaceContainer = Color(0xFF323F48),
        surfaceContainerHigh = SlatePanelTop,
        surfaceContainerHighest = Color(0xFF495A66),
        outline = Color(0xFF6D808C),
        outlineVariant = Color(0xFF475762),
        inversePrimary = Color(0xFF2C5730),
        error = Color(0xFFFF5D5D),
        onError = Color(0xFF1A0505),
        errorContainer = Color(0xFF7A1D1D),
        onErrorContainer = Color(0xFFFFE6E6),
    )

    val style = RwppThemeStyle(
        shapes = RwppThemeShapes(
            panel = RoundedCornerShape(6.dp),
            dialog = RoundedCornerShape(6.dp),
            menuButton = RoundedCornerShape(4.dp),
            button = RoundedCornerShape(4.dp),
            control = RoundedCornerShape(3.dp),
            compact = RoundedCornerShape(2.dp),
            badge = RoundedCornerShape(2.dp),
        ),
        panel = RwppPanelStyle(
            borderWidth = 1.5.dp,
            topAlpha = 0.90f,
            bottomAlpha = 0.96f,
            surfaceTopColor = SlatePanelTop,
            surfaceBottomColor = SlatePanelBottom,
            borderBrush = { accent ->
                Brush.verticalGradient(
                    colors = listOf(
                        TealHeaderTop.copy(alpha = 0.85f),
                        OuterArmorRim.copy(alpha = 0.92f),
                        accent.copy(alpha = 0.45f),
                        Color(0xFF182026),
                    )
                )
            },
            backgroundPainter = { ctx -> drawLibRocketPanelBackground(ctx) },
            foregroundPainter = { ctx -> drawLibRocketPanelFrame(ctx) },
            animated = false,
        ),
        button = RwppButtonStyle(
            borderWidth = 1.5.dp,
            hoverScale = 1.01f,
            pressScale = 0.97f,
            showLeftAccentBar = false,
            showTrailingIndicatorDot = false,
            hoverTextColor = Color(0xFFF6FFF8),
            pressTextColor = Color.White,
            menuButtonBackgroundPainter = { ctx -> drawLibRocketButtonBackground(ctx) },
            buttonBackgroundPainter = { ctx -> drawLibRocketButtonBackground(ctx) },
            iconButtonBackgroundPainter = { ctx -> drawLibRocketButtonBackground(ctx) },
            foregroundOverlayPainter = { ctx -> drawLibRocketButtonBevel(ctx) },
            animated = false,
        ),
        header = RwppHeaderStyle(
            showLeadingBar = true,
            letterSpacing = 1.sp,
            leadingEmblemWidth = 10.dp,
            leadingEmblemHeight = 14.dp,
            leadingEmblemPainter = { ctx -> drawLibRocketHeaderRivet(ctx) },
            dividerHeight = 2.dp,
            dividerPainter = { ctx -> drawLibRocketDivider(ctx) },
        ),
        typography = RwppTypographyStyle(
            useMonospaceControls = false,
            displayLetterSpacing = 2.sp,
        ),
        transition = RwppTransitionStyle(
            dialogEffect = RwppDialogTransitionKind.CLASSIC_POP,
            sceneEffect = RwppSceneTransitionKind.CLASSIC_FADE,
        ),
        ambient = RwppAmbientStyle(
            backdropPainter = { ctx -> drawLibRocketBackdrop(ctx) },
            animated = false,
            alphaOverWallpaper = 0.25f,
        ),
        sounds = RwppThemeSoundStyle(
            hover = RwppThemeSoundSource.NativeGameSound("click", volumeScale = 0.26f, pitch = 1.36f),
            hoverAlt = RwppThemeSoundSource.NativeGameSound("click", volumeScale = 0.22f, pitch = 1.24f),
            select = RwppThemeSoundSource.NativeGameSound("click", volumeScale = 0.95f, pitch = 1.00f),
            selectAlt = RwppThemeSoundSource.NativeGameSound("clickAdd", volumeScale = 0.95f, pitch = 1.00f),
            openPopup = RwppThemeSoundSource.NativeGameSound("clickAdd", volumeScale = 0.86f, pitch = 1.06f),
            closePopup = RwppThemeSoundSource.NativeGameSound("clickRemove", volumeScale = 0.86f, pitch = 1.00f),
            swipe = RwppThemeSoundSource.NativeGameSound("click", volumeScale = 0.58f, pitch = 1.18f),
            cancel = RwppThemeSoundSource.NativeGameSound("clickRemove", volumeScale = 0.95f, pitch = 0.92f),
        ),
        input = RwppInputStyle(
            borderWidth = 1.5.dp,
            showBracketedLabel = false,
            showFocusAccentBar = false,
            backgroundPainter = { ctx -> drawLibRocketInputBackground(ctx) },
            foregroundPainter = { ctx -> drawLibRocketInputBevel(ctx) },
            animated = false,
        ),
        toggle = RwppToggleStyle(
            borderWidth = 1.5.dp,
            indicatorSize = 18.dp,
            backgroundPainter = { ctx -> drawLibRocketToggleBackground(ctx) },
            foregroundPainter = { ctx -> drawLibRocketToggleBevel(ctx) },
            indicatorPainter = { ctx -> drawLibRocketCheckboxIndicator(ctx) },
            animated = false,
        ),
        slider = RwppSliderStyle(
            borderWidth = 1.5.dp,
            trackHeight = 24.dp,
            thumbWidth = 14.dp,
            trackPainter = { ctx -> drawLibRocketSliderTrack(ctx) },
            thumbPainter = { ctx -> drawLibRocketSliderThumb(ctx) },
            animated = false,
        ),
        navigation = RwppNavigationStyle(
            containerBorderWidth = 1.5.dp,
            tabBorderWidth = 1.5.dp,
            showSelectedUnderline = false,
            selectedTextColor = Color.White,
            hoverTextColor = Color(0xFFF6FFF8),
            containerBackgroundPainter = { ctx -> drawLibRocketNavContainerBackground(ctx) },
            containerForegroundPainter = { ctx -> drawLibRocketNavContainerBevel(ctx) },
            tabBackgroundPainter = { ctx -> drawLibRocketTabBackground(ctx) },
            tabForegroundPainter = { ctx -> drawLibRocketTabBevel(ctx) },
            animated = false,
        ),
        scrollbar = RwppScrollbarStyle(
            thumbThickness = 10.dp,
            borderWidth = 1.dp,
            showCenterCore = false,
            thumbShape = RoundedCornerShape(2.dp),
            trackPainter = { ctx -> drawLibRocketScrollbarTrack(ctx) },
            thumbPainter = { ctx -> drawLibRocketScrollbarThumb(ctx) },
            animated = false,
        ),
        listCard = RwppListCardStyle(
            borderWidth = 1.dp,
            hoverScale = 1.005f,
            pressScale = 0.992f,
            showLeftAccentBar = false,
            headerBackgroundPainter = { ctx -> drawLibRocketListHeader(ctx) },
            backgroundPainter = { ctx -> drawLibRocketListCardBackground(ctx) },
            foregroundPainter = { ctx -> drawLibRocketListCardForeground(ctx) },
            animated = false,
        ),
    )

    val definition = RwppThemeDefinition(
        id = THEME_ID,
        colorScheme = colorScheme,
        displayName = "Vanilla (libRocket)",
        displayNameKey = "rwpp.theme.librocket.name",
        description = "Classic Rusted Warfare libRocket armored slate panels and glossy military-green bevel buttons.",
        descriptionKey = "rwpp.theme.librocket.description",
        author = "RWPP contributors",
        extensionId = EXTENSION_ID,
        style = style,
        previewColors = listOf(
            MilitaryGreenTop,
            TealHeaderTop,
            SlatePanelTop,
            ClassicRedHover,
            RecessedTrack,
        ),
    )
}

private fun DrawScope.drawLibRocketPanelBackground(ctx: ThemePanelDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 8f || h < 8f) return

    // Subtle metallic diagonal sheen matching panel2.png's matte steel plate.
    drawRect(
        brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.045f * ctx.alpha),
                Color.Transparent,
                Color.Black.copy(alpha = 0.14f * ctx.alpha),
            ),
            start = Offset.Zero,
            end = Offset(w, h),
        )
    )
}

private fun DrawScope.drawLibRocketPanelFrame(ctx: ThemePanelDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 36f || h < 28f) return

    val inset = 3.dp.toPx()
    val strokeW = 1.5.dp.toPx()

    // Recessed inner armor channel from panel2.png.
    drawRoundRect(
        color = LibRocketThemeSpec.RecessedTrack.copy(alpha = 0.82f * ctx.alpha),
        topLeft = Offset(inset, inset),
        size = Size((w - inset * 2f).coerceAtLeast(1f), (h - inset * 2f).coerceAtLeast(1f)),
        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
        style = Stroke(width = strokeW),
    )

    // Top-left inner specular highlight and bottom-right dark steel lip.
    drawLine(
        color = LibRocketThemeSpec.OuterArmorRim.copy(alpha = 0.55f * ctx.alpha),
        start = Offset(inset + 2f, inset + strokeW),
        end = Offset(w - inset - 2f, inset + strokeW),
        strokeWidth = 1.dp.toPx(),
    )

    // Signature panel2.png top teal-green trapezoidal header tab + twin silver rivets.
    if (w >= 110.dp.toPx()) {
        val notchWidth = (w * 0.34f).coerceIn(56.dp.toPx(), 168.dp.toPx())
        val notchHeight = 6.dp.toPx()
        val leftX = (w - notchWidth) * 0.5f
        val rightX = leftX + notchWidth
        val slant = 7.dp.toPx()

        val notchPath = Path().apply {
            moveTo(leftX, 0f)
            lineTo(rightX, 0f)
            lineTo(rightX - slant, notchHeight)
            lineTo(leftX + slant, notchHeight)
            close()
        }
        drawPath(
            path = notchPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    LibRocketThemeSpec.TealHeaderTop.copy(alpha = 0.92f * ctx.alpha),
                    LibRocketThemeSpec.TealHeaderBottom.copy(alpha = 0.92f * ctx.alpha),
                ),
                startY = 0f,
                endY = notchHeight,
            ),
        )
        drawPath(
            path = notchPath,
            color = LibRocketThemeSpec.RecessedTrack.copy(alpha = 0.75f * ctx.alpha),
            style = Stroke(width = 1.dp.toPx()),
        )

        // Twin metallic rivets flanking the top trapezoidal tab.
        val rivetRadius = 2.dp.toPx()
        val rivetY = 3.dp.toPx()
        for (rivetX in listOf(leftX + 3.dp.toPx(), rightX - 3.dp.toPx())) {
            drawCircle(
                color = LibRocketThemeSpec.RivetShadow.copy(alpha = 0.85f * ctx.alpha),
                radius = rivetRadius + 0.8.dp.toPx(),
                center = Offset(rivetX, rivetY),
            )
            drawCircle(
                color = LibRocketThemeSpec.RivetHighlight.copy(alpha = 0.92f * ctx.alpha),
                radius = rivetRadius,
                center = Offset(rivetX, rivetY),
            )
        }

        // Bottom recessed armor notch bar from panel2.png.
        val bottomNotchWidth = notchWidth * 0.92f
        val bLeft = (w - bottomNotchWidth) * 0.5f
        val bRight = bLeft + bottomNotchWidth
        val bHeight = 4.dp.toPx()
        val bottomPath = Path().apply {
            moveTo(bLeft, h)
            lineTo(bLeft + slant * 0.7f, h - bHeight)
            lineTo(bRight - slant * 0.7f, h - bHeight)
            lineTo(bRight, h)
            close()
        }
        drawPath(
            path = bottomPath,
            color = LibRocketThemeSpec.RecessedTrack.copy(alpha = 0.88f * ctx.alpha),
        )
        drawLine(
            color = LibRocketThemeSpec.OuterArmorRim.copy(alpha = 0.45f * ctx.alpha),
            start = Offset(bLeft + slant * 0.7f, h - bHeight),
            end = Offset(bRight - slant * 0.7f, h - bHeight),
            strokeWidth = 1.dp.toPx(),
        )
    }
}

private fun DrawScope.drawLibRocketButtonBackground(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return

    // Cohesive brushed military-steel vertical gradient (no abrupt two-stripe split).
    val gradientColors = when {
        ctx.isDanger && ctx.isPressed -> listOf(Color(0xFF561D20), Color(0xFF421619), Color(0xFF4A1A1E))
        ctx.isDanger && ctx.isHovered -> listOf(Color(0xFFA94246), Color(0xFF7D2C30), Color(0xFF5D1F23))
        ctx.isDanger -> listOf(Color(0xFF8C3639), Color(0xFF682428), Color(0xFF4C1A1D))
        ctx.isPressed -> listOf(Color(0xFF243929), Color(0xFF1D2E21), Color(0xFF243628))
        ctx.isHovered -> listOf(Color(0xFF52835A), Color(0xFF3E6846), Color(0xFF2E4F35))
        else -> listOf(Color(0xFF406348), Color(0xFF314D38), Color(0xFF253B2B))
    }

    drawRect(
        brush = Brush.verticalGradient(
            colors = gradientColors,
            startY = 0f,
            endY = h,
        ),
        topLeft = Offset.Zero,
        size = Size(w, h),
    )

    // Subtle horizontal armor-plate contour shading (lighter center, firmer steel edges).
    drawRect(
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color.Black.copy(alpha = 0.14f),
                Color.White.copy(alpha = if (ctx.isHovered && !ctx.isPressed) 0.075f else 0.045f),
                Color.Black.copy(alpha = 0.14f),
            ),
            startX = 0f,
            endX = w,
        ),
        topLeft = Offset.Zero,
        size = Size(w, h),
    )

    // Soft tactical glow along the lower lip when hovered.
    if (ctx.isHovered && !ctx.isPressed) {
        val glowColor = if (ctx.isDanger) Color(0xFFFF8C8C) else LibRocketThemeSpec.MilitaryGreenHoverGlow
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(
                    glowColor.copy(alpha = 0.28f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.5f, h * 0.95f),
                radius = (w * 0.56f).coerceAtLeast(24f),
            )
        )
    }
}

private fun DrawScope.drawLibRocketButtonBevel(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 6f || h < 6f) return

    val topRim = when {
        ctx.isPressed -> Color.Black.copy(alpha = 0.52f)
        ctx.isHovered && ctx.isDanger -> Color(0xFFFF9B9B).copy(alpha = 0.45f)
        ctx.isHovered -> LibRocketThemeSpec.MilitaryGreenHoverGlow.copy(alpha = 0.48f)
        else -> Color.White.copy(alpha = 0.22f)
    }
    val bottomRim = if (ctx.isPressed) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.56f)
    val stroke = 1.25.dp.toPx()

    // Crisp military 3D bevel frame.
    drawLine(topRim, Offset(1f, 1f), Offset(w - 1f, 1f), strokeWidth = stroke)
    drawLine(topRim.copy(alpha = topRim.alpha * 0.6f), Offset(1f, 1f), Offset(1f, h - 1f), strokeWidth = stroke)
    drawLine(bottomRim, Offset(1f, h - 1f), Offset(w - 1f, h - 1f), strokeWidth = stroke)
    drawLine(bottomRim.copy(alpha = bottomRim.alpha * 0.72f), Offset(w - 1f, 1f), Offset(w - 1f, h - 1f), strokeWidth = stroke)

    // Restrained recessed steel rivets on wide buttons to tie directly into panel2.png.
    if (w >= 96.dp.toPx() && h >= 28.dp.toPx()) {
        val rivetR = 1.35.dp.toPx()
        val insetX = 6.dp.toPx()
        val cy = h * 0.5f
        for (rx in listOf(insetX, w - insetX)) {
            drawCircle(
                color = Color.Black.copy(alpha = 0.45f),
                radius = rivetR + 0.5.dp.toPx(),
                center = Offset(rx, cy + 0.4.dp.toPx()),
            )
            drawCircle(
                color = LibRocketThemeSpec.RivetHighlight.copy(alpha = if (ctx.isHovered) 0.55f else 0.34f),
                radius = rivetR,
                center = Offset(rx, cy),
            )
        }
    }
}

private fun DrawScope.drawLibRocketHeaderRivet(ctx: ThemeHeaderDrawContext) {
    val w = size.width
    val h = size.height
    drawRoundRect(
        color = LibRocketThemeSpec.RecessedTrack,
        size = Size(w, h),
        cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()),
    )
    val pad = 2.dp.toPx()
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(ctx.accentColor, ctx.secondaryColor),
        ),
        topLeft = Offset(pad, pad),
        size = Size((w - pad * 2f).coerceAtLeast(1f), (h - pad * 2f).coerceAtLeast(1f)),
    )
}

private fun DrawScope.drawLibRocketDivider(ctx: ThemeDividerDrawContext) {
    val midY = size.height * 0.5f
    drawLine(
        color = LibRocketThemeSpec.RecessedTrack.copy(alpha = 0.85f),
        start = Offset(0f, midY - 0.5.dp.toPx()),
        end = Offset(size.width, midY - 0.5.dp.toPx()),
        strokeWidth = 1.dp.toPx(),
    )
    drawLine(
        color = LibRocketThemeSpec.OuterArmorRim.copy(alpha = 0.55f),
        start = Offset(0f, midY + 0.5.dp.toPx()),
        end = Offset(size.width, midY + 0.5.dp.toPx()),
        strokeWidth = 1.dp.toPx(),
    )
}

private fun DrawScope.drawLibRocketBackdrop(ctx: ThemeAmbientDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val baseAlpha = if (ctx.hasCustomWallpaper) 0.26f else 0.42f

    // Subtle tactical darkened perimeter vignette matching classic Rusted Warfare menu overlays.
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.Transparent,
                Color(0xFF0E1519).copy(alpha = baseAlpha),
            ),
            center = Offset(w * 0.5f, h * 0.48f),
            radius = maxOf(w, h) * 0.72f,
        )
    )

    // Faint tactical drafting grid.
    val step = 48.dp.toPx()
    val gridColor = LibRocketThemeSpec.TealHeaderTop.copy(alpha = if (ctx.hasCustomWallpaper) 0.03f else 0.055f)
    var x = step
    while (x < w) {
        drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
        x += step
    }
    var y = step
    while (y < h) {
        drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
        y += step
    }
}

private fun DrawScope.drawLibRocketInputBackground(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val top = if (ctx.isFocused) Color(0xFF131E22) else LibRocketThemeSpec.RecessedTrack
    val bottom = if (ctx.isFocused) Color(0xFF1C2B2D) else Color(0xFF172127)
    drawRect(
        brush = Brush.verticalGradient(colors = listOf(top, bottom), startY = 0f, endY = h),
    )
    if (ctx.isFocused) {
        drawRect(color = ctx.accentColor.copy(alpha = 0.10f))
    }
}

private fun DrawScope.drawLibRocketInputBevel(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 6f || h < 6f) return
    val stroke = 1.2.dp.toPx()
    // Sunken inset shadow on top/left, steel highlight lip on bottom/right.
    drawLine(Color.Black.copy(alpha = 0.72f), Offset(1f, 1f), Offset(w - 1f, 1f), strokeWidth = stroke)
    drawLine(Color.Black.copy(alpha = 0.58f), Offset(1f, 1f), Offset(1f, h - 1f), strokeWidth = stroke)
    val bottomLip = if (ctx.isFocused) ctx.accentColor.copy(alpha = 0.65f) else LibRocketThemeSpec.OuterArmorRim.copy(alpha = 0.50f)
    drawLine(bottomLip, Offset(1f, h - 1f), Offset(w - 1f, h - 1f), strokeWidth = stroke)
    drawLine(bottomLip.copy(alpha = bottomLip.alpha * 0.7f), Offset(w - 1f, 1f), Offset(w - 1f, h - 1f), strokeWidth = stroke)
}

private fun DrawScope.drawLibRocketToggleBackground(ctx: ThemeToggleDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val top = when {
        ctx.isPressed -> Color(0xFF233227)
        ctx.checked && ctx.isHovered -> Color(0xFF344C3B)
        ctx.checked -> Color(0xFF2B3F33)
        ctx.isHovered -> Color(0xFF33414A)
        else -> Color(0xFF263138)
    }
    val bottom = when {
        ctx.isPressed -> Color(0xFF18221B)
        ctx.checked -> Color(0xFF1F2D24)
        else -> Color(0xFF1B242A)
    }
    drawRect(brush = Brush.verticalGradient(colors = listOf(top, bottom), startY = 0f, endY = h))
}

private fun DrawScope.drawLibRocketToggleBevel(ctx: ThemeToggleDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 6f || h < 6f) return
    val topRim = if (ctx.isPressed) Color.Black.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.18f)
    val bottomRim = if (ctx.isPressed) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.55f)
    val stroke = 1.dp.toPx()
    drawLine(topRim, Offset(1f, 1f), Offset(w - 1f, 1f), strokeWidth = stroke)
    drawLine(bottomRim, Offset(1f, h - 1f), Offset(w - 1f, h - 1f), strokeWidth = stroke)
}

private fun DrawScope.drawLibRocketCheckboxIndicator(ctx: ThemeToggleDrawContext) {
    val w = size.width
    val h = size.height
    val corner = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx())
    // Recessed armor checkbox socket.
    drawRoundRect(
        color = LibRocketThemeSpec.RecessedTrack,
        size = Size(w, h),
        cornerRadius = corner,
    )
    if (ctx.checked) {
        val inset = 2.dp.toPx()
        val innerW = (w - inset * 2f).coerceAtLeast(1f)
        val innerH = (h - inset * 2f).coerceAtLeast(1f)
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    if (ctx.isHovered) LibRocketThemeSpec.MilitaryGreenHoverTop else LibRocketThemeSpec.MilitaryGreenTop,
                    LibRocketThemeSpec.MilitaryGreenMid,
                ),
                startY = inset,
                endY = inset + innerH,
            ),
            topLeft = Offset(inset, inset),
            size = Size(innerW, innerH),
            cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()),
        )
        val checkPath = Path().apply {
            moveTo(w * 0.25f, h * 0.52f)
            lineTo(w * 0.44f, h * 0.72f)
            lineTo(w * 0.76f, h * 0.30f)
        }
        drawPath(
            path = checkPath,
            color = Color.White,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
    drawRoundRect(
        color = if (ctx.checked || ctx.isHovered) LibRocketThemeSpec.MilitaryGreenTop else LibRocketThemeSpec.OuterArmorRim,
        size = Size(w, h),
        cornerRadius = corner,
        style = Stroke(width = 1.2.dp.toPx()),
    )
}

private fun DrawScope.drawLibRocketSliderTrack(ctx: ThemeSliderDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(LibRocketThemeSpec.RecessedTrack, Color(0xFF172228)),
            startY = 0f,
            endY = h,
        )
    )
    val startX = if (ctx.isRange) (w * ctx.startFraction).coerceIn(0f, w) else 0f
    val endX = (w * ctx.fraction).coerceIn(startX, w)
    val fillW = (endX - startX).coerceAtLeast(0f)
    if (fillW > 0f) {
        val insetY = 1.dp.toPx()
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    LibRocketThemeSpec.MilitaryGreenHoverTop,
                    LibRocketThemeSpec.MilitaryGreenTop,
                    Color(0xFF336238),
                ),
                startY = insetY,
                endY = (h - insetY).coerceAtLeast(insetY + 1f),
            ),
            topLeft = Offset(startX, insetY),
            size = Size(fillW, (h - insetY * 2f).coerceAtLeast(0f)),
        )
    }
    val notches = 8
    val step = w / notches
    for (i in 1 until notches) {
        val x = i * step
        drawLine(
            color = Color.Black.copy(alpha = 0.35f),
            start = Offset(x, h * 0.28f),
            end = Offset(x, h * 0.72f),
            strokeWidth = 1.dp.toPx(),
        )
    }
    // Recessed channel bevel.
    drawLine(Color.Black.copy(alpha = 0.7f), Offset(0f, 1f), Offset(w, 1f), strokeWidth = 1.2.dp.toPx())
    drawLine(LibRocketThemeSpec.OuterArmorRim.copy(alpha = 0.45f), Offset(0f, h - 1f), Offset(w, h - 1f), strokeWidth = 1.dp.toPx())
}

private fun DrawScope.drawLibRocketSliderThumb(ctx: ThemeSliderDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val top = if (ctx.isDragging || ctx.isHovered) Color(0xFF8CA4B2) else Color(0xFF6B808D)
    val bottom = if (ctx.isDragging || ctx.isHovered) Color(0xFF455761) else Color(0xFF33414A)
    val corner = CornerRadius(2.dp.toPx(), 2.dp.toPx())
    drawRoundRect(
        brush = Brush.verticalGradient(colors = listOf(top, bottom), startY = 0f, endY = h),
        size = Size(w, h),
        cornerRadius = corner,
    )
    drawRoundRect(
        color = if (ctx.isDragging || ctx.isHovered) LibRocketThemeSpec.MilitaryGreenHoverGlow else LibRocketThemeSpec.RecessedTrack,
        size = Size(w, h),
        cornerRadius = corner,
        style = Stroke(width = 1.2.dp.toPx()),
    )
    val midX = w * 0.5f
    drawLine(
        color = LibRocketThemeSpec.RivetHighlight.copy(alpha = 0.75f),
        start = Offset(midX, h * 0.26f),
        end = Offset(midX, h * 0.74f),
        strokeWidth = 1.5.dp.toPx(),
        cap = StrokeCap.Round,
    )
}

private fun DrawScope.drawLibRocketNavContainerBackground(ctx: ThemePanelDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF141C21), Color(0xFF1E2930)),
            startY = 0f,
            endY = h,
        )
    )
}

private fun DrawScope.drawLibRocketNavContainerBevel(ctx: ThemePanelDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 6f || h < 6f) return
    drawLine(Color.Black.copy(alpha = 0.72f), Offset(1f, 1f), Offset(w - 1f, 1f), strokeWidth = 1.2.dp.toPx())
    drawLine(LibRocketThemeSpec.OuterArmorRim.copy(alpha = 0.45f), Offset(1f, h - 1f), Offset(w - 1f, h - 1f), strokeWidth = 1.dp.toPx())
}

private fun DrawScope.drawLibRocketTabBackground(ctx: ThemeControlDrawContext) {
    if (ctx.isSelected) {
        drawLibRocketButtonBackground(ctx)
        return
    }
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val top = when {
        ctx.isPressed -> Color(0xFF28343B)
        ctx.isHovered -> Color(0xFF394954)
        else -> Color(0xFF27333B)
    }
    val bottom = when {
        ctx.isPressed -> Color(0xFF1C2429)
        ctx.isHovered -> Color(0xFF263239)
        else -> Color(0xFF1C252B)
    }
    drawRect(brush = Brush.verticalGradient(colors = listOf(top, bottom), startY = 0f, endY = h))
}

private fun DrawScope.drawLibRocketTabBevel(ctx: ThemeControlDrawContext) {
    if (ctx.isSelected || ctx.isHovered || ctx.isPressed) {
        drawLibRocketButtonBevel(ctx)
    }
}

private fun DrawScope.drawLibRocketScrollbarTrack(ctx: ThemeScrollbarDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    drawRect(color = LibRocketThemeSpec.RecessedTrack.copy(alpha = 0.78f))
    drawRect(
        color = LibRocketThemeSpec.OuterArmorRim.copy(alpha = 0.42f),
        style = Stroke(width = 1.dp.toPx()),
    )
}

private fun DrawScope.drawLibRocketScrollbarThumb(ctx: ThemeScrollbarDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val colors = when {
        ctx.isSelected -> listOf(LibRocketThemeSpec.MilitaryGreenHoverTop, LibRocketThemeSpec.MilitaryGreenMid)
        ctx.isHighlighted -> listOf(LibRocketThemeSpec.MilitaryGreenTop, Color(0xFF345E38))
        else -> listOf(Color(0xFF6B808D), Color(0xFF3A4954))
    }
    drawRect(
        brush = if (ctx.isVertical) {
            Brush.horizontalGradient(colors = colors, startX = 0f, endX = w)
        } else {
            Brush.verticalGradient(colors = colors, startY = 0f, endY = h)
        }
    )
    // Classic 3D metallic bevel & central grip notches.
    val stroke = 1.dp.toPx()
    drawLine(Color.White.copy(alpha = 0.30f), Offset(0f, 0.5f), Offset(w, 0.5f), strokeWidth = stroke)
    drawLine(Color.Black.copy(alpha = 0.55f), Offset(0f, h - 0.5f), Offset(w, h - 0.5f), strokeWidth = stroke)
    val gripColor = LibRocketThemeSpec.RivetHighlight.copy(alpha = if (ctx.isHighlighted) 0.75f else 0.45f)
    if (ctx.isVertical && h > 22.dp.toPx()) {
        val cy = h * 0.5f
        for (dy in listOf(-3.dp.toPx(), 0f, 3.dp.toPx())) {
            drawLine(gripColor, Offset(w * 0.25f, cy + dy), Offset(w * 0.75f, cy + dy), strokeWidth = 1.dp.toPx())
        }
    } else if (!ctx.isVertical && w > 22.dp.toPx()) {
        val cx = w * 0.5f
        for (dx in listOf(-3.dp.toPx(), 0f, 3.dp.toPx())) {
            drawLine(gripColor, Offset(cx + dx, h * 0.25f), Offset(cx + dx, h * 0.75f), strokeWidth = 1.dp.toPx())
        }
    }
}

private fun DrawScope.drawLibRocketListHeader(ctx: ThemePanelDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(
                Color(0xFF354B46).copy(alpha = 0.96f * ctx.alpha),
                Color(0xFF263733).copy(alpha = 0.98f * ctx.alpha),
            ),
            startY = 0f,
            endY = h,
        )
    )
    val stroke = 1.dp.toPx()
    drawLine(
        color = LibRocketThemeSpec.TealHeaderTop.copy(alpha = 0.45f * ctx.alpha),
        start = Offset(0f, 0.5f),
        end = Offset(w, 0.5f),
        strokeWidth = stroke,
    )
    drawLine(
        color = LibRocketThemeSpec.RecessedTrack.copy(alpha = 0.92f * ctx.alpha),
        start = Offset(0f, h - 0.5f),
        end = Offset(w, h - 0.5f),
        strokeWidth = stroke,
    )
}

private fun DrawScope.drawLibRocketListCardBackground(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return

    val top: Color
    val bottom: Color
    when {
        ctx.isDanger -> {
            top = if (ctx.isHovered || ctx.isPressed) Color(0xFF42262A) else Color(0xFF342024)
            bottom = if (ctx.isPressed) Color(0xFF241417) else Color(0xFF26171A)
        }
        ctx.isPressed -> {
            top = Color(0xFF213128)
            bottom = Color(0xFF1A2720)
        }
        ctx.isSelected -> {
            top = if (ctx.isHovered) Color(0xFF2F473A) else Color(0xFF273B30)
            bottom = if (ctx.isHovered) Color(0xFF24372D) else Color(0xFF1E2E25)
        }
        ctx.isHovered -> {
            top = Color(0xFF2F3E48)
            bottom = Color(0xFF243038)
        }
        else -> {
            top = Color(0xFF242E36)
            bottom = Color(0xFF1B2329)
        }
    }

    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(top, bottom),
            startY = 0f,
            endY = h,
        )
    )

    // Subtle left edge wash on hover or selection instead of a bright top-half green bar.
    if (ctx.isHovered || ctx.isSelected || ctx.isPressed) {
        val washColor = if (ctx.isDanger) LibRocketThemeSpec.DangerTop else LibRocketThemeSpec.MilitaryGreenTop
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(
                    washColor.copy(alpha = if (ctx.isSelected || ctx.isPressed) 0.16f else 0.10f),
                    Color.Transparent,
                ),
                startX = 0f,
                endX = (w * 0.35f).coerceAtLeast(36f),
            )
        )
    }
}

private fun DrawScope.drawLibRocketListCardForeground(ctx: ThemeControlDrawContext) {
    val w = size.width
    val h = size.height
    if (w < 6f || h < 6f) return

    val stroke = 1.dp.toPx()
    val topHighlightAlpha = when {
        ctx.isPressed -> 0.04f
        ctx.isHovered || ctx.isSelected -> 0.16f
        else -> 0.08f
    }
    drawLine(
        color = Color.White.copy(alpha = topHighlightAlpha),
        start = Offset(1f, 0.75f),
        end = Offset(w - 1f, 0.75f),
        strokeWidth = stroke,
    )
    drawLine(
        color = Color.Black.copy(alpha = if (ctx.isPressed) 0.25f else 0.44f),
        start = Offset(1f, h - 0.75f),
        end = Offset(w - 1f, h - 0.75f),
        strokeWidth = stroke,
    )

    // Restrained tactical status rail on the left edge when active/hovered.
    if (ctx.isHovered || ctx.isSelected || ctx.isPressed) {
        val railColor = when {
            ctx.isDanger -> LibRocketThemeSpec.DangerTop
            ctx.isSelected || ctx.isPressed -> LibRocketThemeSpec.MilitaryGreenTop
            else -> LibRocketThemeSpec.TealHeaderTop
        }
        drawRect(
            color = railColor,
            topLeft = Offset.Zero,
            size = Size(3.dp.toPx(), h),
        )
    }
}

class LibRocketThemeExtension : Extension {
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
        owner.own(RwppThemeRegistry.register(LibRocketThemeSpec.definition))
        log.info("Registered theme '${LibRocketThemeSpec.THEME_ID}' from ${LibRocketThemeSpec.EXTENSION_ID}")
    }

    private fun i18nStream(language: String) =
        LibRocketThemeExtension::class.java
            .getResourceAsStream("/i18n/theme_librocket_$language.properties")
            ?.reader(Charsets.UTF_8)
}
