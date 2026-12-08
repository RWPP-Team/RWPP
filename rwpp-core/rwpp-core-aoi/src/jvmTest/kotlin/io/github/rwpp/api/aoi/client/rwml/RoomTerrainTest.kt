package io.github.rwpp.api.aoi.client.rwml

import io.github.rwpp.api.aoi.core.AssetSource
import java.nio.file.Files
import java.util.Base64
import kotlin.test.*
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

class RoomTerrainTest {
    @Test
    fun visibilityProtectionRequiresNativeSkirmishAndKnownTriggers() {
        fun validate(mode: String, trigger: String) = AoiRoomMaps.validateVisibilityMap(
            """<map><objectgroup name="Triggers">
                <object name="map_info"><properties><property name="type" value="$mode"/></properties></object>
                $trigger</objectgroup></map>""".trimIndent().byteInputStream(),
        )
        validate("skirmish", """<object name="rally" type="move"/>""")
        assertFailsWith<IllegalArgumentException> { validate("survival", "") }
        assertFailsWith<IllegalArgumentException> { validate("skirmish", """<object name="reinforce" type="unitAdd"/>""") }
        assertFailsWith<IllegalArgumentException> { validate("skirmish", """<object name="bonus" class="changeCredits"/>""") }
    }

    @Test
    fun mapTransformsRetainTerrainAndDropHostObjectsAndUnitTiles() {
        val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIHWP4z8DwHwAFgAI/ScLttAAAAABJRU5ErkJggg==")
        val tileset = """
            <tileset tilewidth="20" tileheight="20" tilecount="2" columns="2">
                <image source="probe.png"/>
                <tile id="0"><properties><property name="water" value="true"/></properties></tile>
                <tile id="1"><properties><property name="customUnit" value="private-builder"/></properties></tile>
            </tileset>
        """.trimIndent().encodeToByteArray()
        val assets = AssetSource { name -> when (name) {
            "tilesets/probe.tsx" -> tileset
            "tilesets/probe.png" -> png
            else -> null
        } }
        val dir = Files.createTempDirectory("aoi-terrain-test-")
        val source = dir.resolve("private.tmx")
        val dest = dir.resolve("public.tmx")
        try {
            Files.writeString(source, """
                <map orientation="orthogonal" width="1" height="1" tilewidth="20" tileheight="20">
                    <tileset firstgid="1" source="probe.tsx"/>
                    <layer name="Ground" width="1" height="1"><data encoding="csv">1</data></layer>
                    <layer name="Units" width="1" height="1"><data encoding="csv">2</data></layer>
                    <objectgroup name="Triggers"><object name="private-trigger"/></objectgroup>
                </map>
            """.trimIndent())
            TerrainMapSanitizer.sanitizeForRoom(source, dest, assets)
            val xml = Files.readString(dest)
            assertTrue(xml.contains("embedded_png"))
            assertTrue(xml.contains("name=\"water\""))
            assertFalse(xml.contains("private-builder"))
            assertFalse(xml.contains("private-trigger"))
            val parsed = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(dest.toFile())
            val layers = parsed.getElementsByTagName("layer")
            val units = (0 until layers.length).map { layers.item(it) as Element }.single { it.getAttribute("name") == "Units" }
            val data = units.getElementsByTagName("data").item(0).textContent
            val decoded = java.util.zip.InflaterInputStream(Base64.getDecoder().decode(data).inputStream()).use { it.readAllBytes() }
            assertContentEquals(ByteArray(4), decoded)
        } finally {
            Files.deleteIfExists(dest)
            Files.deleteIfExists(source)
            Files.deleteIfExists(dir)
        }
    }
}
