/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Ported from RELAY-CN/TMX-Web-Edit (src/game/builtin.ts, src/tmx/images.ts), Apache License 2.0.
 */

package io.github.rwpp.mapeditor.game

import io.github.rwml.api.GameAssets
import io.github.rwpp.api.game.map.MapPreviewRaster
import io.github.rwpp.api.game.map.decodeMapPreviewImage
import io.github.rwpp.mapeditor.tmx.ExternalTilesetResolver
import io.github.rwpp.mapeditor.tmx.TmxParser
import io.github.rwpp.mapeditor.tmx.TmxTileset
import io.github.rwpp.mapeditor.tmx.basename
import java.io.File
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** Reads the game's asset tree: active resource packs first, then the install directory. */
class GameAssetSource(private val assets: GameAssets?, private val gameRoot: File) {
    fun read(path: String): ByteArray? {
        val relative = path.replace('\\', '/').trimStart('/').removePrefix("assets/")
        runCatching { assets?.takeIf { it.exists(relative) }?.read(relative) }.getOrNull()?.let { return it }
        val file = File(gameRoot, "assets/$relative")
        return runCatching { file.takeIf(File::isFile)?.readBytes() }.getOrNull()
    }

    fun exists(path: String): Boolean {
        val relative = path.replace('\\', '/').trimStart('/').removePrefix("assets/")
        if (runCatching { assets?.exists(relative) == true }.getOrDefault(false)) return true
        return File(gameRoot, "assets/$relative").isFile
    }

    /** Lists files under an asset directory of the install (resource packs cannot be enumerated). */
    fun list(directory: String, extension: String): List<String> {
        val root = File(gameRoot, "assets/${directory.trim('/')}")
        if (!root.isDirectory) return emptyList()
        return root.walkTopDown().maxDepth(4).filter { it.isFile && it.name.endsWith(extension, true) }
            .map { it.relativeTo(root).invariantSeparatorsPath }.sorted().toList()
    }
}

/** Decoded ARGB pixels of a tileset bitmap. */
class TileRaster(val width: Int, val height: Int, val pixels: IntArray)

/**
 * Built-in tilesets shipped by the game. Images listed here are loaded by the game itself from
 * tilesets/bitmaps, so saving writes only a file-name reference. Anything else is a custom
 * tileset whose PNG must be embedded (`embedded_png`).
 */
class BuiltinTilesets(private val source: GameAssetSource) {
    val tsxPaths: List<String>
    val builtinImageNames: List<String>
    private val imageNames: Set<String>
    private val tsxCache = ConcurrentHashMap<String, Result<TmxTileset>>()

    init {
        val lines = BuiltinTilesets::class.java.getResourceAsStream("/mapeditor/builtin-tilesets.txt")
            ?.reader(Charsets.UTF_8)?.readLines().orEmpty()
        val listed = lines.filter { it.startsWith("tsx:") }.map { it.removePrefix("tsx:") }
        val installed = source.list("tilesets", ".tsx")
        tsxPaths = (listed + installed).distinctBy { it.lowercase() }.sortedWith(compareBy({ groupOf(it) }, { it.lowercase() }))
        val listedImages = lines.filter { it.startsWith("img:") }.map { it.removePrefix("img:") }
        val installedImages = source.list("tilesets/bitmaps", ".png").map { basename(it) }
        builtinImageNames = (listedImages + installedImages).distinctBy { it.lowercase() }.sorted()
        imageNames = builtinImageNames.mapTo(HashSet()) { it.lowercase() }
    }

    fun isBuiltinImage(fileName: String): Boolean {
        val name = basename(fileName).lowercase()
        return name.isNotEmpty() && (name in imageNames || source.exists("tilesets/bitmaps/$name"))
    }

    fun readBuiltinImage(fileName: String): ByteArray? {
        val name = basename(fileName)
        return source.read("tilesets/bitmaps/${name.lowercase()}") ?: source.read("tilesets/bitmaps/$name")
    }

    /**
     * Resolves an external `.tsx` reference with the fallbacks of TiledMap.d()+a(): the full path,
     * then the last two segments, then the file name, compared case-insensitively.
     */
    fun resolveTsx(reference: String): TmxTileset? {
        val normalized = reference.replace('\\', '/').removePrefix("./").trimStart('/')
        val segments = normalized.split('/').filter { it.isNotEmpty() && it != ".." }
        val candidates = buildList {
            add(normalized)
            if (segments.size >= 2) add(segments.takeLast(2).joinToString("/"))
            segments.lastOrNull()?.let(::add)
        }
        for (candidate in candidates) {
            val hit = tsxPaths.firstOrNull { it.equals(candidate, ignoreCase = true) }
                ?: tsxPaths.firstOrNull { it.endsWith("/$candidate", ignoreCase = true) }
                ?: continue
            return loadTsx(hit)?.copyDefinition()
        }
        return null
    }

