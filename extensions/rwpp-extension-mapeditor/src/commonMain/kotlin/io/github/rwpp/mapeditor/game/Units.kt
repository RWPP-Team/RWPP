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
import io.github.rwpp.mapeditor.tmx.TmxMap
import io.github.rwpp.mapeditor.tmx.rawGid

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

/** Object properties override inherited tile metadata. Never write the display suffix back to TMX. */
internal data class ObjectUnit(val type: String, val team: String?, val name: String) {
    val label: String get() = if (team.isNullOrBlank()) name else "$name (t:$team)"
    val teamId: Int get() = team?.toIntOrNull() ?: -1
}

private val oldTeamSuffix = Regex(""" \(t:(?:-?\d+|none)\)$""")

internal fun TmxObject.resolveUnit(map: TmxMap?): ObjectUnit? {
    val tile = gid?.let { id ->
        map?.tilesetFor(id)?.let { it.tileProperties[rawGid(id) - it.firstGid] }
    }
    fun Map<String, String>.unitType() = get("customUnit")?.trim()?.takeIf { it.isNotEmpty() }
        ?: get("unit")?.trim()?.takeIf { it.isNotEmpty() }
    val type = properties.unitType() ?: tile?.unitType() ?: return null
    val team = (properties["team"] ?: tile?.get("team"))?.trim()
    val displayName = when {
        name.isBlank() || name.replace(oldTeamSuffix, "") == type -> type
        else -> name
    }
    return ObjectUnit(type, team, displayName)
}
