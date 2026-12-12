/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.coil

import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import coil3.size.Dimension
import com.corrodinggames.rts.appFramework.AppContext
import com.corrodinggames.rts.gameFramework.GameEngine
import io.github.rwpp.api.game.map.GameMap
import io.github.rwpp.api.game.map.MapPreviewGenerationService
import io.github.rwpp.api.game.map.MapResourceAccess
import io.github.rwpp.api.game.map.NetworkMap
import io.github.rwpp.api.game.map.PreviewIdentityMap
import io.github.rwpp.api.logging.logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.buffer
import okio.source
import java.io.ByteArrayInputStream
import java.io.InputStream

/** Preview rendering belongs to the client; API maps keep their platform-independent identity. */
class MapPreviewFetcherFactory : Fetcher.Factory<GameMap> {
    override fun create(data: GameMap, options: Options, imageLoader: ImageLoader): Fetcher {
        val maxDimensionPx = requestedPreviewDimensionPx(options)
        return MapPreviewFetcher(data, ::openMapPreview) { map -> generateMapPreview(map, maxDimensionPx) }
    }
}

private fun requestedPreviewDimensionPx(options: Options): Int {
    val width = (options.size.width as? Dimension.Pixels)?.px
    val height = (options.size.height as? Dimension.Pixels)?.px
    val maxSide = when {
        width != null && height != null -> maxOf(width, height)
        width != null -> width
        height != null -> height
        else -> 512
    }
    return maxSide.coerceIn(128, 512)
}

class MapPreviewKeyer : Keyer<GameMap> {
    override fun key(data: GameMap, options: Options): String =
        "${mapPreviewKey(data)}:dim=${requestedPreviewDimensionPx(options)}"
}

/** Bump the version when preview resolution changes so stale placeholder caches are dropped. */
private const val MAP_PREVIEW_SCHEMA = 3

fun mapPreviewKey(data: GameMap): String =
    "map-preview-v$MAP_PREVIEW_SCHEMA:${data.mapType}:${data.enginePath}" +
            (data as? PreviewIdentityMap)?.let { ":${it.previewIdentity}" }.orEmpty()

/**
 * Map lists, the battle room, missions and replays render a GameMap directly. Only the
 * detail sidebar has an explicit generation button, so a map without a PNG beside its
 * TMX would otherwise show the missing-image placeholder everywhere else. Rendering is
 * done here on demand; the keyer keeps one Coil cache entry per map.
 */
class MapPreviewFetcher(
    private val map: GameMap,
    private val nativePreview: (GameMap) -> InputStream?,
    private val renderedPreview: suspend (GameMap) -> InputStream?,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val stream = withContext(Dispatchers.IO) {
            if ((map as? PreviewIdentityMap)?.preferRenderedPreview == true) renderedPreview(map) else nativePreview(map) ?: renderedPreview(map)
        }
        if (stream == null) {
            logger().warn("Neither a PNG nor a renderable TMX is available for '{}'", map.enginePath)
        }
        val source = ImageSource(
            (stream ?: ByteArrayInputStream(CoilFallbackImages.missingMapBytes?.invoke() ?: ByteArray(0)))
                .source().buffer(),
            fileSystem = FileSystem.SYSTEM,
        )
        return SourceFetchResult(source = source, mimeType = null, dataSource = DataSource.DISK)
    }
}

private suspend fun generateMapPreview(map: GameMap, maxDimensionPx: Int = 512): InputStream? {
    val service = MapPreviewGenerationService()
    if (!service.supports(map)) return null
    return service.generate(map, maxDimensionPx).getOrNull()?.openImageInputStream()
}

/**
 * The native game reads a map image from the abstract file layer, not from the
 * asset stream: this is what lets modded and downloaded maps supply a PNG beside
 * their TMX file. Built-in maps still resolve through the asset fallback.
 */
fun openMapPreview(map: GameMap): InputStream? {
    val paths = LinkedHashSet<String>()
    fun add(base: String?) {
        if (base.isNullOrBlank()) return
        val image = runCatching { AppContext.getMapImagePath(base) }.getOrNull()
            ?.takeIf(String::isNotBlank) ?: previewImagePath(base)
        paths += image
        val normalized = image.replace('\\', '/')
        if (normalized.startsWith("/SD/", ignoreCase = true)) {
            // Custom maps are exposed under the virtual SD directory but are stored
            // under mods/maps on desktop. Both spellings are valid engine inputs.
            val fileName = normalized.substringAfterLast('/')
            paths += "mods/maps/$fileName"
            paths += "assets/maps/$fileName"
        }
    }

    add(map.enginePath)
    if (map is NetworkMap) {
        val network = runCatching { GameEngine.getInstance().networkEngine }.getOrNull()
        if (network != null) {
            add(network.currentGameMapPath)
            add(network.getNetworkMapPath())
        }
    }
    // Virtual tags such as MOD| are kept: the native engine resolves the preview
    // beside the tagged map path itself.

    for (path in paths) {
        val stream = runCatching { MapResourceAccess.openGamePath?.invoke(path) }.getOrNull()
            ?: runCatching { MapResourceAccess.openGamePathWithModTag?.invoke(path) }.getOrNull()
        if (stream != null) return stream
    }
    // A missing PNG is expected for custom maps; the fetcher renders the TMX instead.
    return null
}

private fun previewImagePath(path: String): String {
    val normalized = path.replace('\\', '/')
    val base = when {
        normalized.endsWith(".tmx", ignoreCase = true) -> normalized.dropLast(4)
        normalized.endsWith(".rwsave", ignoreCase = true) -> normalized.dropLast(7)
        else -> normalized
    }
    return "${base}_map.png"
}
