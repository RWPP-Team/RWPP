/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.coil

import coil3.ImageLoader
import coil3.fetch.Fetcher
import coil3.request.Options
import io.github.rwpp.api.io.Imageable

class ImageableFetcherFactory : Fetcher.Factory<Imageable> {
    override fun create(
        data: Imageable,
        options: Options,
        imageLoader: ImageLoader
    ): Fetcher {
        return ImageableFetcher(data)
    }
}