    fun loadTsx(path: String): TmxTileset? = tsxCache.getOrPut(path.lowercase()) {
        runCatching {
            val bytes = checkNotNull(source.read("tilesets/$path")) { "Missing built-in tileset $path" }
            TmxParser.parseTsx(bytes).also { it.builtin = true }
        }
    }.getOrNull()

    fun displayName(path: String): String = path.substringAfterLast('/').removeSuffix(".tsx")

    /** Built-in tilesets offered in the tileset picker (omits legacy unit-tile sheets). */
    val pickerTsxPaths: List<String> get() = tsxPaths.filterNot(::isUnitTilesetPath)

    companion object {
        fun groupOf(path: String): String = if ('/' in path) path.substringBefore('/') else "other"

        fun isUnitTilesetPath(path: String): Boolean {
            val normalized = path.replace('\\', '/').lowercase()
            val file = normalized.substringAfterLast('/')
            return file == "units.tsx" || normalized.startsWith("units/") || "/units/" in normalized
        }
    }
}

/** Loads tileset bitmaps from embedded data, the built-in bitmap folder or the map's directory. */
class TilesetImageLoader(private val builtins: BuiltinTilesets) {
    private val builtinRasterCache = ConcurrentHashMap<String, TileRaster>()

    fun load(tileset: TmxTileset, mapDirectory: File?): TileRaster? {
        tileset.embeddedPng?.let { embedded ->
            decode(runCatching { Base64.getMimeDecoder().decode(embedded.replace(Regex("\\s+"), "")) }.getOrNull())?.let {
                tileset.builtin = false
                tileset.missing = false
                tileset.syncGeometry(it.width, it.height)
                return applyColorKey(it, tileset.imageTrans)
            }
        }
        if (tileset.image.isNotEmpty() && builtins.isBuiltinImage(tileset.image)) {
            val cacheKey = "${basename(tileset.image).lowercase()}|${tileset.imageTrans.orEmpty().lowercase()}"
            val cached = builtinRasterCache[cacheKey] ?: decode(builtins.readBuiltinImage(tileset.image))?.let { decoded ->
                applyColorKey(decoded, tileset.imageTrans).also { builtinRasterCache[cacheKey] = it }
            }
            if (cached != null) {
                tileset.builtin = true
                tileset.missing = false
                tileset.syncGeometry(cached.width, cached.height)
                return cached
            }
        }
        val localCandidates = buildList {
            val sourcePath = tileset.imageSource.ifBlank { tileset.image }
            tileset.imageBaseDir?.let { add(File(it, sourcePath)); add(File(it, tileset.image)) }
            mapDirectory?.let { add(File(it, sourcePath)); add(File(it, tileset.image)) }
        }
        for (file in localCandidates) {
            if (tileset.image.isEmpty() || !file.isFile) continue
            decode(runCatching { file.readBytes() }.getOrNull())?.let {
                tileset.builtin = false
                tileset.missing = false
                tileset.syncGeometry(it.width, it.height)
                return applyColorKey(it, tileset.imageTrans)
            }
        }
        tileset.builtin = false
        tileset.missing = true
        return null
    }

    /** Resolver for `<tileset source>`: built-in tilesets first, then `.tsx` files beside the map. */
    fun resolver(mapDirectory: File?): ExternalTilesetResolver = ExternalTilesetResolver { reference ->
        builtins.resolveTsx(reference) ?: mapDirectory?.let { directory ->
            val file = File(directory, reference.replace('\\', '/'))
            runCatching {
                file.takeIf(File::isFile)?.let { tsx ->
                    TmxParser.parseTsx(tsx.readBytes()).also { it.imageBaseDir = tsx.parentFile }
                }
            }.getOrNull()
        }
    }

    companion object {
        fun decode(bytes: ByteArray?): TileRaster? {
            if (bytes == null || bytes.isEmpty()) return null
            return runCatching { decodeMapPreviewImage(bytes, 8192) }.getOrNull()?.let { TileRaster(it.width, it.height, it.pixels) }
        }

        fun applyColorKey(raster: TileRaster, trans: String?): TileRaster {
            val key = trans?.trim()?.removePrefix("#")?.takeIf { it.length == 6 }?.toIntOrNull(16) ?: return raster
            val pixels = raster.pixels.copyOf()
            for (index in pixels.indices) if (pixels[index] and 0xFFFFFF == key) pixels[index] = 0
            return TileRaster(raster.width, raster.height, pixels)
        }

        fun toPreviewRaster(raster: TileRaster) = MapPreviewRaster(raster.width, raster.height, raster.pixels)
    }
}
