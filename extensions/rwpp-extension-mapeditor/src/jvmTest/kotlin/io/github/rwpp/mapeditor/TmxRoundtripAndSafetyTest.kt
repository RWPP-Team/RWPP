/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor

import io.github.rwpp.mapeditor.tmx.FLIP_D
import io.github.rwpp.mapeditor.tmx.FLIP_H
import io.github.rwpp.mapeditor.tmx.FLIP_V
import io.github.rwpp.mapeditor.tmx.TmxFormatException
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.TmxParser
import io.github.rwpp.mapeditor.tmx.TmxSerializer
import io.github.rwpp.mapeditor.tmx.TmxTileLayer
import io.github.rwpp.mapeditor.tmx.TmxTileset
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TmxRoundtripAndSafetyTest {
    @Test
    fun roundtripPreservesLayersFlipBitsRotationAndProperties() {
        val gids = intArrayOf(1, 2 or FLIP_H, 3 or FLIP_V, 4 or FLIP_D or FLIP_H)
        val csv = gids.joinToString(",") { (it.toLong() and 0xFFFF_FFFFL).toString() }
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.2" orientation="orthogonal" renderorder="right-down" width="2" height="2" tilewidth="20" tileheight="20" nextobjectid="5">
             <properties>
              <property name="author" value="test&#10;line2"/>
             </properties>
             <tileset firstgid="1" name="custom" tilewidth="20" tileheight="20" tilecount="4" columns="2">
              <properties>
               <property name="embedded_png">AAAA</property>
              </properties>
              <image source="custom.png" width="40" height="40"/>
             </tileset>
             <layer name="Ground" width="2" height="2">
              <data encoding="csv">$csv</data>
             </layer>
             <layer name="Items" width="2" height="2" visible="0" opacity="0.5">
              <data>
               <tile gid="0"/><tile gid="1"/><tile gid="0"/><tile gid="0"/>
              </data>
             </layer>
             <objectgroup name="Triggers">
              <object id="1" name="map_info" x="20" y="20" width="60" height="40">
               <properties>
                <property name="type" value="survival"/>
                <property name="survivalWaves">+0:30 Prep
+1:00 Wave 1 - 2 tank</property>
               </properties>
              </object>
              <object id="2" name="rotZero" type="unit" x="0" y="0" width="20" height="20" rotation="0">
               <properties><property name="unit" value="tank"/><property name="team" value="0"/></properties>
              </object>
              <object id="3" name="rotUnset" type="unit" x="20" y="0" width="20" height="20">
               <properties><property name="unit" value="tank"/><property name="team" value="0"/></properties>
              </object>
              <object id="4" name="wp1" type="point" x="10" y="10"><point/></object>
             </objectgroup>
            </map>
        """.trimIndent()

        val parsed = TmxParser.parse(xml.toByteArray(Charsets.UTF_8))
        val serialized = TmxSerializer.serialize(parsed)
        val reparsed = TmxParser.parse(serialized.toByteArray(Charsets.UTF_8))

        assertEquals("test\nline2", reparsed.properties["author"])
        val ground = reparsed.layers[0] as TmxTileLayer
        assertContentEquals(gids, ground.data)
        val items = reparsed.layers[1] as TmxTileLayer
        assertFalse(items.visible)
        assertEquals(0.5f, items.opacity)
        assertContentEquals(intArrayOf(0, 1, 0, 0), items.data)

        val triggers = reparsed.layers[2] as TmxObjectGroup
        assertEquals("+0:30 Prep\n+1:00 Wave 1 - 2 tank", triggers.objects[0].properties["survivalWaves"])
        assertEquals(0.0, triggers.objects[1].rotation)
        assertNull(triggers.objects[2].rotation)
        assertTrue(triggers.objects[3].point)
        assertEquals("AAAA", reparsed.tilesets[0].embeddedPng)
    }

    @Test
    fun decodesBase64GzipAndStripsEmbeddedPngForBuiltins() {
        val raw = ByteArray(16)
        raw[0] = 7 // gid=7 at (0,0)
        val gzipBytes = ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(raw) } }.toByteArray()
        val b64 = Base64.getEncoder().encodeToString(gzipBytes)
        val xml = """
            <map orientation="orthogonal" width="2" height="2" tilewidth="20" tileheight="20">
             <tileset firstgid="1" name="grass" tilewidth="20" tileheight="20">
              <properties><property name="embedded_png" value="SHOULD_NOT_SAVE"/></properties>
              <image source="longgrass.png"/>
             </tileset>
             <layer name="Ground" width="2" height="2">
              <data encoding="base64" compression="gzip">$b64</data>
             </layer>
            </map>
        """.trimIndent()

        val map = TmxParser.parse(xml.toByteArray())
        assertEquals(7, (map.layers[0] as TmxTileLayer)[0, 0])
        map.tilesets[0].builtin = true
        val serialized = TmxSerializer.serialize(map)
        assertFalse(serialized.contains(TmxTileset.EMBEDDED_PNG))
    }

    @Test
    fun assignsUniqueIdsToSandboxObjectsMissingOrDuplicatingIds() {
        val xml = """
            <?xml version='1'?>
            <map orientation="orthogonal" width="4" height="4" tilewidth="20" tileheight="20">
             <tileset firstgid="1" name="grass" tilewidth="20" tileheight="20"><image source="longgrass.png"/></tileset>
             <layer name="Ground" width="4" height="4"><data encoding="csv">1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,1</data></layer>
             <objectgroup name="UnitObjects">
              <object name="tank" type="unit" x="20" y="20" width="20" height="20"><properties><property name="unit" value="tank"/><property name="team" value="0"/></properties></object>
              <object name="tank" type="unit" x="40" y="20" width="20" height="20"><properties><property name="unit" value="tank"/><property name="team" value="0"/></properties></object>
              <object id="0" name="heavyTank" type="unit" x="60" y="20" width="20" height="20"><properties><property name="unit" value="heavyTank"/><property name="team" value="1"/></properties></object>
              <object id="2" name="dupA" type="unit" x="20" y="40" width="20" height="20"/>
              <object id="2" name="dupB" type="unit" x="40" y="40" width="20" height="20"/>
             </objectgroup>
            </map>
        """.trimIndent()
        val parsed = TmxParser.parse(xml.toByteArray(Charsets.UTF_8))
        val units = parsed.objectGroup("UnitObjects")!!.objects
        assertEquals(5, units.size)
        assertTrue(units.all { it.id > 0 }, "All parsed objects must have positive IDs: ${units.map { it.id }}")
        assertEquals(5, units.map { it.id }.toSet().size, "All parsed object IDs must be unique: ${units.map { it.id }}")
        assertTrue(parsed.nextObjectId > units.maxOf { it.id })
    }

    @Test
    fun rejectsUnsupportedAndMalformedTmxInputs() {
        val infinite = """<map orientation="orthogonal" infinite="1" width="2" height="2" tilewidth="20" tileheight="20"/>"""
        assertFailsWith<TmxFormatException> { TmxParser.parse(infinite.toByteArray()) }

        val isometric = """<map orientation="isometric" width="2" height="2" tilewidth="20" tileheight="20"/>"""
        assertFailsWith<TmxFormatException> { TmxParser.parse(isometric.toByteArray()) }

        val badCount = """
            <map orientation="orthogonal" width="2" height="2" tilewidth="20" tileheight="20">
             <layer name="Ground" width="2" height="2"><data encoding="csv">1,2,3</data></layer>
            </map>
        """.trimIndent()
        assertFailsWith<TmxFormatException> { TmxParser.parse(badCount.toByteArray()) }

        val badPolygonPoints = """
            <map orientation="orthogonal" width="2" height="2" tilewidth="20" tileheight="20">
             <objectgroup name="Triggers"><object id="1" x="0" y="0"><polygon points="0,0 badtoken"/></object></objectgroup>
            </map>
        """.trimIndent()
        assertFailsWith<TmxFormatException> { TmxParser.parse(badPolygonPoints.toByteArray()) }
    }

    @Test
    fun roundtripsTiledPolygonPolylineEllipseTextImageLayerAndGroup() {
        val tmx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <map version="1.10" tiledversion="1.10.2" orientation="orthogonal" renderorder="right-down" width="4" height="4" tilewidth="20" tileheight="20" nextobjectid="10">
             <layer name="Ground" width="4" height="4">
              <data encoding="csv">
               1,1,1,1,
               1,1,1,1,
               1,1,1,1,
               1,1,1,1
              </data>
             </layer>
             <imagelayer id="2" name="Overlay" offsetx="12.5" offsety="-4" parallaxx="0.5" parallaxy="0.75" repeatx="1" tintcolor="#80ffaa00" opacity="0.6" visible="0">
              <properties>
               <property name="note" value="ref"/>
              </properties>
              <image source="map_bg.jpg" trans="" width="10080" height="9081"/>
             </imagelayer>
             <group name="Nested" offsetx="10" offsety="20" opacity="0.8">
              <objectgroup name="Shapes">
               <object id="1" name="zone" type="unitDetect" x="4440" y="1900" rotation="15">
                <polygon points="0,0 920,-260 580,180 "/>
                <properties>
                 <property name="team" value="0"/>
                </properties>
               </object>
               <object id="2" name="path" x="100" y="200">
                <polyline points="0,0 40,20 80,-10"/>
               </object>
               <object id="3" name="label" x="10" y="20" width="120" height="32">
                <text fontfamily="Sans" pixelsize="18" wrap="1" color="#ff00ff" bold="1" italic="1" underline="1" strikeout="1" kerning="0" halign="center" valign="bottom">Hello &amp; World</text>
               </object>
               <object id="4" name="circle" x="30" y="40" width="50" height="60">
                <ellipse/>
               </object>
               <object id="5" template="unit.tx" x="5" y="6"/>
              </objectgroup>
             </group>
            </map>
        """.trimIndent()

        val parsed = TmxParser.parse(tmx.toByteArray())
        assertEquals(3, parsed.layers.size)
        val imgLayer = parsed.layers[1] as io.github.rwpp.mapeditor.tmx.TmxImageLayer
        assertEquals("Overlay", imgLayer.name)
        assertEquals(12.5, imgLayer.offsetX)
        assertEquals(-4.0, imgLayer.offsetY)
        assertEquals(0.5, imgLayer.parallaxX)
        assertEquals(0.75, imgLayer.parallaxY)
        assertTrue(imgLayer.repeatX)
        assertFalse(imgLayer.repeatY)
        assertEquals("#80ffaa00", imgLayer.tintColor)
        assertFalse(imgLayer.visible)
        assertEquals("map_bg.jpg", imgLayer.imageSource)
        assertTrue(imgLayer.imageTransPresent)
        assertEquals(10080, imgLayer.imageWidth)
        assertEquals(9081, imgLayer.imageHeight)
        assertEquals("ref", imgLayer.properties["note"])

        val group = parsed.layers[2] as io.github.rwpp.mapeditor.tmx.TmxGroupLayer
        assertEquals("Nested", group.name)
        assertEquals(10.0, group.offsetX)
        assertEquals(20.0, group.offsetY)
        val shapes = group.layers.single() as TmxObjectGroup
        assertEquals(5, shapes.objects.size)
        assertEquals(3, shapes.objects[0].polygon?.size)
        assertEquals(920.0, shapes.objects[0].polygon!![1].x)
        assertEquals(-260.0, shapes.objects[0].polygon!![1].y)
        assertEquals(3, shapes.objects[1].polyline?.size)
        assertEquals("Hello & World", shapes.objects[2].text?.text)
        assertEquals(18, shapes.objects[2].text?.pixelSize)
        assertTrue(shapes.objects[2].text?.bold == true)
        assertTrue(shapes.objects[2].text?.wrap == true)
        assertTrue(shapes.objects[3].ellipse)
        assertEquals("unit.tx", shapes.objects[4].template)

        val serialized = TmxSerializer.serialize(parsed)
        val reparsed = TmxParser.parse(serialized.toByteArray())
        val img2 = reparsed.layers[1] as io.github.rwpp.mapeditor.tmx.TmxImageLayer
        assertEquals(imgLayer.imageSource, img2.imageSource)
        assertEquals(imgLayer.imageWidth, img2.imageWidth)
        assertEquals(imgLayer.imageHeight, img2.imageHeight)
        assertEquals(imgLayer.offsetX, img2.offsetX)
        assertEquals(imgLayer.repeatX, img2.repeatX)
        assertEquals(imgLayer.tintColor, img2.tintColor)

        val shapes2 = (reparsed.layers[2] as io.github.rwpp.mapeditor.tmx.TmxGroupLayer).layers.single() as TmxObjectGroup
        assertEquals(shapes.objects[0].polygon, shapes2.objects[0].polygon)
        assertEquals(shapes.objects[1].polyline, shapes2.objects[1].polyline)
        assertEquals(shapes.objects[2].text?.text, shapes2.objects[2].text?.text)
        assertEquals(shapes.objects[2].text?.color, shapes2.objects[2].text?.color)
        assertEquals(shapes.objects[2].text?.halign, shapes2.objects[2].text?.halign)
        assertTrue(shapes2.objects[3].ellipse)
        assertEquals("unit.tx", shapes2.objects[4].template)
    }

    @Test
    fun parsesNonStandardGameXmlDeclarationAndRealOfficialMaps() {
        val gameExport = "<?xml version='1' encoding='UTF-8'?>\n<map orientation=\"orthogonal\" width=\"1\" height=\"1\" tilewidth=\"20\" tileheight=\"20\"><layer name=\"Ground\" width=\"1\" height=\"1\"><data encoding=\"csv\">1</data></layer></map>"
        val parsed = TmxParser.parse(gameExport.toByteArray())
        assertEquals(1, (parsed.layers[0] as TmxTileLayer)[0, 0])

        val officialDir = java.io.File("D:\\steam\\steamapps\\common\\Rusted Warfare\\assets\\maps\\skirmish")
        if (officialDir.isDirectory) {
            val sample = officialDir.listFiles { f -> f.isFile && f.name.endsWith(".tmx", true) }?.firstOrNull()
            if (sample != null) {
                val map = TmxParser.parse(sample.readBytes())
                assertTrue(map.width > 0 && map.height > 0)
                val roundtripped = TmxParser.parse(TmxSerializer.serialize(map).toByteArray())
                assertEquals(map.width, roundtripped.width)
                assertEquals(map.height, roundtripped.height)
                assertEquals(map.layers.size, roundtripped.layers.size)
            }
        }
    }
}
