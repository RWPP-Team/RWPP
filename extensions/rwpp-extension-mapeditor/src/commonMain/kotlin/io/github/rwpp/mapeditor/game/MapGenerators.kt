/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.game

import io.github.rwpp.mapeditor.editor.AutoTileEdgeStyle
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

enum class PngMapMode(val key: String) {
    PALETTE_MATCH("palette"),
    HEIGHTMAP("heightmap"),
}

data class PngMapConfig(
    val mode: PngMapMode = PngMapMode.PALETTE_MATCH,
    val waterLevel: Float = 0.30f,
    val sandLevel: Float = 0.40f,
    val grassLevel: Float = 0.68f,
    val stoneLevel: Float = 0.82f,
    val smoothIterations: Int = 1,
    val symmetry: SymmetryMode = SymmetryMode.NONE,
    val edgeStyle: AutoTileEdgeStyle = AutoTileEdgeStyle.FLAT,
    val applyAutoTile: Boolean = true,
)

enum class ProceduralBiome(val key: String) {
    TEMPERATE("temperate"),
    DESERT("desert"),
    ARCTIC("arctic"),
    VOLCANIC("volcanic"),
    ARCHIPELAGO("archipelago"),
}

/** Mindustry-inspired configurable procedural terrain generation parameters & filter stack. */
data class ProceduralConfig(
    val seed: Long = 1337L,
    val biome: ProceduralBiome = ProceduralBiome.TEMPERATE,
    val noiseScale: Float = 0.055f,
    val octaves: Int = 4,
    val persistence: Float = 0.52f,
    val waterLevel: Float = 0.34f,
    val highlandLevel: Float = 0.72f,
    val enableIslandFalloff: Boolean = false,
    val islandStrength: Float = 0.45f,
    val enableRivers: Boolean = true,
    val riverFrequency: Float = 0.035f,
    val riverWidth: Float = 0.055f,
    val smoothIterations: Int = 2,
    val symmetry: SymmetryMode = SymmetryMode.NONE,
    val edgeStyle: AutoTileEdgeStyle = AutoTileEdgeStyle.FLAT,
    val applyAutoTile: Boolean = true,
    val scatterTrees: Boolean = true,
    val treeDensity: Float = 0.14f,
    val scatterResources: Boolean = true,
    val resourcePairs: Int = 6,
)

data class GeneratedMapResult(
    val width: Int,
    val height: Int,
    val terrainGrid: Array<String>,
    val treeCells: List<Pair<Int, Int>> = emptyList(),
    val resourceCells: List<Pair<Int, Int>> = emptyList(),
)

/**
 * Procedural terrain generator (Mindustry-inspired FBM + ridged river + falloff + cellular smooth
 * + symmetry pipeline) and PNG image-to-terrain generator.
 */
object MapGenerators {
    private val paletteTargets = listOf(
        "deepwater", "water", "shallowwater", "sand", "longgrass", "dirt", "stone", "mountain", "snow", "ice", "lava",
    ).mapNotNull { id -> AutoTileEngine.terrainById(id) }

    /** Generates a terrain grid from any decoded PNG [raster] via color-palette matching or luminance heightmap. */
    fun generateFromPng(
        raster: TileRaster,
        width: Int,
        height: Int,
        config: PngMapConfig,
    ): GeneratedMapResult {
        val grid = Array(width * height) { "longgrass" }
        for (y in 0 until height) {
            val sy = ((y.toDouble() + 0.5) * raster.height / height).toInt().coerceIn(0, raster.height - 1)
            for (x in 0 until width) {
                val sx = ((x.toDouble() + 0.5) * raster.width / width).toInt().coerceIn(0, raster.width - 1)
                val argb = raster.pixels[sy * raster.width + sx]
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF
                grid[y * width + x] = when (config.mode) {
                    PngMapMode.PALETTE_MATCH -> nearestTerrainColor(r, g, b)
                    PngMapMode.HEIGHTMAP -> {
                        val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                        when {
                            lum < config.waterLevel * 0.55f -> "deepwater"
                            lum < config.waterLevel * 0.80f -> "water"
                            lum < config.waterLevel -> "shallowwater"
                            lum < config.sandLevel -> "sand"
                            lum < config.grassLevel -> "longgrass"
                            lum < config.stoneLevel -> "stone"
                            lum < 0.92f -> "mountain"
                            else -> "snow"
                        }
                    }
                }
            }
        }
        applySymmetry(grid, width, height, config.symmetry)
        cellularSmooth(grid, width, height, config.smoothIterations)
        applySymmetry(grid, width, height, config.symmetry)
        return GeneratedMapResult(width, height, grid)
    }

