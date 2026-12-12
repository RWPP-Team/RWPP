/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.aero

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import io.github.rwpp.api.game.audio.GameSound
import io.github.rwpp.api.ui.core.AeroUiSettings
import io.github.rwpp.api.ui.core.UiSounds
import io.github.rwpp.api.ui.core.LocalPanelAlphaOverride
import io.github.rwpp.api.ui.core.hudPanelAlpha
import io.github.rwpp.api.ui.theme.LocalRwppThemeClock
import io.github.rwpp.api.ui.theme.LocalRwppThemeStyle
import io.github.rwpp.api.ui.theme.ThemeControlDrawContext
import io.github.rwpp.api.ui.theme.ThemeDividerDrawContext
import io.github.rwpp.api.ui.theme.ThemeHeaderDrawContext
import io.github.rwpp.api.ui.theme.ThemePanelDrawContext
import io.github.rwpp.api.ui.theme.ThemeSliderDrawContext
import io.github.rwpp.api.ui.theme.ThemeToggleDrawContext
import kotlin.random.Random

object AeroSciFiTheme {
    class ChamferAeroShape(private val cutSize: Float = 16f) : Shape {
        override fun createOutline(
            size: Size,
            layoutDirection: LayoutDirection,
            density: Density
        ): Outline {
            val path = Path().apply {
                moveTo(cutSize, 0f)
                lineTo(size.width, 0f)
                lineTo(size.width, size.height - cutSize)
                lineTo(size.width - cutSize, size.height)
                lineTo(0f, size.height)
                lineTo(0f, cutSize)
                close()
            }
            return Outline.Generic(path)
        }
    }
}

expect fun Modifier.skiaGlitchEffect(
    progress: Float,
    time: Float
): Modifier

private val LocalAeroScaleApplied = staticCompositionLocalOf { false }
val AERO_UI_SCALE_RANGE = 0.6f..2f

/** Snapshot-backed setting so the root container reacts immediately to the Settings slider. */
object AeroUiScalePreference {
    var multiplier by mutableFloatStateOf(1f)
}

@Composable
fun AeroScaledContainer(
    modifier: Modifier = Modifier,
    targetWidth: Dp = 1280.dp,
    targetHeight: Dp = 720.dp,
    userScale: Float = 1f,
    content: @Composable () -> Unit
) {
    if (LocalAeroScaleApplied.current) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
            content = { content() }
        )
        return
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        val currentDensity = LocalDensity.current
        val scaleX = maxWidth / targetWidth
        val scaleY = maxHeight / targetHeight
        val fitScale = minOf(scaleX, scaleY)
        // Small windows retain normal text size and reflow/scroll. Roomy windows scale the
        // logical density down so the full screen shows more UI instead of enlarging every dp.
        val fitScaleDown = if (fitScale <= 1f) 1f else (1f / fitScale).coerceAtLeast(0.78f)
        val scale = (fitScaleDown * userScale.coerceIn(AERO_UI_SCALE_RANGE))
            .coerceIn(0.45f, AERO_UI_SCALE_RANGE.endInclusive)
        val contentWidth = maxWidth / scale
        val contentHeight = maxHeight / scale

        val scaledDensity = Density(
            density = currentDensity.density * scale,
            fontScale = currentDensity.fontScale
        )

        CompositionLocalProvider(
            LocalDensity provides scaledDensity,
            LocalAeroScaleApplied provides true
        ) {
            Box(
                modifier = Modifier.size(contentWidth, contentHeight),
                contentAlignment = Alignment.Center
            ) {
                content()
            }
        }
    }
}

