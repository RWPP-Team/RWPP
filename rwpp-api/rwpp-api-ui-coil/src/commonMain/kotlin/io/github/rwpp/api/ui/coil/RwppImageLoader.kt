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
import coil3.request.crossfade
import coil3.size.Precision

object RwppImageLoader {
    @Volatile private var loader: ImageLoader? = null

    fun get(context: PlatformContext): ImageLoader = loader ?: synchronized(this) {
        loader ?: ImageLoader.Builder(context)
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
