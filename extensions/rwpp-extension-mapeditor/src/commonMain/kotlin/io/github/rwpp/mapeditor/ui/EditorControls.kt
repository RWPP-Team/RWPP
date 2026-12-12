/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.ui.aero.AeroPanel
import io.github.rwpp.api.ui.core.UiSounds
import io.github.rwpp.api.ui.theme.LocalRwppThemeStyle
import io.github.rwpp.mapeditor.platform.platformCompactTextStyle

/**
 * Compact Aero-styled button for editor toolbars, inline row actions, chips and dialog footers.
 * Unlike [io.github.rwpp.api.ui.aero.AeroButton] (which hardcodes `fillMaxWidth().height(48.dp)`),
 * this button wraps its content width unless constrained by [modifier].
 */
@Composable
fun EditorButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    isDanger: Boolean = false,
    accentColor: Color = if (isDanger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
    height: Dp = 28.dp,
    fontSize: TextUnit = 11.sp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
) {
    val style = LocalRwppThemeStyle.current
    val colors = MaterialTheme.colorScheme
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodySmall.fontFamily
    val shape = style.shapes.compact
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isPressed by interactionSource.collectIsPressedAsState()

    LaunchedEffect(isHovered) {
        if (enabled && isHovered) UiSounds.playSound(UiSounds.hover)
    }

    val bgColor by animateColorAsState(
        targetValue = when {
            !enabled -> colors.surfaceVariant.copy(alpha = 0.08f)
            isPressed -> accentColor.copy(alpha = 0.38f)
            selected -> accentColor.copy(alpha = if (isHovered) 0.34f else 0.24f)
            isHovered -> accentColor.copy(alpha = 0.16f)
            else -> colors.surfaceContainerHigh.copy(alpha = 0.45f)
        },
        animationSpec = tween(100),
        label = "editorBtnBg",
    )

    val borderColor by animateColorAsState(
        targetValue = when {
            !enabled -> colors.outlineVariant.copy(alpha = 0.35f)
            isPressed -> Color.White
            selected -> accentColor
            isHovered -> accentColor.copy(alpha = 0.85f)
            else -> colors.outlineVariant.copy(alpha = 0.7f)
        },
        animationSpec = tween(100),
        label = "editorBtnBorder",
    )

    val textColor = when {
        !enabled -> colors.onSurfaceVariant.copy(alpha = 0.45f)
        isDanger -> if (selected || isHovered) Color.White else colors.error
        selected -> colors.onSurface
        else -> colors.onSurface
    }

    val isSingleChar = icon == null && text.length == 1
    val effectivePadding = if (isSingleChar && contentPadding == PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
        PaddingValues(horizontal = 4.dp, vertical = 0.dp)
    } else {
        contentPadding
    }
    val textStyle = platformCompactTextStyle(
        TextStyle(
            fontSize = fontSize,
            lineHeight = fontSize,
            fontFamily = controlFont,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = textColor,
            textAlign = TextAlign.Center,
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.Both,
            ),
        ),
    )

    Box(
        modifier = modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.55f }
            .height(height)
            .then(if (isSingleChar) Modifier.widthIn(min = height) else Modifier)
            .clip(shape)
            .background(bgColor, shape)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, shape)
            .hoverable(interactionSource = interactionSource, enabled = enabled)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    UiSounds.playSound(UiSounds.select)
                    onClick()
                },
            )
            .padding(effectivePadding),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected || isDanger) textColor else accentColor.copy(alpha = 0.88f),
                    modifier = Modifier.size(14.dp),
                )
            }
            if (text.isNotEmpty()) {
                Text(
                    text = text,
                    style = textStyle,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Responsive Aero dialog panel that clamps its size to the current viewport so secondary
 * menus/dialogs never clip or crush inner scrollable lists on small screens (800×600 or phones).
 */
@Composable
fun ResponsiveDialogPanel(
    maxWidth: Dp,
    maxHeight: Dp? = null,
    borderColor: Color = MaterialTheme.colorScheme.primary,
    content: @Composable (panelWidth: Dp, panelHeight: Dp) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val w = minOf(maxWidth, this.maxWidth)
        val h = if (maxHeight != null) minOf(maxHeight, this.maxHeight) else this.maxHeight
        val panelMod = if (maxHeight != null) {
            Modifier.size(width = w, height = h)
        } else {
            Modifier.width(w).heightIn(max = this.maxHeight)
        }
        AeroPanel(panelMod, borderColor = borderColor) {
            content(w, h)
        }
    }
}

/**
 * Compact Aero-styled dropdown selector for tight drawers and sidebars (28-32dp tall instead of 48dp),
 * preserving Aero hover/click audio and a scrollable popup list with visible scrollbar.
 */
@Composable
fun CompactEditorDropdown(
    items: List<String>,
    selectedIndex: Int,
    onItemSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 30.dp,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
) {
    val style = LocalRwppThemeStyle.current
    val colors = MaterialTheme.colorScheme
    val controlFont = if (style.typography.useMonospaceControls) FontFamily.Monospace else MaterialTheme.typography.bodySmall.fontFamily
    val shape = style.shapes.compact
    var expanded by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()

    LaunchedEffect(isHovered) {
        if (enabled && isHovered) UiSounds.playSound(UiSounds.hover)
    }

    Box(modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .clip(shape)
                .background(
                    when {
                        !enabled -> colors.surfaceVariant.copy(alpha = 0.08f)
                        expanded -> accentColor.copy(alpha = 0.22f)
                        isHovered -> accentColor.copy(alpha = 0.14f)
                        else -> colors.surfaceContainerHigh.copy(alpha = 0.5f)
                    },
                    shape,
                )
                .border(
                    width = if (expanded) 1.5.dp else 1.dp,
                    color = if (expanded || isHovered) accentColor else colors.outlineVariant.copy(alpha = 0.75f),
                    shape = shape,
                )
                .hoverable(interactionSource = interactionSource, enabled = enabled)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled && items.isNotEmpty(),
                    role = Role.DropdownList,
                ) {
                    UiSounds.playSound(UiSounds.swipe)
                    expanded = !expanded
                }
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = items.getOrNull(selectedIndex).orEmpty(),
                fontSize = 11.sp,
                fontFamily = controlFont,
                fontWeight = FontWeight.Medium,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (expanded) "▲" else "▼",
                fontSize = 9.sp,
                color = if (expanded) accentColor else colors.onSurfaceVariant,
            )
        }

        if (expanded) {
            Popup(
                alignment = Alignment.TopStart,
                onDismissRequest = { expanded = false },
                properties = PopupProperties(focusable = true),
            ) {
                AeroPanel(
                    modifier = Modifier.padding(top = height + 2.dp).width(240.dp).heightIn(max = 220.dp),
                    borderColor = accentColor,
                ) {
                    val menuScroll = rememberScrollState()
                    Box(Modifier.fillMaxWidth().padding(4.dp)) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(end = 10.dp).verticalScroll(menuScroll),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            items.forEachIndexed { idx, label ->
                                val isSel = idx == selectedIndex
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(shape)
                                        .background(if (isSel) accentColor.copy(alpha = 0.24f) else Color.Transparent, shape)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) {
                                            UiSounds.playSound(UiSounds.select)
                                            onItemSelected(idx)
                                            expanded = false
                                        }
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 11.sp,
                                        fontFamily = controlFont,
                                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSel) accentColor else colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        EditorVerticalScrollbar(menuScroll, Modifier.align(Alignment.CenterEnd))
                    }
                }
            }
        }
    }
}
