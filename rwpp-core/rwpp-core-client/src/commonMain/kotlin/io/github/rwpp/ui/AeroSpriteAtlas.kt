/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope

internal data class AeroAtlasRegion(val left: Int, val top: Int, val width: Int, val height: Int)

private const val MAX_QUADS_PER_MESH = 4096

/** Reusable indexed quads with one shared texture and per-sprite tint. */
internal class AeroAtlasBatch {
    private val meshes = arrayListOf(AeroAtlasMesh())
    private var index = 0

    fun clear() {
        for (mesh in meshes) mesh.count = 0
        index = 0
    }

    fun add(region: AeroAtlasRegion, left: Float, top: Float, width: Float, height: Float, color: Int) {
        if (meshes[index].count == MAX_QUADS_PER_MESH) {
            index++
            if (index == meshes.size) meshes += AeroAtlasMesh()
        }
        meshes[index].add(region, left, top, width, height, color)
    }

    fun finish() = meshes.forEach { it.finish() }

    fun draw(scope: DrawScope, renderer: AeroAtlasRenderer) {
        for (mesh in meshes) mesh.draw(scope, renderer)
    }
}

private class AeroAtlasMesh {
    private var capacity = 16
    var count = 0
    private var positions = FloatArray(capacity * 8)
    private var texCoords = FloatArray(capacity * 8)
    private var colors = IntArray(capacity * 4)
    private var indices = indices(capacity)

    fun draw(scope: DrawScope, renderer: AeroAtlasRenderer) {
        if (count > 0) renderer.draw(scope, positions, texCoords, colors, indices, count)
    }

    fun finish() {
        positions.fill(0f, count * 8)
    }

    private fun indices(capacity: Int) = ShortArray(capacity * 6).apply {
        for (quad in 0 until capacity) {
            val vertex = quad * 4
            val index = quad * 6
            this[index] = vertex.toShort()
            this[index + 1] = (vertex + 1).toShort()
            this[index + 2] = (vertex + 2).toShort()
            this[index + 3] = vertex.toShort()
            this[index + 4] = (vertex + 2).toShort()
            this[index + 5] = (vertex + 3).toShort()
        }
    }

    fun add(region: AeroAtlasRegion, left: Float, top: Float, width: Float, height: Float, color: Int) {
        if (count == capacity) {
            capacity *= 2
            positions = positions.copyOf(capacity * 8)
            texCoords = texCoords.copyOf(capacity * 8)
            colors = colors.copyOf(capacity * 4)
            indices = indices(capacity)
        }
        quad(positions, count * 8, left, top, left + width, top + height)
        quad(texCoords, count * 8, region.left.toFloat(), region.top.toFloat(),
            (region.left + region.width).toFloat(), (region.top + region.height).toFloat())
        colors.fill(color, count * 4, (count + 1) * 4)
        count++
    }

    private fun quad(array: FloatArray, index: Int, left: Float, top: Float, right: Float, bottom: Float) {
        array[index] = left
        array[index + 1] = top
        array[index + 2] = right
        array[index + 3] = top
        array[index + 4] = right
        array[index + 5] = bottom
        array[index + 6] = left
        array[index + 7] = bottom
    }
}

internal expect class AeroAtlasRenderer(bitmap: ImageBitmap) {
    fun draw(
        scope: DrawScope,
        positions: FloatArray,
        texCoords: FloatArray,
        colors: IntArray,
        indices: ShortArray,
        quads: Int,
    )
}

