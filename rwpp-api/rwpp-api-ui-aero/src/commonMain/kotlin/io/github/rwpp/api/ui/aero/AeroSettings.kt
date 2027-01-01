/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.aero

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.ui.core.AeroUiSettings
import io.github.rwpp.api.ui.core.UiSounds
import io.github.rwpp.api.ui.theme.LocalRwppThemeClock
import io.github.rwpp.api.ui.theme.LocalRwppThemeStyle
import io.github.rwpp.api.ui.theme.ThemeControlDrawContext
import io.github.rwpp.api.ui.theme.ThemePanelDrawContext

@Composable
fun AeroTabRow(
    selectedTabIndex: Int,
    tabs: List<String>,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary
) {
    val style = LocalRwppThemeStyle.current
    val navStyle = style.navigation
    val clock = LocalRwppThemeClock.current
    val colors = MaterialTheme.colorScheme
    val animationsEnabled = AeroUiSettings.animationsEnabled
    val shape = style.shapes.control
    val borderColor = colors.outlineVariant.copy(alpha = 0.45f)
    val containerContext = ThemePanelDrawContext(
        borderColor = borderColor,
        accentColor = accentColor,
        secondaryColor = colors.secondary,
        tertiaryColor = colors.tertiary,
        surfaceColor = colors.surfaceContainerHigh,
        alpha = 1f,
        timeSeconds = if (navStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
        animationsEnabled = animationsEnabled,
    )
    val bgPainter = navStyle.containerBackgroundPainter
    val fgPainter = navStyle.containerForegroundPainter

    Box(
        modifier = modifier
            .clip(shape)
            .then(
                if (bgPainter != null) {
                    Modifier.drawBehind { bgPainter.invoke(this, containerContext) }
                } else {
                    Modifier.background(colors.surfaceContainerHigh.copy(alpha = 0.5f))
                }
            )
            .then(
                if (fgPainter != null) {
                    Modifier.drawWithContent {
                        drawContent()
                        fgPainter.invoke(this, containerContext)
                    }
                } else {
                    Modifier
                }
            )
            .border(navStyle.containerBorderWidth, borderColor, shape)
            .padding(4.dp)
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val tabWidth = maxOf(80.dp, (maxWidth - 8.dp) / tabs.size.coerceAtLeast(1))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                tabs.forEachIndexed { index, title ->
                    AeroTab(
                        selected = selectedTabIndex == index,
                        onClick = { onTabSelected(index) },
                        text = title,
                        accentColor = accentColor,
                        modifier = Modifier.width(tabWidth)
                    )
                }
            }
        }
    }
}

@Composable
fun AeroTab(
    selected: Boolean,
    onClick: () -> Unit,
    text: String,
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isPressed by interactionSource.collectIsPressedAsState()

    LaunchedEffect(isHovered) {
        if (isHovered) UiSounds.playSound(UiSounds.hover2)
    }

    val style = LocalRwppThemeStyle.current
    val navStyle = style.navigation
    val clock = LocalRwppThemeClock.current
    val colors = MaterialTheme.colorScheme
    val animationsEnabled = AeroUiSettings.animationsEnabled
    val shape = style.shapes.compact
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodyMedium.fontFamily

    val animBgColor by animateColorAsState(
        targetValue = when {
            isPressed -> accentColor.copy(alpha = 0.35f)
            selected -> accentColor.copy(alpha = 0.20f)
            isHovered -> accentColor.copy(alpha = 0.10f)
            else -> Color.Transparent
        },
        animationSpec = tween(150),
        label = "tabBg"
    )

    val animBorderColor by animateColorAsState(
        targetValue = when {
            selected -> accentColor
            isHovered -> accentColor.copy(alpha = 0.5f)
            else -> Color.Transparent
        },
        animationSpec = tween(150),
        label = "tabBorder"
    )

    val textColor by animateColorAsState(
        targetValue = when {
            selected -> navStyle.selectedTextColor ?: Color.White
            isHovered -> navStyle.hoverTextColor ?: accentColor
            else -> colors.onSurfaceVariant
        },
        animationSpec = tween(120),
        label = "tabText"
    )

    val tabContext = ThemeControlDrawContext(
        accentColor = accentColor,
        secondaryColor = colors.secondary,
        tertiaryColor = colors.tertiary,
        borderColor = animBorderColor,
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
        modifier = modifier
            .height(36.dp)
            .clip(shape)
            .then(
                if (bgPainter != null) {
                    Modifier.drawBehind { bgPainter.invoke(this, tabContext) }
                } else {
                    Modifier.background(animBgColor)
                }
            )
            .then(
                if (fgPainter != null) {
                    Modifier.drawWithContent {
                        drawContent()
                        fgPainter.invoke(this, tabContext)
                    }
                } else {
                    Modifier
                }
            )
            .border(navStyle.tabBorderWidth, animBorderColor, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    UiSounds.playSound(UiSounds.select)
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selected && navStyle.showSelectedUnderline) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(0.7f)
                    .height(2.dp)
                    .background(accentColor)
            )
        }

        Text(
            text = text,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            fontFamily = controlFont,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

@Composable
fun AeroSettingRow(
    label: String,
    modifier: Modifier = Modifier,
    subLabel: String? = null,
    control: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val colors = MaterialTheme.colorScheme
    val style = LocalRwppThemeStyle.current
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodyMedium.fontFamily
    BoxWithConstraints {
        val controlWidth = minOf(220.dp, (maxWidth - 16.dp).coerceAtLeast(0.dp) * 0.62f)
        Row(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .hoverable(interaction)
                .background(if (hovered) colors.surfaceContainerHighest else Color.Transparent)
                .padding(horizontal = 8.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = if (hovered) FontWeight.Bold else FontWeight.SemiBold,
                    color = if (hovered) colors.primary else colors.onSurface,
                    fontFamily = controlFont,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subLabel != null) {
                    Text(
                        text = subLabel,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        fontFamily = controlFont
                    )
                }
            }

            Box(
                modifier = Modifier.width(controlWidth),
                contentAlignment = Alignment.CenterEnd
            ) {
                control()
            }
        }
    }
}

