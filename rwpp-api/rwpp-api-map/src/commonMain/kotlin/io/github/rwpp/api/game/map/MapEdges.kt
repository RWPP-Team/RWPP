/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.map

/** Which pairs of map edges share a seam for native movement orders. */
enum class MapEdges(val horizontal: Boolean, val vertical: Boolean) {
    Closed(false, false),
    Horizontal(true, false),
    Vertical(false, true),
    Both(true, true),
}
