/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.event.events

import com.corrodinggames.rts.gameFramework.mod.ModManager

/** The native mod manager began reloading mod data. */
class ReloadModEvent(
    val manager: ModManager? = null,
    val preserveMissing: Boolean = false,
    val metadataOnly: Boolean = false,
) : GameEvent()

/** The native mod manager finished reloading mod data. */
class ReloadModFinishedEvent(
    val manager: ModManager? = null,
    val preserveMissing: Boolean = false,
    val metadataOnly: Boolean = false,
) : GameEvent()

/** The native mod manager failed while reloading mod data. */
class ModReloadFailedEvent(
    val manager: ModManager,
    val preserveMissing: Boolean,
    val metadataOnly: Boolean,
    val error: Throwable,
) : GameEvent()
