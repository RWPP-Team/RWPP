/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/stores/editor.ts), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.editor

import io.github.rwpp.mapeditor.game.BuiltinTilesets
import io.github.rwpp.mapeditor.game.GameAssetSource
import io.github.rwpp.mapeditor.game.MacroBrushStore
import io.github.rwpp.mapeditor.game.TileRaster
import io.github.rwpp.mapeditor.game.TilesetImageLoader
import io.github.rwpp.mapeditor.game.TilesetLibrary
import io.github.rwpp.mapeditor.game.UnitCatalog
import io.github.rwpp.mapeditor.tmx.FLIP_D
import io.github.rwpp.mapeditor.tmx.FLIP_H
import io.github.rwpp.mapeditor.tmx.FLIP_V
import io.github.rwpp.mapeditor.tmx.TmxTileset
import io.github.rwpp.mapeditor.tmx.rawGid
import java.io.File
import java.util.Properties

/**
 * Remembers tileset UI state across drawer toggles, tileset switches, and sessions:
 * per-tileset palette scroll positions, built-in picker scroll/search/group, active tileset key,
 * and recently opened built-in tilesets.
 */
class TilesetUiMemory(private val prefsFile: File) {
    var tileScale: Float = 1.5f
    val paletteScrolls = HashMap<String, Pair<Int, Int>>()
    var pickerFirstIndex: Int = 0
    var pickerFirstOffset: Int = 0
    var pickerQuery: String = ""
    var pickerGroup: String = "all"
    var lastActiveTilesetKey: String? = null
        private set
    val openedBuiltinTilesets = ArrayList<String>()
    /** Recently opened/saved external `.tsx` file paths for one-click reuse. */
    val recentTsxPaths = ArrayList<String>()
    /** Default ON: object & unit placement/dragging snaps to map tile grid (toggleable in Settings). */
    var snapObjectsToGrid: Boolean = true
    /** Ignore zoom threshold & icon hiding for the currently selected object so its name stays visible. */
    var alwaysShowSelectedObjectName: Boolean = false
    /** Canvas font size (sp) for map object labels (8..28sp). */
    var objectLabelFontSize: Float = 10f

    init {
        load()
    }

    fun tilesetKey(tileset: TmxTileset): String =
        (tileset.source?.takeIf(String::isNotBlank) ?: tileset.name.ifBlank { tileset.image }).lowercase()

    fun getPaletteScroll(tileset: TmxTileset): Pair<Int, Int> =
        paletteScrolls[tilesetKey(tileset)] ?: (0 to 0)

    fun savePaletteScroll(tileset: TmxTileset, h: Int, v: Int) {
        paletteScrolls[tilesetKey(tileset)] = h.coerceAtLeast(0) to v.coerceAtLeast(0)
    }

    fun recordActiveTileset(tileset: TmxTileset?) {
        tileset ?: return
        val key = tilesetKey(tileset)
        if (key.isBlank()) return
        lastActiveTilesetKey = key
        tileset.source?.takeIf(String::isNotBlank)?.let { src ->
            if (!BuiltinTilesets.isUnitTilesetPath(src)) {
                addOpenedBuiltinInternal(src)
            }
        }
        save()
    }

    fun recordOpenedBuiltin(path: String) {
        if (path.isBlank() || BuiltinTilesets.isUnitTilesetPath(path)) return
        addOpenedBuiltinInternal(path)
        lastActiveTilesetKey = path.lowercase()
        save()
    }

    private fun addOpenedBuiltinInternal(path: String) {
        openedBuiltinTilesets.removeAll { it.equals(path, ignoreCase = true) }
        openedBuiltinTilesets.add(0, path)
        while (openedBuiltinTilesets.size > 32) openedBuiltinTilesets.removeAt(openedBuiltinTilesets.lastIndex)
    }

