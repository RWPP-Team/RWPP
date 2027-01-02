/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/stores/editor.ts), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import io.github.rwpp.mapeditor.game.AutoTileEngine
import io.github.rwpp.mapeditor.game.GeneratedMapResult
import io.github.rwpp.mapeditor.game.HalfMirrorMode
import io.github.rwpp.mapeditor.game.MacroBrushEngine
import io.github.rwpp.mapeditor.game.MacroBrushPreset
import io.github.rwpp.mapeditor.game.MacroLayerTarget
import io.github.rwpp.mapeditor.game.MapFactory
import io.github.rwpp.mapeditor.game.MapValidator
import io.github.rwpp.mapeditor.game.NewMapOptions
import io.github.rwpp.mapeditor.game.ShapeGeometry
import io.github.rwpp.mapeditor.game.ShapeKind
import io.github.rwpp.mapeditor.game.SymmetryMode
import io.github.rwpp.mapeditor.game.SymmetryOps
import io.github.rwpp.mapeditor.game.TileRaster
import io.github.rwpp.mapeditor.game.TilesetImageLoader
import io.github.rwpp.mapeditor.game.TransitionTilesetInfo
import io.github.rwpp.mapeditor.game.ValidationIssue
import io.github.rwpp.mapeditor.platform.DecodedImageLayer
import io.github.rwpp.mapeditor.platform.decodeImageLayerBitmap
import io.github.rwpp.mapeditor.platform.imageBitmapFromArgb
import io.github.rwpp.mapeditor.tmx.TmxFormatException
import io.github.rwpp.mapeditor.tmx.TmxGroupLayer
import io.github.rwpp.mapeditor.tmx.TmxImageLayer
import io.github.rwpp.mapeditor.tmx.TmxLayerItem
import io.github.rwpp.mapeditor.tmx.TmxMap
import io.github.rwpp.mapeditor.tmx.TmxObject
import io.github.rwpp.mapeditor.tmx.TmxObjectGroup
import io.github.rwpp.mapeditor.tmx.TmxOptimizer
import io.github.rwpp.mapeditor.tmx.TmxParser
import io.github.rwpp.mapeditor.tmx.TmxPoint
import io.github.rwpp.mapeditor.tmx.TmxSerializer
import io.github.rwpp.mapeditor.tmx.TmxText
import io.github.rwpp.mapeditor.tmx.TmxTileLayer
import io.github.rwpp.mapeditor.tmx.TmxTileset
import io.github.rwpp.mapeditor.tmx.basename
import io.github.rwpp.mapeditor.tmx.rawGid
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Large embedded sheets keep just the bitmap. The optimizer preserves their original bytes
 * when there is no CPU raster to repack. */
class TilesetImage(val raster: TileRaster?, val bitmap: ImageBitmap, val averageColors: IntArray)

/** A map prepared off the UI thread, ready to become the current document. */
class LoadedDocument(
    val map: TmxMap,
    val file: File?,
    val name: String,
    val images: Map<TmxTileset, TilesetImage>,
    val layerImages: Map<TmxImageLayer, DecodedImageLayer> = emptyMap(),
)

/**
 * The editor's mutable session. All mutating calls run on the UI thread; loading and saving
 * do their I/O on [Dispatchers.IO]. Map data is plain Kotlin, published through [tileRevision]
 * and [structureRevision] so Compose redraws without observing large arrays.
 */
class EditorState(val services: EditorServices) {
    var map by mutableStateOf<TmxMap?>(null)
        private set
    var file by mutableStateOf<File?>(null)
        private set
    var fileName by mutableStateOf("untitled.tmx")
        private set
    var dirty by mutableStateOf(false)
        private set

    /** Bumped on every tile change; the canvas reads it to redraw. */
    var tileRevision by mutableIntStateOf(0)
        private set

    /** Bumped on layer, tileset and object changes; panels read it. */
    var structureRevision by mutableIntStateOf(0)
        private set

    var tool by mutableStateOf(Tool.BRUSH)
    var brushSize by mutableIntStateOf(1)
    var eraserSize by mutableIntStateOf(1)
    var shapeKind by mutableStateOf(ShapeKind.RECT_FILLED)
    var shapeUseAutoTile by mutableStateOf(false)
    var symmetryMode by mutableStateOf(SymmetryMode.NONE)
    var randomTileMode by mutableStateOf(false)
    var snapObjectsToGrid by mutableStateOf(services.tilesetMemory.snapObjectsToGrid)
    var alwaysShowSelectedObjectName by mutableStateOf(services.tilesetMemory.alwaysShowSelectedObjectName)
        private set
    var objectLabelFontSize by mutableFloatStateOf(services.tilesetMemory.objectLabelFontSize)
        private set
    var activeMacroId by mutableStateOf<String?>(null)
    var macroRevision by mutableIntStateOf(0)
        private set
    var autoTileTerrainId by mutableStateOf("shallowwater")
    var autoTileEdgeStyle by mutableStateOf(AutoTileEdgeStyle.FLAT)
    var autoTileRadius by mutableIntStateOf(1)
    var autoTileUseActiveCustom by mutableStateOf(false)
    var hoverTileX by mutableIntStateOf(-1)
    var hoverTileY by mutableIntStateOf(-1)
    var activeLayerIndex by mutableIntStateOf(-1)
    var activeObjectGroupIndex by mutableIntStateOf(-1)
    var activePanelLayerIndex by mutableIntStateOf(-1)
    var stamp by mutableStateOf<Stamp?>(null)
    var activeTilesetIndex by mutableIntStateOf(0)
    var selectedObjectId by mutableIntStateOf(-1)
    /** Candidates `(groupIndex, objectId)` overlapping the last clicked canvas point for stacked-tile switching. */
    var lastPickedCandidates by mutableStateOf<List<Pair<Int, Int>>>(emptyList())
    var unitPreset by mutableStateOf<UnitPreset?>(null)
    var placeTeam by mutableStateOf("0")
    var createObjectType by mutableStateOf<String?>(null)

    var showGrid by mutableStateOf(true)
    var showObjects by mutableStateOf(true)
    var showMinimap by mutableStateOf(true)

    var status by mutableStateOf<StatusMessage?>(null)
    var issues by mutableStateOf<List<ValidationIssue>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        internal set

    // View transform: screen = world * zoom + offset.
    var zoom by mutableFloatStateOf(1f)
    var offsetX by mutableFloatStateOf(0f)
    var offsetY by mutableFloatStateOf(0f)
    var viewportWidth by mutableFloatStateOf(0f)
    var viewportHeight by mutableFloatStateOf(0f)
    var pendingFit by mutableStateOf(true)

    private val imageMap = HashMap<TmxTileset, TilesetImage>()
    private val layerImageMap = HashMap<TmxImageLayer, DecodedImageLayer>()
    private val builtinTilesetImageCache = ConcurrentHashMap<String, TilesetImage>()
    private val history = ArrayList<HistoryEntry>()
    private var historyIndex = -1
    var historyRevision by mutableIntStateOf(0)
        private set
    private val strokeTilesets = mutableListOf<TmxTileset>()
    private val strokePatches = LinkedHashMap<Long, IntArray>()
    private var clipboard: TmxObject? = null

    /** Renderer hooks: a tile rectangle (inclusive) or everything changed. */
    var onTilesChanged: ((Int, Int, Int, Int) -> Unit)? = null
    var onAllTilesChanged: (() -> Unit)? = null

    val canUndo: Boolean get() { historyRevision; return historyIndex >= 0 }
    val canRedo: Boolean get() { historyRevision; return historyIndex < history.size - 1 }
    val undoLabel: String? get() { historyRevision; return history.getOrNull(historyIndex)?.labelKey }
    val redoLabel: String? get() { historyRevision; return history.getOrNull(historyIndex + 1)?.labelKey }

    fun image(tileset: TmxTileset): TilesetImage? = imageMap[tileset]
    fun layerImage(layer: TmxImageLayer): DecodedImageLayer? = layerImageMap[layer]

    fun setStatus(key: String, vararg args: Any?, error: Boolean = false) {
        status = StatusMessage(key, args.toList(), error)
    }

    fun setGridSnap(enabled: Boolean) {
        snapObjectsToGrid = enabled
        services.tilesetMemory.snapObjectsToGrid = enabled
        services.tilesetMemory.save()
    }

    fun updateAlwaysShowSelectedObjectName(enabled: Boolean) {
        alwaysShowSelectedObjectName = enabled
        services.tilesetMemory.alwaysShowSelectedObjectName = enabled
        services.tilesetMemory.save()
        bumpStructure()
    }

    fun updateObjectLabelFontSize(sizeSp: Float) {
        val clamped = sizeSp.coerceIn(8f, 28f)
        objectLabelFontSize = clamped
        services.tilesetMemory.objectLabelFontSize = clamped
        services.tilesetMemory.save()
        bumpStructure()
    }

    fun activeMacroPreset(): MacroBrushPreset? {
        macroRevision
        val id = activeMacroId ?: return null
        return services.macroStore.presets.firstOrNull { it.id == id }
    }

    fun notifyMacrosChanged() {
        macroRevision++
        if (activeMacroId != null && services.macroStore.presets.none { it.id == activeMacroId }) {
            activeMacroId = null
        }
    }

    fun flipStampHorizontal() {
        val current = stamp ?: return
        stamp = current.flipHorizontal()
        setStatus("mapeditor.status.stampFlippedH")
    }

    fun flipStampVertical() {
        val current = stamp ?: return
        stamp = current.flipVertical()
        setStatus("mapeditor.status.stampFlippedV")
    }

    fun rotateStampClockwise() {
        val current = stamp ?: return
        stamp = current.rotateClockwise()
        setStatus("mapeditor.status.stampRotated")
    }

    // ------------------------------------------------------------------ documents

    fun loadDocument(document: LoadedDocument) {
        imageMap.clear()
        imageMap.putAll(document.images)
        layerImageMap.clear()
        layerImageMap.putAll(document.layerImages)
        map = document.map
        file = document.file
        fileName = document.name
        dirty = false
        history.clear()
        historyIndex = -1
        historyRevision++
        strokePatches.clear()
        strokeTilesets.clear()
        selectedObjectId = -1
        lastPickedCandidates = emptyList()
        val rememberedKey = services.tilesetMemory.lastActiveTilesetKey
        activeTilesetIndex = rememberedKey?.let { key ->
            document.map.tilesets.indexOfFirst { services.tilesetMemory.tilesetKey(it) == key }.takeIf { it >= 0 }
        } ?: 0
        pickDefaultLayers()
        stamp = pickDefaultStamp(document.map)
        pendingFit = true
        bumpStructure()
        invalidateAllTiles()
        revalidate()
    }

    fun closeDocument() {
        imageMap.clear()
        layerImageMap.clear()
        map = null
        file = null
        fileName = "untitled.tmx"
        dirty = false
        history.clear()
        historyIndex = -1
        historyRevision++
        strokePatches.clear()
        strokeTilesets.clear()
        issues = emptyList()
        selectedObjectId = -1
        lastPickedCandidates = emptyList()
        bumpStructure()
        invalidateAllTiles()
    }

    suspend fun prepareNewMap(options: NewMapOptions): LoadedDocument = withContext(Dispatchers.IO) {
        val map = MapFactory.create(options, services.builtins)
        LoadedDocument(map, null, "untitled.tmx", loadImages(map, null), loadLayerImages(map, null))
    }

    suspend fun prepareOpen(file: File): LoadedDocument = withContext(Dispatchers.IO) {
        val bytes = file.readBytes()
        val directory = file.absoluteFile.parentFile
        val map = TmxParser.parse(bytes, services.imageLoader.resolver(directory))
        LoadedDocument(map, file, file.name, loadImages(map, directory), loadLayerImages(map, directory))
    }

    /** Opens map bytes that do not belong to a writable file (built-in maps, drafts). */
    suspend fun prepareOpenBytes(bytes: ByteArray, name: String, directory: File?, file: File? = null): LoadedDocument =
        withContext(Dispatchers.IO) {
            val map = TmxParser.parse(bytes, services.imageLoader.resolver(directory))
            LoadedDocument(map, file, name, loadImages(map, directory), loadLayerImages(map, directory))
        }

    private fun loadImages(map: TmxMap, directory: File?): Map<TmxTileset, TilesetImage> {
        val result = HashMap<TmxTileset, TilesetImage>()
        for (tileset in map.tilesets) loadImage(tileset, directory)?.let { result[tileset] = it }
        return result
    }

    private fun loadImage(tileset: TmxTileset, directory: File?): TilesetImage? {
        tileset.embeddedPng?.let { encoded ->
            val bytes = runCatching { Base64.getMimeDecoder().decode(encoded) }.getOrNull()
            if (bytes != null) {
                val raster = TilesetImageLoader.decode(bytes)?.let { TilesetImageLoader.applyColorKey(it, tileset.imageTrans) }
                val bitmap = if (raster != null) {
                    imageBitmapFromArgb(raster.width, raster.height, raster.pixels)
                } else {
                    // Community maps can use a single embedded JPEG for the entire ground layer.
                    // Keep the preview service's smaller limit and allow up to 64 MiB of ARGB here.
                    runCatching {
                        decodeImageLayerBitmap(bytes, 8192, tileset.imageTrans, fullSizePixelLimit = 4096L * 4096)?.bitmap
                    }.getOrNull()
                }
                if (bitmap != null) {
                    tileset.builtin = false
                    tileset.missing = false
                    tileset.syncGeometry(bitmap.width, bitmap.height)
                    return TilesetImage(raster, bitmap, averageColors(tileset, raster, bitmap))
                }
            }
        }
        val isBuiltinCandidate = tileset.embeddedPng == null &&
            tileset.image.isNotEmpty() &&
            services.builtins.isBuiltinImage(tileset.image)
        val cacheKey = if (isBuiltinCandidate) {
            "${basename(tileset.image).lowercase()}|${tileset.tileWidth}x${tileset.tileHeight}|${tileset.spacing}|${tileset.margin}|${tileset.imageTrans.orEmpty().lowercase()}"
        } else null
        if (cacheKey != null) {
            builtinTilesetImageCache[cacheKey]?.let { cached ->
                tileset.builtin = true
                tileset.missing = false
                tileset.syncGeometry(cached.bitmap.width, cached.bitmap.height)
                return cached
            }
        }
        val raster = services.imageLoader.loadExternal(tileset, directory) ?: return null
        val loaded = TilesetImage(raster, imageBitmapFromArgb(raster.width, raster.height, raster.pixels), averageColors(tileset, raster))
        if (cacheKey != null && tileset.builtin) {
            builtinTilesetImageCache[cacheKey] = loaded
        }
        return loaded
    }

