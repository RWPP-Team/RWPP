/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.api.aoi.client.rwml

import com.corrodinggames.rts.game.RWGameEngine
import io.github.rwpp.api.aoi.api.i18n.AoiText
import io.github.rwpp.api.aoi.core.ReplicaFog

internal object NativeFogProjection {
    private var appliedFog: ReplicaFog? = null

    fun reset() { appliedFog = null }

    internal fun applyFog(engine: RWGameEngine, fog: ReplicaFog) {
        check(
            fog.team == engine.playerTeam.teamId && fog.width == engine.map.mapWidthInTiles &&
                fog.height == engine.map.mapHeightInTiles,
        ) { AoiText.text("veil.clientruntime.83786571") }
        val team = engine.playerTeam
        val fogGrid = team.fogGrid ?: return
        if (appliedFog == fog) return
        // A reconnect can deliver the first grid before the native renderer builds its caches.
        engine.map.ensureSmoothFogCache()
        for (x in 0 until fog.width) {
            for (y in 0 until fog.height) {
                val value = fog.cells[x * fog.height + y]
                if (fogGrid[x][y] != value) {
                    fogGrid[x][y] = value
                    invalidateFogNeighbourhood(engine, x, y)
                    com.corrodinggames.rts.game.map.Map.mapLayerBuffer.markTileDirty(x, y, true)
                }
            }
        }
        engine.minimap.fogRedrawPending = true
        appliedFog = fog
    }

    private fun invalidateFogNeighbourhood(engine: RWGameEngine, x: Int, y: Int) {
        val map = engine.map
        for (nx in maxOf(0, x - 1)..minOf(map.mapWidthInTiles - 1, x + 1)) {
            for (ny in maxOf(0, y - 1)..minOf(map.mapHeightInTiles - 1, y + 1)) {
                // RW's normal reveal optimisation preserves zero caches. A projection can conceal
                // cells again, so both smoothing caches must be invalidated unconditionally.
                map.smoothFogCache1[nx][ny] = 127
                map.smoothFogCache2[nx][ny] = 127
            }
        }
    }
}
