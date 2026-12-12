/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/tmx/types.ts), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.tmx

/**
 * TMX data model for the subset Rusted Warfare reads (TiledMap / TileSet / Layer / ObjectGroup).
 * The model is plain mutable Kotlin so the parser, serializer and validation stay toolkit-free;
 * the editor publishes revisions to Compose instead of observing every field.
 */
typealias TmxProperties = LinkedHashMap<String, String>

fun tmxProperties(vararg pairs: Pair<String, String>): TmxProperties = linkedMapOf(*pairs)

class TmxTileset(
    var firstGid: Int,
    var name: String,
    /** External `.tsx` reference as written in the map; null for inline tilesets. */
    var source: String? = null,
    var tileWidth: Int = 20,
    var tileHeight: Int = 20,
    var spacing: Int = 0,
    var margin: Int = 0,
    var tileCount: Int = 0,
    var columns: Int = 0,
    /** File name of `<image source>`; the game looks it up by name under tilesets/bitmaps. */
    var image: String = "",
    /** The `<image source>` text exactly as read, so inline tilesets keep their original path. */
    var imageSource: String = "",
    var imageWidth: Int = 0,
    var imageHeight: Int = 0,
    /** Transparent color key of `<image trans>`, written back unchanged. */
    var imageTrans: String? = null,
    val properties: TmxProperties = TmxProperties(),
    val tileProperties: java.util.TreeMap<Int, TmxProperties> = java.util.TreeMap(),
    val extraAttrs: TmxProperties = TmxProperties(),
) {
    /** Runtime only: whether the image is a built-in game bitmap (never embedded on save). */
    var builtin: Boolean = false

    /** Runtime only: no image could be resolved for this tileset. */
    var missing: Boolean = false

    /** Runtime only: directory that relative image paths of an external map-local `.tsx` resolve against. */
    var imageBaseDir: java.io.File? = null

    val embeddedPng: String? get() = properties[EMBEDDED_PNG]?.takeIf { it.isNotBlank() }

    /** Last global id covered by this tileset (inclusive), or [firstGid] when the count is unknown. */
    val lastGid: Int get() = firstGid + maxOf(tileCount, 1) - 1

    fun copyDefinition(firstGid: Int = this.firstGid, source: String? = this.source): TmxTileset = TmxTileset(
        firstGid, name, source, tileWidth, tileHeight, spacing, margin, tileCount, columns, image, imageSource,
        imageWidth, imageHeight, imageTrans, TmxProperties(properties),
        java.util.TreeMap(tileProperties.mapValues { TmxProperties(it.value) }), TmxProperties(extraAttrs),
    ).also {
        it.builtin = builtin
        it.missing = missing
        it.imageBaseDir = imageBaseDir
    }

    /** Recomputes the grid from the decoded image size like the game, which derives columns itself. */
    fun syncGeometry(width: Int, height: Int) {
        imageWidth = width
        imageHeight = height
        val stepX = tileWidth + spacing
        val stepY = tileHeight + spacing
        val cols = maxOf(1, (width - margin * 2 + spacing) / maxOf(1, stepX))
        val rows = maxOf(1, (height - margin * 2 + spacing) / maxOf(1, stepY))
        columns = cols
        tileCount = cols * rows
    }

    /** Source rectangle of local tile [localId] (TileSet.a(int, Rect) plus margin support). */
    fun sourceRect(localId: Int): IntArray {
        val cols = if (columns > 0) columns else 1
        val col = localId % cols
        val row = localId / cols
        return intArrayOf(margin + col * (tileWidth + spacing), margin + row * (tileHeight + spacing), tileWidth, tileHeight)
    }

    companion object {
        const val EMBEDDED_PNG = "embedded_png"
    }
}

sealed class TmxLayerItem {
    abstract var name: String
    abstract var visible: Boolean
    abstract var opacity: Float
    abstract val properties: TmxProperties
    abstract val extraAttrs: TmxProperties
}

data class TmxPoint(val x: Double, val y: Double)

data class TmxText(
    var text: String = "",
    var fontFamily: String? = null,
    var pixelSize: Int? = null,
    var wrap: Boolean = false,
    var color: String? = null,
    var bold: Boolean = false,
    var italic: Boolean = false,
    var underline: Boolean = false,
    var strikeout: Boolean = false,
    var kerning: Boolean = true,
    var halign: String? = null,
    var valign: String? = null,
    val extraAttrs: TmxProperties = TmxProperties(),
) {
    fun copyDeep(): TmxText = copy(extraAttrs = TmxProperties(extraAttrs))
}

class TmxTileLayer(
    override var name: String,
    var width: Int,
    var height: Int,
    /** Row-major gids including flip bits, index `y * width + x`. */
    var data: IntArray = IntArray(width * height),
    override var visible: Boolean = true,
    override var opacity: Float = 1f,
    override val properties: TmxProperties = TmxProperties(),
    override val extraAttrs: TmxProperties = TmxProperties(),
) : TmxLayerItem() {
    operator fun get(x: Int, y: Int): Int = data[y * width + x]
    fun inBounds(x: Int, y: Int) = x in 0 until width && y in 0 until height
}