@Composable
fun AeroSettingGroup(
    title: String,
    tag: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    AeroPanel(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            AeroHeader(
                title = title,
                tag = tag ?: "SECTION",
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(4.dp))
            content()
        }
    }
}

@Composable
fun AeroSettingToggle(
    label: String,
    defaultValue: Boolean,
    modifier: Modifier = Modifier,
    subLabel: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    var checked by remember(label, defaultValue) { mutableStateOf(defaultValue) }
    AeroSettingRow(
        label = label,
        subLabel = subLabel,
        modifier = modifier
    ) {
        AeroToggleTile(
            "",
            checked = checked,
            onCheckedChange = {
                checked = it
                onCheckedChange(it)
            },
        )
    }
}

@Composable
fun AeroSettingSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    valueFormat: (Float) -> String = { "%.2f".format(it) },
    onValueChangeFinished: (() -> Unit)? = null,
) {
    AeroSettingRow(
        label = label,
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AeroSlider(
                value = value,
                onValueChange = onValueChange,
                valueRange = valueRange,
                modifier = Modifier.weight(1f),
                onValueChangeFinished = onValueChangeFinished,
            )
            AeroBadge(
                text = valueFormat(value),
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
fun AeroSettingDropDown(
    label: String,
    items: List<String>,
    selectedIndex: Int,
    onItemSelected: (Int, String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isItemEnabled: (Int) -> Boolean = { true },
) {
    AeroSettingRow(
        label = label,
        modifier = modifier
    ) {
        AeroDropdownMenu(
            label = null,
            items = items,
            selectedIndex = selectedIndex,
            onItemSelected = { idx -> onItemSelected(idx, items[idx]) },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            isItemEnabled = isItemEnabled,
        )
    }
}

@Composable
fun AeroSettingTextField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    typeInNumberOnly: Boolean = false,
    typeInOnlyInteger: Boolean = false,
    lengthLimitCount: Int = Int.MAX_VALUE,
    trailingIcon: (@Composable () -> Unit)? = null,
    onValueChange: (String) -> Unit
) = AeroSettingTextField(
    label, value, true, modifier, typeInNumberOnly, typeInOnlyInteger, lengthLimitCount, trailingIcon, onValueChange
)

/** The original overload keeps its JVM signature for already compiled extensions. */
@Composable
fun AeroSettingTextField(
    label: String,
    value: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    typeInNumberOnly: Boolean = false,
    typeInOnlyInteger: Boolean = false,
    lengthLimitCount: Int = Int.MAX_VALUE,
    trailingIcon: (@Composable () -> Unit)? = null,
    onValueChange: (String) -> Unit
) {
    AeroSettingRow(
        label = label,
        modifier = modifier
    ) {
        AeroTextField(
            value = value,
            enabled = enabled,
            placeholder = "",
            onValueChange = { input ->
                if (input.length <= lengthLimitCount) {
                    if (typeInNumberOnly) {
                        if (typeInOnlyInteger) {
                            if (input.isEmpty() || input.all { it.isDigit() || it == '-' }) {
                                onValueChange(input)
                            }
                        } else {
                            if (input.isEmpty() || input.toFloatOrNull() != null || input == "-") {
                                onValueChange(input)
                            }
                        }
                    } else {
                        onValueChange(input)
                    }
                }
            },
            trailingIcon = trailingIcon,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
