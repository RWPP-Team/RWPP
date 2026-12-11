/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Cross-platform draggable Aero vertical scrollbar for [ScrollState] (works identically on
 * Desktop and Android without platform-specific Foundation scrollbar dependencies).
 */
@Composable
fun EditorVerticalScrollbar(
    scrollState: ScrollState,
    modifier: Modifier = Modifier,
    thickness: Dp = 8.dp,
) {
    val maxScroll = scrollState.maxValue
    if (maxScroll <= 0) return
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }

    Canvas(
        modifier = modifier
            .width(thickness)
            .fillMaxHeight()
            .pointerInput(scrollState, maxScroll) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        val trackH = size.height.toFloat().coerceAtLeast(1f)
                        val viewport = scrollState.viewportSize.toFloat().coerceAtLeast(1f)
                        val total = viewport + maxScroll.toFloat()
                        val thumbH = max(24f, trackH * (viewport / total)).coerceAtMost(trackH)
                        val travel = (trackH - thumbH).coerceAtLeast(1f)
                        when (event.type) {
                            PointerEventType.Press -> {
                                dragging = true
                                val frac = ((change.position.y - thumbH / 2f) / travel).coerceIn(0f, 1f)
                                scope.launch { scrollState.scrollTo((frac * maxScroll).roundToInt()) }
                                change.consume()
                            }
                            PointerEventType.Move -> if (dragging) {
                                if (!change.pressed) {
                                    dragging = false
                                } else {
                                    val frac = ((change.position.y - thumbH / 2f) / travel).coerceIn(0f, 1f)
                                    scope.launch { scrollState.scrollTo((frac * maxScroll).roundToInt()) }
                                    change.consume()
                                }
                            }
                            PointerEventType.Release -> if (dragging) {
                                dragging = false
                                change.consume()
                            }
                            PointerEventType.Exit -> if (dragging && !change.pressed) dragging = false
                            else -> Unit
                        }
                    }
                }
            },
    ) {
        val trackH = size.height
        val viewport = scrollState.viewportSize.toFloat().coerceAtLeast(1f)
        val total = viewport + maxScroll.toFloat()
        val thumbH = max(24f, trackH * (viewport / total)).coerceAtMost(trackH)
        val travel = (trackH - thumbH).coerceAtLeast(0f)
        val frac = (scrollState.value.toFloat() / maxScroll.toFloat()).coerceIn(0f, 1f)
        val top = frac * travel
        val radius = CornerRadius(size.width / 2f, size.width / 2f)

        drawRoundRect(
            color = colors.surfaceVariant.copy(alpha = 0.35f),
            topLeft = Offset(1f, 0f),
            size = Size(size.width - 2f, trackH),
            cornerRadius = radius,
        )
        drawRoundRect(
            color = if (dragging) colors.primary else colors.primary.copy(alpha = 0.65f),
            topLeft = Offset(1f, top),
            size = Size(size.width - 2f, thumbH),
            cornerRadius = radius,
        )
    }
}

/** Cross-platform draggable Aero horizontal scrollbar for [ScrollState]. */
@Composable
fun EditorHorizontalScrollbar(
    scrollState: ScrollState,
    modifier: Modifier = Modifier,
    thickness: Dp = 8.dp,
) {
    val maxScroll = scrollState.maxValue
    if (maxScroll <= 0) return
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }

    Canvas(
        modifier = modifier
            .height(thickness)
            .fillMaxWidth()
            .pointerInput(scrollState, maxScroll) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        val trackW = size.width.toFloat().coerceAtLeast(1f)
                        val viewport = scrollState.viewportSize.toFloat().coerceAtLeast(1f)
                        val total = viewport + maxScroll.toFloat()
                        val thumbW = max(24f, trackW * (viewport / total)).coerceAtMost(trackW)
                        val travel = (trackW - thumbW).coerceAtLeast(1f)
                        when (event.type) {
                            PointerEventType.Press -> {
                                dragging = true
                                val frac = ((change.position.x - thumbW / 2f) / travel).coerceIn(0f, 1f)
                                scope.launch { scrollState.scrollTo((frac * maxScroll).roundToInt()) }
                                change.consume()
                            }
                            PointerEventType.Move -> if (dragging) {
                                if (!change.pressed) {
                                    dragging = false
                                } else {
                                    val frac = ((change.position.x - thumbW / 2f) / travel).coerceIn(0f, 1f)
                                    scope.launch { scrollState.scrollTo((frac * maxScroll).roundToInt()) }
                                    change.consume()
                                }
                            }
                            PointerEventType.Release -> if (dragging) {
                                dragging = false
                                change.consume()
                            }
                            PointerEventType.Exit -> if (dragging && !change.pressed) dragging = false
                            else -> Unit
                        }
                    }
                }
            },
    ) {
        val trackW = size.width
        val viewport = scrollState.viewportSize.toFloat().coerceAtLeast(1f)
        val total = viewport + maxScroll.toFloat()
        val thumbW = max(24f, trackW * (viewport / total)).coerceAtMost(trackW)
        val travel = (trackW - thumbW).coerceAtLeast(0f)
        val frac = (scrollState.value.toFloat() / maxScroll.toFloat()).coerceIn(0f, 1f)
        val left = frac * travel
        val radius = CornerRadius(size.height / 2f, size.height / 2f)

        drawRoundRect(
            color = colors.surfaceVariant.copy(alpha = 0.35f),
            topLeft = Offset(0f, 1f),
            size = Size(trackW, size.height - 2f),
            cornerRadius = radius,
        )
        drawRoundRect(
            color = if (dragging) colors.primary else colors.primary.copy(alpha = 0.65f),
            topLeft = Offset(left, 1f),
            size = Size(thumbW, size.height - 2f),
            cornerRadius = radius,
        )
    }
}