    fun recordRecentTsx(file: File) {
        val path = file.absolutePath
        if (path.isBlank()) return
        recentTsxPaths.removeAll { it.equals(path, ignoreCase = true) }
        recentTsxPaths.add(0, path)
        while (recentTsxPaths.size > 32) recentTsxPaths.removeAt(recentTsxPaths.lastIndex)
        save()
    }

    private fun load() {
        if (!prefsFile.isFile) return
        runCatching {
            val props = Properties()
            prefsFile.inputStream().reader(Charsets.UTF_8).use(props::load)
            props.getProperty("tileScale")?.toFloatOrNull()?.takeIf { it in 0.5f..4f }?.let { tileScale = it }
            props.getProperty("lastActiveTilesetKey")?.takeIf(String::isNotBlank)?.let { lastActiveTilesetKey = it }
            props.getProperty("pickerGroup")?.takeIf(String::isNotBlank)?.let { pickerGroup = it }
            props.getProperty("pickerFirstIndex")?.toIntOrNull()?.coerceAtLeast(0)?.let { pickerFirstIndex = it }
            props.getProperty("pickerFirstOffset")?.toIntOrNull()?.coerceAtLeast(0)?.let { pickerFirstOffset = it }
            props.getProperty("snapObjectsToGrid")?.toBooleanStrictOrNull()?.let { snapObjectsToGrid = it }
            props.getProperty("alwaysShowSelectedObjectName")?.toBooleanStrictOrNull()?.let { alwaysShowSelectedObjectName = it }
            props.getProperty("objectLabelFontSize")?.toFloatOrNull()?.takeIf { it in 8f..28f }?.let { objectLabelFontSize = it }
            val opened = props.getProperty("openedBuiltins").orEmpty()
            openedBuiltinTilesets.clear()
            opened.split('\n').map(String::trim).filter { it.isNotEmpty() && !BuiltinTilesets.isUnitTilesetPath(it) }
                .distinctBy { it.lowercase() }
                .take(32)
                .forEach(openedBuiltinTilesets::add)
            val recent = props.getProperty("recentTsxPaths").orEmpty()
            recentTsxPaths.clear()
            recent.split('\n').map(String::trim).filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .take(32)
                .forEach(recentTsxPaths::add)
        }
    }

    fun save() {
        runCatching {
            prefsFile.parentFile?.mkdirs()
            val props = Properties()
            props.setProperty("tileScale", tileScale.toString())
            lastActiveTilesetKey?.let { props.setProperty("lastActiveTilesetKey", it) }
            props.setProperty("pickerGroup", pickerGroup)
            props.setProperty("pickerFirstIndex", pickerFirstIndex.toString())
            props.setProperty("pickerFirstOffset", pickerFirstOffset.toString())
            props.setProperty("snapObjectsToGrid", snapObjectsToGrid.toString())
            props.setProperty("alwaysShowSelectedObjectName", alwaysShowSelectedObjectName.toString())
            props.setProperty("objectLabelFontSize", objectLabelFontSize.toString())
            props.setProperty("openedBuiltins", openedBuiltinTilesets.joinToString("\n"))
            props.setProperty("recentTsxPaths", recentTsxPaths.joinToString("\n"))
            prefsFile.outputStream().writer(Charsets.UTF_8).use { props.store(it, "RWPP Map Editor Tileset Memory") }
        }
    }
}

