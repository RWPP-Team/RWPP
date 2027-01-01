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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.api.ui.aero.AeroBadge
import io.github.rwpp.api.ui.aero.AeroDivider
import io.github.rwpp.api.ui.aero.AeroHeaderWithCloseButton
import io.github.rwpp.api.ui.aero.AeroSlider
import io.github.rwpp.api.ui.aero.AeroTabRow
import io.github.rwpp.api.ui.aero.AeroTextField
import io.github.rwpp.api.ui.aero.AeroToggleTile
import io.github.rwpp.api.ui.aero.AnimatedDialog
import io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle
import io.github.rwpp.mapeditor.editor.EditorState
import io.github.rwpp.mapeditor.game.HalfMirrorMode
import io.github.rwpp.mapeditor.game.MapGenerators
import io.github.rwpp.mapeditor.game.PngMapConfig
import io.github.rwpp.mapeditor.game.PngMapMode
import io.github.rwpp.mapeditor.game.ProceduralBiome
import io.github.rwpp.mapeditor.game.ProceduralConfig
import io.github.rwpp.mapeditor.game.SymmetryMode
import io.github.rwpp.mapeditor.game.TileRaster
import io.github.rwpp.mapeditor.game.TilesetImageLoader
import io.github.rwpp.mapeditor.platform.chooseFileToOpen
import io.github.rwpp.mapeditor.platform.imageBitmapFromArgb
import io.github.rwpp.mapeditor.platform.isAndroidPlatform
import io.github.rwpp.mapeditor.platform.releaseImportedFile
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Special map-making tools dialog:
 * 1. Mindustry-style procedural terrain generator (seeded FBM + rivers + island falloff + symmetry + trees/resources).
 * 2. PNG image-to-terrain generator (color-palette matching or luminance heightmap).
 * 3. Whole-map flip, rotate, half-map PvP mirroring, and whole-map auto-tile transition repair.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpecialToolsDialog(
    state: EditorState,
    onDismiss: () -> Unit,
) {
    val map = state.map ?: return
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()

    var activeTab by remember { mutableIntStateOf(0) }
    var procConfig by remember { mutableStateOf(ProceduralConfig()) }
    var seedText by remember { mutableStateOf(procConfig.seed.toString()) }

    var pngFileName by remember { mutableStateOf<String?>(null) }
    var pngRaster by remember { mutableStateOf<TileRaster?>(null) }
    var pngError by remember { mutableStateOf<String?>(null) }
    var pngConfig by remember { mutableStateOf(PngMapConfig()) }

    var transformFlipFlags by remember { mutableStateOf(true) }
    var repairEdgeStyle by remember { mutableStateOf(state.autoTileEdgeStyle) }

    val previewW = map.width.coerceIn(16, 128)
    val previewH = map.height.coerceIn(16, 128)

    val procPreview: ImageBitmap = remember(procConfig, previewW, previewH) {
        val result = MapGenerators.generateProcedural(previewW, previewH, procConfig)
        imageBitmapFromArgb(result.width, result.height, MapGenerators.renderPreviewArgb(result))
    }

    val pngPreview: ImageBitmap? = remember(pngRaster, pngConfig, previewW, previewH) {
        val raster = pngRaster ?: return@remember null
        val result = MapGenerators.generateFromPng(raster, previewW, previewH, pngConfig)
        imageBitmapFromArgb(result.width, result.height, MapGenerators.renderPreviewArgb(result))
    }

    AnimatedDialog(onDismissRequest = onDismiss) { dismiss ->
        ResponsiveDialogPanel(maxWidth = 740.dp, maxHeight = 600.dp) { panelWidth, panelHeight ->
            val compact = panelHeight < 470.dp
            val wide = panelWidth >= 560.dp
            Column(
                modifier = Modifier.fillMaxSize().padding(if (compact) 10.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
            ) {
                AeroHeaderWithCloseButton(
                    title = "SPECIAL TOOLS",
                    tag = "GENERATE · PNG · TRANSFORM",
                    onDismissRequest = dismiss,
                )
                AeroTabRow(
                    selectedTabIndex = activeTab,
                    tabs = listOf(
                        readI18n("mapeditor.special.tab.procedural"),
                        readI18n("mapeditor.special.tab.png"),
                        readI18n("mapeditor.special.tab.transform"),
                    ),
                    onTabSelected = { activeTab = it },
                    modifier = Modifier.fillMaxWidth(),
                )
                AeroDivider()

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (activeTab) {
                        0 -> ProceduralGeneratorTab(
                            mapW = map.width,
                            mapH = map.height,
                            wide = wide,
                            config = procConfig,
                            seedText = seedText,
                            preview = procPreview,
                            onSeedTextChange = { text ->
                                seedText = text
                                text.toLongOrNull()?.let { procConfig = procConfig.copy(seed = it) }
                            },
                            onRandomSeed = {
                                val next = Random.nextLong(1, 9_999_999L)
                                seedText = next.toString()
                                procConfig = procConfig.copy(seed = next)
                            },
                            onConfigChange = { procConfig = it },
                            onApply = {
                                val full = MapGenerators.generateProcedural(map.width, map.height, procConfig)
                                state.applyGeneratedMap(full, procConfig.edgeStyle, procConfig.applyAutoTile)
                                dismiss()
                            },
                        )

                        1 -> PngGeneratorTab(
                            mapW = map.width,
                            mapH = map.height,
                            wide = wide,
                            fileName = pngFileName,
                            error = pngError,
                            config = pngConfig,
                            preview = pngPreview,
                            onPickPng = {
                                scope.launch {
                                    try {
                                        val chosen = chooseFileToOpen(
                                            readI18n("mapeditor.special.png.pickTitle"),
                                            state.file?.parentFile ?: state.services.gameRoot,
                                            listOf("png"),
                                        ) ?: return@launch
                                        try {
                                            val bytes = withContext(Dispatchers.IO) { chosen.readBytes() }
                                            val decoded = withContext(Dispatchers.IO) { TilesetImageLoader.decode(bytes) }
                                            if (decoded == null) {
                                                pngError = readI18n("mapeditor.status.imageInvalid")
                                                pngRaster = null
                                            } else {
                                                pngError = null
                                                pngFileName = chosen.name
                                                pngRaster = decoded
                                            }
                                        } finally {
                                            if (isAndroidPlatform()) releaseImportedFile(chosen)
                                        }
                                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        pngError = readI18n("mapeditor.error.generic", failure.message.orEmpty())
                                        pngRaster = null
                                        pngFileName = null
                                    }
                                }
                            },
                            onConfigChange = { pngConfig = it },
                            onApply = {
                                val raster = pngRaster ?: return@PngGeneratorTab
                                val full = MapGenerators.generateFromPng(raster, map.width, map.height, pngConfig)
                                state.applyGeneratedMap(full, pngConfig.edgeStyle, pngConfig.applyAutoTile)
                                dismiss()
                            },
                        )

                        else -> TransformTab(
                            flipFlags = transformFlipFlags,
                            onFlipFlagsChange = { transformFlipFlags = it },
                            edgeStyle = repairEdgeStyle,
                            onEdgeStyleChange = { repairEdgeStyle = it },
                            onFlipH = { state.flipMapHorizontal(transformFlipFlags); dismiss() },
                            onFlipV = { state.flipMapVertical(transformFlipFlags); dismiss() },
                            onRotate180 = { state.rotateMap180(transformFlipFlags); dismiss() },
                            onHalfMirror = { mode -> state.mirrorHalfMap(mode, transformFlipFlags); dismiss() },
                            onAutoTileWholeMap = { state.autoTileEntireMap(repairEdgeStyle); dismiss() },
                            colors = colors,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProceduralGeneratorTab(
    mapW: Int,
    mapH: Int,
    wide: Boolean,
    config: ProceduralConfig,
    seedText: String,
    preview: ImageBitmap,
    onSeedTextChange: (String) -> Unit,
    onRandomSeed: () -> Unit,
    onConfigChange: (ProceduralConfig) -> Unit,
    onApply: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()

    val controls: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(readI18n("mapeditor.special.proc.biome"), fontSize = 11.sp, color = colors.primary, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (biome in ProceduralBiome.entries) {
                    EditorButton(
                        text = readI18n("mapeditor.special.biome.${biome.key}"),
                        selected = config.biome == biome,
                        height = 26.dp,
                        onClick = { onConfigChange(config.copy(biome = biome)) },
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                Text(
                    text = readI18n("mapeditor.special.proc.seed"),
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 11.dp),
                )
                AeroTextField(
                    value = seedText,
                    onValueChange = onSeedTextChange,
                    placeholder = "1337",
                    typeInOnlyInteger = true,
                    modifier = Modifier.weight(1f),
                )
                EditorButton(text = readI18n("mapeditor.special.proc.randomSeed"), height = 38.dp, onClick = onRandomSeed)
            }

            LabeledSlider(
                label = readI18n("mapeditor.special.proc.scale"),
                valueText = "${(config.noiseScale * 1000).roundToInt()}",
                value = config.noiseScale,
                range = 0.015f..0.16f,
                onValueChange = { onConfigChange(config.copy(noiseScale = it)) },
            )
            LabeledSlider(
                label = readI18n("mapeditor.special.proc.octaves"),
                valueText = "${config.octaves}",
                value = config.octaves.toFloat(),
                range = 1f..6f,
                onValueChange = { onConfigChange(config.copy(octaves = it.roundToInt().coerceIn(1, 6))) },
            )
            LabeledSlider(
                label = readI18n("mapeditor.special.proc.waterLevel"),
                valueText = "${(config.waterLevel * 100).roundToInt()}%",
                value = config.waterLevel,
                range = 0.05f..0.75f,
                onValueChange = { onConfigChange(config.copy(waterLevel = it)) },
            )
            LabeledSlider(
                label = readI18n("mapeditor.special.proc.highlandLevel"),
                valueText = "${(config.highlandLevel * 100).roundToInt()}%",
                value = config.highlandLevel,
                range = 0.45f..0.95f,
                onValueChange = { onConfigChange(config.copy(highlandLevel = it)) },
            )
            LabeledSlider(
                label = readI18n("mapeditor.special.proc.smooth"),
                valueText = "${config.smoothIterations}",
                value = config.smoothIterations.toFloat(),
                range = 0f..5f,
                onValueChange = { onConfigChange(config.copy(smoothIterations = it.roundToInt().coerceIn(0, 5))) },
            )

            Text(readI18n("mapeditor.symmetry.label"), fontSize = 11.sp, color = colors.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (sym in SymmetryMode.entries) {
                    EditorButton(
                        text = readI18n("mapeditor.symmetry.${sym.key}"),
                        selected = config.symmetry == sym,
                        accentColor = colors.secondary,
                        height = 24.dp,
                        onClick = { onConfigChange(config.copy(symmetry = sym)) },
                    )
                }
            }

            Text(readI18n("mapeditor.special.edgeStyle"), fontSize = 11.sp, color = colors.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (style in AutoTileEdgeStyle.entries) {
                    EditorButton(
                        text = readI18n("mapeditor.autotile.edge.${style.key}"),
                        selected = config.edgeStyle == style,
                        height = 24.dp,
                        onClick = { onConfigChange(config.copy(edgeStyle = style)) },
                    )
                }
            }

            AeroToggleTile(
                label = readI18n("mapeditor.special.proc.island"),
                checked = config.enableIslandFalloff,
                onCheckedChange = { onConfigChange(config.copy(enableIslandFalloff = it)) },
                modifier = Modifier.fillMaxWidth(),
            )
            AeroToggleTile(
                label = readI18n("mapeditor.special.proc.rivers"),
                checked = config.enableRivers,
                onCheckedChange = { onConfigChange(config.copy(enableRivers = it)) },
                modifier = Modifier.fillMaxWidth(),
            )
            AeroToggleTile(
                label = readI18n("mapeditor.special.proc.trees"),
                checked = config.scatterTrees,
                onCheckedChange = { onConfigChange(config.copy(scatterTrees = it)) },
                modifier = Modifier.fillMaxWidth(),
            )
            AeroToggleTile(
                label = readI18n("mapeditor.special.proc.resources"),
                checked = config.scatterResources,
                onCheckedChange = { onConfigChange(config.copy(scatterResources = it)) },
                modifier = Modifier.fillMaxWidth(),
            )
            AeroToggleTile(
                label = readI18n("mapeditor.special.applyAutoTile"),
                checked = config.applyAutoTile,
                onCheckedChange = { onConfigChange(config.copy(applyAutoTile = it)) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    val previewCard: @Composable (Modifier) -> Unit = { mod ->
        Column(mod, verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                AeroBadge(text = "PREVIEW", color = colors.primary)
                Text("${mapW}×${mapH}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant)
            }
            PreviewBitmapBox(
                bitmap = preview,
                mapW = mapW,
                mapH = mapH,
                modifier = if (wide) {
                    Modifier.fillMaxWidth().weight(1f)
                } else {
                    Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 200.dp)
                },
            )
            EditorButton(
                text = readI18n("mapeditor.special.applyGenerate"),
                selected = true,
                accentColor = Color(0xFF39D98A),
                height = 34.dp,
                onClick = onApply,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (wide) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Column(Modifier.fillMaxSize().padding(end = 10.dp).verticalScroll(scroll)) { controls() }
                EditorVerticalScrollbar(scroll, Modifier.align(Alignment.CenterEnd))
            }
            previewCard(Modifier.width(230.dp).fillMaxHeight())
        }
    } else {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(end = 10.dp).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                previewCard(Modifier.fillMaxWidth())
                AeroDivider()
                controls()
            }
            EditorVerticalScrollbar(scroll, Modifier.align(Alignment.CenterEnd))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PngGeneratorTab(
    mapW: Int,
    mapH: Int,
    wide: Boolean,
    fileName: String?,
    error: String?,
    config: PngMapConfig,
    preview: ImageBitmap?,
    onPickPng: () -> Unit,
    onConfigChange: (PngMapConfig) -> Unit,
    onApply: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()

    val controls: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                EditorButton(
                    text = readI18n("mapeditor.special.png.pick"),
                    selected = true,
                    height = 32.dp,
                    onClick = onPickPng,
                )
                Text(
                    text = fileName ?: readI18n("mapeditor.special.png.noneSelected"),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (fileName != null) colors.primary else colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
            error?.let { Text(it, fontSize = 11.sp, color = colors.error) }
            Text(readI18n("mapeditor.special.png.hint"), fontSize = 11.sp, color = colors.onSurfaceVariant)

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (mode in PngMapMode.entries) {
                    EditorButton(
                        text = readI18n("mapeditor.special.png.mode.${mode.key}"),
                        selected = config.mode == mode,
                        height = 28.dp,
                        onClick = { onConfigChange(config.copy(mode = mode)) },
                    )
                }
            }

            if (config.mode == PngMapMode.HEIGHTMAP) {
                LabeledSlider(
                    label = readI18n("mapeditor.special.proc.waterLevel"),
                    valueText = "${(config.waterLevel * 100).roundToInt()}%",
                    value = config.waterLevel,
                    range = 0.05f..0.70f,
                    onValueChange = { onConfigChange(config.copy(waterLevel = it)) },
                )
                LabeledSlider(
                    label = readI18n("mapeditor.special.png.sandLevel"),
                    valueText = "${(config.sandLevel * 100).roundToInt()}%",
                    value = config.sandLevel,
                    range = 0.10f..0.80f,
                    onValueChange = { onConfigChange(config.copy(sandLevel = it)) },
                )
                LabeledSlider(
                    label = readI18n("mapeditor.special.png.grassLevel"),
                    valueText = "${(config.grassLevel * 100).roundToInt()}%",
                    value = config.grassLevel,
                    range = 0.30f..0.90f,
                    onValueChange = { onConfigChange(config.copy(grassLevel = it)) },
                )
                LabeledSlider(
                    label = readI18n("mapeditor.special.png.stoneLevel"),
                    valueText = "${(config.stoneLevel * 100).roundToInt()}%",
                    value = config.stoneLevel,
                    range = 0.50f..0.98f,
                    onValueChange = { onConfigChange(config.copy(stoneLevel = it)) },
                )
            }

            LabeledSlider(
                label = readI18n("mapeditor.special.proc.smooth"),
                valueText = "${config.smoothIterations}",
                value = config.smoothIterations.toFloat(),
                range = 0f..5f,
                onValueChange = { onConfigChange(config.copy(smoothIterations = it.roundToInt().coerceIn(0, 5))) },
            )

            Text(readI18n("mapeditor.symmetry.label"), fontSize = 11.sp, color = colors.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (sym in SymmetryMode.entries) {
                    EditorButton(
                        text = readI18n("mapeditor.symmetry.${sym.key}"),
                        selected = config.symmetry == sym,
                        accentColor = colors.secondary,
                        height = 24.dp,
                        onClick = { onConfigChange(config.copy(symmetry = sym)) },
                    )
                }
            }

            Text(readI18n("mapeditor.special.edgeStyle"), fontSize = 11.sp, color = colors.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (style in AutoTileEdgeStyle.entries) {
                    EditorButton(
                        text = readI18n("mapeditor.autotile.edge.${style.key}"),
                        selected = config.edgeStyle == style,
                        height = 24.dp,
                        onClick = { onConfigChange(config.copy(edgeStyle = style)) },
                    )
                }
            }

            AeroToggleTile(
                label = readI18n("mapeditor.special.applyAutoTile"),
                checked = config.applyAutoTile,
                onCheckedChange = { onConfigChange(config.copy(applyAutoTile = it)) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    val previewCard: @Composable (Modifier) -> Unit = { mod ->
        Column(mod, verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                AeroBadge(text = "PNG PREVIEW", color = colors.secondary)
                Text("${mapW}×${mapH}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant)
            }
            if (preview != null) {
                PreviewBitmapBox(
                    bitmap = preview,
                    mapW = mapW,
                    mapH = mapH,
                    modifier = if (wide) {
                        Modifier.fillMaxWidth().weight(1f)
                    } else {
                        Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 200.dp)
                    },
                )
            } else {
                Box(
                    modifier = (if (wide) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().height(120.dp))
                        .background(colors.surfaceVariant.copy(alpha = 0.25f))
                        .border(1.dp, colors.outlineVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(readI18n("mapeditor.special.png.noneSelected"), fontSize = 11.sp, color = colors.onSurfaceVariant)
                }
            }
            EditorButton(
                text = readI18n("mapeditor.special.applyGenerate"),
                enabled = preview != null,
                selected = preview != null,
                accentColor = Color(0xFF39D98A),
                height = 34.dp,
                onClick = onApply,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (wide) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Column(Modifier.fillMaxSize().padding(end = 10.dp).verticalScroll(scroll)) { controls() }
                EditorVerticalScrollbar(scroll, Modifier.align(Alignment.CenterEnd))
            }
            previewCard(Modifier.width(230.dp).fillMaxHeight())
        }
    } else {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(end = 10.dp).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                previewCard(Modifier.fillMaxWidth())
                AeroDivider()
                controls()
            }
            EditorVerticalScrollbar(scroll, Modifier.align(Alignment.CenterEnd))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransformTab(
    flipFlags: Boolean,
    onFlipFlagsChange: (Boolean) -> Unit,
    edgeStyle: AutoTileEdgeStyle,
    onEdgeStyleChange: (AutoTileEdgeStyle) -> Unit,
    onFlipH: () -> Unit,
    onFlipV: () -> Unit,
    onRotate180: () -> Unit,
    onHalfMirror: (HalfMirrorMode) -> Unit,
    onAutoTileWholeMap: () -> Unit,
    colors: androidx.compose.material3.ColorScheme,
) {
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(end = 10.dp).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AeroToggleTile(
                label = readI18n("mapeditor.special.transform.flipFlags"),
                checked = flipFlags,
                onCheckedChange = onFlipFlagsChange,
                modifier = Modifier.fillMaxWidth(),
            )

            Text(readI18n("mapeditor.special.transform.wholeMap"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = colors.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                EditorButton(text = readI18n("mapeditor.special.transform.flipH"), height = 34.dp, onClick = onFlipH)
                EditorButton(text = readI18n("mapeditor.special.transform.flipV"), height = 34.dp, onClick = onFlipV)
                EditorButton(text = readI18n("mapeditor.special.transform.rot180"), height = 34.dp, onClick = onRotate180)
            }

            AeroDivider()
            Text(readI18n("mapeditor.special.transform.halfMirror"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = colors.secondary)
            Text(readI18n("mapeditor.special.transform.halfMirrorHint"), fontSize = 11.sp, color = colors.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (mode in HalfMirrorMode.entries) {
                    EditorButton(
                        text = readI18n("mapeditor.special.mirror.${mode.key}"),
                        accentColor = colors.secondary,
                        height = 34.dp,
                        onClick = { onHalfMirror(mode) },
                    )
                }
            }

            AeroDivider()
            Text(readI18n("mapeditor.special.transform.autoTileAll"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = colors.primary)
            Text(readI18n("mapeditor.special.transform.autoTileAllHint"), fontSize = 11.sp, color = colors.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (style in AutoTileEdgeStyle.entries) {
                    EditorButton(
                        text = readI18n("mapeditor.autotile.edge.${style.key}"),
                        selected = edgeStyle == style,
                        height = 28.dp,
                        onClick = { onEdgeStyleChange(style) },
                    )
                }
                EditorButton(
                    text = readI18n("mapeditor.special.transform.runAutoTileAll"),
                    selected = true,
                    accentColor = Color(0xFF39D98A),
                    height = 34.dp,
                    onClick = onAutoTileWholeMap,
                )
            }
        }
        EditorVerticalScrollbar(scroll, Modifier.align(Alignment.CenterEnd))
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 11.sp, color = colors.onSurfaceVariant)
            Text(valueText, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.primary)
        }
        AeroSlider(value = value, onValueChange = onValueChange, valueRange = range, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun PreviewBitmapBox(bitmap: ImageBitmap, mapW: Int, mapH: Int, modifier: Modifier = Modifier) {
    val aspect = (mapW.toFloat() / mapH.coerceAtLeast(1).toFloat()).coerceIn(0.4f, 2.5f)
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val boundedHeight = maxHeight != Dp.Infinity
        val fitW = if (boundedHeight) minOf(maxWidth, maxHeight * aspect) else maxWidth
        val fitH = (fitW / aspect).let { h -> if (boundedHeight) minOf(h, maxHeight) else h }
        val finalW = (fitH * aspect).coerceAtLeast(1.dp)
        val finalH = fitH.coerceAtLeast(1.dp)
        Box(
            modifier = Modifier
                .size(width = finalW, height = finalH)
                .background(Color(0xFF0E1217))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawImage(
                    image = bitmap,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(bitmap.width, bitmap.height),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1)),
                    filterQuality = FilterQuality.None,
                )
            }
        }
    }
}