    /** Generates a procedural terrain map through the Mindustry-style noise/filter pipeline. */
    fun generateProcedural(width: Int, height: Int, config: ProceduralConfig): GeneratedMapResult {
        val grid = Array(width * height) { "longgrass" }
        val noiseElev = ValueNoise2D(config.seed)
        val noiseMoist = ValueNoise2D(config.seed xor 0x5A17C3E1L)
        val noiseRiver = ValueNoise2D(config.seed xor 0x1F2E3D4CL)

        val scale = config.noiseScale.coerceIn(0.01f, 0.25f)
        val octaves = config.octaves.coerceIn(1, 7)
        val persistence = config.persistence.coerceIn(0.2f, 0.85f)
        val cx = width / 2.0
        val cy = height / 2.0
        val maxDist = hypot(cx, cy).coerceAtLeast(1.0)

        for (y in 0 until height) for (x in 0 until width) {
            var elev = noiseElev.fbm(x * scale.toDouble(), y * scale.toDouble(), octaves, persistence.toDouble()).toFloat()
            val moist = noiseMoist.fbm(x * scale * 0.85, y * scale * 0.85, 3, 0.5).toFloat()

            if (config.enableIslandFalloff) {
                val dist = (hypot(x - cx, y - cy) / maxDist).toFloat().coerceIn(0f, 1f)
                elev = (elev - dist.pow(1.7f) * config.islandStrength).coerceIn(0f, 1f)
            } else if (config.biome == ProceduralBiome.ARCHIPELAGO) {
                val dist = (hypot(x - cx, y - cy) / maxDist).toFloat().coerceIn(0f, 1f)
                elev = (elev - dist * 0.28f).coerceIn(0f, 1f)
            }

            var terrain = classifyBiome(config.biome, elev, moist, config.waterLevel, config.highlandLevel)

            if (config.enableRivers && elev >= config.waterLevel && elev < config.highlandLevel + 0.08f) {
                val rn = noiseRiver.fbm(x * config.riverFrequency.toDouble(), y * config.riverFrequency.toDouble(), 3, 0.5)
                val ridge = abs(rn * 2.0 - 1.0).toFloat()
                if (ridge < config.riverWidth) {
                    terrain = when (config.biome) {
                        ProceduralBiome.VOLCANIC -> "lava"
                        ProceduralBiome.ARCTIC -> "ice"
                        else -> if (ridge < config.riverWidth * 0.45f) "water" else "shallowwater"
                    }
                }
            }
            grid[y * width + x] = terrain
        }

        applySymmetry(grid, width, height, config.symmetry)
        cellularSmooth(grid, width, height, config.smoothIterations)
        applySymmetry(grid, width, height, config.symmetry)

        // Scatter resource pools (full 3x3 misc.tsx pools) & single-tile transparent tree units symmetrically on flat land.
        val rng = Random(config.seed xor 0x7777L)
        val trees = ArrayList<Pair<Int, Int>>()
        val resources = ArrayList<Pair<Int, Int>>()
        val landSet = setOf("longgrass", "shortgrass", "dirt", "sand", "snow", "dust")

        fun hasFlatLandPatch(cx: Int, cy: Int, margin: Int): Boolean {
            if (cx - margin < 1 || cy - margin < 1 || cx + margin >= width - 1 || cy + margin >= height - 1) return false
            val centerTerrain = grid[cy * width + cx]
            if (centerTerrain !in landSet) return false
            for (dy in -margin..margin) for (dx in -margin..margin) {
                if (grid[(cy + dy) * width + (cx + dx)] !in landSet) return false
            }
            return true
        }

        // Place 3x3 resource pools first so trees never collide with any pool's 3x3 footprint.
        if (config.scatterResources && config.resourcePairs > 0) {
            var placed = 0
            var attempts = 0
            while (placed < config.resourcePairs && attempts++ < config.resourcePairs * 50) {
                val x = rng.nextInt(4, max(5, width - 4))
                val y = rng.nextInt(4, max(5, height - 4))
                if (!hasFlatLandPatch(x, y, margin = 2)) continue
                if (resources.any { (rx, ry) -> abs(rx - x) <= 5 && abs(ry - y) <= 5 }) continue
                val expanded = SymmetryOps.expandTile(x, y, width, height, config.symmetry)
                val nonOverlapping = expanded.indices.all { i ->
                    (i + 1 until expanded.size).all { j ->
                        abs(expanded[i].first - expanded[j].first) >= 4 || abs(expanded[i].second - expanded[j].second) >= 4
                    }
                }
                if (nonOverlapping && expanded.all { (sx, sy) -> hasFlatLandPatch(sx, sy, margin = 2) }) {
                    resources += expanded
                    placed++
                }
            }
        }

        val reservedByPools = HashSet<Long>(resources.size * 16)
        for ((rx, ry) in resources) {
            for (dy in -2..2) for (dx in -2..2) {
                reservedByPools += ((rx + dx).toLong() shl 32) or ((ry + dy).toLong() and 0xFFFFFFFFL)
            }
        }

        if (config.scatterTrees && config.treeDensity > 0f && config.biome != ProceduralBiome.VOLCANIC) {
            val treeNoise = ValueNoise2D(config.seed xor 0x33339999L)
            for (y in 2 until height - 2) for (x in 2 until width - 2) {
                val t = grid[y * width + x]
                if (t !in landSet || t == "sand") continue
                if (!hasFlatLandPatch(x, y, margin = 1)) continue
                val n = treeNoise.fbm(x * 0.14, y * 0.14, 2, 0.5).toFloat()
                if (n > 0.58f && rng.nextFloat() < config.treeDensity) {
                    for ((sx, sy) in SymmetryOps.expandTile(x, y, width, height, config.symmetry)) {
                        val key = (sx.toLong() shl 32) or (sy.toLong() and 0xFFFFFFFFL)
                        if (key !in reservedByPools && hasFlatLandPatch(sx, sy, margin = 1)) trees += sx to sy
                    }
                }
            }
        }

        return GeneratedMapResult(width, height, grid, trees.distinct(), resources.distinct())
    }

