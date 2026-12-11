/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/game/spawnUnits.ts), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.game

data class SpawnUnitEntry(
    val unit: String,
    val count: Int = 1,
    /** Optional trailing parameters inside parentheses, e.g. `gridAlign=true`. */
    val options: String = "",
)

/**
 * Parses and serializes `unitAdd.spawnUnits`: `name*count(key=value,...), name2*2`.
 * Distinct from survival wave syntax (`count name`).
 */
object SpawnUnits {
    private val entryPattern = Regex("""^([^(]+?)(?:\*(\d+))?(?:\((.*)\))?$""")

    fun parse(raw: String?): List<SpawnUnitEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        val result = ArrayList<SpawnUnitEntry>()
        for (piece in raw.split(',')) {
            val trimmed = piece.trim()
            if (trimmed.isEmpty()) continue
            val match = entryPattern.find(trimmed)
            if (match == null) {
                result += SpawnUnitEntry(trimmed, 1)
                continue
            }
            val unit = match.groupValues[1].trim()
            val count = match.groupValues[2].toIntOrNull()?.coerceAtLeast(1) ?: 1
            val options = match.groupValues[3].trim()
            if (unit.isNotEmpty()) result += SpawnUnitEntry(unit, count, options)
        }
        return result
    }

    fun serialize(entries: List<SpawnUnitEntry>): String = entries
        .filter { it.unit.isNotBlank() }
        .joinToString(", ") { entry ->
            val name = entry.unit.trim()
            val count = if (entry.count > 1) "*${entry.count}" else ""
            val opts = if (entry.options.isNotBlank()) "(${entry.options.trim()})" else ""
            "$name$count$opts"
        }

    fun brief(raw: String?): String = parse(raw).joinToString(", ") { entry ->
        if (entry.count > 1) "${entry.unit}×${entry.count}" else entry.unit
    }
}
