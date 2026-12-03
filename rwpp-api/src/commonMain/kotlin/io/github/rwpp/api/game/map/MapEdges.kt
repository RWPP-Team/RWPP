package io.github.rwpp.api.game.map

/** Which pairs of map edges share a seam for native movement orders. */
enum class MapEdges(val horizontal: Boolean, val vertical: Boolean) {
    Closed(false, false),
    Horizontal(true, false),
    Vertical(false, true),
    Both(true, true),
}
