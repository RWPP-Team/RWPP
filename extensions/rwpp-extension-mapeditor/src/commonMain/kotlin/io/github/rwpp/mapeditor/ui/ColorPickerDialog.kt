/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroBadge
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroTextField
import io.github.rwpp.api.ui.aero.AnimatedDialog
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val NAMED_COLORS = mapOf(
    "white" to Color(0xFFFFFFFF),
    "black" to Color(0xFF000000),
    "red" to Color(0xFFFF3B30),
    "green" to Color(0xFF34C759),
    "blue" to Color(0xFF0A84FF),
    "yellow" to Color(0xFFFFD60A),
    "cyan" to Color(0xFF32D7EE),
    "magenta" to Color(0xFFFF2D55),
    "orange" to Color(0xFFFF9500),
    "purple" to Color(0xFFAF52DE),
    "gray" to Color(0xFF8E8E93),
    "grey" to Color(0xFF8E8E93),
    "lightgray" to Color(0xFFC7C7CC),
    "darkgray" to Color(0xFF48484A),
)

private val COLOR_PRESET_SWATCHES = listOf(
    "#FFFFFF", "#F4F6FA", "#FFE066", "#FFCC33", "#FF9933", "#FF6B4A",
    "#FF3B30", "#E0245E", "#D946EF", "#8B5CF6", "#38BDF8", "#00E5FF",
    "#14B8A6", "#22C55E", "#84CC16", "#94A3B8", "#475569", "#000000",
)

internal fun parseHexColorOrNull(raw: String): Color? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    NAMED_COLORS[trimmed.lowercase()]?.let { return it }
    val hex = trimmed.removePrefix("#")
    return when (hex.length) {
        3 -> {
            val r = hex.substring(0, 1).repeat(2).toIntOrNull(16) ?: return null
            val g = hex.substring(1, 2).repeat(2).toIntOrNull(16) ?: return null
            val b = hex.substring(2, 3).repeat(2).toIntOrNull(16) ?: return null
            Color(r, g, b)
        }
        6 -> {
            val rgb = hex.toLongOrNull(16) ?: return null
            Color((0xFF000000L or rgb).toInt())
        }
        8 -> {
            val argb = hex.toLongOrNull(16) ?: return null
            Color(argb.toInt())
        }
        else -> null
    }
}

internal fun formatHexColor(color: Color, includeAlpha: Boolean = false): String {
    val a = (color.alpha * 255f).roundToInt().coerceIn(0, 255)
    val r = (color.red * 255f).roundToInt().coerceIn(0, 255)
    val g = (color.green * 255f).roundToInt().coerceIn(0, 255)
    val b = (color.blue * 255f).roundToInt().coerceIn(0, 255)
    return if (includeAlpha) {
        "#%02X%02X%02X%02X".format(a, r, g, b)
    } else {
        "#%02X%02X%02X".format(r, g, b)
    }
}

private fun colorToHsv(color: Color): FloatArray {
    val r = color.red
    val g = color.green
    val b = color.blue
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val delta = maxC - minC
    val h = when {
        delta <= 1e-5f -> 0f
        maxC == r -> 60f * (((g - b) / delta) % 6f)
        maxC == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }.let { if (it < 0f) it + 360f else it }
    val s = if (maxC <= 1e-5f) 0f else delta / maxC
    return floatArrayOf(h.coerceIn(0f, 360f), s.coerceIn(0f, 1f), maxC.coerceIn(0f, 1f))
}

private fun hsvToColor(hue: Float, sat: Float, value: Float): Color {
    val h = ((hue % 360f) + 360f) % 360f
    val s = sat.coerceIn(0f, 1f)
    val v = value.coerceIn(0f, 1f)
    val c = v * s
    val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
    val m = v - c
    val (r1, g1, b1) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color((r1 + m).coerceIn(0f, 1f), (g1 + m).coerceIn(0f, 1f), (b1 + m).coerceIn(0f, 1f), 1f)
}

