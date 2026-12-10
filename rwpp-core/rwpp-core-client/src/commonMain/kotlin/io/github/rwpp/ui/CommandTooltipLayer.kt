/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.logic.GameVisualSettings
import io.github.rwpp.api.ui.aero.AeroPanel

internal fun commandTooltipScale(): Float =
    GameVisualSettings.get()?.commandTooltipScale?.takeIf { it.isFinite() }?.coerceIn(0.5f, 2f) ?: 1f

@Composable
internal fun CommandTooltipLayer(
    topCentered: Boolean = false,
    placementTooltip: CommandTooltip? = null,
) {
    val settings = GameVisualSettings.get()
    val scale = commandTooltipScale()
    DisposableEffect(Unit) {
        onDispose {
            CommandHover.clear()
            CommandHover.touchCardBounds = Rect.Zero
        }
    }

    val hover = CommandHover.current.value
    if (topCentered) {
        val tooltip = hover ?: placementTooltip
        Box(Modifier.fillMaxSize().padding(8.dp)) {
            Box(Modifier.align(Alignment.TopCenter).width(310.dp * scale).fillMaxHeight(0.45f)) {
                if (tooltip != null) {
                    DisposableEffect(Unit) { onDispose { CommandHover.touchCardBounds = Rect.Zero } }
                    AeroPanel(Modifier.onGloballyPositioned { CommandHover.touchCardBounds = it.boundsInWindow() }) {
                        CommandTooltipContent(tooltip, scale)
                    }
                }
            }
        }
        return
    }

    val placement = placementTooltip
    var retainedPlacement by remember { mutableStateOf<CommandTooltip?>(null) }
    if (placement != null) SideEffect { retainedPlacement = placement }
    val placementAlpha = animateFloatAsState(
        if (placement != null) 1f else 0f,
        tween(if (settings?.hudAnimations == false) 0 else 180),
    ).value
    val tooltip = placement ?: hover ?: retainedPlacement?.takeIf { placementAlpha > 0f } ?: return
    val isPlacement = placement != null || hover == null
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { coordinates = it }) {
        val edge = 8.dp
        val attached = coordinates?.takeIf { it.isAttached }
        fun local(point: Offset): Offset =
            attached?.localPositionOf(attached.findRootCoordinates(), point) ?: point
        val anchorLeft = local(tooltip.anchor.topLeft)
        val anchorRight = local(tooltip.anchor.topRight)
        val pointer = Offset(tooltip.anchor.left, tooltip.pointerY ?: tooltip.anchor.top)
        val pointerY = with(density) { local(pointer).y.toDp() }
        val leftEdge = with(density) { anchorLeft.x.toDp() }
        val right = with(density) { anchorRight.x.toDp() }
        val leftRoom = leftEdge - edge
        val rightRoom = maxWidth - edge - right
        val sideRoom = maxOf(leftRoom, rightRoom)
        val hasAnchor = tooltip.anchor != Rect.Zero
        val fitsBeside = hasAnchor && sideRoom >= minOf(120.dp, 160.dp * scale)
        val widthLimit = if (fitsBeside) sideRoom else maxWidth - edge * 2
        val width = (310.dp * scale).coerceAtMost(widthLimit.coerceAtLeast(1.dp))
        val farEdge = (maxWidth - width - edge).coerceAtLeast(edge)
        val x = when {
            !fitsBeside -> (maxWidth - width) / 2
            leftRoom >= width -> (leftEdge - width).coerceIn(edge, farEdge)
            else -> right.coerceIn(edge, farEdge)
        }
        val below = (pointerY + 24.dp).coerceIn(edge, (maxHeight - edge).coerceAtLeast(edge))
        val above = (pointerY - 24.dp).coerceIn(edge, (maxHeight - edge).coerceAtLeast(edge))
        val spaceBelow = maxHeight - edge - below
        val useBelow = spaceBelow >= above - edge
        val height = when {
            fitsBeside || !hasAnchor -> maxHeight - edge * 2
            useBelow -> spaceBelow
            else -> above - edge
        }.coerceAtLeast(1.dp)
        var cardHeight by remember { mutableStateOf(0.dp) }
        val y = when {
            fitsBeside || !hasAnchor -> pointerY - 20.dp * scale
            useBelow -> below
            else -> above - cardHeight
        }.coerceIn(edge, (maxHeight - cardHeight - edge).coerceAtLeast(edge))
        val placementMotion = if (isPlacement) Modifier.graphicsLayer {
            alpha = placementAlpha
            translationY = (1f - placementAlpha) * -8.dp.toPx()
        } else Modifier
        AeroPanel(
            Modifier.absoluteOffset(x, y).width(width).heightIn(max = height)
                .then(placementMotion)
                .onSizeChanged { cardHeight = with(density) { it.height.toDp() } },
        ) {
            CommandTooltipContent(tooltip, scale)
        }
    }
}

@Composable
private fun CommandTooltipContent(tooltip: CommandTooltip, scale: Float) {
    Column(
        Modifier.fillMaxWidth().padding(12.dp * scale),
        verticalArrangement = Arrangement.spacedBy(6.dp * scale),
    ) {
        Text(
            tooltip.title, color = MaterialTheme.colorScheme.primary, fontSize = (13f * scale).sp,
            overflow = TextOverflow.Ellipsis,
        )
        if (tooltip.text.isNotBlank() || tooltip.inlineIcons.isNotEmpty()) {
            CommandTooltipText(tooltip.text, tooltip.inlineIcons, scale)
        }
    }
}

@Composable
internal fun CommandTooltipText(
    text: AnnotatedString,
    inlineIcons: Map<String, CommandTooltipInlineIcon>,
    scale: Float,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    val inlineContent = remember(inlineIcons, scale) {
        if (inlineIcons.isEmpty()) emptyMap()
        else inlineIcons.mapValues { (_, iconSpec) ->
            val iconHeight = (13f * scale).sp
            val iconWidth = (13f * scale * iconSpec.aspectRatio + 2f * scale).sp
            InlineTextContent(
                Placeholder(
                    width = iconWidth,
                    height = iconHeight,
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                )
            ) {
                rememberAeroResourceIcon(iconSpec.texture)?.let { bitmap ->
                    Box(
                        modifier = Modifier.fillMaxSize().padding(end = (2f * scale).dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                    }
                }
            }
        }
    }
    Text(
        text = text,
        inlineContent = inlineContent,
        fontSize = (11f * scale).sp,
        overflow = overflow,
    )
}
