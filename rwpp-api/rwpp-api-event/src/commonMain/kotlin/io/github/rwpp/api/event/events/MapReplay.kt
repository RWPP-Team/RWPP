/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.event.events

import com.corrodinggames.rts.gameFramework.GameEngine
import com.corrodinggames.rts.gameFramework.GameEngineMapType
import com.corrodinggames.rts.gameFramework.ReplayEngine
import io.github.rwpp.api.event.AbstractEvent

enum class MapLoadPhase { BEFORE, LOADED, FAILED }

/** One lifecycle point for a native map load. */
data class MapLoadEvent(
    val engine: GameEngine,
    val path: String?,
    val type: GameEngineMapType,
    val loadAi: Boolean,
    val keepTeams: Boolean,
    val phase: MapLoadPhase,
    val error: Throwable? = null,
) : AbstractEvent()

enum class ReplayLoadPhase { BEFORE, LOADED, FAILED }

/** Native replay loading, including normal false returns and thrown failures. */
data class ReplayLoadEvent(
    val engine: ReplayEngine,
    val name: String,
    val phase: ReplayLoadPhase,
    val error: Throwable? = null,
) : AbstractEvent()