class TmxObject(
    var id: Int,
    var name: String = "",
    var type: String = "",
    var x: Double = 0.0,
    var y: Double = 0.0,
    var width: Double = 0.0,
    var height: Double = 0.0,
    /** Missing and explicit zero rotation mean different things to the unit loader. */
    var rotation: Double? = null,
    var gid: Int? = null,
    var visible: Boolean = true,
    val properties: TmxProperties = TmxProperties(),
    var point: Boolean = false,
    var ellipse: Boolean = false,
    var polygon: MutableList<TmxPoint>? = null,
    var polyline: MutableList<TmxPoint>? = null,
    var text: TmxText? = null,
    var template: String? = null,
    var imageSource: String? = null,
    val extraAttrs: TmxProperties = TmxProperties(),
) {
    fun copy(id: Int = this.id): TmxObject = TmxObject(
        id, name, type, x, y, width, height, rotation, gid, visible, TmxProperties(properties), point, ellipse,
        polygon?.mapTo(ArrayList(polygon!!.size)) { it.copy() },
        polyline?.mapTo(ArrayList(polyline!!.size)) { it.copy() },
        text?.copyDeep(),
        template,
        imageSource,
        TmxProperties(extraAttrs),
    )

    fun assign(other: TmxObject) {
        name = other.name; type = other.type; x = other.x; y = other.y
        width = other.width; height = other.height; rotation = other.rotation; gid = other.gid
        visible = other.visible; point = other.point; ellipse = other.ellipse
        polygon = other.polygon?.mapTo(ArrayList(other.polygon!!.size)) { it.copy() }
        polyline = other.polyline?.mapTo(ArrayList(other.polyline!!.size)) { it.copy() }
        text = other.text?.copyDeep()
        template = other.template
        imageSource = other.imageSource
        properties.clear(); properties.putAll(other.properties)
        extraAttrs.clear(); extraAttrs.putAll(other.extraAttrs)
    }

    fun clearShapes() {
        point = false
        ellipse = false
        polygon = null
        polyline = null
        text = null
    }

    val isPolygon: Boolean get() = polygon != null
    val isPolyline: Boolean get() = polyline != null
    val isText: Boolean get() = text != null
    val hasVertices: Boolean get() = polygon != null || polyline != null
    fun vertices(): MutableList<TmxPoint>? = polygon ?: polyline

    val isUnit: Boolean get() = "unit" in properties || "customUnit" in properties || type.equals("unit", true)
}

class TmxObjectGroup(
    override var name: String,
    val objects: MutableList<TmxObject> = ArrayList(),
    override var visible: Boolean = true,
    override var opacity: Float = 1f,
    var color: String? = null,
    override val properties: TmxProperties = TmxProperties(),
    override val extraAttrs: TmxProperties = TmxProperties(),
) : TmxLayerItem()

class TmxImageLayer(
    override var name: String,
    override var visible: Boolean = true,
    override var opacity: Float = 1f,
    var offsetX: Double = 0.0,
    var offsetY: Double = 0.0,
    var parallaxX: Double = 1.0,
    var parallaxY: Double = 1.0,
    var repeatX: Boolean = false,
    var repeatY: Boolean = false,
    var tintColor: String? = null,
    var imageSource: String = "",
    var imageFormat: String? = null,
    var imageTrans: String? = null,
    var imageTransPresent: Boolean = false,
    var imageWidth: Int = 0,
    var imageHeight: Int = 0,
    val imageExtraAttrs: TmxProperties = TmxProperties(),
    var imageDataEncoding: String? = null,
    var imageDataText: String? = null,
    override val properties: TmxProperties = TmxProperties(),
    override val extraAttrs: TmxProperties = TmxProperties(),
) : TmxLayerItem() {
    /** Runtime only: image could not be resolved. */
    var missing: Boolean = false

    val embeddedPng: String? get() = properties[TmxTileset.EMBEDDED_PNG]?.takeIf { it.isNotBlank() }

    fun copyShallow(): TmxImageLayer = TmxImageLayer(
        name = name,
        visible = visible,
        opacity = opacity,
        offsetX = offsetX,
        offsetY = offsetY,
        parallaxX = parallaxX,
        parallaxY = parallaxY,
        repeatX = repeatX,
        repeatY = repeatY,
        tintColor = tintColor,
        imageSource = imageSource,
        imageFormat = imageFormat,
        imageTrans = imageTrans,
        imageTransPresent = imageTransPresent,
        imageWidth = imageWidth,
        imageHeight = imageHeight,
        imageExtraAttrs = TmxProperties(imageExtraAttrs),
        imageDataEncoding = imageDataEncoding,
        imageDataText = imageDataText,
        properties = TmxProperties(properties),
        extraAttrs = TmxProperties(extraAttrs),
    ).also { it.missing = missing }
}

