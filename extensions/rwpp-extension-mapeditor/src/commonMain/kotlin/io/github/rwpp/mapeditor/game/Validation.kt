/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/game/validation.ts), Apache License 2.0.
 * Checks mirror the hard requirements of TiledMap and MissionEngine.
 */

package io.github.rwpp.mapeditor.game

import io.github.rwpp.mapeditor.tmx.TmxMap
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.TmxOptimizer
import io.github.rwpp.mapeditor.tmx.TmxTileLayer
import io.github.rwpp.mapeditor.tmx.TmxTileset
import io.github.rwpp.mapeditor.tmx.rawGid

enum class Severity { ERROR, WARN, INFO }

/** A located problem; [key] is the i18n message and [args] its placeholders. */
data class ValidationIssue(
    val id: String,
    val severity: Severity,
    val key: String,
    val args: List<Any?> = emptyList(),
    val layerIndex: Int? = null,
    val objectId: Int? = null,
    val tileX: Int? = null,
    val tileY: Int? = null,
)

object MapValidator {
    private class Range(val tileset: TmxTileset, val next: Long)

    fun validate(map: TmxMap?): List<ValidationIssue> {
        if (map == null) return emptyList()
        val issues = ArrayList<ValidationIssue>()
        val resolved = map.resolvedLayers()
        val tileLayers = resolved.filter { it.item is TmxTileLayer }.map { IndexedValue(it.topLevelIndex, it.item as TmxTileLayer) }
        val objectGroups = resolved.filter { it.item is TmxObjectGroup }.map { IndexedValue(it.topLevelIndex, it.item as TmxObjectGroup) }

        val ground = tileLayers.firstOrNull { it.value.name.equals("ground", true) }
        if (ground == null) {
            issues += ValidationIssue("missing-ground", Severity.ERROR, "mapeditor.issue.missingGround")
        } else {
            val layer = ground.value as TmxTileLayer
            var empty = 0
            var first = -1
            for (index in layer.data.indices) if (layer.data[index] == 0) {
                empty++
                if (first < 0) first = index
            }
            if (empty > 0) issues += ValidationIssue(
                "ground-empty", Severity.ERROR, "mapeditor.issue.groundEmpty", listOf(empty),
                layerIndex = ground.index, tileX = first % layer.width, tileY = first / layer.width,
            )
        }
        if (tileLayers.none { it.value.name.lowercase() in setOf("items", "objects") }) {
            issues += ValidationIssue("missing-items", Severity.ERROR, "mapeditor.issue.missingItems")
        }

        val ranges = map.tilesets.map { tileset ->
            val next = map.tilesets.filter { it.firstGid > tileset.firstGid }.minOfOrNull { it.firstGid.toLong() } ?: Long.MAX_VALUE
            Range(tileset, next)
        }
        map.tilesets.forEachIndexed { index, tileset ->
            val label = tileset.name.ifBlank { tileset.image.ifBlank { "#$index" } }
            val previous = map.tilesets.getOrNull(index - 1)
            if (previous != null && tileset.firstGid <= previous.firstGid) {
                issues += ValidationIssue("tileset-order-$index", Severity.ERROR, "mapeditor.issue.firstGidOrder", listOf(label, tileset.firstGid))
            }
            if (tileset.margin != 0) {
                issues += ValidationIssue("tileset-margin-$index", Severity.WARN, "mapeditor.issue.margin", listOf(label, tileset.margin))
            }
            if (tileset.missing) {
                issues += ValidationIssue("tileset-missing-$index", Severity.WARN, "mapeditor.issue.tilesetMissing", listOf(label))
            }
        }

        val sortedRanges = ranges.sortedBy { it.tileset.firstGid }.toTypedArray()
        val sortedFirstGids = IntArray(sortedRanges.size) { sortedRanges[it].tileset.firstGid }
        var lastRange: Range? = null

        fun rangeOf(gid: Int): Range? {
            val cached = lastRange
            if (cached != null && gid >= cached.tileset.firstGid && gid < cached.next) return cached
            var lo = 0
            var hi = sortedFirstGids.size - 1
            var found = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (sortedFirstGids[mid] <= gid) {
                    found = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            if (found < 0) return null
            val candidate = sortedRanges[found]
            if (gid >= candidate.next) return null
            lastRange = candidate
            return candidate
        }
        fun validGid(gid: Int): Boolean {
            val range = rangeOf(gid) ?: return false
            val local = gid - range.tileset.firstGid
            return range.tileset.tileCount <= 0 || local in 0 until range.tileset.tileCount
        }

        for ((index, layer) in tileLayers) {
            val isGround = layer.name.equals("ground", true)
            val isUnits = layer.name.equals("units", true)
            var noUnit = false
            var noTeam = false
            var badTeam = false
            var groundUnit = false
            var nonUnit = false
            for (cell in layer.data.indices) {
                val gid = rawGid(layer.data[cell])
                if (gid == 0) continue
                val range = rangeOf(gid)
                val local = if (range != null) gid - range.tileset.firstGid else -1
                if (range == null || (range.tileset.tileCount > 0 && local !in 0 until range.tileset.tileCount)) {
                    val x = cell % layer.width
                    val y = cell / layer.width
                    issues += ValidationIssue("invalid-gid-$index", Severity.ERROR, "mapeditor.issue.invalidGid", listOf(layer.name, gid), index, null, x, y)
                    break
                }
                val tilePropsMap = range.tileset.tileProperties
                val properties = if (tilePropsMap.isEmpty()) null else tilePropsMap[local]
                val hasUnit = properties != null && ("unit" in properties || "customUnit" in properties)
                if (hasUnit) {
                    val x = cell % layer.width
                    val y = cell / layer.width
                    if (!noUnit && properties["unit"].isNullOrEmpty() && properties["customUnit"].isNullOrEmpty()) {
                        noUnit = true
                        issues += ValidationIssue("unit-tile-no-unit-$index", Severity.ERROR, "mapeditor.issue.unitTileNoUnit", listOf(layer.name), index, null, x, y)
                    }
                    if (!noTeam && properties["team"].isNullOrEmpty()) {
                        noTeam = true
                        issues += ValidationIssue("unit-tile-no-team-$index", Severity.ERROR, "mapeditor.issue.unitTileNoTeam", listOf(layer.name), index, null, x, y)
                    }
                    val team = properties["team"]
                    if (!badTeam && !team.isNullOrEmpty() && !validTeam(team)) {
                        badTeam = true
                        issues += ValidationIssue("unit-tile-bad-team-$index", Severity.ERROR, "mapeditor.issue.unitTileBadTeam", listOf(layer.name, team), index, null, x, y)
                    }
                    if (!groundUnit && isGround) {
                        groundUnit = true
                        issues += ValidationIssue("ground-unit-$index", Severity.ERROR, "mapeditor.issue.groundUnitTile", emptyList(), index, null, x, y)
                    }
                } else if (!nonUnit && isUnits) {
                    nonUnit = true
                    val x = cell % layer.width
                    val y = cell / layer.width
                    issues += ValidationIssue("units-non-unit-$index", Severity.WARN, "mapeditor.issue.unitsLayerNonUnit", listOf(gid), index, null, x, y)
                }
            }
        }

        val triggers = objectGroups.firstOrNull { it.value.name.equals("triggers", true) }
        if (triggers == null) {
            issues += ValidationIssue("missing-triggers", Severity.WARN, "mapeditor.issue.missingTriggers")
        } else {
            val group = triggers.value as TmxObjectGroup
            val mapInfo = group.objects.firstOrNull { it.name == "map_info" }
            if (mapInfo == null) {
                issues += ValidationIssue("missing-map-info", Severity.WARN, "mapeditor.issue.missingMapInfo", layerIndex = triggers.index)
            } else {
                val type = mapInfo.properties["type"].orEmpty()
                if (type.isEmpty()) {
                    issues += ValidationIssue("map-info-no-type", Severity.WARN, "mapeditor.issue.mapInfoNoType", layerIndex = triggers.index, objectId = mapInfo.id)
                }
                if (type.isNotEmpty() && !type.equals("skirmish", true) && mapInfo.properties["winCondition"].isNullOrEmpty()) {
                    issues += ValidationIssue("map-info-no-win", Severity.WARN, "mapeditor.issue.mapInfoNoWin", layerIndex = triggers.index, objectId = mapInfo.id)
                }
                if (type.equals("survival", true)) {
                    val waves = mapInfo.properties["survivalWaves"]
                    val classic = mapInfo.properties["survivalWavesClassic"].equals("true", true)
                    if (waves.isNullOrEmpty() && !classic) {
                        issues += ValidationIssue("survival-no-waves", Severity.WARN, "mapeditor.issue.survivalNoWaves", layerIndex = triggers.index, objectId = mapInfo.id)
                    }
                    Survival.parse(waves).forEachIndexed { line, wave ->
                        if (wave.errorKey != null) issues += ValidationIssue(
                            "survival-wave-$line", Severity.ERROR, "mapeditor.issue.waveError", listOf(line + 1, wave.errorKey, wave.errorArg),
                            layerIndex = triggers.index, objectId = mapInfo.id,
                        )
                    }
                    if (group.objects.none { it.name.equals("attack_point", true) }) {
                        issues += ValidationIssue("survival-no-attack", Severity.WARN, "mapeditor.issue.survivalNoAttackPoint", layerIndex = triggers.index)
                    }
                    if (group.objects.none { it.type == "team_info" && it.properties["ai"].equals("survival", true) }) {
                        issues += ValidationIssue("survival-no-ai", Severity.WARN, "mapeditor.issue.survivalNoAiTeam", layerIndex = triggers.index)
                    }
                }
            }
            for ((index, item) in objectGroups) {
                if (index == triggers.index) continue
                for (obj in (item as TmxObjectGroup).objects) if (obj.type in ObjectTypes.MISSION_TRIGGER_TYPES) {
                    issues += ValidationIssue(
                        "trigger-layer-${obj.id}", Severity.WARN, "mapeditor.issue.triggerWrongLayer",
                        listOf(obj.name.ifBlank { obj.type }), layerIndex = index, objectId = obj.id,
                    )
                }
            }
            for (obj in group.objects) {
                val label = obj.name.ifBlank { "#${obj.id}" }
                if (obj.type == "unitAdd") {
                    val hasSpawn = !obj.properties["spawnUnits"].isNullOrEmpty()
                    val hasOtherBehavior = obj.properties.keys.any { key ->
                        key.equals("globalMessage", ignoreCase = true) ||
                            key.startsWith("globalMessage_", ignoreCase = true) ||
                            key.equals("debugMessage", ignoreCase = true) ||
                            key.equals("alsoActivate", ignoreCase = true) ||
                            key.equals("activateIds", ignoreCase = true) ||
                            key.equals("deactivatedBy", ignoreCase = true) ||
                            key.equals("showOnMap", ignoreCase = true)
                    }
                    if (!hasSpawn) {
                        if (hasOtherBehavior) {
                            issues += ValidationIssue(
                                "unitadd-spawn-info-${obj.id}",
                                Severity.INFO,
                                "mapeditor.issue.unitAddNoSpawnAsTrigger",
                                listOf(label),
                                triggers.index,
                                obj.id,
                            )
                        } else {
                            issues += ValidationIssue(
                                "unitadd-spawn-${obj.id}",
                                Severity.ERROR,
                                "mapeditor.issue.unitAddNoSpawn",
                                listOf(label),
                                triggers.index,
                                obj.id,
                            )
                        }
                    }
                    if ((hasSpawn || !hasOtherBehavior) && obj.properties["team"].isNullOrEmpty()) issues += ValidationIssue(
                        "unitadd-team-${obj.id}", Severity.ERROR, "mapeditor.issue.unitAddNoTeam", listOf(label), triggers.index, obj.id,
                    )
                }
                if (obj.type == "move" && obj.properties["target"].isNullOrEmpty()) issues += ValidationIssue(
                    "move-target-${obj.id}", Severity.ERROR, "mapeditor.issue.moveNoTarget", listOf(label), triggers.index, obj.id,
                )
            }
        }

        for ((index, item) in objectGroups) {
            for (obj in (item as TmxObjectGroup).objects) {
                val label = obj.name.ifBlank { "#${obj.id}" }
                obj.gid?.let { gid ->
                    if (!validGid(rawGid(gid))) issues += ValidationIssue(
                        "object-gid-${obj.id}", Severity.ERROR, "mapeditor.issue.objectInvalidGid", listOf(label, rawGid(gid)), index, obj.id,
                    )
                }
                val hasUnit = "unit" in obj.properties || "customUnit" in obj.properties
                if (!hasUnit && !obj.type.equals("unit", true)) continue
                if (obj.properties["unit"].isNullOrEmpty() && obj.properties["customUnit"].isNullOrEmpty()) {
                    issues += ValidationIssue(
                        "unit-object-no-unit-${obj.id}", if (hasUnit) Severity.ERROR else Severity.WARN,
                        if (hasUnit) "mapeditor.issue.unitObjectEmpty" else "mapeditor.issue.unitObjectNoUnit", listOf(label), index, obj.id,
                    )
                }
                val team = obj.properties["team"]
                if (hasUnit && team.isNullOrEmpty()) issues += ValidationIssue(
                    "unit-object-no-team-${obj.id}", Severity.ERROR, "mapeditor.issue.unitObjectNoTeam", listOf(label), index, obj.id,
                )
                if (hasUnit && !team.isNullOrEmpty() && !validTeam(team)) issues += ValidationIssue(
                    "unit-object-bad-team-${obj.id}", Severity.ERROR, "mapeditor.issue.unitObjectBadTeam", listOf(label, team), index, obj.id,
                )
                if (obj.x < 0 || obj.y < 0 || obj.x >= map.pixelWidth || obj.y >= map.pixelHeight) issues += ValidationIssue(
                    "unit-object-outside-${obj.id}", Severity.WARN, "mapeditor.issue.unitOutside", listOf(label), index, obj.id,
                )
            }
        }
        for (plan in TmxOptimizer.analyzeUsage(map)) {
            if (!plan.eligible || plan.usedLocalIds.isEmpty() || plan.unusedTileCount <= 0) continue
            val ts = map.tilesets[plan.tilesetIndex]
            val label = ts.name.ifBlank { ts.image.ifBlank { "#${plan.tilesetIndex}" } }
            issues += ValidationIssue(
                "custom-tileset-unused-${plan.tilesetIndex}", Severity.INFO, "mapeditor.issue.customUnused",
                listOf(label, plan.unusedTileCount),
            )
        }
        return issues
    }

    fun validTeam(team: String): Boolean {
        if (team.equals("none", true)) return true
        if (!Regex("^[+-]?\\d+$").matches(team)) return false
        return team.toLongOrNull()?.let { it in Int.MIN_VALUE..Int.MAX_VALUE } == true
    }
}
