/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/tmx/parse.ts), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.tmx

import io.github.rwpp.api.game.map.parsePreviewXml
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import org.w3c.dom.Element

/** A user-facing TMX problem; [key] names an i18n message and [args] fill its placeholders. */
class TmxFormatException(val key: String, vararg val args: Any?) :
    RuntimeException("$key ${args.joinToString()}")

/** Resolves `<tileset source="...">` to a definition; the returned firstGid/source are replaced. */
fun interface ExternalTilesetResolver {
    fun resolve(source: String): TmxTileset?
}

object TmxParser {
    private const val MAX_CELLS = 16_000_000L

    fun parse(bytes: ByteArray, resolver: ExternalTilesetResolver? = null): TmxMap {
        val document = try {
            parsePreviewXml(stripXmlDeclaration(bytes))
        } catch (failure: Exception) {
            throw TmxFormatException("mapeditor.error.xml", failure.message.orEmpty().take(200))
        }
        val root = document.documentElement
        if (root.tagName != "map") throw TmxFormatException("mapeditor.error.notMap")
        val orientation = root.attr("orientation")
        if (orientation != "orthogonal") throw TmxFormatException("mapeditor.error.orientation", orientation)
        if (root.attr("infinite", "0") != "0") throw TmxFormatException("mapeditor.error.infinite")

        val map = TmxMap(
            version = root.attr("version", "1.2"),
            tiledVersion = root.getAttribute("tiledversion").takeIf { root.hasAttribute("tiledversion") },
            renderOrder = root.attr("renderorder", "right-down"),
            width = root.dimension("width"),
            height = root.dimension("height"),
            tileWidth = root.dimension("tilewidth", 20),
            tileHeight = root.dimension("tileheight", 20),
            nextObjectId = root.intAttr("nextobjectid", 1),
            properties = parseProperties(root),
            extraAttrs = root.extraAttrs(
                "version", "tiledversion", "orientation", "renderorder", "width", "height",
                "tilewidth", "tileheight", "nextobjectid",
            ),
        )
        if (map.width.toLong() * map.height > MAX_CELLS) throw TmxFormatException("mapeditor.error.tooLarge")

        for (child in root.childElements()) {
            when (child.tagName) {
                "tileset" -> {
                    val firstGid = child.intAttr("firstgid", 1)
                    val source = child.getAttribute("source").takeIf { child.hasAttribute("source") && it.isNotBlank() }
                    if (source != null) {
                        val resolved = resolver?.resolve(source)
                        map.tilesets += resolved?.copyDefinition(firstGid = firstGid, source = source)
                            ?: TmxTileset(
                                firstGid = firstGid,
                                name = basename(source).removeSuffix(".tsx").removeSuffix(".TSX"),
                                source = source,
                                tileWidth = map.tileWidth,
                                tileHeight = map.tileHeight,
                            ).also { it.missing = true }
                    } else {
                        map.tilesets += parseTilesetElement(child, firstGid)
                    }
                }
                "layer" -> map.layers += parseLayer(child)
                "objectgroup" -> map.layers += parseObjectGroup(child)
                "imagelayer" -> map.layers += parseImageLayer(child)
                "group" -> map.layers += parseGroupLayer(child)
            }
        }
        map.fixNextObjectId()
        return map
    }

    /** Parses a standalone `.tsx` document into a tileset definition. */
    fun parseTsx(bytes: ByteArray): TmxTileset {
        val root = parsePreviewXml(stripXmlDeclaration(bytes)).documentElement
        if (root.tagName != "tileset") throw TmxFormatException("mapeditor.error.notTileset")
        return parseTilesetElement(root, 1)
    }