    /** Renders a fast ARGB preview bitmap for any generated terrain grid. */
    fun renderPreviewArgb(result: GeneratedMapResult): IntArray {
        val pixels = IntArray(result.width * result.height)
        for (i in result.terrainGrid.indices) {
            val argb = AutoTileEngine.terrainById(result.terrainGrid[i])?.swatchArgb ?: 0xFF404040
            pixels[i] = argb.toInt()
        }
        for ((x, y) in result.treeCells) {
            if (x in 0 until result.width && y in 0 until result.height) {
                pixels[y * result.width + x] = 0xFF1F4D21.toInt()
            }
        }
        for ((x, y) in result.resourceCells) {
            if (x in 0 until result.width && y in 0 until result.height) {
                pixels[y * result.width + x] = 0xFFFFE040.toInt()
            }
        }
        return pixels
    }

    private fun classifyBiome(
        biome: ProceduralBiome,
        elev: Float,
        moist: Float,
        waterLevel: Float,
        highlandLevel: Float,
    ): String = when (biome) {
        ProceduralBiome.TEMPERATE -> when {
            elev < waterLevel * 0.45f -> "deepwater"
            elev < waterLevel * 0.72f -> "water"
            elev < waterLevel -> "shallowwater"
            elev < waterLevel + 0.08f -> "sand"
            elev < highlandLevel -> "longgrass"
            else -> "stone"
        }
        ProceduralBiome.DESERT -> when {
            elev < waterLevel * 0.55f -> "water"
            elev < waterLevel -> "shallowwater"
            elev < highlandLevel -> if (moist > 0.65f) "dirt" else "sand"
            else -> "mountain"
        }
        ProceduralBiome.ARCTIC -> when {
            elev < waterLevel * 0.50f -> "deepwater"
            elev < waterLevel -> "shallowwater"
            elev < waterLevel + 0.09f -> "ice"
            elev < highlandLevel -> "snow"
            else -> "stone"
        }
        ProceduralBiome.VOLCANIC -> when {
            elev < waterLevel -> "lava"
            elev < highlandLevel -> "stone"
            else -> "mountain"
        }
        ProceduralBiome.ARCHIPELAGO -> when {
            elev < waterLevel * 0.55f -> "deepwater"
            elev < waterLevel * 0.84f -> "water"
            elev < waterLevel + 0.07f -> "shallowwater"
            elev < waterLevel + 0.15f -> "sand"
            else -> "longgrass"
        }
    }

