/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.scrollbar.foundation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.rwpp.api.ui.core.AeroUiSettings
import io.github.rwpp.api.ui.scrollbar.ScrollbarLayoutSide
import io.github.rwpp.api.ui.scrollbar.TestTagsScrollbar
import io.github.rwpp.api.ui.theme.LocalRwppThemeClock
import io.github.rwpp.api.ui.theme.LocalRwppThemeStyle
import io.github.rwpp.api.ui.theme.ThemeScrollbarDrawContext

@Composable
fun HorizontalScrollbarLayout(
    thumbSizeNormalized: Float,
    thumbOffsetNormalized: Float,
    thumbIsInAction: Boolean,
    thumbIsSelected: Boolean,
    settings: ScrollbarLayoutSettings,
    draggableModifier: Modifier,
    indicator: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val state = rememberScrollbarLayoutState(
        thumbIsInAction = thumbIsInAction,
        thumbIsSelected = thumbIsSelected,
        settings = settings,
    )

    val isHighlighted = thumbIsInAction || thumbIsSelected
    val style = LocalRwppThemeStyle.current
    val scrollbarStyle = style.scrollbar
    val clock = LocalRwppThemeClock.current
    val colors = MaterialTheme.colorScheme
    val animationsEnabled = AeroUiSettings.animationsEnabled

    // 动态 Aero 边框颜色与能量亮条过渡
    val animBorderColor by animateColorAsState(
        targetValue = if (isHighlighted) colors.primary else colors.outlineVariant.copy(
            alpha = 0.4f
        ),
        animationSpec = tween(120),
        label = "hThumbBorder"
    )

    val animCoreColor by animateColorAsState(
        targetValue = if (isHighlighted) Color.White else colors.primary.copy(alpha = 0.5f),
        animationSpec = tween(120),
        label = "hThumbCore"
    )

    val indicatorShape = style.shapes.control
    val scrollbarContext = ThemeScrollbarDrawContext(
        accentColor = colors.primary,
        secondaryColor = colors.secondary,
        tertiaryColor = colors.tertiary,
        borderColor = animBorderColor,
        surfaceColor = colors.surfaceContainer,
        isVertical = false,
        isHighlighted = isHighlighted,
        isSelected = thumbIsSelected,
        timeSeconds = if (scrollbarStyle.animated && animationsEnabled) clock.timeSeconds else 0f,
        animationsEnabled = animationsEnabled,
    )
    val trackPainter = scrollbarStyle.trackPainter
    val thumbPainter = scrollbarStyle.thumbPainter

    Layout(
        modifier = modifier.testTag(TestTagsScrollbar.container),
        content = {
            Box(
                modifier = Modifier
                    .fillMaxWidth(thumbSizeNormalized)
                    .padding(
                        top = if (settings.side == ScrollbarLayoutSide.Start) settings.scrollbarPadding else 0.dp,
                        bottom = if (settings.side == ScrollbarLayoutSide.End) settings.scrollbarPadding else 0.dp,
                    )
                    .alpha(state.hideAlpha.value)
                    .clip(settings.thumbShape)
                    .height(settings.thumbThickness)
                    .then(
                        if (thumbPainter != null) {
                            Modifier.drawBehind { thumbPainter.invoke(this, scrollbarContext) }
                        } else {
                            Modifier.background(state.thumbColor.value)
                        }
                    )
                    .border(scrollbarStyle.borderWidth, animBorderColor, settings.thumbShape)
                    .testTag(TestTagsScrollbar.scrollbarThumb),
                contentAlignment = Alignment.Center
            ) {
                if (scrollbarStyle.showCenterCore) {
                    // 内部科幻能量芯线
                    Box(
                        modifier = Modifier
                            .height(2.dp)
                            .fillMaxWidth(0.45f)
                            .background(animCoreColor, RoundedCornerShape(1.dp))
                    )
                }
            }

            when (indicator) {
                null -> Box(Modifier)
                else -> Surface(
                    shape = indicatorShape,
                    color = colors.surface.copy(alpha = 0.92f),
                    border = BorderStroke(style.panel.borderWidth, colors.primary.copy(alpha = 0.6f)),
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .testTag(TestTagsScrollbar.scrollbarIndicator)
                        .alpha(state.hideAlpha.value)
                ) {
                    Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                        indicator()
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(settings.scrollbarPadding * 2 + settings.thumbThickness)
                    .then(
                        if (trackPainter != null) {
                            Modifier
                                .padding(vertical = settings.scrollbarPadding)
                                .alpha(state.hideAlpha.value)
                                .clip(settings.thumbShape)
                                .drawBehind { trackPainter.invoke(this, scrollbarContext) }
                        } else {
                            Modifier
                        }
                    )
                    .run { if (state.activeDraggableModifier.value) then(draggableModifier) else this }
                    .testTag(TestTagsScrollbar.scrollbarContainer)
            )
        },
        measurePolicy = { measurables, constraints ->
            val placeables = measurables.map { it.measure(constraints) }

            layout(constraints.maxWidth, constraints.maxHeight) {
                val placeableThumb = placeables[0]
                val placeableIndicator = placeables[1]
                val placeableScrollbarArea = placeables[2]

                val offset = (constraints.maxWidth.toFloat() * thumbOffsetNormalized).toInt()

                val hideDisplacementPx = when (settings.side) {
                    ScrollbarLayoutSide.Start -> -state.hideDisplacement.value.roundToPx()
                    ScrollbarLayoutSide.End -> +state.hideDisplacement.value.roundToPx()
                }

                placeableScrollbarArea.placeRelative(
                    y = when (settings.side) {
                        ScrollbarLayoutSide.Start -> 0
                        ScrollbarLayoutSide.End -> constraints.maxHeight - placeableScrollbarArea.height
                    },
                    x = 0
                )
                placeableThumb.placeRelative(
                    y = when (settings.side) {
                        ScrollbarLayoutSide.Start -> 0
                        ScrollbarLayoutSide.End -> constraints.maxHeight - placeableThumb.height
                    } + hideDisplacementPx,
                    x = offset
                )
                placeableIndicator.placeRelative(
                    y = when (settings.side) {
                        ScrollbarLayoutSide.Start -> 0 + placeableThumb.height + 4
                        ScrollbarLayoutSide.End -> constraints.maxHeight - placeableThumb.height - placeableIndicator.height - 4
                    } + hideDisplacementPx,
                    x = offset + placeableThumb.width / 2 - placeableIndicator.width / 2
                )
            }
        }
    )
}