/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/tmx/serialize.ts), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.tmx

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.roundToLong

/**
 * Writes a map the game reads directly:
 *  - layer data as base64 + zlib (Layer.a() accepts gzip, zlib and uncompressed),
 *  - built-in tilesets reference only the bitmap file name,
 *  - custom tilesets carry their PNG in the `embedded_png` property (TileSet.a() [EMBED]),
 *  - external `.tsx` references are kept unchanged.
 */
object TmxSerializer {
    fun serialize(map: TmxMap): String {
        val xml = Xml()
        xml.line("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        val attributes = buildList {
            add("version=\"${esc(map.version.ifBlank { "1.2" })}\"")
            map.tiledVersion?.let { add("tiledversion=\"${esc(it)}\"") }
            add("orientation=\"orthogonal\"")
            add("renderorder=\"${esc(map.renderOrder.ifBlank { "right-down" })}\"")
            add("width=\"${map.width}\"")
            add("height=\"${map.height}\"")
            add("tilewidth=\"${map.tileWidth}\"")
            add("tileheight=\"${map.tileHeight}\"")
            add("nextobjectid=\"${map.nextObjectId}\"")
        }
        xml.line("<map ${attributes.joinToString(" ")}${extra(map.extraAttrs)}>")
        xml.indent++
        // Map, layer and object-group properties are read only from the value attribute.
        writeProperties(xml, map.properties, allowTextNode = false)
        for (tileset in map.tilesets) writeTileset(xml, tileset)
        for (item in map.layers) writeLayerItem(xml, item)
        xml.indent--
        xml.line("</map>")
        return xml.toString() + "\n"
    }

    /** Writes a standalone Tiled `.tsx` file for a tileset definition. */
    fun serializeTsx(tileset: TmxTileset, imageSourceOverride: String? = null, includeEmbeddedPng: Boolean = false): String {
        val xml = Xml()
        xml.line("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        val attributes = mutableListOf(
            "version=\"1.10\"",
            "name=\"${esc(tileset.name)}\"",
            "tilewidth=\"${tileset.tileWidth}\"",
            "tileheight=\"${tileset.tileHeight}\"",
        )
        if (tileset.spacing != 0) attributes += "spacing=\"${tileset.spacing}\""
        if (tileset.margin != 0) attributes += "margin=\"${tileset.margin}\""
        if (tileset.tileCount > 0) attributes += "tilecount=\"${tileset.tileCount}\""
        if (tileset.columns > 0) attributes += "columns=\"${tileset.columns}\""
        xml.line("<tileset ${attributes.joinToString(" ")}${extra(tileset.extraAttrs)}>")
        xml.indent++
        val properties = TmxProperties(tileset.properties)
        if (!includeEmbeddedPng || tileset.builtin) properties.remove(TmxTileset.EMBEDDED_PNG)
        writeProperties(xml, properties, allowTextNode = true)
        val imgSrc = (imageSourceOverride ?: tileset.imageSource.ifBlank { tileset.image }).trim()
        if (imgSrc.isNotEmpty()) {
            val image = mutableListOf("source=\"${esc(imgSrc)}\"")
            tileset.imageTrans?.let { image += "trans=\"${esc(it)}\"" }
            if (tileset.imageWidth > 0) image += "width=\"${tileset.imageWidth}\""
            if (tileset.imageHeight > 0) image += "height=\"${tileset.imageHeight}\""
            xml.line("<image ${image.joinToString(" ")}/>")
        }
        for ((id, tileProperties) in tileset.tileProperties) {
            if (tileProperties.isEmpty()) continue
            xml.line("<tile id=\"$id\">")
            xml.indent++
            writeProperties(xml, tileProperties, allowTextNode = false)
            xml.indent--
            xml.line("</tile>")
        }
        xml.indent--
        xml.line("</tileset>")
        return xml.toString() + "\n"
    }

    private fun writeLayerItem(xml: Xml, item: TmxLayerItem) {
        when (item) {
            is TmxTileLayer -> writeLayer(xml, item)
            is TmxObjectGroup -> writeObjectGroup(xml, item)
            is TmxImageLayer -> writeImageLayer(xml, item)
            is TmxGroupLayer -> writeGroupLayer(xml, item)
        }
    }

