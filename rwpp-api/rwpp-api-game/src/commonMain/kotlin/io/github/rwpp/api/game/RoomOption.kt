/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.game

import kotlinx.serialization.Serializable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

const val roomProtocolVersion: Int = 3

/** Extra protocol fields advertised by RWPP-created rooms. */
@Serializable
data class RoomOption(
    var canTransferMod: Boolean = false,
    val allModsSize: Int = 0,
    val protocolVersion: Int = roomProtocolVersion
)

internal val defaultAdvertisedRoomOptions = MutableStateFlow(RoomOption()).asStateFlow()