@Composable
fun AeroPanel(
    modifier: Modifier = Modifier,
    borderColor: Color = MaterialTheme.colorScheme.primary,
    content: @Composable BoxScope.() -> Unit
) {
    val style = LocalRwppThemeStyle.current
    val clock = LocalRwppThemeClock.current
    val panelStyle = style.panel
    val shape = style.shapes.panel
    val colors = MaterialTheme.colorScheme
    val panelAlpha = LocalPanelAlphaOverride.current?.coerceIn(0.05f, 1f)
    val topAlpha = panelAlpha ?: hudPanelAlpha(panelStyle.topAlpha)
    val bottomAlpha = panelAlpha ?: hudPanelAlpha(panelStyle.bottomAlpha)
    val topColor = (panelStyle.surfaceTopColor ?: colors.surfaceContainerHigh).copy(alpha = topAlpha)
    val bottomColor = (panelStyle.surfaceBottomColor ?: colors.surfaceContainerLowest).copy(alpha = bottomAlpha)
    val borderBrush = panelStyle.borderBrush?.invoke(borderColor)
    val animationsEnabled = AeroUiSettings.animationsEnabled

    CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
        Box(
            modifier = modifier
                .clip(shape)
                .background(Brush.verticalGradient(colors = listOf(topColor, bottomColor)))
                .then(
                    if (panelStyle.backgroundPainter != null) {
                        Modifier.drawBehind {
                            panelStyle.backgroundPainter?.invoke(
                                this,
                                ThemePanelDrawContext(
                                    borderColor = borderColor,
                                    accentColor = colors.primary,
                                    secondaryColor = colors.secondary,
                                    tertiaryColor = colors.tertiary,
                                    surfaceColor = colors.surface,
                                    alpha = bottomAlpha,
                                    timeSeconds = if (panelStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
                                    animationsEnabled = animationsEnabled,
                                )
                            )
                        }
                    } else {
                        Modifier
                    }
                )
                .then(
                    if (borderBrush != null) {
                        Modifier.border(panelStyle.borderWidth, borderBrush, shape)
                    } else {
                        Modifier.border(panelStyle.borderWidth, borderColor, shape)
                    }
                )
                .then(
                    if (panelStyle.foregroundPainter != null) {
                        Modifier.drawWithContent {
                            drawContent()
                            panelStyle.foregroundPainter?.invoke(
                                this,
                                ThemePanelDrawContext(
                                    borderColor = borderColor,
                                    accentColor = colors.primary,
                                    secondaryColor = colors.secondary,
                                    tertiaryColor = colors.tertiary,
                                    surfaceColor = colors.surface,
                                    alpha = bottomAlpha,
                                    timeSeconds = if (panelStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
                                    animationsEnabled = animationsEnabled,
                                )
                            )
                        }
                    } else {
                        Modifier
                    }
                )
                .padding(1.dp),
            content = content
        )
    }
}

@Composable
fun AeroHeader(
    title: String,
    modifier: Modifier = Modifier,
    tag: String? = null,
    color: Color = MaterialTheme.colorScheme.primary
) {
    val style = LocalRwppThemeStyle.current
    val clock = LocalRwppThemeClock.current
    val headerStyle = style.header
    val colors = MaterialTheme.colorScheme
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.headlineLarge.fontFamily
    val animationsEnabled = AeroUiSettings.animationsEnabled

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val titleStyle = TextStyle(
            fontSize = 13.sp, fontWeight = FontWeight.Bold,
            fontFamily = controlFont, letterSpacing = headerStyle.letterSpacing
        )
        val tagStyle = TextStyle(fontSize = 10.sp, fontFamily = controlFont)
        val titleWidth = measurer.measure(title, style = titleStyle, maxLines = 1, softWrap = false).size.width
        val tagWidth =
            tag?.let { measurer.measure(it, style = tagStyle, maxLines = 1, softWrap = false).size.width } ?: 0
        val showTag = tag != null && (!constraints.hasBoundedWidth ||
                titleWidth + tagWidth + with(density) { 24.dp.roundToPx() } <= constraints.maxWidth)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (headerStyle.leadingEmblemPainter != null) {
                Canvas(
                    modifier = Modifier.size(headerStyle.leadingEmblemWidth, headerStyle.leadingEmblemHeight)
                ) {
                    headerStyle.leadingEmblemPainter?.invoke(
                        this,
                        ThemeHeaderDrawContext(
                            accentColor = color,
                            secondaryColor = colors.secondary,
                            tertiaryColor = colors.tertiary,
                            onSurfaceColor = colors.onSurface,
                            timeSeconds = if (style.panel.animated && animationsEnabled) clock.timeSeconds else 0f,
                            animationsEnabled = animationsEnabled,
                        )
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
            } else if (headerStyle.showLeadingBar) {
                Box(
                    modifier = Modifier
                        .size(headerStyle.leadingEmblemWidth, headerStyle.leadingEmblemHeight)
                        .background(color, RoundedCornerShape(1.dp))
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = title,
                style = titleStyle,
                color = color,
                maxLines = 1,
                softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (showTag) {
                Spacer(Modifier.width(12.dp))
                Text(
                    text = tag!!, style = tagStyle, maxLines = 1, softWrap = false,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }
        }
    }
}

@Composable
fun AeroHeaderWithCloseButton(
    title: String,
    tag: String? = null,
    color: Color = MaterialTheme.colorScheme.primary,
    onDismissRequest: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        AeroHeader(
            title = title,
            tag = tag,
            color = color,
            modifier = Modifier.weight(1f)
        )

        Spacer(modifier = Modifier.width(12.dp))

        AeroIconButton(
            painter = rememberVectorPainter(Icons.Default.Close),
            size = 32.dp,
            iconSize = 16.dp,
            isDanger = true,
            clickSound = UiSounds.closePopup,
            onClick = onDismissRequest
        )
    }
}

@Composable
fun AeroMenuButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subTitle: String? = null,
    iconPainter: Painter? = null,
    iconVector: ImageVector? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary
) {
    val style = LocalRwppThemeStyle.current
    val clock = LocalRwppThemeClock.current
    val buttonStyle = style.button
    val colors = MaterialTheme.colorScheme
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodyMedium.fontFamily
    val animationsEnabled = AeroUiSettings.animationsEnabled

    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isPressed by interactionSource.collectIsPressedAsState()

    LaunchedEffect(isHovered) {
        if (isHovered) UiSounds.playSound(UiSounds.hover)
    }

    val scale by animateFloatAsState(
        targetValue = when {
            isPressed -> buttonStyle.pressScale
            isHovered -> buttonStyle.hoverScale
            else -> 1.0f
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 800f),
        label = "menuBtnScale"
    )

    val animBgColor by animateColorAsState(
        targetValue = when {
            isPressed -> accentColor.copy(alpha = 0.35f)
            isHovered -> accentColor.copy(alpha = 0.2f)
            else -> colors.surfaceContainer.copy(alpha = 0.4f)
        },
        animationSpec = tween(150),
        label = "menuBtnBg"
    )

    val animBorderColor by animateColorAsState(
        targetValue = when {
            isPressed -> Color.White
            isHovered -> accentColor
            else -> colors.outlineVariant.copy(alpha = 0.4f)
        },
        animationSpec = tween(150),
        label = "menuBtnBorder"
    )

    val shape = style.shapes.menuButton
    val bgPainter = buttonStyle.menuButtonBackgroundPainter ?: buttonStyle.buttonBackgroundPainter

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .fillMaxWidth()
            .clip(shape)
            .then(
                if (bgPainter != null) {
                    Modifier.drawBehind {
                        bgPainter.invoke(
                            this,
                            ThemeControlDrawContext(
                                accentColor = accentColor,
                                secondaryColor = colors.secondary,
                                tertiaryColor = colors.tertiary,
                                borderColor = animBorderColor,
                                surfaceColor = colors.surfaceContainer,
                                isHovered = isHovered,
                                isPressed = isPressed,
                                timeSeconds = if (buttonStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
                                animationsEnabled = animationsEnabled,
                            )
                        )
                    }
                } else {
                    Modifier.background(animBgColor)
                }
            )
            .border(buttonStyle.borderWidth, animBorderColor, shape)
            .then(
                if (buttonStyle.foregroundOverlayPainter != null) {
                    Modifier.drawWithContent {
                        drawContent()
                        buttonStyle.foregroundOverlayPainter?.invoke(
                            this,
                            ThemeControlDrawContext(
                                accentColor = accentColor,
                                secondaryColor = colors.secondary,
                                tertiaryColor = colors.tertiary,
                                borderColor = animBorderColor,
                                surfaceColor = colors.surfaceContainer,
                                isHovered = isHovered,
                                isPressed = isPressed,
                                timeSeconds = if (buttonStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
                                animationsEnabled = animationsEnabled,
                            )
                        )
                    }
                } else {
                    Modifier
                }
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    UiSounds.playSound(UiSounds.openPopup)
                    onClick()
                }
            )
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        val titleColor = when {
            isPressed -> buttonStyle.pressTextColor ?: Color.White
            isHovered -> buttonStyle.hoverTextColor ?: colors.onSurface
            else -> colors.onSurfaceVariant
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.weight(1f)
            ) {
                if (iconPainter != null) {
                    Icon(
                        painter = iconPainter,
                        contentDescription = null,
                        tint = if (isPressed) (buttonStyle.pressTextColor ?: Color.White) else if (isHovered) (buttonStyle.hoverTextColor ?: accentColor) else colors.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                } else if (iconVector != null) {
                    Icon(
                        imageVector = iconVector,
                        contentDescription = null,
                        tint = if (isPressed) (buttonStyle.pressTextColor ?: Color.White) else if (isHovered) (buttonStyle.hoverTextColor ?: accentColor) else colors.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Column {
                    Text(
                        text = title,
                        color = titleColor,
                        fontSize = 14.sp,
                        fontWeight = if (isHovered || isPressed) FontWeight.Bold else FontWeight.Medium,
                        letterSpacing = 1.sp
                    )

                    if (subTitle != null) {
                        Text(
                            text = subTitle,
                            color = colors.onSurfaceVariant.copy(alpha = 0.7f),
                            fontSize = 10.sp,
                            fontFamily = controlFont
                        )
                    }
                }
            }

            if (buttonStyle.showTrailingIndicatorDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(if (isPressed) Color.White else if (isHovered) accentColor else Color.Transparent)
                )
            }
        }
    }
}


@Composable
fun AeroButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDanger: Boolean = false,
    accentColor: Color = if (isDanger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    clickSound: GameSound? = UiSounds.select,
    subText: String? = null,
    enabled: Boolean = true,
) {
    val style = LocalRwppThemeStyle.current
    val clock = LocalRwppThemeClock.current
    val buttonStyle = style.button
    val colors = MaterialTheme.colorScheme
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodyMedium.fontFamily
    val animationsEnabled = AeroUiSettings.animationsEnabled

    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isPressed by interactionSource.collectIsPressedAsState()

    LaunchedEffect(isHovered) {
        if (enabled && isHovered) UiSounds.playSound(UiSounds.hover)
    }

    val scale by animateFloatAsState(
        targetValue = when {
            isPressed -> buttonStyle.pressScale
            isHovered -> buttonStyle.hoverScale
            else -> 1.0f
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 800f),
        label = "btnScale"
    )

    val animBgColor by animateColorAsState(
        targetValue = when {
            isPressed -> accentColor.copy(alpha = 0.35f)
            isHovered -> accentColor.copy(alpha = 0.18f)
            else -> colors.surfaceVariant.copy(alpha = 0.15f)
        },
        animationSpec = tween(120),
        label = "btnBg"
    )

    val animBorderColor by animateColorAsState(
        targetValue = when {
            isPressed -> Color.White
            isHovered -> accentColor
            else -> colors.outlineVariant
        },
        animationSpec = tween(120),
        label = "btnBorder"
    )

    val shape = style.shapes.button
    val bgPainter = buttonStyle.buttonBackgroundPainter

    Box(
        modifier = modifier
            .graphicsLayer {
                alpha = if (enabled) 1f else 0.4f
                scaleX = scale
                scaleY = scale
            }
            .fillMaxWidth()
            .height(48.dp)
            .clip(shape)
            .then(
                if (bgPainter != null) {
                    Modifier.drawBehind {
                        bgPainter.invoke(
                            this,
                            ThemeControlDrawContext(
                                accentColor = accentColor,
                                secondaryColor = colors.secondary,
                                tertiaryColor = colors.tertiary,
                                borderColor = animBorderColor,
                                surfaceColor = colors.surfaceContainer,
                                isHovered = isHovered,
                                isPressed = isPressed,
                                isDanger = isDanger,
                                enabled = enabled,
                                timeSeconds = if (buttonStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
                                animationsEnabled = animationsEnabled,
                            )
                        )
                    }
                } else {
                    Modifier.background(animBgColor)
                }
            )
            .border(buttonStyle.borderWidth, animBorderColor, shape)
            .then(
                if (buttonStyle.foregroundOverlayPainter != null) {
                    Modifier.drawWithContent {
                        drawContent()
                        buttonStyle.foregroundOverlayPainter?.invoke(
                            this,
                            ThemeControlDrawContext(
                                accentColor = accentColor,
                                secondaryColor = colors.secondary,
                                tertiaryColor = colors.tertiary,
                                borderColor = animBorderColor,
                                surfaceColor = colors.surfaceContainer,
                                isHovered = isHovered,
                                isPressed = isPressed,
                                isDanger = isDanger,
                                enabled = enabled,
                                timeSeconds = if (buttonStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
                                animationsEnabled = animationsEnabled,
                            )
                        )
                    }
                } else {
                    Modifier
                }
            )
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    UiSounds.playSound(clickSound)
                    onClick()
                }
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (buttonStyle.showLeftAccentBar && (isHovered || isPressed)) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight(if (isPressed) 0.8f else 0.6f)
                    .align(Alignment.CenterStart)
                    .background(if (isPressed) Color.White else accentColor, RoundedCornerShape(2.dp))
            )
        }

        val textColor = when {
            isPressed -> buttonStyle.pressTextColor ?: Color.White
            isHovered -> buttonStyle.hoverTextColor ?: colors.onSurface
            else -> colors.onSurfaceVariant
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = if (buttonStyle.showLeftAccentBar && (isHovered || isPressed)) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = text,
                color = textColor,
                fontSize = 14.sp,
                fontWeight = if (isHovered || isPressed) FontWeight.Bold else FontWeight.Medium,
                letterSpacing = 1.sp
            )

            if (subText != null) {
                Text(
                    text = subText,
                    color = colors.onSurfaceVariant,
                    fontSize = 11.sp,
                    fontFamily = controlFont
                )
            }
        }
    }
}

@Composable
fun AeroToggleTile(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isPressed by interactionSource.collectIsPressedAsState()

    LaunchedEffect(isHovered) {
        if (isHovered) UiSounds.playSound(UiSounds.hover)
    }

    val colors = MaterialTheme.colorScheme
    val activeColor = colors.primary
    val style = LocalRwppThemeStyle.current
    val toggleStyle = style.toggle
    val clock = LocalRwppThemeClock.current
    val animationsEnabled = AeroUiSettings.animationsEnabled
    val shape = style.shapes.control
    val compactShape = style.shapes.compact
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodyMedium.fontFamily

    val scale by animateFloatAsState(
        targetValue = when {
            isPressed -> style.button.pressScale
            isHovered -> style.button.hoverScale
            else -> 1.0f
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 800f),
        label = "toggleScale"
    )

    val animBgColor by animateColorAsState(
        targetValue = when {
            isPressed -> activeColor.copy(alpha = 0.35f)
            checked -> activeColor.copy(alpha = if (isHovered) 0.25f else 0.15f)
            isHovered -> activeColor.copy(alpha = 0.1f)
            else -> colors.surfaceContainer
        },
        animationSpec = tween(150),
        label = "toggleBg"
    )

    val animBorderColor by animateColorAsState(
        targetValue = when {
            isPressed -> Color.White
            checked -> activeColor.copy(alpha = if (isHovered) 0.9f else 0.6f)
            isHovered -> activeColor.copy(alpha = 0.5f)
            else -> colors.outlineVariant
        },
        animationSpec = tween(150),
        label = "toggleBorder"
    )

    val bgPainter = toggleStyle.backgroundPainter
    val fgPainter = toggleStyle.foregroundPainter
    val indicatorPainter = toggleStyle.indicatorPainter
    val toggleContext = ThemeToggleDrawContext(
        accentColor = activeColor,
        secondaryColor = colors.secondary,
        tertiaryColor = colors.tertiary,
        borderColor = animBorderColor,
        surfaceColor = colors.surfaceContainer,
        checked = checked,
        isHovered = isHovered,
        isPressed = isPressed,
        enabled = enabled,
        timeSeconds = if (toggleStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
        animationsEnabled = animationsEnabled,
    )

    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.5f
            }
            .clip(shape)
            .then(
                if (bgPainter != null) {
                    Modifier.drawBehind { bgPainter.invoke(this, toggleContext) }
                } else {
                    Modifier.background(animBgColor)
                }
            )
            .then(
                if (fgPainter != null) {
                    Modifier.drawWithContent {
                        drawContent()
                        fgPainter.invoke(this, toggleContext)
                    }
                } else {
                    Modifier
                }
            )
            .border(toggleStyle.borderWidth, animBorderColor, shape)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    UiSounds.playSound(if (checked) UiSounds.cancel else UiSounds.select)
                    onCheckedChange(!checked)
                }
            )
            .padding(horizontal = if (label.isNotEmpty()) 12.dp else 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (label.isNotEmpty()) Arrangement.SpaceBetween else Arrangement.Center
    ) {
        if (label.isNotEmpty()) {
            Text(
                text = label,
                fontSize = 12.sp,
                color = when {
                    isPressed -> style.button.pressTextColor ?: Color.White
                    isHovered -> style.button.hoverTextColor ?: colors.onSurface
                    checked -> colors.onSurface
                    else -> colors.onSurfaceVariant
                },
                fontFamily = controlFont
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        if (indicatorPainter != null) {
            Canvas(modifier = Modifier.size(toggleStyle.indicatorSize)) {
                indicatorPainter.invoke(this, toggleContext)
            }
        } else {
            Box(
                modifier = Modifier
                    .size(toggleStyle.indicatorSize)
                    .clip(compactShape)
                    .background(if (checked) activeColor else colors.surfaceContainerLow)
                    .border(
                        1.dp,
                        if (checked) activeColor else colors.outline,
                        compactShape
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Canvas(modifier = Modifier.fillMaxSize().padding(2.dp)) {
                        val w = size.width
                        val h = size.height
                        val checkPath = Path().apply {
                            moveTo(w * 0.14f, h * 0.52f)
                            lineTo(w * 0.42f, h * 0.80f)
                            lineTo(w * 0.88f, h * 0.22f)
                        }
                        drawPath(
                            path = checkPath,
                            color = colors.onPrimary,
                            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AeroSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    var widthPx by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val updateValue by rememberUpdatedState(onValueChange)
    val finishGesture by rememberUpdatedState(onValueChangeFinished)
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val normalizedValue = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    val animValue by animateFloatAsState(
        targetValue = normalizedValue,
        animationSpec = tween(60),
        label = "sliderAnim"
    )

    val colors = MaterialTheme.colorScheme
    val style = LocalRwppThemeStyle.current
    val sliderStyle = style.slider
    val clock = LocalRwppThemeClock.current
    val animationsEnabled = AeroUiSettings.animationsEnabled
    val shape = style.shapes.compact
    val density = LocalDensity.current
    val thumbWidthPx = with(density) { sliderStyle.thumbWidth.toPx() }
    val borderColor = if (isDragging || isHovered) accentColor.copy(alpha = 0.85f) else colors.outlineVariant.copy(alpha = 0.5f)
    val sliderContext = ThemeSliderDrawContext(
        accentColor = accentColor,
        secondaryColor = colors.secondary,
        tertiaryColor = colors.tertiary,
        borderColor = borderColor,
        surfaceColor = colors.surfaceContainerHigh,
        fraction = animValue,
        startFraction = 0f,
        isRange = false,
        isHovered = isHovered,
        isDragging = isDragging,
        enabled = enabled,
        timeSeconds = if (sliderStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
        animationsEnabled = animationsEnabled,
    )

    Box(
        modifier = modifier
            .height(sliderStyle.trackHeight)
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(if (sliderStyle.trackPainter != null) Color.Transparent else colors.surfaceContainerHigh)
            .border(sliderStyle.borderWidth, borderColor, shape)
            .hoverable(interactionSource, enabled = enabled)
            .onGloballyPositioned { widthPx = it.size.width.toFloat() }
            .pointerInput(enabled, valueRange) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    if (widthPx > 0f) {
                        val newNorm = (offset.x / widthPx).coerceIn(0f, 1f)
                        val newValue = valueRange.start + newNorm * span
                        updateValue(newValue)
                        finishGesture?.invoke()
                    }
                }
            }
            .pointerInput(enabled, valueRange) {
                if (!enabled) return@pointerInput
                var dragWidth = 0f
                detectDragGestures(
                    onDragStart = {
                        dragWidth = widthPx
                        isDragging = true
                    },
                    onDragEnd = {
                        isDragging = false
                        finishGesture?.invoke()
                    },
                    onDragCancel = {
                        isDragging = false
                        finishGesture?.invoke()
                    },
                ) { change, _ ->
                    if (dragWidth > 0f) {
                        val newNorm = (change.position.x / dragWidth).coerceIn(0f, 1f)
                        val newValue = valueRange.start + newNorm * span
                        updateValue(newValue)
                    }
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val customTrack = sliderStyle.trackPainter
            if (customTrack != null) {
                customTrack.invoke(this, sliderContext)
            } else {
                val trackHeight = size.height
                val trackWidth = size.width
                val filledWidth = trackWidth * animValue

                if (filledWidth > 0f) {
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.20f),
                                accentColor.copy(alpha = 0.65f)
                            )
                        ),
                        size = Size(filledWidth, trackHeight)
                    )
                }

                val stepCount = 10
                val stepPx = trackWidth / stepCount
                for (i in 1 until stepCount) {
                    val x = i * stepPx
                    val isFilled = x <= filledWidth
                    drawLine(
                        color = if (isFilled) Color.White.copy(alpha = 0.4f) else Color.White.copy(alpha = 0.12f),
                        start = Offset(x, trackHeight * 0.3f),
                        end = Offset(x, trackHeight * 0.7f),
                        strokeWidth = 1.dp.toPx()
                    )
                }

                if (filledWidth > 0f) {
                    drawLine(
                        color = accentColor,
                        start = Offset(filledWidth, 0f),
                        end = Offset(filledWidth, trackHeight),
                        strokeWidth = 2.dp.toPx()
                    )
                }
            }
        }

        val thumbX = (widthPx * animValue - thumbWidthPx * 0.5f)
            .coerceIn(0f, (widthPx - thumbWidthPx).coerceAtLeast(0f))
        val customThumb = sliderStyle.thumbPainter
        if (customThumb != null) {
            Canvas(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(sliderStyle.thumbWidth)
                    .graphicsLayer { translationX = thumbX }
            ) {
                customThumb.invoke(this, sliderContext)
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(sliderStyle.thumbWidth)
                    .graphicsLayer { translationX = thumbX }
                    .background(Color.White, RoundedCornerShape(2.dp))
                    .border(1.dp, accentColor, RoundedCornerShape(2.dp))
            )
        }
    }
}

@Composable
fun AeroRangeSlider(
    value: ClosedFloatingPointRange<Float>,
    onValueChange: (ClosedFloatingPointRange<Float>) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    var widthPx by remember { mutableFloatStateOf(0f) }
    var activeThumb by remember { mutableIntStateOf(0) } // 0 = none, 1 = start, 2 = end
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val latestValue by rememberUpdatedState(value)
    val updateValue by rememberUpdatedState(onValueChange)
    val finishGesture by rememberUpdatedState(onValueChangeFinished)
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val startNorm = ((value.start - valueRange.start) / span).coerceIn(0f, 1f)
    val endNorm = ((value.endInclusive - valueRange.start) / span).coerceIn(startNorm, 1f)

    val animStart by animateFloatAsState(targetValue = startNorm, animationSpec = tween(60), label = "rangeStart")
    val animEnd by animateFloatAsState(targetValue = endNorm, animationSpec = tween(60), label = "rangeEnd")

    val colors = MaterialTheme.colorScheme
    val style = LocalRwppThemeStyle.current
    val sliderStyle = style.slider
    val clock = LocalRwppThemeClock.current
    val animationsEnabled = AeroUiSettings.animationsEnabled
    val shape = style.shapes.compact
    val density = LocalDensity.current
    val thumbWidthPx = with(density) { sliderStyle.thumbWidth.toPx() }
    val isDragging = activeThumb != 0
    val borderColor = if (isDragging || isHovered) accentColor.copy(alpha = 0.85f) else colors.outlineVariant.copy(alpha = 0.5f)
    val sliderContext = ThemeSliderDrawContext(
        accentColor = accentColor,
        secondaryColor = colors.secondary,
        tertiaryColor = colors.tertiary,
        borderColor = borderColor,
        surfaceColor = colors.surfaceContainerHigh,
        fraction = animEnd,
        startFraction = animStart,
        isRange = true,
        isHovered = isHovered,
        isDragging = isDragging,
        enabled = enabled,
        timeSeconds = if (sliderStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
        animationsEnabled = animationsEnabled,
    )

    Box(
        modifier = modifier
            .height(sliderStyle.trackHeight)
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(if (sliderStyle.trackPainter != null) Color.Transparent else colors.surfaceContainerHigh)
            .border(sliderStyle.borderWidth, borderColor, shape)
            .hoverable(interactionSource, enabled = enabled)
            .onGloballyPositioned { widthPx = it.size.width.toFloat() }
            .pointerInput(enabled, valueRange) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    if (widthPx > 0f) {
                        val norm = (offset.x / widthPx).coerceIn(0f, 1f)
                        val picked = valueRange.start + norm * span
                        val cur = latestValue
                        val distStart = kotlin.math.abs(picked - cur.start)
                        val distEnd = kotlin.math.abs(picked - cur.endInclusive)
                        val next = if (distStart <= distEnd) {
                            picked.coerceAtMost(cur.endInclusive)..cur.endInclusive
                        } else {
                            cur.start..picked.coerceAtLeast(cur.start)
                        }
                        updateValue(next)
                        finishGesture?.invoke()
                    }
                }
            }
            .pointerInput(enabled, valueRange) {
                if (!enabled) return@pointerInput
                var dragWidth = 0f
                detectDragGestures(
                    onDragStart = { offset ->
                        dragWidth = widthPx
                        if (dragWidth > 0f) {
                            val norm = (offset.x / dragWidth).coerceIn(0f, 1f)
                            val picked = valueRange.start + norm * span
                            val cur = latestValue
                            activeThumb = if (kotlin.math.abs(picked - cur.start) <= kotlin.math.abs(picked - cur.endInclusive)) 1 else 2
                        }
                    },
                    onDragEnd = {
                        activeThumb = 0
                        finishGesture?.invoke()
                    },
                    onDragCancel = {
                        activeThumb = 0
                        finishGesture?.invoke()
                    },
                ) { change, _ ->
                    if (dragWidth > 0f && activeThumb != 0) {
                        val norm = (change.position.x / dragWidth).coerceIn(0f, 1f)
                        val picked = valueRange.start + norm * span
                        val cur = latestValue
                        val next = if (activeThumb == 1) {
                            picked.coerceAtMost(cur.endInclusive)..cur.endInclusive
                        } else {
                            cur.start..picked.coerceAtLeast(cur.start)
                        }
                        updateValue(next)
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val customTrack = sliderStyle.trackPainter
            if (customTrack != null) {
                customTrack.invoke(this, sliderContext)
            } else {
                val trackHeight = size.height
                val trackWidth = size.width
                val startX = trackWidth * animStart
                val endX = trackWidth * animEnd
                val filledWidth = (endX - startX).coerceAtLeast(0f)

                if (filledWidth > 0f) {
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.30f),
                                accentColor.copy(alpha = 0.65f),
                                accentColor.copy(alpha = 0.30f),
                            ),
                            startX = startX,
                            endX = endX,
                        ),
                        topLeft = Offset(startX, 0f),
                        size = Size(filledWidth, trackHeight),
                    )
                }

                val stepCount = 10
                val stepPx = trackWidth / stepCount
                for (i in 1 until stepCount) {
                    val x = i * stepPx
                    val isFilled = x in startX..endX
                    drawLine(
                        color = if (isFilled) Color.White.copy(alpha = 0.4f) else Color.White.copy(alpha = 0.12f),
                        start = Offset(x, trackHeight * 0.3f),
                        end = Offset(x, trackHeight * 0.7f),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
            }
        }

        val startThumbX = (widthPx * animStart - thumbWidthPx * 0.5f)
            .coerceIn(0f, (widthPx - thumbWidthPx).coerceAtLeast(0f))
        val endThumbX = (widthPx * animEnd - thumbWidthPx * 0.5f)
            .coerceIn(0f, (widthPx - thumbWidthPx).coerceAtLeast(0f))
        val customThumb = sliderStyle.thumbPainter
        for ((index, posX) in listOf(startThumbX, endThumbX).withIndex()) {
            val thumbCtx = sliderContext.copy(isDragging = activeThumb == index + 1)
            if (customThumb != null) {
                Canvas(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(sliderStyle.thumbWidth)
                        .graphicsLayer { translationX = posX }
                ) {
                    customThumb.invoke(this, thumbCtx)
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(sliderStyle.thumbWidth)
                        .graphicsLayer { translationX = posX }
                        .background(Color.White, RoundedCornerShape(2.dp))
                        .border(1.dp, accentColor, RoundedCornerShape(2.dp))
                )
            }
        }
    }
}


@Composable
fun AeroTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isDanger: Boolean = false,
    accentColor: Color = if (isDanger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    appendedContent: @Composable (() -> Unit)? = null,
    lengthLimitCount: Int = Int.MAX_VALUE,
    typeInOnlyInteger: Boolean = false,
    typeInNumberOnly: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardType: KeyboardType? = null,
    normalizeInput: (String) -> String = { it.substringAfterLast('\n') },
    focusRequester: FocusRequester? = null,
    onFocusChanged: (FocusState) -> Unit = {},
) {
    var isFocused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val style = LocalRwppThemeStyle.current
    val inputStyle = style.input
    val clock = LocalRwppThemeClock.current
    val animationsEnabled = AeroUiSettings.animationsEnabled
    val shape = style.shapes.control
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodyMedium.fontFamily

    val animBorderColor by animateColorAsState(
        targetValue = when {
            !enabled -> colors.outlineVariant.copy(alpha = 0.3f)
            isFocused -> accentColor
            else -> colors.outlineVariant
        },
        animationSpec = tween(120),
        label = "aeroFieldBorder"
    )

    val animBgColor by animateColorAsState(
        targetValue = when {
            !enabled -> colors.surfaceContainer.copy(alpha = 0.4f)
            isFocused -> accentColor.copy(alpha = 0.08f)
            else -> colors.surfaceContainer
        },
        animationSpec = tween(120),
        label = "aeroFieldBg"
    )

    val inputContext = ThemeControlDrawContext(
        accentColor = accentColor,
        secondaryColor = colors.secondary,
        tertiaryColor = colors.tertiary,
        borderColor = animBorderColor,
        surfaceColor = colors.surfaceContainer,
        isHovered = false,
        isPressed = false,
        isFocused = isFocused,
        isDanger = isDanger,
        enabled = enabled,
        timeSeconds = if (inputStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
        animationsEnabled = animationsEnabled,
    )

    Column(
        modifier = modifier.alpha(if (enabled) 1f else 0.6f),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (placeholder.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (inputStyle.showBracketedLabel) "[ $placeholder ]" else placeholder,
                    color = if (isFocused) accentColor else colors.onSurfaceVariant,
                    fontSize = 10.sp,
                    fontFamily = controlFont,
                    fontWeight = if (isFocused) FontWeight.Bold else FontWeight.Normal,
                    letterSpacing = if (inputStyle.showBracketedLabel) 1.sp else 0.5.sp
                )

                if (lengthLimitCount < Int.MAX_VALUE) {
                    Text(
                        text = "${value.length}/$lengthLimitCount",
                        color = colors.onSurfaceVariant.copy(alpha = 0.6f),
                        fontSize = 10.sp,
                        fontFamily = controlFont
                    )
                }
            }
        }

        val focusTracker = LocalAeroFocusTracker.current
        val focusToken = remember { Any() }
        var focusBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
        AeroFocusRegistrationEffect(
            tracker = focusTracker,
            token = focusToken,
            isFocused = isFocused,
            lastBounds = { focusBounds },
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .aeroFocusBoundsReporter(focusTracker, focusToken) { focusBounds = it },
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = value,
                onValueChange = { raw ->
                    val singleLineText = normalizeInput(raw)
                    val isValidInput = when {
                        typeInOnlyInteger -> singleLineText.all { it.isDigit() }
                        typeInNumberOnly -> singleLineText.all { it.isDigit() || it == '.' || it == '-' }
                        else -> true
                    }
                    if (singleLineText.length <= lengthLimitCount && isValidInput) {
                        onValueChange(singleLineText)
                    }
                },
                enabled = enabled,
                singleLine = true,
                cursorBrush = SolidColor(if (isFocused) accentColor else colors.onSurface),
                visualTransformation = visualTransformation,
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboardType ?: when {
                        typeInOnlyInteger || typeInNumberOnly -> KeyboardType.Number
                        else -> KeyboardType.Text
                    }
                ),
                textStyle = TextStyle(
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
                    fontSize = 13.sp,
                    fontFamily = controlFont
                ),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .run {
                        if (focusRequester != null) this.focusRequester(focusRequester) else this
                    }
                    .onFocusChanged { state ->
                        isFocused = state.isFocused
                        onFocusChanged(state)
                    },
                decorationBox = { innerTextField ->
                    val bgPainter = inputStyle.backgroundPainter
                    val fgPainter = inputStyle.foregroundPainter
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(shape)
                            .then(
                                if (bgPainter != null) {
                                    Modifier.drawBehind { bgPainter.invoke(this, inputContext) }
                                } else {
                                    Modifier.background(animBgColor)
                                }
                            )
                            .then(
                                if (fgPainter != null) {
                                    Modifier.drawWithContent {
                                        drawContent()
                                        fgPainter.invoke(this, inputContext)
                                    }
                                } else {
                                    Modifier
                                }
                            )
                            .border(inputStyle.borderWidth, animBorderColor, shape)
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize().padding(start = if (inputStyle.showFocusAccentBar) 6.dp else 0.dp)
                        ) {
                            if (leadingIcon != null) {
                                leadingIcon()
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                innerTextField()
                            }

                            if (trailingIcon != null) {
                                trailingIcon()
                            }
                        }

                        if (isFocused && inputStyle.showFocusAccentBar) {
                            Box(
                                modifier = Modifier
                                    .width(2.dp)
                                    .fillMaxHeight(0.5f)
                                    .align(Alignment.CenterStart)
                                    .background(accentColor, RoundedCornerShape(1.dp))
                            )
                        }
                    }
                }
            )

            appendedContent?.invoke()
        }
    }
}

