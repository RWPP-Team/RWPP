/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.diplomacy

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Coarse ownership grid in world units. The host derives it from building footprints and
 * broadcasts it; every client evaluates the same cells with the same pact table, so movement and
 * build checks stay deterministic without syncing individual buildings.
 *
 * Cells encode team id plus one, leaving zero in the wire array for unclaimed space.
 */
internal class TerritoryGrid(
    val cellSize: Float,
    val columns: Int,
    val rows: Int,
    private val owners: ByteArray = ByteArray(columns * rows),
) {
    init {
        require(cellSize.isFinite() && cellSize > 0f)
        require(columns in 1..4_096 && rows in 1..4_096)
        require(owners.size == columns * rows)
    }

    /** Direct backing array for hot internal read-only sweeps; callers must not mutate it. */
    internal val backingOwners: ByteArray get() = owners

    fun copy(): TerritoryGrid = TerritoryGrid(cellSize, columns, rows, owners.copyOf())

    fun ownerAt(column: Int, row: Int): Int {
        if (column !in 0 until columns || row !in 0 until rows) return -1
        return (owners[row * columns + column].toInt() and 0xFF) - 1
    }

    fun ownerAtWorld(x: Float, y: Float): Int =
        ownerAt(floor(x / cellSize).toInt(), floor(y / cellSize).toInt())

    fun cellOf(x: Float, y: Float): Pair<Int, Int> =
        floor(x / cellSize).toInt() to floor(y / cellSize).toInt()

    fun setOwner(column: Int, row: Int, owner: Int) {
        if (column !in 0 until columns || row !in 0 until rows) return
        require(owner in -1..254)
        owners[row * columns + column] = (owner + 1).toByte()
    }

    /** Marks every cell whose center is inside the world rectangle, replacing owners. */
    fun mark(rect: WorldRect, owner: Int) = markInternal(rect, owner, overwrite = true)

    /** Marks only unclaimed cells; used for the territory margin around a building core. */
    fun markIfEmpty(rect: WorldRect, owner: Int) = markInternal(rect, owner, overwrite = false)

    private fun markInternal(rect: WorldRect, owner: Int, overwrite: Boolean) {
        val inv = 1f / cellSize
        val left = max(0, floor(rect.left * inv).toInt())
        val right = min(columns - 1, floor((rect.right - 0.001f) * inv).toInt())
        val top = max(0, floor(rect.top * inv).toInt())
        val bottom = min(rows - 1, floor((rect.bottom - 0.001f) * inv).toInt())
        if (right < left || bottom < top) return
        require(owner in -1..254)
        val encoded = (owner + 1).toByte()
        val arr = owners
        val cols = columns
        if (overwrite) {
            for (row in top..bottom) {
                val base = row * cols
                for (column in left..right) arr[base + column] = encoded
            }
        } else {
            for (row in top..bottom) {
                val base = row * cols
                for (column in left..right) {
                    val idx = base + column
                    if (arr[idx].toInt() == 0) arr[idx] = encoded
                }
            }
        }
    }

    fun clear() = owners.fill(0)

    /** Checks the entire step, including a crossing whose endpoints are both outside. */
    fun blocksMovement(fromX: Float, fromY: Float, toX: Float, toY: Float, blocks: (Int) -> Boolean): Boolean {
        if (fromX == toX && fromY == toY) return false
        if (!fromX.isFinite() || !fromY.isFinite() || !toX.isFinite() || !toY.isFinite()) return false
        val fromColumn = floor(fromX / cellSize).toInt()
        val fromRow = floor(fromY / cellSize).toInt()
        val toColumn = floor(toX / cellSize).toInt()
        val toRow = floor(toY / cellSize).toInt()
        val inside = blocks(ownerAt(fromColumn, fromRow))
        if (fromColumn == toColumn && fromRow == toRow && !inside) return false
        for (row in max(0, min(fromRow, toRow))..min(rows - 1, max(fromRow, toRow))) {
            for (column in max(0, min(fromColumn, toColumn))..min(columns - 1, max(fromColumn, toColumn))) {
                val owner = ownerAt(column, row)
                if (!blocks(owner)) continue
                val left = column * cellSize
                val top = row * cellSize
                if (inside && column == fromColumn && row == fromRow && !blocks(ownerAt(toColumn, toRow))) continue
                if (TerritoryClaim(owner, left, top, left + cellSize, top + cellSize).blocksMovement(fromX, fromY, toX, toY)) return true
            }
        }
        return false
    }

    /** True when the build footprint covers any cell owned by a blocking team. */
    fun blocksPlacement(rect: WorldRect, blocks: (Int) -> Boolean): Boolean {
        val left = max(0, floor(rect.left / cellSize).toInt())
        val right = min(columns - 1, floor((rect.right - 0.001f) / cellSize).toInt())
        val top = max(0, floor(rect.top / cellSize).toInt())
        val bottom = min(rows - 1, floor((rect.bottom - 0.001f) / cellSize).toInt())
        if (right < left || bottom < top) return false
        for (row in top..bottom) for (column in left..right) {
            if (blocks(ownerAt(column, row))) return true
        }
        return false
    }

    /** Blocking cells intersecting a world rectangle, for the yellow build preview. */
    fun blockingCells(rect: WorldRect, blocks: (Int) -> Boolean): List<Pair<Int, Int>> {
        val left = max(0, floor(rect.left / cellSize).toInt())
        val right = min(columns - 1, floor((rect.right - 0.001f) / cellSize).toInt())
        val top = max(0, floor(rect.top / cellSize).toInt())
        val bottom = min(rows - 1, floor((rect.bottom - 0.001f) / cellSize).toInt())
        if (right < left || bottom < top) return emptyList()
        val result = ArrayList<Pair<Int, Int>>()
        for (row in top..bottom) for (column in left..right) {
            if (blocks(ownerAt(column, row))) result += column to row
        }
        return result
    }

    /** Byte view used by the wire format; length is [columns] * [rows]. */
    fun rawOwners(): ByteArray = owners.copyOf()

    companion object {
        fun decode(cellSize: Float, columns: Int, rows: Int, owners: ByteArray): TerritoryGrid =
            TerritoryGrid(cellSize, columns, rows, owners)

        /** Default grid for a map of [mapWidth]/[mapHeight] world units. */
        fun forMap(mapWidth: Float, mapHeight: Float, cellSize: Float = 256f): TerritoryGrid {
            val columns = max(1, floor(mapWidth / cellSize).toInt() + 1)
            val rows = max(1, floor(mapHeight / cellSize).toInt() + 1)
            return TerritoryGrid(cellSize, columns.coerceAtMost(4_096), rows.coerceAtMost(4_096))
        }
    }
}
