/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor

import io.github.rwpp.mapeditor.game.previewMarkers
import io.github.rwpp.mapeditor.tmx.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PreviewMarkersTest {
    @Test fun includesLocalTileAndObjectOffsetsFromTmx() {
        val map = TmxParser.parse("""
            <map width="100" height="100" tilewidth="20" tileheight="20" orientation="orthogonal">
              <tileset firstgid="1" name="points" tilewidth="20" tileheight="20" tilecount="1" columns="1">
                <tile id="0"><properties><property name="res_pool" value="1"/></properties></tile>
              </tileset>
              <group offsetx="10">
                <layer name="Ground" width="1" height="1" offsetx="500" offsety="120"><data encoding="csv">1</data></layer>
                <objectgroup name="Units" visible="0" offsetx="300" offsety="180">
                  <object id="1" x="10" y="20"><properties>
                    <property name="unit" value="builder"/><property name="team" value="0"/>
                  </properties></object>
                </objectgroup>
              </group>
            </map>
        """.trimIndent().toByteArray())
        val points = mutableMapOf<String, Pair<Float, Float>>()
        map.previewMarkers(1000, 1000) { label, x, y, _, _ -> points[label] = x to y }
        assertEquals(260f to 65f, points["$"])
        assertEquals(160f to 100f, points["1"])
    }

    @Test fun readsHiddenStartsAndVisibleResourcesWithOffsetsAndFlipBits() {
        val map = TmxMap(width = 10, height = 8)
        map.tilesets += TmxTileset(7, "markers").apply {
            tileProperties[0] = tmxProperties("res_pool" to "")
            tileProperties[1] = tmxProperties("customUnit" to "BUILDER", "team" to "0")
            tileProperties[2] = tmxProperties("res_pool" to "", "showFog" to "1")
        }
        map.layers += TmxTileLayer("Units", 2, 1, intArrayOf(8, 8), visible = false)
        map.layers += TmxTileLayer("set", 1, 1, intArrayOf(7))
        map.layers += TmxGroupLayer("group", offsetX = 20.0).apply {
            layers += TmxTileLayer("Ground", 2, 1, intArrayOf(Int.MIN_VALUE or 7, 9))
        }
        map.layers += TmxObjectGroup("objects", visible = false).apply {
            for (team in listOf("0", "1", "9", "-1", "10", "none")) objects += TmxObject(
                id = objects.size, x = 5.0, y = 5.0, width = 10.0, height = 10.0,
                properties = tmxProperties("unit" to "commandCenter", "team" to team)
            )
        }
        val points = linkedMapOf<String, Pair<Float, Float>>()
        map.previewMarkers(200, 160) { label, x, y, r, _ ->
            assertTrue(points.put(label, x to y) == null)
            assertTrue(x >= r && y >= r)
        }
        assertEquals(listOf("$", "1", "2", "10"), points.keys.toList())
        assertEquals(30f to 10f, points["$"])
        assertEquals(4, points.values.distinct().size)
    }
}