    fun encodeLayerData(data: IntArray): String {
        val raw = ByteArray(data.size * 4)
        for (index in data.indices) {
            val value = data[index]
            val offset = index * 4
            raw[offset] = value.toByte()
            raw[offset + 1] = (value ushr 8).toByte()
            raw[offset + 2] = (value ushr 16).toByte()
            raw[offset + 3] = (value ushr 24).toByte()
        }
        val output = ByteArrayOutputStream(raw.size / 4 + 64)
        DeflaterOutputStream(output, Deflater(Deflater.BEST_COMPRESSION)).use { it.write(raw) }
        return Base64.getEncoder().encodeToString(output.toByteArray())
    }

    private fun writeTileset(xml: Xml, tileset: TmxTileset) {
        val source = tileset.source
        if (source != null) {
            xml.line("<tileset firstgid=\"${tileset.firstGid}\" source=\"${esc(source)}\"/>")
            return
        }
        val attributes = mutableListOf("firstgid=\"${tileset.firstGid}\"", "name=\"${esc(tileset.name)}\"")
        attributes += "tilewidth=\"${tileset.tileWidth}\""
        attributes += "tileheight=\"${tileset.tileHeight}\""
        if (tileset.spacing != 0) attributes += "spacing=\"${tileset.spacing}\""
        if (tileset.margin != 0) attributes += "margin=\"${tileset.margin}\""
        if (tileset.tileCount > 0) attributes += "tilecount=\"${tileset.tileCount}\""
        if (tileset.columns > 0) attributes += "columns=\"${tileset.columns}\""
        xml.line("<tileset ${attributes.joinToString(" ")}${extra(tileset.extraAttrs)}>")
        xml.indent++
        val properties = TmxProperties(tileset.properties)
        // Built-in bitmaps are loaded by the game itself; never duplicate them into the map.
        if (tileset.builtin) properties.remove(TmxTileset.EMBEDDED_PNG)
        writeProperties(xml, properties, allowTextNode = true)
        if (tileset.image.isNotEmpty()) {
            val image = mutableListOf("source=\"${esc(tileset.imageSource.ifBlank { tileset.image })}\"")
            tileset.imageTrans?.let { image += "trans=\"${esc(it)}\"" }
            if (tileset.imageWidth > 0) image += "width=\"${tileset.imageWidth}\""
            if (tileset.imageHeight > 0) image += "height=\"${tileset.imageHeight}\""
            xml.line("<image ${image.joinToString(" ")}/>")
        }
        for ((id, tileProperties) in tileset.tileProperties) {
            if (tileProperties.isEmpty()) continue
            xml.line("<tile id=\"$id\">")
            xml.indent++
            writeProperties(xml, tileProperties, allowTextNode = false)
            xml.indent--
            xml.line("</tile>")
        }
        xml.indent--
        xml.line("</tileset>")
    }

    private fun writeLayer(xml: Xml, layer: TmxTileLayer) {
        val attributes = mutableListOf("name=\"${esc(layer.name)}\"", "width=\"${layer.width}\"", "height=\"${layer.height}\"")
        if (!layer.visible) attributes += "visible=\"0\""
        if (layer.opacity != 1f) attributes += "opacity=\"${number(layer.opacity.toDouble())}\""
        xml.line("<layer ${attributes.joinToString(" ")}${extra(layer.extraAttrs)}>")
        xml.indent++
        writeProperties(xml, layer.properties, allowTextNode = false)
        xml.line("<data encoding=\"base64\" compression=\"zlib\">")
        xml.raw(encodeLayerData(layer.data))
        xml.line("</data>")
        xml.indent--
        xml.line("</layer>")
    }

    private fun writeObject(xml: Xml, obj: TmxObject) {
        val attributes = mutableListOf("id=\"${obj.id}\"")
        if (obj.name.isNotEmpty()) attributes += "name=\"${esc(obj.name)}\""
        if (obj.type.isNotEmpty()) attributes += "type=\"${esc(obj.type)}\""
        obj.gid?.let { attributes += "gid=\"${it.toLong() and 0xFFFF_FFFFL}\"" }
        obj.template?.takeIf { it.isNotBlank() }?.let { attributes += "template=\"${esc(it)}\"" }
        attributes += "x=\"${number(obj.x)}\""
        attributes += "y=\"${number(obj.y)}\""
        if (obj.width != 0.0) attributes += "width=\"${number(obj.width)}\""
        if (obj.height != 0.0) attributes += "height=\"${number(obj.height)}\""
        obj.rotation?.let { attributes += "rotation=\"${number(it)}\"" }
        if (!obj.visible) attributes += "visible=\"0\""
        val hasShape = obj.polygon != null || obj.polyline != null || obj.text != null || obj.point || obj.ellipse
        val hasImage = !obj.imageSource.isNullOrBlank()
        val head = "<object ${attributes.joinToString(" ")}${extra(obj.extraAttrs)}"
        if (obj.properties.isEmpty() && !hasShape && !hasImage) {
            xml.line("$head/>")
            return
        }
        xml.line("$head>")
        xml.indent++
        // Object properties (maps/a.java) accept either the value attribute or a text node.
        writeProperties(xml, obj.properties, allowTextNode = true)
        when {
            obj.polygon != null -> xml.line("<polygon points=\"${formatPoints(obj.polygon!!)}\"/>")
            obj.polyline != null -> xml.line("<polyline points=\"${formatPoints(obj.polyline!!)}\"/>")
            obj.text != null -> writeTextElement(xml, obj.text!!)
            obj.point -> xml.line("<point/>")
            obj.ellipse -> xml.line("<ellipse/>")
        }
        obj.imageSource?.takeIf { it.isNotBlank() }?.let { xml.line("<image source=\"${esc(it)}\"/>") }
        xml.indent--
        xml.line("</object>")
    }