class TmxGroupLayer(
    override var name: String,
    val layers: MutableList<TmxLayerItem> = ArrayList(),
    override var visible: Boolean = true,
    override var opacity: Float = 1f,
    var offsetX: Double = 0.0,
    var offsetY: Double = 0.0,
    var parallaxX: Double = 1.0,
    var parallaxY: Double = 1.0,
    var tintColor: String? = null,
    override val properties: TmxProperties = TmxProperties(),
    override val extraAttrs: TmxProperties = TmxProperties(),
) : TmxLayerItem()

data class ResolvedLayer(
    val item: TmxLayerItem,
    val topLevelIndex: Int,
    val visible: Boolean,
    val opacity: Float,
    val offsetX: Double,
    val offsetY: Double,
)

class TmxMap(
    var version: String = "1.2",
    var tiledVersion: String? = null,
    var renderOrder: String = "right-down",
    var width: Int,
    var height: Int,
    var tileWidth: Int = 20,
    var tileHeight: Int = 20,
    var nextObjectId: Int = 1,
    val properties: TmxProperties = TmxProperties(),
    val tilesets: MutableList<TmxTileset> = ArrayList(),
    /** Tile layers and object groups in document order. */
    val layers: MutableList<TmxLayerItem> = ArrayList(),
    val extraAttrs: TmxProperties = TmxProperties(),
) {
    val pixelWidth: Int get() = width * tileWidth
    val pixelHeight: Int get() = height * tileHeight

    /** Locates the tileset owning [gid] the way TiledMap.a(int) does: the greatest firstgid <= gid. */
    fun tilesetFor(gid: Int): TmxTileset? {
        val raw = rawGid(gid)
        if (raw == 0) return null
        var best: TmxTileset? = null
        for (ts in tilesets) if (ts.firstGid <= raw && (best == null || ts.firstGid > best.firstGid)) best = ts
        return best
    }

    fun nextFreeFirstGid(): Int = tilesets.maxOfOrNull { maxOf(it.firstGid + maxOf(it.tileCount, 1), it.lastGid + 1) } ?: 1

    fun allocateObjectId(): Int = nextObjectId++

    fun allLeafLayers(): List<TmxLayerItem> {
        val out = ArrayList<TmxLayerItem>(layers.size)
        fun collect(items: List<TmxLayerItem>) {
            for (item in items) {
                if (item is TmxGroupLayer) collect(item.layers) else out += item
            }
        }
        collect(layers)
        return out
    }

    fun resolvedLayers(): List<ResolvedLayer> {
        val out = ArrayList<ResolvedLayer>(layers.size)
        fun walk(
            items: List<TmxLayerItem>,
            topIndex: Int,
            visible: Boolean,
            opacity: Float,
            offsetX: Double,
            offsetY: Double,
        ) {
            for ((idx, item) in items.withIndex()) {
                val rootIdx = if (topIndex >= 0) topIndex else idx
                val itemVisible = visible && item.visible
                val itemOpacity = (opacity * item.opacity).coerceIn(0f, 1f)
                when (item) {
                    is TmxGroupLayer -> walk(
                        item.layers, rootIdx, itemVisible, itemOpacity,
                        offsetX + item.offsetX, offsetY + item.offsetY,
                    )
                    is TmxImageLayer -> out += ResolvedLayer(
                        item, rootIdx, itemVisible, itemOpacity,
                        offsetX + item.offsetX, offsetY + item.offsetY,
                    )
                    else -> out += ResolvedLayer(item, rootIdx, itemVisible, itemOpacity, offsetX, offsetY)
                }
            }
        }
        walk(layers, -1, true, 1f, 0.0, 0.0)
        return out
    }

    fun tileLayer(name: String): TmxTileLayer? =
        allLeafLayers().firstOrNull { it is TmxTileLayer && it.name.equals(name, true) } as TmxTileLayer?

    fun objectGroup(name: String): TmxObjectGroup? =
        allLeafLayers().firstOrNull { it is TmxObjectGroup && it.name.equals(name, true) } as TmxObjectGroup?

    fun fixNextObjectId() {
        val allObjects = allLeafLayers().filterIsInstance<TmxObjectGroup>().flatMap { it.objects }
        val maxId = allObjects.maxOfOrNull { it.id } ?: 0
        if (nextObjectId <= maxId) nextObjectId = maxId + 1
        // Native/sandbox TMX exports can omit object id attributes (parsed as 0) or duplicate them.
        val seen = HashSet<Int>(allObjects.size)
        for (obj in allObjects) {
            if (obj.id <= 0 || !seen.add(obj.id)) {
                obj.id = allocateObjectId()
                seen.add(obj.id)
            }
        }
    }
}

/** Flip flags as defined by the game's Layer.java. */
const val FLIP_H: Int = 0x80000000.toInt()
const val FLIP_V: Int = 0x40000000
const val FLIP_D: Int = 0x20000000
const val GID_MASK: Int = 0x1FFFFFFF

fun rawGid(gid: Int): Int = gid and GID_MASK
