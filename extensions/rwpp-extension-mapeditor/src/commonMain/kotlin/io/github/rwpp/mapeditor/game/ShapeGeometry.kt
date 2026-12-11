/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.game

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class ShapeKind(val key: String) {
    RECT_FILLED("rectFilled"),
    RECT_HOLLOW("rectHollow"),
    ELLIPSE_FILLED("ellipseFilled"),
    ELLIPSE_HOLLOW("ellipseHollow"),
    LINE("line"),
    DIAMOND("diamond"),
}

enum class SymmetryMode(val key: String) {
    NONE("none"),
    MIRROR_X("mirrorX"),
    MIRROR_Y("mirrorY"),
    MIRROR_XY("mirrorXY"),
    ROTATE_180("rotate180"),
}

enum class HalfMirrorMode(val key: String) {
    LEFT_TO_RIGHT("leftToRight"),
    TOP_TO_BOTTOM("topToBottom"),
    TOP_LEFT_QUAD("topLeftQuad"),
    ROTATE_180_HALF("rotate180Half"),
}

/** Rasterizes interactive geometric shapes onto tile coordinates. */
object ShapeGeometry {
    fun cells(kind: ShapeKind, x0: Int, y0: Int, x1: Int, y1: Int): List<Pair<Int, Int>> {
        val left = min(x0, x1)
        val right = max(x0, x1)
        val top = min(y0, y1)
        val bottom = max(y0, y1)
        return when (kind) {
            ShapeKind.RECT_FILLED -> buildList((right - left + 1) * (bottom - top + 1)) {
                for (y in top..bottom) for (x in left..right) add(x to y)
            }
            ShapeKind.RECT_HOLLOW -> buildList {
                for (y in top..bottom) for (x in left..right) {
                    if (x == left || x == right || y == top || y == bottom) add(x to y)
                }
            }
            ShapeKind.LINE -> lineCells(x0, y0, x1, y1)
            ShapeKind.ELLIPSE_FILLED -> ellipseCells(left, top, right, bottom, hollow = false)
            ShapeKind.ELLIPSE_HOLLOW -> ellipseCells(left, top, right, bottom, hollow = true)
            ShapeKind.DIAMOND -> diamondCells(left, top, right, bottom)
        }
    }

    private fun lineCells(x0: Int, y0: Int, x1: Int, y1: Int): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var x = x0; var y = y0
        val dx = abs(x1 - x0); val dy = -abs(y1 - y0)
        val sx = if (x0 < x1) 1 else -1; val sy = if (y0 < y1) 1 else -1
        var err = dx + dy
        while (true) {
            out += x to y
            if (x == x1 && y == y1) break
            val e2 = 2 * err
            if (e2 >= dy) { err += dy; x += sx }
            if (e2 <= dx) { err += dx; y += sy }
        }
        return out
    }

    private fun ellipseCells(left: Int, top: Int, right: Int, bottom: Int, hollow: Boolean): List<Pair<Int, Int>> {
        val cx = (left + right) / 2.0
        val cy = (top + bottom) / 2.0
        val rx = max(0.5, (right - left) / 2.0 + 0.35)
        val ry = max(0.5, (bottom - top) / 2.0 + 0.35)
        val innerRx = max(0.0, rx - 1.15)
        val innerRy = max(0.0, ry - 1.15)
        val out = ArrayList<Pair<Int, Int>>()
        for (y in top..bottom) for (x in left..right) {
            val dx = (x - cx) / rx
            val dy = (y - cy) / ry
            if (dx * dx + dy * dy <= 1.0) {
                if (!hollow || innerRx <= 0.0 || innerRy <= 0.0) {
                    out += x to y
                } else {
                    val idx = (x - cx) / innerRx
                    val idy = (y - cy) / innerRy
                    if (idx * idx + idy * idy > 1.0) out += x to y
                }
            }
        }
        return out
    }

    private fun diamondCells(left: Int, top: Int, right: Int, bottom: Int): List<Pair<Int, Int>> {
        val cx = (left + right) / 2.0
        val cy = (top + bottom) / 2.0
        val rx = max(0.5, (right - left) / 2.0 + 0.25)
        val ry = max(0.5, (bottom - top) / 2.0 + 0.25)
        val out = ArrayList<Pair<Int, Int>>()
        for (y in top..bottom) for (x in left..right) {
            if (abs(x - cx) / rx + abs(y - cy) / ry <= 1.0) out += x to y
        }
        return out
    }
}

/** Expands tile & world coordinates across active live-symmetry axes. */
object SymmetryOps {
    fun expandTile(x: Int, y: Int, width: Int, height: Int, mode: SymmetryMode): List<Pair<Int, Int>> {
        if (mode == SymmetryMode.NONE) return listOf(x to y)
        val mx = width - 1 - x
        val my = height - 1 - y
        val set = LinkedHashSet<Pair<Int, Int>>(4)
        set += x to y
        when (mode) {
            SymmetryMode.NONE -> Unit
            SymmetryMode.MIRROR_X -> set += mx to y
            SymmetryMode.MIRROR_Y -> set += x to my
            SymmetryMode.MIRROR_XY -> {
                set += mx to y
                set += x to my
                set += mx to my
            }
            SymmetryMode.ROTATE_180 -> set += mx to my
        }
        return set.toList()
    }

    fun expandWorld(
        x: Double,
        y: Double,
        objW: Double,
        objH: Double,
        mapPxW: Double,
        mapPxH: Double,
        mode: SymmetryMode,
    ): List<Pair<Double, Double>> {
        if (mode == SymmetryMode.NONE) return listOf(x to y)
        val mx = (mapPxW - objW - x).coerceIn(0.0, max(0.0, mapPxW - objW))
        val my = (mapPxH - objH - y).coerceIn(0.0, max(0.0, mapPxH - objH))
        val out = LinkedHashSet<Pair<Double, Double>>(4)
        out += x to y
        when (mode) {
            SymmetryMode.NONE -> Unit
            SymmetryMode.MIRROR_X -> out += mx to y
            SymmetryMode.MIRROR_Y -> out += x to my
            SymmetryMode.MIRROR_XY -> {
                out += mx to y
                out += x to my
                out += mx to my
            }
            SymmetryMode.ROTATE_180 -> out += mx to my
        }
        return out.toList()
    }
}
