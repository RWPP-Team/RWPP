/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.game

import io.github.rwpp.mapeditor.tmx.*
import kotlin.math.*

internal fun TmxTileLayer.previewTerrain() = !name.equals("set", true) &&
    !name.equals("set-disabled", true) && !name.equals("pathingoverride", true)

// Group and image offsets are resolved by the document. Tile/object layers keep
// their own pixel offsets in extraAttrs. Terrain and markers need the same origin.
internal fun TmxMap.previewLayers() = resolvedLayers().map { layer ->
    val item = layer.item
    if (item !is TmxTileLayer && item !is TmxObjectGroup) return@map layer
    fun offset(key: String) = item.extraAttrs[key]?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
    layer.copy(offsetX = layer.offsetX + offset("offsetx"), offsetY = layer.offsetY + offset("offsety"))
}

/** TMX-Web-Edit exportPng conventions. Resource points are emitted immediately, never collected per tile. */
internal fun TmxMap.previewMarkers(
    w: Int, h: Int, emit: (label: String, x: Float, y: Float, radius: Float, color: Int) -> Unit,
) {
    val sx = w.toDouble() / width / tileWidth
    val sy = h.toDouble() / height / tileHeight
    val starts = linkedMapOf<Int, TmxPoint>()
    val resourceRadius = max(5f, min(w, h) / 180f)
    fun start(type: String?, team: Int?, x: Double, y: Double) {
        if (team == null || team !in 0..9 || team in starts ||
            (!type.equals("builder", true) && !type.equals("commandCenter", true))) return
        if (x >= 0 && y >= 0 && x < w && y < h) starts[team] = TmxPoint(x, y)
    }
    val layers = previewLayers()
    val markers = HashMap<Int, TmxProperties>()
    for (ts in tilesets) for ((id, props) in ts.tileProperties) {
        if ("showFog" !in props && ("res_pool" in props || "unit" in props || "customUnit" in props)) {
            markers[ts.firstGid + id] = props
        }
    }
    val ids = markers.keys.toIntArray().sortedArray()
    for (entry in layers) {
        val layer = entry.item as? TmxTileLayer ?: continue
        val units = layer.name.equals("units", true)
        val visible = entry.visible && entry.opacity > 0
        if (ids.isEmpty() || !layer.previewTerrain() || (!visible && !units)) continue
        for (row in 0 until min(height, layer.height)) for (col in 0 until min(width, layer.width)) {
            val id = rawGid(layer[col, row])
            if (id == 0 || ids.binarySearch(id) < 0) continue
            val props = markers.getValue(id)
            val x = ((col + .5) * tileWidth + entry.offsetX) * sx
            val y = ((row + .5) * tileHeight + entry.offsetY) * sy
            val type = props["customUnit"] ?: props["unit"]
            if (type != null) start(type, props["team"]?.toIntOrNull(), x, y)
            if (visible && !units && "res_pool" in props && x >= 0 && y >= 0 && x < w && y < h) {
                emit("$", x.toFloat(), y.toFloat(), resourceRadius, 0xffffe278.toInt())
            }
        }
    }
    // Tile starts win over object starts. Hidden objects can still determine a player's spawn.
    for (entry in layers) {
        val group = entry.item as? TmxObjectGroup ?: continue
        for (obj in group.objects) {
            val unit = obj.resolveUnit(this) ?: continue
            start(unit.type, unit.teamId, (entry.offsetX + obj.x + obj.width / 2) * sx,
                (entry.offsetY + obj.y + obj.height / 2) * sy)
        }
    }
    val r = min(min(w, h) / 5.0, max(11.0, min(w, h) / 60.0))
    val placed = ArrayList<TmxPoint>(starts.size)
    for ((team, point) in starts) {
        var pos = point
        val inset = min(r + 1, min(w, h) * .5)
        for (step in 0..32) {
            val distance = ((step + 7) / 8) * 2.2 * r
            val angle = step * PI / 4
            pos = TmxPoint((point.x + cos(angle) * distance).coerceIn(inset, w - inset),
                (point.y + sin(angle) * distance).coerceIn(inset, h - inset))
            if (placed.none { hypot(pos.x - it.x, pos.y - it.y) < 2 * r }) break
        }
        placed += pos
        val color = if (team % 2 == 0) 0xff67ff89.toInt() else 0xffff726d.toInt()
        emit((team + 1).toString(), pos.x.toFloat(), pos.y.toFloat(), r.toFloat(), color)
    }
}
