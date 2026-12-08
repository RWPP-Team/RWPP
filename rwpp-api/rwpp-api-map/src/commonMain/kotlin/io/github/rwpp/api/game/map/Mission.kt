/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game.map

import com.corrodinggames.rts.gameFramework.localization.LocaleEngine
import com.corrodinggames.rts.gameFramework.network.GameSetupMapType
import java.io.InputStream

open class Mission(
    id: Int,
    val name: String,
    val type: MissionType,
    mapName: String,
    mapType: GameSetupMapType,
    inputStreamProvider: () -> InputStream,
    enginePath: String = "maps/${type.pathName()}/$mapName.tmx",
) : GameMap(id, mapName, mapType, inputStreamProvider, enginePath) {
    override fun displayName(): String {
        val keyName = missionLocaleMapName(mapName)
        val translated = LocaleEngine.translateMapName(keyName)
        return if (translated == keyName) MapNames.getPrettyMapName(name) else translated
    }
}

/** Native mission translation keys retain mission_N__-__ while excluding sorting/demo metadata. */
internal fun missionLocaleMapName(mapName: String): String = mapName
    .substringAfterLast('/').substringAfterLast('\\')
    .replace(Regex("^l\\d+;", RegexOption.IGNORE_CASE), "")
    .replace(Regex("^\\[[^]]*]"), "")
    .replace(Regex("\\.tmx$", RegexOption.IGNORE_CASE), "")
