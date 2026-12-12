/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.game

import io.github.rwpp.api.game.map.encodeMapPreviewPng
import io.github.rwpp.mapeditor.tmx.TmxParser
import io.github.rwpp.mapeditor.tmx.TmxSerializer
import io.github.rwpp.mapeditor.tmx.TmxTileset
import io.github.rwpp.mapeditor.tmx.basename
import java.io.File
import java.util.Base64

enum class TilesetSourceKind {
    LIBRARY,
    RECENT,
    MAP_DIR,
    MODS,
}

data class LibraryTilesetEntry(
    val file: File,
    val name: String,
    val kind: TilesetSourceKind,
    val relativeLabel: String,
)

/**
 * Manages the user's personal tileset library (`tileset-library/`) and discovers existing `.tsx`
 * tilesets from recent history, the current map folder, and `mods/` for one-click reuse.
 */
class TilesetLibrary(
    private val dataDirectory: File,
    private val gameRoot: File,
) {
    val libraryDirectory: File get() = File(dataDirectory, "tileset-library")

    /** Extracts raw PNG bytes for [tileset] from embedded data, raster, or companion file. */
    fun extractPngBytes(tileset: TmxTileset, raster: TileRaster?, mapDirectory: File?): ByteArray? {
        tileset.embeddedPng?.let { b64 ->
            runCatching { Base64.getMimeDecoder().decode(b64.replace(Regex("\\s+"), "")) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?.let { return it }
        }
        val sourcePath = tileset.imageSource.ifBlank { tileset.image }
        val candidates = buildList {
            tileset.imageBaseDir?.let { add(File(it, sourcePath)); add(File(it, tileset.image)) }
            mapDirectory?.let { add(File(it, sourcePath)); add(File(it, tileset.image)) }
        }
        for (candidate in candidates) {
            if (candidate.isFile && candidate.name.endsWith(".png", ignoreCase = true)) {
                runCatching { candidate.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        if (raster != null) {
            return runCatching { encodeMapPreviewPng(TilesetImageLoader.toPreviewRaster(raster)) }.getOrNull()
        }
        return null
    }

    /**
     * Exports [tileset] as a Tiled-compatible `.tsx` file to [targetTsxFile].
     * For custom/embedded tilesets, also writes a companion `.png` next to the `.tsx` when PNG bytes
     * are available so Tiled and RWPP can both open it directly.
     */
    fun exportTsxPackage(
        tileset: TmxTileset,
        targetTsxFile: File,
        raster: TileRaster?,
        mapDirectory: File?,
        includeEmbeddedPng: Boolean = false,
    ): Pair<File, File?> {
        val tsxFile = if (targetTsxFile.name.endsWith(".tsx", ignoreCase = true)) {
            targetTsxFile
        } else {
            File(targetTsxFile.parentFile, "${targetTsxFile.name}.tsx")
        }
        tsxFile.parentFile?.mkdirs()
        var writtenPng: File? = null
        var imageSourceOverride: String? = null
        if (!tileset.builtin) {
            val pngBytes = extractPngBytes(tileset, raster, mapDirectory)
            if (pngBytes != null) {
                val baseName = tsxFile.nameWithoutExtension.ifBlank { sanitizeName(tileset.name) }
                val pngName = "$baseName.png"
                val pngFile = File(tsxFile.parentFile, pngName)
                pngFile.writeBytes(pngBytes)
                writtenPng = pngFile
                imageSourceOverride = pngName
            }
        } else if (tileset.image.isNotBlank()) {
            imageSourceOverride = tileset.imageSource.ifBlank { tileset.image }
        }
        val tsxText = TmxSerializer.serializeTsx(
            tileset = tileset,
            imageSourceOverride = imageSourceOverride,
            includeEmbeddedPng = includeEmbeddedPng,
        )
        tsxFile.writeText(tsxText, Charsets.UTF_8)
        return tsxFile to writtenPng
    }

    /** Saves [tileset] (embedded or external) into the personal quick-open library. */
    fun saveToLibrary(
        tileset: TmxTileset,
        raster: TileRaster?,
        mapDirectory: File?,
        preferredName: String? = null,
    ): File {
        libraryDirectory.mkdirs()
        val rawName = (preferredName ?: tileset.name).ifBlank { basename(tileset.image).substringBeforeLast('.') }
        val safe = sanitizeName(rawName)
        val tsxFile = File(libraryDirectory, "$safe.tsx")
        return exportTsxPackage(
            tileset = tileset,
            targetTsxFile = tsxFile,
            raster = raster,
            mapDirectory = mapDirectory,
            includeEmbeddedPng = !tileset.builtin,
        ).first
    }

    fun deleteFromLibrary(file: File): Boolean {
        val canonicalLib = runCatching { libraryDirectory.canonicalFile }.getOrNull() ?: return false
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return false
        if (canonicalFile.parentFile != canonicalLib) return false
        val companionPng = File(canonicalLib, "${canonicalFile.nameWithoutExtension}.png")
        val deleted = canonicalFile.delete()
        if (companionPng.isFile) companionPng.delete()
        return deleted
    }

    /** Parses a `.tsx` file on disk and sets [TmxTileset.imageBaseDir] to its parent folder. */
    fun loadTsxFile(file: File): TmxTileset? = runCatching {
        if (!file.isFile) return null
        TmxParser.parseTsx(file.readBytes()).also { ts ->
            ts.imageBaseDir = file.absoluteFile.parentFile
            if (ts.name.isBlank()) ts.name = file.nameWithoutExtension
        }
    }.getOrNull()

    /** Lists all user-available existing `.tsx` tilesets (Library, Recent, Map Dir, Mods). */
    fun discoverTilesets(mapDirectory: File?, recentPaths: List<String>): List<LibraryTilesetEntry> {
        val result = ArrayList<LibraryTilesetEntry>()
        val seen = HashSet<String>()

        fun addFile(file: File, kind: TilesetSourceKind, label: String) {
            if (!file.isFile || !file.name.endsWith(".tsx", ignoreCase = true)) return
            val canonical = runCatching { file.canonicalPath.lowercase() }.getOrElse { file.absolutePath.lowercase() }
            if (!seen.add(canonical)) return
            result += LibraryTilesetEntry(
                file = file.absoluteFile,
                name = file.nameWithoutExtension,
                kind = kind,
                relativeLabel = label,
            )
        }

        if (libraryDirectory.isDirectory) {
            libraryDirectory.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".tsx", ignoreCase = true) }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { addFile(it, TilesetSourceKind.LIBRARY, it.name) }
        }

        for (raw in recentPaths) {
            val file = File(raw)
            if (file.isFile) {
                addFile(file, TilesetSourceKind.RECENT, file.parentFile?.name?.let { "$it/${file.name}" } ?: file.name)
            }
        }

        if (mapDirectory != null && mapDirectory.isDirectory) {
            mapDirectory.walkTopDown().maxDepth(2)
                .filter { it.isFile && it.name.endsWith(".tsx", ignoreCase = true) }
                .sortedBy { it.relativeTo(mapDirectory).invariantSeparatorsPath.lowercase() }
                .take(100)
                .forEach { addFile(it, TilesetSourceKind.MAP_DIR, it.relativeTo(mapDirectory).invariantSeparatorsPath) }
        }

        val modsDir = File(gameRoot, "mods")
        if (modsDir.isDirectory) {
            modsDir.walkTopDown().maxDepth(4)
                .filter { it.isFile && it.name.endsWith(".tsx", ignoreCase = true) }
                .sortedBy { it.relativeTo(modsDir).invariantSeparatorsPath.lowercase() }
                .take(200)
                .forEach { addFile(it, TilesetSourceKind.MODS, it.relativeTo(modsDir).invariantSeparatorsPath) }
        }

        return result
    }

    companion object {
        fun sanitizeName(text: String): String =
            text.replace(Regex("[^A-Za-z0-9_.-]+"), "_").trim('_', '.').ifBlank { "custom_tileset" }
    }
}