    private fun loadLayerImages(map: TmxMap, directory: File?): Map<TmxImageLayer, DecodedImageLayer> {
        val result = HashMap<TmxImageLayer, DecodedImageLayer>()
        for (leaf in map.allLeafLayers()) {
            if (leaf is TmxImageLayer) {
                loadImageLayer(leaf, directory)?.let { result[leaf] = it }
            }
        }
        return result
    }

    private fun loadImageLayer(layer: TmxImageLayer, directory: File?): DecodedImageLayer? {
        val bytes: ByteArray? = layer.embeddedPng?.let { embedded ->
            runCatching { Base64.getMimeDecoder().decode(embedded.replace(Regex("\\s+"), "")) }.getOrNull()
        } ?: layer.imageDataText?.takeIf { layer.imageDataEncoding.equals("base64", ignoreCase = true) }?.let { data ->
            runCatching { Base64.getMimeDecoder().decode(data.replace(Regex("\\s+"), "")) }.getOrNull()
        } ?: run {
            val src = layer.imageSource.trim()
            if (src.isEmpty()) return@run null
            val normalized = src.replace('\\', '/')
            val name = basename(normalized)
            val candidates = buildList {
                directory?.let { add(File(it, normalized)); add(File(it, name)) }
                add(File(services.gameRoot, normalized))
                add(File(services.gameRoot, "assets/$normalized"))
            }
            candidates.firstOrNull { it.isFile }?.let { f -> runCatching { f.readBytes() }.getOrNull() }
                ?: services.assets.read(normalized)
        }
        val decoded = bytes?.let { decodeImageLayerBitmap(it, maxDimension = 2048, transHex = layer.imageTrans) }
        if (decoded != null) {
            layer.missing = false
            if (layer.imageWidth <= 0) layer.imageWidth = decoded.sourceWidth
            if (layer.imageHeight <= 0) layer.imageHeight = decoded.sourceHeight
        } else if (layer.imageSource.isNotBlank() || layer.embeddedPng != null || layer.imageDataText != null) {
            layer.missing = true
        }
        return decoded
    }

    fun serialize(optimizeEmbedded: Boolean = false): String {
        val current = checkNotNull(map)
        if (!optimizeEmbedded) return TmxSerializer.serialize(current)
        val compacted = TmxOptimizer.compactForSerialization(current) { imageMap[it]?.raster }
        return TmxSerializer.serialize(compacted.map)
    }

