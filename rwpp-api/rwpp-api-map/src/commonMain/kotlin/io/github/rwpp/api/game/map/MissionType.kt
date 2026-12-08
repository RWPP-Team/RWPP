/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.game.map

sealed class MissionType {
    data object Normal : MissionType()
    data object Challenge : MissionType()
    data object Survival : MissionType()

    fun pathName() = toString().lowercase()
    class ModType(val mod: String) : MissionType()
}
