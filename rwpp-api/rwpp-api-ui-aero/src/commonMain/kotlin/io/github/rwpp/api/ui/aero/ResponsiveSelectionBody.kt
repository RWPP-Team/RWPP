/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.ui.aero

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.ui.core.AeroUiSettings
import io.github.rwpp.api.ui.core.UiSounds
import io.github.rwpp.api.ui.core.WindowManager
import io.github.rwpp.api.ui.theme.LocalRwppThemeClock
import io.github.rwpp.api.ui.theme.LocalRwppThemeStyle
import io.github.rwpp.api.ui.theme.ThemeControlDrawContext

/**
 * Compact selection pages use one virtualized vertical page scroll. Headers, filters, selectable
 * entries, and details are all list items in that same scroll container. Larger windows keep
 * their page-specific desktop layout unchanged.
 */
@Composable
fun ResponsiveSelectionBody(
    compact: Boolean,
    modifier: Modifier = Modifier,
    compactState: LazyListState? = null,
    compactContent: LazyListScope.() -> Unit,
    desktopContent: @Composable () -> Unit,
) {
    if (compact) {
        LazyColumn(
            modifier = modifier,
            state = compactState ?: rememberLazyListState(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = compactContent,
        )
    } else {
        Box(modifier = modifier) {
            desktopContent()
        }
    }
}

/** Middle windows retain the desktop toolbars and panes; only Small uses the compact page scroll. */
fun usesCompactSelectionLayout(windowManager: WindowManager): Boolean = windowManager == WindowManager.Small

/** Compact inline choices keep filters available without opening anchored popups. */
@Composable
fun ResponsiveFilterChoices(
    label: String,
    items: List<String>,
    selectedIndex: Int,
    onItemSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val style = LocalRwppThemeStyle.current
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodyMedium.fontFamily

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 34.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.widthIn(min = 52.dp, max = 84.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            fontFamily = controlFont,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { index, item ->
                val selected = index == selectedIndex
                ResponsiveFilterChoice(
                    text = item,
                    selected = selected,
                    onClick = { onItemSelected(index) },
                )
            }
        }
    }
}

@Composable
private fun ResponsiveFilterChoice(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val style = LocalRwppThemeStyle.current
    val navStyle = style.navigation
    val buttonStyle = style.button
    val clock = LocalRwppThemeClock.current
    val animationsEnabled = AeroUiSettings.animationsEnabled
    val shape = style.shapes.compact
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodyMedium.fontFamily
    val interactionSource = androidx.compose.runtime.remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isPressed by interactionSource.collectIsPressedAsState()

    androidx.compose.runtime.LaunchedEffect(isHovered) {
        if (isHovered) UiSounds.playSound(UiSounds.hover)
    }

    val scale by animateFloatAsState(
        targetValue = if (isPressed) buttonStyle.pressScale else if (isHovered) buttonStyle.hoverScale else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 700f),
        label = "filterChoiceScale",
    )
    val backgroundColor by animateColorAsState(
        targetValue = when {
            isPressed -> accent.copy(alpha = 0.32f)
            selected -> accent.copy(alpha = 0.18f)
            isHovered -> accent.copy(alpha = 0.12f)
            else -> Color.Transparent
        },
        animationSpec = tween(120),
        label = "filterChoiceBackground",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isPressed -> Color.White
            selected || isHovered -> accent
            else -> colors.outlineVariant.copy(alpha = 0.42f)
        },
        animationSpec = tween(120),
        label = "filterChoiceBorder",
    )
    val choiceContext = ThemeControlDrawContext(
        accentColor = accent,
        secondaryColor = colors.secondary,
        tertiaryColor = colors.tertiary,
        borderColor = borderColor,
        surfaceColor = colors.surfaceContainer,
        isHovered = isHovered,
        isPressed = isPressed,
        isSelected = selected,
        timeSeconds = if (navStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
        animationsEnabled = animationsEnabled,
    )
    val bgPainter = navStyle.tabBackgroundPainter
    val fgPainter = navStyle.tabForegroundPainter

    Box(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .then(
                if (bgPainter != null) {
                    Modifier.drawBehind { bgPainter.invoke(this, choiceContext) }
                } else {
                    Modifier.background(backgroundColor)
                }
            )
            .then(
                if (fgPainter != null) {
                    Modifier.drawWithContent {
                        drawContent()
                        fgPainter.invoke(this, choiceContext)
                    }
                } else {
                    Modifier
                }
            )
            .border(navStyle.tabBorderWidth, borderColor, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.RadioButton,
            ) {
                UiSounds.playSound(UiSounds.select)
                onClick()
            }
            .semantics {
                this.selected = selected
            }
            .padding(horizontal = 9.dp, vertical = 7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (buttonStyle.showLeftAccentBar && (selected || isHovered || isPressed)) {
                Box(
                    Modifier
                        .width(3.dp)
                        .height(12.dp)
                        .background(if (isPressed) Color.White else accent, RoundedCornerShape(2.dp)),
                )
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text = text,
                color = when {
                    isPressed -> buttonStyle.pressTextColor ?: accent
                    selected -> navStyle.selectedTextColor ?: accent
                    isHovered -> navStyle.hoverTextColor ?: buttonStyle.hoverTextColor ?: accent
                    else -> colors.onSurfaceVariant
                },
                fontSize = 12.sp,
                fontFamily = controlFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