    suspend fun saveTo(target: File) {
        val current = checkNotNull(map)
        val text = withContext(Dispatchers.IO) {
            val compacted = TmxOptimizer.compactForSerialization(current) { imageMap[it]?.raster }
            TmxSerializer.serialize(compacted.map)
        }
        withContext(Dispatchers.IO) {
            target.absoluteFile.parentFile?.mkdirs()
            val temporary = File(target.absoluteFile.parentFile, ".${target.name}.${System.nanoTime()}.tmp")
            try {
                temporary.writeText(text, Charsets.UTF_8)
                try {
                    Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: Exception) {
                    Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                temporary.delete()
            }
        }
        file = target
        fileName = target.name
        dirty = false
        deleteDraft()
        setStatus("mapeditor.status.saved", target.name)
    }

    // ------------------------------------------------------------------ drafts

    private val draftFile get() = File(services.dataDirectory, "draft.tmx")
    private val draftInfoFile get() = File(services.dataDirectory, "draft.properties")

    suspend fun saveDraft() {
        if (map == null || !dirty) return
        val text = serialize()
        val path = file?.absolutePath.orEmpty()
        val name = fileName
        withContext(Dispatchers.IO) {
            runCatching {
                services.dataDirectory.mkdirs()
                draftFile.writeText(text, Charsets.UTF_8)
                val info = java.util.Properties().apply {
                    setProperty("path", path)
                    setProperty("name", name)
                    setProperty("time", System.currentTimeMillis().toString())
                }
                draftInfoFile.outputStream().use { info.store(it, "RWPP map editor draft") }
            }
        }
    }

    data class DraftInfo(val path: String, val name: String, val time: Long)

    fun draftInfo(): DraftInfo? {
        if (!draftFile.isFile || !draftInfoFile.isFile) return null
        val info = runCatching { java.util.Properties().apply { draftInfoFile.inputStream().use(::load) } }.getOrNull() ?: return null
        return DraftInfo(info.getProperty("path").orEmpty(), info.getProperty("name") ?: "draft.tmx", info.getProperty("time")?.toLongOrNull() ?: 0L)
    }

    suspend fun prepareDraft(): LoadedDocument? {
        val info = draftInfo() ?: return null
        val bytes = withContext(Dispatchers.IO) { draftFile.readBytes() }
        val original = info.path.takeIf { it.isNotBlank() }?.let(::File)
        return prepareOpenBytes(bytes, info.name, original?.parentFile, original)
    }

    fun markDraftRestored() {
        dirty = true
    }

    fun deleteDraft() {
        runCatching { draftFile.delete(); draftInfoFile.delete() }
    }

    // ------------------------------------------------------------------ history

    private fun pushHistory(entry: HistoryEntry) {
        while (history.size > historyIndex + 1) history.removeAt(history.size - 1)
        val last = history.lastOrNull()
        if (entry.mergeKey != null && last != null && last.mergeKey == entry.mergeKey && entry.time - last.time < 1500) {
            // Coalesce rapid edits of one field: keep the oldest undo, take the newest redo.
            last.redo = entry.redo
            last.time = entry.time
        } else {
            history += entry
            if (history.size > 300) history.removeAt(0)
        }
        historyIndex = history.size - 1
        historyRevision++
        dirty = true
    }

    fun undo() {
        if (historyIndex < 0) return
        val entry = history[historyIndex--]
        entry.undo()
        afterHistoryStep(entry, "mapeditor.status.undo")
    }

    fun redo() {
        if (historyIndex >= history.size - 1) return
        val entry = history[++historyIndex]
        entry.redo()
        afterHistoryStep(entry, "mapeditor.status.redo")
    }

    private fun afterHistoryStep(entry: HistoryEntry, statusKey: String) {
        historyRevision++
        dirty = true
        clampSelection()
        bumpStructure()
        invalidateAllTiles()
        revalidate()
        setStatus(statusKey, entry.labelKey)
    }

    // ------------------------------------------------------------------ revisions

    fun bumpStructure() {
        structureRevision++
    }

    private fun invalidateAllTiles() {
        tileRevision++
        onAllTilesChanged?.invoke()
    }

    fun revalidate() {
        issues = MapValidator.validate(map)
    }

    private fun clampSelection() {
        val current = map ?: return
        if (activeLayerIndex !in current.layers.indices || current.layers[activeLayerIndex] !is TmxTileLayer) {
            activeLayerIndex = current.layers.indexOfFirst { it is TmxTileLayer }
        }
        if (activeObjectGroupIndex !in current.layers.indices || current.layers[activeObjectGroupIndex] !is TmxObjectGroup) {
            activeObjectGroupIndex = current.layers.indexOfFirst { it is TmxObjectGroup }
        }
        if (activePanelLayerIndex !in current.layers.indices) {
            activePanelLayerIndex = activeLayerIndex.takeIf { it >= 0 } ?: activeObjectGroupIndex
        }
        if (activeTilesetIndex >= current.tilesets.size) activeTilesetIndex = max(0, current.tilesets.size - 1)
        if (selectedObject() == null) selectedObjectId = -1
    }

    private fun pickDefaultLayers() {
        val current = map ?: return
        val items = current.layers.indexOfFirst { it is TmxTileLayer && it.name.equals("items", true) }
        val ground = current.layers.indexOfFirst { it is TmxTileLayer && it.name.equals("ground", true) }
        activeLayerIndex = when {
            ground >= 0 -> ground
            items >= 0 -> items
            else -> current.layers.indexOfFirst { it is TmxTileLayer }
        }
        val triggers = current.layers.indexOfFirst { it is TmxObjectGroup && it.name.equals("triggers", true) }
        activeObjectGroupIndex = if (triggers >= 0) triggers else current.layers.indexOfFirst { it is TmxObjectGroup }
    }

    /** Picks a ready-to-paint default stamp so left-clicking with Brush works immediately. */
    private fun pickDefaultStamp(current: TmxMap): Stamp? {
        val ts = current.tilesets.firstOrNull { !it.missing && it.tileCount > 0 } ?: return null
        val ground = current.layers.firstOrNull { it is TmxTileLayer && it.name.equals("ground", true) } as? TmxTileLayer
        val uniformFirst = ground != null && ground.data.isNotEmpty() && ground.data.all { rawGid(it) == ts.firstGid }
        val chosenGid = if (uniformFirst && ts.tileCount > 1) {
            ts.firstGid + min(5, ts.tileCount - 1)
        } else {
            ts.firstGid
        }
        return Stamp(1, 1, intArrayOf(chosenGid))
    }

    val activeLayer: TmxTileLayer? get() { structureRevision; return map?.layers?.getOrNull(activeLayerIndex) as? TmxTileLayer }
    val activeObjectGroup: TmxObjectGroup? get() { structureRevision; return map?.layers?.getOrNull(activeObjectGroupIndex) as? TmxObjectGroup }

    fun selectedObject(): TmxObject? {
        activeObjectGroup?.objects?.firstOrNull { it.id == selectedObjectId }?.let { return it }
        val current = map ?: return null
        for (leaf in current.allLeafLayers()) {
            if (leaf is TmxObjectGroup) {
                leaf.objects.firstOrNull { it.id == selectedObjectId }?.let { return it }
            }
        }
        return null
    }

    // ------------------------------------------------------------------ tiles

    private fun recordTile(layerIndex: Int, layer: TmxTileLayer, x: Int, y: Int, gid: Int): Boolean {
        if (!layer.inBounds(x, y)) return false
        val index = y * layer.width + x
        val before = layer.data[index]
        if (before == gid) return false
        val key = (layerIndex.toLong() shl 32) or index.toLong()
        val patch = strokePatches[key]
        if (patch == null) strokePatches[key] = intArrayOf(layerIndex, index, before, gid) else patch[3] = gid
        layer.data[index] = gid
        return true
    }

    private fun notifyTiles(x0: Int, y0: Int, x1: Int, y1: Int) {
        tileRevision++
        onTilesChanged?.invoke(x0, y0, x1, y1)
    }

    private fun editableLayer(): Pair<Int, TmxTileLayer>? {
        val layer = activeLayer
        if (layer == null) {
            setStatus("mapeditor.status.noTileLayer", error = true)
            return null
        }
        return activeLayerIndex to layer
    }

    /** Paints [stamp] around (x, y) using [size] (1 = exact stamp; >1 = centered NxN brush tiling [stamp]); honors symmetry & random-tile mode. */
    fun paintStamp(x: Int, y: Int, stamp: Stamp, size: Int = brushSize) {
        val (index, layer) = editableLayer() ?: return
        val randomPool = if (randomTileMode) stamp.nonEmptyGids() else null
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
        val s = size.coerceIn(1, 9)
        val effW = if (s > 1 && stamp.width == 1 && stamp.height == 1) s else max(stamp.width, s)
        val effH = if (s > 1 && stamp.width == 1 && stamp.height == 1) s else max(stamp.height, s)
        val startX = if (s > 1) x - effW / 2 else x
        val startY = if (s > 1) y - effH / 2 else y
        for (sy in 0 until effH) for (sx in 0 until effW) {
            val baseGid = if (randomPool != null && randomPool.isNotEmpty()) {
                randomPool[Random.nextInt(randomPool.size)]
            } else {
                stamp[sx % stamp.width, sy % stamp.height]
            }
            for ((tx, ty) in SymmetryOps.expandTile(startX + sx, startY + sy, layer.width, layer.height, symmetryMode)) {
                val gid = if (randomPool != null && randomPool.isNotEmpty()) {
                    randomPool[Random.nextInt(randomPool.size)]
                } else {
                    baseGid
                }
                if (recordTile(index, layer, tx, ty, gid)) {
                    minX = min(minX, tx); minY = min(minY, ty)
                    maxX = max(maxX, tx); maxY = max(maxY, ty)
                }
            }
        }
        if (minX <= maxX && minY <= maxY) notifyTiles(minX, minY, maxX, maxY)
    }

    private fun resolveMacroLayers(current: TmxMap, target: MacroLayerTarget): Pair<Pair<Int, TmxTileLayer>, Pair<Int, TmxTileLayer>?>? {
        val fallback = editableLayer()
        val groundIdx = current.layers.indexOfFirst { it is TmxTileLayer && it.name.equals("ground", true) }
        val itemsIdx = current.layers.indexOfFirst { it is TmxTileLayer && it.name.equals("items", true) }
        val primary = when (target) {
            MacroLayerTarget.ACTIVE -> fallback
            MacroLayerTarget.GROUND -> if (groundIdx >= 0) groundIdx to (current.layers[groundIdx] as TmxTileLayer) else fallback
            MacroLayerTarget.ITEMS -> if (itemsIdx >= 0) itemsIdx to (current.layers[itemsIdx] as TmxTileLayer) else fallback
        } ?: return null
        val itemsPair = if (itemsIdx >= 0) itemsIdx to (current.layers[itemsIdx] as TmxTileLayer) else null
        return primary to itemsPair
    }

    /** Paints with the NotTiled-style auto-tile brush OR the selected Macro Brush preset, honoring live symmetry. */
    fun paintAutoTile(centerX: Int, centerY: Int) {
        val current = map ?: return
        val count = current.tilesets.size
        try {
            applyAutoTile(current, centerX, centerY)
        } finally {
            // Auto-tiling lazily imports terrain and transition sheets during the stroke.
            for (i in count until current.tilesets.size) strokeTilesets += current.tilesets[i]
        }
    }

    private fun applyAutoTile(current: TmxMap, centerX: Int, centerY: Int) {
        val macro = activeMacroPreset()
        if (macro != null) {
            val (primaryPair, itemsPair) = resolveMacroLayers(current, macro.targetLayer) ?: return
            val (primaryIdx, primaryLayer) = primaryPair
            val baseCells = MacroBrushEngine.sampleFootprint(centerX, centerY, macro.radius, macro.shape, macro.density)
            val cells = LinkedHashSet<Pair<Int, Int>>(baseCells.size * 2)
            for ((cx, cy) in baseCells) {
                for (pt in SymmetryOps.expandTile(cx, cy, primaryLayer.width, primaryLayer.height, symmetryMode)) {
                    if (primaryLayer.inBounds(pt.first, pt.second)) cells += pt
                }
            }
            if (cells.isEmpty()) return
            var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE
            var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
            fun writePrimary(tx: Int, ty: Int, gid: Int) {
                if (recordTile(primaryIdx, primaryLayer, tx, ty, gid)) {
                    minX = min(minX, tx); minY = min(minY, ty)
                    maxX = max(maxX, tx); maxY = max(maxY, ty)
                }
            }
            fun writeItems(tx: Int, ty: Int, gid: Int) {
                val (itemsIdx, itemsLayer) = itemsPair ?: return
                if (recordTile(itemsIdx, itemsLayer, tx, ty, gid)) {
                    minX = min(minX, tx); minY = min(minY, ty)
                    maxX = max(maxX, tx); maxY = max(maxY, ty)
                }
            }
            MacroBrushEngine.apply(
                map = current,
                primaryLayer = primaryLayer,
                itemsLayer = itemsPair?.second,
                builtins = services.builtins,
                preset = macro,
                cells = cells.toList(),
                activeCustomSheet = current.tilesets.getOrNull(activeTilesetIndex),
                ensureBuiltinTileset = ::ensureBuiltinTileset,
                ensureTransitionTileset = ::ensureTransitionTileset,
                writePrimary = ::writePrimary,
                writeItems = ::writeItems,
            )
            if (minX <= maxX && minY <= maxY) notifyTiles(minX, minY, maxX, maxY)
            return
        }

        val (index, layer) = editableLayer() ?: return
        val r = autoTileRadius.coerceIn(0, 8)
        val cells = LinkedHashSet<Pair<Int, Int>>((r * 2 + 1) * (r * 2 + 1) * 2)
        for (dy in -r..r) for (dx in -r..r) {
            for (pt in SymmetryOps.expandTile(centerX + dx, centerY + dy, layer.width, layer.height, symmetryMode)) {
                if (layer.inBounds(pt.first, pt.second)) cells += pt
            }
        }
        if (cells.isEmpty()) return
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
        fun writeTile(tx: Int, ty: Int, gid: Int) {
            if (recordTile(index, layer, tx, ty, gid)) {
                minX = min(minX, tx); minY = min(minY, ty)
                maxX = max(maxX, tx); maxY = max(maxY, ty)
            }
        }
        val activeTs = current.tilesets.getOrNull(activeTilesetIndex)
        if (autoTileUseActiveCustom && AutoTileEngine.isCustomAutoTileSheet(activeTs)) {
            AutoTileEngine.paintWithCustomSheet(
                layer = layer,
                tileset = activeTs!!,
                cells = cells.toList(),
                writeTile = ::writeTile,
            )
        } else {
            AutoTileEngine.paintTerrainCells(
                map = current,
                layer = layer,
                builtins = services.builtins,
                targetTerrainId = autoTileTerrainId,
                edgeStyle = autoTileEdgeStyle,
                cells = cells.toList(),
                ensureBuiltinTileset = ::ensureBuiltinTileset,
                ensureTransitionTileset = ::ensureTransitionTileset,
                writeTile = ::writeTile,
            )
        }
        if (minX <= maxX && minY <= maxY) {
            notifyTiles(minX, minY, maxX, maxY)
        }
    }

    fun erase(x: Int, y: Int, size: Int = eraserSize) {
        val (index, layer) = editableLayer() ?: return
        val s = size.coerceIn(1, 9)
        val startX = if (s > 1) x - s / 2 else x
        val startY = if (s > 1) y - s / 2 else y
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
        for (dy in 0 until s) for (dx in 0 until s) {
            for ((tx, ty) in SymmetryOps.expandTile(startX + dx, startY + dy, layer.width, layer.height, symmetryMode)) {
                if (recordTile(index, layer, tx, ty, 0)) {
                    minX = min(minX, tx); minY = min(minY, ty)
                    maxX = max(maxX, tx); maxY = max(maxY, ty)
                }
            }
        }
        if (minX <= maxX && minY <= maxY) notifyTiles(minX, minY, maxX, maxY)
    }

    /** Fills a geometric shape (rect, hollow rect, ellipse, hollow ellipse, line, diamond) with [stamp], optional auto-tile, and live symmetry. */
    fun fillShape(
        kind: ShapeKind,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        stamp: Stamp?,
        useAutoTile: Boolean = shapeUseAutoTile,
    ) {
        val current = map ?: return
        val baseCells = ShapeGeometry.cells(kind, x0, y0, x1, y1)
        if (baseCells.isEmpty()) return
        val left = min(x0, x1)
        val top = min(y0, y1)

        if (useAutoTile) {
            val macro = activeMacroPreset()
            if (macro != null) {
                val (primaryPair, itemsPair) = resolveMacroLayers(current, macro.targetLayer) ?: return
                val (primaryIdx, primaryLayer) = primaryPair
                val expanded = LinkedHashSet<Pair<Int, Int>>(baseCells.size * 2)
                for ((cx, cy) in baseCells) {
                    for (pt in SymmetryOps.expandTile(cx, cy, primaryLayer.width, primaryLayer.height, symmetryMode)) {
                        if (primaryLayer.inBounds(pt.first, pt.second)) expanded += pt
                    }
                }
                if (expanded.isEmpty()) return
                var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE
                var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
                MacroBrushEngine.apply(
                    map = current,
                    primaryLayer = primaryLayer,
                    itemsLayer = itemsPair?.second,
                    builtins = services.builtins,
                    preset = macro,
                    cells = expanded.toList(),
                    activeCustomSheet = current.tilesets.getOrNull(activeTilesetIndex),
                    ensureBuiltinTileset = ::ensureBuiltinTileset,
                    ensureTransitionTileset = ::ensureTransitionTileset,
                    writePrimary = { tx, ty, gid ->
                        if (recordTile(primaryIdx, primaryLayer, tx, ty, gid)) {
                            minX = min(minX, tx); minY = min(minY, ty); maxX = max(maxX, tx); maxY = max(maxY, ty)
                        }
                    },
                    writeItems = { tx, ty, gid ->
                        val (itemsIdx, itemsLayer) = itemsPair ?: return@apply
                        if (recordTile(itemsIdx, itemsLayer, tx, ty, gid)) {
                            minX = min(minX, tx); minY = min(minY, ty); maxX = max(maxX, tx); maxY = max(maxY, ty)
                        }
                    },
                )
                if (minX <= maxX && minY <= maxY) notifyTiles(minX, minY, maxX, maxY)
                return
            }

            val (index, layer) = editableLayer() ?: return
            val expanded = LinkedHashSet<Pair<Int, Int>>(baseCells.size * 2)
            for ((cx, cy) in baseCells) {
                for (pt in SymmetryOps.expandTile(cx, cy, layer.width, layer.height, symmetryMode)) {
                    if (layer.inBounds(pt.first, pt.second)) expanded += pt
                }
            }
            if (expanded.isEmpty()) return
            var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE
            var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
            fun writeTile(tx: Int, ty: Int, gid: Int) {
                if (recordTile(index, layer, tx, ty, gid)) {
                    minX = min(minX, tx); minY = min(minY, ty); maxX = max(maxX, tx); maxY = max(maxY, ty)
                }
            }
            val activeTs = current.tilesets.getOrNull(activeTilesetIndex)
            if (autoTileUseActiveCustom && AutoTileEngine.isCustomAutoTileSheet(activeTs)) {
                AutoTileEngine.paintWithCustomSheet(layer, activeTs!!, expanded.toList(), ::writeTile)
            } else {
                AutoTileEngine.paintTerrainCells(
                    map = current,
                    layer = layer,
                    builtins = services.builtins,
                    targetTerrainId = autoTileTerrainId,
                    edgeStyle = autoTileEdgeStyle,
                    cells = expanded.toList(),
                    ensureBuiltinTileset = ::ensureBuiltinTileset,
                    ensureTransitionTileset = ::ensureTransitionTileset,
                    writeTile = ::writeTile,
                )
            }
            if (minX <= maxX && minY <= maxY) notifyTiles(minX, minY, maxX, maxY)
            return
        }

        val (index, layer) = editableLayer() ?: return
        val randomPool = if (randomTileMode && stamp != null) stamp.nonEmptyGids() else null
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
        for ((cx, cy) in baseCells) {
            for ((tx, ty) in SymmetryOps.expandTile(cx, cy, layer.width, layer.height, symmetryMode)) {
                if (!layer.inBounds(tx, ty)) continue
                val gid = when {
                    stamp == null -> 0
                    randomPool != null && randomPool.isNotEmpty() -> randomPool[Random.nextInt(randomPool.size)]
                    else -> stamp[Math.floorMod(cx - left, stamp.width), Math.floorMod(cy - top, stamp.height)]
                }
                if (recordTile(index, layer, tx, ty, gid)) {
                    minX = min(minX, tx); minY = min(minY, ty)
                    maxX = max(maxX, tx); maxY = max(maxY, ty)
                }
            }
        }
        if (minX <= maxX && minY <= maxY) notifyTiles(minX, minY, maxX, maxY)
    }

    /** Fills the rectangle by tiling [stamp] (or erasing when null), anchored at the top-left. */
    fun fillRect(x0: Int, y0: Int, x1: Int, y1: Int, stamp: Stamp?) {
        fillShape(ShapeKind.RECT_FILLED, x0, y0, x1, y1, stamp, useAutoTile = false)
    }

    /** Flood-fills the 4-connected region of equal gids; honors symmetry & random-tile mode. */
    fun bucketFill(x: Int, y: Int, stamp: Stamp?) {
        val (index, layer) = editableLayer() ?: return
        if (!layer.inBounds(x, y)) return
        val randomPool = if (randomTileMode && stamp != null) stamp.nonEmptyGids() else null
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
        for ((sx, sy) in SymmetryOps.expandTile(x, y, layer.width, layer.height, symmetryMode)) {
            if (!layer.inBounds(sx, sy)) continue
            val target = layer[sx, sy]
            if (stamp != null && randomPool == null && stamp.width == 1 && stamp.height == 1 && stamp.gids[0] == target) continue
            if (stamp == null && target == 0) continue
            val visited = BooleanArray(layer.width * layer.height)
            val queue = IntArray(layer.width * layer.height)
            var head = 0
            var tail = 0
            queue[tail++] = sy * layer.width + sx
            visited[sy * layer.width + sx] = true
            while (head < tail) {
                val cell = queue[head++]
                val cx = cell % layer.width
                val cy = cell / layer.width
                val gid = when {
                    stamp == null -> 0
                    randomPool != null && randomPool.isNotEmpty() -> randomPool[Random.nextInt(randomPool.size)]
                    else -> stamp[Math.floorMod(cx - sx, stamp.width), Math.floorMod(cy - sy, stamp.height)]
                }
                if (recordTile(index, layer, cx, cy, gid)) {
                    minX = min(minX, cx); maxX = max(maxX, cx); minY = min(minY, cy); maxY = max(maxY, cy)
                }
                fun visit(nx: Int, ny: Int) {
                    if (nx < 0 || ny < 0 || nx >= layer.width || ny >= layer.height) return
                    val next = ny * layer.width + nx
                    if (visited[next]) return
                    if (layer.data[next] != target) return
                    visited[next] = true
                    queue[tail++] = next
                }
                visit(cx + 1, cy); visit(cx - 1, cy); visit(cx, cy + 1); visit(cx, cy - 1)
            }
        }
        if (minX <= maxX && minY <= maxY) notifyTiles(minX, minY, maxX, maxY)
    }

    /** A second pointer can turn a live stroke into navigation before it enters undo history. */
    fun cancelStroke() {
        if (strokeTilesets.isNotEmpty()) {
            for (sheet in strokeTilesets) {
                map?.tilesets?.remove(sheet)
                imageMap.remove(sheet)
            }
            strokeTilesets.clear()
            bumpStructure()
        }
        if (strokePatches.isEmpty()) return
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = -1
        var bottom = -1
        for (patch in strokePatches.values) {
            val layer = map?.layers?.getOrNull(patch[0]) as? TmxTileLayer ?: continue
            val index = patch[1]
            if (index !in layer.data.indices) continue
            layer.data[index] = patch[2]
            val x = index % layer.width
            val y = index / layer.width
            left = min(left, x)
            top = min(top, y)
            right = max(right, x)
            bottom = max(bottom, y)
        }
        strokePatches.clear()
        if (left <= right) notifyTiles(left, top, right, bottom)
    }

    /** Ends a stroke: all patches since the last commit become one undo step. */
    fun commitStroke(labelKey: String) {
        strokeTilesets.clear()
        if (strokePatches.isEmpty()) return
        val patches = strokePatches.values.toList()
        strokePatches.clear()
        val target = map
        fun apply(useAfter: Boolean) {
            val current = map ?: return
            if (current !== target) return
            for (patch in patches) {
                val layer = current.layers.getOrNull(patch[0]) as? TmxTileLayer ?: continue
                if (patch[1] < layer.data.size) layer.data[patch[1]] = if (useAfter) patch[3] else patch[2]
            }
        }
        pushHistory(HistoryEntry(labelKey, undo = { apply(false) }, redo = { apply(true) }))
        revalidate()
    }

    /** Picks a single gid, or a rectangle of gids as a stamp, from the active layer. */
    fun pickTiles(x0: Int, y0: Int, x1: Int, y1: Int) {
        val layer = activeLayer ?: return
        val left = max(0, min(x0, x1)); val right = min(layer.width - 1, max(x0, x1))
        val top = max(0, min(y0, y1)); val bottom = min(layer.height - 1, max(y0, y1))
        if (left > right || top > bottom) return
        val width = right - left + 1
        val height = bottom - top + 1
        stamp = Stamp(width, height, IntArray(width * height) { layer[left + it % width, top + it / width] })
        val gid = rawGid(layer[left, top])
        map?.tilesetFor(gid)?.let { activeTilesetIndex = map!!.tilesets.indexOf(it) }
        if (tool == Tool.PICKER) tool = Tool.BRUSH
        setStatus("mapeditor.status.picked", width, height)
    }

    // ------------------------------------------------------------------ layers

    private fun insertLayer(item: TmxLayerItem, labelKey: String, position: Int) {
        val current = map ?: return
        current.layers.add(position, item)
        activePanelLayerIndex = position
        when (item) {
            is TmxTileLayer -> activeLayerIndex = position
            is TmxObjectGroup -> activeObjectGroupIndex = position
            else -> Unit
        }
        pushHistory(HistoryEntry(labelKey, undo = {
            current.layers.remove(item)
        }, redo = {
            current.layers.add(min(position, current.layers.size), item)
        }))
        clampSelection()
        bumpStructure()
        invalidateAllTiles()
        revalidate()
    }

    fun addTileLayer(name: String) {
        val current = map ?: return
        val position = current.layers.indexOfLast { it is TmxTileLayer } + 1
        insertLayer(TmxTileLayer(name.ifBlank { "Layer" }, current.width, current.height), "mapeditor.history.addLayer", position)
    }

    fun addObjectGroup(name: String) {
        val current = map ?: return
        insertLayer(TmxObjectGroup(name.ifBlank { "Objects" }), "mapeditor.history.addGroup", current.layers.size)
    }

    fun addImageLayer(name: String, sourcePath: String = "", bytes: ByteArray? = null) {
        val current = map ?: return
        val layer = TmxImageLayer(
            name = name.ifBlank { "Image" },
            imageSource = sourcePath,
        )
        if (bytes != null) {
            val decoded = decodeImageLayerBitmap(bytes, maxDimension = 2048, transHex = layer.imageTrans)
            if (decoded != null) {
                layer.imageWidth = decoded.sourceWidth
                layer.imageHeight = decoded.sourceHeight
                layer.missing = false
                layerImageMap[layer] = decoded
            } else {
                layer.missing = true
            }
        }
        val position = current.layers.indexOfLast { it is TmxTileLayer || it is TmxImageLayer } + 1
        insertLayer(layer, "mapeditor.history.addImageLayer", position)
    }

    fun attachImageLayerImage(index: Int, sourcePath: String, bytes: ByteArray, embed: Boolean = false) {
        val current = map ?: return
        val layer = current.layers.getOrNull(index) as? TmxImageLayer ?: return
        val decoded = decodeImageLayerBitmap(bytes, maxDimension = 2048, transHex = layer.imageTrans)
        if (decoded == null) {
            setStatus("mapeditor.status.imageInvalid", error = true)
            return
        }
        val before = layer.copyShallow()
        val beforeImg = layerImageMap[layer]
        val after = layer.copyShallow().apply {
            // Android's picker copy is temporary. Keep its bytes in the TMX image data.
            imageSource = if (embed) "" else sourcePath
            properties.remove(TmxTileset.EMBEDDED_PNG)
            imageDataText = if (embed) Base64.getEncoder().encodeToString(bytes) else null
            imageDataEncoding = if (embed) "base64" else null
            imageFormat = if (embed) sourcePath.substringAfterLast('.', "").lowercase().takeIf {
                it in setOf("png", "jpg", "jpeg", "bmp", "webp")
            } else null
            imageWidth = decoded.sourceWidth
            imageHeight = decoded.sourceHeight
            missing = false
        }
        fun applyState(snapshot: TmxImageLayer, img: DecodedImageLayer?) {
            layer.imageSource = snapshot.imageSource
            layer.imageDataText = snapshot.imageDataText
            layer.imageDataEncoding = snapshot.imageDataEncoding
            layer.imageFormat = snapshot.imageFormat
            layer.properties.remove(TmxTileset.EMBEDDED_PNG)
            snapshot.embeddedPng?.let { layer.properties[TmxTileset.EMBEDDED_PNG] = it }
            layer.imageWidth = snapshot.imageWidth
            layer.imageHeight = snapshot.imageHeight
            layer.missing = snapshot.missing
            if (img == null) layerImageMap.remove(layer) else layerImageMap[layer] = img
        }
        applyState(after, decoded)
        pushHistory(
            HistoryEntry(
                labelKey = "mapeditor.history.attachImage",
                undo = { applyState(before, beforeImg) },
                redo = { applyState(after, decoded) },
            ),
        )
        bumpStructure()
        invalidateAllTiles()
    }

    fun setImageLayerOffset(index: Int, offsetX: Double, offsetY: Double) {
        val layer = map?.layers?.getOrNull(index) as? TmxImageLayer ?: return
        val beforeX = layer.offsetX
        val beforeY = layer.offsetY
        if (beforeX == offsetX && beforeY == offsetY) return
        layer.offsetX = offsetX
        layer.offsetY = offsetY
        pushHistory(
            HistoryEntry(
                labelKey = "mapeditor.history.editImageLayer",
                undo = { layer.offsetX = beforeX; layer.offsetY = beforeY },
                redo = { layer.offsetX = offsetX; layer.offsetY = offsetY },
                mergeKey = "img-offset-${System.identityHashCode(layer)}",
            ),
        )
        bumpStructure()
        invalidateAllTiles()
    }

    fun setImageLayerRepeat(index: Int, repeatX: Boolean, repeatY: Boolean) {
        val layer = map?.layers?.getOrNull(index) as? TmxImageLayer ?: return
        val beforeX = layer.repeatX
        val beforeY = layer.repeatY
        if (beforeX == repeatX && beforeY == repeatY) return
        layer.repeatX = repeatX
        layer.repeatY = repeatY
        pushHistory(
            HistoryEntry(
                labelKey = "mapeditor.history.editImageLayer",
                undo = { layer.repeatX = beforeX; layer.repeatY = beforeY },
                redo = { layer.repeatX = repeatX; layer.repeatY = repeatY },
            ),
        )
        bumpStructure()
        invalidateAllTiles()
    }

    fun removeLayer(index: Int) {
        val current = map ?: return
        val item = current.layers.getOrNull(index) ?: return
        current.layers.removeAt(index)
        pushHistory(HistoryEntry("mapeditor.history.removeLayer", undo = {
            current.layers.add(min(index, current.layers.size), item)
        }, redo = { current.layers.remove(item) }))
        clampSelection()
        bumpStructure()
        invalidateAllTiles()
        revalidate()
    }

    fun moveLayer(index: Int, direction: Int) {
        val current = map ?: return
        val target = index + direction
        if (index !in current.layers.indices || target !in current.layers.indices) return
        val activeTile = current.layers.getOrNull(activeLayerIndex)
        val activeGroup = current.layers.getOrNull(activeObjectGroupIndex)
        val activePanel = current.layers.getOrNull(activePanelLayerIndex)
        fun swap() {
            java.util.Collections.swap(current.layers, index, target)
        }
        swap()
        activeLayerIndex = current.layers.indexOf(activeTile)
        activeObjectGroupIndex = current.layers.indexOf(activeGroup)
        activePanelLayerIndex = current.layers.indexOf(activePanel)
        pushHistory(HistoryEntry("mapeditor.history.moveLayer", undo = { swap() }, redo = { swap() }))
        clampSelection()
        bumpStructure()
        invalidateAllTiles()
    }

    fun renameLayer(index: Int, name: String) {
        val item = map?.layers?.getOrNull(index) ?: return
        val before = item.name
        if (before == name || name.isBlank()) return
        item.name = name
        pushHistory(HistoryEntry("mapeditor.history.renameLayer", { item.name = before }, { item.name = name }, "rename-${System.identityHashCode(item)}"))
        bumpStructure()
        revalidate()
    }

    fun setLayerVisible(index: Int, visible: Boolean) {
        val item = map?.layers?.getOrNull(index) ?: return
        if (item.visible == visible) return
        item.visible = visible
        pushHistory(HistoryEntry("mapeditor.history.layerVisibility", { item.visible = !visible }, { item.visible = visible }))
        bumpStructure()
        invalidateAllTiles()
    }

    fun setLayerOpacity(index: Int, opacity: Float) {
        val item = map?.layers?.getOrNull(index) ?: return
        val before = item.opacity
        val after = opacity.coerceIn(0f, 1f)
        if (before == after) return
        item.opacity = after
        pushHistory(HistoryEntry("mapeditor.history.layerOpacity", { item.opacity = before }, { item.opacity = after }, "opacity-${System.identityHashCode(item)}"))
        bumpStructure()
        invalidateAllTiles()
    }

    // ------------------------------------------------------------------ objects

    fun objectGroupIndexOf(group: TmxObjectGroup): Int = map?.layers?.indexOf(group) ?: -1

    fun addObject(groupIndex: Int, obj: TmxObject, labelKey: String = "mapeditor.history.addObject") {
        val current = map ?: return
        val group = current.layers.getOrNull(groupIndex) as? TmxObjectGroup ?: return
        group.objects += obj
        activeObjectGroupIndex = groupIndex
        selectedObjectId = obj.id
        pushHistory(HistoryEntry(labelKey, undo = { group.objects.remove(obj) }, redo = { if (obj !in group.objects) group.objects += obj }))
        bumpStructure()
        revalidate()
    }

    fun removeObject(groupIndex: Int, id: Int) {
        val group = map?.layers?.getOrNull(groupIndex) as? TmxObjectGroup ?: return
        val position = group.objects.indexOfFirst { it.id == id }
        if (position < 0) return
        val obj = group.objects.removeAt(position)
        if (selectedObjectId == id) selectedObjectId = -1
        pushHistory(HistoryEntry("mapeditor.history.removeObject", undo = {
            group.objects.add(min(position, group.objects.size), obj)
        }, redo = { group.objects.remove(obj) }))
        bumpStructure()
        revalidate()
    }

    /** Applies [mutate] to the object and records a snapshot-based undo step. */
    fun updateObject(groupIndex: Int, id: Int, labelKey: String = "mapeditor.history.editObject", mergeKey: String? = null, mutate: (TmxObject) -> Unit) {
        val group = map?.layers?.getOrNull(groupIndex) as? TmxObjectGroup ?: return
        val obj = group.objects.firstOrNull { it.id == id } ?: return
        val before = obj.copy()
        mutate(obj)
        val after = obj.copy()
        pushHistory(HistoryEntry(labelKey, { obj.assign(before) }, { obj.assign(after) }, mergeKey?.let { "$it-$id" }))
        bumpStructure()
        revalidate()
    }

    /** Records an interactive move/resize/vertex edit that already changed [obj] live. */
    fun commitObjectDrag(obj: TmxObject, before: TmxObject, labelKey: String) {
        val after = obj.copy()
        if (before.x == after.x && before.y == after.y &&
            before.width == after.width && before.height == after.height &&
            before.polygon == after.polygon && before.polyline == after.polyline
        ) return
        pushHistory(HistoryEntry(labelKey, { obj.assign(before) }, { obj.assign(after) }))
        bumpStructure()
        revalidate()
    }

    fun touchObjects() {
        bumpStructure()
    }

    private data class ObjectHitCandidate(
        val groupIndex: Int,
        val obj: TmxObject,
        val exactHit: Boolean,
        val area: Double,
        val zOrder: Int,
    )

    /**
     * Returns ALL visible objects hitting `(worldX, worldY)` sorted by exact interior hit first,
     * smallest area (innermost nested object) first, then top-most z-order.
     */
    fun objectsAt(
        worldX: Double,
        worldY: Double,
        tolerance: Double,
    ): List<Pair<Int, TmxObject>> {
        val current = map ?: return emptyList()
        if (!showObjects) return emptyList()
        val candidates = ArrayList<ObjectHitCandidate>()
        var zOrder = 0
        for (resolved in current.resolvedLayers()) {
            val group = resolved.item as? TmxObjectGroup ?: continue
            if (!resolved.visible || resolved.opacity <= 0f) continue
            val gx = resolved.offsetX
            val gy = resolved.offsetY
            for (obj in group.objects) {
                val order = zOrder++
                if (!obj.visible) continue
                val hit = hitTestObject(obj, worldX - gx, worldY - gy, tolerance) ?: continue
                candidates += ObjectHitCandidate(
                    groupIndex = resolved.topLevelIndex,
                    obj = obj,
                    exactHit = hit.first,
                    area = hit.second,
                    zOrder = order,
                )
            }
        }
        if (candidates.isEmpty()) return emptyList()
        candidates.sortWith(
            compareByDescending<ObjectHitCandidate> { it.exactHit }
                .thenBy { it.area }
                .thenByDescending { it.zOrder },
        )
        return candidates.map { it.groupIndex to it.obj }
    }

    /**
     * Hit-tests all visible object groups (including inside `<group>` layers).
     * Prefers exact interior hits and smallest area (innermost nested object) over enclosing areas,
     * breaking ties by top-most z-order. When [cycleFromSelected] is true and multiple objects
     * overlap at the point, advances to the next candidate beneath the current selection.
     */
    fun objectAt(
        worldX: Double,
        worldY: Double,
        tolerance: Double,
        cycleFromSelected: Boolean = false,
    ): Pair<Int, TmxObject>? {
        val candidates = objectsAt(worldX, worldY, tolerance)
        if (candidates.isEmpty()) return null
        if (cycleFromSelected && candidates.size > 1 && selectedObjectId >= 0) {
            val currentIdx = candidates.indexOfFirst { it.second.id == selectedObjectId }
            if (currentIdx >= 0) {
                return candidates[(currentIdx + 1) % candidates.size]
            }
        }
        return candidates.first()
    }

    /**
     * Returns all objects overlapping the current selection (using the clicked stack if the selected
     * object belongs to it, otherwise probing the selected object's center) so users can switch
     * easily between multiple objects stacked on the same tile.
     */
    fun overlappingObjectsForSelection(): List<Pair<Int, TmxObject>> {
        val current = map ?: return emptyList()
        val selected = selectedObject() ?: return emptyList()
        val byId = HashMap<Int, Pair<Int, TmxObject>>()
        for (resolved in current.resolvedLayers()) {
            val group = resolved.item as? TmxObjectGroup ?: continue
            if (!resolved.visible || resolved.opacity <= 0f) continue
            for (obj in group.objects) {
                if (obj.visible) byId[obj.id] = resolved.topLevelIndex to obj
            }
        }
        val fromClick = lastPickedCandidates.mapNotNull { (_, id) -> byId[id] }
        if (fromClick.size > 1 && fromClick.any { it.second.id == selected.id }) {
            return fromClick
        }
        val bounds = objectBounds(selected)
        val cx = bounds[0] + bounds[2] * 0.5
        val cy = bounds[1] + bounds[3] * 0.5
        val probed = objectsAt(cx, cy, 2.0)
        if (probed.size > 1) return probed
        return listOf(activeObjectGroupIndex to selected)
    }

    /** Returns `(exactHit, area)` if `(worldX, worldY)` hits [obj], or `null` otherwise. */
    private fun hitTestObject(obj: TmxObject, worldX: Double, worldY: Double, tolerance: Double): Pair<Boolean, Double>? {
        val dx = worldX - obj.x
        val dy = worldY - obj.y
        val rot = obj.rotation ?: 0.0
        val lx: Double
        val ly: Double
        if (abs(rot) > 1e-6) {
            val rad = -Math.toRadians(rot)
            val c = cos(rad)
            val s = sin(rad)
            lx = dx * c - dy * s
            ly = dx * s + dy * c
        } else {
            lx = dx
            ly = dy
        }
        val poly = obj.polygon
        if (poly != null && poly.isNotEmpty()) {
            val inside = poly.size >= 3 && pointInPolygon(lx, ly, poly)
            val nearEdge = !inside && distanceToPath(lx, ly, poly, closed = true) <= tolerance * 1.6
            if (!inside && !nearEdge) return null
            val area = polygonArea(poly).takeIf { it > 1.0 } ?: bboxArea(poly)
            return inside to area
        }
        val line = obj.polyline
        if (line != null && line.isNotEmpty()) {
            val dist = distanceToPath(lx, ly, line, closed = false)
            if (dist > tolerance * 2.0) return null
            return (dist <= tolerance) to 0.0
        }
        val current = map
        if (obj.gid != null) {
            val w = if (obj.width > 0.0) obj.width else (current?.tileWidth?.toDouble() ?: 20.0)
            val h = if (obj.height > 0.0) obj.height else (current?.tileHeight?.toDouble() ?: 20.0)
            val inside = lx >= 0.0 && lx <= w && ly >= -h && ly <= 0.0
            val padded = lx >= -tolerance && lx <= w + tolerance && ly >= -h - tolerance && ly <= tolerance
            return if (padded) inside to (w * h) else null
        }
        if (obj.point || (obj.width <= 0.0 && obj.height <= 0.0)) {
            val dist = hypot(lx, ly)
            val maxDist = max(tolerance * 2.5, 4.0)
            return if (dist <= maxDist) (dist <= max(tolerance * 1.5, 2.5)) to 0.0 else null
        }
        val w = obj.width
        val h = obj.height
        if (obj.ellipse) {
            val rx = w / 2.0
            val ry = h / 2.0
            val cx = lx - rx
            val cy = ly - ry
            val normInside = if (rx > 0.0 && ry > 0.0) (cx * cx) / (rx * rx) + (cy * cy) / (ry * ry) else Double.POSITIVE_INFINITY
            val prx = rx + tolerance
            val pry = ry + tolerance
            val normPad = (cx * cx) / (prx * prx) + (cy * cy) / (pry * pry)
            if (normPad > 1.0) return null
            return (normInside <= 1.0) to (PI * rx * ry)
        }
        val inside = lx >= 0.0 && lx <= w && ly >= 0.0 && ly <= h
        val padded = lx >= -tolerance && lx <= w + tolerance && ly >= -tolerance && ly <= h + tolerance
        return if (padded) inside to (w * h) else null
    }

    /** Object axis-aligned world bounds `[x, y, width, height]`; handles polygons, polylines, gid, and rotation. */
    fun objectBounds(obj: TmxObject): DoubleArray {
        val rot = obj.rotation ?: 0.0
        val verts = obj.vertices()
        if (verts != null && verts.isNotEmpty()) {
            var minX = Double.POSITIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            val rad = Math.toRadians(rot)
            val c = cos(rad)
            val s = sin(rad)
            for (pt in verts) {
                val rx = if (abs(rot) > 1e-6) pt.x * c - pt.y * s else pt.x
                val ry = if (abs(rot) > 1e-6) pt.x * s + pt.y * c else pt.y
                if (rx < minX) minX = rx
                if (ry < minY) minY = ry
                if (rx > maxX) maxX = rx
                if (ry > maxY) maxY = ry
            }
            return doubleArrayOf(obj.x + minX, obj.y + minY, max(0.0, maxX - minX), max(0.0, maxY - minY))
        }
        val current = map
        var width = obj.width
        var height = obj.height
        val localTop: Double
        if (obj.gid != null && current != null) {
            if (width == 0.0) width = current.tileWidth.toDouble()
            if (height == 0.0) height = current.tileHeight.toDouble()
            localTop = -height
        } else {
            localTop = 0.0
        }
        if (abs(rot) <= 1e-6 || (width <= 0.0 && height <= 0.0)) {
            return doubleArrayOf(obj.x, obj.y + localTop, width, height)
        }
        val rad = Math.toRadians(rot)
        val c = cos(rad)
        val s = sin(rad)
        val cornersX = doubleArrayOf(0.0, width, width, 0.0)
        val cornersY = doubleArrayOf(localTop, localTop, localTop + height, localTop + height)
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (i in 0..3) {
            val rx = cornersX[i] * c - cornersY[i] * s
            val ry = cornersX[i] * s + cornersY[i] * c
            if (rx < minX) minX = rx
            if (ry < minY) minY = ry
            if (rx > maxX) maxX = rx
            if (ry > maxY) maxY = ry
        }
        return doubleArrayOf(obj.x + minX, obj.y + minY, max(0.0, maxX - minX), max(0.0, maxY - minY))
    }

    /** Returns the vertex index of the selected polygon/polyline near `(worldX, worldY)`, or -1. */
    fun polygonVertexAt(obj: TmxObject, worldX: Double, worldY: Double, tolerance: Double): Int {
        val verts = obj.vertices() ?: return -1
        val rot = obj.rotation ?: 0.0
        val rad = Math.toRadians(rot)
        val c = cos(rad)
        val s = sin(rad)
        var bestIdx = -1
        var bestDist = tolerance
        for (i in verts.indices) {
            val pt = verts[i]
            val wx = obj.x + if (abs(rot) > 1e-6) pt.x * c - pt.y * s else pt.x
            val wy = obj.y + if (abs(rot) > 1e-6) pt.x * s + pt.y * c else pt.y
            val d = hypot(worldX - wx, worldY - wy)
            if (d <= bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    fun select(groupIndex: Int, id: Int) {
        activeObjectGroupIndex = groupIndex
        selectedObjectId = id
        bumpStructure()
    }

    fun createObject(type: String, worldX: Double, worldY: Double, width: Double, height: Double) {
        val current = map ?: return
        val definition = io.github.rwpp.mapeditor.game.ObjectTypes.ALL.firstOrNull { it.type == type }
        val wantsTriggers = definition?.triggersLayerOnly == true
        var groupIndex = activeObjectGroupIndex
        if (wantsTriggers || groupIndex < 0) {
            val triggers = current.layers.indexOfFirst { it is TmxObjectGroup && it.name.equals("triggers", true) }
            groupIndex = when {
                triggers >= 0 -> triggers
                groupIndex >= 0 && !wantsTriggers -> groupIndex
                else -> {
                    addObjectGroup("Triggers")
                    current.layers.indexOfFirst { it is TmxObjectGroup && it.name.equals("triggers", true) }
                }
            }
        }
        val point = definition?.point == true
        val obj = io.github.rwpp.mapeditor.tmx.TmxObject(
            id = current.allocateObjectId(),
            name = definition?.fixedName.orEmpty(),
            type = if (definition?.fixedName != null) "" else type,
            x = worldX, y = worldY,
            width = if (point) 0.0 else max(width, 1.0),
            height = if (point) 0.0 else max(height, 1.0),
            point = point,
        )
        definition?.defaults?.let { obj.properties.putAll(it) }
        addObject(groupIndex, obj)
        setStatus("mapeditor.status.objectCreated", obj.id)
    }

    fun copySelectedObject(): Boolean {
        val obj = selectedObject() ?: return false
        clipboard = obj.copy()
        setStatus("mapeditor.status.copied")
        return true
    }

    fun pasteObject(offset: Double = 20.0): Boolean {
        val current = map ?: return false
        val source = clipboard ?: return false
        val groupIndex = activeObjectGroupIndex.takeIf { current.layers.getOrNull(it) is TmxObjectGroup } ?: return false
        val obj = source.copy(id = current.allocateObjectId()).also { it.x += offset; it.y += offset }
        clipboard = obj.copy()
        addObject(groupIndex, obj, "mapeditor.history.pasteObject")
        return true
    }

    fun duplicateSelectedObject(): Boolean = copySelectedObject() && pasteObject()

    fun deleteSelectedObject(): Boolean {
        val obj = selectedObject() ?: return false
        removeObject(activeObjectGroupIndex, obj.id)
        return true
    }

    fun nudgeSelected(dx: Double, dy: Double) {
        val obj = selectedObject() ?: return
        updateObject(activeObjectGroupIndex, obj.id, "mapeditor.history.moveObject", "nudge") {
            it.x += dx
            it.y += dy
        }
    }

    /**
     * Places a unit object (or symmetrically mirrored unit copies when symmetry is active).
     * Snaps to tile grid by default (`snapToGrid = snapObjectsToGrid`).
     */
    fun placeUnitAt(worldX: Double, worldY: Double, snapToGrid: Boolean = snapObjectsToGrid) {
        val current = map ?: return
        val preset = unitPreset
        if (preset == null) {
            setStatus("mapeditor.status.pickUnit", error = true)
            return
        }
        if (worldX < 0 || worldY < 0 || worldX >= current.pixelWidth || worldY >= current.pixelHeight) {
            setStatus("mapeditor.status.unitOutside", error = true)
            return
        }
        if (!showObjects) {
            setStatus("mapeditor.status.objectsHidden", error = true)
            return
        }
        var groupIndex = current.layers.indexOfFirst { it is TmxObjectGroup && it.name.equals("unitobjects", true) }
        if (groupIndex < 0) groupIndex = current.layers.indexOfFirst { it is TmxObjectGroup && it.name.equals("units", true) }
        if (groupIndex < 0) {
            addObjectGroup("UnitObjects")
            groupIndex = current.layers.indexOfFirst { it is TmxObjectGroup && it.name.equals("unitobjects", true) }
        }
        val group = current.layers[groupIndex] as TmxObjectGroup
        if (!group.visible || group.opacity <= 0f) {
            setStatus("mapeditor.status.groupHidden", group.name, error = true)
            return
        }
        val tw = current.tileWidth.toDouble()
        val th = current.tileHeight.toDouble()
        val baseX = if (snapToGrid) floor(worldX / tw) * tw else (worldX - tw / 2.0).coerceIn(0.0, max(0.0, current.pixelWidth - tw))
        val baseY = if (snapToGrid) floor(worldY / th) * th else (worldY - th / 2.0).coerceIn(0.0, max(0.0, current.pixelHeight - th))
        val unitName = preset.customUnit ?: preset.unit
        val team = placeTeam.ifBlank { "0" }
        val positions = SymmetryOps.expandWorld(
            x = baseX, y = baseY, objW = tw, objH = th,
            mapPxW = current.pixelWidth.toDouble(), mapPxH = current.pixelHeight.toDouble(),
            mode = symmetryMode,
        )
        val created = positions.map { (px, py) ->
            val properties = io.github.rwpp.mapeditor.tmx.tmxProperties("team" to team)
            if (preset.customUnit != null) properties["customUnit"] = preset.customUnit else properties["unit"] = preset.unit
            TmxObject(
                id = current.allocateObjectId(),
                name = unitName,
                type = "unit",
                x = px,
                y = py,
                width = tw,
                height = th,
                rotation = 0.0,
                properties = properties,
            )
        }
        group.objects.addAll(created)
        activeObjectGroupIndex = groupIndex
        selectedObjectId = created.first().id
        pushHistory(HistoryEntry("mapeditor.history.placeUnit", undo = {
            group.objects.removeAll(created)
        }, redo = {
            for (obj in created) if (obj !in group.objects) group.objects += obj
        }))
        bumpStructure()
        revalidate()
        setStatus("mapeditor.status.unitPlaced", unitName, (baseX / tw).toInt(), (baseY / th).toInt())
    }

    // ------------------------------------------------------------------ tilesets

    fun selectTileset(index: Int) {
        val current = map ?: return
        if (current.tilesets.isEmpty()) return
        val clamped = index.coerceIn(0, current.tilesets.lastIndex)
        activeTilesetIndex = clamped
        services.tilesetMemory.recordActiveTileset(current.tilesets[clamped])
    }

    /** Steps the active tileset forward or backward with wrap-around when multiple tilesets exist. */
    fun stepTileset(delta: Int) {
        val current = map ?: return
        val count = current.tilesets.size
        if (count <= 1 || delta == 0) return
        val currentIdx = activeTilesetIndex.coerceIn(0, count - 1)
        val nextIdx = ((currentIdx + delta) % count + count) % count
        selectTileset(nextIdx)
    }

    /** Returns an existing built-in tileset matching [path], or adds & loads it into the current map. */
    fun ensureBuiltinTileset(path: String): TmxTileset? {
        val current = map ?: return null
        current.tilesets.firstOrNull { it.source.equals(path, true) }?.let { return it }
        val definition = services.builtins.resolveTsx(path) ?: return null
        val tileset = definition.copyDefinition(firstGid = current.nextFreeFirstGid(), source = path)
        loadImage(tileset, null)?.let { imageMap[tileset] = it }
        current.tilesets += tileset
        bumpStructure()
        return tileset
    }

    /** Resolves either a built-in ridges TSX tileset OR synthesizes an inline built-in bitmap transition tileset. */
    fun ensureTransitionTileset(info: TransitionTilesetInfo): TmxTileset? {
        info.tsxPath?.let { return ensureBuiltinTileset(it) }
        val bmp = info.bitmapName ?: return null
        val current = map ?: return null
        current.tilesets.firstOrNull { it.image.equals(bmp, true) }?.let { return it }
        val tileset = AutoTileEngine.synthesizeBuiltinBitmapTileset(info, current.nextFreeFirstGid())
        loadImage(tileset, null)?.let { imageMap[tileset] = it }
        // Re-apply tile properties now that loadImage synced exact tileCount (3x5 vs 3x7).
        tileset.tileProperties.clear()
        AutoTileEngine.applyStandardTransitionProperties(tileset, info)
        current.tilesets += tileset
        bumpStructure()
        return tileset
    }

    fun addBuiltinTileset(path: String) {
        val current = map ?: return
        if (current.tilesets.any { it.source.equals(path, true) }) {
            setStatus("mapeditor.status.tilesetExists", error = true)
            return
        }
        val definition = services.builtins.resolveTsx(path)
        if (definition == null) {
            setStatus("mapeditor.status.tilesetNotFound", path, error = true)
            return
        }
        val tileset = definition.copyDefinition(firstGid = current.nextFreeFirstGid(), source = path)
        loadImage(tileset, null)?.let { imageMap[tileset] = it }
        current.tilesets += tileset
        activeTilesetIndex = current.tilesets.size - 1
        services.tilesetMemory.recordOpenedBuiltin(path)
        pushHistory(HistoryEntry("mapeditor.history.addTileset", { current.tilesets.remove(tileset) }, {
            if (tileset !in current.tilesets) current.tilesets += tileset
        }))
        bumpStructure()
        invalidateAllTiles()
        revalidate()
    }

    /** Imports a custom `.tsx` tileset file (preserving tile properties & embedding its PNG when found). */
    fun importCustomTsxTileset(tsxFile: File, tsxBytes: ByteArray) {
        val current = map ?: return
        val parsed = runCatching { TmxParser.parseTsx(tsxBytes) }.getOrNull()
        if (parsed == null) {
            setStatus("mapeditor.error.notTileset", error = true)
            return
        }
        val tileset = parsed.copyDefinition(firstGid = current.nextFreeFirstGid(), source = null)
        tileset.imageBaseDir = tsxFile.parentFile
        if (tileset.name.isBlank()) tileset.name = tsxFile.nameWithoutExtension.ifBlank { "custom" }

        // Embed custom PNG bytes when present on disk so the saved TMX stays self-contained.
        val sourcePath = tileset.imageSource.ifBlank { tileset.image }
        val candidatePng = listOfNotNull(
            tsxFile.parentFile?.let { File(it, sourcePath) },
            tsxFile.parentFile?.let { File(it, tileset.image) },
        ).firstOrNull { it.isFile }

        if (candidatePng != null && !services.builtins.isBuiltinImage(tileset.image)) {
            val pngBytes = runCatching { candidatePng.readBytes() }.getOrNull()
            if (pngBytes != null) {
                tileset.properties[TmxTileset.EMBEDDED_PNG] = Base64.getEncoder().encodeToString(pngBytes)
                tileset.image = sanitizeFileName(candidatePng.nameWithoutExtension.ifBlank { tileset.name }) + ".png"
                tileset.builtin = false
            }
        }
        loadImage(tileset, tsxFile.parentFile)?.let { imageMap[tileset] = it }
        current.tilesets += tileset
        activeTilesetIndex = current.tilesets.size - 1
        services.tilesetMemory.recordActiveTileset(tileset)
        if (tsxFile.isFile) services.tilesetMemory.recordRecentTsx(tsxFile)
        pushHistory(HistoryEntry("mapeditor.history.importTileset", { current.tilesets.remove(tileset) }, {
            if (tileset !in current.tilesets) current.tilesets += tileset
        }))
        bumpStructure()
        invalidateAllTiles()
        revalidate()
        if (tileset.missing) {
            setStatus("mapeditor.status.tsxImportedMissingPng", tileset.name, error = true)
        } else {
            setStatus("mapeditor.status.tilesetImported", tileset.name, tileset.tileCount)
        }
    }

    /** Imports a PNG as a custom tileset that is embedded (`embedded_png`) when saving. */
    fun importCustomTileset(name: String, png: ByteArray, tileWidth: Int, tileHeight: Int, spacing: Int, margin: Int = 0) {
        val current = map ?: return
        val raster = TilesetImageLoader.decode(png)
        if (raster == null) {
            setStatus("mapeditor.status.imageInvalid", error = true)
            return
        }
        val baseName = name.substringBeforeLast('.').ifBlank { "custom" }
        val tileset = TmxTileset(
            firstGid = current.nextFreeFirstGid(),
            name = baseName,
            tileWidth = tileWidth.coerceIn(1, 512),
            tileHeight = tileHeight.coerceIn(1, 512),
            spacing = spacing.coerceIn(0, 64),
            margin = margin.coerceIn(0, 64),
            image = sanitizeFileName(baseName) + ".png",
        )
        tileset.properties[TmxTileset.EMBEDDED_PNG] = Base64.getEncoder().encodeToString(png)
        tileset.syncGeometry(raster.width, raster.height)
        imageMap[tileset] = TilesetImage(raster, imageBitmapFromArgb(raster.width, raster.height, raster.pixels), averageColors(tileset, raster))
        current.tilesets += tileset
        activeTilesetIndex = current.tilesets.size - 1
        services.tilesetMemory.recordActiveTileset(tileset)
        pushHistory(HistoryEntry("mapeditor.history.importTileset", { current.tilesets.remove(tileset) }, {
            if (tileset !in current.tilesets) current.tilesets += tileset
        }))
        bumpStructure()
        invalidateAllTiles()
        revalidate()
        setStatus("mapeditor.status.tilesetImported", tileset.name, tileset.tileCount)
    }

    /** Supplies a PNG for a tileset whose image is missing; it becomes an embedded inline tileset. */
    fun attachImage(index: Int, png: ByteArray) {
        val current = map ?: return
        val tileset = current.tilesets.getOrNull(index) ?: return
        val raster = TilesetImageLoader.decode(png)
        if (raster == null) {
            setStatus("mapeditor.status.imageInvalid", error = true)
            return
        }
        val before = tileset.copyDefinition()
        val beforeImage = imageMap[tileset]
        tileset.properties[TmxTileset.EMBEDDED_PNG] = Base64.getEncoder().encodeToString(png)
        tileset.source = null
        if (tileset.image.isBlank()) tileset.image = sanitizeFileName(tileset.name.ifBlank { "custom" }) + ".png"
        tileset.builtin = false
        tileset.missing = false
        tileset.syncGeometry(raster.width, raster.height)
        val after = tileset.copyDefinition()
        val afterImage = TilesetImage(raster, imageBitmapFromArgb(raster.width, raster.height, raster.pixels), averageColors(tileset, raster))
        imageMap[tileset] = afterImage
        fun restore(state: TmxTileset, image: TilesetImage?) {
            tileset.source = state.source
            tileset.properties.clear(); tileset.properties.putAll(state.properties)
            tileset.image = state.image
            tileset.columns = state.columns; tileset.tileCount = state.tileCount
            tileset.imageWidth = state.imageWidth; tileset.imageHeight = state.imageHeight
            tileset.builtin = state.builtin; tileset.missing = state.missing
            if (image == null) imageMap.remove(tileset) else imageMap[tileset] = image
        }
        pushHistory(HistoryEntry("mapeditor.history.attachImage", { restore(before, beforeImage) }, { restore(after, afterImage) }))
        bumpStructure()
        invalidateAllTiles()
        revalidate()
    }

    /**
     * Adds, updates, or removes a gameplay tile property (e.g. `res_pool`, `water`, `cliff`, `lava`, `trees`)
     * on [localId] of tileset [tilesetIndex]. If the tileset references an external `.tsx`, it is converted
     * to an inline tileset so the custom properties are serialized into the TMX map.
     */
    fun setTileProperty(tilesetIndex: Int, localId: Int, key: String, value: String?) {
        val current = map ?: return
        val tileset = current.tilesets.getOrNull(tilesetIndex) ?: return
        val trimmed = key.trim()
        if (trimmed.isEmpty() || localId < 0) return
        val beforeSource = tileset.source
        val beforeProps = tileset.tileProperties[localId]?.let { io.github.rwpp.mapeditor.tmx.TmxProperties(it) }
        fun applyState(src: String?, props: io.github.rwpp.mapeditor.tmx.TmxProperties?) {
            tileset.source = src
            if (props == null || props.isEmpty()) {
                tileset.tileProperties.remove(localId)
            } else {
                tileset.tileProperties[localId] = io.github.rwpp.mapeditor.tmx.TmxProperties(props)
            }
        }
        val afterProps = io.github.rwpp.mapeditor.tmx.TmxProperties(beforeProps ?: emptyMap()).apply {
            if (value == null) remove(trimmed) else put(trimmed, value)
        }
        val afterSource = if (tileset.source != null) null else tileset.source
        applyState(afterSource, afterProps)
        pushHistory(
            HistoryEntry(
                labelKey = "mapeditor.history.tileProperty",
                undo = { applyState(beforeSource, beforeProps) },
                redo = { applyState(afterSource, afterProps) },
            ),
        )
        bumpStructure()
        revalidate()
    }

    /** Imports an existing `.tsx` tileset file (from library, mods, or disk) into the current map. */
    fun importTsxTileset(tsxFile: File, embedIntoMap: Boolean = true): Boolean {
        val current = map ?: return false
        val parsed = services.tilesetLibrary.loadTsxFile(tsxFile)
        if (parsed == null) {
            setStatus("mapeditor.status.tsxInvalid", tsxFile.name, error = true)
            return false
        }
        val mapDir = file?.absoluteFile?.parentFile
        val tileset = parsed.copyDefinition(firstGid = current.nextFreeFirstGid(), source = null)
        val loaded = loadImage(tileset, mapDir)
        if (loaded == null) {
            setStatus("mapeditor.status.imageInvalid", error = true)
            return false
        }
        if (!tileset.builtin) {
            if (embedIntoMap) {
                val pngBytes = services.tilesetLibrary.extractPngBytes(tileset, loaded.raster, mapDir)
                if (pngBytes != null) {
                    tileset.properties[TmxTileset.EMBEDDED_PNG] = Base64.getEncoder().encodeToString(pngBytes)
                }
                tileset.source = null
            } else if (mapDir != null) {
                val rel = runCatching { tsxFile.absoluteFile.relativeTo(mapDir).invariantSeparatorsPath }.getOrNull()
                tileset.source = rel ?: tsxFile.name
            }
        }
        imageMap[tileset] = loaded
        current.tilesets += tileset
        activeTilesetIndex = current.tilesets.size - 1
        services.tilesetMemory.recordActiveTileset(tileset)
        services.tilesetMemory.recordRecentTsx(tsxFile)
        pushHistory(HistoryEntry("mapeditor.history.importTileset", { current.tilesets.remove(tileset) }, {
            if (tileset !in current.tilesets) current.tilesets += tileset
        }))
        bumpStructure()
        invalidateAllTiles()
        revalidate()
        setStatus("mapeditor.status.tilesetImported", tileset.name, tileset.tileCount)
        return true
    }

    /** Converts an external `.tsx` tileset into a self-contained inline/embedded tileset. */
    fun embedTileset(index: Int): Boolean {
        val current = map ?: return false
        val tileset = current.tilesets.getOrNull(index) ?: return false
        val before = tileset.copyDefinition()
        val raster = imageMap[tileset]?.raster
        val mapDir = file?.absoluteFile?.parentFile
        if (!tileset.builtin && tileset.embeddedPng == null) {
            val png = services.tilesetLibrary.extractPngBytes(tileset, raster, mapDir)
            if (png != null) {
                tileset.properties[TmxTileset.EMBEDDED_PNG] = Base64.getEncoder().encodeToString(png)
            }
        }
        tileset.source = null
        val after = tileset.copyDefinition()
        fun restore(snap: TmxTileset) {
            tileset.source = snap.source
            tileset.properties.clear(); tileset.properties.putAll(snap.properties)
        }
        pushHistory(HistoryEntry("mapeditor.history.embedTileset", { restore(before) }, { restore(after) }))
        bumpStructure()
        revalidate()
        setStatus("mapeditor.status.tilesetEmbedded", tileset.name)
        return true
    }

    /** Updates a tileset's editable metadata (name, tile size, spacing, margin, transparent color key). */
    fun updateTilesetMetadata(
        index: Int,
        name: String,
        tileWidth: Int,
        tileHeight: Int,
        spacing: Int,
        margin: Int,
        imageTrans: String?,
    ) {
        val current = map ?: return
        val tileset = current.tilesets.getOrNull(index) ?: return
        val cleanName = name.trim().ifBlank { tileset.name }
        val tw = tileWidth.coerceIn(1, 512)
        val th = tileHeight.coerceIn(1, 512)
        val sp = spacing.coerceIn(0, 64)
        val mg = margin.coerceIn(0, 64)
        val trans = imageTrans?.trim()?.removePrefix("#")?.takeIf { it.length == 6 }
        val before = tileset.copyDefinition()
        val beforeImg = imageMap[tileset]
        val changedMeta = cleanName != before.name || tw != before.tileWidth || th != before.tileHeight ||
            sp != before.spacing || mg != before.margin || trans != before.imageTrans
        if (!changedMeta) return
        tileset.name = cleanName
        tileset.tileWidth = tw
        tileset.tileHeight = th
        tileset.spacing = sp
        tileset.margin = mg
        tileset.imageTrans = trans
        if (tileset.source != null) tileset.source = null
        val mapDir = file?.absoluteFile?.parentFile
        val reloaded = loadImage(tileset, mapDir) ?: beforeImg?.also {
            tileset.syncGeometry(it.bitmap.width, it.bitmap.height)
        }?.let { TilesetImage(it.raster, it.bitmap, averageColors(tileset, it.raster, it.bitmap)) }
        if (reloaded != null) imageMap[tileset] = reloaded
        val after = tileset.copyDefinition()
        val afterImg = imageMap[tileset]
        fun applySnap(snap: TmxTileset, img: TilesetImage?) {
            tileset.name = snap.name; tileset.source = snap.source
            tileset.tileWidth = snap.tileWidth; tileset.tileHeight = snap.tileHeight
            tileset.spacing = snap.spacing; tileset.margin = snap.margin
            tileset.imageTrans = snap.imageTrans
            tileset.columns = snap.columns; tileset.tileCount = snap.tileCount
            tileset.imageWidth = snap.imageWidth; tileset.imageHeight = snap.imageHeight
            if (img != null) imageMap[tileset] = img
        }
        pushHistory(HistoryEntry("mapeditor.history.editTileset", { applySnap(before, beforeImg) }, { applySnap(after, afterImg) }))
        bumpStructure()
        invalidateAllTiles()
        revalidate()
    }

    /** Saves any tileset (including inline/embedded tilesets) to the personal quick-open library. */
    fun saveTilesetToLibrary(index: Int, preferredName: String? = null): File? {
        val current = map ?: return null
        val tileset = current.tilesets.getOrNull(index) ?: return null
        val mapDir = file?.absoluteFile?.parentFile
        val saved = runCatching {
            services.tilesetLibrary.saveToLibrary(tileset, imageMap[tileset]?.raster, mapDir, preferredName)
        }.getOrNull() ?: return null
        services.tilesetMemory.recordRecentTsx(saved)
        setStatus("mapeditor.status.tilesetSavedLibrary", saved.nameWithoutExtension)
        return saved
    }

    /** Exports any tileset (including inline/embedded tilesets) as a `.tsx` file (and companion `.png`). */
    fun exportTilesetTsx(index: Int, targetFile: File, includeEmbeddedPng: Boolean = false): Pair<File, File?>? {
        val current = map ?: return null
        val tileset = current.tilesets.getOrNull(index) ?: return null
        val mapDir = file?.absoluteFile?.parentFile
        val exported = runCatching {
            services.tilesetLibrary.exportTsxPackage(
                tileset = tileset,
                targetTsxFile = targetFile,
                raster = imageMap[tileset]?.raster,
                mapDirectory = mapDir,
                includeEmbeddedPng = includeEmbeddedPng,
            )
        }.getOrNull() ?: return null
        services.tilesetMemory.recordRecentTsx(exported.first)
        setStatus("mapeditor.status.tilesetExported", exported.first.name)
        return exported
    }

    fun extractTilesetPngBytes(index: Int): ByteArray? {
        val current = map ?: return null
        val tileset = current.tilesets.getOrNull(index) ?: return null
        return services.tilesetLibrary.extractPngBytes(tileset, imageMap[tileset]?.raster, file?.absoluteFile?.parentFile)
    }

    /** Removes all tilesets that have zero references across all layers and objects. */
    fun removeUnusedTilesets(): Int {
        val current = map ?: return 0
        val usage = TmxOptimizer.analyzeUsage(current)
        val unused = usage.filter { it.referencedGids == 0 }.map { current.tilesets[it.tilesetIndex] }
        if (unused.isEmpty() || unused.size == current.tilesets.size) return 0
        val snapshot = ArrayList(current.tilesets)
        current.tilesets.removeAll(unused.toSet())
        val after = ArrayList(current.tilesets)
        clampSelection()
        pushHistory(
            HistoryEntry(
                labelKey = "mapeditor.history.removeTileset",
                undo = { current.tilesets.clear(); current.tilesets.addAll(snapshot) },
                redo = { current.tilesets.clear(); current.tilesets.addAll(after) },
            ),
        )
        bumpStructure()
        invalidateAllTiles()
        revalidate()
        setStatus("mapeditor.status.unusedTilesetsRemoved", unused.size)
        return unused.size
    }

    fun removeTileset(index: Int) {
        val current = map ?: return
        val tileset = current.tilesets.getOrNull(index) ?: return
        if (isTilesetUsed(current, tileset)) {
            setStatus("mapeditor.status.tilesetInUse", tileset.name, error = true)
            return
        }
        current.tilesets.removeAt(index)
        clampSelection()
        pushHistory(HistoryEntry("mapeditor.history.removeTileset", { current.tilesets.add(min(index, current.tilesets.size), tileset) }, {
            current.tilesets.remove(tileset)
        }))
        bumpStructure()
        invalidateAllTiles()
        revalidate()
    }

    private fun isTilesetUsed(map: TmxMap, tileset: TmxTileset): Boolean {
        val last = map.tilesets.filter { it.firstGid > tileset.firstGid }.minOfOrNull { it.firstGid } ?: Int.MAX_VALUE
        fun inRange(gid: Int): Boolean { val raw = rawGid(gid); return raw >= tileset.firstGid && raw < last }
        for (item in map.allLeafLayers()) when (item) {
            is TmxTileLayer -> if (item.data.any(::inRange)) return true
            is TmxObjectGroup -> if (item.objects.any { it.gid?.let(::inRange) == true }) return true
            is TmxImageLayer, is TmxGroupLayer -> Unit
        }
        return false
    }

    // ------------------------------------------------------------------ map

    fun resizeMap(newWidth: Int, newHeight: Int) {
        val current = map ?: return
        val width = newWidth.coerceIn(1, MapFactory.MAX_DIMENSION)
        val height = newHeight.coerceIn(1, MapFactory.MAX_DIMENSION)
        val oldWidth = current.width
        val oldHeight = current.height
        if (width == oldWidth && height == oldHeight) return
        val snapshots = current.allLeafLayers().filterIsInstance<TmxTileLayer>().map { it to it.data }
        fun apply(w: Int, h: Int, resize: Boolean) {
            current.width = w
            current.height = h
            for ((layer, old) in snapshots) {
                if (resize) {
                    val next = IntArray(w * h)
                    for (y in 0 until min(oldHeight, h)) System.arraycopy(old, y * oldWidth, next, y * w, min(oldWidth, w))
                    layer.data = next
                } else {
                    layer.data = old
                }
                layer.width = w
                layer.height = h
            }
        }
        apply(width, height, true)
        pushHistory(HistoryEntry("mapeditor.history.resize", { apply(oldWidth, oldHeight, false) }, { apply(width, height, true) }))
        bumpStructure()
        invalidateAllTiles()
        revalidate()
        setStatus("mapeditor.status.resized", width, height)
    }

    fun setMapProperty(key: String, value: String?) {
        val current = map ?: return
        val before = current.properties[key]
        if (before == value) return
        fun apply(v: String?) { if (v == null) current.properties.remove(key) else current.properties[key] = v }
        apply(value)
        pushHistory(HistoryEntry("mapeditor.history.mapProperty", { apply(before) }, { apply(value) }, "map-property-$key"))
        bumpStructure()
    }

    // ------------------------------------------------------------------ whole-map transforms & generators

    private fun runWholeMapTransform(labelKey: String, transform: (TmxMap) -> Unit) {
        val current = map ?: return
        val beforeLayers = current.allLeafLayers().filterIsInstance<TmxTileLayer>().map { it to it.data.copyOf() }
        val beforeObjects = current.allLeafLayers().filterIsInstance<TmxObjectGroup>().map { grp -> grp to grp.objects.map { it.copy() } }
        transform(current)
        val afterLayers = current.allLeafLayers().filterIsInstance<TmxTileLayer>().map { it to it.data.copyOf() }
        val afterObjects = current.allLeafLayers().filterIsInstance<TmxObjectGroup>().map { grp -> grp to grp.objects.map { it.copy() } }
        fun restore(
            layers: List<Pair<TmxTileLayer, IntArray>>,
            objects: List<Pair<TmxObjectGroup, List<TmxObject>>>,
        ) {
            for ((layer, data) in layers) layer.data = data.copyOf()
            for ((grp, list) in objects) {
                grp.objects.clear()
                grp.objects.addAll(list.map { it.copy() })
            }
        }
        pushHistory(HistoryEntry(labelKey, { restore(beforeLayers, beforeObjects) }, { restore(afterLayers, afterObjects) }))
        bumpStructure()
        invalidateAllTiles()
        revalidate()
    }

    fun flipMapHorizontal(flipTileFlags: Boolean = true) {
        runWholeMapTransform("mapeditor.history.flipMapH") { current ->
            val w = current.width; val h = current.height
            for (layer in current.layers.filterIsInstance<TmxTileLayer>()) {
                val src = layer.data.copyOf()
                for (y in 0 until h) for (x in 0 until w) {
                    val gid = src[y * w + (w - 1 - x)]
                    layer.data[y * w + x] = if (flipTileFlags) Stamp.flipGidH(gid) else gid
                }
            }
            val mapPxW = current.pixelWidth.toDouble()
            for (grp in current.allLeafLayers().filterIsInstance<TmxObjectGroup>()) {
                for (obj in grp.objects) {
                    val verts = obj.vertices()
                    if (verts != null) {
                        obj.x = mapPxW - obj.x
                        for (i in verts.indices) verts[i] = TmxPoint(-verts[i].x, verts[i].y)
                    } else {
                        obj.x = (mapPxW - obj.width - obj.x).coerceIn(0.0, max(0.0, mapPxW - obj.width))
                    }
                    obj.rotation?.let { obj.rotation = -it }
                }
            }
        }
        setStatus("mapeditor.status.mapTransformed")
    }

    fun flipMapVertical(flipTileFlags: Boolean = true) {
        runWholeMapTransform("mapeditor.history.flipMapV") { current ->
            val w = current.width; val h = current.height
            for (layer in current.layers.filterIsInstance<TmxTileLayer>()) {
                val src = layer.data.copyOf()
                for (y in 0 until h) for (x in 0 until w) {
                    val gid = src[(h - 1 - y) * w + x]
                    layer.data[y * w + x] = if (flipTileFlags) Stamp.flipGidV(gid) else gid
                }
            }
            val mapPxH = current.pixelHeight.toDouble()
            for (grp in current.allLeafLayers().filterIsInstance<TmxObjectGroup>()) {
                for (obj in grp.objects) {
                    val verts = obj.vertices()
                    if (verts != null) {
                        obj.y = mapPxH - obj.y
                        for (i in verts.indices) verts[i] = TmxPoint(verts[i].x, -verts[i].y)
                    } else if (obj.gid != null) {
                        val h = if (obj.height > 0.0) obj.height else current.tileHeight.toDouble()
                        obj.y = (mapPxH - obj.y + h).coerceIn(h, mapPxH)
                    } else {
                        obj.y = (mapPxH - obj.height - obj.y).coerceIn(0.0, max(0.0, mapPxH - obj.height))
                    }
                    obj.rotation?.let { obj.rotation = 180.0 - it }
                }
            }
        }
        setStatus("mapeditor.status.mapTransformed")
    }

    fun rotateMap180(flipTileFlags: Boolean = true) {
        runWholeMapTransform("mapeditor.history.rotateMap180") { current ->
            val w = current.width; val h = current.height
            for (layer in current.layers.filterIsInstance<TmxTileLayer>()) {
                val src = layer.data.copyOf()
                for (y in 0 until h) for (x in 0 until w) {
                    val gid = src[(h - 1 - y) * w + (w - 1 - x)]
                    layer.data[y * w + x] = if (flipTileFlags) Stamp.flipGidV(Stamp.flipGidH(gid)) else gid
                }
            }
            val mapPxW = current.pixelWidth.toDouble()
            val mapPxH = current.pixelHeight.toDouble()
            for (grp in current.allLeafLayers().filterIsInstance<TmxObjectGroup>()) {
                for (obj in grp.objects) {
                    val verts = obj.vertices()
                    if (verts != null) {
                        obj.x = mapPxW - obj.x
                        obj.y = mapPxH - obj.y
                        for (i in verts.indices) verts[i] = TmxPoint(-verts[i].x, -verts[i].y)
                    } else if (obj.gid != null) {
                        val h = if (obj.height > 0.0) obj.height else current.tileHeight.toDouble()
                        obj.x = (mapPxW - obj.width - obj.x).coerceIn(0.0, max(0.0, mapPxW - obj.width))
                        obj.y = (mapPxH - obj.y + h).coerceIn(h, mapPxH)
                    } else {
                        obj.x = (mapPxW - obj.width - obj.x).coerceIn(0.0, max(0.0, mapPxW - obj.width))
                        obj.y = (mapPxH - obj.height - obj.y).coerceIn(0.0, max(0.0, mapPxH - obj.height))
                    }
                    obj.rotation?.let { obj.rotation = (it + 180.0) % 360.0 }
                }
            }
        }
        setStatus("mapeditor.status.mapTransformed")
    }

    fun mirrorHalfMap(mode: HalfMirrorMode, flipTileFlags: Boolean = true) {
        runWholeMapTransform("mapeditor.history.mirrorHalf") { current ->
            val w = current.width; val h = current.height
            val halfW = w / 2; val halfH = h / 2
            for (layer in current.layers.filterIsInstance<TmxTileLayer>()) {
                val src = layer.data.copyOf()
                when (mode) {
                    HalfMirrorMode.LEFT_TO_RIGHT -> {
                        for (y in 0 until h) for (x in 0 until halfW) {
                            val g = src[y * w + x]
                            layer.data[y * w + (w - 1 - x)] = if (flipTileFlags) Stamp.flipGidH(g) else g
                        }
                    }
                    HalfMirrorMode.TOP_TO_BOTTOM -> {
                        for (y in 0 until halfH) for (x in 0 until w) {
                            val g = src[y * w + x]
                            layer.data[(h - 1 - y) * w + x] = if (flipTileFlags) Stamp.flipGidV(g) else g
                        }
                    }
                    HalfMirrorMode.TOP_LEFT_QUAD -> {
                        for (y in 0 until halfH) for (x in 0 until halfW) {
                            val g = src[y * w + x]
                            layer.data[y * w + (w - 1 - x)] = if (flipTileFlags) Stamp.flipGidH(g) else g
                            layer.data[(h - 1 - y) * w + x] = if (flipTileFlags) Stamp.flipGidV(g) else g
                            layer.data[(h - 1 - y) * w + (w - 1 - x)] = if (flipTileFlags) Stamp.flipGidV(Stamp.flipGidH(g)) else g
                        }
                    }
                    HalfMirrorMode.ROTATE_180_HALF -> {
                        for (y in 0 until h) for (x in 0 until halfW) {
                            val g = src[y * w + x]
                            layer.data[(h - 1 - y) * w + (w - 1 - x)] = if (flipTileFlags) Stamp.flipGidV(Stamp.flipGidH(g)) else g
                        }
                    }
                }
            }
        }
        setStatus("mapeditor.status.mapTransformed")
    }

    /** Applies a generated terrain map (from PNG or Mindustry procedural generator) in one undoable step. */
    fun applyGeneratedMap(result: GeneratedMapResult, edgeStyle: AutoTileEdgeStyle, applyAutoTile: Boolean) {
        val current = map ?: return
        if (result.width != current.width || result.height != current.height) return
        runWholeMapTransform("mapeditor.history.generateTerrain") { mapRef ->
            val ground = mapRef.layers.firstOrNull { it is TmxTileLayer && it.name.equals("ground", true) } as? TmxTileLayer
                ?: mapRef.layers.filterIsInstance<TmxTileLayer>().firstOrNull()
                ?: return@runWholeMapTransform
            val items = mapRef.layers.firstOrNull { it is TmxTileLayer && it.name.equals("items", true) } as? TmxTileLayer
            items?.data?.fill(0)

            if (applyAutoTile) {
                AutoTileEngine.applyWholeMapFromGrid(
                    map = mapRef,
                    layer = ground,
                    builtins = services.builtins,
                    terrainGrid = result.terrainGrid,
                    edgeStyle = edgeStyle,
                    ensureBuiltinTileset = ::ensureBuiltinTileset,
                    ensureTransitionTileset = ::ensureTransitionTileset,
                    writeTile = { x, y, gid -> ground.data[y * ground.width + x] = gid },
                )
            } else {
                val cache = HashMap<String, Int>()
                for (y in 0 until ground.height) for (x in 0 until ground.width) {
                    val id = result.terrainGrid[y * ground.width + x]
                    val gid = cache.getOrPut(id) {
                        val spec = AutoTileEngine.terrainById(id) ?: return@getOrPut 0
                        val ts = ensureBuiltinTileset(spec.baseTsx) ?: return@getOrPut 0
                        AutoTileEngine.baseGidFor(spec, ts)
                    }
                    if (gid != 0) ground.data[y * ground.width + x] = gid
                }
            }

            if (items != null && result.resourceCells.isNotEmpty()) {
                val miscTs = ensureBuiltinTileset("misc.tsx")
                if (miscTs != null && miscTs.tileCount >= 9) {
                    // Stamp the COMPLETE 3x3 official resource pool block (local ids 0..8, with res_pool at center id=4).
                    for ((rx, ry) in result.resourceCells) {
                        for (dy in -1..1) for (dx in -1..1) {
                            val gx = rx + dx
                            val gy = ry + dy
                            if (items.inBounds(gx, gy)) {
                                val localId = (dy + 1) * 3 + (dx + 1)
                                items.data[gy * items.width + gx] = miscTs.firstGid + localId
                            }
                        }
                    }
                }
            }
            if (items != null && result.treeCells.isNotEmpty()) {
                val miscTs = ensureBuiltinTileset("misc.tsx")
                if (miscTs != null && miscTs.tileCount >= 15) {
                    // Stamp genuine 1x1 transparent tree unit tiles (misc.tsx ids 10..14), never cropped 3x3 grass-tree tiles.
                    val rng = Random(result.width * 31 + result.height + result.treeCells.size)
                    for ((tx, ty) in result.treeCells) {
                        if (items.inBounds(tx, ty) && items.data[ty * items.width + tx] == 0) {
                            items.data[ty * items.width + tx] = miscTs.firstGid + 10 + rng.nextInt(5)
                        }
                    }
                }
            }
        }
        setStatus("mapeditor.status.terrainGenerated")
    }

    /** Re-runs auto-tile transitions over the entire Ground layer based on each cell's detected terrain type. */
    fun autoTileEntireMap(edgeStyle: AutoTileEdgeStyle = autoTileEdgeStyle) {
        val current = map ?: return
        runWholeMapTransform("mapeditor.history.autoTileMap") { mapRef ->
            val ground = mapRef.layers.firstOrNull { it is TmxTileLayer && it.name.equals("ground", true) } as? TmxTileLayer
                ?: mapRef.layers.filterIsInstance<TmxTileLayer>().firstOrNull()
                ?: return@runWholeMapTransform
            val grid = Array(ground.width * ground.height) { idx ->
                val raw = rawGid(ground.data[idx])
                AutoTileEngine.cellTerrainId(mapRef, raw) ?: "longgrass"
            }
            AutoTileEngine.applyWholeMapFromGrid(
                map = mapRef,
                layer = ground,
                builtins = services.builtins,
                terrainGrid = grid,
                edgeStyle = edgeStyle,
                ensureBuiltinTileset = ::ensureBuiltinTileset,
                ensureTransitionTileset = ::ensureTransitionTileset,
                writeTile = { x, y, gid -> ground.data[y * ground.width + x] = gid },
            )
        }
        setStatus("mapeditor.status.autoTileMapDone")
    }

    // ------------------------------------------------------------------ view

    fun fitToView() {
        val current = map ?: return
        if (viewportWidth <= 0f || viewportHeight <= 0f) return
        val scale = min(viewportWidth / current.pixelWidth, viewportHeight / current.pixelHeight) * 0.95f
        zoom = scale.coerceIn(MIN_ZOOM, MAX_ZOOM)
        offsetX = (viewportWidth - current.pixelWidth * zoom) / 2f
        offsetY = (viewportHeight - current.pixelHeight * zoom) / 2f
        pendingFit = false
    }

    fun zoomAt(screenX: Float, screenY: Float, factor: Float) {
        val next = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val worldX = (screenX - offsetX) / zoom
        val worldY = (screenY - offsetY) / zoom
        zoom = next
        offsetX = screenX - worldX * next
        offsetY = screenY - worldY * next
    }

    fun centerOn(worldX: Double, worldY: Double) {
        offsetX = (viewportWidth / 2f - worldX * zoom).toFloat()
        offsetY = (viewportHeight / 2f - worldY * zoom).toFloat()
    }

    /** Jumps to a validation issue: selects its layer/object and centers the view. */
    fun focusIssue(issue: ValidationIssue) {
        val current = map ?: return
        issue.layerIndex?.let { index ->
            activePanelLayerIndex = index
            when (current.layers.getOrNull(index)) {
                is TmxTileLayer -> activeLayerIndex = index
                is TmxObjectGroup -> activeObjectGroupIndex = index
                is TmxImageLayer, is TmxGroupLayer, null -> Unit
            }
        }
        issue.objectId?.let { id ->
            val group = current.layers.getOrNull(issue.layerIndex ?: -1) as? TmxObjectGroup
            val obj = group?.objects?.firstOrNull { it.id == id }
            if (obj != null) {
                selectedObjectId = id
                val (x, y, w, h) = objectBounds(obj)
                centerOn(x + w / 2, y + h / 2)
            }
        }
        if (issue.tileX != null && issue.tileY != null) {
            centerOn((issue.tileX + 0.5) * current.tileWidth, (issue.tileY + 0.5) * current.tileHeight)
        }
        bumpStructure()
    }

    companion object {
        const val MIN_ZOOM = 0.02f
        const val MAX_ZOOM = 8f

        private fun averageColors(tileset: TmxTileset, raster: TileRaster?, bitmap: ImageBitmap): IntArray {
            if (raster != null) return averageColors(tileset, raster)
            // Read a strip at a time instead of duplicating the whole atlas in the Java heap.
            val rows = min(bitmap.height, tileset.tileHeight.coerceIn(1, 64))
            val pixels = IntArray(bitmap.width * rows)
            var top = -rows
            return sampleColors(tileset, bitmap.width, bitmap.height) { x, y ->
                if (y < top || y >= top + rows) {
                    top = y
                    bitmap.readPixels(pixels, 0, top, bitmap.width, min(rows, bitmap.height - top))
                }
                pixels[(y - top) * bitmap.width + x]
            }
        }

        fun averageColors(tileset: TmxTileset, raster: TileRaster): IntArray =
            sampleColors(tileset, raster.width, raster.height) { x, y -> raster.pixels[y * raster.width + x] }

        private inline fun sampleColors(tileset: TmxTileset, width: Int, height: Int, pixelAt: (Int, Int) -> Int): IntArray {
            val count = max(tileset.tileCount, 0)
            return IntArray(count) { local ->
                val (sx, sy, sw, sh) = tileset.sourceRect(local)
                var a = 0L; var r = 0L; var g = 0L; var b = 0L; var n = 0L
                val step = max(1, min(sw, sh) / 5)
                var y = sy
                while (y < sy + sh && y < height) {
                    var x = sx
                    while (x < sx + sw && x < width) {
                        val pixel = pixelAt(x, y)
                        val alpha = pixel ushr 24
                        a += alpha; r += ((pixel shr 16) and 0xFF) * alpha; g += ((pixel shr 8) and 0xFF) * alpha; b += (pixel and 0xFF) * alpha
                        n++
                        x += step
                    }
                    y += step
                }
                if (n == 0L || a == 0L) 0 else {
                    val alpha = (a / n).toInt()
                    (alpha shl 24) or ((r / a).toInt() shl 16) or ((g / a).toInt() shl 8) or (b / a).toInt()
                }
            }
        }

        private fun sanitizeFileName(text: String): String = text.replace(Regex("[^A-Za-z0-9_.-]+"), "_").trim('_').ifBlank { "custom" }

        private fun pointInPolygon(px: Double, py: Double, points: List<TmxPoint>): Boolean {
            var inside = false
            var j = points.lastIndex
            for (i in points.indices) {
                val xi = points[i].x
                val yi = points[i].y
                val xj = points[j].x
                val yj = points[j].y
                val intersects = ((yi > py) != (yj > py)) &&
                    (px < (xj - xi) * (py - yi) / ((yj - yi).takeIf { abs(it) > 1e-12 } ?: 1e-12) + xi)
                if (intersects) inside = !inside
                j = i
            }
            return inside
        }

        private fun distanceToPath(px: Double, py: Double, points: List<TmxPoint>, closed: Boolean): Double {
            if (points.size == 1) return hypot(px - points[0].x, py - points[0].y)
            var minDist = Double.POSITIVE_INFINITY
            val count = if (closed) points.size else points.size - 1
            for (i in 0 until count) {
                val a = points[i]
                val b = points[(i + 1) % points.size]
                val d = distanceToSegment(px, py, a.x, a.y, b.x, b.y)
                if (d < minDist) minDist = d
            }
            return minDist
        }

        private fun distanceToSegment(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            if (lenSq <= 1e-12) return hypot(px - ax, py - ay)
            val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
            return hypot(px - (ax + t * dx), py - (ay + t * dy))
        }

        private fun polygonArea(points: List<TmxPoint>): Double {
            if (points.size < 3) return 0.0
            var sum = 0.0
            var j = points.lastIndex
            for (i in points.indices) {
                sum += (points[j].x + points[i].x) * (points[j].y - points[i].y)
                j = i
            }
            return abs(sum) * 0.5
        }

        private fun bboxArea(points: List<TmxPoint>): Double {
            var minX = Double.POSITIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            for (pt in points) {
                if (pt.x < minX) minX = pt.x
                if (pt.y < minY) minY = pt.y
                if (pt.x > maxX) maxX = pt.x
                if (pt.y > maxY) maxY = pt.y
            }
            return max(0.0, maxX - minX) * max(0.0, maxY - minY)
        }

        fun describeError(failure: Throwable): Pair<String, List<Any?>> = when (failure) {
            is TmxFormatException -> failure.key to failure.args.toList()
            else -> "mapeditor.error.generic" to listOf(failure.message ?: failure::class.simpleName)
        }

        @Suppress("unused")
        private fun near(a: Double, b: Double) = abs(a - b) < 1e-9
    }
}
