/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.coil

import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import io.github.rwpp.api.io.Imageable
import okio.FileSystem
import okio.buffer
import okio.source
import java.io.ByteArrayInputStream

class ImageableFetcher(
    private val data: Imageable
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val source = ImageSource(
            data.openImageInputStream()?.source()?.buffer()
                ?: ByteArrayInputStream(CoilFallbackImages.missingMapBytes?.invoke() ?: ByteArray(0)).source().buffer(),
            fileSystem = FileSystem.SYSTEM,
        )
        return SourceFetchResult(
            source = source,
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }
}
