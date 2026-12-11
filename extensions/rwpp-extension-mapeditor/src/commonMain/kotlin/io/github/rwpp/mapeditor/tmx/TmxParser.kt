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
                "group", "imagelayer" -> throw TmxFormatException("mapeditor.error.unsupportedLayer", child.tagName, child.attr("name"))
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
        val text = runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull() ?: return bytes
        val cleaned = text.removePrefix("\uFEFF").trimStart()
        val stripped = if (cleaned.startsWith("<?xml", ignoreCase = true)) {
            val end = cleaned.indexOf("?>")
            if (end >= 0) cleaned.substring(end + 2).trimStart() else cleaned
        } else {
            cleaned
        }
        return stripped.toByteArray(Charsets.UTF_8)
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
            "csv" -> {
                val values = data.textContent.orEmpty().trim().removeSuffix(",").split(',')
                check(values.size)
                IntArray(values.size) { parseGid(values[it]) }
            }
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
        val unsupported = element.childElements().firstOrNull { it.tagName in setOf("polygon", "polyline", "text") }
        if (unsupported != null || element.hasAttribute("template")) {
            throw TmxFormatException("mapeditor.error.objectShape", label, unsupported?.tagName ?: "template")
        }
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
            extraAttrs = element.extraAttrs("id", "name", "type", "class", "x", "y", "width", "height", "rotation", "visible", "gid"),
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