    /**
     * Strips UTF-8 BOM, leading whitespace, and any leading `<?xml ...?>` declaration.
     * Rusted Warfare's built-in map exporter can emit non-standard `version='1'` declarations
     * that strict JAXP parsers reject.
     */
    private fun stripXmlDeclaration(bytes: ByteArray): ByteArray {
        var start = 0
        // Skip UTF-8 BOM (EF BB BF)
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            start = 3
        }
        while (start < bytes.size && bytes[start].toInt().let { it == ' '.code || it == '\t'.code || it == '\r'.code || it == '\n'.code }) {
            start++
        }
        if (start + 5 <= bytes.size &&
            bytes[start] == '<'.code.toByte() &&
            bytes[start + 1] == '?'.code.toByte() &&
            (bytes[start + 2] == 'x'.code.toByte() || bytes[start + 2] == 'X'.code.toByte()) &&
            (bytes[start + 3] == 'm'.code.toByte() || bytes[start + 3] == 'M'.code.toByte()) &&
            (bytes[start + 4] == 'l'.code.toByte() || bytes[start + 4] == 'L'.code.toByte())
        ) {
            var end = start + 5
            while (end + 1 < bytes.size) {
                if (bytes[end] == '?'.code.toByte() && bytes[end + 1] == '>'.code.toByte()) {
                    start = end + 2
                    while (start < bytes.size && bytes[start].toInt().let { it == ' '.code || it == '\t'.code || it == '\r'.code || it == '\n'.code }) {
                        start++
                    }
                    return bytes.copyOfRange(start, bytes.size)
                }
                end++
            }
        }
        return if (start == 0) bytes else bytes.copyOfRange(start, bytes.size)
    }

    fun parseTilesetElement(element: Element, firstGid: Int): TmxTileset {
        val image = element.childElements().firstOrNull { it.tagName == "image" }
        val imageSource = image?.attr("source")?.trim().orEmpty()
        val tileset = TmxTileset(
            firstGid = firstGid,
            name = element.attr("name"),
            tileWidth = element.intAttr("tilewidth", 20),
            tileHeight = element.intAttr("tileheight", 20),
            spacing = element.intAttr("spacing", 0),
            margin = element.intAttr("margin", 0),
            tileCount = element.intAttr("tilecount", 0),
            columns = element.intAttr("columns", 0),
            image = basename(imageSource),
            imageSource = imageSource,
            imageWidth = image?.intAttr("width", 0) ?: 0,
            imageHeight = image?.intAttr("height", 0) ?: 0,
            imageTrans = image?.getAttribute("trans")?.takeIf { image.hasAttribute("trans") && it.isNotBlank() },
            properties = parseProperties(element),
            extraAttrs = element.extraAttrs(
                "firstgid", "source", "name", "tilewidth", "tileheight", "spacing", "margin", "tilecount", "columns",
            ),
        )
        for (tile in element.childElements()) {
            if (tile.tagName != "tile") continue
            val id = tile.intAttr("id", -1)
            if (id < 0) continue
            val properties = parseProperties(tile)
            if (properties.isNotEmpty()) tileset.tileProperties[id] = properties
        }
        return tileset
    }

    /** Reads `<properties>`; values without a `value` attribute come from the text node (embedded_png). */
    fun parseProperties(parent: Element): TmxProperties {
        val properties = TmxProperties()
        for (group in parent.childElements()) {
            if (group.tagName != "properties") continue
            for (property in group.childElements()) {
                if (property.tagName != "property" || !property.hasAttribute("name")) continue
                val value = if (property.hasAttribute("value")) property.getAttribute("value") else property.textContent.orEmpty()
                properties[property.getAttribute("name")] = value
            }
        }
        return properties
    }

    private fun parseLayer(element: Element): TmxTileLayer {
        val width = element.dimension("width")
        val height = element.dimension("height")
        val name = element.attr("name")
        val data = element.childElements().firstOrNull { it.tagName == "data" }
            ?: throw TmxFormatException("mapeditor.error.noData", name)
        val gids = try {
            decodeLayerData(data, width, height)
        } catch (failure: TmxFormatException) {
            throw TmxFormatException("mapeditor.error.layer", name, readableDetail(failure))
        }
        return TmxTileLayer(
            name = name,
            width = width,
            height = height,
            data = gids,
            visible = element.attr("visible", "1") != "0",
            opacity = element.floatAttr("opacity", 1f),
            properties = parseProperties(element),
            extraAttrs = element.extraAttrs("name", "width", "height", "visible", "opacity"),
        )
    }

    private fun readableDetail(failure: TmxFormatException): String =
        failure.args.joinToString(" ") { it.toString() }.ifBlank { failure.key.substringAfterLast('.') }

    fun decodeLayerData(data: Element, width: Int, height: Int): IntArray {
        val encoding = data.attr("encoding")
        val compression = data.attr("compression")
        val expected = width * height
        if (data.childElements().any { it.tagName == "chunk" }) throw TmxFormatException("mapeditor.error.infinite")
        if (encoding != "base64" && compression.isNotEmpty()) throw TmxFormatException("mapeditor.error.compression", compression)
        fun check(actual: Int) {
            if (actual != expected) throw TmxFormatException("mapeditor.error.count", expected, actual)
        }
        return when (encoding) {
            "csv" -> decodeCsvLayerData(data.textContent.orEmpty(), expected)
            "base64" -> {
                val compressed = try {
                    Base64.getMimeDecoder().decode(data.textContent.orEmpty().trim())
                } catch (failure: IllegalArgumentException) {
                    throw TmxFormatException("mapeditor.error.base64")
                }
                val bytes = when (compression) {
                    "" -> compressed
                    "gzip" -> inflate(GZIPInputStream(ByteArrayInputStream(compressed)), expected)
                    "zlib" -> inflate(InflaterInputStream(ByteArrayInputStream(compressed)), expected)
                    else -> throw TmxFormatException("mapeditor.error.compression", compression)
                }
                if (bytes.size % 4 != 0) throw TmxFormatException("mapeditor.error.count", expected, bytes.size / 4.0)
                check(bytes.size / 4)
                IntArray(expected) { index ->
                    val offset = index * 4
                    (bytes[offset].toInt() and 0xFF) or
                        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                        ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                        ((bytes[offset + 3].toInt() and 0xFF) shl 24)
                }
            }
            "" -> {
                val tiles = data.childElements().filter { it.tagName == "tile" }
                check(tiles.size)
                IntArray(tiles.size) { parseGid(tiles[it].attr("gid", "0")) }
            }
            else -> throw TmxFormatException("mapeditor.error.encoding", encoding)
        }
    }

    private fun inflate(input: InputStream, expectedCells: Int): ByteArray = input.use { stream ->
        val limit = expectedCells.toLong() * 4 + 1
        val output = ByteArrayOutputStream(minOf(limit, 64L * 1024 * 1024).toInt())
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = try {
                stream.read(buffer)
            } catch (failure: java.io.IOException) {
                throw TmxFormatException("mapeditor.error.inflate")
            }
            if (read < 0) break
            total += read
            if (total > limit) throw TmxFormatException("mapeditor.error.count", expectedCells, "> $expectedCells")
            output.write(buffer, 0, read)
        }
        output.toByteArray()
    }

    private fun decodeCsvLayerData(text: String, expected: Int): IntArray {
        val result = IntArray(expected)
        val len = text.length
        var pos = 0
        var count = 0
        while (pos < len) {
            while (pos < len && text[pos] <= ' ') pos++
            if (pos >= len) break
            val start = pos
            var value = 0L
            while (pos < len && text[pos] != ',' && text[pos] > ' ') {
                val c = text[pos]
                if (c < '0' || c > '9') {
                    val tokenEnd = text.indexOf(',', start).let { if (it < 0) len else it }
                    throw TmxFormatException("mapeditor.error.gid", text.substring(start, tokenEnd).trim())
                }
                value = value * 10L + (c - '0')
                if (value > 0xFFFF_FFFFL) {
                    val tokenEnd = text.indexOf(',', start).let { if (it < 0) len else it }
                    throw TmxFormatException("mapeditor.error.gid", text.substring(start, tokenEnd).trim())
                }
                pos++
            }
            if (pos == start) {
                throw TmxFormatException("mapeditor.error.gid", "")
            }
            if (count >= expected) {
                throw TmxFormatException("mapeditor.error.count", expected, count + 1)
            }
            result[count++] = value.toInt()
            while (pos < len && text[pos] <= ' ') pos++
            if (pos < len) {
                if (text[pos] == ',') {
                    pos++
                } else {
                    val tokenEnd = text.indexOf(',', start).let { if (it < 0) len else it }
                    throw TmxFormatException("mapeditor.error.gid", text.substring(start, tokenEnd).trim())
                }
            }
        }
        if (count != expected) throw TmxFormatException("mapeditor.error.count", expected, count)
        return result
    }

    private fun parseGid(text: String): Int {
        val trimmed = text.trim()
        val value = trimmed.toLongOrNull()
        if (value == null || value < 0 || value > 0xFFFF_FFFFL || trimmed.any { !it.isDigit() }) {
            throw TmxFormatException("mapeditor.error.gid", trimmed)
        }
        return value.toInt()
    }

    private fun parseObject(element: Element): TmxObject {
        val label = element.attr("name").ifBlank { element.attr("id") }
        fun geometry(name: String): Double {
            if (!element.hasAttribute(name)) return 0.0
            val raw = element.getAttribute(name)
            val value = raw.trim().toDoubleOrNull()
            if (value == null || !value.isFinite() || (name in setOf("width", "height") && value < 0)) {
                throw TmxFormatException("mapeditor.error.objectGeometry", label, name, raw)
            }
            return value
        }
        val children = element.childElements()
        val polygonEl = children.firstOrNull { it.tagName == "polygon" }
        val polylineEl = children.firstOrNull { it.tagName == "polyline" }
        val textEl = children.firstOrNull { it.tagName == "text" }
        val imageEl = children.firstOrNull { it.tagName == "image" }
        val polygon = polygonEl?.let { parsePoints(it.attr("points"), label, "polygon") }
        val polyline = polylineEl?.let { parsePoints(it.attr("points"), label, "polyline") }
        val textObj = textEl?.let { parseTextElement(it) }
        return TmxObject(
            id = element.intAttr("id", 0),
            name = element.attr("name"),
            type = element.attr("type").ifEmpty { element.attr("class") },
            x = geometry("x"),
            y = geometry("y"),
            width = geometry("width"),
            height = geometry("height"),
            rotation = if (element.hasAttribute("rotation")) geometry("rotation") else null,
            gid = if (element.hasAttribute("gid")) parseGid(element.getAttribute("gid")) else null,
            visible = element.attr("visible", "1") != "0",
            properties = parseProperties(element),
            point = children.any { it.tagName == "point" },
            ellipse = children.any { it.tagName == "ellipse" },
            polygon = polygon,
            polyline = polyline,
            text = textObj,
            template = element.getAttribute("template").takeIf { element.hasAttribute("template") && it.isNotBlank() },
            imageSource = imageEl?.attr("source")?.takeIf { it.isNotBlank() },
            extraAttrs = element.extraAttrs(
                "id", "name", "type", "class", "x", "y", "width", "height", "rotation", "visible", "gid", "template",
            ),
        )
    }

    private fun parsePoints(raw: String, label: String, shape: String): MutableList<TmxPoint> {
        val tokens = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return ArrayList()
        val result = ArrayList<TmxPoint>(tokens.size)
        for (token in tokens) {
            val comma = token.indexOf(',')
            if (comma <= 0 || comma == token.lastIndex) {
                throw TmxFormatException("mapeditor.error.objectGeometry", label, shape, token)
            }
            val px = token.substring(0, comma).toDoubleOrNull()
            val py = token.substring(comma + 1).toDoubleOrNull()
            if (px == null || py == null || !px.isFinite() || !py.isFinite()) {
                throw TmxFormatException("mapeditor.error.objectGeometry", label, shape, token)
            }
            result += TmxPoint(px, py)
        }
        return result
    }

    private fun parseTextElement(element: Element): TmxText = TmxText(
        text = element.textContent.orEmpty(),
        fontFamily = element.getAttribute("fontfamily").takeIf { element.hasAttribute("fontfamily") && it.isNotEmpty() },
        pixelSize = if (element.hasAttribute("pixelsize")) element.intAttr("pixelsize", 16) else null,
        wrap = element.attr("wrap", "0") == "1",
        color = element.getAttribute("color").takeIf { element.hasAttribute("color") && it.isNotEmpty() },
        bold = element.attr("bold", "0") == "1",
        italic = element.attr("italic", "0") == "1",
        underline = element.attr("underline", "0") == "1",
        strikeout = element.attr("strikeout", "0") == "1",
        kerning = element.attr("kerning", "1") != "0",
        halign = element.getAttribute("halign").takeIf { element.hasAttribute("halign") && it.isNotEmpty() },
        valign = element.getAttribute("valign").takeIf { element.hasAttribute("valign") && it.isNotEmpty() },
        extraAttrs = element.extraAttrs(
            "fontfamily", "pixelsize", "wrap", "color", "bold", "italic",
            "underline", "strikeout", "kerning", "halign", "valign",
        ),
    )

    private fun parseImageLayer(element: Element): TmxImageLayer {
        val imageEl = element.childElements().firstOrNull { it.tagName == "image" }
        val dataEl = imageEl?.childElements()?.firstOrNull { it.tagName == "data" }
        val offsetX = if (element.hasAttribute("offsetx")) element.doubleAttr("offsetx", 0.0) else element.doubleAttr("x", 0.0)
        val offsetY = if (element.hasAttribute("offsety")) element.doubleAttr("offsety", 0.0) else element.doubleAttr("y", 0.0)
        return TmxImageLayer(
            name = element.attr("name"),
            visible = element.attr("visible", "1") != "0",
            opacity = element.floatAttr("opacity", 1f),
            offsetX = offsetX,
            offsetY = offsetY,
            parallaxX = element.doubleAttr("parallaxx", 1.0),
            parallaxY = element.doubleAttr("parallaxy", 1.0),
            repeatX = element.attr("repeatx", "0") == "1",
            repeatY = element.attr("repeaty", "0") == "1",
            tintColor = element.getAttribute("tintcolor").takeIf { element.hasAttribute("tintcolor") && it.isNotEmpty() },
            imageSource = imageEl?.attr("source")?.trim().orEmpty(),
            imageFormat = imageEl?.getAttribute("format")?.takeIf { imageEl.hasAttribute("format") && it.isNotEmpty() },
            imageTrans = imageEl?.getAttribute("trans")?.takeIf { imageEl.hasAttribute("trans") && it.isNotEmpty() },
            imageTransPresent = imageEl?.hasAttribute("trans") == true,
            imageWidth = imageEl?.intAttr("width", 0) ?: 0,
            imageHeight = imageEl?.intAttr("height", 0) ?: 0,
            imageExtraAttrs = imageEl?.extraAttrs("source", "format", "trans", "width", "height") ?: TmxProperties(),
            imageDataEncoding = dataEl?.getAttribute("encoding")?.takeIf { dataEl.hasAttribute("encoding") && it.isNotEmpty() },
            imageDataText = dataEl?.textContent?.trim()?.takeIf { it.isNotEmpty() },
            properties = parseProperties(element),
            extraAttrs = element.extraAttrs(
                "name", "visible", "opacity", "offsetx", "offsety", "x", "y",
                "parallaxx", "parallaxy", "repeatx", "repeaty", "tintcolor",
            ),
        )
    }

    private fun parseGroupLayer(element: Element): TmxGroupLayer {
        val children = ArrayList<TmxLayerItem>()
        for (child in element.childElements()) {
            when (child.tagName) {
                "layer" -> children += parseLayer(child)
                "objectgroup" -> children += parseObjectGroup(child)
                "imagelayer" -> children += parseImageLayer(child)
                "group" -> children += parseGroupLayer(child)
            }
        }
        return TmxGroupLayer(
            name = element.attr("name"),
            layers = children,
            visible = element.attr("visible", "1") != "0",
            opacity = element.floatAttr("opacity", 1f),
            offsetX = element.doubleAttr("offsetx", 0.0),
            offsetY = element.doubleAttr("offsety", 0.0),
            parallaxX = element.doubleAttr("parallaxx", 1.0),
            parallaxY = element.doubleAttr("parallaxy", 1.0),
            tintColor = element.getAttribute("tintcolor").takeIf { element.hasAttribute("tintcolor") && it.isNotEmpty() },
            properties = parseProperties(element),
            extraAttrs = element.extraAttrs(
                "name", "visible", "opacity", "offsetx", "offsety",
                "parallaxx", "parallaxy", "tintcolor",
            ),
        )
    }

    private fun parseObjectGroup(element: Element): TmxObjectGroup = TmxObjectGroup(
        name = element.attr("name"),
        objects = element.childElements().filter { it.tagName == "object" }.mapTo(ArrayList()) { parseObject(it) },
        visible = element.attr("visible", "1") != "0",
        opacity = element.floatAttr("opacity", 1f),
        color = element.getAttribute("color").takeIf { element.hasAttribute("color") },
        properties = parseProperties(element),
        extraAttrs = element.extraAttrs("name", "visible", "opacity", "color"),
    )
}

