/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/game/mapFactory.ts), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.game

import io.github.rwpp.mapeditor.tmx.TmxMap
import io.github.rwpp.mapeditor.tmx.TmxObject
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.TmxTileLayer
import io.github.rwpp.mapeditor.tmx.tmxProperties

data class NewMapOptions(
    val width: Int,
    val height: Int,
    /** Built-in `.tsx` used to fill Ground, relative to assets/tilesets. */
    val groundTsx: String = "terrain/Long Grass.tsx",
    val mapType: String = "skirmish",
)

/**
 * Creates a map satisfying TiledMap.a(InputStream, boolean): a fully covered Ground layer, an
 * Items layer, a Triggers group with map_info and a UnitObjects group. Survival maps also get
 * waves, an attack point and team_info entries.
 */
object MapFactory {
    const val MAX_DIMENSION = 2048

    fun create(options: NewMapOptions, builtins: BuiltinTilesets): TmxMap {
        val width = options.width.coerceIn(1, MAX_DIMENSION)
        val height = options.height.coerceIn(1, MAX_DIMENSION)
        val map = TmxMap(width = width, height = height)
        val ground = TmxTileLayer("Ground", width, height)
        builtins.resolveTsx(options.groundTsx)?.let { definition ->
            map.tilesets += definition.copyDefinition(firstGid = 1, source = options.groundTsx)
            ground.data.fill(1)
        }
        map.layers += ground
        map.layers += TmxTileLayer("Items", width, height)

        val type = options.mapType.lowercase()
        val survival = type == "survival"
        val mapInfo = tmxProperties("type" to options.mapType)
        when {
            survival -> {
                mapInfo["winCondition"] = "none"
                mapInfo["survivalWaves"] = Survival.defaultWavesText()
                mapInfo["fog"] = "map"
            }
            type != "skirmish" -> mapInfo["winCondition"] = "mainBuildings"
        }
        val triggers = TmxObjectGroup("Triggers")
        triggers.objects += TmxObject(map.allocateObjectId(), "map_info", "", 20.0, 20.0, 60.0, 40.0, properties = mapInfo)
        if (survival) {
            val centerX = (width / 2) * map.tileWidth.toDouble()
            val centerY = (height / 2) * map.tileHeight.toDouble()
            triggers.objects += TmxObject(map.allocateObjectId(), "attack_point", "", centerX, centerY, 20.0, 20.0)
            triggers.objects += TmxObject(
                map.allocateObjectId(), "", "team_info", 40.0, 40.0, 20.0, 20.0,
                properties = tmxProperties("team" to "1", "ai" to "survival", "credits" to "0"),
            )
            triggers.objects += TmxObject(
                map.allocateObjectId(), "", "team_info", 60.0, 40.0, 20.0, 20.0,
                properties = tmxProperties("team" to "0", "credits" to "4000"),
            )
        }
        map.layers += triggers
        map.layers += TmxObjectGroup("UnitObjects")
        return map
    }
}
