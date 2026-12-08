/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

package io.github.rwpp.logic.config

import io.github.rwpp.config.Settings

internal const val TERRAIN_EDGE_BUILDING_PREFERENCE_VERSION = 1

/** Enables the newly supported alignment once; later explicit user opt-outs remain untouched. */
internal fun Settings.migrateTerrainEdgeBuildingPreference(): Boolean {
    if (terrainEdgeBuildingPreferenceVersion >= TERRAIN_EDGE_BUILDING_PREFERENCE_VERSION) return false
    terrainEdgeBuilding = true
    terrainEdgeBuildingPreferenceVersion = TERRAIN_EDGE_BUILDING_PREFERENCE_VERSION
    return true
}