    private fun nearestTerrainColor(r: Int, g: Int, b: Int): String {
        var best = "longgrass"
        var bestDist = Long.MAX_VALUE
        for (t in paletteTargets) {
            val tr = ((t.swatchArgb ushr 16) and 0xFF).toInt()
            val tg = ((t.swatchArgb ushr 8) and 0xFF).toInt()
            val tb = (t.swatchArgb and 0xFF).toInt()
            val dr = (r - tr).toLong()
            val dg = (g - tg).toLong()
            val db = (b - tb).toLong()
            val dist = dr * dr * 2 + dg * dg * 4 + db * db * 3
            if (dist < bestDist) {
                bestDist = dist
                best = t.id
            }
        }
        return best
    }

    private fun cellularSmooth(grid: Array<String>, w: Int, h: Int, iterations: Int) {
        if (iterations <= 0) return
        val next = grid.copyOf()
        val counts = HashMap<String, Int>(8)
        repeat(iterations.coerceIn(1, 6)) {
            for (y in 0 until h) for (x in 0 until w) {
                counts.clear()
                var best = grid[y * w + x]
                var bestCount = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = (x + dx).coerceIn(0, w - 1)
                    val ny = (y + dy).coerceIn(0, h - 1)
                    val t = grid[ny * w + nx]
                    val c = (counts[t] ?: 0) + if (dx == 0 && dy == 0) 2 else 1
                    counts[t] = c
                    if (c > bestCount) { bestCount = c; best = t }
                }
                next[y * w + x] = best
            }
            next.copyInto(grid)
        }
    }

    private fun applySymmetry(grid: Array<String>, w: Int, h: Int, mode: SymmetryMode) {
        when (mode) {
            SymmetryMode.NONE -> return
            SymmetryMode.MIRROR_X -> {
                val half = w / 2
                for (y in 0 until h) for (x in 0 until half) {
                    grid[y * w + (w - 1 - x)] = grid[y * w + x]
                }
            }
            SymmetryMode.MIRROR_Y -> {
                val half = h / 2
                for (y in 0 until half) for (x in 0 until w) {
                    grid[(h - 1 - y) * w + x] = grid[y * w + x]
                }
            }
            SymmetryMode.MIRROR_XY -> {
                val hx = w / 2
                val hy = h / 2
                for (y in 0 until hy) for (x in 0 until hx) {
                    val v = grid[y * w + x]
                    grid[y * w + (w - 1 - x)] = v
                    grid[(h - 1 - y) * w + x] = v
                    grid[(h - 1 - y) * w + (w - 1 - x)] = v
                }
            }
            SymmetryMode.ROTATE_180 -> {
                val half = h / 2
                for (y in 0 until half) for (x in 0 until w) {
                    grid[(h - 1 - y) * w + (w - 1 - x)] = grid[y * w + x]
                }
                if (h % 2 == 1) {
                    val midY = half
                    for (x in 0 until w / 2) {
                        grid[midY * w + (w - 1 - x)] = grid[midY * w + x]
                    }
                }
            }
        }
    }
}

/** Deterministic 2D gradient/value fractal Brownian motion noise for procedural map generation. */
private class ValueNoise2D(private val seed: Long) {
    private fun hash(ix: Int, iy: Int): Double {
        var h = seed xor (ix.toLong() * 374761393L) xor (iy.toLong() * 668265263L)
        h = (h xor (h ushr 13)) * 1274126177L
        h = h xor (h ushr 16)
        return ((h and 0xFFFFFFL).toDouble()) / 0xFFFFFF.toDouble()
    }

    private fun sample(x: Double, y: Double): Double {
        val ix = floor(x).toInt()
        val iy = floor(y).toInt()
        val fx = x - ix
        val fy = y - iy
        val ux = fx * fx * (3.0 - 2.0 * fx)
        val uy = fy * fy * (3.0 - 2.0 * fy)
        val a = hash(ix, iy)
        val b = hash(ix + 1, iy)
        val c = hash(ix, iy + 1)
        val d = hash(ix + 1, iy + 1)
        val top = a + (b - a) * ux
        val bot = c + (d - c) * ux
        return top + (bot - top) * uy
    }

    fun fbm(x: Double, y: Double, octaves: Int, persistence: Double): Double {
        var sum = 0.0
        var amp = 1.0
        var freq = 1.0
        var norm = 0.0
        repeat(octaves) {
            sum += sample(x * freq, y * freq) * amp
            norm += amp
            amp *= persistence
            freq *= 2.0
        }
        return if (norm > 0.0) sum / norm else 0.5
    }
}