    private fun formatPoints(points: List<TmxPoint>): String =
        points.joinToString(" ") { "${number(it.x)},${number(it.y)}" }

    private fun writeTextElement(xml: Xml, text: TmxText) {
        val attributes = mutableListOf<String>()
        text.fontFamily?.let { attributes += "fontfamily=\"${esc(it)}\"" }
        text.pixelSize?.let { attributes += "pixelsize=\"$it\"" }
        if (text.wrap) attributes += "wrap=\"1\""
        text.color?.let { attributes += "color=\"${esc(it)}\"" }
        if (text.bold) attributes += "bold=\"1\""
        if (text.italic) attributes += "italic=\"1\""
        if (text.underline) attributes += "underline=\"1\""
        if (text.strikeout) attributes += "strikeout=\"1\""
        if (!text.kerning) attributes += "kerning=\"0\""
        text.halign?.let { attributes += "halign=\"${esc(it)}\"" }
        text.valign?.let { attributes += "valign=\"${esc(it)}\"" }
        val attrPart = if (attributes.isEmpty()) "" else " " + attributes.joinToString(" ")
        xml.line("<text$attrPart${extra(text.extraAttrs)}>${escText(text.text)}</text>")
    }

    private fun writeImageLayer(xml: Xml, layer: TmxImageLayer) {
        val attributes = mutableListOf("name=\"${esc(layer.name)}\"")
        if (layer.offsetX != 0.0) attributes += "offsetx=\"${number(layer.offsetX)}\""
        if (layer.offsetY != 0.0) attributes += "offsety=\"${number(layer.offsetY)}\""
        if (layer.parallaxX != 1.0) attributes += "parallaxx=\"${number(layer.parallaxX)}\""
        if (layer.parallaxY != 1.0) attributes += "parallaxy=\"${number(layer.parallaxY)}\""
        if (layer.repeatX) attributes += "repeatx=\"1\""
        if (layer.repeatY) attributes += "repeaty=\"1\""
        layer.tintColor?.let { attributes += "tintcolor=\"${esc(it)}\"" }
        if (!layer.visible) attributes += "visible=\"0\""
        if (layer.opacity != 1f) attributes += "opacity=\"${number(layer.opacity.toDouble())}\""
        val hasImage = layer.imageSource.isNotEmpty() || layer.imageWidth > 0 || layer.imageHeight > 0 ||
            layer.imageDataText != null || layer.imageTrans != null || layer.imageTransPresent || layer.imageExtraAttrs.isNotEmpty()
        val head = "<imagelayer ${attributes.joinToString(" ")}${extra(layer.extraAttrs)}"
        if (layer.properties.isEmpty() && !hasImage) {
            xml.line("$head/>")
            return
        }
        xml.line("$head>")
        xml.indent++
        writeProperties(xml, layer.properties, allowTextNode = true)
        if (hasImage) {
            val imageAttrs = mutableListOf<String>()
            layer.imageFormat?.let { imageAttrs += "format=\"${esc(it)}\"" }
            if (layer.imageSource.isNotEmpty()) imageAttrs += "source=\"${esc(layer.imageSource)}\""
            if (layer.imageTrans != null) {
                imageAttrs += "trans=\"${esc(layer.imageTrans!!)}\""
            } else if (layer.imageTransPresent) {
                imageAttrs += "trans=\"\""
            }
            if (layer.imageWidth > 0) imageAttrs += "width=\"${layer.imageWidth}\""
            if (layer.imageHeight > 0) imageAttrs += "height=\"${layer.imageHeight}\""
            val imgAttrText = if (imageAttrs.isEmpty()) "" else " " + imageAttrs.joinToString(" ")
            val dataText = layer.imageDataText
            if (dataText != null) {
                xml.line("<image$imgAttrText${extra(layer.imageExtraAttrs)}>")
                xml.indent++
                val enc = layer.imageDataEncoding?.let { " encoding=\"${esc(it)}\"" }.orEmpty()
                xml.line("<data$enc>")
                xml.raw(dataText)
                xml.line("</data>")
                xml.indent--
                xml.line("</image>")
            } else {
                xml.line("<image$imgAttrText${extra(layer.imageExtraAttrs)}/>")
            }
        }
        xml.indent--
        xml.line("</imagelayer>")
    }

