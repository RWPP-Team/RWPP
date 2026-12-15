/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.coil

import androidx.compose.runtime.Composable
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import coil3.memory.MemoryCache
import coil3.request.crossfade
import coil3.size.Precision

object RwppImageLoader {
    @Volatile private var loader: ImageLoader? = null

    fun get(context: PlatformContext): ImageLoader = loader ?: synchronized(this) {
        loader ?: ImageLoader.Builder(context)
            .memoryCache {
                // Keep Coil's menu/preview memory cache tightly bounded (8% instead of Coil's 20-25% default)
                // so Android retains maximum heap headroom for large mods and world bitmaps.
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.08)
                    .build()
            }
            .crossfade(true)
            .components {
                add(ImageableFetcherFactory())
                add(ImageableKeyer())
                add(MapPreviewFetcherFactory())
                add(MapPreviewKeyer())
            }
            .precision(Precision.EXACT)
            .build().also { loader = it }
    }

    fun clearMemoryCache() { loader?.memoryCache?.clear() }
}

@Composable
fun rwppImageLoader(): ImageLoader = RwppImageLoader.get(LocalPlatformContext.current)
