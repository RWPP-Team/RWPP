/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.coil

import coil3.key.Keyer
import coil3.request.Options
import io.github.rwpp.api.game.map.GameMap
import io.github.rwpp.api.io.CacheKeyedImageable
import io.github.rwpp.api.io.Imageable

class ImageableKeyer : Keyer<Imageable> {
    override fun key(data: Imageable, options: Options): String? {
        return when (data) {
            is CacheKeyedImageable -> data.imageCacheKey
            is GameMap -> data.mapName
            else -> null
        }
    }
}