/** Shared, toolkit-free services of the editor. */
class EditorServices(
    val assets: GameAssetSource,
    val gameRoot: File,
    val dataDirectory: File,
) {
    val builtins: BuiltinTilesets by lazy { BuiltinTilesets(assets) }
    val imageLoader: TilesetImageLoader by lazy { TilesetImageLoader(builtins) }
    val units: UnitCatalog by lazy { UnitCatalog(builtins) }
    val playtest: PlaytestController = PlaytestController()
    val tilesetMemory: TilesetUiMemory by lazy { TilesetUiMemory(File(dataDirectory, "mapeditor-tileset-prefs.properties")) }
    val tilesetLibrary: TilesetLibrary by lazy { TilesetLibrary(dataDirectory, gameRoot) }
    val macroStore: MacroBrushStore by lazy { MacroBrushStore(File(dataDirectory, "mapeditor-macros.properties")) }

    /** Persistent active editor state so launching a live playtest and returning preserves the map. */
    @Volatile
    var activeState: EditorState? = null

    fun getOrCreateState(): EditorState = activeState ?: EditorState(this).also { activeState = it }

    /** Custom maps live in mods/maps on desktop; the game lists them as custom maps. */
    val customMapDirectory: File get() = File(gameRoot, "mods/maps")

    private val unitRasters = HashMap<String, TileRaster?>()

    @Synchronized
    fun unitAtlas(imageName: String): TileRaster? = unitRasters.getOrPut(imageName.lowercase()) {
        TilesetImageLoader.decode(builtins.readBuiltinImage(imageName))
    }
}

enum class Tool(val key: String, val shortcut: Char) {
    PAN("pan", 'P'),
    BRUSH("brush", 'B'),
    AUTOTILE("autotile", 'A'),
    ERASE("erase", 'E'),
    RECT("rect", 'R'),
    FILL("fill", 'F'),
    PICKER("picker", 'I'),
    OBJECT("object", 'O'),
    UNIT("unit", 'U'),
}

/** Transition border style for the NotTiled-style auto-tile paint brush. */
enum class AutoTileEdgeStyle(val key: String, val tsxSuffix: String) {
    FLAT("flat", "Flat"),
    RIDGE("ridge", "Ridge"),
    HILL("hill", "Hill"),
}

/** A block of gids picked from the tileset panel or captured from the map. */
class Stamp(val width: Int, val height: Int, val gids: IntArray) {
    operator fun get(x: Int, y: Int): Int = gids[y * width + x]

    fun nonEmptyGids(): IntArray = gids.filter { rawGid(it) != 0 }.toIntArray()

    fun flipHorizontal(): Stamp = Stamp(
        width = width,
        height = height,
        gids = IntArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            flipGidH(this[width - 1 - x, y])
        },
    )

    fun flipVertical(): Stamp = Stamp(
        width = width,
        height = height,
        gids = IntArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            flipGidV(this[x, height - 1 - y])
        },
    )

    fun rotateClockwise(): Stamp = Stamp(
        width = height,
        height = width,
        gids = IntArray(width * height) { idx ->
            val nx = idx % height
            val ny = idx / height
            rotateGidCw(this[ny, height - 1 - nx])
        },
    )

    companion object {
        fun single(gid: Int) = Stamp(1, 1, intArrayOf(gid))

        fun flipGidH(gid: Int): Int = if (rawGid(gid) == 0) 0 else gid xor FLIP_H
        fun flipGidV(gid: Int): Int = if (rawGid(gid) == 0) 0 else gid xor FLIP_V
        fun rotateGidCw(gid: Int): Int {
            val raw = rawGid(gid)
            if (raw == 0) return 0
            val h = (gid and FLIP_H) != 0
            val v = (gid and FLIP_V) != 0
            val d = (gid and FLIP_D) != 0
            var out = raw
            if (!v) out = out or FLIP_H
            if (h) out = out or FLIP_V
            if (!d) out = out or FLIP_D
            return out
        }
    }
}

data class UnitPreset(val unit: String, val customUnit: String? = null)

/** A transient status line message; [key] is an i18n key. */
data class StatusMessage(val key: String, val args: List<Any?> = emptyList(), val error: Boolean = false, val time: Long = System.nanoTime())

internal class HistoryEntry(
    val labelKey: String,
    var undo: () -> Unit,
    var redo: () -> Unit,
    val mergeKey: String? = null,
    var time: Long = System.currentTimeMillis(),
)