/** Matches GameEngine.k(): drops directories and keeps the file name. */
fun basename(path: String): String = path.substring(maxOf(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1)

internal fun Element.childElements(): List<Element> {
    val nodes = childNodes
    val result = ArrayList<Element>(nodes.length)
    for (index in 0 until nodes.length) (nodes.item(index) as? Element)?.let(result::add)
    return result
}

private fun Element.attr(name: String, default: String = ""): String = if (hasAttribute(name)) getAttribute(name) else default

private fun Element.intAttr(name: String, default: Int): Int =
    getAttribute(name).trim().takeIf { hasAttribute(name) && it.isNotEmpty() }?.toDoubleOrNull()
        ?.takeIf { it.isFinite() }?.toInt() ?: default

private fun Element.floatAttr(name: String, default: Float): Float =
    getAttribute(name).trim().takeIf { hasAttribute(name) && it.isNotEmpty() }?.toFloatOrNull()
        ?.takeIf { it.isFinite() } ?: default

private fun Element.doubleAttr(name: String, default: Double): Double =
    getAttribute(name).trim().takeIf { hasAttribute(name) && it.isNotEmpty() }?.toDoubleOrNull()
        ?.takeIf { it.isFinite() } ?: default

private fun Element.dimension(name: String, default: Int = 0): Int {
    val raw = attr(name, default.toString()).trim()
    val value = raw.toIntOrNull()
    if (value == null || value <= 0) throw TmxFormatException("mapeditor.error.dimension", tagName, attr("name"), name)
    return value
}

private fun Element.extraAttrs(vararg known: String): TmxProperties {
    val result = TmxProperties()
    val attributes = attributes
    for (index in 0 until attributes.length) {
        val attribute = attributes.item(index)
        if (attribute.nodeName !in known) result[attribute.nodeName] = attribute.nodeValue
    }
    return result
}