/** Cross-platform draggable Aero vertical scrollbar for [LazyListState]. */
@Composable
fun EditorLazyVerticalScrollbar(
    listState: LazyListState,
    modifier: Modifier = Modifier,
    thickness: Dp = 8.dp,
) {
    val layoutInfo = listState.layoutInfo
    val totalCount = layoutInfo.totalItemsCount
    val visibleItems = layoutInfo.visibleItemsInfo
    if (totalCount <= 0 || visibleItems.isEmpty()) return
    val visibleCount = visibleItems.size
    if (visibleCount >= totalCount && !listState.canScrollForward && !listState.canScrollBackward) return
    val viewportPx = (layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset).coerceAtLeast(1).toFloat()
    val avgItemPx = (visibleItems.sumOf { it.size }.toFloat() / visibleCount.coerceAtLeast(1)).coerceAtLeast(1f)
    val totalPx = max(viewportPx, avgItemPx * totalCount)

    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }

    Canvas(
        modifier = modifier
            .width(thickness)
            .fillMaxHeight()
            .pointerInput(listState, totalCount) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        val trackH = size.height.toFloat().coerceAtLeast(1f)
                        val info = listState.layoutInfo
                        val vItems = info.visibleItemsInfo
                        val vCount = vItems.size.coerceAtLeast(1)
                        val vPx = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1).toFloat()
                        val aPx = (vItems.sumOf { it.size }.toFloat() / vCount).coerceAtLeast(1f)
                        val tPx = max(vPx, aPx * info.totalItemsCount.coerceAtLeast(1))
                        val thumbFrac = (vPx / tPx).coerceIn(0.08f, 0.92f)
                        val thumbH = max(24f, trackH * thumbFrac).coerceAtMost(trackH)
                        val travel = (trackH - thumbH).coerceAtLeast(1f)
                        fun scrollToFrac(frac: Float) {
                            val maxScrollPx = (tPx - vPx).coerceAtLeast(0f)
                            val targetPx = frac * maxScrollPx
                            val targetIdx = (targetPx / aPx).toInt().coerceIn(0, (info.totalItemsCount - 1).coerceAtLeast(0))
                            val targetOffset = (targetPx - targetIdx * aPx).roundToInt().coerceAtLeast(0)
                            scope.launch { listState.scrollToItem(targetIdx, targetOffset) }
                        }
                        when (event.type) {
                            PointerEventType.Press -> {
                                dragging = true
                                val frac = ((change.position.y - thumbH / 2f) / travel).coerceIn(0f, 1f)
                                scrollToFrac(frac)
                                change.consume()
                            }
                            PointerEventType.Move -> if (dragging) {
                                if (!change.pressed) {
                                    dragging = false
                                } else {
                                    val frac = ((change.position.y - thumbH / 2f) / travel).coerceIn(0f, 1f)
                                    scrollToFrac(frac)
                                    change.consume()
                                }
                            }
                            PointerEventType.Release -> if (dragging) {
                                dragging = false
                                change.consume()
                            }
                            PointerEventType.Exit -> if (dragging && !change.pressed) dragging = false
                            else -> Unit
                        }
                    }
                }
            },
    ) {
        val trackH = size.height
        val thumbFrac = (viewportPx / totalPx).coerceIn(0.08f, 0.92f)
        val thumbH = max(24f, trackH * thumbFrac).coerceAtMost(trackH)
        val travel = (trackH - thumbH).coerceAtLeast(0f)
        val maxScrollPx = (totalPx - viewportPx).coerceAtLeast(1f)
        val scrollPx = listState.firstVisibleItemIndex * avgItemPx + listState.firstVisibleItemScrollOffset
        val frac = (scrollPx / maxScrollPx).coerceIn(0f, 1f)
        val top = frac * travel
        val radius = CornerRadius(size.width / 2f, size.width / 2f)

        drawRoundRect(
            color = colors.surfaceVariant.copy(alpha = 0.35f),
            topLeft = Offset(1f, 0f),
            size = Size(size.width - 2f, trackH),
            cornerRadius = radius,
        )
        drawRoundRect(
            color = if (dragging) colors.primary else colors.primary.copy(alpha = 0.65f),
            topLeft = Offset(1f, top),
            size = Size(size.width - 2f, thumbH),
            cornerRadius = radius,
        )
    }
}