@Composable
fun AeroBadge(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary
) {
    val badgeShape = LocalRwppThemeStyle.current.shapes.badge
    Text(
        text = text,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = color,
        modifier = modifier
            .border(1.dp, color.copy(alpha = 0.5f), badgeShape)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
fun AeroDivider(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.outlineVariant
) {
    val style = LocalRwppThemeStyle.current
    val headerStyle = style.header
    val colors = MaterialTheme.colorScheme
    val clock = LocalRwppThemeClock.current
    val animationsEnabled = AeroUiSettings.animationsEnabled
    if (headerStyle.dividerPainter != null) {
        Canvas(
            modifier = modifier
                .fillMaxWidth()
                .height(headerStyle.dividerHeight)
        ) {
            headerStyle.dividerPainter?.invoke(
                this,
                ThemeDividerDrawContext(
                    color = color,
                    accentColor = colors.primary,
                    secondaryColor = colors.secondary,
                    tertiaryColor = colors.tertiary,
                    timeSeconds = if (style.panel.animated && animationsEnabled) clock.timeSeconds else 0f,
                    animationsEnabled = animationsEnabled,
                )
            )
        }
    } else {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(headerStyle.dividerHeight)
                .background(color)
        )
    }
}

@Composable
fun AeroDropdownMenu(
    label: String? = null,
    items: List<String>,
    selectedIndex: Int,
    onItemSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
    isItemEnabled: (Int) -> Boolean = { true },
    leadingButton: Boolean = false,
) {
    var expanded by remember { mutableStateOf(false) }
    var showPopup by remember { mutableStateOf(false) }
    val transitionState = remember { MutableTransitionState(false) }

    LaunchedEffect(expanded, enabled) {
        if (expanded && enabled) {
            showPopup = true
            transitionState.targetState = true
        } else {
            if (!enabled) expanded = false
            transitionState.targetState = false
        }
    }

    LaunchedEffect(transitionState.currentState, transitionState.targetState) {
        if (!transitionState.currentState && !transitionState.targetState) {
            showPopup = false
        }
    }

    Box(modifier = modifier) {
        if (leadingButton) {
            AeroIconButton(
                painter = rememberVectorPainter(Icons.Default.ArrowDropDown),
                contentDescription = label,
                size = 28.dp,
                accentColor = accentColor,
                clickSound = UiSounds.swipe,
                forceHover = expanded,
                onClick = { if (enabled) expanded = !expanded },
            )
        } else {
            AeroButton(
                text = "${if (label != null) "$label: " else ""}${items.getOrNull(selectedIndex) ?: ""}",
                subText = if (expanded) "▲" else "▼",
                accentColor = accentColor,
                clickSound = UiSounds.swipe,
                enabled = enabled,
                onClick = { expanded = !expanded }
            )
        }

        if (showPopup) {
            Popup(
                onDismissRequest = { expanded = false },
                properties = PopupProperties(focusable = true)
            ) {
                AnimatedVisibility(
                    visibleState = transitionState,
                    enter = fadeIn(tween(120)) + expandVertically(
                        animationSpec = spring(dampingRatio = 0.7f, stiffness = 700f),
                        expandFrom = Alignment.Top
                    ) + scaleIn(
                        initialScale = 0.92f,
                        transformOrigin = TransformOrigin(0.5f, 0f),
                        animationSpec = tween(120)
                    ),
                    exit = fadeOut(tween(100)) + shrinkVertically(
                        animationSpec = tween(100),
                        shrinkTowards = Alignment.Top
                    ) + scaleOut(
                        targetScale = 0.95f,
                        transformOrigin = TransformOrigin(0.5f, 0f),
                        animationSpec = tween(100)
                    )
                ) {
                    AeroDropdownPanel(
                        items = items,
                        selectedIndex = selectedIndex,
                        accentColor = accentColor,
                        isItemEnabled = { enabled && isItemEnabled(it) },
                        onItemSelected = { index ->
                            onItemSelected(index)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AeroDropdownPanel(
    items: List<String>,
    selectedIndex: Int,
    accentColor: Color,
    isItemEnabled: (Int) -> Boolean,
    onItemSelected: (Int) -> Unit
) {
    val style = LocalRwppThemeStyle.current
    val panelStyle = style.panel
    val clock = LocalRwppThemeClock.current
    val colors = MaterialTheme.colorScheme
    val animationsEnabled = AeroUiSettings.animationsEnabled
    val shape = style.shapes.control
    val topColor = panelStyle.surfaceTopColor ?: colors.surfaceContainerHigh
    val bottomColor = panelStyle.surfaceBottomColor ?: colors.surface
    val borderBrush = panelStyle.borderBrush?.invoke(accentColor)
        ?: SolidColor(accentColor.copy(alpha = 0.55f))
    val panelContext = ThemePanelDrawContext(
        borderColor = accentColor.copy(alpha = 0.55f),
        accentColor = accentColor,
        secondaryColor = colors.secondary,
        tertiaryColor = colors.tertiary,
        surfaceColor = bottomColor,
        alpha = 0.96f,
        timeSeconds = if (panelStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
        animationsEnabled = animationsEnabled,
    )

    Surface(
        shape = shape,
        color = Color.Transparent,
        shadowElevation = 8.dp,
        modifier = Modifier
            .padding(top = 4.dp)
            .width(IntrinsicSize.Max)
    ) {
        Box(
            modifier = Modifier
                .clip(shape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(topColor.copy(alpha = 0.95f), bottomColor.copy(alpha = 0.98f))
                    )
                )
                .then(
                    if (panelStyle.backgroundPainter != null) {
                        Modifier.drawBehind { panelStyle.backgroundPainter?.invoke(this, panelContext) }
                    } else Modifier
                )
                .border(panelStyle.borderWidth, borderBrush, shape)
        ) {
            Column(
                modifier = Modifier
                    .padding(vertical = 4.dp)
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                items.forEachIndexed { index, item ->
                    AeroDropdownMenuItem(
                        text = item,
                        isSelected = index == selectedIndex,
                        enabled = isItemEnabled(index),
                        accentColor = accentColor,
                        onClick = { onItemSelected(index) }
                    )
                }
            }
        }
    }
}

@Composable
private fun AeroDropdownMenuItem(
    text: String,
    isSelected: Boolean,
    enabled: Boolean,
    accentColor: Color,
    onClick: () -> Unit
) {
    val style = LocalRwppThemeStyle.current
    val buttonStyle = style.button
    val colors = MaterialTheme.colorScheme
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodyMedium.fontFamily
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isPressed by interactionSource.collectIsPressedAsState()

    LaunchedEffect(isHovered) {
        if (enabled && isHovered) UiSounds.playSound(UiSounds.hover2)
    }

    val animBgColor by animateColorAsState(
        targetValue = when {
            isPressed -> accentColor.copy(alpha = 0.3f)
            isHovered -> accentColor.copy(alpha = 0.16f)
            isSelected -> accentColor.copy(alpha = 0.12f)
            else -> Color.Transparent
        },
        animationSpec = tween(100),
        label = "itemBg"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .background(animBgColor)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = {
                    UiSounds.playSound(UiSounds.select)
                    onClick()
                }
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (buttonStyle.showLeftAccentBar && (isHovered || isSelected)) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight(0.6f)
                    .align(Alignment.CenterStart)
                    .background(
                        if (isSelected) accentColor else accentColor.copy(alpha = 0.5f),
                        RoundedCornerShape(1.dp)
                    )
            )
        }

        Row(
            modifier = Modifier.padding(start = if (buttonStyle.showLeftAccentBar && (isHovered || isSelected)) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = text,
                color = when {
                    !enabled -> colors.onSurfaceVariant.copy(alpha = 0.45f)
                    isPressed -> buttonStyle.pressTextColor ?: accentColor
                    isSelected -> accentColor
                    isHovered -> buttonStyle.hoverTextColor ?: colors.onSurface
                    else -> colors.onSurfaceVariant
                },
                fontSize = 12.sp,
                fontFamily = controlFont,
                fontWeight = if (isSelected || isHovered) FontWeight.Bold else FontWeight.Normal
            )
        }
    }
}

@Composable
fun AeroCyberOverlay(
    progress: Float,
    time: Float,
    modifier: Modifier = Modifier
) {
    if (progress <= 0.01f || progress >= 0.99f) return

    val textMeasurer = rememberTextMeasurer()
    val glitchIntensity = kotlin.math.sin(progress * Math.PI).toFloat()

    val hexChars = remember { "0123456789ABCDEF//:SYS_REBOOT_AERO_LOGIC_FAULT" }

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val seed = (time * 100).toInt()
        val rng = Random(seed)

        val blockCount = (15 * glitchIntensity).toInt()
        for (i in 0 until blockCount) {
            val bx = rng.nextFloat() * w
            val by = rng.nextFloat() * h
            val bw = rng.nextFloat() * (w * 0.3f) * glitchIntensity
            val bh = rng.nextFloat() * 12f + 2f

            drawRect(
                color = if (i % 2 == 0) Color(0xFF00E5FF).copy(alpha = 0.6f * glitchIntensity)
                else Color.White.copy(alpha = 0.8f * glitchIntensity),
                topLeft = Offset(bx, by),
                size = Size(bw, bh)
            )
        }

        val textCount = (8 * glitchIntensity).toInt()
        for (i in 0 until textCount) {
            val tx = rng.nextFloat() * (w * 0.8f)
            val ty = rng.nextFloat() * (h * 0.9f)
            val length = rng.nextInt(4, 12)
            val codeStr = (0 until length).map { hexChars[rng.nextInt(hexChars.length)] }.joinToString("")

            drawText(
                textMeasurer = textMeasurer,
                text = codeStr,
                topLeft = Offset(tx, ty),
                style = TextStyle(
                    color = Color(0xFF00E5FF).copy(alpha = 0.7f * glitchIntensity),
                    fontSize = (10 + rng.nextInt(6)).sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            )
        }

        val lineY = (glitchIntensity * h * 1.3f) % h
        drawLine(
            color = Color(0xFF00E5FF).copy(alpha = 0.9f * glitchIntensity),
            start = Offset(0f, lineY),
            end = Offset(w, lineY),
            strokeWidth = 3f
        )
    }
}

@Composable
fun AeroIconButton(
    painter: Painter,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    size: Dp = 48.dp,
    iconSize: Dp = 22.dp,
    isDanger: Boolean = false,
    accentColor: Color = if (isDanger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    clickSound: GameSound? = UiSounds.select,
    forceHover: Boolean = false,
    animated: Boolean = true,
    shape: Shape? = null
) {
    val style = LocalRwppThemeStyle.current
    val clock = LocalRwppThemeClock.current
    val buttonStyle = style.button
    val colors = MaterialTheme.colorScheme
    val resolvedShape = shape ?: style.shapes.control
    val animationsEnabled = AeroUiSettings.animationsEnabled

    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isPressed by interactionSource.collectIsPressedAsState()

    LaunchedEffect(isHovered) {
        if (isHovered) UiSounds.playSound(UiSounds.hover)
    }

    val scale by animateFloatAsState(
        targetValue = when {
            isPressed -> 0.92f
            isHovered || forceHover -> 1.06f
            else -> 1.0f
        },
        animationSpec = if (animated) spring(dampingRatio = 0.6f, stiffness = 800f) else snap(),
        label = "iconBtnScale"
    )

    val animBgColor by animateColorAsState(
        targetValue = when {
            isPressed -> accentColor.copy(alpha = 0.35f)
            isHovered || forceHover -> accentColor.copy(alpha = 0.18f)
            else -> colors.surfaceVariant.copy(alpha = 0.15f)
        },
        animationSpec = tween(if (animated) 120 else 0),
        label = "iconBtnBg"
    )

    val animBorderColor by animateColorAsState(
        targetValue = when {
            isPressed -> Color.White
            isHovered || forceHover -> accentColor
            else -> colors.outlineVariant
        },
        animationSpec = tween(if (animated) 120 else 0),
        label = "iconBtnBorder"
    )

    val animIconTint by animateColorAsState(
        targetValue = when {
            isPressed -> buttonStyle.pressTextColor ?: Color.White
            isHovered || forceHover -> buttonStyle.hoverTextColor ?: accentColor
            else -> colors.onSurfaceVariant
        },
        animationSpec = tween(if (animated) 120 else 0),
        label = "iconBtnTint"
    )

    val bgPainter = buttonStyle.iconButtonBackgroundPainter ?: buttonStyle.buttonBackgroundPainter
    val fgPainter = buttonStyle.foregroundOverlayPainter
    val controlContext = ThemeControlDrawContext(
        accentColor = accentColor,
        secondaryColor = colors.secondary,
        tertiaryColor = colors.tertiary,
        borderColor = animBorderColor,
        surfaceColor = colors.surfaceContainer,
        isHovered = isHovered || forceHover,
        isPressed = isPressed,
        isDanger = isDanger,
        timeSeconds = if (buttonStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
        animationsEnabled = animationsEnabled,
    )

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(resolvedShape)
            .then(
                if (bgPainter != null) {
                    Modifier.drawBehind {
                        bgPainter.invoke(this, controlContext)
                    }
                } else {
                    Modifier.background(animBgColor)
                }
            )
            .then(
                if (fgPainter != null) {
                    Modifier.drawWithContent {
                        drawContent()
                        fgPainter.invoke(this, controlContext)
                    }
                } else {
                    Modifier
                }
            )
            .border(buttonStyle.borderWidth, animBorderColor, resolvedShape)
            .hoverable(interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    UiSounds.playSound(clickSound)
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (buttonStyle.showLeftAccentBar && (isHovered || isPressed || forceHover)) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight(if (isPressed) 0.6f else 0.4f)
                    .align(Alignment.CenterStart)
                    .background(if (isPressed) Color.White else accentColor, RoundedCornerShape(2.dp))
            )
        }

        Icon(
            painter = painter,
            contentDescription = contentDescription,
            tint = animIconTint,
            modifier = Modifier.size(iconSize)
        )
    }
}

@Composable
fun AeroSciFiWarningIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 120.dp,
    accentColor: Color = MaterialTheme.colorScheme.error
) {
    val infiniteTransition = rememberInfiniteTransition(label = "AeroWarningTransition")

    val rotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(6000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "warningRingRot"
    )

    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(550, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "warningPulse"
    )

    Canvas(modifier = modifier.size(size)) {
        val centerPx = Offset(this.size.width / 2f, this.size.height / 2f)
        val maxRadius = minOf(this.size.width, this.size.height) / 2f - 4.dp.toPx()

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    accentColor.copy(alpha = 0.35f * pulseAlpha),
                    accentColor.copy(alpha = 0.08f * pulseAlpha),
                    Color.Transparent
                ),
                center = centerPx,
                radius = maxRadius
            ),
            radius = maxRadius,
            center = centerPx
        )

        rotate(rotation, pivot = centerPx) {
            drawArc(
                color = accentColor.copy(alpha = 0.7f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(
                    width = 2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(
                        floatArrayOf(maxRadius * 0.2f, maxRadius * 0.1f)
                    )
                ),
                topLeft = Offset(centerPx.x - maxRadius * 0.88f, centerPx.y - maxRadius * 0.88f),
                size = Size(maxRadius * 1.76f, maxRadius * 1.76f)
            )
        }

        val triRadius = maxRadius * 0.62f
        val p1 = Offset(centerPx.x, centerPx.y - triRadius)
        val p2 = Offset(centerPx.x + triRadius * 0.866f, centerPx.y + triRadius * 0.5f)
        val p3 = Offset(centerPx.x - triRadius * 0.866f, centerPx.y + triRadius * 0.5f)

        val triPath = Path().apply {
            moveTo(p1.x, p1.y)
            lineTo(p2.x, p2.y)
            lineTo(p3.x, p3.y)
            close()
        }

        drawPath(
            path = triPath,
            color = accentColor.copy(alpha = 0.15f * pulseAlpha)
        )

        drawPath(
            path = triPath,
            color = accentColor.copy(alpha = pulseAlpha),
            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
        )

        val markWidth = 3.5.dp.toPx()
        val markTopY = centerPx.y - triRadius * 0.22f
        val markBottomY = centerPx.y + triRadius * 0.12f
        val dotCenterY = centerPx.y + triRadius * 0.28f

        drawLine(
            color = accentColor.copy(alpha = pulseAlpha),
            start = Offset(centerPx.x, markTopY),
            end = Offset(centerPx.x, markBottomY),
            strokeWidth = markWidth,
            cap = StrokeCap.Square
        )

        drawCircle(
            color = accentColor.copy(alpha = pulseAlpha),
            radius = markWidth / 1.1f,
            center = Offset(centerPx.x, dotCenterY)
        )

        val bracketOffset = maxRadius * 0.92f
        val bracketLen = 8.dp.toPx()
        val corners = listOf(
            Offset(-bracketOffset, -bracketOffset),
            Offset(bracketOffset, -bracketOffset),
            Offset(-bracketOffset, bracketOffset),
            Offset(bracketOffset, bracketOffset)
        )

        for (offset in corners) {
            val cornerPos = centerPx + offset
            val dirX = if (offset.x > 0) -1f else 1f
            val dirY = if (offset.y > 0) -1f else 1f

            drawLine(
                color = accentColor.copy(alpha = 0.5f * pulseAlpha),
                start = cornerPos,
                end = cornerPos + Offset(bracketLen * dirX, 0f),
                strokeWidth = 2.dp.toPx()
            )
            drawLine(
                color = accentColor.copy(alpha = 0.5f * pulseAlpha),
                start = cornerPos,
                end = cornerPos + Offset(0f, bracketLen * dirY),
                strokeWidth = 2.dp.toPx()
            )
        }
    }
}
