/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.graphicsext.lighting

import com.corrodinggames.rts.game.map.MapLayer
import java.util.concurrent.atomic.AtomicLong

/**
 * Shared lock-free terrain mutation notifier fed by [io.github.rwpp.graphicsext.mixin.WorldTerrainMutationMixin]
 * (`MapLayer.setTile`). Both Desktop and Android terrain mask caches observe mutations without
 * periodic full-map tile scans on the render thread.
 */
internal object WorldTerrainMutationRegistry {
    val generation = AtomicLong(0L)

    @Volatile
    private var listener: ((MapLayer, Int, Int) -> Unit)? = null

    fun setListener(callback: ((MapLayer, Int, Int) -> Unit)?) {
        listener = callback
    }

    fun onTileChanged(layer: MapLayer, x: Int, y: Int) {
        if (layer.isGroundLayer || layer.isItemsLayer ||
            layer === layer.map?.groundDetailsLayer ||
            layer === layer.map?.groundDetails2Layer
        ) {
            generation.incrementAndGet()
        }
        listener?.invoke(layer, x, y)
    }
}
