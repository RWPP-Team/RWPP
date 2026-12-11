/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/game/units.ts, src/game/unitPreview.ts), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.game

import io.github.rwpp.mapeditor.tmx.TmxObject
import io.github.rwpp.mapeditor.tmx.TmxTileset

/** A built-in unit name with its picker category; labels come from `mapeditor.unit.<name>`. */
data class BuiltinUnit(val name: String, val category: String)

val BUILTIN_UNITS: List<BuiltinUnit> = listOf(
    "commandCenter" to "building", "landFactory" to "building", "airFactory" to "building",
    "seaFactory" to "building", "extractor" to "building", "turret" to "building",
    "turretT2" to "building", "turretT3" to "building", "antiAirTurret" to "building", "antiAirTurretT2" to "building",
    "turret_artillery" to "building", "turret_flamethrower" to "building", "laserDefence" to "building",
    "repairbay" to "building", "supplyDepot" to "building", "fabricator" to "building",
    "experimentalLandFactory" to "building", "NukeLaucher" to "building", "AntiNukeLaucher" to "building",
    "wall_v" to "building",
    "builder" to "land", "tank" to "land", "heavyTank" to "land", "megaTank" to "land", "laserTank" to "land",
    "tankDestroyer" to "land", "artillery" to "land", "mammothTank" to "land", "ladybug" to "land",
    "hoverTank" to "land", "heavyHoverTank" to "land",
    "hovercraft" to "sea", "gunBoat" to "sea", "missileShip" to "sea", "battleShip" to "sea",
    "attackSubmarine" to "sea", "builderShip" to "sea", "scoutShip" to "sea",
    "helicopter" to "air", "airShip" to "air", "gunShip" to "air", "dropship" to "air", "amphibiousJet" to "air",
    "missileAirship" to "air",
    "experimentalTank" to "experimental", "experimentalHoverTank" to "experimental", "experimentalSpider" to "experimental",
    "tree" to "other", "crystalResource" to "other", "fogRevealer" to "other", "spreadingFire" to "other",
    "damagingBorder" to "other", "zoneMarker" to "other",
).map { (name, category) -> BuiltinUnit(name, category) }

val UNIT_CATEGORIES = listOf("building", "land", "sea", "air", "experimental", "other")

val BUILTIN_UNIT_NAMES: Set<String> = BUILTIN_UNITS.mapTo(LinkedHashSet()) { it.name }

/** One preview tile of the official unit atlases (units.tsx / misc.tsx). */
data class UnitPreviewTile(val tileset: TmxTileset, val localId: Int, val unit: String, val team: String, val subtype: String?)

/**
 * Unit icons reuse the official atlases so maps never need units.tsx just for previews.
 * Lookups match unit, team and subtype first, then fall back to any team of that unit.
 */
class UnitCatalog(builtins: BuiltinTilesets) {
    val tiles: List<UnitPreviewTile>
    val tilesets: List<TmxTileset>

    init {
        val loaded = listOf("units.tsx", "misc.tsx").mapNotNull { builtins.loadTsx(it) }
        tilesets = loaded
        tiles = loaded.flatMap { tileset ->
            tileset.tileProperties.mapNotNull { (id, properties) ->
                val unit = properties["unit"]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                UnitPreviewTile(tileset, id, unit, properties["team"].orEmpty(), properties["type"])
            }
        }
    }

    private val byUnit = tiles.groupBy { it.unit.lowercase() }

    fun find(unit: String, team: String?, subtype: String? = null): UnitPreviewTile? {
        val candidates = byUnit[unit.lowercase()] ?: return null
        return candidates.firstOrNull { it.team == team && it.subtype == subtype }
            ?: candidates.firstOrNull { it.team == team }
            ?: candidates.firstOrNull { subtype != null && it.subtype == subtype }
            ?: candidates.first()
    }

    fun forObject(obj: TmxObject): UnitPreviewTile? {
        val unit = obj.properties["unit"]?.takeIf { it.isNotBlank() } ?: return null
        return find(unit, obj.properties["team"], obj.properties["type"])
    }

    /** Unit names present in the atlases but missing from the curated list (game updates). */
    val extraUnitNames: List<String> = tiles.map { it.unit }.distinct().filterNot { it in BUILTIN_UNIT_NAMES }
}
