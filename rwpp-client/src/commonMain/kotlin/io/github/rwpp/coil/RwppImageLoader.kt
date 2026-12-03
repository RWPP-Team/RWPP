package io.github.rwpp.coil

import androidx.compose.runtime.Composable
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.LocalPlatformContext
import coil3.request.crossfade
import coil3.size.Precision

internal object RwppImageLoader {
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
internal fun rwppImageLoader(): ImageLoader = RwppImageLoader.get(LocalPlatformContext.current)
