/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受  RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("BlockingMethodInNonBlockingContext")
// Blocking socket and file I/O here runs on dedicated Dispatchers.IO workers.

package io.github.rwpp.game.map
import io.github.rwpp.api.game.map.*

import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.util.*
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class MapPreviewGenerationServiceTest {
    @Test
    fun readsNativeSpawnSlotsFromTilesetsAndObjects() = runBlocking {
        val tmx = """
            <map orientation="orthogonal" width="4" height="2" tilewidth="20" tileheight="20">
              <tileset firstgid="1" source="units.tsx"/>
              <layer name="Units" visible="0">
                <data encoding="csv">2,0,2147483649,0,0,0,0,0</data>
              </layer>
              <objectgroup name="Triggers" offsetx="8">
                <object x="20" y="14" width="4" height="12"><properties>
                  <property name="customUnit" value="commandCenter"/><property name="team">2</property>
                </properties></object>
                <object x="60" y="20"><properties>
                  <property name="unit" value="commandCenter"/><property name="team" value="none"/>
                </properties></object>
              </objectgroup>
            </map>
        """.trimIndent().encodeToByteArray()
        val tsx = """
            <tileset>
              <tile id="0"><properties>
                <property name="unit" value="commandCenter"/><property name="team" value="0"/>
              </properties></tile>
              <tile id="1"><properties>
                <property name="unit" value="builder"/><property name="team" value="0"/>
              </properties></tile>
            </tileset>
        """.trimIndent().encodeToByteArray()
        assertEquals(
            listOf(MapSpawnPosition(0, 0.625f, 0.25f), MapSpawnPosition(2, 0.375f, 0.5f)),
            readMapSpawnPositions(tmx, "maps/skirmish/test.tmx") { tsx.takeIf { _ -> it == "tilesets/units.tsx" } },
        )
    }

    @Test
    fun supportsNativeLegacyTilesetImagePaths() {
        assertTrue(
            "tilesets/bitmaps/mountain.png" in previewResourceCandidates(
                "terrain/bitmaps/mountain.png", "tilesets", "maps/skirmish/test.tmx",
            )
        )
        assertTrue(
            "tilesets/misc.tsx" in previewResourceCandidates(
                "../rustedWarfareMaps-testing/misc.tsx", "maps/skirmish", "maps/skirmish/test.tmx",
            )
        )
    }

    @Test
    fun rendersCompressedGidsAndHorizontalTileFlipsFromLocalAssets() = runBlocking {
        val image = MapPreviewRaster(2, 1, intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()))
        val png = encodeMapPreviewPng(image)
        val littleEndianGids = byteArrayOf(
            1, 0, 0, 0,
            1, 0, 0, 0,
        )
        val compressedGids = ByteArrayOutputStream().use { bytes ->
            GZIPOutputStream(bytes).use { it.write(littleEndianGids) }
            Base64.getEncoder().encodeToString(bytes.toByteArray())
        }
        val xml = """
            <map orientation="orthogonal" width="2" height="1" tilewidth="2" tileheight="1">
              <tileset firstgid="1" name="test" tilewidth="2" tileheight="1" tilecount="1" columns="1">
                <image source="test.png" width="2" height="1"/>
              </tileset>
              <layer name="Ground" width="2" height="1" opacity="1">
                <data encoding="base64" compression="gzip">$compressedGids</data>
              </layer>
              <layer name="Flip" width="2" height="1" opacity="1">
                <data encoding="csv">0,2147483649</data>
              </layer>
            </map>
        """.trimIndent().encodeToByteArray()
        val rendered = renderMapPreview(
            tmxBytes = xml,
            mapPath = "maps/skirmish/test.tmx",
            maxDimensionPx = 64,
            readResource = { path -> png.takeIf { path == "tilesets/test.png" } },
            decodeImage = ::decodeMapPreviewImage,
        )
        assertEquals(4, rendered.width)
        assertEquals(1, rendered.height)
        assertEquals(0xFFFF0000.toInt(), rendered.pixels[0])
        assertEquals(0xFF0000FF.toInt(), rendered.pixels[1])
        assertEquals(0xFF0000FF.toInt(), rendered.pixels[2])
        assertEquals(0xFFFF0000.toInt(), rendered.pixels[3])
    }

    @Test
    fun fallsBackToTheSharedTilesetDirectoryForAuthorMachinePaths() {
        // Shipped and community maps keep author-machine paths that contain traversal
        // segments; only the file name is reused inside the shared tileset directories.
        assertTrue(
            "tilesets/bitmaps/mountain.png" in previewResourceCandidates(
                "../../terrain/bitmaps/mountain.png", "tilesets", "assets/maps/normal/mission.tmx",
            )
        )
        assertTrue(
            "tilesets/bitmaps/longgrass2stone_flat.png" in previewResourceCandidates(
                "../rusted_warfare/assets/tilesets/bitmaps/longgrass2stone_flat.png", "tilesets", "mods/maps/test.tmx",
            )
        )
    }

    @Test
    fun keepsTheGidRangeOfAMissingTilesetAsBlankTiles() = runBlocking {
        val image = MapPreviewRaster(1, 1, intArrayOf(0xFF00FF00.toInt()))
        val png = encodeMapPreviewPng(image)
        val xml = """
            <map orientation="orthogonal" width="2" height="1" tilewidth="1" tileheight="1">
              <tileset firstgid="1" name="missing" tilewidth="1" tileheight="1" tilecount="1" columns="1">
                <image source="missing.png" width="1" height="1"/>
              </tileset>
              <tileset firstgid="2" name="present" tilewidth="1" tileheight="1" tilecount="1" columns="1">
                <image source="present.png" width="1" height="1"/>
              </tileset>
              <layer name="Ground" width="2" height="1">
                <data encoding="csv">1,2</data>
              </layer>
            </map>
        """.trimIndent().encodeToByteArray()
        val rendered = renderMapPreview(
            tmxBytes = xml,
            mapPath = "maps/skirmish/test.tmx",
            maxDimensionPx = 64,
            readResource = { path -> png.takeIf { path == "tilesets/present.png" } },
            decodeImage = ::decodeMapPreviewImage,
        )
        val background = 0xFF111923.toInt()
        assertEquals(background, rendered.pixels[0])
        assertEquals(0xFF00FF00.toInt(), rendered.pixels[1])
    }

    @Test
    fun rendersTilesetsEmbeddedInTheTmxPropertyWithoutExternalFiles() = runBlocking {
        val image = MapPreviewRaster(1, 1, intArrayOf(0xFF00FF00.toInt()))
        val png = encodeMapPreviewPng(image)
        val wrapped = Base64.getEncoder().encodeToString(png).chunked(64).joinToString("\n")
        val xml = """
            <map orientation="orthogonal" width="1" height="1" tilewidth="1" tileheight="1">
              <tileset firstgid="1" name="export_ground" tilewidth="1" tileheight="1" tilecount="1" columns="1">
                <properties>
                  <property name="embedded_png">$wrapped</property>
                </properties>
                <image source="export_ground.png" width="1" height="1"/>
              </tileset>
              <layer name="Ground" width="1" height="1">
                <data encoding="csv">1</data>
              </layer>
            </map>
        """.trimIndent().encodeToByteArray()
        val rendered = renderMapPreview(
            tmxBytes = xml,
            mapPath = "mods/maps/embedded.tmx",
            maxDimensionPx = 64,
            readResource = { null },
            decodeImage = ::decodeMapPreviewImage,
        )
        assertEquals(0xFF00FF00.toInt(), rendered.pixels[0])
    }

    @Test
    fun rejectsDoctypeAndResourceTraversal() {
        val externalEntity = """
            <!DOCTYPE map [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <map orientation="orthogonal" width="1" height="1" tilewidth="1" tileheight="1">&xxe;</map>
        """.trimIndent().encodeToByteArray()
        assertFails {
            runBlocking {
                renderMapPreview(
                    externalEntity, "maps/skirmish/test.tmx", 64, { null }, ::decodeMapPreviewImage
                )
            }
        }
        // The traversal path itself never survives resolution; only the file name is
        // reused inside the shared tileset directories.
        val candidates = previewResourceCandidates("../../outside.png", "tilesets/sub", "maps/test.tmx")
        assertTrue(candidates.none { ".." in it || it.startsWith("maps/") })
        assertEquals(listOf("tilesets/bitmaps/outside.png", "tilesets/outside.png"), candidates)
    }

    @Test
    fun cachesGeneratedPreviewsAndSpawnsAndBoundsConcurrentRenders() = runBlocking {
        MapPreviewGenerationService.clearCaches()
        val image = MapPreviewRaster(1, 1, intArrayOf(0xFF00FF00.toInt()))
        val png = encodeMapPreviewPng(image)
        val wrapped = Base64.getEncoder().encodeToString(png)
        val xml = """
            <map orientation="orthogonal" width="2" height="2" tilewidth="20" tileheight="20">
              <tileset firstgid="1" name="ground" tilewidth="1" tileheight="1" tilecount="1" columns="1">
                <properties><property name="embedded_png">$wrapped</property></properties>
                <image source="ground.png" width="1" height="1"/>
              </tileset>
              <layer name="Ground" width="2" height="2">
                <data encoding="csv">1,1,1,1</data>
              </layer>
              <objectgroup name="Triggers">
                <object x="20" y="20"><properties>
                  <property name="unit" value="commandCenter"/><property name="team" value="0"/>
                </properties></object>
              </objectgroup>
            </map>
        """.trimIndent().encodeToByteArray()

        val readCount = java.util.concurrent.atomic.AtomicInteger(0)
        val map = GameMap(
            id = 1,
            mapName = "cached_test",
            mapType = com.corrodinggames.rts.gameFramework.network.GameSetupMapType.customMap,
            inputStreamProvider = {
                readCount.incrementAndGet()
                java.io.ByteArrayInputStream(xml)
            },
            enginePath = "mods/maps/cached_test.tmx",
        )
        val service = MapPreviewGenerationService()

        // Each requested dimension bucket is cached independently so output dimensions stay exact.
        val full1 = service.generate(map, maxDimensionPx = 512).getOrThrow()
        assertEquals(1, readCount.get())
        val full2 = service.generate(map, maxDimensionPx = 512).getOrThrow()
        assertEquals(full1.imageCacheKey, full2.imageCacheKey)
        assertEquals(1, readCount.get(), "Repeated 512px preview request must hit cache")

        val thumb1 = service.generate(map, maxDimensionPx = 256).getOrThrow()
        assertEquals(2, readCount.get(), "Distinct 256px size bucket must render at its own size")
        val thumb2 = service.generate(map, maxDimensionPx = 256).getOrThrow()
        assertEquals(thumb1.imageCacheKey, thumb2.imageCacheKey)
        assertEquals(2, readCount.get(), "Repeated 256px preview request must hit cache")

        // Spawn positions should also be cached across repeated selections.
        val spawns1 = service.spawnPositions(map)
        val spawns2 = service.spawnPositions(map)
        assertEquals(1, spawns1.size)
        assertEquals(spawns1, spawns2)
        assertEquals(3, readCount.get(), "Second spawnPositions call must hit cache")

        // clearCaches must drop both caches.
        MapPreviewGenerationService.clearCaches()
        service.spawnPositions(map)
        assertEquals(4, readCount.get())
        MapPreviewGenerationService.clearCaches()
    }
}
