/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.extension

import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A world-space line segment painted by the client (e.g. zone or territory border). */
data class WorldBorderSegment(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val colorArgb: Int,
    val dashed: Boolean = true,
    val onlyWhenPlacing: Boolean = false,
)

/** A world-space translucent area painted by the client (e.g. restricted or capture zone). */
data class WorldAreaOverlay(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val colorArgb: Int,
    val alpha: Float = 0.22f,
    val onlyWhenPlacing: Boolean = false,
)

/** Coarse color grid rendered onto the minimap (and optionally the world canvas via [worldAlpha]). */
data class MinimapGridOverlay(
    val cellSize: Float,
    val columns: Int,
    val rows: Int,
    /** ARGB color per cell (row-major); 0 means transparent/skip. */
    val cellColorsArgb: IntArray,
    /** When > 0, also blits this grid directly onto the world canvas as a single textured quad. */
    val worldAlpha: Float = 0f,
) {
    init {
        require(cellSize.isFinite() && cellSize > 0f)
        require(columns > 0 && rows > 0 && cellColorsArgb.size == columns * rows)
        require(worldAlpha.isFinite() && worldAlpha in 0f..1f)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MinimapGridOverlay) return false
        return cellSize == other.cellSize && columns == other.columns && rows == other.rows &&
            worldAlpha == other.worldAlpha &&
            cellColorsArgb.contentEquals(other.cellColorsArgb)
    }

    override fun hashCode(): Int {
        var result = cellSize.hashCode()
        result = 31 * result + columns
        result = 31 * result + rows
        result = 31 * result + worldAlpha.hashCode()
        result = 31 * result + cellColorsArgb.contentHashCode()
        return result
    }
}

/** Collection of generic world and minimap visuals owned by one extension layer id. */
data class MapOverlayLayer(
    val areas: List<WorldAreaOverlay> = emptyList(),
    val borders: List<WorldBorderSegment> = emptyList(),
    val minimapGrid: MinimapGridOverlay? = null,
)

/** Generic world-canvas and minimap overlay registry shared between extensions and the client. */
object MapOverlays {
    private class HostLayer {
        var publicLayer: MapOverlayLayer? = null
        val privateLayers = HashMap<Int, MapOverlayLayer>()
        fun effectiveFor(teamId: Int): MapOverlayLayer? = privateLayers[teamId] ?: publicLayer
    }

    private val lock = Any()
    private val hosted = LinkedHashMap<String, HostLayer>()
    private val state = MutableStateFlow<Map<String, MapOverlayLayer>>(emptyMap())
    val layers: StateFlow<Map<String, MapOverlayLayer>> = state.asStateFlow()

    /** Internal engine bridge hooks wired by the core runtime. */
    @Volatile
    var localTeamIdProvider: () -> Int = { 0 }

    @Volatile
    var onHostPublish: ((id: String, targetTeamId: Int?, resolveForTeam: (Int) -> MapOverlayLayer?) -> Unit)? = null

    fun publish(id: String, layer: MapOverlayLayer?) {
        require(id.isNotBlank()) { "Overlay layer id must not be blank" }
        updateLocal(id, layer)
    }

    /**
     * Publishes a host-authoritative overlay layer for [teamId] (private) or all players ([teamId] == null).
     * Automatically updates the host's local view and notifies the engine sync bridge for remote guests.
     */
    fun publishForTeam(id: String, layer: MapOverlayLayer?, teamId: Int? = null) {
        require(id.isNotBlank() && id.length <= 80) { "Invalid overlay layer id" }
        val changed = synchronized(lock) {
            val entry = hosted.getOrPut(id) { HostLayer() }
            if (teamId == null) {
                if (entry.publicLayer == layer) return
                entry.publicLayer = layer
            } else {
                val prev = entry.privateLayers[teamId]
                if (prev == layer) return
                if (layer == null) entry.privateLayers.remove(teamId) else entry.privateLayers[teamId] = layer
            }
            if (entry.publicLayer == null && entry.privateLayers.isEmpty()) hosted.remove(id)
            true
        }
        if (!changed) return
        val localTeam = localTeamIdProvider()
        if (teamId == null || teamId == localTeam) {
            val effective = synchronized(lock) { hosted[id]?.effectiveFor(localTeam) }
            updateLocal(id, effective)
        }
        onHostPublish?.invoke(id, teamId) { peerTeam ->
            synchronized(lock) { hosted[id]?.effectiveFor(peerTeam) }
        }
    }

    fun clearHostLayer(id: String) {
        val existed = synchronized(lock) { hosted.remove(id) != null }
        updateLocal(id, null)
        if (existed) {
            onHostPublish?.invoke(id, null) { null }
        }
    }

    fun hostedSnapshotFor(teamId: Int): Map<String, MapOverlayLayer> = synchronized(lock) {
        val result = LinkedHashMap<String, MapOverlayLayer>()
        for ((id, entry) in hosted) {
            entry.effectiveFor(teamId)?.let { result[id] = it }
        }
        result
    }

    fun applyRemote(id: String, layer: MapOverlayLayer?) {
        updateLocal(id, layer)
    }

    fun clearPlayer(teamId: Int) {
        synchronized(lock) {
            for (entry in hosted.values) entry.privateLayers.remove(teamId)
        }
    }

    fun clearMatch() {
        synchronized(lock) { hosted.clear() }
        state.value = emptyMap()
    }

    fun clear(id: String) = publish(id, null)

    fun clearAll() {
        synchronized(lock) { hosted.clear() }
        state.value = emptyMap()
    }

    private fun updateLocal(id: String, layer: MapOverlayLayer?) {
        state.update { current ->
            val next = LinkedHashMap(current)
            if (layer == null) next.remove(id) else next[id] = layer
            Collections.unmodifiableMap(next)
        }
    }
}