@Composable
internal fun ColorSwatchButton(
    value: String,
    onClick: () -> Unit,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val parsed = remember(value) { parseHexColorOrNull(value) }
    Box(
        modifier = modifier
            .size(size)
            .border(1.dp, if (parsed != null) colors.primary.copy(alpha = 0.8f) else colors.outlineVariant)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().padding(2.dp)) {
            if (parsed == null) {
                val cell = (this.size.minDimension / 4f).coerceAtLeast(3f)
                val cols = (this.size.width / cell).toInt() + 1
                val rows = (this.size.height / cell).toInt() + 1
                for (ry in 0 until rows) {
                    for (rx in 0 until cols) {
                        drawRect(
                            color = if ((rx + ry) % 2 == 0) Color(0xFF2B3442) else Color(0xFF1A202B),
                            topLeft = Offset(rx * cell, ry * cell),
                            size = androidx.compose.ui.geometry.Size(cell, cell),
                        )
                    }
                }
                drawLine(Color(0xFFE05252), Offset(2f, this.size.height - 2f), Offset(this.size.width - 2f, 2f), strokeWidth = 1.6f)
            } else {
                drawRect(color = parsed)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColorPickerDialog(
    title: String,
    initialValue: String,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialColor = remember(initialValue) { parseHexColorOrNull(initialValue) ?: Color(0xFF38BDF8) }
    val initialHsv = remember(initialColor) { colorToHsv(initialColor) }
    var hue by remember(initialValue) { mutableFloatStateOf(initialHsv[0]) }
    var sat by remember(initialValue) { mutableFloatStateOf(initialHsv[1]) }
    var value by remember(initialValue) { mutableFloatStateOf(initialHsv[2]) }
    var hexText by remember(initialValue) {
        mutableStateOf(
            parseHexColorOrNull(initialValue)?.let { formatHexColor(it) } ?: formatHexColor(initialColor),
        )
    }

    val currentColor = hsvToColor(hue, sat, value)
    val rInt = (currentColor.red * 255f).roundToInt().coerceIn(0, 255)
    val gInt = (currentColor.green * 255f).roundToInt().coerceIn(0, 255)
    val bInt = (currentColor.blue * 255f).roundToInt().coerceIn(0, 255)
    val colors = MaterialTheme.colorScheme

    fun syncFromHsv(h: Float, s: Float, v: Float) {
        hue = h.coerceIn(0f, 360f)
        sat = s.coerceIn(0f, 1f)
        value = v.coerceIn(0f, 1f)
        hexText = formatHexColor(hsvToColor(hue, sat, value))
    }

    fun applyHexOrColor(nextHex: String) {
        hexText = nextHex
        parseHexColorOrNull(nextHex)?.let { parsed ->
            val hsv = colorToHsv(parsed)
            hue = hsv[0]
            sat = hsv[1]
            value = hsv[2]
        }
    }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 460.dp, maxHeight = 560.dp) { _, _ ->
            Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AeroHeaderWithCloseButton(
                    title = "COLOR PALETTE",
                    tag = title.take(36),
                    onDismissRequest = dismiss,
                )
                AeroDivider()
                val bodyScroll = rememberScrollState()
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp).verticalScroll(bodyScroll),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Saturation-Value 2D picker
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(168.dp)
                                .border(1.dp, colors.outlineVariant)
                                .pointerInput(Unit) {
                                    detectTapGestures { pos ->
                                        val nextS = (pos.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        val nextV = (1f - pos.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        syncFromHsv(hue, nextS, nextV)
                                    }
                                }
                                .pointerInput(Unit) {
                                    detectDragGestures { change, _ ->
                                        change.consume()
                                        val pos = change.position
                                        val nextS = (pos.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        val nextV = (1f - pos.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        syncFromHsv(hue, nextS, nextV)
                                    }
                                },
                        ) {
                            Canvas(Modifier.fillMaxSize()) {
                                val pureHue = hsvToColor(hue, 1f, 1f)
                                drawRect(Brush.horizontalGradient(listOf(Color.White, pureHue)))
                                drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                                val cx = sat * size.width
                                val cy = (1f - value) * size.height
                                drawCircle(Color.Black.copy(alpha = 0.75f), radius = 8f, center = Offset(cx, cy), style = Stroke(width = 2.6f))
                                drawCircle(Color.White, radius = 6.5f, center = Offset(cx, cy), style = Stroke(width = 2f))
                            }
                        }

                        // Hue bar
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(26.dp)
                                .border(1.dp, colors.outlineVariant)
                                .pointerInput(Unit) {
                                    detectTapGestures { pos ->
                                        val nextH = ((pos.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)) * 360f
                                        syncFromHsv(nextH, sat, value)
                                    }
                                }
                                .pointerInput(Unit) {
                                    detectDragGestures { change, _ ->
                                        change.consume()
                                        val nextH = ((change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)) * 360f
                                        syncFromHsv(nextH, sat, value)
                                    }
                                },
                        ) {
                            Canvas(Modifier.fillMaxSize()) {
                                val stops = listOf(
                                    Color(0xFFFF0000),
                                    Color(0xFFFFFF00),
                                    Color(0xFF00FF00),
                                    Color(0xFF00FFFF),
                                    Color(0xFF0000FF),
                                    Color(0xFFFF00FF),
                                    Color(0xFFFF0000),
                                )
                                drawRect(Brush.horizontalGradient(stops))
                                val hx = (hue / 360f).coerceIn(0f, 1f) * size.width
                                drawLine(Color.Black, Offset(hx, 0f), Offset(hx, size.height), strokeWidth = 4.5f)
                                drawLine(Color.White, Offset(hx, 0f), Offset(hx, size.height), strokeWidth = 2.2f)
                            }
                        }

                        // Live preview + hex input + RGB badge
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .background(currentColor)
                                    .border(1.dp, colors.primary),
                            )
                            AeroTextField(
                                value = hexText,
                                onValueChange = { applyHexOrColor(it) },
                                placeholder = "#RRGGBB",
                                modifier = Modifier.weight(1f),
                            )
                            AeroBadge(text = "RGB $rInt,$gInt,$bInt", color = colors.secondary)
                        }

                        // Preset swatches
                        Text(
                            text = readI18n("mapeditor.colorPicker.presets"),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurfaceVariant,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (preset in COLOR_PRESET_SWATCHES) {
                                val presetColor = parseHexColorOrNull(preset) ?: Color.White
                                val isSelected = hexText.trim().equals(preset, ignoreCase = true)
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .background(presetColor)
                                        .border(
                                            width = if (isSelected) 2.dp else 1.dp,
                                            color = if (isSelected) colors.primary else colors.outlineVariant,
                                        )
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) {
                                            applyHexOrColor(preset)
                                        },
                                )
                            }
                        }
                    }
                    EditorVerticalScrollbar(bodyScroll, Modifier.align(Alignment.CenterEnd))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EditorButton(
                        text = readI18n("mapeditor.common.clear"),
                        isDanger = true,
                        height = 30.dp,
                        onClick = { onApply("") },
                    )
                    Box(Modifier.weight(1f))
                    EditorButton(
                        text = readI18n("mapeditor.common.cancel"),
                        height = 30.dp,
                        onClick = dismiss,
                    )
                    EditorButton(
                        text = readI18n("mapeditor.common.apply"),
                        selected = true,
                        height = 30.dp,
                        onClick = {
                            val normalized = parseHexColorOrNull(hexText)?.let { formatHexColor(it) } ?: hexText.trim()
                            onApply(normalized)
                        },
                    )
                }
            }
        }
    }
}
