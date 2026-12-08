/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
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
