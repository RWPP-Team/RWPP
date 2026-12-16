/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure-Kotlin helpers for the Android hardware-accelerated world lighting pipeline so all
 * resolution capping, linear mask encoding, and soft shadow baking logic is unit-testable on JVM.
 */
internal object AndroidLightingHelpers {
    const val MAX_SPRITE_MASK_LONG_EDGE = 720
    const val MAX_DISPLACEMENT_LONG_EDGE = 480
    const val MAX_TERRAIN_MASK_DIM = 512
    const val SHADOW_BAKE_PAD = 2

    /**
     * Caps the long edge of an offscreen RenderNode/Bitmap target to [maxLongEdge] while preserving
     * exact aspect ratio. Screens at or below [maxLongEdge] (e.g. 1080p) stay 100% native 1:1.
     */
    fun computeCappedSize(srcWidth: Int, srcHeight: Int, maxLongEdge: Int): Pair<Int, Int> {
        val w = srcWidth.coerceAtLeast(1)
        val h = srcHeight.coerceAtLeast(1)
        val longEdge = max(w, h)
        if (maxLongEdge <= 0 || longEdge <= maxLongEdge) return w to h
        val scale = maxLongEdge.toFloat() / longEdge.toFloat()
        val outW = (w * scale).roundToInt().coerceIn(1, w)
        val outH = (h * scale).roundToInt().coerceIn(1, h)
        return outW to outH
    }

    /**
     * Picks the highest power-of-2 sub-tile terrain mask resolution (`4`, `2`, or `1`) whose whole-map
     * dimensions fit within [maxDim] x [maxDim] so panning across the entire map never triggers a
     * synchronous terrain mask rebuild.
     */
    fun wholeMapMaskResolution(mapTilesW: Int, mapTilesH: Int, maxDim: Int = MAX_TERRAIN_MASK_DIM): Int {
        val maxTiles = max(mapTilesW, mapTilesH).coerceAtLeast(1)
        var r = terrainWaterSampleResolution(mapTilesW, mapTilesH)
        while (r > 1 && maxTiles * r > maxDim) {
            r /= 2
        }
        return r.coerceAtLeast(1)
    }

    /**
     * Encodes terrain material tags as 100% opaque ARGB (`A=255`) with straight `R=water`,
     * `G=coastDistance`, `B=cliffMarker (38 or 255)`. Because alpha is always 255 and lava is stored
     * in a separate optional `ALPHA_8` bitmap, Android hardware `FILTER_MODE_LINEAR` interpolates
     * water, coastline distance, and cliff edges smoothly with zero premultiplication corruption and
     * zero nearest-neighbor shimmer.
     */
    fun encodeLinearTerrainMaskPixel(water: Float, coast: Float, cliff: Boolean): Int {
        val r = (water.coerceIn(0f, 1f) * 255f).roundToInt()
        val g = (((coast.coerceIn(-6f, 6f) / 12f + 0.5f) * 255f).roundToInt()).coerceIn(0, 255)
        val b = if (cliff) 38 else 255
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun encodeLavaAlphaByte(lava: Float): Byte =
        (lava.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255).toByte()

    internal data class BakedShadowAlpha(
        val width: Int,
        val height: Int,
        val pad: Int,
        val alphaBytes: ByteArray,
    )

    /**
     * Pre-bakes a unit/building sprite silhouette into a compact padded `ALPHA_8` soft-penumbra
     * buffer matching the 5-tap disk kernel of [WorldShadowShaderSources]. Drawn on Android with a
     * single shared tinted `Paint` (`FILTER_MODE_LINEAR`) for zero per-unit `RuntimeShader` switches.
     */
    fun bakeSoftShadowAlpha(
        argbPixels: IntArray,
        srcWidth: Int,
        srcHeight: Int,
        isBuilding: Boolean,
        pad: Int = SHADOW_BAKE_PAD,
    ): BakedShadowAlpha {
        val w = srcWidth.coerceAtLeast(1)
        val h = srcHeight.coerceAtLeast(1)
        val source = if (isBuilding) solidBuildingShadowPixels(argbPixels, w, h) else argbPixels
        val outW = w + pad * 2
        val outH = h + pad * 2
        val out = ByteArray(outW * outH)

        fun sampleAlpha(sx: Int, sy: Int): Float {
            if (sx < 0 || sy < 0 || sx >= w || sy >= h) return 0f
            return ((source[sy * w + sx] ushr 24) and 0xFF) * (1f / 255f)
        }

        val contactWeight = if (isBuilding) 0.56f else 0.44f
        val penumbraWeight = 1f - contactWeight
        for (oy in 0 until outH) {
            val sy = oy - pad
            val row = oy * outW
            for (ox in 0 until outW) {
                val sx = ox - pad
                val c = sampleAlpha(sx, sy)
                val ring = sampleAlpha(sx + 1, sy) +
                    sampleAlpha(sx - 1, sy) +
                    sampleAlpha(sx, sy + 1) +
                    sampleAlpha(sx, sy - 1) +
                    0.5f * (
                        sampleAlpha(sx + 1, sy + 1) +
                            sampleAlpha(sx - 1, sy + 1) +
                            sampleAlpha(sx + 1, sy - 1) +
                            sampleAlpha(sx - 1, sy - 1)
                        )
                val avgRing = ring * (1f / 6f)
                val penumbra = c * 0.30f + avgRing * 0.70f
                val contact = c * 0.72f + avgRing * 0.28f
                val a = (contact * contactWeight + penumbra * penumbraWeight).coerceIn(0f, 1f)
                out[row + ox] = (a * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
        return BakedShadowAlpha(outW, outH, pad, out)
    }
}
