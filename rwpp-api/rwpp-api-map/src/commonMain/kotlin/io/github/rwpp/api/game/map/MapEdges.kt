/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.game.map

/** Which pairs of map edges share a seam for native movement orders. */
enum class MapEdges(val horizontal: Boolean, val vertical: Boolean) {
    Closed(false, false),
    Horizontal(true, false),
    Vertical(false, true),
    Both(true, true),
}