    private fun writeGroupLayer(xml: Xml, group: TmxGroupLayer) {
        val attributes = mutableListOf("name=\"${esc(group.name)}\"")
        if (group.offsetX != 0.0) attributes += "offsetx=\"${number(group.offsetX)}\""
        if (group.offsetY != 0.0) attributes += "offsety=\"${number(group.offsetY)}\""
        if (group.parallaxX != 1.0) attributes += "parallaxx=\"${number(group.parallaxX)}\""
        if (group.parallaxY != 1.0) attributes += "parallaxy=\"${number(group.parallaxY)}\""
        group.tintColor?.let { attributes += "tintcolor=\"${esc(it)}\"" }
        if (!group.visible) attributes += "visible=\"0\""
        if (group.opacity != 1f) attributes += "opacity=\"${number(group.opacity.toDouble())}\""
        xml.line("<group ${attributes.joinToString(" ")}${extra(group.extraAttrs)}>")
        xml.indent++
        writeProperties(xml, group.properties, allowTextNode = false)
        for (child in group.layers) writeLayerItem(xml, child)
        xml.indent--
        xml.line("</group>")
    }

    private fun writeObjectGroup(xml: Xml, group: TmxObjectGroup) {
        val attributes = mutableListOf("name=\"${esc(group.name)}\"")
        group.color?.let { attributes += "color=\"${esc(it)}\"" }
        if (!group.visible) attributes += "visible=\"0\""
        if (group.opacity != 1f) attributes += "opacity=\"${number(group.opacity.toDouble())}\""
        xml.line("<objectgroup ${attributes.joinToString(" ")}${extra(group.extraAttrs)}>")
        xml.indent++
        writeProperties(xml, group.properties, allowTextNode = false)
        for (obj in group.objects) writeObject(xml, obj)
        xml.indent--
        xml.line("</objectgroup>")
    }

    private fun writeProperties(xml: Xml, properties: Map<String, String>, allowTextNode: Boolean) {
        if (properties.isEmpty()) return
        xml.line("<properties>")
        xml.indent++
        for ((key, value) in properties) {
            if (allowTextNode && ('\n' in value || value.length > 512)) {
                xml.line("<property name=\"${esc(key)}\">${escText(value)}</property>")
            } else {
                xml.line("<property name=\"${esc(key)}\" value=\"${esc(value)}\"/>")
            }
        }
        xml.indent--
        xml.line("</properties>")
    }

    private fun extra(attributes: Map<String, String>): String =
        attributes.entries.joinToString("") { (key, value) -> " $key=\"${esc(value)}\"" }

    private fun esc(text: String): String {
        val out = StringBuilder(text.length + 8)
        for (char in text) when (char) {
            '&' -> out.append("&amp;")
            '<' -> out.append("&lt;")
            '>' -> out.append("&gt;")
            '"' -> out.append("&quot;")
            // Attribute normalization would turn these into spaces; keep them as references.
            '\r' -> out.append("&#13;")
            '\n' -> out.append("&#10;")
            '\t' -> out.append("&#9;")
            else -> out.append(char)
        }
        return out.toString()
    }

    private fun escText(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    internal fun number(value: Double): String {
        if (value == Math.rint(value) && kotlin.math.abs(value) < 1e15) return value.toLong().toString()
        val rounded = (value * 100000).roundToLong() / 100000.0
        return if (rounded == Math.rint(rounded)) rounded.toLong().toString() else rounded.toBigDecimal().stripTrailingZeros().toPlainString()
    }

    private class Xml {
        private val builder = StringBuilder(4096)
        var indent = 0
        private var first = true
        fun line(text: String) {
            newline()
            repeat(indent) { builder.append(' ') }
            builder.append(text)
        }
        fun raw(text: String) {
            newline()
            builder.append(text)
        }
        private fun newline() {
            if (!first) builder.append('\n')
            first = false
        }
        override fun toString(): String = builder.toString()
    }
}
